package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Terminal
import java.util.TreeMap
import kotlinx.coroutines.CancellationException

/**
 * Reads one OpenCode session from `~/.local/share/opencode/opencode.db` through the fixed [OpenCodeTranscriptCommand]
 * (SPEC §2.5, §5).
 *
 * The SQLite store is polled, never watched. Every refresh resolves the session again from the terminal's dynamic title
 * and exact directory, so `/new` and `/resume` under the same PID are followed; the loaded window is dropped when
 * the resolved id changes or no session is found. The shared `OpenCode` home/untitled placeholder cannot identify a
 * session, so it clears the window and waits. The session title is the TUI's `OC | <title>` with the prefix
 * removed, and a truncated title (`…`/`...`) matches by prefix inside the fixed script. A changed title requires a
 * unique match before any session can be loaded, as does a fresh reader with a recognized named title. Otherwise a known
 * id stays loaded on a missing or ambiguous title. A fresh reader never guesses from the directory. A child session is never selected.
 *
 * Rows are kept by `seq`; a changed row replaces its old copy, and the script's fingerprint notices an update even when
 * the clipped payload happens to look the same. The forward cursor is the `(time_updated, seq)` pair the script returns,
 * so equal timestamps still progress and the cursor row is replayed idempotently rather than skipped. The earlier cursor
 * is the lowest `seq` read, including rows the mapper discarded as corrupt, so a page with no visible item still moves.
 * The item ids come from `seq` and the part index, so paging backwards keeps the anchors on screen. A backward page is
 * bound by the same 256 KiB command cap; the loaded window has the Claude reader's 200-item/1 MiB tail cap and
 * 600-item/3 MiB paged cap, after which appends pause instead of dropping the history being read.
 *
 * A fresh tail (the first poll, a session change or [latest]) starts at the row holding the most recent user prompt, so
 * the chat opens on the current turn rather than on the oldest rows that fit; [hasEarlier] then reports the turns one
 * [earlier] page away. A tail with no user prompt is shown unchanged instead of being blanked. The initial trim never
 * applies to a backward page or a live append.
 *
 * A WAL database with its `-wal`/`-shm` sidecars absent is not opened: the command reports the recoverable
 * [ChatReadStatus.WaitingDatabase] state, because `mode=ro` would otherwise create those files. A missing interpreter
 * (exit 127 on the command, confirmed by [OpenCodeTranscriptCommand.probeArgv]) becomes
 * [ChatReadReason.MissingPython]; a broken database or any other failure remains [ChatReadStatus.ReadError] with Retry.
 *
 * @param terminal the terminal whose title and foreground directory name the session.
 * @param script the fixed Python body, read from the app's assets.
 * @param exec runs the fixed command on the machine.
 */
class OpenCodeTranscriptReader(
    private var terminal: Terminal,
    private val script: String,
    private val exec: ChatExec,
) : ChatTranscriptReader {
    private val mapper = OpenCodeTranscriptMapper()

    /** The loaded rows, ordered by sequence. */
    private val messages = TreeMap<Long, OpenCodeMessage>()

    /** The resolved session, once one was named. */
    private var sessionId: String? = null

    /** The update-time half of the continuation key the script returned. */
    private var since: Long = 0L

    /** The sequence half of the continuation key, so equal timestamps still advance. */
    private var sinceSeq: Long = 0L

    /** The lowest sequence read, including a corrupt row the mapper never turned into an item. */
    private var oldestSeq: Long? = null

    /** The last mapped items, kept across failures and waiting reads except a no-session result. */
    private var items: List<ChatItem> = emptyList()

    /** Whether the database still has rows before [oldestSeq]. */
    private var hasEarlierFlag: Boolean = false

    /** Whether the user paged backwards; appends then use the paged caps. */
    private var paged: Boolean = false

    /** Whether the paged window reached its cap and appends are paused. */
    private var detached: Boolean = false

    /** Whether the interpreter probe already confirmed that `python3` is absent. */
    private var pythonMissing: Boolean = false

    override val hasEarlier: Boolean
        get() = hasEarlierFlag && (oldestSeq ?: 1L) > 1L

    private var targetGeneration = 0L
    private var lastSignal = OpenCodeTranscriptCommand.titleSignal(terminal.title)
    private var windowChanged = false

    override fun updateTarget(terminal: Terminal) {
        val signal = OpenCodeTranscriptCommand.titleSignal(terminal.title)
        if (signal != null && signal != lastSignal && (lastSignal != null || signal == "OpenCode")) {
            targetGeneration++
            windowChanged = windowChanged || sessionId != null
            resetWindow()
            sessionId = null
        }
        if (signal != null) lastSignal = signal
        this.terminal = terminal
    }

    private fun waitForPlaceholder(): ChatRead {
        val changed = windowChanged
        windowChanged = false
        return snapshot(ChatReadStatus.WaitingMetadata, sessionChanged = changed)
    }

    override suspend fun refresh(): ChatRead {
        val untitled = OpenCodeTranscriptCommand.isPlaceholderTitle(terminal.title)
        if (untitled) return waitForPlaceholder()
        val generation = targetGeneration
        var changed = false
        var execs = 0
        var appliedAny = false
        while (execs < MAX_EXECS_PER_REFRESH) {
            val wasInitial = sessionId == null || (since == 0L && sinceSeq == 0L)
            val previousSince = since
            val previousSeq = sinceSeq
            val request = OpenCodePollRequest(
                title = OpenCodeTranscriptCommand.tuiTitle(terminal.title).orEmpty(),
                cwd = foregroundDirectory(),
                since = since,
                sinceSeq = sinceSeq,
                limit = OpenCodeTranscriptCommand.DEFAULT_LIMIT,
                knownSessionId = sessionId,
                strictTitle = sessionId == null,
                minCreatedMs = (terminal.createdMs ?: 0L).let { if (it > 0L) (it - CLOCK_SKEW_MS).coerceAtLeast(0L) else 0L },
            )
            val outcome = exchangePoll(request)
            execs++
            if (generation != targetGeneration) return snapshot(ChatReadStatus.WaitingMetadata)
            val frame = when (outcome) {
                is Outcome.Failure -> return if (appliedAny) {
                    snapshot(ChatReadStatus.Ready, sessionChanged = changed)
                } else {
                    snapshot(ChatReadStatus.ReadError, reason = outcome.reason)
                }
                is Outcome.Frame -> outcome.frame
            }
            when (frame.state) {
                OpenCodeTranscriptState.Wal -> return snapshot(ChatReadStatus.WaitingDatabase)
                OpenCodeTranscriptState.Missing -> return snapshot(ChatReadStatus.WaitingTranscript)
                OpenCodeTranscriptState.NoSession -> {
                    val sessionDropped = changed || windowChanged || sessionId != null
                    windowChanged = false
                    if (sessionId != null) {
                        resetWindow()
                        sessionId = null
                    }
                    return snapshot(ChatReadStatus.WaitingMetadata, sessionChanged = sessionDropped)
                }
                OpenCodeTranscriptState.NoHome -> return snapshot(ChatReadStatus.ReadError, reason = ChatReadReason.NoHome)
                OpenCodeTranscriptState.Error, OpenCodeTranscriptState.Malformed -> return if (appliedAny) {
                    snapshot(ChatReadStatus.Ready, sessionChanged = changed)
                } else {
                    snapshot(ChatReadStatus.ReadError)
                }

                OpenCodeTranscriptState.Ready -> {
                    if (frame.sessionId == null) return snapshot(ChatReadStatus.WaitingMetadata)
                    if (windowChanged) {
                        changed = true
                        windowChanged = false
                    }
                    val read = applyPoll(frame)
                    appliedAny = true
                    changed = changed || read.sessionChanged
                    val cursorAdvanced = since > previousSince || (since == previousSince && sinceSeq > previousSeq)
                    val shouldDrain = !wasInitial &&
                        !read.sessionChanged &&
                        !detached &&
                        frame.more &&
                        cursorAdvanced &&
                        execs < MAX_EXECS_PER_REFRESH
                    if (!shouldDrain) {
                        return read.copy(sessionChanged = changed)
                    }
                }
            }
        }
        return snapshot(ChatReadStatus.Ready, sessionChanged = changed)
    }

    override suspend fun earlier(): ChatRead {
        if (OpenCodeTranscriptCommand.isPlaceholderTitle(terminal.title)) return waitForPlaceholder()
        val generation = targetGeneration
        val current = sessionId ?: return snapshot(ChatReadStatus.WaitingMetadata)
        // The cursor comes from every seq read, not from the visible items: a
        // whole page of corrupt rows must still move past itself.
        val first = oldestSeq ?: messages.firstKeyOrNull() ?: return snapshot(ChatReadStatus.Ready)
        if (!hasEarlierFlag || first <= 1L) return snapshot(ChatReadStatus.Ready)
        val outcome = exchangeEarlier(
            OpenCodeEarlierRequest(
                sessionId = current,
                beforeSeq = first,
                limit = OpenCodeTranscriptCommand.DEFAULT_LIMIT,
            ),
        )
        if (generation != targetGeneration) return snapshot(ChatReadStatus.WaitingMetadata)
        // A same-title refresh can resolve another session without changing the target generation.
        if (current != sessionId) {
            return snapshot(if (sessionId == null) ChatReadStatus.WaitingMetadata else ChatReadStatus.Ready)
        }
        val frame = when (outcome) {
            is Outcome.Failure -> return snapshot(ChatReadStatus.ReadError, reason = outcome.reason)
            is Outcome.Frame -> outcome.frame
        }
        return when (frame.state) {
            OpenCodeTranscriptState.Wal -> snapshot(ChatReadStatus.WaitingDatabase)
            OpenCodeTranscriptState.Missing, OpenCodeTranscriptState.NoSession -> {
                hasEarlierFlag = false
                snapshot(ChatReadStatus.Ready)
            }

            OpenCodeTranscriptState.NoHome -> snapshot(ChatReadStatus.ReadError, reason = ChatReadReason.NoHome)
            OpenCodeTranscriptState.Error, OpenCodeTranscriptState.Malformed ->
                snapshot(ChatReadStatus.ReadError)

            OpenCodeTranscriptState.Ready -> {
                var changed = false
                val received = frame.messages.minOfOrNull { it.seq }
                if (received != null) {
                    oldestSeq = minOf(oldestSeq ?: Long.MAX_VALUE, received)
                }
                for (message in frame.messages) {
                    if (message.data == null || messages.containsKey(message.seq)) continue
                    messages[message.seq] = message
                    changed = true
                }
                paged = true
                // An empty page means the store has nothing older; otherwise
                // the script's answer is authoritative even when every row in
                // this page was corrupt and no item was added.
                hasEarlierFlag = frame.hasEarlier && received != null
                if (changed) trimPagedWindow()
                snapshot(ChatReadStatus.Ready)
            }
        }
    }

    override suspend fun latest(): ChatRead {
        resetWindow()
        return refresh()
    }

    /**
     * Applies one resolved poll.
     *
     * A new session id drops the old window and starts from this frame. A changed row in the same `seq` replaces the
     * old copy; its fingerprint comes from the unclipped payload. While detached, new rows are ignored so the history
     * being read stays put until [latest].
     */
    private fun applyPoll(frame: OpenCodeTranscriptFrame): ChatRead {
        val resolved = frame.sessionId ?: return snapshot(ChatReadStatus.WaitingMetadata)
        val initialFrame = sessionId == null || (since == 0L && sinceSeq == 0L)
        var changed = false
        var changedSession = false
        if (resolved != sessionId) {
            changedSession = sessionId != null
            resetWindow()
            sessionId = resolved
            changed = true
        }
        if (detached && !changed) return snapshot(ChatReadStatus.Ready)
        val received = frame.messages.minOfOrNull { it.seq }
        if (received != null) {
            oldestSeq = minOf(oldestSeq ?: Long.MAX_VALUE, received)
        }
        for (message in frame.messages) {
            if (message.data == null) continue
            val previous = messages[message.seq]
            if (previous == null || previous.fingerprint != message.fingerprint ||
                previous.timeUpdated != message.timeUpdated
            ) {
                messages[message.seq] = message
                changed = true
            }
        }
        since = frame.since
        sinceSeq = frame.sinceSeq
        // Only an initial page knows whether rows exist below the tail. An
        // incremental page reports no older information, so keep what the
        // loaded window (or its trim) already established.
        hasEarlierFlag = if (initialFrame || changedSession) frame.hasEarlier else hasEarlierFlag || frame.hasEarlier
        if (changed) trimAppendWindow(initialTail = initialFrame || changedSession)
        return snapshot(ChatReadStatus.Ready, sessionChanged = changedSession)
    }

    /**
     * Drops the oldest rows while the tail window is over its byte/item cap.
     *
     * A fresh tail first drops every row before the most recent user prompt, so the initial window starts on the current
     * turn; a live append only applies the caps.
     *
     * @param initialTail whether this poll started a fresh tail rather than appended to the loaded window.
     */
    private fun trimAppendWindow(initialTail: Boolean) {
        if (messages.isEmpty()) {
            items = emptyList()
            return
        }
        var mapped = mapper.mapDetailed(messages.values.toList())
        if (initialTail && !paged) {
            val initialDrop = initialTailDropCount(mapped.items, mapped.perLine)
            if (initialDrop > 0) {
                repeat(initialDrop) { messages.pollFirstEntry() }
                oldestSeq = messages.firstKeyOrNull()
                hasEarlierFlag = true
                mapped = mapper.mapDetailed(messages.values.toList())
            }
        }
        val byteCap = if (paged) PAGED_WINDOW_BYTES else MAX_WINDOW_BYTES
        val itemCap = if (paged) PAGED_ITEMS else MAX_ITEMS
        if (rawBytes() <= byteCap && mapped.items.size <= itemCap) {
            items = mapped.items
            return
        }
        if (paged) {
            // The user is reading history: keep the pages loaded and pause the feed.
            detached = true
            items = mapped.items
            return
        }
        while (messages.size > 1 && (rawBytes() > MAX_WINDOW_BYTES || mapped.items.size > MAX_ITEMS)) {
            messages.pollFirstEntry()
            oldestSeq = messages.firstKeyOrNull()
            hasEarlierFlag = true
            mapped = mapper.mapDetailed(messages.values.toList())
        }
        items = mapped.items
    }

    /** Bounds a backwards page, dropping the newest rows and pausing appends once history is very large. */
    private fun trimPagedWindow() {
        var mapped = mapper.map(messages.values.toList())
        if (rawBytes() <= PAGED_WINDOW_BYTES && mapped.size <= PAGED_ITEMS) {
            items = mapped
            return
        }
        detached = true
        while (messages.size > 1 && (rawBytes() > PAGED_WINDOW_BYTES || mapped.size > PAGED_ITEMS)) {
            messages.pollLastEntry()
            mapped = mapper.map(messages.values.toList())
        }
        items = mapped
    }

    /** Drops the loaded conversation but keeps the session identity. */
    private fun resetWindow() {
        messages.clear()
        since = 0L
        sinceSeq = 0L
        oldestSeq = null
        items = emptyList()
        hasEarlierFlag = false
        paged = false
        detached = false
    }

    /** The approximate payload bytes still held, including a per-row overhead. */
    private fun rawBytes(): Long =
        messages.values.sumOf { it.size + ROW_OVERHEAD_BYTES }

    /** The terminal's exact foreground directory, else its original one. */
    private fun foregroundDirectory(): String? = terminal.foreground?.cwd?.takeIf { it.isNotBlank() }
        ?: terminal.cwd?.takeIf { it.isNotBlank() }

    /** One command exchange: either a parsed document or a fixed failure. */
    private sealed interface Outcome {
        /**
         * A complete document.
         *
         * @property frame the parsed document.
         */
        data class Frame(val frame: OpenCodeTranscriptFrame) : Outcome

        /**
         * The command could not produce a document.
         *
         * @property reason a fixed reason when one is known.
         */
        data class Failure(val reason: ChatReadReason? = null) : Outcome
    }

    /** Runs one poll; cancellation is rethrown, every other failure is a fixed value. */
    private suspend fun exchangePoll(request: OpenCodePollRequest): Outcome = exchange {
        OpenCodeTranscriptCommand.pollArgv(script, request)
    }

    /** Runs one backward page. */
    private suspend fun exchangeEarlier(request: OpenCodeEarlierRequest): Outcome = exchange {
        OpenCodeTranscriptCommand.earlierArgv(script, request)
    }

    /**
     * Builds and runs the command, confirms a 127 with the interpreter probe, and parses the document.
     *
     * @param argv the validated argv builder.
     */
    private suspend fun exchange(argv: () -> List<String>): Outcome {
        val command = try {
            argv()
        } catch (e: IllegalArgumentException) {
            return Outcome.Failure()
        }
        val result = try {
            exec.exec(command)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Outcome.Failure()
        }
        if (result.timedOut || result.truncated) return Outcome.Failure()
        if (result.code == 127) {
            return if (pythonMissing || confirmMissingPython()) {
                pythonMissing = true
                Outcome.Failure(ChatReadReason.MissingPython)
            } else {
                Outcome.Failure()
            }
        }
        val frame = OpenCodeTranscriptCommand.parse(result.stdout)
        if (result.code != 0 && frame.state != OpenCodeTranscriptState.Error) return Outcome.Failure()
        return Outcome.Frame(frame)
    }

    /** Runs the fixed one-line probe; only exit 127 means the interpreter itself is absent. */
    private suspend fun confirmMissingPython(): Boolean {
        val result: ExecResult = try {
            exec.exec(OpenCodeTranscriptCommand.probeArgv())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        return !result.timedOut && !result.truncated && result.code == 127
    }

    /** The current state as a [ChatRead], with [ChatReadStatus.Ready] by default. */
    private fun snapshot(
        status: ChatReadStatus,
        sessionChanged: Boolean = false,
        reason: ChatReadReason? = null,
    ): ChatRead = ChatRead(
        status = status,
        items = items,
        hasEarlier = hasEarlier,
        sessionId = sessionId,
        detached = detached,
        sessionChanged = sessionChanged,
        reason = reason,
    )

    private companion object {
        /** The newest tail's cap. */
        const val MAX_WINDOW_BYTES: Long = 1024 * 1024

        /** The most normalized items kept while following the tail. */
        const val MAX_ITEMS: Int = 200

        /** The paged window's cap before appends pause. */
        const val PAGED_WINDOW_BYTES: Long = 3L * 1024 * 1024

        /** The most normalized items kept while paging. */
        const val PAGED_ITEMS: Int = 600

        /** A row's key and metadata overhead, counted with its payload. */
        const val ROW_OVERHEAD_BYTES: Long = 128

        /** The terminal-creation skew allowance for the cwd/time fallback. */
        const val CLOCK_SKEW_MS: Long = 5_000L

        /** Bounded incremental drain cap per refresh when `frame.more` signals additional rows. */
        const val MAX_EXECS_PER_REFRESH: Int = 4
    }
}

/** The first key of a [TreeMap], or `null` when it is empty (the JDK has no null-returning first key). */
private fun <K> TreeMap<K, *>.firstKeyOrNull(): K? = if (isEmpty()) null else firstKey()

/**
 * The OpenCode adapter: recognises the CLI or its app id and opens an [OpenCodeTranscriptReader]. Nothing here parses a
 * terminal screen, and the session itself is resolved from the store, not from the title alone.
 *
 * @param script the fixed command body, read once from the app's assets.
 */
class OpenCodeTranscriptAdapter(private val script: String) : ChatHarnessAdapter {
    override val id: String = "opencode"

    override fun matches(terminal: Terminal): Boolean =
        TerminalHarness.matches(terminal, OPENCODE_APPS, OPENCODE_PROGRAMS)

    override fun open(machineId: String, terminal: Terminal, exec: ChatExec): ChatTranscriptReader =
        OpenCodeTranscriptReader(terminal, script, exec)

    private companion object {
        /** The identifier the core reports in `status.app`. */
        val OPENCODE_APPS: Set<String> = setOf("opencode")

        /** The CLI binary names. */
        val OPENCODE_PROGRAMS: Set<String> = setOf("opencode")
    }
}
