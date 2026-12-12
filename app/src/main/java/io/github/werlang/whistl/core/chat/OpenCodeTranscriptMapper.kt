package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Turns OpenCode's `session_message` rows into the normalized [ChatItem] list (SPEC §2.5).
 *
 * OpenCode stores one JSON row per message: a user prompt, an assistant row whose `content` holds reasoning, text and
 * tool parts, or a lifecycle row (`idle`, `compaction`, `model-switched`, …). Tool calls carry their own result and
 * status in the same part (`state.status`/`state.content`), so they are one item even while the row is being written.
 * The row `seq` and the part index give every item a stable id (`seq * 4096 + part`), so a backwards page never changes
 * an id already on screen, and an updated assistant row in the same `seq` keeps the ids of the parts it still has.
 *
 * The mapper is a pure fold over the loaded rows. A corrupt row (no JSON, or a non-object) is skipped. User text has the
 * harness wrappers removed; `/models` and `/effort` echo rows are not shown. Child sessions are excluded by the query,
 * not here.
 */
internal class OpenCodeTranscriptMapper {
    /**
     * Maps the loaded rows in `seq` order.
     *
     * @param messages the rows, oldest first.
     * @return the visible conversation.
     */
    fun map(messages: List<OpenCodeMessage>): List<ChatItem> = mapDetailed(messages).items

    /**
     * Maps the loaded rows and reports how many items each row contributed, for bounded oldest-row trimming.
     *
     * @param messages the rows, in any order.
     * @return the items and per-row item counts, in `seq` order.
     */
    fun mapDetailed(messages: List<OpenCodeMessage>): MappedTranscript {
        val ordered = messages.sortedBy { it.seq }
        val fold = Fold(ordered.size)
        ordered.forEachIndexed { rowIndex, message -> fold.ingest(rowIndex, message) }
        return MappedTranscript(items = fold.items.toList(), perLine = fold.perLine)
    }

    /** One mapper run; all state is discarded when the run ends. */
    private class Fold(private val lineCount: Int) {
        val items: MutableList<ChatItem> = ArrayList()
        val perLine: IntArray = IntArray(lineCount)

        private var rowIndex: Int = 0

        fun ingest(index: Int, message: OpenCodeMessage) {
            rowIndex = index
            val data = message.data as? JsonObject ?: return
            when (message.type) {
                "user" -> ingestUser(message.seq, data)
                "assistant" -> ingestAssistant(message.seq, data)
                else -> ingestNotice(message.seq, message.type, data)
            }
        }

        private fun ingestUser(seq: Long, data: JsonObject) {
            val text = stripHarnessXml(data.string("text").orEmpty()).trim()
            if (text.isEmpty()) return
            if (COMMAND_ECHO.matches(text)) return
            val files = (data["files"] as? JsonArray)?.size ?: 0
            add(ChatItem.User(id(seq, 0), clip(text), files))
        }

        private fun ingestAssistant(seq: Long, data: JsonObject) {
            val content = data["content"] as? JsonArray
            if (content == null) {
                addError(seq, data)
                return
            }
            var lastText: Int = -1
            content.forEachIndexed { index, element ->
                if (index >= CONTENT_PARTS) return@forEachIndexed
                val part = element as? JsonObject ?: return@forEachIndexed
                when (part.string("type")) {
                    "reasoning" -> {
                        val text = part.string("text")?.trim().orEmpty()
                        if (text.isEmpty()) return@forEachIndexed
                        lastText = -1
                        add(ChatItem.Thought(id(seq, index), clip(text)))
                    }

                    "text" -> {
                        val text = part.string("text").orEmpty()
                        if (text.isBlank()) return@forEachIndexed
                        if (lastText >= 0) {
                            val previous = items[lastText] as? ChatItem.Assistant ?: return@forEachIndexed
                            items[lastText] = previous.copy(text = clip(previous.text + "\n\n" + text))
                        } else {
                            val item = ChatItem.Assistant(id(seq, index), clip(text))
                            if (add(item)) lastText = items.lastIndex
                        }
                    }

                    "tool" -> {
                        lastText = -1
                        add(tool(seq, index, part))
                    }
                }
            }
            addError(seq, data)
        }

        private fun tool(seq: Long, partIndex: Int, part: JsonObject): ChatItem {
            val state = part["state"] as? JsonObject
            val status = when (state?.string("status")) {
                "completed" -> ChatToolStatus.Done
                "error", "failed" -> ChatToolStatus.Failed
                else -> ChatToolStatus.Running
            }
            val output = textOf(state?.get("content"))
                .ifBlank { state?.string("output").orEmpty() }
                .ifBlank { (state?.get("error") as? JsonObject)?.string("message").orEmpty() }
                .ifBlank { state?.string("error").orEmpty() }
            val name = part.string("name") ?: "tool"
            val input = state?.get("input") as? JsonObject
            val itemId = id(seq, partIndex)
            transcriptQuestion(itemId, name, input)?.let { question ->
                return when {
                    state?.questionFailed() == true -> question.finish(failed = true)
                    status == ChatToolStatus.Done -> question.finish(
                        failed = false,
                        payload = (state?.get("metadata") as? JsonObject)?.takeIf { "answers" in it || "answer" in it }
                            ?: state?.get("content")
                            ?: state?.get("output"),
                    )
                    else -> question
                }
            }
            val title = toolTitle(name, input)
            val (action, changes) = toolFacts(name, input, title)
            return ChatItem.Tool(
                id = itemId,
                toolId = part.string("id") ?: state?.string("itemId"),
                name = name,
                title = title,
                output = clip(output),
                status = status,
                action = action,
                changes = changes,
            )
        }

        /** The one-line notice a lifecycle row or an assistant failure stands for. */
        private fun ingestNotice(seq: Long, type: String, data: JsonObject) {
            if (addError(seq, data)) return
            when (type) {
                "idle" -> when (data.string("outcome")) {
                    "interrupted" -> {
                        items.cancelPendingQuestions()
                        add(ChatItem.Notice(id(seq, 0), ChatNoticeLevel.Info, ChatNoticeKind.Interrupted))
                    }

                    "failed" -> add(
                        ChatItem.Notice(id(seq, 0), ChatNoticeLevel.Error, ChatNoticeKind.TurnFailed),
                    )
                }

                "compaction" -> if (data.string("status") == "completed") {
                    add(ChatItem.Notice(id(seq, 0), ChatNoticeLevel.Info, ChatNoticeKind.Compacted))
                }
            }
        }

        private fun addError(seq: Long, data: JsonObject): Boolean {
            val error = data["error"]
            val message = when (error) {
                is JsonObject -> error.string("message")
                is JsonPrimitive -> error.takeIf { it.isString }?.contentOrNull
                else -> null
            }?.trim().orEmpty()
            if (message.isEmpty()) return false
            return add(
                ChatItem.Notice(id(seq, NOTICE_PART), ChatNoticeLevel.Error, ChatNoticeKind.Harness, clip(message)),
            )
        }

        /** Appends one item while the hard bound allows it; returns whether it was kept. */
        private fun add(item: ChatItem): Boolean {
            if (items.size >= MAX_ITEMS) return false
            items += item
            perLine[rowIndex]++
            return true
        }

        /** The stable id of the item at [partIndex] inside [seq]'s row. */
        private fun id(seq: Long, partIndex: Int): Long = (seq * ITEMS_PER_LINE) + partIndex
    }

    private companion object {
        /** Parts one row can contribute before its id space would overlap the next row's. */
        const val ITEMS_PER_LINE: Int = 4096

        /** Content parts kept; the last id slot belongs to a row-level notice. */
        const val CONTENT_PARTS: Int = ITEMS_PER_LINE - 1

        /** The hard item bound for one window. */
        const val MAX_ITEMS: Int = 16_384

        /** One text field is clipped here before the UI sees it. */
        const val MAX_TEXT_CHARS: Int = 8_000

        /** A row-level notice sits above every content part of that row. */
        const val NOTICE_PART: Int = ITEMS_PER_LINE - 1

        /** `/models` and `/effort` are TUI echoes, not user prompts. */
        val COMMAND_ECHO: Regex = Regex("^/(?:models?|effort)\\b", RegexOption.IGNORE_CASE)

        /** Harness wrappers whose whole content is plumbing. */
        val HARNESS_BLOCK: Regex = Regex(
            "<(system-reminder|local-command-[a-z]+|task-notification|user_info|context|" +
                "ADDITIONAL_METADATA|USER_SETTINGS_CHANGE|EXTREMELY_IMPORTANT)\\b[^>]*>[\\s\\S]*?</\\1>",
            RegexOption.IGNORE_CASE,
        )

        /** Removes the known harness wrappers, leaving the text the person typed. */
        fun stripHarnessXml(text: String): String = HARNESS_BLOCK.replace(text, "").trim()

        /** The first plausible subject a tool card shows. */
        fun toolTitle(name: String, input: JsonObject?): String? {
            val candidates = listOf("command", "path", "filePath", "pattern", "url", "query", "description", "name")
            val value = candidates.firstNotNullOfOrNull { key ->
                input?.string(key)?.trim()?.takeIf { it.isNotEmpty() }
            }
            return value?.let { clip(it, 240) } ?: transcriptToolTitle(name, input)
        }

        /** Flattens a tool result: text parts, a string, or an object with a text/content field. */
        fun textOf(value: JsonElement?): String = when (value) {
            null, JsonNull -> ""
            is JsonPrimitive -> value.takeIf { it.isString }?.content.orEmpty()
            is JsonArray -> value.mapNotNull { part ->
                when (part) {
                    is JsonPrimitive -> part.takeIf { it.isString }?.content
                    is JsonObject -> when (part.string("type")) {
                        "text" -> part.string("text")
                        "reasoning" -> part.string("text")
                        else -> part.string("content") ?: part.string("text")
                    }
                    else -> null
                }
            }.joinToString("\n")
            is JsonObject -> value.string("text") ?: value.string("content") ?: ""
        }

        /** Clips text for one block, keeping the start and never splitting a surrogate pair. */
        fun clip(text: String, max: Int = MAX_TEXT_CHARS): String {
            if (text.length <= max) return text
            var end = max - 1
            if (end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            return text.take(end) + "…"
        }

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}
