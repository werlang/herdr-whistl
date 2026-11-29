package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.domain.Terminal

/** The UUID Antigravity uses as a conversation directory name. */
internal val AntigravitySessionId: Regex =
    Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/**
 * One discovered Antigravity conversation.
 *
 * @property relPath the transcript path relative to `~/.gemini/antigravity-cli/brain`.
 * @property sessionId the conversation UUID, also the directory name.
 * @property createdMs the transcript's birth time, or `0` when the host did not report one.
 * @property mtimeMs the transcript's modification time, or `0` when it could not be read.
 * @property size the transcript's size in bytes.
 */
internal data class AntigravitySessionRef(
    val relPath: String,
    val sessionId: String,
    val createdMs: Long,
    val mtimeMs: Long,
    val size: Long,
)

/**
 * The result of choosing among the located conversations.
 *
 * [Found] is the only state that may be read. [Missing] means no conversation matched, and [Ambiguous] means more than one
 * matched equally well; the reader waits instead of guessing, because reading another terminal's conversation is worse
 * than showing nothing.
 */
internal sealed interface AntigravityLocation {
    data class Found(val session: AntigravitySessionRef) : AntigravityLocation
    data object Missing : AntigravityLocation
    data object Ambiguous : AntigravityLocation
}

/**
 * Chooses the Antigravity conversation of one terminal (SPEC §2.5).
 *
 * A conversation the foreground PID holds open comes first (a presence lock, a conversation database or a brain file):
 * the process itself names the conversation it is writing now, so a switch under the same PID is followed. Next is the
 * conversation already loaded, which stays even after the descriptor that confirmed it disappears, so a static resume
 * argument cannot revert the reader. A resume UUID in argv is process-start information — the kernel argv normally does
 * not change after `/resume` in the TUI — so it only decides the first locate when no stronger evidence exists. Only
 * then does the verified fallback apply: a root `conversation_summaries.db` entry must name the terminal's exact
 * decoded workspace URI and the transcript's birth time must not precede the terminal. Two equally strong open
 * descriptors, or two equally plausible conversations, are [AntigravityLocation.Ambiguous] instead of a guess.
 */
internal object AntigravitySessionLocator {
    /** How far a transcript birth time may sit before the terminal's creation time and still belong to it. */
    const val TIME_SKEW_MS: Long = 5_000L

    /** Two transcripts this close together cannot be told apart. */
    const val TIE_MS: Long = 1_000L

    /**
     * @param candidates every candidate the locate command returned.
     * @param createdMs the terminal's creation time, or `0` when the core did not report one.
     * @param current the conversation currently loaded, or `null` on the first locate.
     * @param sessionHint the UUID the terminal's own process names, or `null`.
     * @param windowTruncated whether the metadata fallback stopped at its candidate cap.
     * @return the chosen conversation, or why none could be chosen.
     */
    fun choose(
        candidates: List<AntigravityCandidate>,
        createdMs: Long,
        current: AntigravitySessionRef?,
        sessionHint: String?,
        windowTruncated: Boolean = false,
    ): AntigravityLocation {
        val refs = candidates
            .asSequence()
            .filter { AntigravitySessionId.matches(it.sessionId) }
            .distinctBy { it.relPath }
            .toList()

        // An open descriptor names the conversation the process is writing now. Two different open sessions of the
        // same strength are ambiguous; the already loaded one wins only when it is one of them, never by mtime.
        val opened = refs.filter { it.openByPid }
        if (opened.isNotEmpty()) {
            val knownOpen = current?.let { loaded ->
                opened.firstOrNull { it.relPath == loaded.relPath }
                    ?: opened.firstOrNull { it.sessionId == loaded.sessionId }
            }
            if (knownOpen != null) return AntigravityLocation.Found(knownOpen.toSessionRef())
            val distinct = opened.distinctBy { it.sessionId }
            return if (distinct.size == 1) {
                AntigravityLocation.Found(distinct.single().toSessionRef())
            } else {
                AntigravityLocation.Ambiguous
            }
        }

        // Keep the conversation already on screen even after the descriptor that confirmed it disappears; a static
        // process-start resume argument cannot pull it back. A full transcript that appeared beside the compressed one
        // keeps the same session id and is adopted as the same conversation, not as a new one.
        if (current != null) {
            val known = refs.firstOrNull { it.relPath == current.relPath && it.sessionId == current.sessionId }
                ?: refs.firstOrNull { it.sessionId == current.sessionId }
            if (known != null) return AntigravityLocation.Found(known.toSessionRef())
        }

        // With nothing held open and nothing loaded, a valid resume UUID from the process argv may decide the first
        // locate; it is process-start information and never outranks a descriptor or a confirmed conversation.
        if (!sessionHint.isNullOrBlank()) {
            val hinted = refs.filter { it.hinted } + refs.filter { it.sessionId.equals(sessionHint, ignoreCase = true) }
            if (hinted.isNotEmpty()) return uniqueBest(hinted.distinctBy { it.relPath })
        }

        // The fallback only uses root conversations whose workspace metadata proves the terminal's exact cwd, then the
        // creation-time bound.
        var eligible = refs.filter { it.cwdProven }
        if (createdMs > 0L) {
            eligible = eligible.filter { it.createdMs >= createdMs - TIME_SKEW_MS }
        }
        return when {
            eligible.isEmpty() -> AntigravityLocation.Missing
            eligible.size > 1 -> AntigravityLocation.Ambiguous
            windowTruncated -> AntigravityLocation.Ambiguous
            else -> AntigravityLocation.Found(eligible.single().toSessionRef())
        }
    }

    /** The most recently written conversation, unless the top two are too close to tell apart. */
    private fun uniqueBest(candidates: List<AntigravityCandidate>): AntigravityLocation {
        val ordered = candidates.sortedWith(
            compareByDescending<AntigravityCandidate> { it.mtimeMs }
                .thenByDescending { it.createdMs }
                .thenBy { it.relPath },
        )
        val best = ordered.first()
        val next = ordered.getOrNull(1) ?: return AntigravityLocation.Found(best.toSessionRef())
        val clearlyNewer = best.mtimeMs - next.mtimeMs >= TIE_MS
        val clearlyLater = best.createdMs - next.createdMs >= TIE_MS
        return if (clearlyNewer || clearlyLater) {
            AntigravityLocation.Found(best.toSessionRef())
        } else {
            AntigravityLocation.Ambiguous
        }
    }

    private fun AntigravityCandidate.toSessionRef(): AntigravitySessionRef = AntigravitySessionRef(
        relPath = relPath,
        sessionId = sessionId,
        createdMs = createdMs,
        mtimeMs = mtimeMs,
        size = size,
    )
}

/**
 * A conversation UUID the terminal's own process names through a verified resume flag.
 *
 * @property id the lower-case UUID.
 */
internal data class AntigravitySessionHint(
    val id: String,
)

/**
 * Reads a resume UUID the Antigravity process itself names, when one is present.
 *
 * Only values of the CLI's verified resume flags (`--conversation`, `--resume`, `-r`, including the `=` form) count.
 * A UUID in a prompt, another argument, the terminal's labels (`whistl.name`, `whistl.space`), its display name or its
 * dynamic title is never a session hint. A resume flag is process-start information: the kernel argv normally does not
 * change after `/resume` in the TUI, so a descriptor or an already loaded conversation always outranks it. The
 * foreground argv is preferred when it names one, otherwise the terminal's initial argv stands in.
 */
internal object AntigravityCommandLine {
    private val UUID: Regex =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val RESUME_FLAGS: Set<String> = setOf("--conversation", "--resume", "-r")
    private val ANTIGRAVITY_PROGRAMS: Set<String> = setOf("agy", "antigravity", "antigravity-cli")

    /**
     * @param terminal the terminal as the core lists it.
     * @return the resume hint, or `null` when no verified flag names a UUID.
     */
    fun sessionHint(terminal: Terminal): AntigravitySessionHint? {
        hinted(terminal.foreground?.argv.orEmpty())?.let {
            return AntigravitySessionHint(it)
        }
        hinted(terminal.argv)?.let {
            return AntigravitySessionHint(it)
        }
        return null
    }

    /** The first UUID immediately after a resume flag, when the real program is Antigravity itself. */
    private fun hinted(argv: List<String>): String? {
        val command = TerminalHarness.command(argv) ?: return null
        if (command.program !in ANTIGRAVITY_PROGRAMS) return null
        var index = 0
        while (index < command.args.size) {
            val argument = command.args[index]
            val flag = argument.substringBefore('=', argument)
            if (flag in RESUME_FLAGS) {
                val value = if (argument.contains('=')) argument.substringAfter('=') else command.args.getOrNull(index + 1)
                if (value != null && UUID.matches(value)) return value.lowercase()
            }
            index++
        }
        return null
    }
}
