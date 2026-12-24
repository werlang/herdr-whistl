package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Terminal
import kotlinx.coroutines.CancellationException

/**
 * Reads one Claude Code session's JSONL transcript through the fixed [ClaudeTranscriptCommand] (SPEC §2.5).
 *
 * The session metadata is decoded in Kotlin on every round, so `/clear` and `/resume` are seen even when the PID did not
 * change. The steady state is one `machine.exec` per poll: the command returns the metadata, the file status/size and the
 * requested bytes together. The first round (and a session change or a truncation) needs a second command to read the
 * file once its path is known. A path found by the scan is cached for that session, and a failed `projects` scan is not
 * repeated for [SCAN_MISS_MS], counted from the last scan that actually ran.
 *
 * The reader keeps a bounded window of complete lines. A trailing partial line does not advance the cursor, so the next
 * window fetches it again and completes it. A line larger than one read is skipped forward instead of stalling the feed.
 * A smaller file or a new session id discards the feed and starts a fresh tail; a session is never merged with another.
 * Item ids derive from the absolute byte offset of their line, so prepending a backwards page never changes the id of an
 * item already on screen. A backwards page puts the window in a paged state: later appends are trimmed against the larger
 * paged caps and, once those are exceeded, the reader detaches instead of dropping the history being read.
 *
 * A fresh tail (the first read, a session change, a truncation or [latest]) starts at the most recent user prompt in the
 * bounded tail, so the chat opens on the current turn rather than on the oldest bytes that fit; [hasEarlier] then reports
 * the turns one [earlier] page away. A tail with no user prompt is shown unchanged instead of being blanked. The initial
 * trim never applies to a backward page or a live append.
 *
 * @param terminal the terminal whose foreground PID names the session.
 * @param script the fixed shell body, read from the app's assets.
 * @param exec runs the fixed command on the machine.
 * @param nowMillis the clock for the global-lookup miss cache.
 */
class ClaudeTranscriptReader(
    private val terminal: Terminal,
    private val script: String,
    private val exec: ChatExec,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ChatTranscriptReader {
    private val mapper = ClaudeTranscriptMapper()

    /** The loaded window, oldest first. */
    private val lines: ArrayList<ClaudeTranscriptLine> = ArrayList()

    /** The window's bytes including each line's newline. */
    private var rawBytes: Long = 0L

    /** The session the window belongs to, once the metadata named one. */
    private var sessionId: String? = null

    /** The transcript path relative to `~/.claude/projects`, cached for [sessionId]. */
    private var relPath: String? = null

    /** Whether [relPath] was confirmed by a `@file direct` or `@file found` answer. */
    private var relPathKnown: Boolean = false

    /** The offset just after the last complete line read, or `null` when nothing is loaded. */
    private var cursor: Long? = null

    /** The file offset of the oldest loaded line. */
    private var windowStart: Long = 0L

    /** When the last scan that actually ran was requested, or `null` when none did. */
    private var lastScanAt: Long? = null

    /** Whether the window shows history and refreshes no longer append new bytes. */
    private var detached: Boolean = false

    /**
     * Whether the window was extended backwards by [earlier]. Appends then use the paged caps and, once they are exceeded,
     * pause the feed instead of dropping the pages the user is reading.
     */
    private var paged: Boolean = false

    /** Whether the current window is inside a line larger than one read and must drop through its newline. */
    private var skippingLongLine: Boolean = false

    /** The last mapped items, kept across failed and waiting reads. */
    private var items: List<ChatItem> = emptyList()

    override val hasEarlier: Boolean
        get() = windowStart > 0L

    override suspend fun refresh(): ChatRead {
        val pid = foregroundPid() ?: return snapshot(ChatReadStatus.WaitingMetadata)
        return refreshWith(pid, sessionChanged = false)
    }

    override suspend fun earlier(): ChatRead {
        if (cursor == null || windowStart <= 0L) return snapshot(ChatReadStatus.Ready)
        val pid = foregroundPid() ?: return snapshot(ChatReadStatus.WaitingMetadata)
        val currentSession = sessionId ?: return snapshot(ChatReadStatus.WaitingMetadata)
        val path = relPath ?: return snapshot(ChatReadStatus.ReadError)
        val offset = (windowStart - EARLIER_BYTES).coerceAtLeast(0L)
        val maxBytes = (windowStart - offset).toInt()
        val reply = exchange(
            pid = pid,
            relPath = path,
            offset = offset,
            maxBytes = maxBytes,
            scanSid = "",
            endOffset = null,
        )
        val frame = when (reply) {
            is Exchange.Failure -> return snapshot(ChatReadStatus.ReadError, reason = reply.reason)
            is Exchange.Frame -> reply.frame
        }

        val session = ClaudeSession.parse(frame.metadata)
            ?: return snapshot(ChatReadStatus.WaitingMetadata)
        if (session.sessionId != currentSession) {
            // `/resume` between pages: never prepend the new session's bytes to the old conversation.
            adopt(session)
            return refreshWith(pid, sessionChanged = true)
        }
        if (relPath == null && session.relPath != null) relPath = session.relPath
        if (!acceptFile(frame, scanned = false)) return snapshot(ChatReadStatus.WaitingTranscript)
        if (frame.size < windowStart) {
            resetWindow()
            return refreshWith(pid, sessionChanged = false)
        }

        val split = splitTranscriptLines(frame.start, frame.data, dropLeadingPartial = offset > 0L)
        val older = split.lines.filter { it.offset < windowStart }
        if (older.isNotEmpty()) {
            lines.addAll(0, older)
            rawBytes += older.sumOf { it.bytes.size + 1L }
            windowStart = older.first().offset
        } else {
            // The whole page sits inside one line larger than a read: skip that line so the next tap moves further back
            // instead of running the same command again.
            windowStart = offset
        }
        paged = true
        trimPagedWindow()
        return snapshot(ChatReadStatus.Ready)
    }

    override suspend fun latest(): ChatRead {
        resetWindow()
        return refresh()
    }

    /**
     * The shared refresh path.
     *
     * @param pid the validated foreground PID.
     * @param sessionChanged whether an earlier step of this call already replaced a session.
     * @return the read.
     */
    private suspend fun refreshWith(pid: Long, sessionChanged: Boolean): ChatRead {
        var changed = sessionChanged
        var execs = 0
        var appliedAny = false
        var tail = cursor == null
        while (execs < MAX_EXECS_PER_REFRESH) {
            if (sessionId == null) {
                // First round: fetch the metadata only, because the path is not known until it is parsed in Kotlin.
                val probe = exchange(
                    pid = pid,
                    relPath = "",
                    offset = -1L,
                    maxBytes = MAX_BYTES,
                    scanSid = "",
                    endOffset = null,
                )
                execs++
                val frame = when (probe) {
                    is Exchange.Failure -> return snapshot(ChatReadStatus.ReadError, changed, probe.reason)
                    is Exchange.Frame -> probe.frame
                }
                val session = ClaudeSession.parse(frame.metadata)
                    ?: return snapshot(ChatReadStatus.WaitingMetadata, changed)
                adopt(session)
                tail = true
                continue
            }

            val target = sessionId ?: return snapshot(ChatReadStatus.WaitingMetadata, changed)
            val scanId = scanSid()
            val reply = exchange(
                pid = pid,
                relPath = relPath.orEmpty(),
                offset = if (tail) -1L else (cursor ?: -1L),
                // While detached the window is not appended: one byte is enough for the size and session checks.
                maxBytes = if (detached) DETACHED_PROBE_BYTES else MAX_BYTES,
                scanSid = scanId,
                endOffset = null,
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

            val session = ClaudeSession.parse(frame.metadata)
                ?: return snapshot(ChatReadStatus.WaitingMetadata, changed)
            if (session.sessionId != target) {
                // `/clear` or `/resume`: drop every byte of the old session and read the new tail once.
                adopt(session)
                changed = true
                tail = true
                continue
            }
            if (relPath == null && session.relPath != null) relPath = session.relPath
            if (!acceptFile(frame, scanned = reply.scanned)) {
                return snapshot(ChatReadStatus.WaitingTranscript, changed)
            }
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
     * Applies the file status of one frame.
     *
     * @param frame the frame.
     * @param scanned whether this request actually asked for a scan.
     * @return `false` when the file is missing, `true` otherwise.
     */
    private fun acceptFile(frame: ClaudeTranscriptFrame.Read, scanned: Boolean): Boolean {
        when (val file = frame.file) {
            ClaudeTranscriptFile.Missing -> {
                if (scanned) lastScanAt = nowMillis()
                // A vanished direct path may be found again by a later scan.
                relPathKnown = false
                return false
            }

            ClaudeTranscriptFile.Direct -> {
                relPathKnown = true
                lastScanAt = null
            }

            is ClaudeTranscriptFile.Found -> {
                val sid = sessionId ?: return false
                relPath = "${file.dir}/$sid.jsonl"
                relPathKnown = true
                lastScanAt = null
            }
        }
        return true
    }

    /**
     * Appends one tail or incremental window and trims the oldest lines to the byte and item caps.
     *
     * A tail read also applies the minimal initial window (SPEC §2.5); an increment at the cursor never drops the
     * previous turn.
     *
     * @param frame the frame whose [ClaudeTranscriptFrame.Read.data] and [ClaudeTranscriptFrame.Read.start] are applied.
     * @param tail `true` for a bounded tail read, which replaces the window, or `false` for an increment at the cursor.
     */
    private fun applyData(frame: ClaudeTranscriptFrame.Read, tail: Boolean) {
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
            if (rawBytes - droppedBytes <= MAX_WINDOW_BYTES &&
                mapped.items.size - droppedItems <= MAX_ITEMS
            ) {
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
            if (rawBytes - droppedBytes <= PAGED_WINDOW_BYTES &&
                mapped.items.size - droppedItems <= PAGED_ITEMS
            ) {
                break
            }
        }
        if (drop > 0) {
            lines.subList(lines.size - drop, lines.size).clear()
            rawBytes -= droppedBytes
        }
        items = mapper.map(lines)
    }

    /** Starts a new session: every byte, item and path of the previous one is discarded. */
    private fun adopt(session: ClaudeSession) {
        sessionId = session.sessionId
        relPath = session.relPath
        relPathKnown = false
        lastScanAt = null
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

    /** The scan session id to pass, or empty while [relPath] is confirmed or a miss is still fresh. */
    private fun scanSid(): String {
        if (relPathKnown) return ""
        val sid = sessionId ?: return ""
        val last = lastScanAt
        if (last != null && nowMillis() - last < SCAN_MISS_MS) return ""
        return sid
    }

    /** The validated foreground PID, or `null` when the core has not reported one. */
    private fun foregroundPid(): Long? = terminal.foreground?.pid?.takeIf { it > 0L }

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

    /** One command exchange: either a parsed read frame or a fixed failure. */
    private sealed interface Exchange {
        /**
         * A complete frame.
         *
         * @property frame the parsed frame.
         * @property scanned whether the request carried a scan session id.
         */
        data class Frame(val frame: ClaudeTranscriptFrame.Read, val scanned: Boolean) : Exchange

        /**
         * The command could not produce a frame.
         *
         * @property reason a fixed reason when the harness reported one.
         */
        data class Failure(val reason: ChatReadReason?) : Exchange
    }

    /** Runs one validated read on the machine. Cancellation is rethrown; every other failure is a fixed value. */
    private suspend fun exchange(
        pid: Long,
        relPath: String,
        offset: Long,
        maxBytes: Int,
        scanSid: String,
        endOffset: Long?,
    ): Exchange {
        val argv = try {
            ClaudeTranscriptCommand.argv(
                script,
                ClaudeTranscriptRequest(
                    pid = pid.toString(),
                    relPath = relPath,
                    offset = offset,
                    maxBytes = maxBytes,
                    scanSid = scanSid,
                    endOffset = endOffset,
                ),
            )
        } catch (e: IllegalArgumentException) {
            return Exchange.Failure(null)
        }
        val result: ExecResult = try {
            exec.exec(argv)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Exchange.Failure(null)
        }
        if (result.timedOut || result.truncated) return Exchange.Failure(null)
        val parsed = ClaudeTranscriptCommand.parse(result.stdout)
        if (result.code != 0) {
            // The fixed script reports `nobase64` and `nohome` with a non-zero exit; those reasons must survive.
            return when (parsed) {
                is ClaudeTranscriptFrame.Error -> Exchange.Failure(reasonOf(parsed.error))
                is ClaudeTranscriptFrame.Read -> Exchange.Failure(null)
            }
        }
        return when (parsed) {
            is ClaudeTranscriptFrame.Read -> Exchange.Frame(parsed, scanSid.isNotEmpty())
            is ClaudeTranscriptFrame.Error -> Exchange.Failure(reasonOf(parsed.error))
        }
    }

    /** The fixed reason for a parser error, or `null` for a malformed frame. */
    private fun reasonOf(error: ClaudeTranscriptError): ChatReadReason? = when (error) {
        ClaudeTranscriptError.NoBase64 -> ChatReadReason.NoBase64
        ClaudeTranscriptError.NoHome -> ChatReadReason.NoHome
        ClaudeTranscriptError.Malformed -> null
    }

    private companion object {
        /** The first read's window and each steady read's cap. */
        const val MAX_BYTES: Int = ClaudeTranscriptCommand.MAX_BYTES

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

        /** How long a failed `projects` scan is remembered. The direct path is always checked. */
        const val SCAN_MISS_MS: Long = 10_000L

        /** Bounded drain cap per refresh (up to 4 x 256 KiB = 1 MiB), also covering probe/reset + tail. */
        const val MAX_EXECS_PER_REFRESH: Int = 4

        /** The line separator byte, used only to recognise a read wholly inside a giant line. */
        const val NEWLINE: Byte = 10
    }
}

/**
 * The Claude Code adapter: recognises the CLI, the foreground program or the terminal's argv, and opens a
 * [ClaudeTranscriptReader]. Nothing here parses a terminal screen.
 *
 * @param script the fixed command body, read once from the app's assets.
 */
class ClaudeTranscriptAdapter(private val script: String) : ChatHarnessAdapter {
    override val id: String = "claude-code"

    override fun matches(terminal: Terminal): Boolean =
        TerminalHarness.matches(terminal, CLAUDE_APPS, CLAUDE_PROGRAMS)

    override fun open(machineId: String, terminal: Terminal, exec: ChatExec): ChatTranscriptReader =
        ClaudeTranscriptReader(terminal, script, exec)

    private companion object {
        /** The identifier the core reports in `status.app`. */
        val CLAUDE_APPS: Set<String> = setOf("claude-code")

        /** The CLI binary names, including the package alias some installs use. */
        val CLAUDE_PROGRAMS: Set<String> = setOf("claude", "claude-code")
    }
}
