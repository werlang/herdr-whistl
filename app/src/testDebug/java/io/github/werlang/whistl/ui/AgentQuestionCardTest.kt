package io.github.werlang.whistl.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.TextFieldValue
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatQuestionStatus
import io.github.werlang.whistl.data.FontSize
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.ShortcutBar
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.ui.agent.AgentContent
import io.github.werlang.whistl.ui.agent.AgentStatusLabel
import io.github.werlang.whistl.ui.agent.AgentUiState
import io.github.werlang.whistl.ui.agent.AgentViewMode
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatTranscript
import io.github.werlang.whistl.ui.agent.ChatUiState
import io.github.werlang.whistl.ui.agent.QUESTION_CANCEL_KEYS
import io.github.werlang.whistl.ui.agent.questionOptionKeys
import io.github.werlang.whistl.ui.theme.WhistlTheme
import org.junit.Assert.assertEquals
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

    /** Tapping the second option sends `down, enter` once, switches to Answering, and blocks repeated taps. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun tappingSecondOptionSendsDownEnterOnceAndDisablesCard() {
        val sent = mutableListOf<List<String>>()
        val question = runningQuestion()
        showRows(
            question,
            canAnswerQuestions = true,
            onAnswerQuestion = { _, index -> sent += questionOptionKeys(index) },
            onCancelQuestion = { sent += QUESTION_CANCEL_KEYS },
        )

        composeRule.onNodeWithText("Replace the API").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf("down", "enter")), sent)
        composeRule.onNodeWithText("Answering…").assertIsDisplayed()
        composeRule.onNodeWithText("Replace the API").assertIsNotEnabled()
        composeRule.onNodeWithText("Cancel").assertIsNotEnabled()

        composeRule.onNodeWithText("Replace the API").performClick()
        composeRule.onNodeWithText("Keep the current API").performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertEquals("repeated taps must not send again", 1, sent.size)
    }

    /** Tapping Cancel sends `esc` once and disables the card in Brazilian Portuguese. */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun tappingCancelSendsEscOnceAndDisablesCard() {
        val sent = mutableListOf<List<String>>()
        showRows(
            runningQuestion(),
            canAnswerQuestions = true,
            onAnswerQuestion = { _, index -> sent += questionOptionKeys(index) },
            onCancelQuestion = { sent += QUESTION_CANCEL_KEYS },
        )

        composeRule.onNodeWithText("Cancelar").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf("esc")), sent)
        composeRule.onNodeWithText("Respondendo…").assertIsDisplayed()
        composeRule.onNodeWithText("Cancelar").assertIsNotEnabled()

        composeRule.onNodeWithText("Cancelar").performClick()
        composeRule.waitForIdle()
        assertEquals(1, sent.size)
    }

    /** A running question followed by a User item is no longer pending and does not accept taps. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun questionFollowedByUserMessageDoesNotAcceptTap() {
        val sent = mutableListOf<List<String>>()
        showRows(
            runningQuestion(),
            ChatItem.User(id = 4, text = "Keep the current API"),
            canAnswerQuestions = true,
            onAnswerQuestion = { _, index -> sent += questionOptionKeys(index) },
            onCancelQuestion = { sent += QUESTION_CANCEL_KEYS },
        )

        composeRule.onNodeWithText("Replace the API").assertIsDisplayed().assertHasNoClickAction()
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        assertTrue(sent.isEmpty())
    }

    /** When two running questions exist, only the last one accepts taps. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun earlierRunningQuestionDoesNotAcceptTap() {
        val sent = mutableListOf<Pair<Long, List<String>>>()
        val older = runningQuestion(id = 10, first = "Old A", second = "Old B")
        val latest = runningQuestion(id = 11, first = "New A", second = "New B")
        showRows(
            older,
            latest,
            canAnswerQuestions = true,
            onAnswerQuestion = { id, index -> sent += id to questionOptionKeys(index) },
        )

        composeRule.onNodeWithText("Old B").assertIsDisplayed().assertHasNoClickAction()
        composeRule.onNodeWithText("New B").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(11L to listOf("down", "enter")), sent)
    }

    /** When disconnected/offline (`canAnswerQuestions = false`), a running question stays read-only. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun disconnectedTerminalKeepsRunningQuestionReadOnly() {
        showRows(runningQuestion(), canAnswerQuestions = false)

        composeRule.onNodeWithText("Replace the API").assertIsDisplayed().assertHasNoClickAction()
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
    }

    /** Clickable question options expose a localized Compose content description in English. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun clickableOptionExposesContentDescriptionInEnglish() {
        showRows(runningQuestion(), canAnswerQuestions = true)

        composeRule.onNodeWithContentDescription("Answer: Replace the API")
            .assertIsDisplayed()
            .assertHasClickAction()
    }

    /** Clickable question options expose a localized Compose content description in Brazilian Portuguese. */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun clickableOptionExposesContentDescriptionInPortuguese() {
        showRows(runningQuestion(), canAnswerQuestions = true)

        composeRule.onNodeWithContentDescription("Responder: Replace the API")
            .assertIsDisplayed()
            .assertHasClickAction()
    }

    /** Switching terminals with a question card on screen resets local answering state so it never leaks to another agent. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun switchingTerminalsResetsLocalAnsweringState() {
        val sent = mutableListOf<Pair<String, Int>>()
        var current by mutableStateOf(agentState(address = "t-first", question = runningQuestion(id = 3)))
        composeRule.setContent {
            WhistlTheme {
                AgentContent(
                    state = current,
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
                    onAnswerQuestion = { _, index -> sent += current.address to index },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Replace the API").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("t-first" to 1), sent)
        composeRule.onNodeWithText("Answering…").assertIsDisplayed()

        current = agentState(address = "t-second", question = runningQuestion(id = 3))
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Waiting for an answer").assertIsDisplayed()
        composeRule.onNodeWithText("Keep the current API").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("t-first" to 1, "t-second" to 0), sent)
    }

    /** Minimal AgentUiState in Chat mode with one running question for terminal-switch coverage. */
    private fun agentState(address: String, question: ChatItem.Question): AgentUiState = AgentUiState(
        name = "claude",
        address = address,
        machineId = "m1",
        machineName = "m1",
        user = "demo",
        spaceName = "api",
        statusLabel = AgentStatusLabel.NeedsYou,
        status = AgentStatus.Blocked,
        live = true,
        frame = TerminalFrame.empty(cols = 80, rows = 24),
        reach = TerminalReach.Connected,
        canReconnect = false,
        input = TextFieldValue(""),
        ctrlArmed = false,
        keyBar = ShortcutBar.DEFAULT,
        lastKey = null,
        notice = null,
        canType = true,
        canSend = false,
        blockedAgent = true,
        menuOpen = false,
        confirmingClose = false,
        closed = false,
        pinned = false,
        fontSize = FontSize.Medium,
        mode = AgentViewMode.Chat,
        chat = ChatUiState(availability = ChatAvailability.Ready, items = listOf(question)),
        chatEnabled = true,
    )

    /** Renders the production chat surface with an injected transcript using the shared Robolectric screen harness. */
    private fun showRows(
        vararg items: ChatItem,
        canAnswerQuestions: Boolean = false,
        onAnswerQuestion: (Long, Int) -> Unit = { _, _ -> },
        onCancelQuestion: (Long) -> Unit = {},
    ) {
        composeRule.setContent {
            WhistlTheme {
                ChatTranscript(
                    state = ChatUiState(availability = ChatAvailability.Ready, items = items.toList()),
                    onLoadEarlier = {},
                    onRetry = {},
                    onJumpToLatest = {},
                    canAnswerQuestions = canAnswerQuestions,
                    onAnswerQuestion = onAnswerQuestion,
                    onCancelQuestion = onCancelQuestion,
                )
            }
        }
        composeRule.waitForIdle()
    }

    /** A running question card with two options for tap-to-answer tests. */
    private fun runningQuestion(
        id: Long = 3,
        first: String = "Keep the current API",
        second: String = "Replace the API",
    ) = ChatItem.Question(
        id = id,
        prompt = "Which approach should I take?",
        options = listOf(
            ChatItem.Question.Option(first, "Preserve existing callers."),
            ChatItem.Question.Option(second, "Update every caller."),
        ),
        status = ChatQuestionStatus.Running,
    )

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
