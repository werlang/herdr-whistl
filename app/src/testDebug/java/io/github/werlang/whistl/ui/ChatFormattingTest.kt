package io.github.werlang.whistl.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ClaudeTranscriptLine
import io.github.werlang.whistl.core.chat.ClaudeTranscriptMapper
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatTranscript
import io.github.werlang.whistl.ui.agent.ChatUiState
import io.github.werlang.whistl.ui.theme.WhistlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end Compose/Robolectric rendering checks for Chat markdown, fenced code blocks, unicode (emoji surrogate
 * pairs, CJK wide glyphs, pt-BR accents), and markdown inside a real Claude `tool_result` JSONL fixture.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatFormattingTest : ScreenHarness() {

    private fun loadFixtureItems(): List<ChatItem> {
        val stream = requireNotNull(javaClass.getResourceAsStream("/claude_tool_result_markdown.jsonl")) {
            "missing claude_tool_result_markdown.jsonl fixture"
        }
        val rawLines = stream.bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotBlank() }
        var offset = 0L
        val transcriptLines = rawLines.map { text ->
            val bytes = text.toByteArray(Charsets.UTF_8)
            val line = ClaudeTranscriptLine(offset, bytes)
            offset += bytes.size + 1
            line
        }
        return ClaudeTranscriptMapper().map(transcriptLines)
    }

    /**
     * Maps the real Claude JSONL fixture, renders it in [ChatTranscript], expands the `tool_result` row, and asserts
     * exact visible character counts and line counts for both the `tool_result` markdown code block and the assistant
     * fenced code block, plus absence of raw markdown markers on rendered assistant prose.
     */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun renderedToolResultAndAssistantCodeBlocksPreserveExactCharsLinesAndUnicode() {
        val items = loadFixtureItems()
        val toolItem = items.filterIsInstance<ChatItem.Tool>().single()
        val expectedToolOutput = toolItem.output
        val expectedAssistantCode =
            "    val line1 = \"espaços preservados 🚀 日本語 ação — sem cortar linha longa em telas estreitas\"\n\n    val line3 = 42"

        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                ChatTranscript(
                    state = ChatUiState(availability = ChatAvailability.Ready, items = items),
                    onLoadEarlier = {},
                    onRetry = {},
                    onJumpToLatest = {},
                )
            }
        }

        // Heading and inline markdown render without leaking raw `# `, `**`, `*`, `` ` ``, or `[label](url)` markers.
        composeRule.onNodeWithText("Resumo").assertIsDisplayed()
        composeRule.onNodeWithText("# Resumo").assertDoesNotExist()
        val proseNode = composeRule.onNodeWithText(
            "Veja negrito, itálico, código, Whistl e emoji 🚀 日本語 ação.",
        )
        proseNode.assertIsDisplayed()
        val renderedProse = proseNode.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
        assertFalse("raw bold syntax must not appear", "**" in renderedProse)
        assertFalse("raw link syntax must not appear", "](https://" in renderedProse)
        assertTrue("emoji surrogate pair preserved", "🚀" in renderedProse)
        assertTrue("CJK wide glyphs preserved once", "日本語" in renderedProse)
        assertTrue("pt-BR accents preserved", "ação" in renderedProse)

        // Language header and assistant fenced code block: exact character count and exact line count (no wrapping/truncation).
        composeRule.onNodeWithText("kotlin").assertIsDisplayed()
        val codeNode = composeRule.onNodeWithText(expectedAssistantCode)
        codeNode.assertIsDisplayed()
        val renderedCode = codeNode.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
        assertEquals("assistant code char count must match source", expectedAssistantCode.length, renderedCode.length)
        assertEquals("assistant code text must match source verbatim", expectedAssistantCode, renderedCode)

        val codeLayouts = mutableListOf<TextLayoutResult>()
        codeNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout ->
            assertTrue(getLayout(codeLayouts))
        }
        assertEquals(
            "assistant code block line count must match source lines (no forced wrapping or truncation)",
            expectedAssistantCode.count { it == '\n' } + 1,
            codeLayouts.single().lineCount,
        )

        // Expand the tool_result row and verify zero characters or lines are lost in the markdown code block inside it.
        composeRule.onNodeWithText("Read").performClick()
        val toolOutputNode = composeRule.onNodeWithText(expectedToolOutput)
        toolOutputNode.assertIsDisplayed()
        val renderedToolOutput = toolOutputNode.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
        assertEquals("tool_result char count must match source", expectedToolOutput.length, renderedToolOutput.length)
        assertEquals("tool_result text must match source verbatim", expectedToolOutput, renderedToolOutput)

        val toolLayouts = mutableListOf<TextLayoutResult>()
        toolOutputNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout ->
            assertTrue(getLayout(toolLayouts))
        }
        assertEquals(
            "tool_result line count must match source lines",
            expectedToolOutput.count { it == '\n' } + 1,
            toolLayouts.single().lineCount,
        )
    }

    /** Surrogate pairs (emoji) at the mapper's clip boundary are never split into a lone high surrogate. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun clippingAtSurrogateBoundaryNeverSplitsEmoji() {
        // 7998 'a' chars + 2-char surrogate pair "🚀" + "tail" -> max 8000 cuts right inside "🚀" without the guard.
        val payload = "a".repeat(7998) + "🚀" + "tail"
        val line = ClaudeTranscriptLine(
            0L,
            """{"type":"assistant","message":{"id":"m-clip","content":[{"type":"text","text":"$payload"}]}}"""
                .toByteArray(Charsets.UTF_8),
        )
        val item = ClaudeTranscriptMapper().map(listOf(line)).single() as ChatItem.Assistant
        val withoutEllipsis = item.text.removeSuffix("…")
        assertFalse(
            "clipped text must never end on a lone high surrogate",
            withoutEllipsis.last().isHighSurrogate(),
        )
        assertTrue(item.text.endsWith("…"))
    }
}
