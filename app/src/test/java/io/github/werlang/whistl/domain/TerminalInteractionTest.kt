package io.github.werlang.whistl.domain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure unit tests (no Android/Compose) for terminal grid coordinate mapping, xterm mouse byte encoding, and
 * cell-range text extraction.
 */
class TerminalInteractionTest {

    private val metrics = TerminalGridMetrics(
        cellWidth = 10f,
        lineHeight = 20f,
        paddingPx = 12f,
    )

    @Test
    fun hitTestProgramGridMapsExactCoordinatesWithScrollOffset() {
        val history = List(5) { listOf(CellRun("hist$it", col = 0, cells = 5)) }
        val screen = List(4) { listOf(CellRun("row$it", col = 0, cells = 4)) }
        val frame = TerminalFrame(
            lines = history + screen,
            screenStart = 5,
            cursorLine = 5,
            cols = 10,
            rows = 4,
            mouseTrackingMode = MouseTrackingMode.Click,
            sgrMouseModeEnabled = true,
        )
        // Scrolled down by 5 history lines (100px): viewport top shows screen row 0.
        // Touch inside 0-based col 4, screen row 2 -> 1-based (5, 3).
        val point = TerminalGrid.hitTestProgramGrid(
            x = 12f + 4.5f * 10f,
            y = 12f + 2.5f * 20f,
            scrollOffsetY = 5 * 20f,
            metrics = metrics,
            frame = frame,
        )
        assertEquals(TerminalGridPoint(col = 5, row = 3), point)
    }

    @Test
    fun hitTestProgramGridHandlesLastColumnOfLine() {
        val frame = TerminalFrame(
            lines = List(3) { listOf(CellRun("0123456789", col = 0, cells = 10)) },
            screenStart = 0,
            cursorLine = 0,
            cols = 10,
            rows = 3,
        )
        // Last column (0-based 9 -> 1-based 10), last row (0-based 2 -> 1-based 3).
        val lastCell = TerminalGrid.hitTestProgramGrid(
            x = 12f + 9.9f * 10f,
            y = 12f + 2.9f * 20f,
            scrollOffsetY = 0f,
            metrics = metrics,
            frame = frame,
        )
        assertEquals(TerminalGridPoint(col = 10, row = 3), lastCell)

        // One pixel past the last column is outside the grid.
        val pastLastCol = TerminalGrid.hitTestProgramGrid(
            x = 12f + 10f * 10f,
            y = 12f + 0.5f * 20f,
            scrollOffsetY = 0f,
            metrics = metrics,
            frame = frame,
        )
        assertNull(pastLastCol)
    }

    @Test
    fun hitTestProgramGridHandlesWideCharacterCells() {
        // Line: "ab" (cols 0..1), wide "中" (cols 2..3), "x" (col 4).
        val line = listOf(
            CellRun("ab", col = 0, cells = 2),
            CellRun("中", col = 2, cells = 2),
            CellRun("x", col = 4, cells = 1),
        )
        val frame = TerminalFrame(lines = listOf(line), screenStart = 0, cursorLine = 0, cols = 10, rows = 1)

        // First half of wide char -> col 3 (1-based).
        assertEquals(
            TerminalGridPoint(col = 3, row = 1),
            TerminalGrid.hitTestProgramGrid(12f + 2.2f * 10f, 12f + 5f, 0f, metrics, frame),
        )
        // Second half (continuation cell) of wide char -> col 4 (1-based).
        assertEquals(
            TerminalGridPoint(col = 4, row = 1),
            TerminalGrid.hitTestProgramGrid(12f + 3.2f * 10f, 12f + 5f, 0f, metrics, frame),
        )
        // Character 'x' after wide char -> col 5 (1-based), not col 4.
        assertEquals(
            TerminalGridPoint(col = 5, row = 1),
            TerminalGrid.hitTestProgramGrid(12f + 4.5f * 10f, 12f + 5f, 0f, metrics, frame),
        )
    }

    @Test
    fun hitTestProgramGridReturnsNullOutsideContentAndInScrollbackHistory() {
        val history = List(3) { listOf(CellRun("h$it", col = 0, cells = 2)) }
        val screen = List(2) { listOf(CellRun("s$it", col = 0, cells = 2)) }
        val frame = TerminalFrame(lines = history + screen, screenStart = 3, cursorLine = 3, cols = 8, rows = 2)

        // Inside top/left padding -> null.
        assertNull(TerminalGrid.hitTestProgramGrid(5f, 20f, 0f, metrics, frame))
        assertNull(TerminalGrid.hitTestProgramGrid(20f, 5f, 0f, metrics, frame))
        // Inside scrollback history (line 1 < screenStart 3) -> null.
        assertNull(TerminalGrid.hitTestProgramGrid(12f + 15f, 12f + 1.5f * 20f, 0f, metrics, frame))
        // Below the last line -> null.
        assertNull(TerminalGrid.hitTestProgramGrid(12f + 15f, 12f + 5.5f * 20f, 0f, metrics, frame))
    }

    @Test
    fun mouseTrackingNoneProducesZeroBytes() {
        assertEquals(0, TerminalMouse.encodePrimaryClick(5, 3, MouseTrackingMode.None, sgr = true).size)
        assertEquals(0, TerminalMouse.encodePrimaryClick(5, 3, MouseTrackingMode.None, sgr = false).size)
    }

    @Test
    fun clickWithSgrEncodesExactPressAndRelease() {
        val press = TerminalMouse.encodePrimaryPress(col = 5, row = 3, sgr = true)
        val release = TerminalMouse.encodePrimaryRelease(col = 5, row = 3, sgr = true)
        val full = TerminalMouse.encodePrimaryClick(col = 5, row = 3, mode = MouseTrackingMode.Click, sgr = true)

        assertEquals("\u001b[<0;5;3M", String(press, Charsets.US_ASCII))
        assertEquals("\u001b[<0;5;3m", String(release, Charsets.US_ASCII))
        assertEquals("\u001b[<0;5;3M\u001b[<0;5;3m", String(full, Charsets.US_ASCII))
    }

    @Test
    fun clickWithoutSgrEncodesClassicCsiMAndClampsAt223() {
        val press = TerminalMouse.encodePrimaryPress(col = 5, row = 3, sgr = false)
        val release = TerminalMouse.encodePrimaryRelease(col = 5, row = 3, sgr = false)
        val expectedPress = byteArrayOf(0x1B, '['.code.toByte(), 'M'.code.toByte(), 32, (32 + 5).toByte(), (32 + 3).toByte())
        val expectedRelease = byteArrayOf(0x1B, '['.code.toByte(), 'M'.code.toByte(), 35, (32 + 5).toByte(), (32 + 3).toByte())

        assertArrayEquals(expectedPress, press)
        assertArrayEquals(expectedRelease, release)
        assertArrayEquals(
            expectedPress + expectedRelease,
            TerminalMouse.encodePrimaryClick(col = 5, row = 3, mode = MouseTrackingMode.Click, sgr = false),
        )

        // Column > 191 (and > 223) clamps coordinate at 223 so 32 + 223 = 255 fits in one unsigned byte without overflow.
        val clampedPress = TerminalMouse.encodePrimaryPress(col = 250, row = 240, sgr = false)
        assertArrayEquals(
            byteArrayOf(
                0x1B,
                '['.code.toByte(),
                'M'.code.toByte(),
                32,
                (32 + 223).toByte(),
                (32 + 223).toByte(),
            ),
            clampedPress,
        )
    }

    @Test
    fun selectionExtractTextPreservesNewlinesTrimsPaddingAndDoesNotDuplicateWideChars() {
        val frame = TerminalFrame(
            lines = listOf(
                listOf(CellRun("hello   ", col = 0, cells = 8)),
                listOf(
                    CellRun("a", col = 0, cells = 1),
                    CellRun("中", col = 1, cells = 2),
                    CellRun("😀", col = 3, cells = 2),
                    CellRun("z", col = 5, cells = 1),
                ),
                listOf(CellRun("world", col = 0, cells = 5)),
            ),
            screenStart = 0,
            cursorLine = -1,
            cols = 20,
            rows = 3,
        )

        // Multi-line selection trims trailing padding on line 0 and keeps wide glyphs once.
        val multi = TerminalSelection(
            anchor = TerminalCellPos(line = 0, col = 0),
            focus = TerminalCellPos(line = 2, col = 4),
        )
        assertEquals("hello\na中😀z\nworld", multi.extractText(frame))

        // Selection starting on the continuation cell (col 2) of "中" and ending on first cell (col 3) of "😀".
        val wideEdge = TerminalSelection(
            anchor = TerminalCellPos(line = 1, col = 3),
            focus = TerminalCellPos(line = 1, col = 2),
        )
        assertEquals("中😀", wideEdge.extractText(frame))
    }

    @Test
    fun selectionExtractTextHandlesEmptyLinesInvertedDragAndSurrogatePairRuns() {
        val frame = TerminalFrame(
            lines = listOf(
                listOf(CellRun("first", col = 0, cells = 5)),
                emptyList(),
                listOf(CellRun("a\uD835\uDC4Eb", col = 0, cells = 3)),
            ),
            screenStart = 0,
            cursorLine = -1,
            cols = 10,
            rows = 3,
        )

        // Inverted selection (dragging up and left) crossing an empty line.
        val inverted = TerminalSelection(
            anchor = TerminalCellPos(line = 2, col = 1),
            focus = TerminalCellPos(line = 0, col = 2),
        )
        assertEquals("rst\n\na\uD835\uDC4E", inverted.extractText(frame))

        // Single-cell selection inside a multi-cell run containing a 1-cell surrogate pair must slice only that cell.
        val singleCell = TerminalSelection(
            anchor = TerminalCellPos(line = 2, col = 0),
            focus = TerminalCellPos(line = 2, col = 0),
        )
        assertEquals("a", singleCell.extractText(frame))
    }
}
