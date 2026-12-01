package io.github.werlang.whistl.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatQuestionStatus
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatTranscript
import io.github.werlang.whistl.ui.agent.ChatUiState
import io.github.werlang.whistl.ui.theme.WhistlTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Compose/Robolectric coverage for read-only question cards, kept outside the Roborazzi golden suite. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentQuestionCardTest : ScreenHarness() {

    /** Descriptions are clamped and transcript order remains the source order in English. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun runningQuestionPrecedesReplyAndClampsDescription() {
        val question = ChatItem.Question(
            id = 1,
            prompt = "Which approach should I take?",
            options = listOf(
                ChatItem.Question.Option(
                    label = "Keep the current API",
                    description = "Preserve the public interface and update its internals. " +
                        "This extra text should be clipped after two rendered lines.",
                ),
            ),
            status = ChatQuestionStatus.Running,
        )
        showRows(question, ChatItem.Assistant(id = 2, text = "I will proceed with the API."))

        composeRule.onNodeWithText("Keep the current API").assertIsDisplayed().assertHasNoClickAction()
        val description = composeRule.onNodeWithText(
            "Preserve the public interface and update its internals. This extra text should be clipped after two rendered lines.",
        )
        val layoutResults = mutableListOf<TextLayoutResult>()
        description.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getTextLayoutResult ->
            assertTrue("the description should expose its text layout", getTextLayoutResult(layoutResults))
        }
        val lineCount = layoutResults.singleOrNull()?.lineCount
        assertTrue("description should be visible and limited to two lines, got $lineCount", lineCount != null && lineCount <= 2)

        val prompt = composeRule.onNodeWithText(question.prompt).fetchSemanticsNode()
        val reply = composeRule.onNodeWithText("I will proceed with the API.").fetchSemanticsNode()
        assertTrue("question card must precede the reply", prompt.boundsInRoot.top < reply.boundsInRoot.top)
        composeRule.onNodeWithText("Waiting for an answer").assertIsDisplayed().assertHasNoClickAction()
    }

    /** An answered question identifies its selected option in both supported locales. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun answeredQuestionShowsSelectionInEnglish() {
        val question = answeredQuestion()
        showRows(question)

        composeRule.onNodeWithText("Answered").assertIsDisplayed()
        composeRule.onNodeWithText("Keep the current API").assertIsDisplayed().assertHasNoClickAction()
        composeRule.onNodeWithText("Selected").assertIsDisplayed()
    }

    /** Question state and selection copy are localized in Brazilian Portuguese. */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun answeredQuestionShowsSelectionInPortuguese() {
        showRows(answeredQuestion())

        composeRule.onNodeWithText("Respondida").assertIsDisplayed()
        composeRule.onNodeWithText("Selecionada").assertIsDisplayed()
    }

    /** Cancelled question content remains visible but has no interactive choice affordance. */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun cancelledQuestionIsReadOnlyInPortuguese() {
        val question = answeredQuestion().copy(status = ChatQuestionStatus.Cancelled, selectedLabels = emptyList())
        showRows(question)

        composeRule.onNodeWithText("Cancelada").assertIsDisplayed().assertHasNoClickAction()
        composeRule.onNodeWithText("Keep the current API").assertIsDisplayed().assertHasNoClickAction()
    }

    /** Renders the production chat surface with an injected transcript using the shared Robolectric screen harness. */
    private fun showRows(vararg items: ChatItem) {
        composeRule.setContent {
            WhistlTheme {
                ChatTranscript(
                    state = ChatUiState(availability = ChatAvailability.Ready, items = items.toList()),
                    onLoadEarlier = {},
                    onRetry = {},
                    onJumpToLatest = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    /** A small answered card shared by locale and state assertions. */
    private fun answeredQuestion() = ChatItem.Question(
        id = 3,
        prompt = "Which approach should I take?",
        options = listOf(
            ChatItem.Question.Option("Keep the current API", "Preserve existing callers."),
            ChatItem.Question.Option("Replace the API", "Update every caller."),
        ),
        status = ChatQuestionStatus.Answered,
        selectedLabels = listOf("Keep the current API"),
    )
}
