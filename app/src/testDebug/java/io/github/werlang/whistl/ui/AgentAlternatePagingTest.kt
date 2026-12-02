package io.github.werlang.whistl.ui

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.AppContainer
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.vt.VtScreen
import io.github.werlang.whistl.data.DemoCore
import io.github.werlang.whistl.data.TerminalAction
import io.github.werlang.whistl.data.TerminalHandle
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.data.TerminalRepository
import io.github.werlang.whistl.data.TerminalScreen
import io.github.werlang.whistl.demo.FakeCore
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.support.PlainTextEngine
import io.github.werlang.whistl.ui.agent.AGENT_OUTPUT_TAG
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Dragging back through a full-screen program (SPEC §2.5). A program on the alternate screen has left shell output above it
 * in the emulator, but none of it is the program's view: the drag pages the program itself, and each page is measured from the
 * frame the screen draws. The bytes go through the real [VtScreen] over [PlainTextEngine], so the screen is what the engine
 * holds, not a frame built by the test.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
class AgentAlternatePagingTest : ScreenHarness() {

    /** A demo core whose terminals are the paging program instead of the demo's text output. */
    private class PagingCore(base: FakeCore, programs: TerminalRepository) : DemoCore by base {
        override val terminals: TerminalRepository = programs
    }

    /** The program's side of one terminal: every key sent reaches [program], and its frame is what the screen reads. */
    private class PagingTerminals(private val program: PagingProgram) : TerminalRepository {
        override suspend fun open(machineId: String, address: String): TerminalHandle = PagingHandle(program)
    }

    private class PagingHandle(private val program: PagingProgram) : TerminalHandle {
        private val output = MutableStateFlow(TerminalScreen(program.frame(), TerminalReach.Connected))
        override val screen: StateFlow<TerminalScreen> = output.asStateFlow()

        override suspend fun send(text: String, force: Boolean): TerminalAction = TerminalAction.Done

        override suspend fun keys(names: List<String>): TerminalAction {
            var moved = false
            names.forEach { name ->
                when (name) {
                    "pageup" -> if (program.pageUp()) moved = true
                    "pagedown" -> if (program.pageDown()) moved = true
                }
            }
            if (moved) output.value = TerminalScreen(program.frame(), TerminalReach.Connected)
            return TerminalAction.Done
        }

        override suspend fun write(bytes: ByteArray): TerminalAction = TerminalAction.Done

        override suspend fun interrupt(): TerminalAction = TerminalAction.Done

        override suspend fun stopAndRemove(): TerminalAction = TerminalAction.Done

        override fun resize(cols: Int, rows: Int) = Unit

        override fun close() = Unit
    }

    /**
     * A fake full-screen program on the alternate screen. Its main screen is filled with shell lines beyond the rows, then it
     * switches to the alternate screen and paints a window of numbered lines. A page up moves the window back [PAGE] lines and
     * repaints it; a page down moves it forward. The frame always comes from the [VtScreen] the bytes were written into.
     */
    private class PagingProgram(
        cols: Int = 80,
        private val rows: Int = 12,
        private val totalLines: Int = 60,
    ) {
        private val vt = VtScreen(cols, rows, PlainTextEngine(cols, rows))
        private var top = totalLines - rows

        init {
            val shell = StringBuilder()
            for (line in 0 until SHELL_LINES) shell.append("shell %02d\r\n".format(line))
            vt.write(shell.toString().toByteArray(Charsets.UTF_8))
            vt.write(ALT_ON.toByteArray(Charsets.UTF_8))
            paint()
        }

        fun frame(): TerminalFrame = vt.frame()

        fun pageUp(): Boolean = moveBy(-PAGE)

        fun pageDown(): Boolean = moveBy(PAGE)

        private fun moveBy(delta: Int): Boolean {
            val next = (top + delta).coerceIn(0, totalLines - rows)
            if (next == top) return false
            top = next
            paint()
            return true
        }

        /** Repaints the window from its top: cursor home, a full clear, then the numbered lines. */
        private fun paint() {
            val text = StringBuilder(HOME).append(CLEAR)
            for (line in top until top + rows) {
                if (line > top) text.append("\r\n")
                text.append("program %02d".format(line))
            }
            vt.write(text.toString().toByteArray(Charsets.UTF_8))
        }

        companion object {
            /** How many lines one page moves the window. */
            const val PAGE: Int = 4

            /** More shell lines than the program's screen has rows: the emulator keeps them as the main history. */
            const val SHELL_LINES: Int = 30

            /** `ESC [ ? 1049 h`: take the alternate screen. */
            const val ALT_ON: String = "\u001b[?1049h"

            /** `ESC [ H`: the cursor goes to the first cell. */
            const val HOME: String = "\u001b[H"

            /** `ESC [ 2 J`: clear the alternate grid before the next window. */
            const val CLEAR: String = "\u001b[2J"
        }
    }

    /** The terminal's line texts, top first: the semantics nodes the screen reader sees. */
    private fun lines(): List<String> {
        val container = composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).fetchSemanticsNode()
        return container.children.mapNotNull { child ->
            child.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
        }
    }

    /** The line at the top of the program's screen. */
    private fun topLine(): String = lines().firstOrNull().orEmpty()

    /** Waits for the screen to show [line] at its top: the frame follows the program's answer to the keys. */
    private fun waitForTop(line: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) { topLine() == line }
    }

    /**
     * The drag that pages: one move of [steps] fixed 28 dp steps, plus the touch slop the detector takes before it reports a
     * drag, plus one pixel so the last step is reached. A single move keeps the step count exact.
     */
    private fun drag(down: Boolean, steps: Int) {
        val step = with(composeRule.density) { 28.dp.toPx() }
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            val travel = steps * step + viewConfiguration.touchSlop + 1f
            down(center)
            moveBy(Offset(0f, if (down) travel else -travel))
            up()
        }
        composeRule.waitForIdle()
    }

    /** Taps the bar's PgUp key, scrolling the bar to it first. */
    private fun tapPageUp() {
        val label = RuntimeEnvironment.getApplication().getString(R.string.key_pg_up)
        composeRule.onAllNodes(hasContentDescription(label) and hasClickAction()).onFirst()
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
    }

    /** Starting the Agent screen on a terminal whose program owns the alternate screen. */
    private fun showProgram(): PagingProgram {
        val program = PagingProgram()
        // The bar needs PgUp/PgDn: the default bar has neither. It is read when the container is built.
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("whistl.settings", Context.MODE_PRIVATE)
            .edit()
            .putString("shortcut_bar", "ESC,PG_UP,PG_DN")
            .commit()
        val core = FakeCore()
        val container = AppContainer(RuntimeEnvironment.getApplication(), demoCore = PagingCore(core, PagingTerminals(program)))
        composeRule.setContent {
            ShotContent(container = container, route = Routes.agent("mac", "t-working"), dark = true, fontScale = 1f)
        }
        composeRule.waitForIdle()
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_OUTPUT_TAG), timeoutMillis = 5_000L)
        return program
    }

    /**
     * The shell output above the program is not drawn, and a backward drag of three steps pages the program itself: the top
     * line moves back three windows and no shell line shows. Dragging forward the same returns to the original top, and the bar
     * PgUp key steps back once per tap.
     */
    @Test
    fun aBackwardDragPagesTheProgramAndTheShellHistoryStaysHidden() {
        showProgram()
        waitForTop("program 48")

        assertEquals("program 48", topLine())
        assertFalse("no shell line is drawn", lines().any { it.startsWith("shell") })

        drag(down = true, steps = 3)
        waitForTop("program 36")
        assertEquals("three backward pages", "program 36", topLine())
        assertFalse("no shell line is drawn after paging", lines().any { it.startsWith("shell") })

        drag(down = false, steps = 3)
        waitForTop("program 48")
        assertEquals("three forward pages", "program 48", topLine())

        tapPageUp()
        waitForTop("program 44")
        assertEquals("one bar page", "program 44", topLine())
        tapPageUp()
        waitForTop("program 40")
        assertEquals("two bar pages", "program 40", topLine())
    }
}
