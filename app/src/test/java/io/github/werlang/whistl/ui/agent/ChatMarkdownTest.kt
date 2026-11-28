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
}
