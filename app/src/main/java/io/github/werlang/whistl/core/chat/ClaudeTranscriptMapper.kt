package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The normalized conversation of one byte window, with how many items each line contributed.
 *
 * The reader uses [perLine] to decide how many oldest lines to drop without re-mapping once per line: a line whose
 * entries were filtered out, merged into an earlier item, or used to update a tool result contributes zero.
 *
 * @property items the conversation in file order.
 * @property perLine one count per input line, in the same order.
 */
internal data class MappedTranscript(
    val items: List<ChatItem>,
    val perLine: IntArray,
)

/**
 * Turns Claude Code's JSONL entries into the normalized [ChatItem] list (SPEC §2.5).
 *
 * The mapper is a pure fold over an ordered window of `(offset, line)` pairs: it keeps no state between calls, so the
 * same line at the same offset always produces the same item id. Only the public conversation is kept: sidechains,
 * harness reminders, reinjected context, local command noise, tool-result-only user entries and empty thinking are not
 * shown as messages. A user prompt that was queued while the agent worked is shown once, and the matching user entry
 * later does not duplicate it. A tool call and its result become one [ChatItem.Tool] associated by `tool_use_id`; a
 * result whose `tool_use` is outside the window is dropped, and a call that never receives one stays
 * [ChatToolStatus.Running].
 *
 * Every item's id derives from the absolute byte offset of its line and the index of the item inside that line:
 * `id = offset * 4096 + indexInLine`. A backward page therefore keeps the ids of the messages already on screen. An
 * assistant text merged from several entries with the same `message.id` keeps the id of its first part; a tool result
 * updates its tool item in place.
 *
 * Text is clipped to [MAX_TEXT_CHARS], so one enormous transcript entry cannot exhaust the phone. A malformed line (not
 * JSON, or not a JSON object) is skipped and never throws.
 */
internal class ClaudeTranscriptMapper {
    /**
     * Maps one window to the visible conversation.
     *
     * @param lines the complete lines, in file order, each at its absolute byte offset.
     * @return the items in order.
     */
    fun map(lines: List<ClaudeTranscriptLine>): List<ChatItem> = mapDetailed(lines).items

    /**
     * Maps one window and reports how many items each line contributed, for bounded oldest-line trimming.
     *
     * @param lines the complete lines, in file order.
     * @return the items and the per-line item counts.
     */
    fun mapDetailed(lines: List<ClaudeTranscriptLine>): MappedTranscript = run(Fold(lines.size), lines)

    /**
     * Maps the candidate lines of the prompt index. The script already checked the fields Claude Code writes after the
     * text, which the cut candidates no longer carry.
     *
     * @param lines the candidates, each cut short and closed again.
     * @param queued the queued prompts not delivered yet, kept by the caller from one block to the next.
     */
    fun mapIndex(lines: List<ClaudeTranscriptLine>, queued: MutableSet<String>): List<ChatItem> =
        run(Fold(lines.size, queued, indexing = true), lines).items

    private fun run(fold: Fold, lines: List<ClaudeTranscriptLine>): MappedTranscript {
        lines.forEachIndexed { lineIndex, line -> fold.ingest(lineIndex, line) }
        return MappedTranscript(items = fold.items.toList(), perLine = fold.perLine)
    }

    /** One mapper run. All state lives here and is discarded when the run ends. */
    private class Fold(
        private val lineCount: Int,
        private val queuedPrompts: MutableSet<String> = HashSet(),
        private val indexing: Boolean = false,
    ) {
        val items: MutableList<ChatItem> = ArrayList()
        val perLine: IntArray = IntArray(lineCount)

        private var lineIndex: Int = 0
        private val toolItems: HashMap<String, Int> = HashMap()
        private val assistantItems: HashMap<String, Int> = HashMap()

        /**
         * Ingests one line.
         *
         * @param index the line's index inside the window, used only for the per-line counts.
         * @param line the line and its absolute offset.
         */
        fun ingest(index: Int, line: ClaudeTranscriptLine) {
            if (line.bytes.isEmpty()) return
            lineIndex = index
            val entry = try {
                Json.parseToJsonElement(line.text) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return
            ingest(entry, line.offset)
        }

        private fun ingest(entry: JsonObject, offset: Long) {
            if (entry.boolean("isSidechain") == true) return
            val attachment = entry["attachment"] as? JsonObject
            val type = entry.string("type") ?: if (!indexing) null else if (attachment != null) "attachment" else "user"
            if (type == "attachment" && attachment != null) {
                ingestAttachment(attachment, offset)
                return
            }
            val content = (entry["message"] as? JsonObject)?.get("content")
            when (type) {
                "system" -> ingestSystem(entry, offset)
                "user" -> ingestUser(entry, content, offset)
                "assistant" -> ingestAssistant(entry, content, offset)
            }
        }

        /** A prompt queued while the agent was busy is a real human turn; the later user entry is its delivery. */
        private fun ingestAttachment(attachment: JsonObject, offset: Long) {
            if (attachment.string("type") != "queued_command") return
            val origin = (attachment["origin"] as? JsonObject)?.string("kind")
            if (origin != "human" && !indexing) return
            val prompt = attachment["prompt"] ?: return
            val images = if (prompt is JsonArray) prompt.count { (it as? JsonObject)?.string("type") == "image" } else 0
            val text = claudeUserText(if (prompt is JsonPrimitive) prompt.contentOrNull else textOf(prompt)) ?: return
            if (add(ChatItem.User(id(offset, 0), clip(text), images))) queuedPrompts += queueKey(text)
        }

        private fun ingestSystem(entry: JsonObject, offset: Long) {
            val subtype = entry.string("subtype")
            if (subtype == "compact_boundary") {
                addCompacted(offset)
                return
            }
            val level = entry.string("level")
            if (subtype == "api_error" || level == "warning" || level == "error") {
                val message = entry.valueText("error")
                    ?: entry.valueText("message")
                    ?: entry.valueText("content")
                    ?: return
                val tone = if (level == "warning") ChatNoticeLevel.Warning else ChatNoticeLevel.Error
                add(ChatItem.Notice(id(offset, 0), tone, ChatNoticeKind.Harness, clip(message)))
            }
        }

        private fun ingestUser(entry: JsonObject, content: JsonElement?, offset: Long) {
            if (entry.boolean("isCompactSummary") == true) {
                addCompacted(offset)
                return
            }
            val origin = (entry["origin"] as? JsonObject)?.string("kind")
                ?: (entry["turnOrigin"] as? JsonObject)?.string("kind")
            val plumbing = entry.boolean("isMeta") == true ||
                entry.string("promptSource") == "system" ||
                origin in HIDDEN_ORIGINS
            if (plumbing) {
                // A meta entry can still carry the tool results that belong to an earlier call.
                if (content is JsonArray) content.forEach { ingestToolResult(it, entry["toolUseResult"]) }
                return
            }
            val raw = when (content) {
                is JsonPrimitive -> content.takeIf { it.isString }?.content
                else -> textOf(content)
            }
            if (raw != null) {
                val stderr = LOCAL_STDERR.find(raw)?.groupValues?.getOrNull(1)?.trim()
                if (!stderr.isNullOrEmpty()) {
                    add(ChatItem.Notice(id(offset, 0), ChatNoticeLevel.Warning, ChatNoticeKind.CommandError, clip(stderr)))
                    return
                }
                if (raw.startsWith("[Request interrupted")) {
                    items.cancelPendingQuestions()
                    add(ChatItem.Notice(id(offset, 0), ChatNoticeLevel.Info, ChatNoticeKind.Interrupted))
                    return
                }
                val command = COMMAND_NAME.find(raw)?.groupValues?.getOrNull(1)?.trim()
                if (command != null && command.removePrefix("/") in SETTING_COMMANDS) {
                    val args = COMMAND_ARGS.find(raw)?.groupValues?.getOrNull(1)?.trim()
                    val detail = "/${command.removePrefix("/")}${if (args.isNullOrEmpty()) "" else " $args"}"
                    add(ChatItem.Notice(id(offset, 0), ChatNoticeLevel.Info, ChatNoticeKind.Command, clip(detail)))
                    return
                }
            }
            if (content is JsonPrimitive) {
                val text = claudeUserText(content.takeIf { it.isString }?.content) ?: return
                if (!queuedPrompts.remove(queueKey(text))) addUser(text, 0, offset, 0)
                return
            }
            if (content !is JsonArray) return
            var text = ""
            var images = 0
            var firstPart: Int? = null
            content.forEachIndexed { partIndex, part ->
                if (partIndex >= ITEMS_PER_LINE) return@forEachIndexed
                val obj = part as? JsonObject ?: return@forEachIndexed
                when (obj.string("type")) {
                    "tool_result" -> ingestToolResult(obj, entry["toolUseResult"])
                    "text" -> {
                        val partText = claudeUserText(obj.string("text")) ?: return@forEachIndexed
                        if (firstPart == null) firstPart = partIndex
                        text += if (text.isEmpty()) partText else "\n$partText"
                    }

                    "image" -> images++
                }
            }
            if (text.isEmpty()) return
            if (!queuedPrompts.remove(queueKey(text))) addUser(text, images, offset, firstPart ?: 0)
        }

        private fun ingestAssistant(entry: JsonObject, content: JsonElement?, offset: Long) {
            if (content !is JsonArray) return
            val messageId = (entry["message"] as? JsonObject)?.string("id")
            content.forEachIndexed { partIndex, part ->
                if (partIndex >= ITEMS_PER_LINE) return@forEachIndexed
                val obj = part as? JsonObject ?: return@forEachIndexed
                when (obj.string("type")) {
                    "text" -> {
                        val text = obj.string("text")?.trim().orEmpty()
                        if (text.isEmpty()) return@forEachIndexed
                        val lastIndex = items.lastIndex
                        val last = items.getOrNull(lastIndex)
                        if (last is ChatItem.Assistant && messageId != null && assistantItems[messageId] == lastIndex) {
                            items[lastIndex] = last.copy(text = clip(last.text + "\n\n" + text))
                        } else {
                            val item = ChatItem.Assistant(id(offset, partIndex), clip(text))
                            if (add(item) && messageId != null) assistantItems[messageId] = items.lastIndex
                        }
                    }

                    "thinking" -> {
                        // Redacted thinking is empty; only readable thinking becomes a row.
                        val thinking = obj.string("thinking")?.trim().orEmpty()
                        if (thinking.isNotEmpty()) {
                            add(ChatItem.Thought(id(offset, partIndex), clip(thinking)))
                        }
                    }

                    "tool_use" -> {
                        val toolId = obj.string("id")
                        val name = obj.string("name") ?: return@forEachIndexed
                        val input = obj["input"] as? JsonObject
                        val itemId = id(offset, partIndex)
                        val tool = transcriptQuestion(itemId, name, input) ?: run {
                            val title = toolTitle(name, input)
                            val (action, changes) = toolFacts(name, input, title)
                            ChatItem.Tool(
                                id = itemId,
                                toolId = toolId,
                                name = name,
                                title = title,
                                output = "",
                                status = ChatToolStatus.Running,
                                action = action,
                                changes = changes,
                            )
                        }
                        if (add(tool) && toolId != null) toolItems[toolId] = items.lastIndex
                    }
                }
            }
        }

        /** Updates the item at its call site, using Claude's structured answer metadata when present. */
        private fun ingestToolResult(part: JsonElement, metadata: JsonElement?) {
            val obj = part as? JsonObject ?: return
            if (obj.string("type") != "tool_result") return
            val toolId = obj.string("tool_use_id") ?: return
            val index = toolItems[toolId] ?: return
            val failed = obj.questionFailed()
            val content = obj["content"]
            items[index] = when (val item = items[index]) {
                is ChatItem.Question -> item.finish(failed, (metadata as? JsonObject)?.takeIf { "answers" in it } ?: content)
                is ChatItem.Tool -> item.copy(
                    output = clip(textOf(content)),
                    status = if (obj.boolean("is_error") == true) ChatToolStatus.Failed else ChatToolStatus.Done,
                )
                else -> return
            }
        }

        /** What matches a queued prompt to its delivery; index candidates are cut at different points of the same text. */
        private fun queueKey(text: String): String = if (indexing) text.take(INDEX_KEY_CHARS) else text

        private fun addUser(text: String, images: Int, offset: Long, partIndex: Int) {
            add(ChatItem.User(id(offset, partIndex), clip(text), images))
        }

        /** Adds the one compaction notice, unless the adjacent summary entry already produced it. */
        private fun addCompacted(offset: Long) {
            val last = items.lastOrNull()
            if (last is ChatItem.Notice && last.kind == ChatNoticeKind.Compacted) return
            add(ChatItem.Notice(id(offset, 0), ChatNoticeLevel.Info, ChatNoticeKind.Compacted))
        }

        /** Appends one item while the hard bound allows it; returns whether it was kept. */
        private fun add(item: ChatItem): Boolean {
            if (items.size >= MAX_MAPPED_ITEMS) return false
            items += item
            perLine[lineIndex] = perLine[lineIndex] + 1
            return true
        }

        /** The stable id of the item at [partIndex] inside the line starting at [offset]. */
        private fun id(offset: Long, partIndex: Int): Long = (offset * ITEMS_PER_LINE) + partIndex
    }

    private companion object {
        /** How many items one line can contribute before its id space overlaps the next line's. */
        const val ITEMS_PER_LINE: Int = 4096

        /** A hard item bound, even if one line carries thousands of content blocks. */
        const val MAX_MAPPED_ITEMS: Int = 16_384

        /** How much of a queued prompt the index compares; every candidate keeps at least this much. */
        const val INDEX_KEY_CHARS: Int = 256

        /** One entry's text is clipped here. */
        const val MAX_TEXT_CHARS: Int = 8_000

        /** User origins that are reinjections, not something the person typed. */
        val HIDDEN_ORIGINS: Set<String> = setOf(
            "task-notification",
            "task_notification",
            "auto-continuation",
            "auto_continuation",
            "peer",
        )

        /** Wrapper tags Claude Code puts around non-conversation user entries. */
        val HIDDEN_USER: Regex = Regex(
            "^\\s*<(system-reminder|local-command-stdout|local-command-stderr|local-command-caveat|" +
                "task-notification|bash-input|bash-stdout|bash-stderr)\\b",
        )

        val COMMAND_NAME: Regex = Regex("<command-name>([^<]*)</command-name>")
        val COMMAND_ARGS: Regex = Regex("<command-args>([^<]*)</command-args>")
        val LOCAL_STDERR: Regex = Regex("<local-command-stderr>([\\s\\S]*?)</local-command-stderr>", RegexOption.IGNORE_CASE)
        val SETTING_COMMANDS: Set<String> = setOf("model", "effort")

        /**
         * A user string as the person typed it, or `null` when it is harness plumbing or a wrapper this app filters.
         *
         * @param raw the user entry's text.
         * @return the visible prompt.
         */
        fun claudeUserText(raw: String?): String? {
            if (raw == null) return null
            if (HIDDEN_USER.containsMatchIn(raw)) return null
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("Caveat:")) return null
            if (trimmed.startsWith("[Request interrupted")) return null
            if (trimmed.startsWith("Base directory for this skill:")) return null
            if (trimmed.startsWith("This session is being continued from a previous conversation")) return null
            if (IMAGE_MARKER.matches(trimmed)) return null
            val command = COMMAND_NAME.find(trimmed)
            if (command != null) {
                val args = COMMAND_ARGS.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                val name = command.groupValues[1].trim()
                return "${if (name.startsWith("/")) name else "/$name"}${if (args.isNullOrEmpty()) "" else " $args"}"
            }
            return stripHarnessXml(trimmed).takeIf { it.isNotBlank() }
        }

        val IMAGE_MARKER: Regex = Regex("^\\[Image:\\s*source:[^\\]]+\\]\\s*$", RegexOption.IGNORE_CASE)

        /** Removes the known harness wrappers, leaving the text the person typed. */
        fun stripHarnessXml(text: String): String =
            text.replace(Regex("</?(?:system-reminder|local-command-[a-z]+|task-notification)[^>]*>"), "").trim()

        /** Flattens a content value: a string, or an array of text/image/tool parts. */
        fun textOf(value: JsonElement?): String = when (value) {
            null, JsonNull -> ""
            is JsonPrimitive -> value.takeIf { it.isString }?.content.orEmpty()
            is JsonArray -> value.mapNotNull { part ->
                when (part) {
                    is JsonPrimitive -> part.takeIf { it.isString }?.content
                    is JsonObject -> when (part.string("type")) {
                        "text" -> part.string("text")
                        "thinking" -> part.string("thinking")
                        else -> part.string("content")
                    }
                    else -> null
                }
            }.joinToString("\n")
            is JsonObject -> value.string("text") ?: value.string("content") ?: ""
        }

        /** The short subject the tool card shows: a command, a path, a pattern, or the harness description. */
        fun toolTitle(name: String, input: JsonObject?): String? {
            val candidates = listOf("command", "file_path", "path", "pattern", "url", "query")
            val value = candidates.firstNotNullOfOrNull { key -> input?.string(key)?.trim()?.takeIf { it.isNotEmpty() } }
            return value?.let { clip(it, 240) } ?: transcriptToolTitle(name, input)
        }

        /** Clips text for one block, keeping the start and never splitting a surrogate pair. */
        fun clip(text: String, max: Int = MAX_TEXT_CHARS): String {
            if (text.length <= max) return text
            var end = max - 1
            if (end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            return text.take(end) + "…"
        }

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.boolean(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.booleanOrNull

        private fun JsonObject.valueText(key: String): String? = when (val value = this[key]) {
            is JsonPrimitive -> if (value.isString) value.content else null
            is JsonObject -> value.string("message") ?: value.string("text")
            else -> null
        }
    }
}
