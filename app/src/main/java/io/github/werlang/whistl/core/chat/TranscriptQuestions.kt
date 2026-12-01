package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val questionTools = setOf("askuserquestion", "ask_question", "question", "request_user_input")
private val sentenceEnd = Regex("""(?<=[.!?])\s+|[\r\n]""")
private val failureStatuses = setOf("error", "failed", "errored", "cancelled", "canceled", "interrupted")

/** Builds the display item at the call's existing position. Like the desktop, it shows the first question in a batch. */
internal fun transcriptQuestion(id: Long, name: String, input: JsonObject?): ChatItem.Question? {
    if (name.lowercase() !in questionTools) return null
    val question = firstQuestion(input)
    val prompt = question?.string("question") ?: question?.string("prompt")
        ?: transcriptToolTitle(name, input) ?: name
    val options = (question?.get("options") as? JsonArray).orEmpty().asSequence().mapNotNull { option ->
        val fields = option as? JsonObject
        val label = option.string() ?: fields?.string("label") ?: fields?.string("text") ?: return@mapNotNull null
        ChatItem.Question.Option(clipQuestionText(label, 240), fields?.string("description")?.let { clipQuestionText(it, 800) })
    }.take(16).toList()
    return ChatItem.Question(
        id, clipQuestionText(prompt, 8_000), options, ChatQuestionStatus.Running,
        answerKey = (question?.string("id") ?: question?.string("question"))?.takeIf { it.length <= 8_000 },
    )
}

/** Picks a short subject from wrapped questions or unrecognized tool arguments. */
internal fun transcriptToolTitle(name: String, input: JsonObject?, raw: String? = null): String? {
    val value = input?.string("description") ?: input?.string("prompt") ?: firstQuestion(input)?.string("question")
        ?: input?.values?.firstNotNullOfOrNull { it.string() }
        ?: raw?.trim()?.takeIf { it.isNotEmpty() }
        ?: name.takeIf { it.lowercase() in questionTools }
    return value?.let { text ->
        val end = sentenceEnd.find(text)?.range?.first ?: text.length
        clipQuestionText(text.substring(0, end), 240)
    }
}

/** Handles the error markers shared by tool calls and result envelopes. */
internal fun JsonObject.questionFailed(): Boolean =
    string("status")?.lowercase() in failureStatuses ||
        (get("is_error") as? JsonPrimitive)?.booleanOrNull == true ||
        (get("success") as? JsonPrimitive)?.booleanOrNull == false

/** Applies a tool result in place and only marks offered labels the transcript explicitly identifies. */
internal fun ChatItem.Question.finish(failed: Boolean, payload: JsonElement? = null): ChatItem.Question {
    if (status != ChatQuestionStatus.Running) return this
    if (failed) return copy(status = ChatQuestionStatus.Cancelled)
    val fields = when (payload) {
        is JsonObject -> payload
        else -> parseAnswerObject(payload.string() ?: (payload as? JsonArray)?.singleOrNull()?.let {
            (it as? JsonObject)?.string("text") ?: it.string()
        })
    }
    if (fields?.questionFailed() == true) return copy(status = ChatQuestionStatus.Cancelled)
    val answer = when (val answers = fields?.get("answers")) {
        is JsonObject -> answers[answerKey ?: prompt] ?: answers[prompt]
        is JsonArray -> if (answers.firstOrNull() is JsonArray) answers.first() else answers
        else -> fields?.get("answer") ?: payload
    }
    val labels = when (answer) {
        is JsonObject -> (answer["answers"] as? JsonArray).orEmpty().mapNotNull { it.string() }
        is JsonArray -> answer.mapNotNull { it.string() }
        else -> listOfNotNull(answer.string())
    }.map { clipQuestionText(it, 240) }.toSet()
    return copy(
        status = ChatQuestionStatus.Answered,
        selectedLabels = options.map { it.label }.filter { it in labels }.distinct(),
    )
}

/** An explicit turn interruption closes unanswered cards in that turn. */
internal fun MutableList<ChatItem>.cancelPendingQuestions() {
    for (index in lastIndex downTo 0) {
        when (val item = this[index]) {
            is ChatItem.User -> return
            is ChatItem.Notice -> if (item.kind == ChatNoticeKind.Interrupted) return
            is ChatItem.Question -> this[index] = item.finish(failed = true)
            else -> Unit
        }
    }
}

private fun firstQuestion(input: JsonObject?): JsonObject? =
    ((input?.get("questions") as? JsonArray)?.firstOrNull() as? JsonObject) ?: input

private fun parseAnswerObject(text: String?): JsonObject? =
    if (text?.startsWith("{") == true) runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() else null

private fun JsonObject.string(key: String): String? = get(key).string()

private fun JsonElement?.string(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

/** Keep transcript fields bounded without splitting a surrogate pair at the clipping point. */
private fun clipQuestionText(text: String, max: Int): String {
    if (text.length <= max) return text
    val end = if (text[max - 2].isHighSurrogate() && text[max - 1].isLowSurrogate()) max - 2 else max - 1
    return text.take(end) + "…"
}
