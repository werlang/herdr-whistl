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
 * @param terminal the terminal whose cwd and argv name the session.
 * @param script the fixed shell body, read from the app's assets.
 * @param exec runs the fixed command on the machine.
 * @param indexBlockBytes how much of the transcript one prompt-index call scans.
 * @param nowMillis the clock for relocation and staleness checks.
 */
class CodexTranscriptReader(
    private val terminal: Terminal,
    private val script: String,
    private val exec: ChatExec,
    private val indexBlockBytes: Long = INDEX_BLOCK_BYTES,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ChatTranscriptReader {
    private val mapper = CodexTranscriptMapper()
    private val window = TranscriptWindow { lines -> mapper.mapDetailed(lines).let { MappedTranscript(it.items, it.perLine) } }
    private val pager = TranscriptPager(window, { status, reason -> snapshot(status, reason = reason) }, ::readPage, ::reloadTail)
    private val prompts = ChatPromptIndexer()

    /** The rollout the window belongs to. */
    private var session: CodexSessionRef? = null

    /** When discovery last ran, or `0` before the first one. */
    private var lastLocateAt: Long = 0L

    /** When the rollout last returned bytes, used to notice a conversation that moved. */
    private var lastGrowthAt: Long = 0L

    /** The last file size the command reported, or `-1` before the first read. */
    private var lastSize: Long = -1L

    /** Set when the next refresh must run discovery even if the cached rollout looks fresh. */
    private var relocateNow: Boolean = false

    override val hasEarlier: Boolean
        get() = window.hasEarlier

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
                is Locate.Failure -> if (window.isEmpty) {
                    return snapshot(ChatReadStatus.ReadError, reason = located.reason)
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
        window.reset()
        relocateNow = true
        return refresh()
    }

    private suspend fun reloadTail(): ChatRead {
        dropTruncated()
        return refresh()
    }

    /** Reads one page of the loaded rollout, or recovers when the conversation or the file was replaced under it. */
    private suspend fun readPage(offset: Long, maxBytes: Int): TranscriptPage {
        val current = session ?: return TranscriptPage.Failed(ChatReadStatus.WaitingMetadata)
        val reply = exchangeRead(CodexReadRequest(relPath = current.relPath, offset = offset, maxBytes = maxBytes))
        val frame = when (reply) {
            is Exchange.Failure -> return TranscriptPage.Failed(ChatReadStatus.ReadError, reply.reason)
            is Exchange.Frame -> reply.frame
        }
        if (!frame.filePresent) {
            relocateNow = true
            return TranscriptPage.Failed(ChatReadStatus.WaitingTranscript)
        }
        val metadata = confirmed(frame.session)
        if (metadata == null) {
            // The bytes cannot be attributed to this terminal's conversation: never join them to the old window.
            session = null
            dropTruncated()
            relocateNow = true
            return TranscriptPage.Reloaded(snapshot(ChatReadStatus.WaitingMetadata))
        }
        session = current.copy(
            sessionId = metadata.sessionId,
            createdMs = metadata.createdMs.takeIf { it > 0L } ?: current.createdMs,
            cwd = metadata.cwd ?: current.cwd,
        )
        if (metadata.sessionId != current.sessionId) {
            // A confirmed new conversation replaced the path: reload from its tail, keeping no items.
            return TranscriptPage.Reloaded(reloadTail().copy(sessionChanged = true))
        }
        if (frame.size < (window.cursor ?: 0L)) return TranscriptPage.Reloaded(reloadTail())
        return TranscriptPage.Bytes(frame.start, frame.size, frame.data)
    }

    /** The session and file the prompt index belongs to, or `null` before one is known. */
    private fun indexKey(): String? = session?.let { "${it.sessionId} ${it.relPath}" }

    /** Scans one block for prompts. It leaves the window and the session to the reads that own them. */
    private suspend fun readIndex(from: Long): ChatIndexPage {
        val current = session ?: return ChatIndexPage.Failed
        val reply = exchangeRead(
            CodexReadRequest(
                relPath = current.relPath,
                offset = from,
                maxBytes = INDEX_OUTPUT_BYTES,
                indexBlock = indexBlockBytes,
            ),
        )
        val frame = (reply as? Exchange.Frame)?.frame ?: return ChatIndexPage.Failed
        if (!frame.filePresent || confirmed(frame.session)?.sessionId != current.sessionId) return ChatIndexPage.Failed
        if (frame.size < from) return ChatIndexPage.Truncated
        return parseIndexPage(frame.data, mapper::map)
    }

    /** What was read is no longer what the path holds: the window and the index start over. */
    private fun dropTruncated() {
        window.reset()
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
        var changed = knownChanged
        var execs = 0
        var appliedAny = false
        var tail = window.cursor == null
        var target = session ?: return snapshot(ChatReadStatus.WaitingMetadata, changed)
        while (execs < MAX_EXECS_PER_REFRESH) {
            val reply = exchangeRead(
                CodexReadRequest(
                    relPath = target.relPath,
                    offset = if (tail) -1L else (window.cursor ?: -1L),
                    // While detached the window is not appended: one byte is enough for the size and session checks.
                    maxBytes = if (window.detached) DETACHED_PROBE_BYTES else MAX_BYTES,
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
                dropTruncated()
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
                dropTruncated()
                changed = true
                tail = true
                continue
            }
            target = target.copy(
                createdMs = metadata.createdMs.takeIf { it > 0L } ?: target.createdMs,
                cwd = metadata.cwd ?: target.cwd,
            )
            session = target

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

    /**
     * Whether discovery should run again while the cached rollout has gone quiet. The reader's terminal is a snapshot,
     * so its status cannot gate this: the descriptor hint, not a frozen `working` value, decides a session change.
     */
    private fun shouldRelocate(now: Long): Boolean =
        lastSize >= 0L &&
            now - lastGrowthAt >= RELOCATE_STALE_MS &&
            now - lastLocateAt >= RELOCATE_INTERVAL_MS

    /** Starts a new session: every byte, item and cursor of the previous one is discarded. */
    private fun adopt(next: CodexSessionRef, now: Long) {
        session = next
        lastLocateAt = now
        lastGrowthAt = now
        lastSize = next.size
        window.reset()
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

        /** The bytes one detached read requests: enough for the size and session checks, not for the transcript. */
        const val DETACHED_PROBE_BYTES: Int = 1

        /** How long a quiet rollout waits before discovery is tried again. */
        const val RELOCATE_STALE_MS: Long = 5_000L

        /** The shortest interval between discovery runs. */
        const val RELOCATE_INTERVAL_MS: Long = 10_000L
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
