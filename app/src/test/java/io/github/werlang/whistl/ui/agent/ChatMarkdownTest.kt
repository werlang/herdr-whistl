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
}
