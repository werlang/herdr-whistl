package io.github.werlang.whistl.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import io.github.werlang.whistl.R
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TAG
import io.github.werlang.whistl.ui.agent.AGENT_INPUT_TAG
import io.github.werlang.whistl.ui.agent.AGENT_OUTPUT_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Terminal / Chat switch (SPEC §2.5): Terminal is the default, the VT canvas and its per-line semantics come back
 * unchanged after a trip through Chat, the key bar belongs to Terminal, the composer feeds both surfaces, an unsupported
 * harness disables Chat with its reason, and thinking is collapsed by default.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class AgentModeToggleTest : ScreenHarness() {

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun switchingToChatAndBackKeepsTheTerminalAttachedAndItsText() {
        showForGuard(ShotScreen.AgentWorking)
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG).assertExists()
        assertTrue("the key bar belongs to Terminal", hasKey("Esc"))
        composeRule.onNodeWithTag(AGENT_INPUT_TAG).assertExists()

        clickByText(RuntimeEnvironment.getApplication().getString(R.string.agent_view_chat))
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_CHAT_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).assertExists()
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG).assertDoesNotExist()
        assertFalse("the key bar is not part of Chat", hasKey("Esc"))
        composeRule.onNodeWithTag(AGENT_INPUT_TAG).assertExists()

        clickByText(RuntimeEnvironment.getApplication().getString(R.string.agent_view_terminal))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_OUTPUT_TAG).assertExists()
        assertTrue(
            "the shortcut bar comes back with the terminal",
            hasKey("Esc"),
        )
    }

    /** An unsupported harness never lets Chat open: the segment is disabled and the reason is its state description. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun anUnsupportedAgentDisablesTheChatSegmentAndSaysWhy() {
        showForGuard(ShotScreen.AgentChatUnsupported)
        val app = RuntimeEnvironment.getApplication()
        val chat = app.getString(R.string.agent_view_chat)
        val caption = app.getString(R.string.agent_chat_unsupported_caption)

        composeRule.onNodeWithText(chat).assertIsNotEnabled()
        composeRule.onNodeWithText(caption).assertExists()
        val node = composeRule.onNodeWithText(chat).fetchSemanticsNode()
        assertEquals(
            "TalkBack gets the disabled reason",
            caption,
            node.config.getOrNull(SemanticsProperties.StateDescription),
        )
    }

    /** The status banner is fixed above the lazy list, so a user at the bottom still sees it (V9). */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun theStatusBannerIsOutsideTheList() {
        showForGuard(ShotScreen.AgentChatError)
        val banner = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_read_error)
        composeRule.onNodeWithText(banner).assertExists()
        val list = composeRule.onNodeWithTag(AGENT_CHAT_TAG, useUnmergedTree = true).fetchSemanticsNode()
        assertFalse("the banner is a sibling of the list, not an item in it", listContainsText(list, banner))
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun thinkingIsCollapsedUntilTheRowIsTapped() {
        showForGuard(ShotScreen.AgentWorking)
        clickByText(RuntimeEnvironment.getApplication().getString(R.string.agent_view_chat))
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_CHAT_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.waitForIdle()

        val thought = "The failure is in the empty-input branch"
        composeRule.onNodeWithText(thought, substring = true).assertDoesNotExist()
        clickByText(RuntimeEnvironment.getApplication().getString(R.string.agent_chat_thought), scroll = true)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(thought, substring = true).assertExists()
    }

    /** Whether a node with exactly [label] is in the tree. */
    private fun hasKey(label: String): Boolean =
        composeRule.onAllNodes(hasText(label), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Whether [node] or any of its descendants carries [text]. */
    private fun listContainsText(node: androidx.compose.ui.semantics.SemanticsNode, text: String): Boolean {
        val own = node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
        return own || node.children.any { listContainsText(it, text) }
    }
}
