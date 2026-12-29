package io.github.werlang.whistl.core.chat

/**
 * The bounded window of JSONL lines the Claude, Codex and Antigravity readers share (SPEC §2.5).
 *
 * The window is one contiguous byte range of the file: from [windowStart], the oldest byte read, to [cursor], where the
 * next forward read starts. It holds complete lines only. Two rules keep paging sound:
 *
 * - [windowStart] moves only when bytes enter or leave the old edge, so a poll never undoes the progress of a page;
 * - a line larger than one read becomes a clipped line at its real offset instead of being skipped. Going back, the pages
 *   inside it are remembered in [openHead] until its start appears; going forward, [openTail] waits for its newline.
 *
 * While following the tail the window keeps 200 items or 1 MiB. Once paged it keeps 600 items or 3 MiB, and [atTail]
 * decides which edge gives way: the oldest lines while the person reads the newest messages, otherwise the newest ones,
 * which detaches the window from the live feed.
 *
 * @param map turns the lines into items and per-line counts.
 */
internal class TranscriptWindow(private val map: (List<ClaudeTranscriptLine>) -> MappedTranscript) {
    private val lines: ArrayList<ClaudeTranscriptLine> = ArrayList()

    /** The line [windowStart] is inside of, once a backward page began in the middle of one larger than a read. */
    private var openHead: OpenHead? = null

    /** The line [cursor] is inside of, once a forward read ended in the middle of one larger than a read. */
    private var openTail: OpenTail? = null

    /** Where the next forward read starts, or `null` when nothing was read. */
    var cursor: Long? = null
        private set

    /** The oldest byte read; everything before it is still to be paged. */
    var windowStart: Long = 0L
        private set

    /** Whether the window shows history and refreshes no longer append new bytes. */
    var detached: Boolean = false
        private set

    /** Whether the window left the initial tail, so the larger caps apply. */
    var paged: Boolean = false
        private set

    /** Whether the person is reading the newest messages; see the class rule on which edge is trimmed. */
    var atTail: Boolean = false

    /** The mapped window. */
    var items: List<ChatItem> = emptyList()
        private set

    val hasEarlier: Boolean get() = windowStart > 0L

    val isEmpty: Boolean get() = lines.isEmpty()

    /**
     * @property end the offset after the line's newline, or `null` while that was not read either.
     * @property head the first known bytes of the line.
     * @property tail the last known bytes of the line.
     */
    private class OpenHead(val end: Long?, val head: ByteArray, val tail: ByteArray)

    /**
     * @property offset the line's first byte.
     * @property shown whether the line is mapped before its end arrives, because the window was opened at it.
     */
    private class OpenTail(val offset: Long, val head: ByteArray, val tail: ByteArray, val shown: Boolean = false)

    /** Drops everything loaded. [atTail] stays, because it describes the person and not the bytes. */
    fun reset() {
        lines.clear()
        openHead = null
        openTail = null
        cursor = null
        windowStart = 0L
        detached = false
        paged = false
        items = emptyList()
    }

    /**
     * Replaces the window with a bounded tail read, starting at the most recent prompt it holds.
     *
     * @param start the file offset of [data], which may be inside a line.
     */
    fun loadTail(start: Long, data: ByteArray) {
        reset()
        val newline = if (start > 0L) data.indexOf(NEWLINE) else -1
        if (start > 0L && newline < 0) {
            // The whole tail is inside one line whose start and end are both unknown.
            if (data.isNotEmpty()) openHead = OpenHead(null, data.clipHead(), data.clipTail())
            windowStart = start
            cursor = start + data.size
            return
        }
        windowStart = start + newline + 1
        cursor = windowStart
        feed(data, newline + 1)
        trimToLastPrompt()
    }

    /**
     * Appends the bytes read at [cursor] while following the tail.
     *
     * @return `false` when [start] is not the cursor, which leaves the window untouched.
     */
    fun append(start: Long, data: ByteArray): Boolean {
        if (start != cursor) return false
        feed(data, 0)
        when {
            !paged -> dropOldest(MAX_WINDOW_BYTES, MAX_ITEMS)
            atTail -> dropOldest(PAGED_WINDOW_BYTES, PAGED_ITEMS)
            else -> {
                // The person is reading history: keep what is loaded and pause the feed instead of dropping it.
                val mapped = map(view())
                items = mapped.items
                if (isOver(mapped, PAGED_WINDOW_BYTES, PAGED_ITEMS)) detached = true
            }
        }
        return true
    }

    /**
     * Appends the next page of a detached window, dropping the oldest lines beyond the paged caps. The window is live
     * again once the page reaches the end of the file.
     *
     * @param size the file's size when the page was read.
     * @return `false` when [start] is not the cursor, which leaves the window untouched.
     */
    fun appendLater(start: Long, data: ByteArray, size: Long): Boolean {
        if (start != cursor) return false
        feed(data, 0)
        dropOldest(PAGED_WINDOW_BYTES, PAGED_ITEMS)
        if (start + data.size >= size) detached = false
        return true
    }

    /**
     * Prepends the page that ends exactly at [windowStart].
     *
     * @param paging `true` for a page the person asked for; `false` to complete a tail that showed nothing.
     * @return `false` when the page does not join the window, because the file changed under it.
     */
    fun prepend(start: Long, data: ByteArray, paging: Boolean = true): Boolean {
        val open = openHead
        if (data.isEmpty() || start + data.size != windowStart) return false
        if (open == null && data.last() != NEWLINE) return false
        if (paging) paged = true

        val older = ArrayList<ClaudeTranscriptLine>()
        var end = data.size
        if (open != null) {
            val newline = data.indexOfLast { it == NEWLINE }
            val head = (data.copyOfRange(newline + 1, minOf(data.size, newline + 1 + CLIP_HEAD_BYTES)) + open.head).clipHead()
            if (newline < 0 && start > 0L) {
                openHead = OpenHead(open.end, head, open.tail)
                windowStart = start
                return true
            }
            val offset = start + newline + 1
            openHead = null
            if (open.end == null) {
                openTail = OpenTail(offset, head, open.tail)
            } else {
                older += ClaudeTranscriptLine(offset, clipTranscriptLine(head, open.tail), open.end)
            }
            end = newline + 1
            windowStart = offset
        }
        if (end > 0) {
            val first = if (start == 0L) 0 else data.indexOf(NEWLINE) + 1
            if (first < end) {
                older.addAll(0, completeLines(start, data, first, end))
                windowStart = start + first
            } else if (open == null) {
                val line = data.copyOf(end - 1)
                openHead = OpenHead(start + end, line.clipHead(), line.clipTail())
                windowStart = start
            }
            // Otherwise the rest of the page is a fragment of a line that may well fit one read: the next page gets it.
        }
        lines.addAll(0, older)
        when {
            !paging -> trimToLastPrompt()
            atTail -> dropOldest(PAGED_WINDOW_BYTES, PAGED_ITEMS)
            else -> dropNewest()
        }
        return true
    }

    /**
     * Replaces the window with one that starts exactly at a prompt.
     *
     * @param promptId the id of the [ChatItem.User] the line at [start] must map to.
     * @param size the file's size when the page was read.
     * @return `false` when that line is not the prompt, which leaves the window untouched.
     */
    fun openAt(start: Long, data: ByteArray, size: Long, promptId: Long): Boolean {
        val newline = data.indexOf(NEWLINE)
        val first = when {
            newline >= 0 -> data.copyOf(newline)
            data.size >= PAGE_BYTES -> clipTranscriptLine(data.clipHead(), ByteArray(0))
            else -> return false
        }
        val prompt = map(listOf(ClaudeTranscriptLine(start, first))).items
        if (prompt.none { it is ChatItem.User && it.id == promptId }) return false
        reset()
        windowStart = start
        cursor = start
        feed(data, 0)
        openTail?.takeIf { lines.isEmpty() }?.let { openTail = OpenTail(it.offset, it.head, it.tail, shown = true) }
        paged = true
        detached = start + data.size < size
        dropNewest()
        return true
    }

    /** Adds the complete lines of [data] from [from], which is the byte at [cursor], and moves the cursor past them. */
    private fun feed(data: ByteArray, from: Int) {
        var at = from
        var position = cursor ?: return
        val tail = openTail
        val head = openHead?.takeIf { it.end == null }
        if (tail != null || head != null) {
            var newline = at
            while (newline < data.size && data[newline] != NEWLINE) newline++
            val known = (tail?.tail ?: head?.tail ?: ByteArray(0)) + data.copyOfRange(at, newline)
            val kept = known.clipTail()
            position += newline - at
            val ended = newline < data.size
            if (ended) position++
            if (tail != null) {
                openTail = if (ended) null else OpenTail(tail.offset, tail.head, kept, tail.shown)
                if (ended) lines += ClaudeTranscriptLine(tail.offset, clipTranscriptLine(tail.head, kept), position)
            } else if (head != null) {
                openHead = OpenHead(if (ended) position else null, head.head, kept)
            }
            cursor = position
            if (!ended) return
            at = newline + 1
        }
        val end = data.indexOfLast { it == NEWLINE } + 1
        if (end > at) {
            lines += completeLines(position - at, data, at, end)
            position += end - at
            at = end
        }
        if (data.size - at >= PAGE_BYTES) {
            // One line is larger than a read: keep its start and go on until its newline.
            val rest = data.copyOfRange(at, data.size)
            openTail = OpenTail(position, rest.clipHead(), rest.clipTail())
            position += rest.size
        }
        // A shorter trailing segment stays pending: the cursor does not move past it, so the next read completes it.
        cursor = position
    }

    /** The lines of [data] in `[from, end)`, which starts at a line start and ends after a newline. */
    private fun completeLines(base: Long, data: ByteArray, from: Int, end: Int): List<ClaudeTranscriptLine> =
        splitTranscriptLines(base + from, data.copyOfRange(from, end), dropLeadingPartial = false).lines

    /** The lines to map: the complete ones, and the unfinished prompt the window was opened at. */
    private fun view(): List<ClaudeTranscriptLine> {
        val tail = openTail?.takeIf { it.shown } ?: return lines
        return lines + ClaudeTranscriptLine(tail.offset, clipTranscriptLine(tail.head, ByteArray(0)))
    }

    private fun sizes(): LongArray = LongArray(lines.size) { lines[it].bytes.size + 1L }

    private fun isOver(mapped: MappedTranscript, byteCap: Long, itemCap: Int): Boolean =
        sizes().sum() > byteCap || mapped.items.size > itemCap

    /** Moves a fresh window to its most recent prompt, then applies the live caps. */
    private fun trimToLastPrompt() {
        val mapped = map(lines)
        removeOldest(initialTailDropCount(mapped.items, mapped.perLine))
        dropOldest(MAX_WINDOW_BYTES, MAX_ITEMS)
    }

    private fun dropOldest(byteCap: Long, itemCap: Int) {
        val mapped = map(view())
        val drop = oldestDropCount(sizes(), mapped.perLine.copyOf(lines.size), byteCap, itemCap)
        removeOldest(drop)
        items = if (drop == 0) mapped.items else map(view()).items
    }

    private fun removeOldest(count: Int) {
        if (count == 0) return
        lines.subList(0, count).clear()
        openHead = null
        windowStart = lines.first().offset
    }

    /** Applies the paged caps at the newest edge. The cursor goes back with it, so a later page leaves no gap. */
    private fun dropNewest() {
        val mapped = map(view())
        items = mapped.items
        if (lines.isEmpty() || !isOver(mapped, PAGED_WINDOW_BYTES, PAGED_ITEMS)) return
        detached = true
        val drop = newestDropCount(sizes(), mapped.perLine.copyOf(lines.size), PAGED_WINDOW_BYTES, PAGED_ITEMS)
        lines.subList(lines.size - drop, lines.size).clear()
        openTail = null
        cursor = lines.last().end
        items = map(lines).items
    }

    private fun ByteArray.clipHead(): ByteArray = if (size <= CLIP_HEAD_BYTES) this else copyOf(CLIP_HEAD_BYTES)

    private fun ByteArray.clipTail(): ByteArray =
        if (size <= CLIP_TAIL_BYTES) this else copyOfRange(size - CLIP_TAIL_BYTES, size)

    companion object {
        /** One read in either direction. A line that does not fit it is clipped. */
        const val PAGE_BYTES: Int = 256 * 1024

        /** The window's cap while following the tail. */
        const val MAX_WINDOW_BYTES: Long = 1024 * 1024

        /** The most items kept while following the tail. */
        const val MAX_ITEMS: Int = 200

        /** The window's cap once it was paged. */
        const val PAGED_WINDOW_BYTES: Long = 3L * 1024 * 1024

        /** The most items kept once it was paged. */
        const val PAGED_ITEMS: Int = 600

        private const val NEWLINE: Byte = 10
    }
}
