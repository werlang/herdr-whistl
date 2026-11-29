package io.github.werlang.whistl.core.chat

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The thread-id grammar Codex puts in a rollout name and the app accepts. */
internal val CodexSessionId: Regex = Regex("^[A-Za-z0-9-]{1,128}$")

/** A thread id Codex accepts after `resume`, as the CLI prints it in `codex resume <uuid>`. */
internal val CodexResumeId: Regex =
    Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** A rollout path relative to `$CODEX_HOME/sessions`, exactly as Codex writes it. */
internal val CodexRolloutPath: Regex =
    Regex("^[0-9]{4}/[0-9]{2}/[0-9]{2}/rollout-[A-Za-z0-9._:+-]{1,200}\\.jsonl$")

/**
 * The part of a Codex rollout's first line the chat needs (SPEC §2.5, §5).
 *
 * @property sessionId `payload.id`, the thread id also embedded in the rollout name.
 * @property cwd the session's working directory as recorded, when present.
 * @property createdMs the session timestamp in epoch milliseconds, or `0` when it could not be read.
 * @property parentThreadId a child rollout's `parent_thread_id`, when present.
 * @property sourceIsObject whether `payload.source` is the object Codex writes for spawned agents.
 * @property threadSource `payload.thread_source` (`user`, `subagent`, …), when present.
 * @property sourceIsExec whether `payload.source` is the string `"exec"` of a non-interactive `codex exec` run. Such a
 *   rollout is never chosen by the time/cwd fallback, because a run in the same cwd says nothing about the terminal.
 */
internal data class CodexSessionMeta(
    val sessionId: String,
    val cwd: String?,
    val createdMs: Long,
    val parentThreadId: String?,
    val sourceIsObject: Boolean,
    val threadSource: String?,
    val sourceIsExec: Boolean = false,
) {
    /** Whether this rollout belongs to an agent spawned by another Codex thread, not to the terminal itself. */
    val isSubagent: Boolean
        get() = parentThreadId != null || sourceIsObject || threadSource == "subagent"

    companion object {
        private val SessionJson = Json { ignoreUnknownKeys = true }

        /**
         * Parses one rollout `session_meta` line.
         *
         * Only the shape observed in installed rollouts is accepted: a `session_meta` object with `payload.id` (or the
         * older `payload.session_id`) and an optional `payload.cwd`. A malformed or unrelated line gives `null`.
         *
         * @param bytes the first line's bytes, or `null`.
         * @return the parsed metadata, or `null`.
         */
        fun parse(bytes: ByteArray?): CodexSessionMeta? {
            if (bytes == null || bytes.isEmpty()) return null
            val root = try {
                SessionJson.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return null
            if (root.string("type") != "session_meta") return null
            val payload = root["payload"] as? JsonObject ?: return null
            val id = (payload.string("id") ?: payload.string("session_id"))
                ?.takeIf { CodexSessionId.matches(it) }
                ?: return null
            val parent = payload["parent_thread_id"]
                ?.let { it as? JsonPrimitive }
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotBlank() }
            val source = payload["source"]
            val timestamp = payload.string("timestamp") ?: root.string("timestamp")
            return CodexSessionMeta(
                sessionId = id,
                cwd = payload.string("cwd"),
                createdMs = timestampMs(timestamp),
                parentThreadId = parent,
                sourceIsObject = source is JsonObject,
                threadSource = payload.string("thread_source"),
                sourceIsExec = payload.string("source") == "exec",
            )
        }

        /**
         * The creation time embedded in a rollout file name, `rollout-yyyy-MM-ddTHH-mm-ss-<id>.jsonl`.
         *
         * @param relPath the path relative to the sessions directory.
         * @return epoch milliseconds in UTC, or `0` when the name is not a timestamped rollout.
         */
        fun createdFromPath(relPath: String): Long {
            val name = relPath.substringAfterLast('/')
            if (!name.startsWith("rollout-") || name.length < 27) return 0L
            return try {
                LocalDateTime.parse(name.substring(8, 27), FILE_STAMP)
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            } catch (e: Exception) {
                0L
            }
        }

        private fun timestampMs(value: String?): Long {
            if (value.isNullOrBlank()) return 0L
            return try {
                Instant.parse(value).toEpochMilli()
            } catch (e: Exception) {
                try {
                    java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli()
                } catch (e2: Exception) {
                    0L
                }
            }
        }

        private val FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}

/**
 * One discovered Codex conversation: the rollout path and the identity needed to choose it.
 *
 * @property relPath path relative to `$CODEX_HOME/sessions`.
 * @property sessionId the thread id from the first line.
 * @property cwd the exact cwd recorded in the rollout.
 * @property createdMs the session timestamp, or the rollout name's timestamp when the line has none.
 * @property mtimeMs the rollout's modification time, or `0` when the machine could not report it.
 * @property size the rollout's size.
 * @property openByPid whether the terminal's foreground PID held this rollout open during discovery.
 * @property sourceIsExec whether the rollout is a non-interactive `codex exec` run, which the time/cwd fallback skips.
 */
internal data class CodexSessionRef(
    val relPath: String,
    val sessionId: String,
    val cwd: String,
    val createdMs: Long,
    val mtimeMs: Long,
    val size: Long,
    val openByPid: Boolean,
    val sourceIsExec: Boolean = false,
)

/**
 * The result of choosing among discovered rollouts.
 *
 * [Found] is the only state that may be read. [Missing] means no rollout matched, and [Ambiguous] means more than one
 * matched equally well; the reader waits instead of guessing, because reading another workspace's or a subagent's
 * conversation is worse than showing nothing.
 */
internal sealed interface CodexLocation {
    data class Found(val session: CodexSessionRef) : CodexLocation
    data object Missing : CodexLocation
    data object Ambiguous : CodexLocation
}

/**
 * Chooses the rollout of the terminal's current Codex conversation (SPEC §2.5).
 *
 * A rollout held open by the terminal's foreground PID is the strongest hint: the process itself names the rollout it
 * is writing, so `/clear` and a resumed thread are followed even under the same PID, and a stale `codex resume` argv
 * snapshot cannot pull the reader back to an older descriptor. Without that hint the loaded conversation is kept; a
 * cached rollout is not replaced by a stranger in the same cwd just because it was written later. Only the first
 * discovery consults an announced `codex resume <uuid>`, even for an old rollout, and it must still name the terminal's
 * exact cwd. Otherwise a rollout must have been created no earlier than the terminal (with a small clock skew), which
 * excludes old rollouts from other terminals and from subagents. A non-interactive `codex exec` rollout is never chosen
 * by that time/cwd fallback: it is eligible only through the open descriptor, the loaded conversation or an explicit
 * resume, so the terminal's own TUI rollout is not hidden by a run in the same cwd. Among equally plausible rollouts
 * the locator returns [CodexLocation.Ambiguous] rather than picking one, and a window the command cut short is
 * ambiguous too instead of trusting its single candidate.
 */
internal object CodexSessionLocator {
    /** How far a session timestamp may sit before the terminal's creation time and still belong to it. */
    const val TIME_SKEW_MS: Long = 5_000L

    /** Two rollouts this close together cannot be told apart. */
    const val TIE_MS: Long = 1_000L

    /**
     * @param candidates every rollout the locate command returned.
     * @param cwd the terminal's exact working directory.
     * @param createdMs the terminal's creation time, or `0` when the core did not report one.
     * @param resumeId the thread id Codex announced in argv, or `null`.
     * @param current the rollout currently read, or `null` on the first locate.
     * @param windowTruncated whether the command stopped at its candidate limit before every exact-cwd rollout.
     * @return the chosen session, or why none could be chosen.
     */
    fun choose(
        candidates: List<CodexCandidate>,
        cwd: String,
        createdMs: Long,
        resumeId: String?,
        current: CodexSessionRef?,
        windowTruncated: Boolean = false,
    ): CodexLocation {
        val refs = candidates
            .asSequence()
            .filter { it.meta?.isSubagent != true }
            .mapNotNull { it.toSessionRef() }
            .filter { it.cwd == cwd }
            .distinctBy { it.relPath }
            .toList()

        // The process's own open rollout outranks every timestamp heuristic and even a stale resume announcement.
        // Several open rollouts all belong to this PID, so the newest one is the conversation it is writing now
        // (`/clear` may keep the previous one open); the argv snapshot is not allowed to prefer an older descriptor.
        val hinted = refs.filter { it.openByPid }
        if (hinted.isNotEmpty()) return uniqueBest(hinted)

        if (current != null) {
            // The loaded conversation survives a stale argv snapshot: `codex resume <old>` stays in argv after the
            // terminal moved to a newer conversation, so consulting the resume first could revert the screen.
            val known = refs.firstOrNull { it.relPath == current.relPath && it.sessionId == current.sessionId }
            return if (known != null) CodexLocation.Found(known) else CodexLocation.Missing
        }

        if (!resumeId.isNullOrBlank()) {
            val named = refs.filter { it.sessionId.equals(resumeId, ignoreCase = true) }
            return when (named.size) {
                0 -> CodexLocation.Missing
                1 -> CodexLocation.Found(named.single())
                else -> CodexLocation.Ambiguous
            }
        }

        // Only here is a non-interactive `codex exec` run excluded: by time alone it cannot be told from the terminal's
        // own conversation, and it would make the TUI session ambiguous.
        var eligible = refs.filterNot { it.sourceIsExec }
        if (createdMs > 0L) {
            eligible = eligible.filter { it.createdMs >= createdMs - TIME_SKEW_MS }
        }
        return when {
            eligible.isEmpty() -> CodexLocation.Missing
            eligible.size > 1 -> CodexLocation.Ambiguous
            // The window ended at the candidate limit, so the rollout it reported may not be the only plausible one.
            windowTruncated -> CodexLocation.Ambiguous
            else -> CodexLocation.Found(eligible.single())
        }
    }

    /** The most recently written rollout, unless the top two are too close to tell apart. */
    private fun uniqueBest(candidates: List<CodexSessionRef>): CodexLocation {
        val ordered = candidates.sortedWith(
            compareByDescending<CodexSessionRef> { it.mtimeMs }
                .thenByDescending { it.createdMs }
                .thenBy { it.relPath },
        )
        val best = ordered.first()
        val next = ordered.getOrNull(1) ?: return CodexLocation.Found(best)
        val clearlyNewer = best.mtimeMs - next.mtimeMs >= TIE_MS
        val clearlyLater = best.createdMs - next.createdMs >= TIE_MS
        return if (clearlyNewer || clearlyLater) CodexLocation.Found(best) else CodexLocation.Ambiguous
    }
}

/** The `codex resume <uuid>` announcement in a terminal's argv. */
internal object CodexCommandLine {
    /**
     * The thread id a Codex command line explicitly resumes, when there is exactly one.
     *
     * @param argv the terminal's or foreground process's arguments.
     * @return the lowercase thread id, or `null` when the command does not name one unambiguously.
     */
    fun resumeId(argv: List<String>): String? {
        val index = argv.indexOfFirst { isCodex(it) }
        if (index < 0) return null
        val ids = LinkedHashSet<String>()
        for (position in (index + 1) until argv.size) {
            if (argv[position] != "resume" && argv[position] != "--resume") continue
            val value = argv.getOrNull(position + 1) ?: continue
            if (CodexResumeId.matches(value)) ids += value.lowercase()
        }
        return ids.singleOrNull()
    }

    private fun isCodex(program: String): Boolean {
        val name = program.substringAfterLast('/').lowercase()
        return name == "codex" || name == "codex.exe"
    }
}

/**
 * One rollout returned by the locate command, with its raw first line still to be parsed.
 *
 * @property openByPid whether the terminal's foreground PID held this rollout open during discovery.
 */
internal data class CodexCandidate(
    val relPath: String,
    val mtimeMs: Long,
    val size: Long,
    val meta: CodexSessionMeta?,
    val openByPid: Boolean = false,
) {
    /** The validated session identity, or `null` when the first line did not carry one or the cwd is missing. */
    fun toSessionRef(): CodexSessionRef? {
        val parsed = meta ?: return null
        val directory = parsed.cwd ?: return null
        if (directory.isEmpty()) return null
        val created = parsed.createdMs.takeIf { it > 0L } ?: CodexSessionMeta.createdFromPath(relPath)
        return CodexSessionRef(
            relPath = relPath,
            sessionId = parsed.sessionId,
            cwd = directory,
            createdMs = created,
            mtimeMs = mtimeMs,
            size = size,
            openByPid = openByPid,
            sourceIsExec = parsed.sourceIsExec,
        )
    }
}
