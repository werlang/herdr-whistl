package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** The normalized conversation of one Antigravity byte window, with how many items each line contributed. */
internal data class AntigravityMappedTranscript(
    val items: List<ChatItem>,
    val perLine: IntArray,
)

/**
 * Turns Antigravity CLI transcript JSONL entries into the normalized [ChatItem] list (SPEC §2.5).
 *
 * The mapper is a pure fold over an ordered window of `(offset, line)` pairs, so the same line at the same offset always
 * produces the same item id. `USER_INPUT` becomes a user turn after harness XML wrappers are stripped; the three model
 * response types (`PLANNER_RESPONSE`, `EXECUTOR_RESPONSE`, `MODEL_RESPONSE`) become thinking, tool calls and assistant
 * text; `GENERIC` is the result of a tool call; `ERROR_MESSAGE` and `WARNING_MESSAGE`/`SYSTEM_WARNING` become notices, and
 * `CHECKPOINT` is Antigravity's compaction checkpoint. `SYSTEM_MESSAGE` is injected context and is filtered.
 *
 * Installed transcripts carry no tool-call id. The format's proven relation is one `GENERIC` result per call, in call
 * order, directly after the response that announced the calls. The mapper uses that order only for calls without an id.
 * When a result does carry an id, it is paired only with the call that has exactly that id: an unknown id is never
 * paired with another call. Item ids follow the other readers: `offset * 4096 + part index inside the line`.
 */
internal class AntigravityTranscriptMapper {
    /**
     * Maps one window to the visible conversation.
     *
     * @param lines the complete lines, in file order, each at its absolute byte offset.
     * @return the items in order.
     */
    fun map(lines: List<ClaudeTranscriptLine>): List<ChatItem> = mapDetailed(lines).items

    /**
     * Maps one window and reports how many items each line contributed.
     *
     * @param lines the complete lines, in file order.
     * @return the items and per-line item counts.
     */
    fun mapDetailed(lines: List<ClaudeTranscriptLine>): AntigravityMappedTranscript {
        val fold = Fold(lines.size)
        lines.forEachIndexed { index, line ->
            parse(line)?.let { fold.ingest(index, it, line.offset) }
        }
        return AntigravityMappedTranscript(items = fold.items.toList(), perLine = fold.perLine)
    }

    private fun parse(line: ClaudeTranscriptLine): JsonObject? {
        if (line.bytes.isEmpty()) return null
        return try {
            Json.parseToJsonElement(line.text) as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    /** One mapper run. All state lives here and is discarded when the run ends. */
    private class Fold(private val lineCount: Int) {
        val items: MutableList<ChatItem> = ArrayList()
        val perLine: IntArray = IntArray(lineCount)

        private var lineIndex: Int = 0
        private var partIndex: Int = 0

        /** Calls that carry an id, by that id. */
        private val toolsById: HashMap<String, Int> = HashMap()

        /** Calls without an id, in the order their response announced them. */
        private val pending: ArrayDeque<Int> = ArrayDeque()

        fun ingest(index: Int, entry: JsonObject, offset: Long) {
            lineIndex = index
            partIndex = 0
            when (entry.string("type")) {
                "USER_INPUT" -> ingestUser(entry, offset)
                "PLANNER_RESPONSE", "EXECUTOR_RESPONSE", "MODEL_RESPONSE" -> ingestResponse(entry, offset)
                "GENERIC" -> ingestResult(entry)
                "ERROR_MESSAGE" -> ingestError(entry, offset)
                "WARNING_MESSAGE", "SYSTEM_WARNING" -> ingestWarning(entry, offset)
                "CHECKPOINT" -> addNotice(offset, ChatNoticeLevel.Info, ChatNoticeKind.Compacted)
                // SYSTEM_MESSAGE is injected context, not something the person or the assistant said.
            }
        }

        private fun ingestUser(entry: JsonObject, offset: Long) {
            val raw = entry.string("content") ?: entry.string("text") ?: entry.string("message") ?: return
            val images = (entry["media"] as? JsonArray)
                ?.count { media ->
                    val mime = (media as? JsonObject)?.string("mime_type")
                    mime == null || mime.startsWith("image/")
                }
                ?: 0
            var text = stripHarnessXml(raw)
            if (images == 0 && SLASH_SETTING.containsMatchIn(text)) return
            if (text.isBlank() && images == 0) return
            text = clip(text)
            add(ChatItem.User(id(offset, partIndex++), text, images))
        }

        private fun ingestResponse(entry: JsonObject, offset: Long) {
            // A new response starts a new call batch. A result that never arrived under the previous batch is not
            // allowed to steal this batch's output.
            pending.clear()

            val thinking = entry.string("thinking")?.trim().orEmpty()
            if (thinking.isNotEmpty()) {
                add(ChatItem.Thought(id(offset, partIndex++), clip(thinking)))
            }

            val calls = entry["tool_calls"] as? JsonArray
            if (calls != null) {
                for (element in calls) {
                    val call = element as? JsonObject ?: continue
                    ingestCall(call, offset)
                }
            }

            val content = entry.string("content")?.trim().orEmpty()
            if (content.isNotEmpty()) {
                val cleaned = TRUNCATION_MARKER.replace(content, "\n…\n").trim()
                if (cleaned.isNotEmpty()) add(ChatItem.Assistant(id(offset, partIndex++), clip(cleaned)))
            }
        }

        private fun ingestCall(call: JsonObject, offset: Long) {
            val function = call["function"] as? JsonObject
            val name = call.string("name") ?: function?.string("name") ?: "tool"
            val arguments = call["args"] ?: call["arguments"] ?: call["input"] ?: function?.get("arguments")
            val input = parseArguments(arguments)
            val callId = call.string("id")?.takeIf { it.isNotBlank() }
            val itemId = id(offset, partIndex++)
            val tool = transcriptQuestion(itemId, name, input) ?: run {
                val title = toolTitle(name, input)
                val (action, changes) = toolFacts(name, input, title)
                ChatItem.Tool(
                    id = itemId,
                    toolId = callId,
                    name = name,
                    title = title,
                    output = "",
                    status = ChatToolStatus.Running,
                    action = action,
                    changes = changes,
                )
            }
            if (!add(tool)) return
            if (callId != null) {
                toolsById[callId] = items.lastIndex
            } else {
                pending.addLast(items.lastIndex)
            }
        }

        private fun ingestResult(entry: JsonObject) {
            val explicit = entry.string("tool_call_id") ?: entry.string("call_id") ?: entry.string("toolId")
            val index = if (explicit != null) {
                // An unknown id stays unknown: it is never paired with a different call.
                toolsById[explicit] ?: return
            } else {
                // Installed transcripts write one GENERIC per announced call, in call order.
                pending.removeFirstOrNull() ?: return
            }
            val content = entry.valueText("content") ?: entry.valueText("output") ?: ""
            val failed = entry.questionFailed()
            val error = entry.valueText("error").orEmpty()
            val output = stripGenericTimestamps(if (content.isNotBlank()) content else error)
            items[index] = when (val item = items[index]) {
                is ChatItem.Question -> {
                    val result = entry["result"] ?: entry["content"] ?: entry["output"]
                    item.finish(failed || error.isNotBlank(), if (result is JsonPrimitive) JsonPrimitive(output) else result)
                }
                is ChatItem.Tool -> item.copy(
                    output = clip(output),
                    status = if (entry.boolean("is_error") == true || entry.string("status").equals("ERROR", true))
                        ChatToolStatus.Failed else ChatToolStatus.Done,
                )
                else -> return
            }
        }

        private fun ingestError(entry: JsonObject, offset: Long) {
            val text = entry.valueText("error")
                ?: entry.valueText("content")
                ?: entry.valueText("message")
                ?: return
            if (text.isNotBlank()) addNotice(offset, ChatNoticeLevel.Error, ChatNoticeKind.Harness, text)
        }

        private fun ingestWarning(entry: JsonObject, offset: Long) {
            val text = entry.valueText("warning")
                ?: entry.valueText("content")
                ?: entry.valueText("message")
                ?: return
            if (text.isNotBlank()) addNotice(offset, ChatNoticeLevel.Warning, ChatNoticeKind.Harness, text)
        }

        private fun addNotice(offset: Long, level: ChatNoticeLevel, kind: ChatNoticeKind, detail: String? = null) {
            add(
                ChatItem.Notice(
                    id = id(offset, partIndex++),
                    level = level,
                    kind = kind,
                    detail = detail?.let { clip(it) },
                ),
            )
        }

        private fun add(item: ChatItem): Boolean {
            if (items.size >= MAX_MAPPED_ITEMS) return false
            items += item
            perLine[lineIndex] = perLine[lineIndex] + 1
            return true
        }

        private fun id(offset: Long, part: Int): Long = (offset * ITEMS_PER_LINE) + part
    }

    private companion object {
        const val ITEMS_PER_LINE: Int = 4096
        const val MAX_MAPPED_ITEMS: Int = 16_384
        const val MAX_TEXT_CHARS: Int = 8_000
        const val MAX_TITLE_CHARS: Int = 240

        val SLASH_SETTING: Regex = Regex("^/(?:model|effort)\\b", RegexOption.IGNORE_CASE)
        val TRUNCATION_MARKER: Regex = Regex("\\n?<truncated \\d+ bytes>\\n?")

        /** Harness XML injected into a user turn; it is context, not something the person wrote. */
        val HARNESS_TAG: Regex = Regex(
            "<(system-reminder|local-command-caveat|local-command-stdout|local-command-stderr|task-notification|" +
                "ADDITIONAL_METADATA|USER_SETTINGS_CHANGE|EXTREMELY_IMPORTANT|user_info|context)\\b[^>]*>" +
                "[\\s\\S]*?</\\1>",
            setOf(RegexOption.IGNORE_CASE),
        )
        val USER_REQUEST: Regex = Regex("<USER_REQUEST>\\s*([\\s\\S]*?)\\s*</USER_REQUEST>", RegexOption.IGNORE_CASE)

        /** Antigravity prepends these timestamps to GENERIC outputs; they are machinery, not the result. */
        val GENERIC_TIMESTAMP: Regex =
            Regex("^(?:Created At|Completed At):[^\\n]*\\n+", setOf(RegexOption.MULTILINE))

        fun stripGenericTimestamps(raw: String): String =
            raw.replace(GENERIC_TIMESTAMP, "").trim()

        fun stripHarnessXml(raw: String): String {
            var text = raw.replace(HARNESS_TAG, "")
            text = USER_REQUEST.find(text)?.groupValues?.get(1)
                // A clipped entry can end before the closing tag.
                ?: text.trimStart().removePrefix("<USER_REQUEST>")
            return text.replace(Regex("\\n{3,}"), "\n\n").trim()
        }

        fun parseArguments(value: JsonElement?): JsonObject? = when (value) {
            null, JsonNull -> null
            is JsonObject -> value
            is JsonPrimitive -> {
                val raw = value.takeIf { it.isString }?.content ?: return null
                if (raw.isBlank() || !raw.trimStart().startsWith("{")) {
                    null
                } else {
                    try {
                        Json.parseToJsonElement(raw) as? JsonObject
                    } catch (e: Exception) {
                        null
                    }
                }
            }

            else -> null
        }

        fun toolTitle(name: String, input: JsonObject?): String? {
            if (input == null) return name.takeIf { it.isNotBlank() }
            val filePath = input.string("file_path")
                ?: input.string("filePath")
                ?: input.string("Path")
                ?: input.string("AbsolutePath")
                ?: input.string("TargetFile")
                ?: input.string("target_file")
                ?: input.string("path")
                ?: input.string("Target")
            val pick = input.string("toolSummary")
                ?: input.string("description")
                ?: filePath?.substringAfterLast('/')
                ?: input.string("notebook_path")?.substringAfterLast('/')
                ?: input.string("CommandLine")
                ?: input.string("command")
                ?: input.string("cmd")
                ?: input.string("pattern")
                ?: input.string("Pattern")
                ?: input.string("query")
                ?: input.string("url")
                ?: input.string("skill")
            val short = pick?.split('\n')?.firstOrNull()?.replace(Regex("\\s+"), " ")?.trim()
            return short?.takeIf { it.isNotEmpty() }?.let { clip(it, MAX_TITLE_CHARS) } ?: transcriptToolTitle(name, input)
        }

        fun JsonObject.valueText(key: String): String? = when (val value = this[key]) {
            null, JsonNull -> null
            is JsonPrimitive -> value.takeIf { it.isString }?.content
            is JsonArray -> value.mapNotNull { part ->
                when (part) {
                    is JsonPrimitive -> part.takeIf { it.isString }?.content
                    is JsonObject -> part.string("text") ?: part.string("content")
                    else -> null
                }
            }.joinToString("\n").takeIf { it.isNotBlank() }

            is JsonObject -> value.string("text") ?: value.string("content")
            else -> null
        }

        fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        fun JsonObject.boolean(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.booleanOrNull

        /** Clips text for one block, keeping the start and never splitting a surrogate pair. */
        fun clip(text: String, max: Int = MAX_TEXT_CHARS): String {
            if (text.length <= max) return text
            var end = max - 1
            if (end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            return text.take(end) + "…"
        }
    }
}
