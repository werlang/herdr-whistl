package io.github.werlang.whistl.ui

import android.content.ClipboardManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.werlang.whistl.data.FontSize
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.domain.CellRun
import io.github.werlang.whistl.domain.MouseTrackingMode
import io.github.werlang.whistl.domain.ShortcutBar
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.platform.AndroidClipboardWriter
import io.github.werlang.whistl.ui.agent.AGENT_OUTPUT_TAG
import io.github.werlang.whistl.ui.agent.AGENT_SELECTION_BAR_TAG
import io.github.werlang.whistl.ui.agent.AGENT_SELECTION_CANCEL_TAG
import io.github.werlang.whistl.ui.agent.AGENT_SELECTION_COPY_TAG
import io.github.werlang.whistl.ui.agent.AgentContent
import io.github.werlang.whistl.ui.agent.AgentStatusLabel
import io.github.werlang.whistl.ui.agent.AgentUiState
import io.github.werlang.whistl.ui.theme.WhistlMono
import io.github.werlang.whistl.ui.theme.WhistlTheme
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI tests for terminal tap-to-click and long-press selection + clipboard copy (SPEC §2.5).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
class AgentTerminalTouchTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun uiState(frame: TerminalFrame): AgentUiState = AgentUiState(
        name = "claude",
        address = "t1",
        machineId = "m1",
        machineName = "box",
        user = "dev",
        spaceName = "whistl",
        statusLabel = AgentStatusLabel.Working,
        status = null,
        live = true,
        frame = frame,
        reach = TerminalReach.Connected,
        canReconnect = false,
        input = TextFieldValue(""),
        ctrlArmed = false,
        keyBar = ShortcutBar.DEFAULT,
        lastKey = null,
        notice = null,
        canType = true,
        canSend = false,
        blockedAgent = false,
        menuOpen = false,
        confirmingClose = false,
        closed = false,
        pinned = false,
        fontSize = FontSize.Medium,
    )

    private fun setTerminalContent(
        frame: TerminalFrame,
        onTap: () -> Unit,
        onClick: (Int, Int) -> Unit,
    ): Triple<AtomicReference<Float>, AtomicReference<Float>, AtomicReference<Float>> {
        val cellWidth = AtomicReference(0f)
        val lineHeight = AtomicReference(0f)
        val paddingPx = AtomicReference(0f)
        val context = RuntimeEnvironment.getApplication()
        val clipboard = AndroidClipboardWriter(context)

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1f)) {
                WhistlTheme(darkTheme = true) {
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val style = TextStyle(fontFamily = WhistlMono, fontSize = 13.sp)
                    SideEffect {
                        val probe = measurer.measure(AnnotatedString("M".repeat(10)), style, softWrap = false).size
                        cellWidth.set(probe.width / 10f)
                        lineHeight.set(probe.height.toFloat())
                        paddingPx.set(with(density) { 12.dp.toPx() })
                    }
                    AgentContent(
                        state = uiState(frame),
                        onBack = {},
                        onKey = {},
                        onInputChange = {},
                        onSend = {},
                        onSendKeys = {},
                        onOpenMenu = {},
                        onCloseMenu = {},
                        onInterrupt = {},
                        onAskClose = {},
                        onCancelClose = {},
                        onConfirmClose = {},
                        onTerminalTap = onTap,
                        onTerminalClick = onClick,
                        onCopySelection = clipboard::copy,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        return Triple(cellWidth, lineHeight, paddingPx)
    }

    @Test
    fun tapFiresOnTapAndClickWhenMouseTrackingEnabled() {
        var taps = 0
        val clicks = mutableListOf<Pair<Int, Int>>()
        val frame = TerminalFrame(
            lines = listOf(
                listOf(CellRun("0123456789", col = 0, cells = 10)),
                listOf(CellRun("abcdefghij", col = 0, cells = 10)),
                listOf(CellRun("ABCDEFGHIJ", col = 0, cells = 10)),
            ),
            screenStart = 0,
            cursorLine = -1,
            cols = 10,
            rows = 3,
            mouseTrackingMode = MouseTrackingMode.Click,
            sgrMouseModeEnabled = true,
        )
        val (cw, lh, pad) = setTerminalContent(frame, onTap = { taps++ }, onClick = { c, r -> clicks += c to r })

        // Tap 0-based col 4, row 2 -> 1-based (5, 3).
        val tapOffset = Offset(pad.get() + 4.5f * cw.get(), pad.get() + 2.5f * lh.get())
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(tapOffset)
            advanceEventTime(50)
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, taps)
        assertEquals(listOf(5 to 3), clicks)
    }

    @Test
    fun longPressDoesNotClickExtendsSelectionAndCopiesExactTextToClipboard() {
        var taps = 0
        val clicks = mutableListOf<Pair<Int, Int>>()
        val frame = TerminalFrame(
            lines = listOf(
                listOf(CellRun("hello world", col = 0, cells = 11)),
                listOf(CellRun("second line", col = 0, cells = 11)),
            ),
            screenStart = 0,
            cursorLine = -1,
            cols = 20,
            rows = 2,
            mouseTrackingMode = MouseTrackingMode.Click,
            sgrMouseModeEnabled = true,
        )
        val (cw, lh, pad) = setTerminalContent(frame, onTap = { taps++ }, onClick = { c, r -> clicks += c to r })

        // Long press at col 1 ('e') on row 0, hold past longPressTimeout, drag 2 cells right to col 3 ('l') -> "ell".
        val start = Offset(pad.get() + 1.5f * cw.get(), pad.get() + 0.5f * lh.get())
        val end = Offset(pad.get() + 3.5f * cw.get(), pad.get() + 0.5f * lh.get())
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(start)
            advanceEventTime(700)
            moveTo(end)
            advanceEventTime(50)
            up()
        }
        composeRule.waitForIdle()

        assertEquals("Long press must not fire onTap", 0, taps)
        assertTrue("Long press must not send mouse click", clicks.isEmpty())
        composeRule.onNodeWithTag(AGENT_SELECTION_BAR_TAG).assertIsDisplayed()

        // Tap Copy and assert directly on Android's ClipboardManager value.
        composeRule.onNodeWithTag(AGENT_SELECTION_COPY_TAG).performClick()
        composeRule.waitForIdle()

        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals("ell", copied)
        composeRule.onNodeWithTag(AGENT_SELECTION_BAR_TAG).assertDoesNotExist()
    }

    @Test
    fun tapWhileSelectionActiveDoesNotClickProgramAndCancelRestoresClicks() {
        val clicks = mutableListOf<Pair<Int, Int>>()
        val frame = TerminalFrame(
            lines = listOf(
                listOf(CellRun("option one", col = 0, cells = 10)),
                listOf(CellRun("option two", col = 0, cells = 10)),
            ),
            screenStart = 0,
            cursorLine = -1,
            cols = 20,
            rows = 2,
            mouseTrackingMode = MouseTrackingMode.Click,
            sgrMouseModeEnabled = true,
        )
        val (cw, lh, pad) = setTerminalContent(frame, onTap = {}, onClick = { c, r -> clicks += c to r })

        val cell = Offset(pad.get() + 2.5f * cw.get(), pad.get() + 0.5f * lh.get())
        // 1. Long press opens selection.
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(cell)
            advanceEventTime(700)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_SELECTION_BAR_TAG).assertIsDisplayed()

        // 2. Tap while selection is open must NOT send a click, and dismisses selection.
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(cell)
            advanceEventTime(50)
            up()
        }
        composeRule.waitForIdle()
        assertTrue("Tap during active selection must not click program", clicks.isEmpty())
        composeRule.onNodeWithTag(AGENT_SELECTION_BAR_TAG).assertDoesNotExist()

        // 3. Re-open selection and dismiss with Cancel button; subsequent tap clicks normally.
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(cell)
            advanceEventTime(700)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_SELECTION_CANCEL_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_SELECTION_BAR_TAG).assertDoesNotExist()

        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(cell)
            advanceEventTime(50)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(listOf(3 to 1), clicks)
    }

    @Test
    fun longPressCopiesWhenMouseTrackingIsNone() {
        val clicks = mutableListOf<Pair<Int, Int>>()
        val frame = TerminalFrame(
            lines = listOf(listOf(CellRun("shell output", col = 0, cells = 12))),
            screenStart = 0,
            cursorLine = -1,
            cols = 20,
            rows = 1,
            mouseTrackingMode = MouseTrackingMode.None,
            sgrMouseModeEnabled = false,
        )
        val (cw, lh, pad) = setTerminalContent(frame, onTap = {}, onClick = { c, r -> clicks += c to r })

        val start = Offset(pad.get() + 0.5f * cw.get(), pad.get() + 0.5f * lh.get())
        val end = Offset(pad.get() + 4.5f * cw.get(), pad.get() + 0.5f * lh.get())
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(start)
            advanceEventTime(700)
            moveTo(end)
            advanceEventTime(50)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_SELECTION_COPY_TAG).performClick()
        composeRule.waitForIdle()

        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        assertEquals("shell", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun cancelledTouchDoesNotFireClickOrTap() {
        var taps = 0
        val clicks = mutableListOf<Pair<Int, Int>>()
        val frame = TerminalFrame(
            lines = listOf(listOf(CellRun("0123456789", col = 0, cells = 10))),
            screenStart = 0,
            cursorLine = -1,
            cols = 10,
            rows = 1,
            mouseTrackingMode = MouseTrackingMode.Click,
            sgrMouseModeEnabled = true,
        )
        val (cw, lh, pad) = setTerminalContent(frame, onTap = { taps++ }, onClick = { c, r -> clicks += c to r })

        val tapOffset = Offset(pad.get() + 2.5f * cw.get(), pad.get() + 0.5f * lh.get())
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(tapOffset)
            advanceEventTime(50)
            cancel()
        }
        composeRule.waitForIdle()

        assertEquals("Cancelled touch must not fire onTap", 0, taps)
        assertTrue("Cancelled touch must not send mouse click", clicks.isEmpty())
    }

    @Test
    fun frameUpdateDuringActiveSelectionDoesNotChangeCopiedText() {
        val cellWidth = AtomicReference(0f)
        val lineHeight = AtomicReference(0f)
        val paddingPx = AtomicReference(0f)
        val context = RuntimeEnvironment.getApplication()
        val clipboard = AndroidClipboardWriter(context)
        var liveFrame by mutableStateOf(
            TerminalFrame(
                lines = listOf(listOf(CellRun("original text", col = 0, cells = 13))),
                screenStart = 0,
                cursorLine = -1,
                cols = 20,
                rows = 1,
                mouseTrackingMode = MouseTrackingMode.None,
            ),
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 3f, fontScale = 1f)) {
                WhistlTheme(darkTheme = true) {
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val style = TextStyle(fontFamily = WhistlMono, fontSize = 13.sp)
                    SideEffect {
                        val probe = measurer.measure(AnnotatedString("M".repeat(10)), style, softWrap = false).size
                        cellWidth.set(probe.width / 10f)
                        lineHeight.set(probe.height.toFloat())
                        paddingPx.set(with(density) { 12.dp.toPx() })
                    }
                    AgentContent(
                        state = uiState(liveFrame),
                        onBack = {},
                        onKey = {},
                        onInputChange = {},
                        onSend = {},
                        onSendKeys = {},
                        onOpenMenu = {},
                        onCloseMenu = {},
                        onInterrupt = {},
                        onAskClose = {},
                        onCancelClose = {},
                        onConfirmClose = {},
                        onCopySelection = clipboard::copy,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val start = Offset(paddingPx.get() + 0.5f * cellWidth.get(), paddingPx.get() + 0.5f * lineHeight.get())
        val end = Offset(paddingPx.get() + 7.5f * cellWidth.get(), paddingPx.get() + 0.5f * lineHeight.get())
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).performTouchInput {
            down(start)
            advanceEventTime(700)
            moveTo(end)
            advanceEventTime(50)
            up()
        }
        composeRule.waitForIdle()

        // Program overwrites the terminal line while selection is still open.
        liveFrame = TerminalFrame(
            lines = listOf(listOf(CellRun("mutated! text", col = 0, cells = 13))),
            screenStart = 0,
            cursorLine = -1,
            cols = 20,
            rows = 1,
            mouseTrackingMode = MouseTrackingMode.None,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AGENT_SELECTION_COPY_TAG).performClick()
        composeRule.waitForIdle()

        val manager = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        assertEquals("original", manager.primaryClip?.getItemAt(0)?.text?.toString())
    }
}
