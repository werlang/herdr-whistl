package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** One poll request for the fixed OpenCode transcript command (SPEC §2.5, §5). */
internal data class OpenCodePollRequest(
    val title: String = "",
    val cwd: String? = null,
    val since: Long = 0L,
    val sinceSeq: Long = 0L,
    val limit: Int = OpenCodeTranscriptCommand.DEFAULT_LIMIT,
    val knownSessionId: String? = null,
    val minCreatedMs: Long = 0L,
    val untitled: Boolean = false,
    val strictTitle: Boolean = false,
)

/** One backward-page request for the fixed OpenCode transcript command. */
internal data class OpenCodeEarlierRequest(
    val sessionId: String,
    val beforeSeq: Long,
    val limit: Int = OpenCodeTranscriptCommand.DEFAULT_LIMIT,
)

/** The resolved state of one OpenCode poll. */
internal enum class OpenCodeTranscriptState {
    /** A session and its messages were returned. */
    Ready,

    /** No session matches the terminal's title and directory yet. */
    NoSession,

    /** The database is in WAL mode but its sidecars are absent; a read would create them. */
    Wal,

    /** The database file does not exist. */
    Missing,

    /** The machine reported no `HOME`, so `~/.local/share/opencode` cannot be expanded. */
    NoHome,

    /** The command produced a fixed error (for example a broken SQLite database). */
    Error,

    /** The output was not the command's document. */
    Malformed,
}

/**
 * One row of `session_message` as the command returned it.
 *
 * @property seq the message sequence inside the session.
 * @property type the row type (`user`, `assistant`, `idle`, `compaction`, …).
 * @property timeUpdated the row's update time, used as the incremental cursor.
 * @property data the parsed JSON payload, or `null` for a row whose JSON is corrupt.
 * @property size the original payload's UTF-8 length, before any clipping.
 * @property fingerprint a short hash of the original payload, so a clipped row that changed is still noticed.
 */
internal data class OpenCodeMessage(
    val seq: Long,
    val type: String,
    val timeUpdated: Long,
    val data: JsonElement?,
    val size: Long,
    val fingerprint: String,
)

/**
 * One parsed command document.
 *
 * @property state what the command could resolve.
 * @property sessionId the selected session, when one was selected.
 * @property sessionTitle the selected session's own title.
 * @property directory the selected session's working directory.
 * @property messages the returned rows, oldest first.
 * @property hasEarlier whether older rows remain.
 * @property more whether the output cap stopped before every changed row was sent.
 * @property since the update-time half of the next poll's continuation key.
 * @property sinceSeq the sequence half of the next poll's continuation key.
 */
internal data class OpenCodeTranscriptFrame(
    val state: OpenCodeTranscriptState,
    val sessionId: String? = null,
    val sessionTitle: String? = null,
    val directory: String? = null,
    val messages: List<OpenCodeMessage> = emptyList(),
    val hasEarlier: Boolean = false,
    val more: Boolean = false,
    val since: Long = 0L,
    val sinceSeq: Long = 0L,
)

/**
 * The fixed `machine.exec` command that reads an OpenCode session from its SQLite store (SPEC §2.5, §5).
 *
 * The Python body is an asset and is constant; the argv builders only append separate positional parameters.
 * Values are bound with `?` in fixed statements, so a title or directory carrying quotes, `%`, `_` or SQL keywords is
 * data, never SQL. The command is read-only: `mode=ro`, a WAL database without sidecars is refused before SQLite can
 * create them, and nothing is written on the machine.
 */
internal object OpenCodeTranscriptCommand {
    /** The most bytes one call may return (256 KiB). */
    const val MAX_BYTES: Int = 256 * 1024

    /** The newest rows an initial poll asks for. */
    const val DEFAULT_LIMIT: Int = 20

    /** The most prompts one index page asks for. */
    const val INDEX_LIMIT: Int = 200

    /** The asset path of the fixed Python body. */
    const val ASSET_PATH: String = "chat/opencode-transcript.py"

    /** The database path the command expands with the remote `HOME`. */
    const val DB_PATH: String = "~/.local/share/opencode/opencode.db"

    /**
     * The fixed `sh` trampoline. The program that `machine.exec` spawns is `sh`, which exists even when the interpreter
     * does not, so an absent `python3` is a real exit 127 from a started process rather than hc's `spawn_failed` RPC
     * before an `ExecResult` exists. `$@` is this body followed by the separate positional values; nothing is assembled
     * from user input.
     */
    const val TRAMPOLINE: String =
        "command -v python3 >/dev/null 2>&1 || exit 127; exec python3 -I -c \"\$@\""

    /** The synthetic `$0` of the trampoline; `$@` starts at the Python body, so it is never forwarded to Python. */
    const val TRAMPOLINE_LABEL: String = "whistl-opencode"

    /** The one-line probe that confirms a missing interpreter instead of a broken script. */
    const val PROBE_SCRIPT: String = "command -v python3 >/dev/null 2>&1 || exit 127"

    private val SESSION_ID: Regex = Regex("^ses_[A-Za-z0-9]{1,128}$")
    private const val MAX_TEXT_ARGUMENT: Int = 4096

    /**
     * Whether [sessionId] has the exact `ses_…` shape OpenCode uses, before it is placed in an API path.
     *
     * @param sessionId the session id reported by the transcript reader.
     */
    fun isValidSessionId(sessionId: String): Boolean = SESSION_ID.matches(sessionId)

    /**
     * Builds the argv for one poll.
     *
     * @param script the fixed Python body, read from [ASSET_PATH] by the app.
     * @param request the values to bind.
     * @return an argv array for `machine.exec`.
     * @throws IllegalArgumentException when the title or directory contains NUL, or a numeric value is out of range.
     */
    fun pollArgv(script: String, request: OpenCodePollRequest): List<String> {
        requireText(request.title, "title")
        requireText(request.cwd.orEmpty(), "cwd")
        require(request.since >= 0L) { "since must be non-negative" }
        require(request.sinceSeq >= 0L) { "sinceSeq must be non-negative" }
        require(request.minCreatedMs >= 0L) { "minCreatedMs must be non-negative" }
        val known = request.knownSessionId.orEmpty()
        if (known.isNotEmpty()) require(SESSION_ID.matches(known)) { "known session id is not valid" }
        val limit = request.limit.coerceIn(0, 1_000)
        return listOf(
            "sh",
            "-c",
            TRAMPOLINE,
            TRAMPOLINE_LABEL,
            script,
            DB_PATH,
            "poll",
            request.title,
            request.cwd.orEmpty(),
            request.since.toString(),
            request.sinceSeq.toString(),
            limit.toString(),
            known,
            request.minCreatedMs.toString(),
            if (request.untitled) "1" else "0",
            if (request.strictTitle) "1" else "0",
        )
    }

    /**
     * Builds the argv for one backward page.
     *
     * @throws IllegalArgumentException when the session id is not `ses_…` or the cutoff is not positive.
     */
    fun earlierArgv(script: String, request: OpenCodeEarlierRequest): List<String> {
        require(SESSION_ID.matches(request.sessionId)) { "session id is not valid" }
        require(request.beforeSeq > 0L) { "beforeSeq must be positive" }
        val limit = request.limit.coerceIn(1, 1_000)
        return listOf(
            "sh",
            "-c",
            TRAMPOLINE,
            TRAMPOLINE_LABEL,
            script,
            DB_PATH,
            "earlier",
            request.sessionId,
            request.beforeSeq.toString(),
            limit.toString(),
        )
    }

    /**
     * Builds the argv for one forward page that starts at a row.
     *
     * @throws IllegalArgumentException when the session id is not `ses_…` or the position is negative.
     */
    fun fromArgv(script: String, sessionId: String, firstSeq: Long): List<String> =
        forwardArgv(script, "from", sessionId, firstSeq, DEFAULT_LIMIT)

    /**
     * Builds the argv for one page of prompts after a row.
     *
     * @throws IllegalArgumentException when the session id is not `ses_…` or the position is negative.
     */
    fun indexArgv(script: String, sessionId: String, afterSeq: Long, limit: Int = INDEX_LIMIT): List<String> =
        forwardArgv(script, "index", sessionId, afterSeq, limit)

    private fun forwardArgv(script: String, mode: String, sessionId: String, seq: Long, limit: Int): List<String> {
        require(SESSION_ID.matches(sessionId)) { "session id is not valid" }
        require(seq >= 0L) { "seq must be non-negative" }
        return listOf(
            "sh",
            "-c",
            TRAMPOLINE,
            TRAMPOLINE_LABEL,
            script,
            DB_PATH,
            mode,
            sessionId,
            seq.toString(),
            limit.coerceIn(1, 1_000).toString(),
        )
    }

    /** The argv of the interpreter probe: one fixed `sh` statement, no database and no user value. */
    fun probeArgv(): List<String> = listOf("sh", "-c", PROBE_SCRIPT, TRAMPOLINE_LABEL)

    /**
     * Parses one command document. Never throws: unexpected output is [OpenCodeTranscriptState.Malformed].
     *
     * @param stdout the command's standard output.
     */
    fun parse(stdout: String): OpenCodeTranscriptFrame {
        val element = try {
            Json.parseToJsonElement(stdout.trim())
        } catch (e: Exception) {
            return OpenCodeTranscriptFrame(OpenCodeTranscriptState.Malformed)
        }
        val root = element as? JsonObject ?: return OpenCodeTranscriptFrame(OpenCodeTranscriptState.Malformed)
        return when (root.string("state")) {
            "ok" -> parseReady(root)
            "nosession" -> OpenCodeTranscriptFrame(
                OpenCodeTranscriptState.NoSession,
                since = root.long("since") ?: 0L,
                sinceSeq = root.long("since_seq") ?: 0L,
            )
            "wal" -> OpenCodeTranscriptFrame(OpenCodeTranscriptState.Wal)
            "missing" -> OpenCodeTranscriptFrame(OpenCodeTranscriptState.Missing)
            "nohome" -> OpenCodeTranscriptFrame(OpenCodeTranscriptState.NoHome)
            "error" -> OpenCodeTranscriptFrame(OpenCodeTranscriptState.Error)
            else -> OpenCodeTranscriptFrame(OpenCodeTranscriptState.Malformed)
        }
    }

    /**
     * The TUI title without its `OC | ` prefix.
     *
     * @param raw the terminal's dynamic title, or `null`.
     * @return the session title, or `null` when the title carries none.
     */
    fun tuiTitle(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        val prefix = Regex("^OC\\s*\\|\\s*", RegexOption.IGNORE_CASE).find(text) ?: return null
        val session = text.substring(prefix.range.last + 1).trim()
        return session.takeIf { it.isNotEmpty() }
    }

    /** A reliable title signal; arbitrary terminal titles do not establish a session transition. */
    fun titleSignal(raw: String?): String? = when {
        isPlaceholderTitle(raw) -> "OpenCode"
        else -> tuiTitle(raw)?.let { "OC | $it" }
    }

    /** Whether the raw TUI title denotes its home screen or an untitled session. */
    fun isPlaceholderTitle(raw: String?): Boolean = raw?.trim() == "OpenCode"

    private fun parseReady(root: JsonObject): OpenCodeTranscriptFrame {
        val session = root["session"] as? JsonObject
        val id = session?.string("id")
        if (id != null && !SESSION_ID.matches(id)) return OpenCodeTranscriptFrame(OpenCodeTranscriptState.Malformed)
        val rows = root["messages"] as? JsonArray ?: JsonArray(emptyList())
        val messages = ArrayList<OpenCodeMessage>(rows.size)
        for (row in rows) {
            val objectRow = row as? JsonObject ?: continue
            val seq = objectRow.long("seq") ?: continue
            if (seq < 0L) continue
            val data = objectRow["data"]
            messages += OpenCodeMessage(
                seq = seq,
                type = objectRow.string("type").orEmpty(),
                timeUpdated = objectRow.long("time_updated") ?: 0L,
                data = data?.takeUnless { it is JsonNull },
                size = objectRow.long("size") ?: 0L,
                fingerprint = objectRow.string("h").orEmpty(),
            )
        }
        return OpenCodeTranscriptFrame(
            state = OpenCodeTranscriptState.Ready,
            sessionId = id,
            sessionTitle = session?.string("title"),
            directory = session?.string("directory"),
            messages = messages,
            hasEarlier = objectRowBoolean(root, "has_earlier"),
            more = objectRowBoolean(root, "more"),
            since = root.long("since") ?: 0L,
            sinceSeq = root.long("since_seq") ?: 0L,
        )
    }

    private fun objectRowBoolean(root: JsonObject, key: String): Boolean =
        (root[key] as? JsonPrimitive)?.booleanOrNull == true

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun requireText(value: String, name: String) {
        require(value.length <= MAX_TEXT_ARGUMENT) { "$name is too long" }
        require('\u0000' !in value) { "$name must not contain NUL" }
    }
}
