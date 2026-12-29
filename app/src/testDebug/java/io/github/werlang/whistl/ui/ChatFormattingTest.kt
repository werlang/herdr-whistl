package io.github.werlang.whistl.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.github.werlang.whistl.core.chat.AntigravityTranscriptMapper
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolStatus
import io.github.werlang.whistl.core.chat.ClaudeTranscriptLine
import io.github.werlang.whistl.core.chat.ClaudeTranscriptMapper
import io.github.werlang.whistl.core.chat.CodexTranscriptMapper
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
        // The row is worded by its action: a Read call is "Leu 1 arquivo" in this Portuguese configuration.
        composeRule.onNodeWithText("Leu 1 arquivo").performClick()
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

    /**
     * Surrogate pairs (emoji) and CJK wide glyphs at the 8000-char clip boundary are handled identically across
     * Claude, Codex, and Antigravity mappers: never split a surrogate pair, never drop or duplicate a CJK glyph.
     */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun clippingAtSurrogateAndCjkBoundaryMatchesAcrossAllThreeMappers() {
        val splitEmoji = "a".repeat(7998) + "🚀" + "tail"
        val fitEmoji = "a".repeat(7997) + "🚀" + "tail"
        val fitCjk = "a".repeat(7998) + "日" + "tail"

        fun mapAll(payload: String): List<Pair<String, String>> {
            val claude = ClaudeTranscriptMapper().map(
                listOf(
                    ClaudeTranscriptLine(
                        0L,
                        """{"type":"assistant","message":{"id":"m-clip","content":[{"type":"text","text":"$payload"}]}}"""
                            .toByteArray(Charsets.UTF_8),
                    ),
                ),
            ).single() as ChatItem.Assistant
            val codex = CodexTranscriptMapper().map(
                listOf(
                    ClaudeTranscriptLine(
                        0L,
                        """{"type":"event_msg","payload":{"type":"item_completed","item":{"type":"AgentMessage","text":"$payload"}}}"""
                            .toByteArray(Charsets.UTF_8),
                    ),
                ),
            ).single() as ChatItem.Assistant
            val antigravity = AntigravityTranscriptMapper().map(
                listOf(
                    ClaudeTranscriptLine(
                        0L,
                        """{"type":"MODEL_RESPONSE","content":"$payload"}""".toByteArray(Charsets.UTF_8),
                    ),
                ),
            ).single() as ChatItem.Assistant
            return listOf("claude" to claude.text, "codex" to codex.text, "antigravity" to antigravity.text)
        }

        for ((mapper, text) in mapAll(splitEmoji)) {
            val body = text.removeSuffix("…")
            assertTrue("$mapper must end with ellipsis", text.endsWith("…"))
            assertEquals("$mapper must drop split surrogate pair cleanly", 7998, body.length)
            assertFalse("$mapper must never end on a lone high surrogate", body.last().isHighSurrogate())
        }
        for ((mapper, text) in mapAll(fitEmoji)) {
            assertEquals("$mapper must preserve intact emoji before ellipsis", 8000, text.length)
            assertTrue("$mapper must keep emoji intact", text.endsWith("🚀…"))
        }
        for ((mapper, text) in mapAll(fitCjk)) {
            assertEquals("$mapper must preserve CJK glyph once before ellipsis", 8000, text.length)
            assertTrue("$mapper must keep CJK glyph once", text.endsWith("a日…"))
        }
    }

    /** Thought and Tool rows expose Role.Button and localized content descriptions, and numbered markers fit at fs13. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi", fontScale = 1.3f)
    fun touchTargetsExposeButtonRoleAndNumberedMarkerDoesNotWrapAtLargeFont() {
        val items = listOf(
            ChatItem.Thought(1L, "Checking parser bounds."),
            // The reply between them keeps each on its own row instead of in a group.
            ChatItem.Assistant(3L, "10. Large font item stays readable"),
            ChatItem.Tool(2L, "t1", "Bash", "echo ok", "ok", ChatToolStatus.Done),
        )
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

        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeRule.onNodeWithText("Thought").assert(isButton)
        composeRule.onNodeWithContentDescription("Show thought").assertIsDisplayed()
        composeRule.onNodeWithText("Ran 1 command").assert(isButton)
        composeRule.onNodeWithContentDescription("Show output").assertIsDisplayed()

        val markerNode = composeRule.onNodeWithText("10. ")
        markerNode.assertIsDisplayed()
        val markerLayouts = mutableListOf<TextLayoutResult>()
        markerNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout ->
            assertTrue(getLayout(markerLayouts))
        }
        assertEquals("numbered list marker must stay on a single line at fs13", 1, markerLayouts.single().lineCount)
    }

    /**
     * Renders GFM tables (real-world estimate table + aligned columns), blockquotes, task lists,
     * strikethrough, horizontal rules, image cards, and markdown inside an expanded [ChatItem.Thought].
     */
    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun renderedFullMarkdownSupportsTablesQuotesTaskListsImagesAndThoughtMarkdown() {
        val assistantMarkdown = """
            **O que falta, e quanto tempo deve levar:**

            | Item | Estimativa | Alinhado |
            |:-----|:----------:|---------:|
            | Ferramentas: migrar `run` para `main` | 2-4 h | 100% |
            | Documentação e revisão | cerca de 1 h | 50% |

            > Citação com ~~riscado~~ e **negrito**.

            - [x] Tarefa concluída
            - [ ] Tarefa aberta

            ---

            ![Diagrama](/tmp/arch.png)
        """.trimIndent()
        val items = listOf(
            ChatItem.Thought(1L, "Pensamento com **negrito** e `código`."),
            ChatItem.Assistant(2L, assistantMarkdown),
        )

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

        // Table headers and cells render without raw pipe syntax.
        composeRule.onNodeWithText("O que falta, e quanto tempo deve levar:").assertIsDisplayed()
        composeRule.onNodeWithText("Item").assertIsDisplayed()
        composeRule.onNodeWithText("Estimativa").assertIsDisplayed()
        composeRule.onNodeWithText("Ferramentas: migrar run para main").assertIsDisplayed()
        composeRule.onNodeWithText("2-4 h").assertIsDisplayed()
        composeRule.onNodeWithText("| Item | Estimativa |").assertDoesNotExist()

        // Blockquote and task list render without raw `> `, `- [x]`, or `~~` markers.
        composeRule.onNodeWithText("Citação com riscado e negrito.").assertIsDisplayed()
        composeRule.onNodeWithText("Tarefa concluída").assertIsDisplayed()
        composeRule.onNodeWithText("Tarefa aberta").assertIsDisplayed()

        // Standalone image renders as localized card with alt and src.
        composeRule.onNodeWithText("Imagem").assertIsDisplayed()
        composeRule.onNodeWithText("Diagrama").assertIsDisplayed()
        composeRule.onNodeWithText("/tmp/arch.png").assertIsDisplayed()

        // Expand ThoughtRow and verify its markdown is parsed (no raw `**` or backticks).
        composeRule.onNodeWithText("Raciocínio").performClick()
        val thoughtNode = composeRule.onNodeWithText("Pensamento com negrito e código.")
        thoughtNode.assertIsDisplayed()
        val renderedThought = thoughtNode.fetchSemanticsNode().config[SemanticsProperties.Text]
            .joinToString("") { it.text }
        assertFalse("raw bold markers must not appear in Thought", "**" in renderedThought)
        assertFalse("raw backticks must not appear in Thought", "`" in renderedThought)
    }
}
