package io.github.werlang.whistl.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.AntigravityTranscriptMapper
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ClaudeTranscriptLine
import io.github.werlang.whistl.core.chat.ClaudeTranscriptMapper
import io.github.werlang.whistl.core.chat.CodexTranscriptMapper
import io.github.werlang.whistl.core.chat.OpenCodeMessage
import io.github.werlang.whistl.core.chat.OpenCodeTranscriptMapper
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_PINNED_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TO_BOTTOM_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODE_TAG
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatTranscript
import io.github.werlang.whistl.ui.agent.ChatUiState
import io.github.werlang.whistl.ui.agent.resolvePinnedUser
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.WhistlTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The fixed last-prompt strip above the chat list (SPEC §2.5). The tests drive the real [ChatTranscript] on the chat
 * window: the strip shows the last [ChatItem.User] of the loaded window, crops a long prompt to two lines, scrolls that
 * prompt to the top on tap and stops following the tail, so an append or a growing reply cannot pull the view away.
 * They also prove the strip is absent without a user prompt and in Terminal mode, and that the four harness readers all
 * end at the same prompt in the real Compose surface. The Claude input is synthetic because no Claude JSONL fixture lives
 * under app/src/test/resources; it mirrors ClaudeTranscriptMapperTest.userTextBecomesAPrompt.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class AgentPinnedUserTest : ScreenHarness() {

    /** One mutable chat state under composition, so a test can append or replace the window as the poller does. */
    private class ChatHost(initial: ChatUiState) {
        var state by mutableStateOf(initial)
    }

    private fun showChat(host: ChatHost, listState: LazyListState = LazyListState()) {
        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                ChatTranscript(
                    state = host.state,
                    onLoadEarlier = {},
                    onRetry = {},
                    onJumpToLatest = {},
                    listState = listState,
                )
            }
        }
        composeRule.waitForIdle()
    }

    /**
     * A conversation long enough that the last prompt can be the first visible row and its tail still fits the viewport
     * after a short scroll. The item immediately before the last prompt is unique, so its absence proves the scroll
     * landed exactly on the prompt.
     */
    private fun conversation(prompt: String, replies: Int = 16, baseId: Long = 10L): List<ChatItem> = buildList {
        add(ChatItem.User(1L + baseId, "first prompt"))
        add(ChatItem.Assistant(2L + baseId, "first answer"))
        add(ChatItem.Assistant(3L + baseId, "before target"))
        add(ChatItem.User(4L + baseId, prompt))
        repeat(replies) { index -> add(ChatItem.Assistant(5L + baseId + index, "reply ${index + 1}")) }
    }

    /** The index of the last prompt in [conversation] plus the pagination row when one is shown. */
    private fun targetIndex(leading: Int = 0): Int = leading + 3

    private fun pinHeightDp(): Float =
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG, useUnmergedTree = true)
            .fetchSemanticsNode().size.height / composeRule.density.density

    /** The list holds the prompt's own bubble, not only the copy the fixed strip shows. */
    private fun assertPromptBubble(text: String) {
        composeRule.onNode(
            hasTestTag(AGENT_CHAT_TAG) and hasAnyDescendant(hasText(text)),
            useUnmergedTree = true,
        ).assertExists()
    }

    /** The list does not hold the prompt's bubble (the fixed strip is not part of the list). */
    private fun assertNoPromptBubble(text: String) {
        composeRule.onNode(
            hasTestTag(AGENT_CHAT_TAG) and hasAnyDescendant(hasText(text)),
            useUnmergedTree = true,
        ).assertDoesNotExist()
    }

    /** The pin strip, merged, carries the prompt as its text. */
    private fun assertPinShows(text: String) {
        composeRule.onNode(hasTestTag(AGENT_CHAT_PINNED_TAG) and hasText(text)).assertExists()
    }

    private fun assertPinDoesNotShow(text: String) {
        composeRule.onNode(hasTestTag(AGENT_CHAT_PINNED_TAG) and hasText(text)).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aLongPromptIsCroppedToTwoLinesWithEllipsisAndTheStripStaysCompact() {
        val prompt = "Please inspect the parser, keep every failing test, and explain the empty-input branch " +
            "without rewriting the tokenizer, because the fix has to stay small and the rest of the suite must " +
            "keep passing on the same build."
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation(prompt)))
        showChat(host)

        val node = composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG, useUnmergedTree = true)
        node.assertExists()
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).assertExists()
        val pin = node.fetchSemanticsNode()
        val list = composeRule.onNodeWithTag(AGENT_CHAT_TAG).fetchSemanticsNode()
        assertTrue("the pin strip is not above the list", pin.boundsInRoot.bottom <= list.boundsInRoot.top)

        val promptNode = composeRule.onNodeWithText(prompt, useUnmergedTree = true)
        promptNode.assertExists()
        val layouts = mutableListOf<TextLayoutResult>()
        promptNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout -> getLayout(layouts) }
        val layout = layouts.single()
        assertEquals("a long prompt must be cropped to two lines", 2, layout.lineCount)
        assertTrue("the cropped prompt must report visual overflow", layout.hasVisualOverflow)
        assertTrue("the second line must end with an ellipsis", layout.isLineEllipsized(1))

        val heightDp = pinHeightDp()
        println(
            "AgentPinned height=${heightDp}dp width=${pin.size.width / composeRule.density.density}dp " +
                "fontScale=${composeRule.density.fontScale} lineCount=${layout.lineCount} " +
                "ellipsized=${layout.isLineEllipsized(1)}",
        )
        assertTrue("the strip must keep the 48 dp touch target, measured ${heightDp}dp", heightDp >= MinTouchTarget.value - 0.5f)
        assertTrue("the strip grew beyond a compact two-line bar, measured ${heightDp}dp", heightDp <= 56f)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun tappingThePinScrollsTheLastPromptToTheTopAndLaterChangesDoNotFollow() {
        val prompt = "investigate the parser failure"
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation(prompt)))
        val listState = LazyListState()
        showChat(host, listState)

        // The window opens at the tail, so the bubble is above the viewport while the strip still shows its text.
        assertNoPromptBubble(prompt)
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("the last prompt must become the first visible row", targetIndex(), listState.firstVisibleItemIndex)
            assertEquals("the last prompt must sit at the top edge", 0, listState.firstVisibleItemScrollOffset)
        }
        assertPromptBubble(prompt)

        // An append must not move the pinned prompt.
        composeRule.runOnIdle {
            host.state = host.state.copy(items = host.state.items + ChatItem.Assistant(90L, "late reply"))
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("an append re-enabled following", targetIndex(), listState.firstVisibleItemIndex)
        }

        // A reply that grows in place (same id) must not move it either.
        val grown = host.state.items.toMutableList()
        grown[grown.lastIndex] = ChatItem.Assistant(90L, "a growing reply\n".repeat(60))
        composeRule.runOnIdle { host.state = host.state.copy(items = grown) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("a growing reply re-enabled following", targetIndex(), listState.firstVisibleItemIndex)
        }
    }

    /**
     * The pin jump can land on the end of a conversation short enough that its tail is already visible. The layout
     * sample that the jump itself produces must not re-arm following; a long append proves it stayed off.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aPinJumpThatAlreadyReachesTheTailStillStopsFollowing() {
        val prompt = "short prompt"
        val host = ChatHost(
            ChatUiState(
                availability = ChatAvailability.Ready,
                items = listOf(ChatItem.User(1L, prompt), ChatItem.Assistant(2L, "short answer")),
            ),
        )
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("the last prompt must be the first visible row", 0, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }

        composeRule.runOnIdle {
            host.state = host.state.copy(
                items = host.state.items + ChatItem.Assistant(3L, (1..200).joinToString("\n") { "line $it" }),
            )
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("the layout after the pin jump re-enabled following", 0, listState.firstVisibleItemIndex)
        }
        assertPromptBubble(prompt)
    }

    /**
     * A prompt just before the end of the window must still reach the top edge. Without the pin's own scroll room the
     * LazyColumn clamps at the end of the content and leaves the prompt where it was.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aPromptNearTheTailReachesTheTopEdgeAfterTheTap() {
        val prompt = "last prompt near the tail"
        val host = ChatHost(
            ChatUiState(
                availability = ChatAvailability.Ready,
                items = listOf(
                    ChatItem.User(1L, "first prompt"),
                    ChatItem.Assistant(2L, "first answer"),
                    ChatItem.User(3L, prompt),
                    ChatItem.Assistant(4L, "short closing reply"),
                ),
            ),
        )
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("the prompt did not reach the top with little content below", 2, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }
        assertPromptBubble(prompt)
    }

    /**
     * A drag that stops with half of a long reply below the footer is not the end of the list. Growing that reply must
     * not make the follow catch up, or the pinned prompt is pulled away without the user reaching the bottom.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aDragThatStopsWithALongReplyBelowDoesNotResumeFollowing() {
        val prompt = "partial target"
        fun items(lines: Int): List<ChatItem> = listOf(
            ChatItem.User(1L, prompt),
            ChatItem.Assistant(2L, "short reply"),
            ChatItem.Assistant(3L, (1..lines).joinToString("\n") { "detail $it" }),
        )
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items(120)))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(0, listState.firstVisibleItemIndex) }

        composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 40f)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue("the drag already reached the end, so it cannot falsify the follow", listState.canScrollForward)
        }

        composeRule.runOnIdle { host.state = host.state.copy(items = items(240)) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("a partial drag re-enabled following through a long reply", 0, listState.firstVisibleItemIndex)
        }
        assertPromptBubble(prompt)
    }

    /**
     * OpenCode `/new` empties the window before the new session's items arrive. The suspension belongs to the old
     * conversation; the new one must open following its own tail.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun anEmptiedWindowResetsFollowingForTheNextSession() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("old prompt")))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(targetIndex(), listState.firstVisibleItemIndex) }

        composeRule.runOnIdle { host.state = ChatUiState(availability = ChatAvailability.Ready, items = emptyList()) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).assertDoesNotExist()

        composeRule.runOnIdle {
            host.state = ChatUiState(availability = ChatAvailability.Ready, items = conversation("new prompt", baseId = 400L))
        }
        composeRule.waitForIdle()
        assertPinShows("new prompt")
        composeRule.onNodeWithText("reply 16", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aUserScrollBackToTheBottomResumesFollowing() {
        val prompt = "follow me"
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation(prompt, replies = 16)))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(targetIndex(), listState.firstVisibleItemIndex) }

        var swipes = 0
        while (swipes < 10 && composeRule.runOnIdle { listState.canScrollForward }) {
            composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput { swipeUp() }
            composeRule.waitForIdle()
            swipes++
        }
        println("AgentPinned follow resumed after $swipes swipes")
        composeRule.runOnIdle { assertFalse("the user never reached the bottom", listState.canScrollForward) }

        composeRule.runOnIdle {
            host.state = host.state.copy(items = host.state.items + ChatItem.Assistant(90L, "followed reply"))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("followed reply", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aWindowWithOnlyRepliesDrawsNoPin() {
        val host = ChatHost(
            ChatUiState(
                availability = ChatAvailability.Ready,
                items = listOf(ChatItem.Assistant(1L, "an answer"), ChatItem.Thought(2L, "a thought")),
            ),
        )
        showChat(host)

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aDetachedWindowKeepsThePinAndJumpToLatestRestoresFollowing() {
        val prompt = "history prompt"
        var jumps = 0
        val host = ChatHost(
            ChatUiState(availability = ChatAvailability.Ready, items = conversation(prompt), detached = true),
        )
        val listState = LazyListState()
        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                ChatTranscript(
                    state = host.state,
                    onLoadEarlier = {},
                    onRetry = {},
                    onJumpToLatest = { jumps++ },
                    listState = listState,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertEquals(0, listState.firstVisibleItemIndex) }
        assertPinShows("first prompt")

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(targetIndex() + 2)
        composeRule.waitForIdle()

        assertPinShows(prompt)
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(targetIndex(), listState.firstVisibleItemIndex) }

        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals("Jump to latest was not requested", 1, jumps)

        // The jump follows the tail again: a later append scrolls into view.
        composeRule.runOnIdle {
            host.state = host.state.copy(detached = false, items = host.state.items + ChatItem.Assistant(90L, "live tail"))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("live tail", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun thePinIsAbsentInTerminalMode() {
        showForGuard(ShotScreen.AgentChat)
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).assertExists()

        composeRule.onNodeWithTag(AGENT_MODE_TAG).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun thePinIsAnAccessibleButtonWithAnEnglishDescription() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("described prompt")))
        showChat(host)

        val description = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_pinned_description)
        composeRule.onNode(hasContentDescription(description) and hasClickAction()).assertExists()
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule.onNodeWithContentDescription(description).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun thePinDescriptionIsLocalizedInPortuguese() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("prompt descrito")))
        showChat(host)

        val description = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_pinned_description)
        composeRule.onNodeWithContentDescription(description).assertExists()
        composeRule.onNodeWithContentDescription(description).assert(hasClickAction())
    }

    /**
     * The earlier row adds a leading index. Tapping the pin must account for it, and a page that arrives after the tap
     * must not re-anchor the view away from the prompt the user asked to see.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun thePinAccountsForTheEarlierRowAndAPrependedPageKeepsItsTurnInPlace() {
        val prompt = "current prompt"
        val host = ChatHost(
            ChatUiState(availability = ChatAvailability.Ready, items = conversation(prompt), hasEarlier = true),
        )
        val listState = LazyListState()
        showChat(host, listState)

        assertPinShows(prompt)
        // Scroll to the Earlier row (index 0): the scroll-following pin falls back to the first user turn ("first prompt").
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.waitForIdle()
        assertPinShows("first prompt")
        val loadEarlier = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_load_earlier)
        composeRule.onNode(hasText(loadEarlier) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("the earlier row was not accounted for", 1, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }

        // A backward page lands: the window grows above the prompt and the pagination row goes away.
        composeRule.runOnIdle {
            host.state = host.state.copy(
                hasEarlier = false,
                items = listOf(
                    ChatItem.User(201L, "older prompt"),
                    ChatItem.Assistant(202L, "older answer"),
                ) + host.state.items,
            )
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(
                "a prepended page moved the prompt the user pinned",
                2,
                listState.firstVisibleItemIndex,
            )
        }
        assertPinShows("first prompt")
        val pin = composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG, useUnmergedTree = true).fetchSemanticsNode()
        val list = composeRule.onNodeWithTag(AGENT_CHAT_TAG).fetchSemanticsNode()
        assertTrue("the pin is not fixed above the list after a prepend", pin.boundsInRoot.bottom <= list.boundsInRoot.top)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aNewSessionReplacesThePinnedPromptAndTheJumpTarget() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("prompt A")))
        val listState = LazyListState()
        showChat(host, listState)
        assertPinShows("prompt A")

        val replacement = listOf(
            ChatItem.Assistant(301L, "new intro"),
            ChatItem.Assistant(302L, "new intro two"),
        ) + conversation("prompt B", baseId = 400L)
        composeRule.runOnIdle { host.state = ChatUiState(availability = ChatAvailability.Ready, items = replacement) }
        composeRule.waitForIdle()

        assertPinShows("prompt B")
        assertPinDoesNotShow("prompt A")
        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("the tap still targeted the previous session's prompt", 5, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }
    }

    /**
     * Every adapter that can open Chat must fill the strip with that harness's prompt. The expected text is a literal
     * per fixture, so one harness's mapping cannot make another pass. All four inputs are recorded fixtures under
     * app/src/test/resources or app/src/testDebug/resources (Claude uses `/claude_tool_result_markdown.jsonl`, the same
     * fixture ChatFormattingTest reads).
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun everyHarnessPromptReachesThePinnedStripInTheRealChatSurface() {
        val cases = listOf(
            "claude" to (
                ClaudeTranscriptMapper().map(resourceLines("/claude_tool_result_markdown.jsonl")) to
                    "Mostre o bloco de código com unicode e verifique o tool_result."
                ),
            "codex" to (CodexTranscriptMapper().map(resourceLines("/codex/codex-events.jsonl")) to "real prompt"),
            "opencode" to (OpenCodeTranscriptMapper().map(openCodeMessages()) to "visible prompt"),
            "antigravity" to (AntigravityTranscriptMapper().map(resourceLines("/antigravity/transcript.jsonl")) to "look"),
        )
        cases.forEach { (name, pair) ->
            assertEquals("$name fixture does not end at its expected prompt", pair.second, pair.first.lastUserText())
        }

        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = cases.first().second.first))
        showChat(host)
        for ((name, pair) in cases) {
            composeRule.runOnIdle { host.state = ChatUiState(availability = ChatAvailability.Ready, items = pair.first) }
            composeRule.waitForIdle()
            val pinned = composeRule.onAllNodes(
                hasTestTag(AGENT_CHAT_PINNED_TAG) and hasText(pair.second),
            ).fetchSemanticsNodes()
            assertTrue(
                "$name: the pinned strip does not show the harness prompt \"${pair.second}\"",
                pinned.isNotEmpty(),
            )
        }
    }

    @Test
    fun resolvePinnedUserTracksScrollPositionAndEdgeCases() {
        assertNull(resolvePinnedUser(emptyList(), leading = 0, firstVisibleIndex = 0, atBottom = true))

        val first = ChatItem.User(1L, "first")
        val second = ChatItem.User(2L, "second")
        val turns = listOf(2 to first, 6 to second)

        // At bottom or before first layout: always returns the last user turn.
        assertEquals(second, resolvePinnedUser(turns, leading = 0, firstVisibleIndex = 0, atBottom = true))
        assertEquals(second, resolvePinnedUser(turns, leading = 0, firstVisibleIndex = null, atBottom = false))

        // Scrolled up: picks highest-index user turn <= (firstVisibleIndex - leading).
        assertEquals(first, resolvePinnedUser(turns, leading = 0, firstVisibleIndex = 5, atBottom = false))
        assertEquals(second, resolvePinnedUser(turns, leading = 0, firstVisibleIndex = 6, atBottom = false))
        assertEquals(second, resolvePinnedUser(turns, leading = 0, firstVisibleIndex = 8, atBottom = false))

        // Viewport top above first user turn (including Earlier row with leading = 1): falls back to first turn.
        assertEquals(first, resolvePinnedUser(turns, leading = 0, firstVisibleIndex = 0, atBottom = false))
        assertEquals(first, resolvePinnedUser(turns, leading = 1, firstVisibleIndex = 0, atBottom = false))
        assertEquals(first, resolvePinnedUser(turns, leading = 1, firstVisibleIndex = 6, atBottom = false))
        assertEquals(second, resolvePinnedUser(turns, leading = 1, firstVisibleIndex = 7, atBottom = false))
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun scrollingUpUpdatesThePinToTheEarlierTurnAndScrollingDownAdvancesIt() {
        val items = buildList {
            add(ChatItem.Assistant(1L, "intro"))
            add(ChatItem.User(2L, "first prompt"))
            repeat(12) { idx -> add(ChatItem.Assistant(10L + idx, "reply a ${idx + 1}")) }
            add(ChatItem.User(30L, "second prompt"))
            repeat(12) { idx -> add(ChatItem.Assistant(40L + idx, "reply b ${idx + 1}")) }
        }
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items, hasEarlier = true))
        val listState = LazyListState()
        showChat(host, listState)

        // At tail: shows last user turn.
        assertPinShows("second prompt")

        // Scroll above second prompt (index 14 + leading 1 = 15) into first turn's replies.
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        composeRule.waitForIdle()
        assertPinShows("first prompt")
        assertPinDoesNotShow("second prompt")

        // Scroll back down past second prompt (still above bottom).
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(16)
        composeRule.waitForIdle()
        assertPinShows("second prompt")

        // Scroll all the way to the Earlier row (above first user turn): strip keeps first user turn.
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.waitForIdle()
        assertPinShows("first prompt")
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun tappingAnEarlierPinnedPromptScrollsToThatTurnByIdAndSuspendsFollowing() {
        val items = buildList {
            add(ChatItem.User(1L, "first prompt"))
            repeat(12) { idx -> add(ChatItem.Assistant(10L + idx, "reply a ${idx + 1}")) }
            add(ChatItem.User(30L, "second prompt"))
            repeat(12) { idx -> add(ChatItem.Assistant(40L + idx, "reply b ${idx + 1}")) }
        }
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        composeRule.waitForIdle()
        assertPinShows("first prompt")

        composeRule.onNodeWithTag(AGENT_CHAT_PINNED_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("tapping earlier pin must scroll to the earlier user turn", 0, listState.firstVisibleItemIndex)
            assertEquals(0, listState.firstVisibleItemScrollOffset)
        }

        // Appending a new reply must not pull the viewport away from the pinned earlier turn.
        composeRule.runOnIdle {
            host.state = host.state.copy(items = host.state.items + ChatItem.Assistant(99L, "late reply"))
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(0, listState.firstVisibleItemIndex)
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun toBottomButtonIsAbsentWhenEmptyOrAtBottom() {
        val emptyHost = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = emptyList()))
        showChat(emptyHost)
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertDoesNotExist()

        composeRule.runOnIdle {
            emptyHost.state = ChatUiState(
                availability = ChatAvailability.Ready,
                items = listOf(ChatItem.User(1L, "hi"), ChatItem.Assistant(2L, "hello")),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun toBottomButtonIsAbsentInTerminalMode() {
        showForGuard(ShotScreen.AgentChatScrolled)
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(AGENT_MODE_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun toBottomButtonAppearsWhenScrolledUpWithAccessibleTouchTarget() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("prompt", replies = 24)))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertDoesNotExist()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.waitForIdle()

        val description = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_to_bottom)
        val button = composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG)
        button.assertIsDisplayed()
        button.assert(hasClickAction())
        button.assert(hasContentDescription(description))
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        val node = button.fetchSemanticsNode()
        val widthDp = node.size.width / composeRule.density.density
        val heightDp = node.size.height / composeRule.density.density
        assertTrue("touch target width ${widthDp}dp < 48dp", widthDp >= MinTouchTarget.value - 0.5f)
        assertTrue("touch target height ${heightDp}dp < 48dp", heightDp >= MinTouchTarget.value - 0.5f)
    }

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun toBottomButtonDescriptionIsLocalizedInPortuguese() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("prompt", replies = 24)))
        showChat(host)

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.waitForIdle()

        val description = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_to_bottom)
        composeRule.onNodeWithContentDescription(description).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(description).assert(hasClickAction())
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun tappingToBottomReachesBottomHidesButtonAndReArmsFollowing() {
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = conversation("prompt", replies = 24)))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            assertFalse("list did not reach the bottom", listState.canScrollForward)
        }
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertDoesNotExist()

        composeRule.runOnIdle {
            host.state = host.state.copy(items = host.state.items + ChatItem.Assistant(99L, "followed tail message"))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("followed tail message", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun tappingToBottomFromTopOf220ItemsCompletesWithin600Ms() {
        val items = buildList {
            repeat(20) { turn ->
                val base = turn * 11L
                add(ChatItem.User(base + 1L, "user turn ${turn + 1}"))
                repeat(10) { reply ->
                    add(ChatItem.Assistant(base + 2L + reply, "assistant reply ${turn + 1}.${reply + 1}"))
                }
            }
        }
        assertEquals(220, items.size)
        val host = ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items))
        val listState = LazyListState()
        showChat(host, listState)

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(0, listState.firstVisibleItemIndex)
            assertTrue(listState.canScrollForward)
        }

        val startVirtualMs = composeRule.mainClock.currentTime
        val startWallNs = System.nanoTime()
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).performClick()
        composeRule.waitForIdle()
        val virtualMs = composeRule.mainClock.currentTime - startVirtualMs
        val wallMs = (System.nanoTime() - startWallNs) / 1_000_000L

        println("AgentChatToBottom speed: items=220 virtualMs=$virtualMs wallMs=$wallMs")
        composeRule.runOnIdle {
            assertFalse("list did not reach the bottom", listState.canScrollForward)
        }
        assertTrue("scroll to bottom took ${virtualMs}ms (> 600ms)", virtualMs <= 600L)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun batchAppendWhileFollowingBottomScrollsToNewTail() {
        val initialItems = conversation("prompt", replies = 14) + listOf(
            ChatItem.Thought(199L, (1..60).joinToString("\n") { "reasoning line $it" }),
            ChatItem.Assistant(200L, "before background"),
        )
        val host = ChatHost(
            ChatUiState(
                availability = ChatAvailability.Ready,
                items = initialItems,
            ),
        )
        val listState = LazyListState()
        val readingTailEvents = mutableListOf<Boolean>()
        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                ChatTranscript(
                    state = host.state,
                    onLoadEarlier = {},
                    onRetry = {},
                    onJumpToLatest = {},
                    onReadingTail = { readingTailEvents += it },
                    listState = listState,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            assertFalse("initial chat must sit at the bottom", listState.canScrollForward)
            readingTailEvents.clear()
        }

        // Trigger a layout pass that pushes the last item below the viewport without any user scroll/drag
        // (the same viewport sample that occurs when a background batch grows totalItemsCount before scrollToItem).
        val thoughtLabel = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_thought)
        composeRule.onNode(hasText(thoughtLabel, substring = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()

        assertFalse(
            "a non-scroll layout pass must never disengage followsBottom / readingTail",
            readingTailEvents.contains(false),
        )

        // Simulate returning from background: a full turn (multiple items at once) arrives in a single state emission.
        val batch = buildList {
            add(ChatItem.Assistant(201L, "step 1 completed\n".repeat(4)))
            add(ChatItem.Assistant(202L, "step 2 completed\n".repeat(4)))
            add(ChatItem.Assistant(203L, "step 3 completed\n".repeat(4)))
            add(ChatItem.Assistant(204L, "step 4 completed\n".repeat(4)))
            add(ChatItem.Assistant(205L, "final answer after background"))
        }
        composeRule.runOnIdle {
            host.state = host.state.copy(items = host.state.items + batch)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("final answer after background", useUnmergedTree = true).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(
                "auto-follow must land on the last appended item",
                host.state.items.lastIndex,
                listState.layoutInfo.visibleItemsInfo.last().index,
            )
            assertFalse("must remain at bottom without leaving tail off-screen", listState.canScrollForward)
        }
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun batchAppendAfterUserDragUpDoesNotAutoScroll() {
        val host = ChatHost(
            ChatUiState(
                availability = ChatAvailability.Ready,
                items = conversation("prompt", replies = 24),
            ),
        )
        val listState = LazyListState()
        showChat(host, listState)

        // Real user drag downward (scrolling up toward earlier items) disengages auto-follow.
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(0f, 600f))
            up()
        }
        composeRule.waitForIdle()
        val beforeFirst = composeRule.runOnIdle { listState.firstVisibleItemIndex }
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertIsDisplayed()

        composeRule.runOnIdle {
            host.state = host.state.copy(
                items = host.state.items + listOf(
                    ChatItem.Assistant(301L, "late batch 1"),
                    ChatItem.Assistant(302L, "late batch 2"),
                    ChatItem.Assistant(303L, "late batch 3"),
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            assertEquals("scrolled-up viewport must not jump on batch append", beforeFirst, listState.firstVisibleItemIndex)
            assertTrue("tail must stay below viewport", listState.canScrollForward)
        }
        composeRule.onNodeWithTag(AGENT_CHAT_TO_BOTTOM_TAG).assertIsDisplayed()
    }

    /** The last user prompt in a mapper output. */
    private fun List<ChatItem>.lastUserText(): String? = lastOrNull { it is ChatItem.User }?.let { (it as ChatItem.User).text }

    /** One classpath JSONL fixture with absolute byte offsets, as the readers hand it to the mappers. */
    private fun resourceLines(path: String): List<ClaudeTranscriptLine> {
        val text = requireNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }
            .bufferedReader(Charsets.UTF_8).readText()
        var offset = 0L
        return text.lineSequence().filter { it.isNotBlank() }.map { line ->
            val bytes = line.toByteArray(Charsets.UTF_8)
            ClaudeTranscriptLine(offset, bytes).also { offset += bytes.size + 1 }
        }.toList()
    }

    /** The OpenCode rows of the session fixture, shaped as the reader parses them. */
    private fun openCodeMessages(): List<OpenCodeMessage> {
        val root = Json.parseToJsonElement(
            requireNotNull(javaClass.getResourceAsStream("/opencode/opencode-session.json")) { "missing opencode fixture" }
                .bufferedReader(Charsets.UTF_8).readText(),
        ) as JsonObject
        return (root["messages"] as JsonArray).map { element ->
            val row = element as JsonObject
            OpenCodeMessage(
                seq = row["seq"]!!.jsonPrimitive.long,
                type = row["type"]!!.jsonPrimitive.content,
                timeUpdated = row["timeUpdated"]!!.jsonPrimitive.long,
                data = row["data"] ?: row["rawData"],
                size = row.toString().length.toLong(),
                fingerprint = row.toString().hashCode().toString(),
            )
        }
    }
}
