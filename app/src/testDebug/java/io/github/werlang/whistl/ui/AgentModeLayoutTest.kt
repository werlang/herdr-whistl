package io.github.werlang.whistl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.FontSize
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.ShortcutBar
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TAG
import io.github.werlang.whistl.ui.agent.AGENT_HEADER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODE_TAG
import io.github.werlang.whistl.ui.agent.AGENT_OUTPUT_TAG
import io.github.werlang.whistl.ui.agent.AgentContent
import io.github.werlang.whistl.ui.agent.AgentStatusLabel
import io.github.werlang.whistl.ui.agent.AgentUiState
import io.github.werlang.whistl.ui.agent.AgentViewMode
import io.github.werlang.whistl.ui.agent.fontSizeFor
import io.github.werlang.whistl.ui.agents.AGENT_ACTIONS_SHEET_TAG
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.WhistlMono
import io.github.werlang.whistl.ui.theme.WhistlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * The compact Terminal / Chat control (SPEC §2.5) and the terminal height it gives back.
 *
 * The functional tests drive the real Agent screen through the demo: the Agent screen's sheet repeats the switch in
 * words and closes after it, an unsupported surface can still leave through it, the control and labels are localized,
 * the Agents list keeps its own actions, and no Terminal/Chat segments remain on the screen. The header toggle itself is
 * covered by AgentModeToggleTest. The layout test composes [AgentContent] through its normal path, records the viewport's
 * measured dp and the (cols, rows) the product sends as RESIZE, at the full terminal font and at the 85% IME font; it also
 * measures a verbatim copy of b8fec23's ModeToggle above the same screen, which proves that the old strip's height is
 * exactly the part the pane gains back, and checks that the pane's top edge is the header's bottom edge.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class, ExperimentalLayoutApi::class)
class AgentModeLayoutTest : ScreenHarness() {

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun theSheetActionSwitchesBothSurfacesAndCloses() {
        showForGuard(ShotScreen.AgentWorking)
        val app = RuntimeEnvironment.getApplication()
        val toChat = app.getString(R.string.agent_mode_description_terminal)
        val toTerminal = app.getString(R.string.agent_mode_description_chat)

        composeRule.onNodeWithTag(AGENT_MODE_TAG)
            .assertWidthIsAtLeast(MinTouchTarget)
            .assertHeightIsAtLeast(MinTouchTarget)
        composeRule.onNode(hasContentDescription(toChat)).assertExists()
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG).assertExists()

        openAgentMenu()
        clickByText(app.getString(R.string.agent_mode_show_chat))
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_CHAT_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.waitUntil("the mode sheet does not close") {
            composeRule.onAllNodes(hasTestTag(AGENT_ACTIONS_SHEET_TAG)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).assertExists()
        composeRule.onNode(hasContentDescription(toTerminal)).assertExists()

        openAgentMenu()
        clickByText(app.getString(R.string.agent_mode_show_terminal))
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_OUTPUT_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.waitUntil("the mode sheet does not close") {
            composeRule.onAllNodes(hasTestTag(AGENT_ACTIONS_SHEET_TAG)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG).assertExists()
        composeRule.onNode(hasContentDescription(toChat)).assertExists()
    }

    /**
     * The original strip is gone: no Terminal/Chat segments remain on the real Agent screen. This is the mutation
     * target: restoring b8fec23's ModeToggle brings its two labels back and fails here; the measured layout test also
     * fails on the pane top and height, so a strip without labels cannot slip through.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun theOldModeStripIsGoneFromTheAgentScreen() {
        showForGuard(ShotScreen.AgentWorking)
        val app = RuntimeEnvironment.getApplication()

        val segmentedLabels = listOf(
            app.getString(R.string.agent_view_terminal),
            app.getString(R.string.agent_view_chat),
        )
        segmentedLabels.forEach { label ->
            assertTrue(
                "the old Terminal/Chat segmented strip is back: \"$label\" is on the screen",
                composeRule.onAllNodes(hasText(label), useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
            )
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun theAgentsListMenuKeepsItsOwnActionsAndAddsNoModeAction() {
        showForGuard(ShotScreen.AgentActions)
        val app = RuntimeEnvironment.getApplication()

        composeRule.onNodeWithText(app.getString(R.string.agents_action_interrupt)).assertExists()
        assertTrue(
            "the Agents list menu grew a mode action",
            composeRule.onAllNodes(hasText(app.getString(R.string.agent_mode_show_chat)), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "the Agents list menu grew a mode action",
            composeRule.onAllNodes(hasText(app.getString(R.string.agent_mode_show_terminal)), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    /**
     * An unsupported surface can still leave through the sheet: the mode action is offered while Chat is showing the
     * reason, and it lands on the Terminal. Entering Chat on an unsupported harness is covered by AgentModeToggleTest.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun anUnsupportedChatLeavesThroughTheSheetAction() {
        showForGuard(ShotScreen.AgentChatUnsupported)
        val app = RuntimeEnvironment.getApplication()
        composeRule.onNodeWithText(app.getString(R.string.agent_chat_unsupported)).assertExists()
        composeRule.onNode(hasContentDescription(app.getString(R.string.agent_mode_description_chat))).assertExists()

        openAgentMenu()
        clickByText(app.getString(R.string.agent_mode_show_terminal))
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_OUTPUT_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.waitUntil("the mode sheet does not close") {
            composeRule.onAllNodes(hasTestTag(AGENT_ACTIONS_SHEET_TAG)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG).assertExists()
    }

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun theModeControlAndSheetActionAreLocalizedInPortuguese() {
        showForGuard(ShotScreen.AgentWorking)
        val app = RuntimeEnvironment.getApplication()

        composeRule.onNode(hasContentDescription(app.getString(R.string.agent_mode_description_terminal)))
            .assertExists()
        openAgentMenu()
        composeRule.onNodeWithText(app.getString(R.string.agent_mode_show_chat)).assertExists()
        clickByText(app.getString(R.string.agent_mode_show_chat))
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_CHAT_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.onNode(hasContentDescription(app.getString(R.string.agent_mode_description_chat)))
            .assertExists()
    }

    /**
     * Measures [AgentContent] itself, with the same 411 x 891 dp / xxhdpi device, density 3 and bundled JetBrains Mono as
     * the screenshot harness. The pane size and the (cols, rows) that the screen reports are the real values the product
     * sends as RESIZE; the expected values are recomputed from the same font probe the screen uses, not from constants.
     *
     * The "before" layout is b8fec23's ModeToggle, supported state, copied into this test and measured above the same
     * screen. Its height is the only difference: the header, status bar, composer and key bar are unchanged, and the
     * terminal has `weight(1f)`, so the pane must grow by exactly that measured height.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun theTerminalPanelAndRealResizeLinesMeasureTheRemovedStripAtFullAndImeFont() {
        val resizes = CopyOnWriteArrayList<Resize>()
        val lineHeight = AtomicReference(0f)
        val cellWidth = AtomicReference(0f)
        val stripHeightPx = AtomicReference(0)
        val view = AtomicReference<android.view.View?>(null)
        var withOriginalStrip by mutableStateOf(false)
        val state = measuredState()

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = SHOT_DENSITY, fontScale = 1f)) {
                WhistlTheme(darkTheme = true) {
                    val localView = LocalView.current
                    SideEffect { view.set(localView) }
                    Box(Modifier.fillMaxSize().imePadding()) {
                        Column(Modifier.fillMaxSize()) {
                            if (withOriginalStrip) {
                                OriginalModeStrip(onHeight = { stripHeightPx.set(it) })
                            }
                            AgentContent(
                                state = state,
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
                                onPaneSize = { cols, rows -> resizes += Resize(cols, rows) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    // The same probe TerminalOutput uses: ten Ms, same family, size and density. The IME steps the
                    // terminal font to 85%, and the test checks that the measured line height follows exactly.
                    val imeVisible = WindowInsets.isImeVisible
                    val style = TextStyle(
                        fontFamily = WhistlMono,
                        fontSize = fontSizeFor(FontSize.Medium) * if (imeVisible) 0.85f else 1f,
                    )
                    val measurer = rememberTextMeasurer()
                    SideEffect {
                        val probe = measurer.measure(AnnotatedString("M".repeat(10)), style, softWrap = false).size
                        lineHeight.set(probe.height.toFloat())
                        cellWidth.set(probe.width / 10f)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val after100 = sample(awaitResize(resizes, lineHeight, cellWidth, 0))
        var previous = resizes.size
        composeRule.runOnIdle { withOriginalStrip = true }
        val before100 = sample(awaitResize(resizes, lineHeight, cellWidth, previous))
        val stripHeightDp = stripHeightPx.get() / SHOT_DENSITY

        previous = resizes.size
        composeRule.runOnIdle { withOriginalStrip = false }
        sample(awaitResize(resizes, lineHeight, cellWidth, previous))
        // The count is captured before the dispatch on purpose: setImeVisible waits for idle, which can already
        // consume the IME RESIZE; capturing afterwards would make awaitResize wait for a change that has happened.
        previous = resizes.size
        setImeVisible(view, visible = true, bottom = IME_BOTTOM)
        val after85 = sample(awaitResize(resizes, lineHeight, cellWidth, previous))
        previous = resizes.size
        composeRule.runOnIdle { withOriginalStrip = true }
        val before85 = sample(awaitResize(resizes, lineHeight, cellWidth, previous))

        // With no strip the viewport starts where the header ends; a strip or spacer moves it down.
        val headerBottom = headerBottomDp()
        assertTrue(
            "the b8fec23 strip did not measure, so the height comparison cannot be trusted",
            stripHeightDp > 0f,
        )
        assertEquals(
            "a strip is back above the terminal: the pane starts at ${after100.panel.topDp} dp but the header ends at $headerBottom dp",
            headerBottom,
            after100.panel.topDp,
            0.5f,
        )
        assertEquals("the old strip is not additive", stripHeightDp, before100.panel.topDp - after100.panel.topDp, 0.5f)
        assertEquals(
            "the terminal did not get the strip's height back at the full font",
            stripHeightDp,
            after100.panel.heightDp - before100.panel.heightDp,
            0.5f,
        )
        assertEquals(
            "the terminal did not get the strip's height back at the IME font",
            stripHeightDp,
            after85.panel.heightDp - before85.panel.heightDp,
            0.5f,
        )
        assertEquals("the IME inset is not taken from the pane", IME_BOTTOM.value, after100.panel.heightDp - after85.panel.heightDp, 1f)
        assertEquals("the IME font is not 85%", after100.lineHeightPx * 0.85f, after85.lineHeightPx, 1f)
        assertTrue(
            "the keyboard did not step the font down, so the 85% sample never saw the IME",
            after85.lineHeightPx < after100.lineHeightPx,
        )
        assertTrue(
            "removing the strip did not return a row at the full font",
            after100.resize.rows > before100.resize.rows,
        )
        assertTrue(
            "removing the strip did not return an IME row",
            after85.resize.rows > before85.resize.rows,
        )

        assertResizeMatchesMetrics("full font, no strip", after100)
        assertResizeMatchesMetrics("full font, b8fec23 strip", before100)
        assertResizeMatchesMetrics("85% IME font, no strip", after85)
        assertResizeMatchesMetrics("85% IME font, b8fec23 strip", before85)

        println(
            "AgentModeLayout " +
                "after100(top=${after100.panel.topDp}dp,panel=${after100.panel.heightDp}dp,cols=${after100.resize.cols},rows=${after100.resize.rows}) " +
                "before100(top=${before100.panel.topDp}dp,panel=${before100.panel.heightDp}dp,cols=${before100.resize.cols},rows=${before100.resize.rows}) " +
                "after85(top=${after85.panel.topDp}dp,panel=${after85.panel.heightDp}dp,cols=${after85.resize.cols},rows=${after85.resize.rows}) " +
                "before85(top=${before85.panel.topDp}dp,panel=${before85.panel.heightDp}dp,cols=${before85.resize.cols},rows=${before85.resize.rows}) " +
                "strip=${stripHeightDp}dp headerBottom=${headerBottom}dp " +
                "delta100(after-before: panel=${after100.panel.heightDp - before100.panel.heightDp}dp, rows=${after100.resize.rows - before100.resize.rows}) " +
                "delta85(after-before: panel=${after85.panel.heightDp - before85.panel.heightDp}dp, rows=${after85.resize.rows - before85.resize.rows}) " +
                "lineHeight100=${after100.lineHeightPx}px lineHeight85=${after85.lineHeightPx}px",
        )
    }

    /** The menu as a user opens it from the Agent header. */
    private fun openAgentMenu() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.agent_options)
        composeRule.onNode(hasContentDescription(description) and hasClickAction()).performClick()
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_ACTIONS_SHEET_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
    }

    /**
     * The terminal pane as the semantics tree reports it. The tag sits on the same viewport node that onSizeChanged
     * feeds, before the scroll and the padding, so [androidx.compose.ui.semantics.SemanticsNode.boundsInRoot] is the
     * rectangle the core is told about, not the taller content inside the scroll.
     */
    private fun panel(): Panel {
        val node = composeRule.onNodeWithTag(AGENT_OUTPUT_TAG, useUnmergedTree = true).fetchSemanticsNode()
        val bounds = node.boundsInRoot
        return Panel(
            topDp = bounds.top / SHOT_DENSITY,
            widthPx = bounds.width,
            heightPx = bounds.height,
        )
    }

    /** The header's bottom edge in dp; with no strip the terminal viewport starts exactly there. */
    private fun headerBottomDp(): Float {
        val node = composeRule.onNodeWithTag(AGENT_HEADER_TAG, useUnmergedTree = true).fetchSemanticsNode()
        return node.boundsInRoot.bottom / SHOT_DENSITY
    }

    /** The pane, the RESIZE pair the screen reported, and the font metrics in use at that moment. */
    private fun sample(resize: ResizeSample): Sample = Sample(panel(), resize.resize, resize.lineHeightPx, resize.cellWidthPx)

    /** Waits until the screen has reported a new pane size and settled, then returns that size and the metrics. */
    private fun awaitResize(
        resizes: List<Resize>,
        lineHeight: AtomicReference<Float>,
        cellWidth: AtomicReference<Float>,
        previousCount: Int,
    ): ResizeSample {
        composeRule.waitUntil("the terminal did not report a RESIZE after the layout change") {
            resizes.size > previousCount
        }
        // The pane size is sent only after it has held for RESIZE_SETTLE_MS (150 ms); one more frame range lets a
        // second layout pass finish and makes the last pair the final one.
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        return ResizeSample(resizes.last(), lineHeight.get(), cellWidth.get())
    }

    /** Recomputes the RESIZE pair from the measured viewport and the same ten-M probe TerminalOutput uses. */
    private fun assertResizeMatchesMetrics(what: String, sample: Sample) {
        val paddingPx = TERMINAL_PADDING_DP.value * SHOT_DENSITY
        val expectedCols = ((sample.panel.widthPx - 2 * paddingPx) / sample.cellWidthPx)
            .toInt().coerceAtLeast(1)
        val expectedRows = ((sample.panel.heightPx - 2 * paddingPx) / sample.lineHeightPx)
            .toInt().coerceAtLeast(1)
        assertEquals("$what: RESIZE cols do not match the measured pane and font", expectedCols, sample.resize.cols)
        assertEquals("$what: RESIZE rows do not match the measured pane and font", expectedRows, sample.resize.rows)
    }

    /** Shows or hides the IME, with a real [WindowInsetsCompat] dispatched to the Compose view. */
    private fun setImeVisible(view: AtomicReference<android.view.View?>, visible: Boolean, bottom: androidx.compose.ui.unit.Dp) {
        val px = with(composeRule.density) { bottom.roundToPx() }
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), if (visible) Insets.of(0, 0, 0, px) else Insets.NONE)
            .setVisible(WindowInsetsCompat.Type.ime(), visible)
            .build()
        composeRule.runOnIdle {
            val target = checkNotNull(view.get()) { "the Compose view was not captured" }
            ViewCompat.dispatchApplyWindowInsets(target, insets)
        }
        composeRule.waitForIdle()
    }

    /**
     * The layout of b8fec23's `ModeToggle` in its supported state: the segmented row at the same 48 dp minimum, in the
     * same 16 dp gutters with the same 8 dp bottom padding, and the same Terminal/Chat labels. It is test-only; the
     * product no longer composes it. [onHeight] receives the strip's outer height, the part the old pane lost.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun OriginalModeStrip(onHeight: (Int) -> Unit) {
        val choices = listOf(
            AgentViewMode.Terminal to stringResource(R.string.agent_view_terminal),
            AgentViewMode.Chat to stringResource(R.string.agent_view_chat),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { onHeight(it.height) }
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                choices.forEachIndexed { index, (choice, label) ->
                    SegmentedButton(
                        selected = choice == AgentViewMode.Terminal,
                        onClick = {},
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = choices.size),
                        modifier = Modifier.heightIn(min = MinTouchTarget),
                        label = { Text(label) },
                    )
                }
            }
        }
    }

    /** The Agent screen's state for a measured terminal: no menu, no chat, a full frame and the default key bar. */
    private fun measuredState(): AgentUiState = AgentUiState(
        name = "claude",
        address = "t-working",
        machineId = "mac",
        machineName = "mac",
        user = "demo",
        spaceName = "api",
        statusLabel = AgentStatusLabel.Plain,
        status = AgentStatus.Idle,
        live = true,
        frame = TerminalFrame.plain((1..60).joinToString("\n") { "line $it" }, cols = 80),
        reach = TerminalReach.Connected,
        canReconnect = false,
        input = TextFieldValue(""),
        ctrlArmed = false,
        keyBar = ShortcutBar.DEFAULT,
        lastKey = null,
        notice = null,
        // The layout test drives the IME with real insets, not through the field: a disabled composer keeps the same
        // height and cannot ask Robolectric for a keyboard the test did not dispatch.
        canType = false,
        canSend = false,
        blockedAgent = false,
        menuOpen = false,
        confirmingClose = false,
        closed = false,
        pinned = false,
        fontSize = FontSize.Medium,
        mode = AgentViewMode.Terminal,
        chatEnabled = true,
    )

    /** The pane's top in dp and its viewport in pixels. */
    private data class Panel(val topDp: Float, val widthPx: Float, val heightPx: Float) {
        val heightDp: Float get() = heightPx / SHOT_DENSITY
    }

    /** One (cols, rows) the screen reported as its RESIZE pair. */
    private data class Resize(val cols: Int, val rows: Int)

    /** A RESIZE pair with the metrics that were current when it was reported. */
    private data class ResizeSample(val resize: Resize, val lineHeightPx: Float, val cellWidthPx: Float)

    /** The pane and the reported size together, for the assertions and the before/after line. */
    private data class Sample(
        val panel: Panel,
        val resize: Resize,
        val lineHeightPx: Float,
        val cellWidthPx: Float,
    )

    private companion object {
        /** The terminal's padding, kept equal to AgentScreen's private TERMINAL_PADDING. */
        val TERMINAL_PADDING_DP = 12.dp

        /** A keyboard that takes 300 dp, the same order as a phone's IME. */
        val IME_BOTTOM = 300.dp
    }
}
