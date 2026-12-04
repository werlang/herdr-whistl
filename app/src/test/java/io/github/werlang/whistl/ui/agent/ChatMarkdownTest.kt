package io.github.werlang.whistl.ui.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The light markdown parser the chat uses for assistant text (V13): bold, inline code, fenced code blocks and list lines.
 * It is pure Kotlin, so no Compose or Android runtime is involved.
 */
class ChatMarkdownTest {

    @Test
    fun boldAndInlineCodeBecomeSpans() {
        val blocks = parseChatMarkdown("The **parser** rejects `empty` input.")

        assertEquals(1, blocks.size)
        val paragraph = blocks.single() as ChatMarkdownBlock.Paragraph
        assertEquals(
            listOf(
                ChatMarkdownSpan("The "),
                ChatMarkdownSpan("parser", bold = true),
                ChatMarkdownSpan(" rejects "),
                ChatMarkdownSpan("empty", code = true),
                ChatMarkdownSpan(" input."),
            ),
            paragraph.spans,
        )
    }

    @Test
    fun aFencedBlockIsKeptAsCodeWithoutItsFences() {
        val blocks = parseChatMarkdown("Before\n```\nval x = 1\nprintln(x)\n```\nAfter")

        assertEquals(
            listOf(
                ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("Before"))),
                ChatMarkdownBlock.Code("val x = 1\nprintln(x)"),
                ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("After"))),
            ),
            blocks,
        )
    }

    @Test
    fun markdownInsideAFenceIsLiteral() {
        val blocks = parseChatMarkdown("```\n**not bold** and `not code`\n```")

        assertEquals(listOf(ChatMarkdownBlock.Code("**not bold** and `not code`")), blocks)
    }

    @Test
    fun dashAndNumberedLinesAreListItemsWithTheirMarker() {
        val blocks = parseChatMarkdown("- first\n1. second")

        val first = blocks[0] as ChatMarkdownBlock.Paragraph
        assertEquals("- ", first.listMarker)
        assertEquals(listOf(ChatMarkdownSpan("first")), first.spans)
        val second = blocks[1] as ChatMarkdownBlock.Paragraph
        assertEquals("1. ", second.listMarker)
        assertEquals(listOf(ChatMarkdownSpan("second")), second.spans)
    }

    @Test
    fun anUnclosedFenceStillRendersItsText() {
        val blocks = parseChatMarkdown("```\nval y = 2")

        assertEquals(listOf(ChatMarkdownBlock.Code("val y = 2")), blocks)
    }

    @Test
    fun anUnclosedInlineMarkerStaysLiteral() {
        val blocks = parseChatMarkdown("2 ** 8 is 256 and `half")

        val spans = (blocks.single() as ChatMarkdownBlock.Paragraph).spans
        assertEquals("2 ** 8 is 256 and `half", spans.joinToString("") { it.text })
        assertEquals(listOf(false), spans.map { it.bold && it.code })
    }

    @Test
    fun headingsItalicLinksAndNestedListsAreParsed() {
        val md = """
            # Título principal
            ## Seção `core`
            Texto com *itálico*, _ênfase_, ***ambos***, foo_bar_baz e [Whistl](https://example.com/whistl).
            - item pai
              - item filho
            * item asterisco
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(6, blocks.size)
        val h1 = blocks[0] as ChatMarkdownBlock.Heading
        assertEquals(1, h1.level)
        assertEquals(listOf(ChatMarkdownSpan("Título principal")), h1.spans)

        val h2 = blocks[1] as ChatMarkdownBlock.Heading
        assertEquals(2, h2.level)
        assertEquals(
            listOf(ChatMarkdownSpan("Seção "), ChatMarkdownSpan("core", code = true)),
            h2.spans,
        )

        val p = blocks[2] as ChatMarkdownBlock.Paragraph
        assertEquals(
            listOf(
                ChatMarkdownSpan("Texto com "),
                ChatMarkdownSpan("itálico", italic = true),
                ChatMarkdownSpan(", "),
                ChatMarkdownSpan("ênfase", italic = true),
                ChatMarkdownSpan(", "),
                ChatMarkdownSpan("ambos", bold = true, italic = true),
                ChatMarkdownSpan(", foo_bar_baz e "),
                ChatMarkdownSpan("Whistl", linkUrl = "https://example.com/whistl"),
                ChatMarkdownSpan("."),
            ),
            p.spans,
        )

        val parent = blocks[3] as ChatMarkdownBlock.Paragraph
        assertEquals("- ", parent.listMarker)
        assertEquals(0, parent.indentLevel)

        val child = blocks[4] as ChatMarkdownBlock.Paragraph
        assertEquals("- ", child.listMarker)
        assertEquals(1, child.indentLevel)

        val star = blocks[5] as ChatMarkdownBlock.Paragraph
        assertEquals("- ", star.listMarker)
        assertEquals(0, star.indentLevel)
    }

    @Test
    fun fencedCodePreservesLanguageIndentationBlankLinesAndNestedThreeTickFence() {
        val md = "````markdown\n  leading spaces\n\n```kotlin\nval emoji = \"🚀 日本語 ação\"\n```\n````"

        val blocks = parseChatMarkdown(md)

        assertEquals(1, blocks.size)
        val code = blocks.single() as ChatMarkdownBlock.Code
        assertEquals("markdown", code.language)
        assertEquals(
            "  leading spaces\n\n```kotlin\nval emoji = \"🚀 日本語 ação\"\n```",
            code.text,
        )
    }

    @Test
    fun pathologicalInputsFinishQuicklyWithoutLosingText() {
        val cases = listOf(
            "1mb-open-brackets" to "[".repeat(1_000_000),
            "1mb-unclosed-links" to "[a](".repeat(250_000),
            "1mb-backtick-run" to "`".repeat(1_000_000),
            "1mb-underscores" to " _a".repeat(300_000),
            "1mb-loose-stars" to "*a ".repeat(300_000),
            "deep-list-nesting" to ("  ".repeat(500) + "- deeply nested item"),
            "unclosed-fence" to ("```kotlin\n" + "val x = 1\n".repeat(1_000)),
            "3000-line-transcript" to (1..3_000).joinToString("\n") { i -> // i18n-ok: test input separator
                when (i % 4) {
                    0 -> "## Section $i with `code_$i` and **bold**"
                    1 -> "- item $i with *italic* and [link](https://example.com/$i)"
                    2 -> "  - nested $i with foo_bar_baz and ~~strike~~"
                    else -> "plain line $i with [unclosed and `unclosed"
                }
            },
        )
        for ((name, input) in cases) {
            val startedNs = System.nanoTime()
            val blocks = parseChatMarkdown(input)
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            org.junit.Assert.assertTrue("$name took ${elapsedMs}ms (limit 1500ms)", elapsedMs < 1_500L)
            org.junit.Assert.assertTrue("$name produced no blocks", blocks.isNotEmpty())
        }
        val nested = parseChatMarkdown("  ".repeat(500) + "- deeply nested item").single() as ChatMarkdownBlock.Paragraph
        assertEquals(4, nested.indentLevel)
        assertEquals("deeply nested item", nested.spans.joinToString("") { it.text })
    }

    @Test
    fun unsupportedSyntaxAndNonHttpLinksStayLiteralWithoutLosingText() {
        val input = "Keep ~~strike~~, [AgentScreen.kt](app/src/AgentScreen.kt), [bad](javascript:alert(1)), " +
            "and [outer [Whistl](https://example.com/whistl) intact."
        val spans = (parseChatMarkdown(input).single() as ChatMarkdownBlock.Paragraph).spans
        val visible = spans.joinToString("") { it.text }
        org.junit.Assert.assertTrue("unsupported ~~strike~~ preserved", "~~strike~~" in visible)
        org.junit.Assert.assertTrue("relative link path preserved", "[AgentScreen.kt](app/src/AgentScreen.kt)" in visible)
        org.junit.Assert.assertTrue("javascript: URI not turned into clickable link", spans.none { it.linkUrl?.startsWith("javascript:") == true })
        org.junit.Assert.assertTrue("valid https link extracted cleanly", spans.any { it.text == "Whistl" && it.linkUrl == "https://example.com/whistl" })
        org.junit.Assert.assertTrue("outer bracket preserved", "[outer " in visible)
    }

    @Test
    fun emptyHeadingMarkerStaysLiteralInsteadOfEmptyHeadingBlock() {
        val blocks = parseChatMarkdown("#   ")
        val paragraph = blocks.single() as ChatMarkdownBlock.Paragraph
        assertEquals("#   ", paragraph.spans.joinToString("") { it.text })
    }
}
