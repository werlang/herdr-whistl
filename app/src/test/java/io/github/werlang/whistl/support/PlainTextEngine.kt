package io.github.werlang.whistl.support

import io.github.werlang.whistl.core.vt.VtCell
import io.github.werlang.whistl.core.vt.VtEngine
import io.github.werlang.whistl.core.vt.VtRow
import io.github.werlang.whistl.core.vt.VtScreen
import io.github.werlang.whistl.core.vt.VtSnapshot

/**
 * A [VtEngine] for the JVM tests, which cannot load the device emulator (its classes are Java 21). It knows text, CR and LF,
 * the alternate screen switch (`ESC [ ? 1049 h` and `ESC [ ? 1049 l`), cursor home (`ESC [ H`) and a full clear (`ESC [ 2 J`);
 * every other escape sequence is taken as text. The tests of the stream use it for what they check (what was written, where the
 * cursor is, what the history keeps, and the alternate screen); the other escape sequences are checked on the device, in
 * `app/src/androidTest`.
 *
 * The alternate screen is a separate blank buffer: entering it saves the main screen and the cursor, leaving it puts them back,
 * and neither changes the history. A line that scrolls off the alternate screen is dropped, never added to the history. A test
 * program repaints its alternate grid by writing cursor home, a full clear, then its CR/LF-separated lines.
 *
 * @param cols the width in cells.
 * @param rows the height in cells.
 * @param maxScrollback how many history lines are kept.
 */
class PlainTextEngine(
    private var cols: Int,
    private var rows: Int,
    private val maxScrollback: Int = VtScreen.MAX_SCROLLBACK,
) : VtEngine {
    private val history = ArrayDeque<VtRow>()
    private var screen = blankScreen()
    private var cursorRow = 0
    private var cursorCol = 0

    /** The main screen while the alternate screen is in use, and its cursor; `null` while the main screen is the one shown. */
    private var savedScreen: MutableList<MutableList<VtCell>>? = null
    private var savedCursorRow = 0
    private var savedCursorCol = 0

    /** Whether the alternate screen is the one shown. */
    private var alternateScreen = false

    /** A possible known sequence being read: `ESC` alone is not one until its next characters arrive. */
    private val pending = StringBuilder()

    override fun write(bytes: ByteArray) {
        for (ch in String(bytes, Charsets.UTF_8)) feed(ch)
    }

    override fun resize(cols: Int, rows: Int) {
        this.cols = cols
        while (screen.size < rows) screen.add(mutableListOf<VtCell>())
        while (screen.size > rows) screen.removeAt(screen.size - 1)
        savedScreen?.let { saved ->
            while (saved.size < rows) saved.add(mutableListOf<VtCell>())
            while (saved.size > rows) saved.removeAt(saved.size - 1)
        }
        this.rows = rows
        cursorRow = cursorRow.coerceAtMost(rows - 1)
        cursorCol = cursorCol.coerceAtMost(cols - 1)
        savedCursorRow = savedCursorRow.coerceAtMost(rows - 1)
        savedCursorCol = savedCursorCol.coerceAtMost(cols - 1)
    }

    override fun snapshot(maxHistory: Int): VtSnapshot = VtSnapshot(
        history = history.toList().takeLast(maxHistory),
        rows = screen.map { VtRow(it.toList()) },
        cursorRow = cursorRow,
        cursorCol = cursorCol,
        cursorVisible = true,
        alternateScreen = alternateScreen,
    )

    /** One character of the stream: a known sequence does its work, anything else is text. */
    private fun feed(ch: Char) {
        if (pending.isEmpty()) {
            writeChar(ch)
            return
        }
        pending.append(ch)
        when (pending.toString()) {
            ALT_SCREEN_ON -> {
                pending.clear()
                enterAlternateScreen()
            }

            ALT_SCREEN_OFF -> {
                pending.clear()
                leaveAlternateScreen()
            }

            CURSOR_HOME -> {
                pending.clear()
                cursorRow = 0
                cursorCol = 0
            }

            CLEAR_SCREEN -> {
                pending.clear()
                screen = blankScreen()
            }

            else -> {
                // Still a prefix of a known sequence, wait for the rest; anything else was text after all.
                if (SEQUENCES.none { it.startsWith(pending) }) flushPending()
            }
        }
    }

    /** One character outside a sequence: ESC starts one, CR and LF move the cursor, and everything else is text. */
    private fun writeChar(ch: Char) {
        when (ch) {
            ESCAPE -> pending.append(ch)
            '\r' -> cursorCol = 0
            '\n' -> lineFeed()
            else -> put(ch)
        }
    }

    /**
     * The bytes read so far were not a known sequence: they are text, as every other escape sequence is. CR and LF still do
     * their work, so a sequence cut by a line break behaves as it did before the sequences were recognised.
     */
    private fun flushPending() {
        val text = pending.toString()
        pending.clear()
        for (ch in text) {
            when (ch) {
                '\r' -> cursorCol = 0
                '\n' -> lineFeed()
                else -> put(ch)
            }
        }
    }

    private fun enterAlternateScreen() {
        if (alternateScreen) return
        savedScreen = screen
        savedCursorRow = cursorRow
        savedCursorCol = cursorCol
        screen = blankScreen()
        cursorRow = 0
        cursorCol = 0
        alternateScreen = true
    }

    private fun leaveAlternateScreen() {
        val saved = savedScreen ?: return
        screen = saved
        cursorRow = savedCursorRow
        cursorCol = savedCursorCol
        savedScreen = null
        alternateScreen = false
    }

    private fun blankScreen(): MutableList<MutableList<VtCell>> = MutableList(rows) { mutableListOf() }

    private fun put(ch: Char) {
        if (cursorCol >= cols) {
            cursorCol = 0
            lineFeed()
        }
        val line = screen[cursorRow]
        while (line.size < cursorCol) line += VtCell("")
        if (line.size == cursorCol) line += VtCell(ch.toString()) else line[cursorCol] = VtCell(ch.toString())
        cursorCol++
    }

    private fun lineFeed() {
        if (cursorRow < rows - 1) {
            cursorRow++
            return
        }
        val top = screen.removeAt(0).toList()
        // The alternate screen has no scrollback of its own: what scrolls off it is gone, and the main history stays as it was.
        if (!alternateScreen) {
            history.addLast(VtRow(top))
            while (history.size > maxScrollback) history.removeFirst()
        }
        screen.add(mutableListOf())
    }

    private companion object {
        /** ESC, the first character of every sequence the engine reads. */
        const val ESCAPE: Char = '\u001b'

        /** `ESC [ ? 1049 h`: the program takes the alternate screen. */
        const val ALT_SCREEN_ON: String = "\u001b[?1049h"

        /** `ESC [ ? 1049 l`: the program leaves the alternate screen. */
        const val ALT_SCREEN_OFF: String = "\u001b[?1049l"

        /** `ESC [ H`: the cursor goes to the first cell. */
        const val CURSOR_HOME: String = "\u001b[H"

        /** `ESC [ 2 J`: the screen is cleared; the cursor stays where it is. */
        const val CLEAR_SCREEN: String = "\u001b[2J"

        /** The only sequences the engine reads; anything else stays text. */
        val SEQUENCES: List<String> = listOf(ALT_SCREEN_ON, ALT_SCREEN_OFF, CURSOR_HOME, CLEAR_SCREEN)
    }
}

/** A screen over a [PlainTextEngine], for the JVM tests of the stream. */
fun plainTextScreen(cols: Int, rows: Int): VtScreen = VtScreen(cols, rows, PlainTextEngine(cols, rows))
