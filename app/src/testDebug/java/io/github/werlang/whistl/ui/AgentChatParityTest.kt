package io.github.werlang.whistl.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.github.werlang.whistl.core.chat.ChatFileChange
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus
import io.github.werlang.whistl.core.chat.withTurnChanges
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_CHANGES_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_ROW_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TAG
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatReveal
import io.github.werlang.whistl.ui.agent.ChatTranscript
import io.github.werlang.whistl.ui.agent.ChatUiState
import io.github.werlang.whistl.ui.theme.WhistlTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Chat's parity with the agent-chat mod (SPEC §2.5), on the real [ChatTranscript]: the prompt outline jumps through the
 * pinned strip's own scroll path, the turn summary sits under the turn's last reply, and a paced reveal draws only its cut.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentChatParityTest : ScreenHarness() {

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

    /** Three turns, each long enough that only one prompt fits on screen. */
    private fun threeTurns(): List<ChatItem> = buildList {
        listOf(100L, 200L, 300L).forEachIndexed { turn, base ->
            add(ChatItem.User(base, "prompt number ${turn + 1}"))
            repeat(14) { add(ChatItem.Assistant(base + 1 + it, "reply ${turn + 1}.${it + 1}")) }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun pickingAPromptInTheOutlineScrollsToItsTurn() {
        val items = threeTurns()
        val listState = LazyListState()
        showChat(ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items)), listState)

        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_TAG).performClick()
        composeRule.waitForIdle()
        // The prompt being read (the last one, at the tail) is marked as current.
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_ROW_TAG + 300L, useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_ROW_TAG + 100L, useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))

        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_ROW_TAG + 100L, useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        assertEquals(items.indexOfFirst { it.id == 100L }, listState.firstVisibleItemIndex)
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_ROW_TAG + 100L, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun oneLoadedPromptOffersNoOutline() {
        val items = listOf(ChatItem.User(1, "only prompt"), ChatItem.Assistant(2, "answer"))
        showChat(ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items)))
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_TAG).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun theTurnSummaryCountsTwoEditsAndLeavesTheFailedOneOut() {
        fun edit(id: Long, file: String, added: Int, removed: Int, status: ChatToolStatus = ChatToolStatus.Done) =
            ChatItem.Tool(id, "t$id", "Edit", file, "", status, ChatToolAction.Edit, listOf(ChatFileChange(file, added, removed)))
        val items = withTurnChanges(
            listOf(
                ChatItem.User(1, "fix it"),
                edit(2, "src/alpha.kt", 4, 1),
                edit(3, "src/broken.kt", 9, 9, ChatToolStatus.Failed),
                ChatItem.Tool(4, "t4", "Write", "docs/notes.md", "", ChatToolStatus.Done, ChatToolAction.Edit, listOf(ChatFileChange("docs/notes.md", 0, 0))),
                ChatItem.Assistant(5, "Fixed."),
            ),
        )
        showChat(ChatHost(ChatUiState(availability = ChatAvailability.Ready, items = items)))

        val summary = hasTestTag(AGENT_CHAT_CHANGES_TAG)
        composeRule.onNode(summary and hasAnyDescendant(hasText("Edited 2 files")), useUnmergedTree = true).assertExists()
        composeRule.onNode(summary and hasAnyDescendant(hasText("alpha.kt")), useUnmergedTree = true).assertExists()
        composeRule.onNode(summary and hasAnyDescendant(hasText("notes.md")), useUnmergedTree = true).assertExists()
        composeRule.onNode(summary and hasAnyDescendant(hasText("broken.kt")), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNode(summary and hasAnyDescendant(hasText("+4")), useUnmergedTree = true).assertExists()
        composeRule.onNode(summary and hasAnyDescendant(hasText("+9")), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNode(summary and hasAnyDescendant(hasText("+0")), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNode(summary and hasAnyDescendant(hasText("−0")), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun aRevealDrawsOnlyItsCut() {
        val full = "The parser rejects an empty line before it reaches the tokenizer."
        val items = listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, full))
        val host = ChatHost(
            ChatUiState(availability = ChatAvailability.Ready, items = items, reveal = ChatReveal(2, full, 10)),
        )
        showChat(host)
        // The cut itself is on screen: the first ten characters are drawn and the rest is not.
        composeRule.onNode(
            hasTestTag(AGENT_CHAT_TAG) and hasAnyDescendant(hasText(full.take(10), substring = true)),
            useUnmergedTree = true,
        ).assertExists()
        composeRule.onNode(hasTestTag(AGENT_CHAT_TAG) and hasAnyDescendant(hasText(full)), useUnmergedTree = true)
            .assertDoesNotExist()
        host.state = host.state.copy(reveal = null)
        composeRule.waitForIdle()
        composeRule.onNode(hasTestTag(AGENT_CHAT_TAG) and hasAnyDescendant(hasText(full)), useUnmergedTree = true)
            .assertExists()
    }
}
