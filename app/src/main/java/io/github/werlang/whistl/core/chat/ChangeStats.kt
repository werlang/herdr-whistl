package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Lines added and removed per file by edit tools, read from their inputs, so a reply can say "Edited 3 files +42 −7" the
 * way a code review summary does (SPEC §2.5). Every harness records edits differently; each shape below is one of them.
 * A port of the agent-chat mod's change-stats.js: the numbers must match it, so the two surfaces agree about one turn.
 */

/**
 * What one tool call, or one turn, changed in one file.
 *
 * @property file the path as the harness wrote it.
 * @property added lines added; 0 when the input did not carry the text.
 * @property removed lines removed; 0 when the input did not carry the text.
 */
data class ChatFileChange(val file: String, val added: Int, val removed: Int)

/** Lines added and removed between two texts. */
data class LineDelta(val added: Int, val removed: Int)

/** Totals across the files of a turn. */
data class ChangeTotals(val files: Int, val added: Int, val removed: Int)

/** Lines of [text]: a trailing newline ends the last line, it does not start another. */
private fun lines(text: String?): List<String> {
    if (text.isNullOrEmpty()) return emptyList()
    val split = text.split("\n")
    return if (split.last().isEmpty()) split.dropLast(1) else split
}

/**
 * Lines removed from [before] and added in [after], ignoring lines both keep. A multiset difference rather than an LCS:
 * edits are small, and a moved line counted as unchanged is fine for a summary.
 */
fun lineDelta(before: String, after: String): LineDelta {
    val remaining = HashMap<String, Int>()
    for (line in lines(before)) remaining[line] = (remaining[line] ?: 0) + 1
    var added = 0
    for (line in lines(after)) {
        val left = remaining[line] ?: 0
        if (left > 0) remaining[line] = left - 1 else added++
    }
    return LineDelta(added = added, removed = remaining.values.sum())
}

private val HUNK = Regex("^@@ -\\d+(?:,(\\d+))? \\+\\d+(?:,(\\d+))? @@")
private val ENVELOPE_FILE = Regex("^\\*\\*\\*\\s+(?:Update|Add|Delete)\\s+File:\\s+(.+)$")
private val AB_PREFIX = Regex("^[ab]/")

/** A unified-diff header's file: `a/`/`b/` and a `diff -u` timestamp removed; `null` for `/dev/null`. */
private fun headerFile(rest: String): String? {
    val name = rest.split("\t")[0].trim()
    return if (name == "/dev/null") null else name.replace(AB_PREFIX, "")
}

/**
 * Per-file counts from a unified diff or an `apply_patch` envelope (`*** Update File: path`). A unified diff's header is a
 * `--- old` line followed by a `+++ new` line, and only outside a hunk: inside one, `--- a SQL comment` or a Markdown
 * `---` rule is content. A deleted file (`+++ /dev/null`) counts under its old name.
 *
 * @param patch the diff or envelope.
 * @param fallbackFile the file when the diff names none.
 */
fun patchChanges(patch: String, fallbackFile: String = ""): List<ChatFileChange> {
    val byFile = LinkedHashMap<String, IntArray>()
    var file = fallbackFile
    fun entry(): IntArray? {
        if (file.isEmpty()) return null
        return byFile.getOrPut(file) { IntArray(2) }
    }
    val all = lines(patch)
    val envelope = all.any { it.startsWith("*** Begin Patch") }
    // Lines left in the current hunk, from its `@@ -a,b +c,d @@` header.
    var oldLeft = 0
    var newLeft = 0
    var i = 0
    while (i < all.size) {
        val line = all[i]
        val hunk = HUNK.find(line)
        if (hunk != null) {
            oldLeft = hunk.groups[1]?.value?.toInt() ?: 1
            newLeft = hunk.groups[2]?.value?.toInt() ?: 1
            i++
            continue
        }
        val inHunk = oldLeft > 0 || newLeft > 0
        if (inHunk) {
            when {
                line.startsWith("-") -> oldLeft--
                line.startsWith("+") -> newLeft--
                !line.startsWith("\\") -> {
                    oldLeft--
                    newLeft--
                }
            }
        }
        val named = ENVELOPE_FILE.find(line)
        if (named != null) {
            file = named.groupValues[1].trim()
            entry()
            i++
            continue
        }
        if (line.startsWith("***") || line.startsWith("@@")) {
            i++
            continue
        }
        val next = all.getOrNull(i + 1)
        if (!envelope && !inHunk && line.startsWith("--- ") && next != null && next.startsWith("+++ ")) {
            file = headerFile(next.substring(4)) ?: headerFile(line.substring(4)) ?: file
            entry()
            i += 2
            continue
        }
        if (line.startsWith("+")) {
            entry()?.let { it[0]++ }
        } else if (line.startsWith("-")) {
            entry()?.let { it[1]++ }
        }
        i++
    }
    return byFile.map { (name, counts) -> ChatFileChange(name, counts[0], counts[1]) }
}

/** The value at [key] when it is a JSON string. */
internal fun JsonObject.stringAt(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The first of [keys] that holds a string, even an empty one, as the mod's `str(...)` does. */
private fun JsonObject?.firstString(vararg keys: String): String? {
    if (this == null) return null
    return keys.firstNotNullOfOrNull { stringAt(it) }
}

/**
 * What one tool call changed, per file, from its input. Empty when the input does not say (a shell command that edits
 * files, a tool from an unknown harness).
 *
 * @param input the call's input as the harness wrote it.
 * @param changedFiles the files the classification named, used when the input names none.
 */
fun toolChanges(input: JsonObject?, changedFiles: List<String> = emptyList()): List<ChatFileChange> {
    val file = input.firstString(
        "file_path", "filePath", "path", "Path", "TargetFile", "target_file", "notebook_path",
    )?.takeIf { it.isNotEmpty() } ?: changedFiles.firstOrNull().orEmpty()

    // Codex: `FileChange` items, one entry per file: a diff, or the whole content of a file it added or deleted.
    val codex = input?.get("changes") as? JsonArray
    if (codex != null) {
        val out = mutableListOf<ChatFileChange>()
        for (element in codex) {
            val change = element as? JsonObject ?: continue
            val path = change.stringAt("path")?.takeIf { it.isNotEmpty() } ?: continue
            val diff = change.stringAt("diff")
            val content = change.stringAt("content")
            if (diff != null) {
                // The diff is about this path, whatever its header calls it ("b/x.js").
                val counted = patchChanges(diff, path)
                out += ChatFileChange(path, counted.sumOf { it.added }, counted.sumOf { it.removed })
            } else if (content != null) {
                val n = lines(content).size
                val deleted = change.stringAt("type") == "delete"
                out += ChatFileChange(path, if (deleted) 0 else n, if (deleted) n else 0)
            }
        }
        if (out.isNotEmpty()) return mergeChanges(out)
    }
    val envelope = input?.stringAt("input")?.takeIf { raw -> raw.lineSequence().any { it.startsWith("*** Begin Patch") } }
    // An empty string is absent, as the mod's truthiness test treats it: the tool's old/new text still counts.
    val patch = (input.firstString("patch", "diff") ?: envelope)?.takeIf { it.isNotEmpty() }
    if (patch != null) return patchChanges(patch, file)
    if (file.isEmpty()) return emptyList()

    // Claude Code MultiEdit; OpenCode's and Antigravity's multi-chunk edits.
    val chunks = (input?.get("edits") as? JsonArray) ?: (input?.get("ReplacementChunks") as? JsonArray)
    if (chunks != null) {
        var added = 0
        var removed = 0
        for (element in chunks) {
            val chunk = element as? JsonObject
            val d = lineDelta(
                chunk.firstString("old_string", "oldString", "TargetContent").orEmpty(),
                chunk.firstString("new_string", "newString", "ReplacementContent").orEmpty(),
            )
            added += d.added
            removed += d.removed
        }
        return listOf(ChatFileChange(file, added, removed))
    }

    val before = input.firstString("old_string", "oldString", "TargetContent")
    val after = input.firstString("new_string", "newString", "ReplacementContent")
    if (before != null || after != null) {
        val d = lineDelta(before.orEmpty(), after.orEmpty())
        return listOf(ChatFileChange(file, d.added, d.removed))
    }

    // A whole-file write: every line is new (what it replaced is not recorded).
    val content = input.firstString("content", "CodeContent", "contents")
    if (content != null) return listOf(ChatFileChange(file, lines(content).size, 0))
    return emptyList()
}

/** Adds up changes to the same file, keeping first-seen order. */
fun mergeChanges(changes: List<ChatFileChange>): List<ChatFileChange> {
    val byFile = LinkedHashMap<String, ChatFileChange>()
    for (c in changes) {
        val prev = byFile[c.file]
        byFile[c.file] = if (prev == null) c else prev.copy(added = prev.added + c.added, removed = prev.removed + c.removed)
    }
    return byFile.values.toList()
}

/**
 * What one edit call changed, per file, including the files it named without their text, at +0 −0, so the counts list
 * matches the changed-file chips. This is the per-call half of the mod's `summarizeChanges`; the failure filter is applied
 * per turn ([summarizeChanges]), because a call's status arrives after its input.
 */
fun callChanges(input: JsonObject?, changedFiles: List<String>): List<ChatFileChange> {
    val counted = toolChanges(input, changedFiles)
    val seen = counted.mapTo(HashSet()) { it.file }
    return mergeChanges(counted + changedFiles.filter { it !in seen }.map { ChatFileChange(it, 0, 0) })
}

/** What a run of tool calls changed, per file. Failed calls changed nothing; only edits count. */
fun summarizeChanges(tools: List<ChatItem.Tool>): List<ChatFileChange> =
    mergeChanges(tools.filter { it.action == ChatToolAction.Edit && it.status != ChatToolStatus.Failed }.flatMap { it.changes })

/** Totals across files. */
fun changeTotals(changes: List<ChatFileChange>): ChangeTotals =
    ChangeTotals(files = changes.size, added = changes.sumOf { it.added }, removed = changes.sumOf { it.removed })

/**
 * Codex `FileChange.changes` normalized to the `{path, type, diff, content}` entries [toolChanges] reads: a rollout writes
 * either a list of entries or an object keyed by path, and a diff as `unified_diff` or `diff`.
 *
 * @param changes the item's `changes` value.
 * @return the entries, in the rollout's order.
 */
fun codexFileChanges(changes: JsonElement?): JsonArray {
    val entries: List<Pair<String?, JsonObject?>> = when (changes) {
        is JsonArray -> changes.map { (it as? JsonObject)?.stringAt("path") to (it as? JsonObject) }
        is JsonObject -> changes.entries.map { (path, value) -> path to (value as? JsonObject) }
        else -> emptyList()
    }
    return JsonArray(
        entries.mapNotNull { (path, change) ->
            if (path.isNullOrEmpty() || change == null) return@mapNotNull null
            val map = LinkedHashMap<String, JsonElement>()
            map["path"] = JsonPrimitive(path)
            (change.stringAt("type") ?: (change["kind"] as? JsonObject)?.stringAt("type"))?.let { map["type"] = JsonPrimitive(it) }
            (change.stringAt("unified_diff") ?: change.stringAt("diff"))?.let { map["diff"] = JsonPrimitive(it) }
            change.stringAt("content")?.let { map["content"] = JsonPrimitive(it) }
            JsonObject(map)
        },
    )
}
