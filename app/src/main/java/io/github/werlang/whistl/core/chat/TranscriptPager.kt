package io.github.werlang.whistl.core.chat

/** The most commands one refresh or one page request runs. */
internal const val MAX_EXECS_PER_REFRESH: Int = 4

/** How many items one line, or one OpenCode row, can contribute before its ids reach the next one's. */
internal const val ITEM_IDS_PER_LINE: Long = 4096L

/** What one page read produced, after the reader checked that it still belongs to the loaded session and file. */
internal sealed interface TranscriptPage {
    /**
     * @property start the file offset [data] starts at.
     * @property size the file's size when it was read.
     */
    class Bytes(val start: Long, val size: Long, val data: ByteArray) : TranscriptPage

    /** The page could not be read; the window is intact. */
    class Failed(val status: ChatReadStatus, val reason: ChatReadReason? = null) : TranscriptPage

    /** The session or the file was replaced, and the reader already dropped the window and read again. */
    class Reloaded(val read: ChatRead) : TranscriptPage
}

/**
 * Moves a [TranscriptWindow] through the file, one bounded read at a time (SPEC §2.5). The Claude, Codex and Antigravity
 * readers differ only in how they fetch and check a page.
 *
 * @param window the reader's window.
 * @param snapshot the reader's current state with a status.
 * @param fetch reads one page at an offset, with a byte cap.
 * @param restart drops the window and reads a fresh tail, for a page that no longer joins it.
 */
internal class TranscriptPager(
    private val window: TranscriptWindow,
    private val snapshot: (ChatReadStatus, ChatReadReason?) -> ChatRead,
    private val fetch: suspend (offset: Long, maxBytes: Int) -> TranscriptPage,
    private val restart: suspend () -> ChatRead,
) {
    private fun ready(): ChatRead = snapshot(ChatReadStatus.Ready, null)

    /** Pages back until something new is visible, the file starts, or [MAX_EXECS_PER_REFRESH] reads ran. */
    suspend fun earlier(): ChatRead {
        if (window.cursor == null) return ready()
        return repeatUntilVisible({ window.hasEarlier }) {
            val before = window.windowStart
            val offset = (before - TranscriptWindow.PAGE_BYTES).coerceAtLeast(0L)
            readPage(offset, (before - offset).toInt()) { page ->
                val joined = window.prepend(page.start, page.data)
                // At the tail the caps drop the oldest lines, this page included: another read would repeat it.
                if (joined && window.windowStart >= before) Step.Stop else Step.of(joined)
            }
        }
    }

    /** Pages a detached window forward until something new is visible, it is live again, or the reads ran out. */
    suspend fun later(): ChatRead = repeatUntilVisible({ window.detached && window.cursor != null }) {
        readPage(window.cursor ?: 0L, TranscriptWindow.PAGE_BYTES) { page ->
            Step.of(window.appendLater(page.start, page.data, page.size))
        }
    }

    /** Opens the window at one prompt with a single read. A failure keeps the previous window. */
    suspend fun seek(promptId: Long): ChatRead {
        if (promptId < 0L) return snapshot(ChatReadStatus.ReadError, null)
        return when (val page = fetch(promptId / ITEM_IDS_PER_LINE, TranscriptWindow.PAGE_BYTES)) {
            is TranscriptPage.Failed -> snapshot(page.status, page.reason)
            is TranscriptPage.Reloaded -> page.read
            is TranscriptPage.Bytes ->
                if (window.openAt(page.start, page.data, page.size, promptId)) ready() else snapshot(ChatReadStatus.ReadError, null)
        }
    }

    /**
     * Completes a fresh tail that showed nothing, because one huge line or hidden entries filled it.
     *
     * @param budget how many reads may still run. A failure is left to the next poll or page.
     */
    suspend fun fillEmptyTail(budget: Int) {
        repeat(budget) {
            if (window.items.isNotEmpty() || !window.hasEarlier) return
            val offset = (window.windowStart - TranscriptWindow.PAGE_BYTES).coerceAtLeast(0L)
            val page = fetch(offset, (window.windowStart - offset).toInt()) as? TranscriptPage.Bytes ?: return
            if (!window.prepend(page.start, page.data, paging = false)) return
        }
    }

    /** What one page did: go on, stop here, or end the whole request with [Done.read]. */
    private sealed interface Step {
        data object Next : Step
        data object Stop : Step
        data object Broken : Step
        class Failed(val status: ChatReadStatus, val reason: ChatReadReason?) : Step
        class Done(val read: ChatRead) : Step

        companion object {
            fun of(joined: Boolean): Step = if (joined) Next else Broken
        }
    }

    private suspend fun readPage(offset: Long, maxBytes: Int, apply: (TranscriptPage.Bytes) -> Step): Step =
        when (val page = fetch(offset, maxBytes)) {
            is TranscriptPage.Failed -> Step.Failed(page.status, page.reason)
            is TranscriptPage.Reloaded -> Step.Done(page.read)
            is TranscriptPage.Bytes -> apply(page)
        }

    private suspend fun repeatUntilVisible(more: () -> Boolean, step: suspend () -> Step): ChatRead {
        val known = window.items.mapTo(HashSet()) { it.id }
        var execs = 0
        while (more() && execs < MAX_EXECS_PER_REFRESH) {
            when (val result = step()) {
                Step.Next -> Unit
                Step.Stop -> return ready()
                Step.Broken -> return restart()
                is Step.Done -> return result.read
                // What earlier pages of this request brought is kept and shown; the next request retries the rest.
                is Step.Failed -> return if (execs > 0) ready() else snapshot(result.status, result.reason)
            }
            execs++
            if (window.items.any { it.id !in known }) break
        }
        return ready()
    }
}
