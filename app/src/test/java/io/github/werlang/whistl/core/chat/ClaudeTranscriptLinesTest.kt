package io.github.werlang.whistl.core.chat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure line splitter the reader uses next round (SPEC §2.5): line-start increments, a tail window that begins inside
 * a line, pending trailing segments, and a multi-byte character split by the window end.
 */
class ClaudeTranscriptLinesTest {

    private fun lines(start: Long, text: String, drop: Boolean = false): ClaudeTranscriptLines =
        splitTranscriptLines(start, text.toByteArray(Charsets.UTF_8), drop)

    private fun texts(chunk: ClaudeTranscriptLines): List<String> = chunk.lines.map { it.bytes.toString(Charsets.UTF_8) }

    /** An increment at a cursor already at a line start returns the first line intact. */
    @Test
    fun anIncrementAtALineStartKeepsTheFirstLine() {
        val chunk = lines(10L, "first\nsecond\n")

        assertEquals(listOf("first", "second"), texts(chunk))
        assertEquals(listOf(10L, 16L), chunk.lines.map { it.offset })
        assertEquals(23L, chunk.cursor)
    }

    /** A tail window drops the partial line before its first newline; a line-start window never does. */
    @Test
    fun aTailWindowDropsOnlyTheLeadingPartialLine() {
        val tail = lines(5L, "ial-prefix\nline\n", drop = true)
        assertEquals(listOf("line"), texts(tail))
        assertEquals(listOf(16L), tail.lines.map { it.offset })
        assertEquals(21L, tail.cursor)

        val fromStart = lines(0L, "first\nsecond\n", drop = true)
        assertEquals(listOf("first", "second"), texts(fromStart))

        val lineStart = lines(10L, "first\nsecond\n", drop = false)
        assertEquals(listOf("first", "second"), texts(lineStart))
    }

    /** A trailing segment without a newline stays pending and leaves the cursor where it was. */
    @Test
    fun aTrailingPartialLineIsPendingAndDoesNotAdvanceTheCursor() {
        val pending = lines(0L, "complete\npartial")
        assertEquals(listOf("complete"), texts(pending))
        assertEquals(9L, pending.cursor)

        val none = lines(20L, "no newline yet")
        assertTrue(none.lines.isEmpty())
        assertEquals(20L, none.cursor)

        val empty = lines(20L, "")
        assertTrue(empty.lines.isEmpty())
        assertEquals(20L, empty.cursor)
    }

    /** A tail window with no newline at all has no complete line and keeps its start pending. */
    @Test
    fun aTailWindowWithoutAnyNewlineIsAllPending() {
        val chunk = lines(7L, "the rest of a line", drop = true)

        assertTrue(chunk.lines.isEmpty())
        assertEquals(7L, chunk.cursor)
    }

    /** A multi-byte character split by the window end is not returned until its bytes are complete. */
    @Test
    fun aMultiByteCharacterSplitAtTheWindowEndStaysPending() {
        val euro = "€".toByteArray(Charsets.UTF_8)
        val firstWindow = "ok\n".toByteArray(Charsets.UTF_8) + euro.copyOfRange(0, 2)
        val first = splitTranscriptLines(0L, firstWindow, dropLeadingPartial = false)

        assertEquals(listOf("ok"), texts(first))
        assertEquals(3L, first.cursor)

        val completed = splitTranscriptLines(first.cursor, "€\n".toByteArray(Charsets.UTF_8), dropLeadingPartial = false)
        assertEquals(listOf("€"), texts(completed))
        assertArrayEquals(euro, completed.lines.single().bytes)
    }

    /** Empty complete lines are kept, because they are real lines for the cursor. */
    @Test
    fun emptyLinesAreReturnedAsCompleteLines() {
        val chunk = lines(0L, "a\n\nb\n")

        assertEquals(listOf("a", "", "b"), texts(chunk))
        assertEquals(5L, chunk.cursor)
    }
}
