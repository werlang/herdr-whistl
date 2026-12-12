package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The normalized conversation of one Codex byte window, with how many items each line contributed.
 *
 * @property items the conversation in file order.
 * @property perLine one count per input line, in the same order.
 */
internal data class CodexMappedTranscript(
    val items: List<ChatItem>,
    val perLine: IntArray,
)

/**
 * Turns Codex rollout JSONL entries into the normalized [ChatItem] list (SPEC §2.5).
 *
 * The mapper is a pure fold over an ordered window of `(offset, line)` pairs, so the same line at the same offset always
 * produces the same item id. It reads the `event_msg` / `item_completed` stream Codex writes on current installations:
 * user prompts, agent messages, reasoning, command executions and the other completed items. The `response_item`
 * `message` and `reasoning` entries are mirrors of those items and are never shown again.
 *
 * Tool calls and their results are associated by id. The current `event_msg` stream carries a command's output inline
 * with its call, so `response_item` calls named `exec`/`exec_command` are its mirror and are never shown a second time.
 * Other `function_call`/`custom_tool_call` entries and their `_output` results are paired by `call_id`, including
 * interleaved calls; an agent activity whose id is a `call_…` id is the mirror of such a call and is left to the call
 * stream. A result whose call is outside the window is dropped, and a call without a result stays
 * [ChatToolStatus.Running]. This policy depends on the tool family, not on which other items happen to be in the
 * current byte window, so growing or paging the window does not make an independent tool disappear.
 *
 * Item ids follow the same rule as the Claude reader: `id = line byte offset * 4096 + index inside the line`. A
 * backwards page therefore keeps every id already on screen.
 */
internal class CodexTranscriptMapper {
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
    fun mapDetailed(lines: List<ClaudeTranscriptLine>): CodexMappedTranscript {
        val documents = lines.map { line -> parse(line) }
        val fold = Fold(lines.size)
        documents.forEachIndexed { index, document -> document?.let { fold.ingest(index, it, lines[index].offset) } }
        return CodexMappedTranscript(items = fold.items.toList(), perLine = fold.perLine)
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
        private val tools: HashMap<String, Int> = HashMap()

        fun ingest(index: Int, entry: JsonObject, offset: Long) {
            lineIndex = index
            when (entry.string("type")) {
                "event_msg" -> ingestEvent(entry["payload"] as? JsonObject ?: return, offset)
                "response_item" -> ingestResponse(entry["payload"] as? JsonObject ?: return, offset)
            }
        }

        private fun ingestEvent(payload: JsonObject, offset: Long) {
            when (payload.string("type")) {
                "item_completed" -> (payload["item"] as? JsonObject)?.let { ingestItem(it, offset) }
                "context_compacted" -> addNotice(offset, ChatNoticeLevel.Info, ChatNoticeKind.Compacted)
                "turn_aborted" -> {
                    items.cancelPendingQuestions()
                    addNotice(offset, ChatNoticeLevel.Info, ChatNoticeKind.Interrupted)
                }
                "warning" -> {
                    val text = payload.valueText("message") ?: payload.valueText("text") ?: return
                    if (text.isNotBlank()) addNotice(offset, ChatNoticeLevel.Warning, ChatNoticeKind.Harness, text)
                }

                "error", "stream_error" -> {
                    val text = payload.valueText("message")
                        ?: (payload["error"] as? JsonObject)?.valueText("message")
                        ?: payload.valueText("text")
                        ?: return
                    if (text.isNotBlank()) addNotice(offset, ChatNoticeLevel.Error, ChatNoticeKind.Harness, text)
                }
            }
        }

        private fun ingestItem(item: JsonObject, offset: Long) {
            when (item.string("type")) {
                "UserMessage" -> ingestUser(item, offset)
                "AgentMessage" -> {
                    val text = codexMessageText(item["content"] ?: item["text"]).trim()
                    if (text.isNotEmpty()) add(ChatItem.Assistant(id(offset, 0), clip(text)))
                }

                "Reasoning" -> {
                    val summary = item["summary_text"]
                    val summaryText = when (summary) {
                        is JsonArray -> summary.joinToString("\n") { outputText(it) }
                        else -> codexMessageText(summary)
                    }.trim()
                    val text = summaryText.ifEmpty {
                        codexMessageText(item["content"] ?: item["text"]).trim()
                    }
                    if (text.isNotEmpty()) add(ChatItem.Thought(id(offset, 0), clip(text)))
                }

                "CommandExecution" -> addEventTool(offset, commandTool(item))
                "FileChange" -> addEventTool(offset, fileChangeTool(item))
                "McpToolCall" -> {
                    val tool = mcpTool(item)
                    val question = transcriptQuestion(id(offset, 0), tool.name, item["arguments"] as? JsonObject)
                    if (question == null) {
                        addEventTool(offset, tool)
                    } else {
                        val index = tools[tool.toolId]
                        val failed = tool.status == ChatToolStatus.Failed
                        val result = item["result"]
                        if (index == null && add(question.finish(failed, result))) {
                            tool.toolId?.let { tools[it] = items.lastIndex }
                        } else if (index != null) {
                            val pending = items[index] as? ChatItem.Question ?: return
                            items[index] = pending.finish(failed, result)
                        }
                    }
                }
                "ImageView" -> addEventTool(offset, imageTool(item))
                "CollabAgentToolCall", "SubAgentActivity" -> {
                    // These events mirror a response_item call when their id is the call id; the call stream owns that
                    // family so the id and result stay stable as the window grows. Other activity ids are standalone.
                    if (item.string("id")?.startsWith("call_") != true) addEventTool(offset, agentTool(item))
                }
            }
        }

        private fun ingestUser(item: JsonObject, offset: Long) {
            val content = item["content"] ?: item["text"]
            val raw = codexMessageText(content)
            val images = if (content is JsonArray) {
                content.count { part -> (part as? JsonObject)?.string("type")?.lowercase() in IMAGE_TYPES }
            } else {
                0
            }
            if (raw.isNotBlank() && HARNESS_BLOCK.containsMatchIn(raw) && images == 0) return
            var text = if (raw.isBlank()) "" else stripHarnessXml(raw)
            if (text.isBlank() && images == 0) return
            if (images == 0 && text.startsWith("/model")) return
            val leading = LEADING_IMAGE.find(text)
            if (leading != null && IMAGE_MARKER.containsMatchIn(text.substring(leading.value.length))) {
                text = text.substring(leading.value.length).trim()
            }
            if (text.isBlank() && images == 0) return
            add(ChatItem.User(id(offset, 0), clip(text), images))
        }

        /**
         * Reads the non-mirrored `response_item` call stream: call/result pairing by `call_id`, independent of the other
         * lines in the window.
         */
        private fun ingestResponse(payload: JsonObject, offset: Long) {
            when (payload.string("type")) {
                "function_call", "custom_tool_call" -> ingestCall(payload, offset)
                "function_call_output", "custom_tool_call_output" -> ingestResult(payload)
            }
        }

        private fun ingestCall(payload: JsonObject, offset: Long) {
            val callId = payload.string("call_id") ?: payload.string("id") ?: return
            if (tools.containsKey(callId)) return
            val name = payload.string("name") ?: "tool"
            // Installed rollouts do not share a CommandExecution id with the response call_id; the tool family is the
            // verified mirror key, so no cross-id assumption is made.
            if (name.lowercase() in EVENT_MIRROR_TOOLS) return
            val arguments = payload["arguments"] ?: payload["input"]
            val raw = (arguments as? JsonPrimitive)?.takeIf { it.isString }?.content
            val input = (arguments as? JsonObject) ?: parseObject(raw)
            val failed = payload.questionFailed()
            val itemId = id(offset, 0)
            val question = transcriptQuestion(itemId, name, input)
            val tool = if (question != null) {
                if (failed) question.finish(failed = true) else question
            } else {
                val title = toolTitle(name, input, raw)
                // A patch call's FileChange event carries the same edit; counting both would double it, so the lines
                // come from the event alone, as in the agent-chat mod (which reads only the events).
                val (action, changes) = toolFacts(name, input, title)
                ChatItem.Tool(
                    id = itemId,
                    toolId = callId,
                    name = name,
                    title = title,
                    output = "",
                    status = if (payload.string("status")?.lowercase() in FAILED_STATUSES) ChatToolStatus.Failed else ChatToolStatus.Running,
                    action = action,
                    changes = if (action == ChatToolAction.Edit) emptyList() else changes,
                )
            }
            if (add(tool)) tools[callId] = items.lastIndex
        }

        private fun ingestResult(payload: JsonObject) {
            val callId = payload.string("call_id") ?: return
            val index = tools[callId] ?: return
            val output = payload["output"]
            val failed = payload.string("status")?.lowercase() in FAILED_STATUSES || payload.boolean("is_error") == true
            items[index] = when (val item = items[index]) {
                is ChatItem.Question -> item.finish(
                    payload.questionFailed() || outputText(output) == REQUEST_CANCELLED,
                    output ?: payload["result"],
                )
                is ChatItem.Tool -> item.copy(
                    output = clip(outputText(output)),
                    status = if (failed) ChatToolStatus.Failed else ChatToolStatus.Done,
                )
                else -> return
            }
        }

        private fun commandTool(item: JsonObject): ChatItem.Tool {
            val exit = (item["exit_code"] as? JsonPrimitive)?.intOrNull
            val status = when {
                exit != null -> if (exit == 0) ChatToolStatus.Done else ChatToolStatus.Failed
                item.string("status")?.lowercase() in FAILED_STATUSES -> ChatToolStatus.Failed
                item.string("status")?.lowercase() in DONE_STATUSES -> ChatToolStatus.Done
                else -> ChatToolStatus.Running
            }
            return ChatItem.Tool(
                id = 0L,
                toolId = item.string("id"),
                name = "exec_command",
                title = commandTitle(item["command"]),
                output = clip(outputText(item["aggregated_output"] ?: item["output"])),
                status = status,
            )
        }

        private fun fileChangeTool(item: JsonObject): ChatItem.Tool {
            val changes = codexFileChanges(item["changes"])
            val paths = changes.mapNotNull { (it as? JsonObject)?.string("path") }
            val title = paths.firstOrNull()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            // The diffs stay in the input only long enough to count lines per file.
            val input = JsonObject(mapOf("paths" to JsonArray(paths.map { JsonPrimitive(it) }), "changes" to changes))
            val (action, counted) = toolFacts("apply_patch", input, title)
            // A failed or declined patch changed nothing, so its turn summary leaves it out.
            val failed = item.string("status")?.lowercase().let { it in FAILED_STATUSES || it == "declined" }
            return ChatItem.Tool(
                id = 0L,
                toolId = item.string("id"),
                name = "apply_patch",
                title = title,
                output = clip(outputText(item["diff"] ?: item["output"])),
                status = if (failed) ChatToolStatus.Failed else ChatToolStatus.Done,
                action = action,
                changes = counted,
            )
        }

        private fun mcpTool(item: JsonObject): ChatItem.Tool {
            val name = item.string("tool") ?: item.string("name") ?: "mcp"
            val input = item["arguments"] as? JsonObject
            val failed = item["error"] != null && item["error"] !is JsonNull
            val title = toolTitle(name, input, null)
            val (action, changes) = toolFacts(name, input, title)
            return ChatItem.Tool(
                id = 0L,
                toolId = item.string("id"),
                name = name,
                title = title,
                output = clip(if (failed) outputText(item["error"]) else outputText(item["result"])),
                status = if (failed) ChatToolStatus.Failed else ChatToolStatus.Done,
                action = action,
                changes = changes,
            )
        }

        private fun imageTool(item: JsonObject): ChatItem.Tool = ChatItem.Tool(
            id = 0L,
            toolId = item.string("id"),
            name = "view",
            title = item.string("path")?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
            output = "",
            status = ChatToolStatus.Done,
        )

        private fun agentTool(item: JsonObject): ChatItem.Tool {
            val name = item.string("tool") ?: "agent"
            val title = item.string("kind")
                ?: item.string("agent_path")
                ?: item.string("target")
                ?: item.string("description")
            return ChatItem.Tool(
                id = 0L,
                toolId = item.string("id"),
                name = name,
                title = title?.let { clip(it, 240) },
                output = "",
                status = ChatToolStatus.Done,
            )
        }

        /** Adds an event tool with the id of its own line; its output came with the item. */
        private fun addEventTool(offset: Long, tool: ChatItem.Tool) {
            val positioned = tool.copy(id = id(offset, 0))
            if (add(positioned)) {
                val toolId = positioned.toolId
                if (toolId != null && !tools.containsKey(toolId)) tools[toolId] = items.lastIndex
            }
        }

        private fun addNotice(offset: Long, level: ChatNoticeLevel, kind: ChatNoticeKind, detail: String? = null) {
            add(
                ChatItem.Notice(
                    id = id(offset, 0),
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

        private fun id(offset: Long, partIndex: Int): Long = (offset * ITEMS_PER_LINE) + partIndex
    }

    private companion object {
        const val ITEMS_PER_LINE: Int = 4096
        const val MAX_MAPPED_ITEMS: Int = 16_384
        const val MAX_TEXT_CHARS: Int = 8_000

        val EVENT_TOOLS: Set<String> = setOf(
            "CommandExecution",
            "FileChange",
            "McpToolCall",
            "ImageView",
            "CollabAgentToolCall",
            "SubAgentActivity",
        )

        val DONE_STATUSES: Set<String> = setOf("completed", "done", "success", "succeeded")
        /** response_item names whose tool is already represented by an event_msg item. */
        val EVENT_MIRROR_TOOLS: Set<String> = setOf("exec", "exec_command", "apply_patch")
        val FAILED_STATUSES: Set<String> = setOf("failed", "error", "errored", "cancelled", "canceled")
        const val REQUEST_CANCELLED: String = "request_user_input was cancelled before receiving a response"
        val IMAGE_TYPES: Set<String> = setOf("image", "local_image", "input_image")

        /** A user entry that is entirely harness context, never something the person typed. */
        val HARNESS_BLOCK: Regex = Regex(
            "^\\s*<(environment_context|permissions instructions|INSTRUCTIONS|app-context|user_instructions)\\b",
            RegexOption.IGNORE_CASE,
        )

        val HARNESS_TAG: Regex = Regex(
            "<(system-reminder|local-command-[a-z]+|task-notification|ADDITIONAL_METADATA|USER_SETTINGS_CHANGE|" +
                "EXTREMELY_IMPORTANT|user_info|context)\\b[^>]*>[\\s\\S]*?</\\1>",
            setOf(RegexOption.IGNORE_CASE),
        )

        val LEADING_IMAGE: Regex = Regex("^((?:\\[Image #\\d+\\]\\s*)+)")
        val IMAGE_MARKER: Regex = Regex("\\[Image #\\d+\\]")

        /** Codex's message content: a string, or parts whose `type` is Text/text/input_text/output_text. */
        fun codexMessageText(value: JsonElement?): String = when (value) {
            null, JsonNull -> ""
            is JsonPrimitive -> value.takeIf { it.isString }?.content.orEmpty()
            is JsonArray -> value.mapNotNull { part ->
                when (part) {
                    is JsonPrimitive -> part.takeIf { it.isString }?.content
                    is JsonObject -> when (part.string("type")) {
                        "Text", "text", "input_text", "output_text" -> part.string("text")
                        else -> null
                    }

                    else -> null
                }
            }.joinToString("\n")
            is JsonObject -> value.string("text") ?: value.string("content") ?: ""
        }

        fun outputText(value: JsonElement?): String = when (value) {
            null, JsonNull -> ""
            is JsonPrimitive -> value.takeIf { it.isString }?.content.orEmpty()
            is JsonArray -> value.mapNotNull { part ->
                when (part) {
                    is JsonPrimitive -> part.takeIf { it.isString }?.content
                    is JsonObject -> part.string("text") ?: part.string("content")
                    else -> null
                }
            }.joinToString("\n")
            is JsonObject -> value.string("text") ?: value.string("content") ?: ""
        }

        fun parseObject(raw: String?): JsonObject? {
            if (raw.isNullOrBlank() || !raw.trimStart().startsWith("{")) return null
            return try {
                Json.parseToJsonElement(raw) as? JsonObject
            } catch (e: Exception) {
                null
            }
        }

        /** The command behind one `CommandExecution`: a string, or the shell script when Codex wraps one. */
        fun commandTitle(command: JsonElement?): String? {
            val text = when (command) {
                is JsonPrimitive -> command.takeIf { it.isString }?.content
                is JsonArray -> {
                    val parts = command.mapNotNull { (it as? JsonPrimitive)?.takeIf { part -> part.isString }?.content }
                    if (parts.size >= 3 && parts[0].substringAfterLast('/').let { it == "sh" || it == "bash" || it == "zsh" } &&
                        parts[1] in SHELL_FLAGS
                    ) {
                        parts[2]
                    } else {
                        parts.joinToString(" ")
                    }
                }

                else -> null
            }?.trim().orEmpty()
            return text.takeIf { it.isNotEmpty() }?.let { clip(it, 240) }
        }

        fun toolTitle(name: String, input: JsonObject?, raw: String?): String? {
            val candidates = listOf("command", "cmd", "file_path", "path", "pattern", "url", "query")
            val value = input?.let { objectValue ->
                candidates.firstNotNullOfOrNull { key -> objectValue.string(key)?.trim()?.takeIf { it.isNotEmpty() } }
            }
            return value?.let { clip(it, 240) } ?: transcriptToolTitle(name, input, raw) ?: name.takeIf { it.isNotBlank() }
        }

        fun stripHarnessXml(raw: String): String {
            var text = raw.replace(HARNESS_TAG, "")
            USER_REQUEST.find(text)?.let { text = it.groupValues[1] }
            return text.replace(Regex("\\n{3,}"), "\n\n").trim()
        }

        val USER_REQUEST: Regex = Regex("<USER_REQUEST>\\s*([\\s\\S]*?)\\s*</USER_REQUEST>", RegexOption.IGNORE_CASE)
        val SHELL_FLAGS: Set<String> = setOf("-lc", "-c", "-l")

        /** Clips text for one block, keeping the start and never splitting a surrogate pair. */
        fun clip(text: String, max: Int = MAX_TEXT_CHARS): String {
            if (text.length <= max) return text
            var end = max - 1
            if (end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            return text.take(end) + "…"
        }

        fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        fun JsonObject.boolean(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.booleanOrNull

        fun JsonObject.valueText(key: String): String? = when (val value = this[key]) {
            is JsonPrimitive -> if (value.isString) value.content else null
            is JsonObject -> value.string(key) ?: value.string("text")
            else -> null
        }
    }
}
