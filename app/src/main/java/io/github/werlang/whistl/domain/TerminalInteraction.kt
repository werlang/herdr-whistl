package io.github.werlang.whistl.domain

/**
 * A 0-based cell position in [TerminalFrame.lines], covering both scrollback history and the active screen rows.
 *
 * @property line the 0-based index in [TerminalFrame.lines].
 * @property col the 0-based column in `0 until frame.cols`.
 */
data class TerminalCellPos(val line: Int, val col: Int) : Comparable<TerminalCellPos> {
    override fun compareTo(other: TerminalCellPos): Int =
        if (line != other.line) line.compareTo(other.line) else col.compareTo(other.col)
}

/**
 * A 1-based cell coordinate on the program's active screen grid, as xterm mouse reporting expects.
 *
 * @property col the 1-based column (`1..frame.cols`).
 * @property row the 1-based row (`1..frame.rows`).
 */
data class TerminalGridPoint(val col: Int, val row: Int)

/**
 * Pixel geometry of the terminal canvas: one cell's width, one line's height, and the padding around the grid.
 * Shared between drawing and pointer hit-testing so a tap always lands on the exact drawn cell.
 *
 * @property cellWidth the width of one monospace cell in pixels.
 * @property lineHeight the height of one terminal line in pixels.
 * @property paddingPx the inner padding around the terminal canvas in pixels.
 */
data class TerminalGridMetrics(
    val cellWidth: Float,
    val lineHeight: Float,
    val paddingPx: Float = 0f,
)

/**
 * Converts pointer coordinates on the terminal viewport into 0-based frame cells (for selection) or 1-based program
 * grid coordinates (for xterm mouse events).
 */
object TerminalGrid {
    /**
     * Maps a touch at ([x], [y]) to the 0-based cell in [frame], accounting for [scrollOffsetY] and [metrics.paddingPx].
     * Returns `null` when the touch falls outside the drawn grid (in padding, past [TerminalFrame.cols], or outside
     * [TerminalFrame.lines]).
     */
    fun hitTestCell(
        x: Float,
        y: Float,
        scrollOffsetY: Float,
        metrics: TerminalGridMetrics,
        frame: TerminalFrame,
    ): TerminalCellPos? {
        if (metrics.cellWidth <= 0f || metrics.lineHeight <= 0f) return null
        if (frame.cols <= 0 || frame.lines.isEmpty()) return null
        val contentX = x - metrics.paddingPx
        val contentY = y + scrollOffsetY - metrics.paddingPx
        if (contentX < 0f || contentY < 0f) return null
        val col = (contentX / metrics.cellWidth).toInt()
        val line = (contentY / metrics.lineHeight).toInt()
        if (col !in 0 until frame.cols || line !in frame.lines.indices) return null
        return TerminalCellPos(line = line, col = col)
    }

    /**
     * Like [hitTestCell], but clamps the result to the nearest valid cell in [frame]. Used while dragging an active
     * selection so dragging slightly into the padding smoothly extends the highlight to the edge cell.
     */
    fun clampCell(
        x: Float,
        y: Float,
        scrollOffsetY: Float,
        metrics: TerminalGridMetrics,
        frame: TerminalFrame,
    ): TerminalCellPos? {
        if (metrics.cellWidth <= 0f || metrics.lineHeight <= 0f) return null
        if (frame.cols <= 0 || frame.lines.isEmpty()) return null
        val contentX = x - metrics.paddingPx
        val contentY = y + scrollOffsetY - metrics.paddingPx
        val col = (contentX / metrics.cellWidth).toInt().coerceIn(0, frame.cols - 1)
        val line = (contentY / metrics.lineHeight).toInt().coerceIn(0, frame.lines.lastIndex)
        return TerminalCellPos(line = line, col = col)
    }

    /**
     * Maps a touch at ([x], [y]) to 1-based xterm coordinates on the program's active screen grid.
     *
     * Lines above [TerminalFrame.screenStart] belong to scrollback history and return `null`, as do touches outside
     * `[0, cols)` × `[0, rows)`.
     */
    fun hitTestProgramGrid(
        x: Float,
        y: Float,
        scrollOffsetY: Float,
        metrics: TerminalGridMetrics,
        frame: TerminalFrame,
    ): TerminalGridPoint? {
        if (frame.rows <= 0) return null
        val cell = hitTestCell(x, y, scrollOffsetY, metrics, frame) ?: return null
        val screenRow = cell.line - frame.screenStart
        if (screenRow !in 0 until frame.rows) return null
        return TerminalGridPoint(col = cell.col + 1, row = screenRow + 1)
    }
}

/**
 * Encodes xterm mouse click sequences for the primary button (button 0) in either SGR mode (DECSET 1006) or classic
 * X10/normal `CSI M` mode.
 */
object TerminalMouse {
    /** Maximum 1-based coordinate encodable in classic `CSI M` (`32 + 223 = 255`, fitting in one unsigned byte). */
    const val CLASSIC_MAX_COORD: Int = 223

    private const val ESC: Byte = 0x1B
    private const val LBRACKET: Byte = '['.code.toByte()
    private const val LETTER_M: Byte = 'M'.code.toByte()
    private const val CLASSIC_BASE: Int = 32
    private const val BUTTON_PRIMARY: Int = 0
    private const val BUTTON_RELEASE: Int = 3

    /**
     * Encodes a primary-button press at 1-based ([col], [row]).
     *
     * SGR emits `CSI < 0 ; col ; row M`. Classic emits `CSI M` followed by three bytes
     * `(32 + 0, 32 + col, 32 + row)` with coordinates clamped at [CLASSIC_MAX_COORD] so no byte overflows.
     */
    fun encodePrimaryPress(col: Int, row: Int, sgr: Boolean): ByteArray {
        require(col >= 1 && row >= 1) { "xterm mouse coordinates are 1-based" }
        return if (sgr) {
            "\u001b[<$BUTTON_PRIMARY;$col;${row}M".toByteArray(Charsets.US_ASCII)
        } else {
            encodeClassic(BUTTON_PRIMARY, col, row)
        }
    }

    /**
     * Encodes a primary-button release at 1-based ([col], [row]).
     *
     * SGR emits `CSI < 0 ; col ; row m`. Classic emits `CSI M` followed by `(32 + 3, 32 + col, 32 + row)`.
     */
    fun encodePrimaryRelease(col: Int, row: Int, sgr: Boolean): ByteArray {
        require(col >= 1 && row >= 1) { "xterm mouse coordinates are 1-based" }
        return if (sgr) {
            "\u001b[<$BUTTON_PRIMARY;$col;${row}m".toByteArray(Charsets.US_ASCII)
        } else {
            encodeClassic(BUTTON_RELEASE, col, row)
        }
    }

    /**
     * Encodes a full primary click (press followed by release) when [mode] is active, or an empty [ByteArray] when
     * [mode] is [MouseTrackingMode.None] (the program did not ask for mouse events).
     */
    fun encodePrimaryClick(
        col: Int,
        row: Int,
        mode: MouseTrackingMode,
        sgr: Boolean,
    ): ByteArray {
        if (mode == MouseTrackingMode.None || col < 1 || row < 1) return ByteArray(0)
        return encodePrimaryPress(col, row, sgr) + encodePrimaryRelease(col, row, sgr)
    }

    private fun encodeClassic(button: Int, col: Int, row: Int): ByteArray = byteArrayOf(
        ESC,
        LBRACKET,
        LETTER_M,
        (CLASSIC_BASE + button).toByte(),
        (CLASSIC_BASE + col.coerceAtMost(CLASSIC_MAX_COORD)).toByte(),
        (CLASSIC_BASE + row.coerceAtMost(CLASSIC_MAX_COORD)).toByte(),
    )
}

/**
 * A cell-range selection on a [TerminalFrame], anchored where the long press started and extended to [focus].
 *
 * @property anchor the 0-based cell where the selection started.
 * @property focus the 0-based cell where the selection currently ends.
 */
data class TerminalSelection(
    val anchor: TerminalCellPos,
    val focus: TerminalCellPos,
) {
    /** The earlier cell in reading order. */
    val start: TerminalCellPos get() = if (anchor <= focus) anchor else focus

    /** The later cell in reading order. */
    val end: TerminalCellPos get() = if (anchor <= focus) focus else anchor

    /**
     * The inclusive 0-based column range highlighted on [line], or `null` when [line] is outside the selection.
     */
    fun columnsOn(line: Int, cols: Int): IntRange? {
        if (cols <= 0) return null
        val s = start
        val e = end
        if (line < s.line || line > e.line) return null
        val from = if (line == s.line) s.col.coerceIn(0, cols - 1) else 0
        val to = if (line == e.line) e.col.coerceIn(0, cols - 1) else cols - 1
        return if (from <= to) from..to else null
    }

    /**
     * Extracts the selected text from [frame]: line breaks are preserved, trailing padding spaces on each line are
     * removed, and wide characters (2 cells in a single [CellRun]) are emitted once without duplicating their
     * continuation cell.
     */
    fun extractText(frame: TerminalFrame): String {
        if (frame.lines.isEmpty() || frame.cols <= 0) return ""
        val s = start
        val e = end
        val firstLine = s.line.coerceIn(0, frame.lines.lastIndex)
        val lastLine = e.line.coerceIn(0, frame.lines.lastIndex)
        if (firstLine > lastLine) return ""
        val extractedLines = ArrayList<String>(lastLine - firstLine + 1)
        for (lineIndex in firstLine..lastLine) {
            val range = columnsOn(lineIndex, frame.cols) ?: continue
            extractedLines += extractLine(frame.lines[lineIndex], range)
        }
        return extractedLines.joinToString("\n")
    }

    private fun extractLine(runs: List<CellRun>, range: IntRange): String {
        val sb = StringBuilder()
        var cursorCol = range.first
        for (run in runs) {
            if (run.cells <= 0) continue
            val runStart = run.col
            val runEnd = run.col + run.cells - 1
            if (runEnd < range.first || runStart > range.last) continue
            if (runStart > cursorCol) {
                repeat(runStart - cursorCol) { sb.append(' ') }
                cursorCol = runStart
            }
            val clipStart = maxOf(runStart, range.first)
            val clipEnd = minOf(runEnd, range.last)
            val codePoints = run.text.codePointCount(0, run.text.length)
            val isSingleWideGlyph = run.cells > 1 && codePoints == 1
            if (!isSingleWideGlyph && run.text.length == run.cells) {
                sb.append(run.text, clipStart - runStart, clipEnd - runStart + 1)
            } else if (!isSingleWideGlyph && codePoints == run.cells) {
                val startOffset = run.text.offsetByCodePoints(0, clipStart - runStart)
                val endOffset = run.text.offsetByCodePoints(0, clipEnd - runStart + 1)
                sb.append(run.text, startOffset, endOffset)
            } else {
                // Wide character (cells == 2, single glyph including surrogate pairs) or multi-code-unit cell: emit once.
                sb.append(run.text)
            }
            cursorCol = maxOf(cursorCol, clipEnd + 1)
        }
        return sb.toString().trimEnd(' ')
    }
}
