package io.github.werlang.whistl.core.vt

import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.support.PlainTextEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The alternate screen in the frame (SPEC §2.5): while a full-screen program is on it, the main screen's history is kept by the
 * engine but is not part of what the screen draws, so a drag can page the program instead of scrolling stale shell output. The
 * engine here is the test one ([PlainTextEngine]); the real emulator is checked on the device (`app/src/androidTest`).
 */
class VtScreenAlternateTest {

    private fun screen(cols: Int = 20, rows: Int = 4): VtScreen = VtScreen(cols, rows, PlainTextEngine(cols, rows))

    private fun VtScreen.writeText(text: String) = write(text.toByteArray(Charsets.UTF_8))

    private fun texts(frame: TerminalFrame): List<String> =
        frame.lines.map { line -> line.joinToString("") { it.text }.trimEnd() }

    /** A main screen with more lines than rows, then the alternate screen: only the program's rows are in the frame. */
    @Test
    fun theAlternateScreenCarriesOnlyTheProgramRows() {
        val vt = screen()
        for (n in 0 until 6) vt.writeText("shell $n\r\n")
        val before = vt.frame()
        assertTrue("the main screen has history", before.hasHistory)
        assertTrue("the main screen's history is drawn", texts(before).any { it.startsWith("shell 0") })

        vt.writeText("\u001b[?1049h")
        vt.writeText("program 0\r\nprogram 1\r\nprogram 2\r\nprogram 3")
        val during = vt.frame()

        assertFalse("the alternate screen has nothing above it", during.hasHistory)
        assertEquals(0, during.screenStart)
        assertEquals(4, during.lines.size)
        assertEquals(listOf("program 0", "program 1", "program 2", "program 3"), texts(during))
        assertFalse("no shell line is drawn", texts(during).any { it.startsWith("shell") })
    }

    /** Leaving the alternate screen brings the main screen's history back, converted from the same lines. */
    @Test
    fun leavingTheAlternateScreenBringsTheHistoryBack() {
        val vt = screen()
        for (n in 0 until 6) vt.writeText("shell $n\r\n")
        val before = vt.frame()

        vt.writeText("\u001b[?1049h")
        vt.writeText("program 0\r\nprogram 1\r\nprogram 2\r\nprogram 3")
        vt.writeText("\u001b[?1049l")
        val after = vt.frame()

        assertTrue("the main history is back", after.hasHistory)
        assertEquals(before.screenStart, after.screenStart)
        assertEquals(before.lines.size, after.lines.size)
        assertEquals(texts(before), texts(after))
        assertTrue("the old shell lines are back", texts(after).any { it.startsWith("shell 0") })
        assertSame("the history line was not converted again", before.lines.first(), after.lines.first())
    }

    /** A program that never left the alternate screen does not grow the history with its own scrolled-off lines. */
    @Test
    fun theAlternateScreensOwnScrollDoesNotReachTheHistory() {
        val vt = screen(rows = 2)
        vt.writeText("main\r\n")
        vt.writeText("\u001b[?1049h")
        vt.writeText("one\r\ntwo\r\nthree")
        val frame = vt.frame()

        assertFalse(frame.hasHistory)
        assertEquals(listOf("two", "three"), texts(frame))
        vt.writeText("\u001b[?1049l")
        assertEquals(listOf("main", ""), texts(vt.frame()))
    }

    /** The engine reports the alternate screen, and its bytes may be cut across writes. */
    @Test
    fun theAlternateScreenSwitchIsOneSequenceAcrossWrites() {
        val engine = PlainTextEngine(cols = 20, rows = 2)
        val vt = VtScreen(20, 2, engine)
        vt.writeText("main")

        vt.writeText("\u001b[?10")
        vt.writeText("49h")
        vt.writeText("program")
        assertTrue("the alternate screen is on", engine.snapshot(maxHistory = 10).alternateScreen)
        assertEquals(listOf("program", ""), texts(vt.frame()))

        vt.writeText("\u001b[?1049l")
        assertFalse("the alternate screen is off", engine.snapshot(maxHistory = 10).alternateScreen)
        assertEquals(listOf("main", ""), texts(vt.frame()))
    }
}
