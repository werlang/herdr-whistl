package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Terminal
import kotlinx.coroutines.CancellationException

/**
 * Reads one Antigravity CLI conversation through the fixed [AntigravityTranscriptCommand] (SPEC §2.5, §5).
 *
 * Antigravity has no per-PID session file, so the reader locates the conversation before reading it: a conversation the
 * foreground PID holds open wins (presence lock, conversation database or brain file), then the conversation already
 * loaded, then a resume UUID in the process argv as process-start information when nothing stronger exists, then a root
 * `conversation_summaries.db` entry whose decoded workspace URI equals the terminal's exact cwd and whose transcript
 * birth time is not older than the terminal. A valid hint whose transcript is not written yet waits for its UUID rather
 * than falling through. A discovered path is cached, so the steady state
 * is one `machine.exec` per poll. The full transcript is preferred when it appears beside the compressed one; a changed
 * path discards the loaded window instead of merging two conversations.
 *
 * A file whose inode changed, or whose size fell below the read cursor, is treated as truncated or replaced and is read
 * again from its tail.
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
 * @param terminal the terminal whose cwd and process identity name the conversation.
 * @param script the fixed shell body, read from the app's assets.
 * @param exec runs the fixed command on the machine.
 * @param indexBlockBytes how much of the transcript one prompt-index call scans.
 * @param nowMillis the clock for relocation and staleness checks.
 */
class AntigravityTranscriptReader(
    private var terminal: Terminal,
    private val script: String,
    private val exec: ChatExec,
    private val indexBlockBytes: Long = INDEX_BLOCK_BYTES,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ChatTranscriptReader {
    private val mapper = AntigravityTranscriptMapper()
    private val window = TranscriptWindow { lines -> mapper.mapDetailed(lines).let { MappedTranscript(it.items, it.perLine) } }
    private val pager = TranscriptPager(window, { status, reason -> snapshot(status, reason = reason) }, ::readPage, ::reloadTail)
    private val prompts = ChatPromptIndexer()

    /** The conversation the window belongs to. */
    private var session: AntigravitySessionRef? = null

    /** When discovery last ran, or `0` before the first one. */
    private var lastLocateAt: Long = 0L

    /** When the transcript last returned bytes, used to notice a conversation that moved. */
    private var lastGrowthAt: Long = 0L

    /** The last file size the command reported, or `-1` before the first read. */
    private var lastSize: Long = -1L

    /** The device and inode of the file the window belongs to, when the host reports it. */
    private var lastFileId: String? = null

    /** Set when the next refresh must run discovery even if the cached conversation looks fresh. */
    private var relocateNow: Boolean = false

    override val hasEarlier: Boolean
        get() = window.hasEarlier

    override fun updateTarget(terminal: Terminal) {
        this.terminal = terminal
    }

    override suspend fun refresh(): ChatRead {
        val hint = AntigravityCommandLine.sessionHint(terminal)
        var changed = false
        val now = nowMillis()
        val current = session
        if (current == null) {
            when (val located = locate(now, current = null, hint = hint)) {
                is Locate.Found -> adopt(located.session, now)

                Locate.Missing, Locate.Ambiguous ->
                    return snapshot(ChatReadStatus.WaitingMetadata, changed)

                is Locate.Failure -> return snapshot(ChatReadStatus.ReadError, changed, located.reason)
            }
        } else if (relocateNow || shouldRelocate(now)) {
            relocateNow = false
            when (val located = locate(now, current = current, hint = hint)) {
                is Locate.Found -> {
                    if (located.session.relPath != current.relPath ||
                        located.session.sessionId != current.sessionId
                    ) {
                        adopt(located.session, now)
                        changed = true
                    } else {
                        session = located.session
                    }
                }

                Locate.Missing, Locate.Ambiguous -> Unit
                is Locate.Failure -> if (window.isEmpty) {
                    return snapshot(ChatReadStatus.ReadError, changed, located.reason)
                }
            }
        }
        return readFresh(now, changed)
    }

    override fun updateReading(atTail: Boolean) {
        window.atTail = atTail
    }

    override suspend fun earlier(): ChatRead = pager.earlier()

    override suspend fun later(): ChatRead = pager.later()

    override suspend fun seek(promptId: Long): ChatRead = pager.seek(promptId)

    override suspend fun indexPrompts(): ChatPromptIndex = prompts.next(::indexKey, ::readIndex)

    override suspend fun latest(): ChatRead {
        resetWindow()
        relocateNow = true
        return refresh()
    }

    private suspend fun reloadTail(): ChatRead {
        dropTruncated()
        return refresh()
    }

    /** Reads one page of the loaded transcript, or recovers when the file was replaced under it. */
    private suspend fun readPage(offset: Long, maxBytes: Int): TranscriptPage {
        val current = session ?: return TranscriptPage.Failed(ChatReadStatus.WaitingMetadata)
        val reply = exchangeRead(AntigravityReadRequest(relPath = current.relPath, offset = offset, maxBytes = maxBytes))
        val frame = when (reply) {
            is Exchange.Failure -> return TranscriptPage.Failed(ChatReadStatus.ReadError, reply.reason)
            is Exchange.Frame -> reply.frame
        }
        if (!frame.filePresent) {
            relocateNow = true
            return TranscriptPage.Failed(ChatReadStatus.WaitingTranscript)
        }
        if (fileReplaced(frame.fileId) || frame.size < (window.cursor ?: 0L)) return TranscriptPage.Reloaded(reloadTail())
        return TranscriptPage.Bytes(frame.start, frame.size, frame.data)
    }

    /** The session and file the prompt index belongs to, or `null` before one is known. */
    private fun indexKey(): String? = session?.let { "${it.sessionId} ${it.relPath}" }

    /** Scans one block for prompts. It leaves the window and the session to the reads that own them. */
    private suspend fun readIndex(from: Long): ChatIndexPage {
        val current = session ?: return ChatIndexPage.Failed
        val reply = exchangeRead(
            AntigravityReadRequest(
                relPath = current.relPath,
                offset = from,
                maxBytes = INDEX_OUTPUT_BYTES,
                indexBlock = indexBlockBytes,
            ),
        )
        val frame = (reply as? Exchange.Frame)?.frame ?: return ChatIndexPage.Failed
        // A replaced file is left to the next refresh, which resets the index together with the window.
        if (!frame.filePresent || fileReplaced(frame.fileId)) return ChatIndexPage.Failed
        if (frame.size < from) return ChatIndexPage.Truncated
        return parseIndexPage(frame.data, mapper::map)
    }

    /** What was read is no longer what the path holds: the window and the index start over. */
    private fun dropTruncated() {
        resetWindow()
        prompts.reset()
    }

    /**
     * The shared read path.
     *
     * @param now the refresh's clock.
     * @param knownChanged whether discovery already replaced the session in this refresh.
     * @return the read.
     */
    private suspend fun readFresh(now: Long, knownChanged: Boolean): ChatRead {
        val changed = knownChanged
        var execs = 0
        var appliedAny = false
        var tail = window.cursor == null
        val target = session ?: return snapshot(ChatReadStatus.WaitingMetadata, changed)
        while (execs < MAX_EXECS_PER_REFRESH) {
            val reply = exchangeRead(
                AntigravityReadRequest(
                    relPath = target.relPath,
                    offset = if (tail) -1L else (window.cursor ?: -1L),
                    // While detached the window is not appended: one byte is enough for the size and file checks.
                    maxBytes = if (window.detached && !tail) DETACHED_PROBE_BYTES else MAX_BYTES,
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
            if (!tail) {
                val position = window.cursor ?: 0L
                if (frame.size < position || fileReplaced(frame.fileId)) {
                    // The file was truncated or replaced: start again from its tail, never merge the two.
                    dropTruncated()
                    lastFileId = frame.fileId
                    tail = true
                    continue
                }
            }
            lastFileId = frame.fileId ?: lastFileId
            if (window.detached && !tail) {
                // The user is reading history; new bytes stay unread until later() or latest().
                return snapshot(ChatReadStatus.Ready, changed)
            }
            val previousCursor = window.cursor
            if (tail) window.loadTail(frame.start, frame.data) else window.append(frame.start, frame.data)
            appliedAny = true
            lastSize = frame.size
            if (frame.data.isNotEmpty()) lastGrowthAt = now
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

    /** Whether a read's file id proves the loaded file was replaced. A host that reports none can only use size. */
    private fun fileReplaced(id: String?): Boolean {
        val previous = lastFileId ?: return false
        return id != null && id != previous
    }

    /**
     * Whether discovery should run again while the loaded transcript has gone quiet. The descriptor/lock hint, not a
     * frozen terminal status, decides a conversation change.
     */
    private fun shouldRelocate(now: Long): Boolean =
        lastSize >= 0L &&
            now - lastGrowthAt >= RELOCATE_STALE_MS &&
            now - lastLocateAt >= RELOCATE_INTERVAL_MS

    /** Starts a new conversation: every byte, item, cursor and file identity of the previous one is discarded. */
    private fun adopt(next: AntigravitySessionRef, now: Long) {
        session = next
        lastLocateAt = now
        lastGrowthAt = now
        lastSize = next.size
        resetWindow()
    }

    /** Drops the loaded conversation but keeps the session identity and cached path. */
    private fun resetWindow() {
        window.reset()
        lastFileId = null
    }

    /** The current state as a [ChatRead], with [ChatReadStatus.Ready] by default. */
    private fun snapshot(
        status: ChatReadStatus,
        sessionChanged: Boolean = false,
        reason: ChatReadReason? = null,
    ): ChatRead = ChatRead(
        status = status,
        items = window.items,
        hasEarlier = hasEarlier,
        sessionId = session?.sessionId,
        detached = window.detached,
        sessionChanged = sessionChanged,
        reason = reason,
    )

    /** The terminal's exact cwd, or `null` when neither the foreground nor the terminal reports one. */
    private fun terminalCwd(): String? =
        (terminal.foreground?.cwd ?: terminal.cwd)?.takeIf { it.isNotEmpty() }

    /** One command exchange: either a parsed frame or a fixed failure. */
    private sealed interface Exchange {
        data class Frame(val frame: AntigravityTranscriptFrame) : Exchange
        data class Failure(val reason: ChatReadReason?) : Exchange
    }

    /** Runs one validated transcript read. Cancellation is rethrown; every other failure is a fixed value. */
    private suspend fun exchangeRead(request: AntigravityReadRequest): Exchange {
        val argv = try {
            AntigravityTranscriptCommand.readArgv(script, request)
        } catch (e: IllegalArgumentException) {
            return Exchange.Failure(null)
        }
        val result = runCatching { exec.exec(argv) }
        val execResult = result.getOrElse {
            if (it is CancellationException) throw it
            return Exchange.Failure(null)
        }
        if (execResult.timedOut || execResult.truncated) return Exchange.Failure(null)
        val parsed = AntigravityTranscriptCommand.parseRead(execResult.stdout)
        val failure = parsed.exceptionOrNull() as? AntigravityTranscriptErrorException
        if (execResult.code != 0) {
            return when (failure?.error) {
                AntigravityTranscriptError.NoBase64 -> Exchange.Failure(ChatReadReason.NoBase64)
                AntigravityTranscriptError.NoHome -> Exchange.Failure(ChatReadReason.NoHome)
                else -> Exchange.Failure(null)
            }
        }
        val frame = parsed.getOrNull()
        return if (frame != null) Exchange.Frame(frame) else Exchange.Failure(reasonOf(failure?.error))
    }

    /** The result of one discovery run. */
    private sealed interface Locate {
        data class Found(val session: AntigravitySessionRef) : Locate
        data object Missing : Locate
        data object Ambiguous : Locate
        data class Failure(val reason: ChatReadReason?) : Locate
    }

    /** Runs the locate command and applies the hint/open/current/metadata rules. */
    private suspend fun locate(now: Long, current: AntigravitySessionRef?, hint: AntigravitySessionHint?): Locate {
        val cwd = terminalCwd().orEmpty()
        val argv = try {
            AntigravityTranscriptCommand.locateArgv(
                script,
                AntigravityLocateRequest(
                    cwd = cwd,
                    createdMs = terminal.createdMs ?: 0L,
                    sessionHint = hint?.id,
                    // A resume flag is process-start information, but that only fixes its order: a descriptor or a
                    // loaded conversation wins, while a valid hint with no transcript yet must still wait for its UUID
                    // instead of letting the metadata fallback adopt another conversation.
                    sessionHintFromInitial = false,
                    pid = terminal.foreground?.pid?.takeIf { it > 0L }?.toString(),
                    currentRelPath = current?.relPath,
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
        val parsed = AntigravityTranscriptCommand.parseLocate(result.stdout)
        val failure = parsed.exceptionOrNull() as? AntigravityTranscriptErrorException
        if (result.code != 0) {
            return when (failure?.error) {
                AntigravityTranscriptError.NoBase64 -> Locate.Failure(ChatReadReason.NoBase64)
                AntigravityTranscriptError.NoHome -> Locate.Failure(ChatReadReason.NoHome)
                else -> Locate.Failure(null)
            }
        }
        val frame = parsed.getOrNull() ?: return Locate.Failure(reasonOf(failure?.error))
        return when (
            val choice = AntigravitySessionLocator.choose(
                candidates = frame.candidates,
                createdMs = terminal.createdMs ?: 0L,
                current = current,
                sessionHint = hint?.id,
                windowTruncated = frame.windowTruncated,
            )
        ) {
            is AntigravityLocation.Found -> Locate.Found(choice.session)
            AntigravityLocation.Missing -> Locate.Missing
            AntigravityLocation.Ambiguous -> Locate.Ambiguous
        }
    }

    /** The fixed reason for a parser error, or `null` for a malformed frame. */
    private fun reasonOf(error: AntigravityTranscriptError?): ChatReadReason? = when (error) {
        AntigravityTranscriptError.NoBase64 -> ChatReadReason.NoBase64
        AntigravityTranscriptError.NoHome -> ChatReadReason.NoHome
        else -> null
    }

    private companion object {
        /** The first read's window and each steady read's cap. */
        const val MAX_BYTES: Int = AntigravityTranscriptCommand.MAX_BYTES

        /** The bytes one detached read requests: enough for the size and file checks, not for the transcript. */
        const val DETACHED_PROBE_BYTES: Int = 1

        /** How long a quiet transcript waits before discovery is tried again. */
        const val RELOCATE_STALE_MS: Long = 5_000L

        /** The shortest interval between discovery runs. */
        const val RELOCATE_INTERVAL_MS: Long = 10_000L
    }
}

/**
 * The Antigravity adapter: recognises the CLI by the core's app id, the foreground program or the terminal's argv, and
 * opens an [AntigravityTranscriptReader]. Nothing here parses a terminal screen.
 *
 * @param script the fixed command body, read once from the app's assets.
 */
class AntigravityTranscriptAdapter(private val script: String) : ChatHarnessAdapter {
    override val id: String = "antigravity"

    override fun matches(terminal: Terminal): Boolean =
        TerminalHarness.matches(terminal, APPS, PROGRAMS)

    override fun open(machineId: String, terminal: Terminal, exec: ChatExec): ChatTranscriptReader =
        AntigravityTranscriptReader(terminal, script, exec)

    private companion object {
        /** The identifiers the core or a CLI report for Antigravity. */
        val APPS: Set<String> = setOf("antigravity", "agy", "antigravity-cli")

        /** The CLI binary names. */
        val PROGRAMS: Set<String> = setOf("agy", "antigravity")
    }
}
