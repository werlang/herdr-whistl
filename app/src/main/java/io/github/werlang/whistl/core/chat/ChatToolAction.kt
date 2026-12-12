package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What a tool call does, independent of the harness that named it. The Chat words a call by its action ("Ran 1 command",
 * "Changed 2 files") and counts only edits in a turn's change summary (SPEC §2.5). The sets below are the agent-chat
 * mod's, so a call reads the same on the desktop and on the phone.
 */
enum class ChatToolAction {
    /** Reads a file. */
    Read,

    /** Lists a directory. */
    List,

    /** Writes or edits files; the only action whose changes a turn summary counts. */
    Edit,

    /** Runs a shell command. */
    Command,

    /** Searches the local code (grep, glob). */
    CodeSearch,

    /** Searches or fetches the web. */
    Search,

    /** Starts a sub-agent. */
    Agent,

    /** Writes the agent's plan or to-do list. */
    Plan,

    /** Anything else, including MCP tools this table does not know. */
    Other,
}

/**
 * A call's action and the files it names as changed.
 *
 * @property action what the call does.
 * @property changedFiles the files an edit names, deduplicated in first-seen order; empty for any other action.
 */
data class ChatToolClassification(val action: ChatToolAction, val changedFiles: List<String>)

private val READ_NAMES = setOf("read", "read_file", "view", "view_file", "view_file_outline", "view_code_item", "cat", "read_resource")
private val LIST_NAMES = setOf("ls", "list", "list_dir", "list_directory", "list_resources")
private val AGENT_NAMES = setOf("task", "agent", "spawn_agent", "subagent", "invoke_subagent", "delegate", "browser_subagent")
private val PLAN_NAMES = setOf(
    "todowrite", "todo_write", "update_plan", "updateplan", "write_todos", "task_boundary", "exitplanmode",
)
private val EDIT_NAMES = setOf(
    "edit", "write", "create", "update", "multiedit", "notebookedit", "write_file", "edit_file", "write_to_file",
    "replace_file_content", "multi_replace_file_content", "apply_patch", "patch",
)
private val COMMAND_NAMES = setOf(
    "bash", "run", "exec", "exec_command", "write_stdin", "run_command", "terminal", "shell", "managetask", "manage_task",
)
private val CODE_SEARCH_NAMES = setOf("grep", "glob", "search", "grep_search", "find_by_name", "codebase_search", "file_search")
private val SEARCH_NAMES = setOf("webfetch", "websearch", "search_web", "fetch", "read_url_content")

// Titles, for a mapper that knows only the text a harness printed. Each word must end there (\b), as in the mod.
private val EDIT_TITLE = Regex("^(?:Edit|Edited|Write|MultiEdit|Patch|NotebookEdit)\\b", RegexOption.IGNORE_CASE)
private val COMMAND_TITLE = Regex("^(?:Ran|Running|Bash|Exec|Run|Terminal|Shell)\\b", RegexOption.IGNORE_CASE)
private val READ_TITLE = Regex("^(?:Read|View|Cat|Explored)\\b", RegexOption.IGNORE_CASE)
private val LIST_TITLE = Regex("^(?:LS|List|Listed)\\b", RegexOption.IGNORE_CASE)
private val CODE_SEARCH_TITLE = Regex("^(?:Grep|Glob|Search|Searched code|Find)\\b", RegexOption.IGNORE_CASE)
private val SEARCH_TITLE = Regex("^(?:WebFetch|WebSearch|Fetch|Searched the web)\\b", RegexOption.IGNORE_CASE)

private val PATCH_FILE = Regex("^\\*\\*\\*\\s+(?:Update|Add|Delete)\\s+File:\\s+(.+)$", RegexOption.MULTILINE)
private val TITLE_FILE_LIST = Regex("^(?:Edit|Edited|Updated|Created|Write)\\s+\\d+\\s+files?\\s*\\(([^)]+)\\)", RegexOption.IGNORE_CASE)
private val TITLE_FILE = Regex("^(?:Edit|Edited|Write|MultiEdit|Patch|NotebookEdit)\\s*(?:·\\s*|\\s+)([\\w\\-./\\\\]+)", RegexOption.IGNORE_CASE)
private val COUNT_ONLY = Regex("^\\d+$")
private val PLUS_COUNT = Regex("^\\+\\d+$")

/**
 * Classifies a call by its name and, when the name is unknown, by its title.
 *
 * @param name the tool name as the harness wrote it.
 * @param input the call's input, when the mapper has one; it names the files an edit changes.
 * @param title the human-readable subject, for a mapper that knows only text.
 */
fun classifyTool(name: String, input: JsonObject? = null, title: String? = null): ChatToolClassification {
    val action = actionOf(name.trim().lowercase(), title?.trim().orEmpty())
    val changed = if (action == ChatToolAction.Edit) extractChangedFiles(input, title) else emptyList()
    return ChatToolClassification(action, changed)
}

private fun actionOf(name: String, title: String): ChatToolAction = when {
    name in EDIT_NAMES -> ChatToolAction.Edit
    name in COMMAND_NAMES -> ChatToolAction.Command
    name in READ_NAMES -> ChatToolAction.Read
    name in LIST_NAMES -> ChatToolAction.List
    name in CODE_SEARCH_NAMES -> ChatToolAction.CodeSearch
    name in SEARCH_NAMES -> ChatToolAction.Search
    name in AGENT_NAMES -> ChatToolAction.Agent
    name in PLAN_NAMES -> ChatToolAction.Plan
    title.isEmpty() -> ChatToolAction.Other
    EDIT_TITLE.containsMatchIn(title) -> ChatToolAction.Edit
    COMMAND_TITLE.containsMatchIn(title) -> ChatToolAction.Command
    READ_TITLE.containsMatchIn(title) -> ChatToolAction.Read
    LIST_TITLE.containsMatchIn(title) -> ChatToolAction.List
    CODE_SEARCH_TITLE.containsMatchIn(title) -> ChatToolAction.CodeSearch
    SEARCH_TITLE.containsMatchIn(title) -> ChatToolAction.Search
    else -> ChatToolAction.Other
}

/**
 * The files an edit names: its path keys, its `files`/`paths` lists and the files of an `apply_patch` envelope; failing
 * those, the file a title such as `Edit · src/a.kt` or `Edited 2 files (a.kt, b.kt)` names.
 */
fun extractChangedFiles(input: JsonObject?, title: String?): List<String> {
    val files = mutableListOf<String>()
    if (input != null) {
        for (key in listOf("file_path", "filePath", "path", "Path", "notebook_path", "target_file", "TargetFile")) {
            input.scalarAt(key)?.takeIf { it.isNotEmpty() }?.let { files += it }
        }
        for (key in listOf("files", "paths")) {
            (input[key] as? JsonArray)?.forEach { element -> (element as? JsonPrimitive)?.content?.let { files += it } }
        }
        input.stringAt("patch")?.let { patch -> PATCH_FILE.findAll(patch).forEach { files += it.groupValues[1].trim() } }
    }
    if (files.isEmpty() && !title.isNullOrBlank()) {
        val list = TITLE_FILE_LIST.find(title)
        if (list != null) {
            for (part in list.groupValues[1].split('·', ',')) {
                val cleaned = part.trim().replace(PLUS_COUNT, "")
                if (cleaned.isNotEmpty() && !COUNT_ONLY.matches(cleaned) && ' ' !in cleaned) files += cleaned
            }
        } else {
            TITLE_FILE.find(title)?.groupValues?.get(1)?.let { file ->
                if (!COUNT_ONLY.matches(file)) files += file
            }
        }
    }
    return files.filter { it.isNotEmpty() }.distinct()
}

/** A scalar input value as text, so a numeric or boolean value is named as the mod's `String(...)` would. */
private fun JsonObject.scalarAt(key: String): String? {
    val value = this[key] as? JsonPrimitive ?: return null
    return if (value is JsonNull) null else value.content
}

/**
 * A call's action and per-file changes, decided once when a mapper builds the [ChatItem.Tool]: the input is not kept on
 * the item (a whole-file write would otherwise sit in memory for every poll), only what the Chat draws from it.
 *
 * @param name the tool name.
 * @param input the call's input, or `null` for a mapper that has only text.
 * @param title the call's title.
 * @return the action and, for an edit, its per-file changes including files named without their text.
 */
fun toolFacts(name: String, input: JsonObject?, title: String?): Pair<ChatToolAction, List<ChatFileChange>> {
    val classified = classifyTool(name, input, title)
    if (classified.action != ChatToolAction.Edit) return classified.action to emptyList()
    return classified.action to callChanges(input, classified.changedFiles)
}
