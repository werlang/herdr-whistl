package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Terminal
import kotlinx.coroutines.CancellationException

/**
 * Reads one Codex CLI session's JSONL rollout through the fixed [CodexTranscriptCommand] (SPEC §2.5).
 *
 * Codex has no per-PID session file, so the reader locates the rollout before reading it: a rollout the foreground PID
 * holds open wins, then the loaded conversation (so a stale `codex resume` argv snapshot cannot revert it), then an
 * announced resume on the first discovery, then the exact cwd and the terminal's creation time. A discovered path is
 * cached, so the steady state is one `machine.exec` per poll. Every read carries the rollout's first line, and an
 * increment or a backward page whose first line does not confirm this terminal's exact non-subagent conversation is
 * dropped instead of being appended. After ten seconds without new bytes, discovery runs again regardless of the
 * terminal's frozen status; a changed open descriptor follows `/clear` and a resumed thread under the same PID, while
 * without that hint the loaded conversation is kept rather than replaced by a stranger in the same cwd. A missing
 * file, a truncation, or a changed first line resets the identity and the loaded window instead of merging two
 * conversations. A candidate window the command cut short is ambiguous, not a licence to pick its only entry.
 *
 * The reader keeps a bounded window of complete lines. A trailing partial line does not advance the cursor, so the next
 * window fetches it again and completes it. A line larger than one read is skipped forward instead of stalling the feed.
 * Item ids derive from the absolute byte offset of their line, so prepending a backwards page never changes the id of an
 * item already on screen. A backwards page puts the window in a paged state: later appends are trimmed against the larger
 * paged caps and, once those are exceeded, the reader detaches instead of dropping the history being read.
 *
 * A fresh tail (the first read, a session change, a truncation or [latest]) starts at the most recent user prompt in the
 * bounded tail, so the chat opens on the current turn rather than on the oldest bytes that fit; [hasEarlier] then reports
 * the turns one [earlier] page away. A tail with no user prompt is shown unchanged instead of being blanked. The initial
 * trim never applies to a backward page or a live append.
 *
 * @param terminal the terminal whose cwd and argv name the session.
 * @param script the fixed shell body, read from the app's assets.
 * @param exec runs the fixed command on the machine.
 * @param nowMillis the clock for relocation and staleness checks.
 */
class CodexTranscriptReader(
    private val terminal: Terminal,
    private val script: String,
    private val exec: ChatExec,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ChatTranscriptReader {
    private val mapper = CodexTranscriptMapper()

    /** The loaded window, oldest first. */
    private val lines: ArrayList<ClaudeTranscriptLine> = ArrayList()

    /** The window's bytes including each line's newline. */
    private var rawBytes: Long = 0L

    /** The rollout the window belongs to. */
    private var session: CodexSessionRef? = null

    /** The offset just after the last complete line read, or `null` when nothing is loaded. */
    private var cursor: Long? = null

    /** The file offset of the oldest loaded line. */
    private var windowStart: Long = 0L

    /** Whether the window shows history and refreshes no longer append new bytes. */
    private var detached: Boolean = false

    /** Whether the window was extended backwards; appends then use the paged caps. */
    private var paged: Boolean = false

    /** Whether the current window is inside a line larger than one read and must drop through its newline. */
    private var skippingLongLine: Boolean = false

    /** The last mapped items, kept across failed and waiting reads. */
    private var items: List<ChatItem> = emptyList()

    /** When discovery last ran, or `0` before the first one. */
    private var lastLocateAt: Long = 0L

    /** When the rollout last returned bytes, used to notice a conversation that moved. */
    private var lastGrowthAt: Long = 0L

    /** The last file size the command reported, or `-1` before the first read. */
    private var lastSize: Long = -1L

    /** Set when the next refresh must run discovery even if the cached rollout looks fresh. */
    private var relocateNow: Boolean = false

    override val hasEarlier: Boolean
        get() = windowStart > 0L

    override suspend fun refresh(): ChatRead {
        val now = nowMillis()
        var changed = false
        val current = session
        if (current == null) {
            when (val located = locate(now, current = null)) {
                is Locate.Found -> adopt(located.session, now)

                Locate.Missing, Locate.Ambiguous -> return snapshot(ChatReadStatus.WaitingMetadata)
                is Locate.Failure -> return snapshot(ChatReadStatus.ReadError, reason = located.reason)
            }
        } else if (relocateNow || shouldRelocate(now)) {
            relocateNow = false
            when (val located = locate(now, current = current)) {
                is Locate.Found -> {
                    if (located.session.relPath != current.relPath || located.session.sessionId != current.sessionId) {
                        adopt(located.session, now)
                        changed = true
                    } else {
                        session = located.session
                    }
                }

                Locate.Missing, Locate.Ambiguous -> Unit
                is Locate.Failure -> if (lines.isEmpty()) {
                    return snapshot(ChatReadStatus.ReadError, reason = located.reason)
                }
            }
        }
        return readFresh(now, changed)
    }

    override suspend fun earlier(): ChatRead {
        if (cursor == null || windowStart <= 0L) return snapshot(ChatReadStatus.Ready)
        val current = session ?: return snapshot(ChatReadStatus.WaitingMetadata)
        val offset = (windowStart - EARLIER_BYTES).coerceAtLeast(0L)
        val maxBytes = (windowStart - offset).toInt()
        val reply = exchangeRead(
            CodexReadRequest(
                relPath = current.relPath,
                offset = offset,
                maxBytes = maxBytes,
                endOffset = null,
            ),
        )
        val frame = when (reply) {
            is Exchange.Failure -> return snapshot(ChatReadStatus.ReadError, reason = reply.reason)
            is Exchange.Frame -> reply.frame
        }
        if (!frame.filePresent) {
            relocateNow = true
            return snapshot(ChatReadStatus.WaitingTranscript)
        }
        val metadata = confirmed(frame.session)
        if (metadata == null) {
            // The bytes cannot be attributed to this terminal's conversation: never append them to the old window.
            session = null
            resetWindow()
            relocateNow = true
            return snapshot(ChatReadStatus.WaitingMetadata)
        }
        if (metadata.sessionId != current.sessionId) {
            // A confirmed new conversation replaced the path: adopt its id and reload from its tail, keeping no items.
            session = current.copy(
                sessionId = metadata.sessionId,
                createdMs = metadata.createdMs.takeIf { it > 0L } ?: current.createdMs,
                cwd = metadata.cwd ?: current.cwd,
            )
            resetWindow()
            return refresh().copy(sessionChanged = true)
        }
        session = current.copy(
            createdMs = metadata.createdMs.takeIf { it > 0L } ?: current.createdMs,
            cwd = metadata.cwd ?: current.cwd,
        )
        if (frame.size < windowStart) {
            resetWindow()
            return refresh()
        }
        val split = splitTranscriptLines(frame.start, frame.data, dropLeadingPartial = offset > 0L)
        val older = split.lines.filter { it.offset < windowStart }
        if (older.isNotEmpty()) {
            lines.addAll(0, older)
            rawBytes += older.sumOf { it.bytes.size + 1L }
            windowStart = older.first().offset
        } else {
            // The whole page sits inside one line larger than a read: move the window so the next tap makes progress.
            windowStart = offset
        }
        paged = true
        trimPagedWindow()
        return snapshot(ChatReadStatus.Ready)
    }

    override suspend fun latest(): ChatRead {
        resetWindow()
        relocateNow = true
        return refresh()
    }

    /**
     * The shared read path.
     *
     * @param now the refresh's clock.
     * @param knownChanged whether discovery already replaced the session in this refresh.
     * @return the read.
     */
    private suspend fun readFresh(now: Long, knownChanged: Boolean): ChatRead {
        var changed = knownChanged
        var execs = 0
        var appliedAny = false
        var tail = cursor == null
        var target = session ?: return snapshot(ChatReadStatus.WaitingMetadata, changed)
        while (execs < MAX_EXECS_PER_REFRESH) {
            val reply = exchangeRead(
                CodexReadRequest(
                    relPath = target.relPath,
                    offset = if (tail) -1L else (cursor ?: -1L),
                    // While detached the window is not appended: one byte is enough for the size and session checks.
                    maxBytes = if (detached) DETACHED_PROBE_BYTES else MAX_BYTES,
                    endOffset = null,
                ),
            )
            execs++
            val frame = when (reply) {
                is Exchange.Failure -> return if (appliedAny) {
                    snapshot(ChatReadStatus.Ready, changed)
                } else {
                    snapshot(ChatReadStatus.ReadError, changed, reply.reason)
                }
                is Exchange.Frame -> reply.frame
            }
            if (!frame.filePresent) {
                relocateNow = true
                return snapshot(ChatReadStatus.WaitingTranscript, changed)
            }

            val metadata = confirmed(frame.session)
            if (metadata == null) {
                // The first line no longer confirms this terminal's exact, non-subagent conversation: do not apply
                // the bytes, drop the identity and locate again (the same path may now hold another conversation).
                session = null
                resetWindow()
                relocateNow = true
                return snapshot(ChatReadStatus.WaitingMetadata, changed)
            }
            if (metadata.sessionId != target.sessionId) {
                // `/clear` rewrote the same path with a new thread: never append the new bytes to the old window.
                target = target.copy(
                    sessionId = metadata.sessionId,
                    createdMs = metadata.createdMs.takeIf { it > 0L } ?: target.createdMs,
                    cwd = metadata.cwd ?: target.cwd,
                )
                session = target
                resetWindow()
                changed = true
                tail = true
                continue
            }
            target = target.copy(
                createdMs = metadata.createdMs.takeIf { it > 0L } ?: target.createdMs,
                cwd = metadata.cwd ?: target.cwd,
            )
            session = target

            if (!tail && frame.size < (cursor ?: 0L)) {
                // The file was truncated or replaced: start again from its tail, never merge the two.
                resetWindow()
                tail = true
                continue
            }
            if (detached && !tail) {
                // The user is reading history; new bytes stay unread until latest().
                return snapshot(ChatReadStatus.Ready, changed)
            }
            val previousCursor = cursor
            applyData(frame, tail)
            appliedAny = true
            lastSize = frame.size
            if (frame.data.isNotEmpty()) lastGrowthAt = now
            val nextCursor = cursor
            val hasMore = !tail &&
                !detached &&
                frame.start + frame.data.size < frame.size &&
                nextCursor != null &&
                (previousCursor == null || nextCursor > previousCursor)
            if (hasMore && execs < MAX_EXECS_PER_REFRESH) {
                continue
            }
            return snapshot(ChatReadStatus.Ready, changed)
        }
        return snapshot(if (appliedAny) ChatReadStatus.Ready else ChatReadStatus.ReadError, changed)
    }

    /**
     * Whether discovery should run again while the cached rollout has gone quiet. The reader's terminal is a snapshot,
     * so its status cannot gate this: the descriptor hint, not a frozen `working` value, decides a session change.
     */
    private fun shouldRelocate(now: Long): Boolean =
        lastSize >= 0L &&
            now - lastGrowthAt >= RELOCATE_STALE_MS &&
            now - lastLocateAt >= RELOCATE_INTERVAL_MS

    /**
     * Appends one tail or incremental window and trims the oldest lines to the byte and item caps.
     *
     * A tail read also applies the minimal initial window (SPEC §2.5); an increment at the cursor never drops the
     * previous turn.
     *
     * @param frame the read whose [CodexTranscriptFrame.data] and start are applied.
     * @param tail `true` for a bounded tail read, which replaces the window, or `false` for an increment at the cursor.
     */
    private fun applyData(frame: CodexTranscriptFrame, tail: Boolean) {
        if (tail) {
            lines.clear()
            rawBytes = 0L
            cursor = null
            windowStart = 0L
            detached = false
            paged = false
            skippingLongLine = false
        }
        val dropLeadingPartial = tail || skippingLongLine
        val split = splitTranscriptLines(frame.start, frame.data, dropLeadingPartial)
        if (split.lines.isEmpty()) {
            val fragmented = frame.start > 0L && dropLeadingPartial &&
                frame.data.isNotEmpty() && frame.data.indexOf(NEWLINE) < 0
            if (frame.data.size >= MAX_BYTES || fragmented) {
                // One line is larger than a read: skip forward instead of fetching the same fragment forever.
                cursor = frame.start + frame.data.size
                skippingLongLine = true
            } else {
                // A short trailing segment without a newline stays pending; the cursor does not move past it.
                cursor = split.cursor
                skippingLongLine = false
            }
        } else {
            for (line in split.lines) {
                lines += line
                rawBytes += line.bytes.size + 1L
            }
            cursor = split.cursor
            skippingLongLine = false
        }
        trimOldest(initialTail = tail)
    }

    /**
     * Drops the oldest lines until the loaded window is within the byte and item caps, re-mapping after a drop.
     *
     * On a fresh tail the window is first moved to the line holding the most recent user prompt, so the first screen is
     * the current turn instead of every entry the tail happened to contain.
     *
     * @param initialTail whether this is a fresh tail read rather than an increment at the cursor.
     */
    private fun trimOldest(initialTail: Boolean) {
        if (lines.isEmpty()) {
            items = emptyList()
            return
        }
        var mapped = mapper.mapDetailed(lines)
        if (initialTail && !paged) {
            val initialDrop = initialTailDropCount(mapped.items, mapped.perLine)
            if (initialDrop > 0) {
                val droppedBytes = lines.subList(0, initialDrop).sumOf { it.bytes.size + 1L }
                lines.subList(0, initialDrop).clear()
                rawBytes -= droppedBytes
                windowStart = lines.first().offset
                mapped = mapper.mapDetailed(lines)
            }
        }
        val byteCap = if (paged) PAGED_WINDOW_BYTES else MAX_WINDOW_BYTES
        val itemCap = if (paged) PAGED_ITEMS else MAX_ITEMS
        if (rawBytes <= byteCap && mapped.items.size <= itemCap) {
            items = mapped.items
            windowStart = lines.first().offset
            return
        }
        if (paged) {
            // The user is reading history: keep the pages that were loaded and pause the feed instead of dropping them.
            detached = true
            items = mapped.items
            windowStart = lines.first().offset
            return
        }
        var drop = 0
        var droppedBytes = 0L
        var droppedItems = 0
        val keepAtLeast = lines.size - 1
        while (drop < keepAtLeast) {
            val line = lines[drop]
            droppedBytes += line.bytes.size + 1L
            droppedItems += mapped.perLine[drop]
            drop++
            if (rawBytes - droppedBytes <= MAX_WINDOW_BYTES && mapped.items.size - droppedItems <= MAX_ITEMS) {
                break
            }
        }
        if (drop == 0) {
            items = mapped.items
            windowStart = lines.first().offset
            return
        }
        lines.subList(0, drop).clear()
        rawBytes -= droppedBytes
        windowStart = lines.first().offset
        items = mapper.map(lines)
    }

    /** Bounds a backwards window: trims the newest lines and pauses appends once history is very large. */
    private fun trimPagedWindow() {
        if (lines.isEmpty()) {
            items = emptyList()
            return
        }
        val mapped = mapper.mapDetailed(lines)
        if (rawBytes <= PAGED_WINDOW_BYTES && mapped.items.size <= PAGED_ITEMS) {
            items = mapped.items
            return
        }
        detached = true
        var drop = 0
        var droppedBytes = 0L
        var droppedItems = 0
        while (drop < lines.size - 1) {
            val index = lines.size - 1 - drop
            val line = lines[index]
            droppedBytes += line.bytes.size + 1L
            droppedItems += mapped.perLine[index]
            drop++
            if (rawBytes - droppedBytes <= PAGED_WINDOW_BYTES && mapped.items.size - droppedItems <= PAGED_ITEMS) {
                break
            }
        }
        if (drop > 0) {
            lines.subList(lines.size - drop, lines.size).clear()
            rawBytes -= droppedBytes
        }
        items = mapper.map(lines)
    }

    /** Starts a new session: every byte, item and cursor of the previous one is discarded. */
    private fun adopt(next: CodexSessionRef, now: Long) {
        session = next
        lastLocateAt = now
        lastGrowthAt = now
        lastSize = next.size
        resetWindow()
    }

    /** Drops the loaded conversation but keeps the session identity and cached path. */
    private fun resetWindow() {
        lines.clear()
        rawBytes = 0L
        cursor = null
        windowStart = 0L
        detached = false
        paged = false
        skippingLongLine = false
        items = emptyList()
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
        sessionId = session?.sessionId,
        detached = detached,
        sessionChanged = sessionChanged,
        reason = reason,
    )

    /** The terminal's exact cwd, or `null` when neither the foreground nor the terminal reports one. */
    private fun terminalCwd(): String? =
        (terminal.foreground?.cwd ?: terminal.cwd)?.takeIf { it.isNotEmpty() }

    /**
     * The metadata a read must carry before its bytes may be applied.
     *
     * @param metadata the first line parsed from a read, or `null` when it was absent or unparseable.
     * @return the metadata, or `null` when it does not name this terminal's exact, non-subagent conversation.
     */
    private fun confirmed(metadata: CodexSessionMeta?): CodexSessionMeta? {
        val meta = metadata ?: return null
        val cwd = terminalCwd() ?: return null
        if (meta.isSubagent || meta.cwd != cwd) return null
        return meta
    }

    /** One command exchange: either a parsed frame or a fixed failure. */
    private sealed interface Exchange {
        data class Frame(val frame: CodexTranscriptFrame) : Exchange
        data class Failure(val reason: ChatReadReason?) : Exchange
    }

    /** Runs one validated rollout read. Cancellation is rethrown; every other failure is a fixed value. */
    private suspend fun exchangeRead(request: CodexReadRequest): Exchange {
        val argv = try {
            CodexTranscriptCommand.readArgv(script, request)
        } catch (e: IllegalArgumentException) {
            return Exchange.Failure(null)
        }
        val result = runCatching { exec.exec(argv) }
        val execResult = result.getOrElse {
            if (it is CancellationException) throw it
            return Exchange.Failure(null)
        }
        if (execResult.timedOut || execResult.truncated) return Exchange.Failure(null)
        val parsed = CodexTranscriptCommand.parseRead(execResult.stdout)
        val failure = parsed.exceptionOrNull() as? CodexTranscriptErrorException
        if (execResult.code != 0) {
            return when (failure?.error) {
                CodexTranscriptError.NoBase64 -> Exchange.Failure(ChatReadReason.NoBase64)
                CodexTranscriptError.NoHome -> Exchange.Failure(ChatReadReason.NoHome)
                else -> Exchange.Failure(null)
            }
        }
        val frame = parsed.getOrNull()
        return if (frame != null) Exchange.Frame(frame) else Exchange.Failure(reasonOf(failure?.error))
    }

    /** The result of one discovery run. */
    private sealed interface Locate {
        data class Found(val session: CodexSessionRef) : Locate
        data object Missing : Locate
        data object Ambiguous : Locate
        data class Failure(val reason: ChatReadReason?) : Locate
    }

    /** Runs the locate command and applies the locator's exact-cwd/subagent/descriptor/ambiguity rules. */
    private suspend fun locate(now: Long, current: CodexSessionRef?): Locate {
        val cwd = terminalCwd() ?: return Locate.Missing
        val argv = try {
            CodexTranscriptCommand.locateArgv(
                script,
                CodexLocateRequest(
                    cwd = cwd,
                    createdMs = terminal.createdMs ?: 0L,
                    resumeId = resumeId(),
                    pid = terminal.foreground?.pid?.takeIf { it > 0L }?.toString(),
                ),
            )
        } catch (e: IllegalArgumentException) {
            return Locate.Missing
        }
        lastLocateAt = now
        val result: ExecResult = try {
            exec.exec(argv)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Locate.Failure(null)
        }
        if (result.timedOut || result.truncated) return Locate.Failure(null)
        val parsed = CodexTranscriptCommand.parseLocate(result.stdout)
        val failure = parsed.exceptionOrNull() as? CodexTranscriptErrorException
        if (result.code != 0) {
            return when (failure?.error) {
                CodexTranscriptError.NoBase64 -> Locate.Failure(ChatReadReason.NoBase64)
                CodexTranscriptError.NoHome -> Locate.Failure(ChatReadReason.NoHome)
                else -> Locate.Failure(null)
            }
        }
        val frame = parsed.getOrNull() ?: return Locate.Failure(reasonOf(failure?.error))
        return when (
            val choice = CodexSessionLocator.choose(
                candidates = frame.candidates,
                cwd = cwd,
                createdMs = terminal.createdMs ?: 0L,
                resumeId = resumeId(),
                current = current,
                windowTruncated = frame.windowTruncated,
            )
        ) {
            is CodexLocation.Found -> Locate.Found(choice.session)
            CodexLocation.Missing -> Locate.Missing
            CodexLocation.Ambiguous -> Locate.Ambiguous
        }
    }

    /** The thread id the terminal's command line explicitly resumes, when any. */
    private fun resumeId(): String? {
        val foreground = terminal.foreground?.argv.orEmpty()
        val argv = if (foreground.isNotEmpty()) foreground else terminal.argv
        return CodexCommandLine.resumeId(argv)
    }

    /** The fixed reason for a parser error, or `null` for a malformed frame. */
    private fun reasonOf(error: CodexTranscriptError?): ChatReadReason? = when (error) {
        CodexTranscriptError.NoBase64 -> ChatReadReason.NoBase64
        CodexTranscriptError.NoHome -> ChatReadReason.NoHome
        else -> null
    }

    private companion object {
        /** The first read's window and each steady read's cap. */
        const val MAX_BYTES: Int = CodexTranscriptCommand.MAX_BYTES

        /** One backward page. */
        const val EARLIER_BYTES: Int = 256 * 1024

        /** The loaded window's cap while following the tail. */
        const val MAX_WINDOW_BYTES: Long = 1024 * 1024

        /** The most normalized items kept while following the tail. */
        const val MAX_ITEMS: Int = 200

        /** The loaded window's cap while paging backwards, before appends pause. */
        const val PAGED_WINDOW_BYTES: Long = 3L * 1024 * 1024

        /** The most normalized items kept while paging backwards, before appends pause. */
        const val PAGED_ITEMS: Int = 600

        /** The bytes one detached read requests: enough for the size and session checks, not for the transcript. */
        const val DETACHED_PROBE_BYTES: Int = 1

        /** Bounded drain cap per refresh (up to 4 x 256 KiB = 1 MiB), also covering reset/truncation + tail. */
        const val MAX_EXECS_PER_REFRESH: Int = 4

        /** How long a quiet rollout waits before discovery is tried again. */
        const val RELOCATE_STALE_MS: Long = 5_000L

        /** The shortest interval between discovery runs. */
        const val RELOCATE_INTERVAL_MS: Long = 10_000L

        /** The line separator byte, used only to recognise a read wholly inside a giant line. */
        const val NEWLINE: Byte = 10
    }
}

/**
 * The Codex adapter: recognises the CLI by the core's app id, the foreground program or the terminal's argv, and opens a
 * [CodexTranscriptReader]. Nothing here parses a terminal screen.
 *
 * @param script the fixed command body, read once from the app's assets.
 */
class CodexTranscriptAdapter(private val script: String) : ChatHarnessAdapter {
    override val id: String = "codex"

    override fun matches(terminal: Terminal): Boolean =
        TerminalHarness.matches(terminal, CODEX_APPS, CODEX_PROGRAMS)

    override fun open(machineId: String, terminal: Terminal, exec: ChatExec): ChatTranscriptReader =
        CodexTranscriptReader(terminal, script, exec)

    private companion object {
        /** The identifier the core reports in `status.app`. */
        val CODEX_APPS: Set<String> = setOf("codex")

        /** The CLI binary names. */
        val CODEX_PROGRAMS: Set<String> = setOf("codex", "codex.exe")
    }
}
