package io.github.werlang.whistl.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.DefaultSendModes
import io.github.werlang.whistl.data.SendMode
import io.github.werlang.whistl.data.SendModes
import io.github.werlang.whistl.platform.SharedPreferencesSendModesStore
import io.github.werlang.whistl.ui.agent.AGENT_COMPOSER_TAG
import io.github.werlang.whistl.ui.agents.AGENT_ACTIONS_SHEET_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_CLOSE_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_INTERRUPT_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_LIMITS_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_MODE_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_PIN_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_RENAME_TAG
import io.github.werlang.whistl.ui.agents.AGENT_MENU_ICON_SEND_MODE_TAG
import io.github.werlang.whistl.ui.agents.AGENT_SEND_MODE_MENU_TAG
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.machines.MACHINE_MENU_ICON_EDIT_TAG
import io.github.werlang.whistl.ui.machines.MACHINE_MENU_ICON_RECONNECT_TAG
import io.github.werlang.whistl.ui.machines.MACHINE_MENU_ICON_REMOVE_TAG
import io.github.werlang.whistl.ui.machines.MENU_EDIT_TAG
import io.github.werlang.whistl.ui.machines.MENU_RECONNECT_TAG
import io.github.werlang.whistl.ui.machines.MENU_REMOVE_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_CLOSE_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_MOVE_DOWN_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_MOVE_UP_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_NEW_AGENT_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_PIN_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_RENAME_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_ICON_CLOSE_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_ICON_MOVE_DOWN_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_ICON_MOVE_UP_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_ICON_NEW_AGENT_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_ICON_PIN_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_ICON_RENAME_TAG
import io.github.werlang.whistl.ui.spaces.SPACES_SORT_PINNED_ICON_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies leading icons across the overflow/hamburger menus (Agent, Spaces, Machines, Spaces sort), the Agent menu's
 * Steer/Queue toggle (EN & PT-BR), composer cleanliness, and SharedPreferences persistence (SPEC §2.5, §3).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MenuIconsAndSendModeUiTest : ScreenHarness() {

    /** Every Agent menu action (except model, which keeps no invented icon) shows its icon, label and ≥ 48 dp target. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun agentMenuItemsShowIconsLabelsAndToggleSendModeInEnglish() {
        showForGuard(ShotScreen.AgentWorking)
        val app = RuntimeEnvironment.getApplication()
        val sendNowLabel = app.getString(R.string.agent_send_mode_menu, app.getString(R.string.agent_send_mode_steer))
        val queueLabel = app.getString(R.string.agent_send_mode_menu, app.getString(R.string.agent_send_mode_queue))

        // Composer must never gain any send-mode wording.
        val composer = composeRule.onNodeWithTag(AGENT_COMPOSER_TAG, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(
            "composer gained send-mode text",
            collectTexts(composer).none { it.contains("Send now", ignoreCase = true) || it.contains("Queue", ignoreCase = true) },
        )

        openAgentMenu()
        listOf(
            AGENT_MENU_ICON_MODE_TAG to app.getString(R.string.agent_mode_show_chat),
            AGENT_MENU_ICON_SEND_MODE_TAG to sendNowLabel,
            AGENT_MENU_ICON_INTERRUPT_TAG to app.getString(R.string.agents_action_interrupt),
            AGENT_MENU_ICON_CLOSE_TAG to app.getString(R.string.agents_action_close),
            AGENT_MENU_ICON_RENAME_TAG to app.getString(R.string.agents_action_rename),
            AGENT_MENU_ICON_PIN_TAG to app.getString(R.string.agents_action_pin),
            AGENT_MENU_ICON_LIMITS_TAG to app.getString(R.string.agents_action_limits),
        ).forEach { (iconTag, label) ->
            composeRule.onNodeWithTag(iconTag, useUnmergedTree = true).assertExists().assertIsDisplayed()
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists().assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AGENT_SEND_MODE_MENU_TAG)
            .assertWidthIsAtLeast(MinTouchTarget)
            .assertHeightIsAtLeast(MinTouchTarget)
            .performClick()
        composeRule.waitUntil(timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(AGENT_ACTIONS_SHEET_TAG)).fetchSemanticsNodes().isEmpty()
        }

        openAgentMenu()
        composeRule.onNodeWithTag(AGENT_MENU_ICON_SEND_MODE_TAG, useUnmergedTree = true).assertExists().assertIsDisplayed()
        composeRule.onNodeWithText(queueLabel, useUnmergedTree = true).assertExists().assertIsDisplayed()
    }

    /** The Agent menu's send-mode toggle reflects and switches "Enviar agora" / "Enfileirar" in Portuguese. */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun agentMenuSendModeToggleIsLocalizedInPortuguese() {
        showForGuard(ShotScreen.AgentWorking)
        val app = RuntimeEnvironment.getApplication()
        val sendNow = app.getString(R.string.agent_send_mode_menu, app.getString(R.string.agent_send_mode_steer))
        val queue = app.getString(R.string.agent_send_mode_menu, app.getString(R.string.agent_send_mode_queue))

        openAgentMenu()
        composeRule.onNodeWithText(sendNow, useUnmergedTree = true).assertExists().assertIsDisplayed()
        composeRule.onNodeWithTag(AGENT_SEND_MODE_MENU_TAG).performClick()
        composeRule.waitUntil(timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(AGENT_ACTIONS_SHEET_TAG)).fetchSemanticsNodes().isEmpty()
        }

        openAgentMenu()
        composeRule.onNodeWithText(queue, useUnmergedTree = true).assertExists().assertIsDisplayed()
    }

    /** Every Spaces row menu action shows its leading icon alongside its label and keeps its ≥ 48 dp target. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun spaceMenuItemsShowIconsAndKeepLabelsAndTargets() {
        showForGuard(ShotScreen.SpaceMenu)
        val app = RuntimeEnvironment.getApplication()

        listOf(
            Triple(SPACE_MENU_ICON_NEW_AGENT_TAG, MENU_SPACE_NEW_AGENT_TAG, app.getString(R.string.space_menu_new_agent)),
            Triple(SPACE_MENU_ICON_PIN_TAG, MENU_SPACE_PIN_TAG, null),
            Triple(SPACE_MENU_ICON_MOVE_UP_TAG, MENU_SPACE_MOVE_UP_TAG, app.getString(R.string.space_menu_move_up)),
            Triple(SPACE_MENU_ICON_MOVE_DOWN_TAG, MENU_SPACE_MOVE_DOWN_TAG, app.getString(R.string.space_menu_move_down)),
            Triple(SPACE_MENU_ICON_RENAME_TAG, MENU_SPACE_RENAME_TAG, app.getString(R.string.space_menu_rename)),
            Triple(SPACE_MENU_ICON_CLOSE_TAG, MENU_SPACE_CLOSE_TAG, app.getString(R.string.space_menu_close)),
        ).forEach { (iconTag, rowTag, label) ->
            composeRule.onNodeWithTag(iconTag, useUnmergedTree = true).assertExists().assertIsDisplayed()
            composeRule.onNodeWithTag(rowTag)
                .assertWidthIsAtLeast(MinTouchTarget)
                .assertHeightIsAtLeast(MinTouchTarget)
            if (label != null) {
                composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists().assertIsDisplayed()
            }
        }
    }

    /** Every Machines card menu action shows its leading icon alongside its label and keeps its ≥ 48 dp target. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun machineMenuItemsShowIconsAndKeepLabelsAndTargets() {
        showForGuard(ShotScreen.MachineMenu)
        val app = RuntimeEnvironment.getApplication()

        listOf(
            Triple(MACHINE_MENU_ICON_EDIT_TAG, MENU_EDIT_TAG, app.getString(R.string.machine_edit)),
            Triple(MACHINE_MENU_ICON_RECONNECT_TAG, MENU_RECONNECT_TAG, app.getString(R.string.machine_reconnect)),
            Triple(MACHINE_MENU_ICON_REMOVE_TAG, MENU_REMOVE_TAG, app.getString(R.string.machine_remove)),
        ).forEach { (iconTag, rowTag, label) ->
            composeRule.onNodeWithTag(iconTag, useUnmergedTree = true).assertExists().assertIsDisplayed()
            composeRule.onNodeWithTag(rowTag)
                .assertWidthIsAtLeast(MinTouchTarget)
                .assertHeightIsAtLeast(MinTouchTarget)
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists().assertIsDisplayed()
        }
    }

    /** The Spaces sort menu's Keep pinned spaces first row also carries a leading icon. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun spacesSortMenuPinnedFirstItemShowsLeadingIcon() {
        showForGuard(ShotScreen.SpacesSortMenu)
        val app = RuntimeEnvironment.getApplication()

        composeRule.onNodeWithTag(SPACES_SORT_PINNED_ICON_TAG, useUnmergedTree = true).assertExists().assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.spaces_sort_pinned_first), useUnmergedTree = true)
            .assertExists()
            .assertIsDisplayed()
    }

    /** SharedPreferencesSendModesStore persists per-terminal modes across fresh repository instances. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun sharedPreferencesSendModesStorePersistsPerTerminal() {
        val context = RuntimeEnvironment.getApplication()
        val keyA = SendModes.key("m1", "t1")
        val keyB = SendModes.key("m1", "t2")
        val writer = DefaultSendModes(SharedPreferencesSendModesStore(context))

        assertEquals(SendMode.Steer, writer.modeFor(keyA))
        assertEquals(SendMode.Queue, writer.toggle(keyA))

        val reader = DefaultSendModes(SharedPreferencesSendModesStore(context))
        assertEquals(SendMode.Queue, reader.modeFor(keyA))
        assertEquals(SendMode.Steer, reader.modeFor(keyB))
    }

    private fun openAgentMenu() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.agent_options)
        composeRule.onNode(hasContentDescription(description) and hasClickAction()).performClick()
        composeRule.waitUntilAtLeastOneExists(
            hasTestTag(AGENT_ACTIONS_SHEET_TAG),
            timeoutMillis = ScreenHarness.SHEET_TIMEOUT_MS,
        )
        composeRule.waitForIdle()
    }

    private fun collectTexts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> {
        val own = node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
            .map { it.text }
        return own + node.children.flatMap { collectTexts(it) }
    }
}
