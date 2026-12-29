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
 * A smaller file or a new session id discards the feed and starts a fresh tail; a session is never merged with another.
 *
 * The loaded lines live in a [TranscriptWindow], shared by the JSONL readers: a trailing partial line stays pending, a line
 * larger than one read is clipped instead of skipped, and item ids derive from the absolute byte offset of their line, so
 * paging never changes the id of an item already on screen. [earlier], [later] and [seek] move that window through a
 * [TranscriptPager]; [indexPrompts] scans the file beside it and never touches it.
 *
 * A fresh tail (the first read, a session change, a truncation or [latest]) starts at the most recent user prompt in the
 * bounded tail, so the chat opens on the current turn rather than on the oldest bytes that fit; [hasEarlier] then reports
 * the turns one [earlier] page away. A tail with no user prompt is shown unchanged instead of being blanked. The initial
 * trim never applies to a backward page or a live append.
 *
 * @param terminal the terminal whose foreground PID names the session.
 * @param script the fixed shell body, read from the app's assets.
 * @param exec runs the fixed command on the machine.
 * @param indexBlockBytes how much of the transcript one prompt-index call scans.
 * @param nowMillis the clock for the global-lookup miss cache.
 */
class ClaudeTranscriptReader(
    private val terminal: Terminal,
    private val script: String,
    private val exec: ChatExec,
    private val indexBlockBytes: Long = INDEX_BLOCK_BYTES,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ChatTranscriptReader {
    private val mapper = ClaudeTranscriptMapper()
    private val window = TranscriptWindow(mapper::mapDetailed)
    private val pager = TranscriptPager(window, { status, reason -> snapshot(status, reason = reason) }, ::readPage, ::reloadTail)
    private val prompts = ChatPromptIndexer()

    /** The queued prompts the index saw and whose delivery it did not reach yet. */
    private val indexedQueue: MutableSet<String> = HashSet()

    /** The session the window belongs to, once the metadata named one. */
    private var sessionId: String? = null

    /** The transcript path relative to `~/.claude/projects`, cached for [sessionId]. */
    private var relPath: String? = null

    /** Whether [relPath] was confirmed by a `@file direct` or `@file found` answer. */
    private var relPathKnown: Boolean = false

    /** When the last scan that actually ran was requested, or `null` when none did. */
    private var lastScanAt: Long? = null

    override val hasEarlier: Boolean
        get() = window.hasEarlier

    override suspend fun refresh(): ChatRead {
        val pid = foregroundPid() ?: return snapshot(ChatReadStatus.WaitingMetadata)
        return refreshWith(pid, sessionChanged = false)
    }

    override fun updateReading(atTail: Boolean) {
        window.atTail = atTail
    }

    override suspend fun earlier(): ChatRead = pager.earlier()

    override suspend fun later(): ChatRead = pager.later()

    override suspend fun seek(promptId: Long): ChatRead = pager.seek(promptId)

    override suspend fun indexPrompts(): ChatPromptIndex = prompts.next(::indexKey, ::readIndex)

    override suspend fun latest(): ChatRead {
        window.reset()
        return refresh()
    }

    private suspend fun reloadTail(): ChatRead {
        dropTruncated()
        return refresh()
    }

    /** Reads one page of the loaded session, or recovers when the session or the file was replaced under it. */
    private suspend fun readPage(offset: Long, maxBytes: Int): TranscriptPage {
        val pid = foregroundPid() ?: return TranscriptPage.Failed(ChatReadStatus.WaitingMetadata)
        val currentSession = sessionId ?: return TranscriptPage.Failed(ChatReadStatus.WaitingMetadata)
        val path = relPath ?: return TranscriptPage.Failed(ChatReadStatus.ReadError)
        val reply = exchange(pid = pid, relPath = path, offset = offset, maxBytes = maxBytes, scanSid = "", endOffset = null)
        val frame = when (reply) {
            is Exchange.Failure -> return TranscriptPage.Failed(ChatReadStatus.ReadError, reply.reason)
            is Exchange.Frame -> reply.frame
        }
        val session = ClaudeSession.parse(frame.metadata) ?: return TranscriptPage.Failed(ChatReadStatus.WaitingMetadata)
        if (session.sessionId != currentSession) {
            // `/resume` between pages: never join the new session's bytes to the old conversation.
            adopt(session)
            return TranscriptPage.Reloaded(refreshWith(pid, sessionChanged = true))
        }
        if (!acceptFile(frame, scanned = false)) return TranscriptPage.Failed(ChatReadStatus.WaitingTranscript)
        if (frame.size < (window.cursor ?: 0L)) {
            dropTruncated()
            return TranscriptPage.Reloaded(refreshWith(pid, sessionChanged = false))
        }
        return TranscriptPage.Bytes(frame.start, frame.size, frame.data)
    }

    /** The session and file the prompt index belongs to, or `null` before one is known. */
    private fun indexKey(): String? = sessionId?.let { session -> relPath?.let { "$session $it" } }

    /** Scans one block for prompts. It leaves the window and the session to the reads that own them. */
    private suspend fun readIndex(from: Long): ChatIndexPage {
        val pid = foregroundPid() ?: return ChatIndexPage.Failed
        val path = relPath ?: return ChatIndexPage.Failed
        val reply = exchange(
            pid = pid,
            relPath = path,
            offset = from,
            maxBytes = INDEX_OUTPUT_BYTES,
            scanSid = "",
            endOffset = null,
            indexBlock = indexBlockBytes,
        )
        val frame = (reply as? Exchange.Frame)?.frame ?: return ChatIndexPage.Failed
        if (frame.file == ClaudeTranscriptFile.Missing) return ChatIndexPage.Failed
        if (ClaudeSession.parse(frame.metadata)?.sessionId != sessionId) return ChatIndexPage.Failed
        if (frame.size < from) return ChatIndexPage.Truncated
        return parseIndexPage(frame.data) { lines ->
            if (from == 0L) indexedQueue.clear()
            mapper.mapIndex(lines, indexedQueue)
        }
    }

    /** The file is shorter than what was read: nothing loaded from it is valid any more. */
    private fun dropTruncated() {
        window.reset()
        prompts.reset()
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
        var tail = window.cursor == null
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
                offset = if (tail) -1L else (window.cursor ?: -1L),
                // While detached the window is not appended: one byte is enough for the size and session checks.
                maxBytes = if (window.detached) DETACHED_PROBE_BYTES else MAX_BYTES,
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
            if (!tail && frame.size < (window.cursor ?: 0L)) {
                // The file was truncated or replaced: start again from its tail, never merge the two.
                dropTruncated()
                tail = true
                continue
            }
            if (window.detached && !tail) {
                // The user is reading history; new bytes stay unread until later() or latest().
                return snapshot(ChatReadStatus.Ready, changed)
            }
            val previousCursor = window.cursor
            if (tail) window.loadTail(frame.start, frame.data) else window.append(frame.start, frame.data)
            appliedAny = true
            val nextCursor = window.cursor
            val hasMore = !tail &&
                !window.detached &&
                frame.start + frame.data.size < frame.size &&
                nextCursor != null &&
                (previousCursor == null || nextCursor > previousCursor)
            if (hasMore && execs < MAX_EXECS_PER_REFRESH) {
                continue
            }
            if (tail) pager.fillEmptyTail(MAX_EXECS_PER_REFRESH - execs)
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

    /** Starts a new session: every byte, item and path of the previous one is discarded. */
    private fun adopt(session: ClaudeSession) {
        sessionId = session.sessionId
        relPath = session.relPath
        relPathKnown = false
        lastScanAt = null
        window.reset()
        prompts.reset()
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
        items = window.items,
        hasEarlier = hasEarlier,
        sessionId = sessionId,
        detached = window.detached,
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
        indexBlock: Long? = null,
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
                    indexBlock = indexBlock,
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

        /** The bytes one detached read requests: enough for the size and session checks, not for the transcript. */
        const val DETACHED_PROBE_BYTES: Int = 1

        /** How long a failed `projects` scan is remembered. The direct path is always checked. */
        const val SCAN_MISS_MS: Long = 10_000L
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
