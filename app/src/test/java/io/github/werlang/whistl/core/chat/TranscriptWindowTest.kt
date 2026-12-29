package io.github.werlang.whistl.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared JSONL window over bytes in memory: what each kind of read does to its two edges. */
class TranscriptWindowTest {

    private val page = TranscriptWindow.PAGE_BYTES
    private val mapper = ClaudeTranscriptMapper()
    private val window = TranscriptWindow(mapper::mapDetailed)

    private fun user(text: String): String = """{"type":"user","message":{"content":"$text"}}""" + "\n"

    private fun hidden(bytes: Int): String = """{"type":"progress","data":"${"h".repeat(bytes)}"}""" + "\n"

    /** A file small enough to keep in memory, with the reads the scripts run on it. */
    private inner class Source(vararg lines: String) {
        var bytes: ByteArray = lines.joinToString("").toByteArray()

        fun loadTail() {
            val start = (bytes.size - page).coerceAtLeast(0)
            window.loadTail(start.toLong(), bytes.copyOfRange(start, bytes.size))
        }

        fun earlier(): Boolean {
            val end = window.windowStart.toInt()
            val start = (end - page).coerceAtLeast(0)
            return window.prepend(start.toLong(), bytes.copyOfRange(start, end))
        }

        private fun next(): Pair<Long, ByteArray> {
            val start = window.cursor!!.toInt()
            return start.toLong() to bytes.copyOfRange(start, minOf(bytes.size, start + page))
        }

        fun append(): Boolean = next().let { (start, data) -> window.append(start, data) }

        fun later(): Boolean = next().let { (start, data) -> window.appendLater(start, data, bytes.size.toLong()) }

        fun openAt(offset: Int): Boolean {
            val data = bytes.copyOfRange(offset, minOf(bytes.size, offset + page))
            return window.openAt(offset.toLong(), data, bytes.size.toLong(), offset * 4096L)
        }
    }

    private fun prompts(): List<String> = window.items.filterIsInstance<ChatItem.User>().map { it.text.take(12) }

    @Test
    fun anAppendWithoutNewBytesKeepsTheProgressOfAPageInsideAGiantLine() {
        val source = Source(user("first"), hidden(3 * page), user("last"))
        source.loadTail()
        assertTrue(source.earlier())
        val reached = window.windowStart

        assertTrue(source.append())

        assertEquals(reached, window.windowStart)
        var pages = 0
        while (window.hasEarlier) {
            assertTrue(source.earlier())
            pages++
        }
        assertTrue("$pages pages", pages <= 3)
        assertEquals(listOf("first", "last"), prompts())
    }

    @Test
    fun aTailInsideAGiantLineStillHasEarlierAndCompletesBothWays() {
        val source = Source(user("first"), hidden(2 * page).trimEnd())
        source.loadTail()
        assertTrue(window.items.isEmpty())
        assertTrue(window.hasEarlier)

        // The line's end arrives before its start was found, then the start is found going back.
        source.bytes += ("\n" + user("after")).toByteArray()
        assertTrue(source.append())
        assertEquals(listOf("after"), prompts())
        while (window.hasEarlier) assertTrue(source.earlier())
        assertEquals(listOf("first", "after"), prompts())
        assertEquals(source.bytes.size.toLong(), window.cursor)
    }

    @Test
    fun anUnfinishedGiantPromptAppearsOnceItsStartAndEndAreKnown() {
        val source = Source(user("first"), user("g".repeat(2 * page)).trimEnd())
        source.loadTail()
        while (window.hasEarlier) assertTrue(source.earlier())
        assertEquals(listOf("first"), prompts())

        source.bytes += "\n".toByteArray()
        assertTrue(source.append())

        assertEquals(listOf("first", "g".repeat(12)), prompts())
        assertEquals(user("first").length * 4096L, window.items.last().id)
    }

    @Test
    fun aLineThatFitsOneReadIsNeverClippedBesideAGiantOne() {
        val whole = user("w".repeat(60 * 1024))
        // The page that finds the giant line's start ends with a fragment of the whole line.
        val source = Source(whole, hidden(2 * page - whole.length / 2), user("last"))
        source.loadTail()
        while (window.hasEarlier) assertTrue(source.earlier())
        assertEquals(listOf("w".repeat(12), "last"), prompts())
        assertEquals(0L, window.items.first().id)
    }

    @Test
    fun theReadingEdgeDecidesWhatACappedWindowDrops() {
        val source = Source(*Array(2_000) { user("p-$it-" + "x".repeat(300)) })
        source.loadTail()
        window.atTail = true
        repeat(4) { assertTrue(source.earlier()) }
        assertFalse("reading the tail keeps the window live", window.detached)
        assertEquals(TranscriptWindow.PAGED_ITEMS, window.items.size)
        assertTrue(prompts().last().startsWith("p-1999"))

        window.atTail = false
        assertTrue(source.earlier())
        assertTrue(window.detached)
        assertEquals(TranscriptWindow.PAGED_ITEMS, window.items.size)
        assertFalse(prompts().last().startsWith("p-1999"))
    }

    @Test
    fun aPagedAppendOverTheCapsDropsTheOldestAtTheTailAndPausesOtherwise() {
        fun paged(): Source = Source(*Array(700) { user("p-$it") }).also { source ->
            source.loadTail()
            window.atTail = false
            source.earlier()
            repeat(20) { source.bytes += user("new-$it").toByteArray() }
        }
        // The first page back already cut the newest prompts, so go forward to the end first.
        val live = paged()
        while (window.detached) assertTrue(live.later())
        live.bytes += user("newest").toByteArray()
        window.atTail = true
        assertTrue(live.append())
        assertFalse(window.detached)
        assertEquals("newest", prompts().last())
        assertEquals(TranscriptWindow.PAGED_ITEMS, window.items.size)

        live.bytes += user("one more").toByteArray()
        window.atTail = false
        assertTrue(live.append())
        assertTrue(window.detached)
        assertEquals("nothing is dropped while reading above", TranscriptWindow.PAGED_ITEMS + 1, window.items.size)
    }

    @Test
    fun pagingForwardAfterACutLeavesNoGapAndNoDuplicate() {
        val count = 3_000
        val source = Source(*Array(count) { user("p-$it-" + "y".repeat(500)) })
        source.loadTail()
        while (window.hasEarlier) assertTrue(source.earlier())
        assertTrue(window.detached)
        val seen = LinkedHashSet(window.items.map { it.id })
        var previous = window.items.map { it.id }
        while (window.detached) {
            assertTrue(source.later())
            val ids = window.items.map { it.id }
            assertEquals("a window never repeats an item", ids.size, ids.toSet().size)
            assertTrue("consecutive windows overlap", ids.first() in previous)
            seen += ids
            previous = ids
        }
        var offset = 0L
        val all = List(count) { index -> (offset * 4096L).also { offset += user("p-$index-" + "y".repeat(500)).length } }
        assertEquals(all, seen.toList())
        assertEquals(source.bytes.size.toLong(), window.cursor)
    }

    @Test
    fun aWindowOpensOnlyAtTheStartOfThePrompt() {
        val source = Source(user("first"), user("second"), hidden(10), user("third"))
        source.loadTail()
        val before = window.items
        assertFalse("inside a line", source.openAt(3))
        assertFalse("a line that is not a prompt", source.openAt(user("first").length + user("second").length))
        assertEquals(before, window.items)

        assertTrue(source.openAt(user("first").length))
        assertEquals(listOf("second", "third"), prompts())
        assertTrue(window.hasEarlier)
        assertFalse("the page reached the end of the file", window.detached)
    }
}
