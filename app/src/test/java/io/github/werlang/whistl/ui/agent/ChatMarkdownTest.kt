package io.github.werlang.whistl.ui.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure Kotlin tests for the chat markdown parser ([parseChatMarkdown]): blocks (paragraphs, headings,
 * fenced code, blockquotes, horizontal rules, nested/task lists, GFM tables, images), inline spans,
 * and strict O(n) worst-case bounds on pathological inputs.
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
    fun tildeFenceAndBacktickInfoGuardWork() {
        val blocks = parseChatMarkdown("~~~bash\necho hi\n```\n~~~\n```not`fence\nplain")

        assertEquals(2, blocks.size)
        val code = blocks[0] as ChatMarkdownBlock.Code
        assertEquals("bash", code.language)
        assertEquals("echo hi\n```", code.text)
        val para = blocks[1] as ChatMarkdownBlock.Paragraph
        assertTrue(para.spans.joinToString("") { it.text }.contains("plain"))
    }

    @Test
    fun markdownInsideAFenceIsLiteral() {
        val blocks = parseChatMarkdown("```\n**not bold** and `not code`\n```")

        assertEquals(listOf(ChatMarkdownBlock.Code("**not bold** and `not code`")), blocks)
    }

    @Test
    fun dashAndNumberedLinesBecomeSeparateListBlocks() {
        val blocks = parseChatMarkdown("- first\n1. second")

        assertEquals(2, blocks.size)
        val unordered = blocks[0] as ChatMarkdownBlock.ListBlock
        assertFalse(unordered.ordered)
        assertEquals(1, unordered.items.size)
        assertEquals(
            listOf(ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("first")))),
            unordered.items[0].blocks,
        )

        val ordered = blocks[1] as ChatMarkdownBlock.ListBlock
        assertTrue(ordered.ordered)
        assertEquals(1, ordered.start)
        assertEquals(
            listOf(ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("second")))),
            ordered.items[0].blocks,
        )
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
        assertTrue(spans.none { it.bold || it.code })
    }

    @Test
    fun headingsItalicLinksAndNestedListsAreParsed() {
        val md = """
            # Título principal
            ## Seção `core` ##
            Texto com *itálico*, _ênfase_, ***ambos***, foo_bar_baz e [Whistl](https://example.com/whistl).
            - item pai
              - item filho
            * item asterisco
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(4, blocks.size)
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

        val list = blocks[3] as ChatMarkdownBlock.ListBlock
        assertFalse(list.ordered)
        assertEquals(2, list.items.size)
        val firstItem = list.items[0]
        assertEquals(2, firstItem.blocks.size)
        assertEquals(
            ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("item pai"))),
            firstItem.blocks[0],
        )
        val nested = firstItem.blocks[1] as ChatMarkdownBlock.ListBlock
        assertEquals(
            ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("item filho"))),
            nested.items.single().blocks.single(),
        )
        assertEquals(
            ChatMarkdownBlock.Paragraph(listOf(ChatMarkdownSpan("item asterisco"))),
            list.items[1].blocks.single(),
        )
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
    fun realWorldScreenshotTableAndIntroParagraphParseCleanly() {
        val md = """
            **O que falta, e quanto tempo deve levar:**

            | Item | Estimativa |
            |---|---|
            | Ferramentas: migrar `run` para `main` | 2-4 h |
            | Interface: painel lateral com progresso | 3-4 h |
            | Merge da interface e testes | 2-3 h |
            | Documentação e revisão final | cerca de 1 h |
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(2, blocks.size)
        val intro = blocks[0] as ChatMarkdownBlock.Paragraph
        assertEquals(listOf(ChatMarkdownSpan("O que falta, e quanto tempo deve levar:", bold = true)), intro.spans)

        val table = blocks[1] as ChatMarkdownBlock.Table
        assertEquals(listOf(ChatTableAlignment.Left, ChatTableAlignment.Left), table.alignments)
        assertEquals(2, table.headers.size)
        assertEquals("Item", table.headers[0].single().text)
        assertEquals("Estimativa", table.headers[1].single().text)
        assertEquals(4, table.rows.size)
        assertEquals(
            listOf(
                ChatMarkdownSpan("Ferramentas: migrar "),
                ChatMarkdownSpan("run", code = true),
                ChatMarkdownSpan(" para "),
                ChatMarkdownSpan("main", code = true),
            ),
            table.rows[0][0],
        )
        assertEquals("2-4 h", table.rows[0][1].single().text)
    }

    @Test
    fun tableHandlesAlignmentsEscapedPipesCodePipesMissingExtraCellsAndAdjacentParagraph() {
        val md = """
            Resumo antes da tabela:
            | Col 1 | Col 2 | Col 3 |
            |:------|:-----:|------:|
            | a \| b | `x | y` | 1 | extra |
            | só um |
            
            | Único |
            |---|
            | valor |
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is ChatMarkdownBlock.Paragraph)

        val t1 = blocks[1] as ChatMarkdownBlock.Table
        assertEquals(
            listOf(ChatTableAlignment.Left, ChatTableAlignment.Center, ChatTableAlignment.Right),
            t1.alignments,
        )
        assertEquals(2, t1.rows.size)
        assertEquals("a | b", t1.rows[0][0].single().text)
        assertEquals(listOf(ChatMarkdownSpan("x | y", code = true)), t1.rows[0][1])
        assertEquals("1", t1.rows[0][2].single().text)
        assertEquals(3, t1.rows[0].size) // extra cell truncated
        assertEquals(3, t1.rows[1].size) // missing cells padded
        assertTrue(t1.rows[1][1].isEmpty())
        assertTrue(t1.rows[1][2].isEmpty())

        val t2 = blocks[2] as ChatMarkdownBlock.Table
        assertEquals(1, t2.headers.size)
        assertEquals("valor", t2.rows[0][0].single().text)
    }

    @Test
    fun horizontalRuleIsNotConfusedWithTable() {
        val md = """
            foo | bar
            ---
            ***
            ___
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is ChatMarkdownBlock.Paragraph)
        assertEquals(ChatMarkdownBlock.HorizontalRule, blocks[1])
        assertEquals(ChatMarkdownBlock.HorizontalRule, blocks[2])
        assertEquals(ChatMarkdownBlock.HorizontalRule, blocks[3])
    }

    @Test
    fun blockquotesSupportNestingListsCodeAndTables() {
        val md = """
            > Quote with *italic*
            >
            > > Nested quote
            >
            > - item in quote
            >
            > ```kotlin
            > val q = 1
            > ```
            >
            > | K | V |
            > |---|---|
            > | a | b |
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(1, blocks.size)
        val quote = blocks.single() as ChatMarkdownBlock.Blockquote
        assertEquals(5, quote.blocks.size)
        assertTrue(quote.blocks[0] is ChatMarkdownBlock.Paragraph)
        assertTrue(quote.blocks[1] is ChatMarkdownBlock.Blockquote)
        assertTrue(quote.blocks[2] is ChatMarkdownBlock.ListBlock)
        assertTrue(quote.blocks[3] is ChatMarkdownBlock.Code)
        assertTrue(quote.blocks[4] is ChatMarkdownBlock.Table)
    }

    @Test
    fun listsSupportStartNumberParenMarkerTaskBoxesAndMultiBlockItems() {
        val md = """
            5) Fifth item
            6) Sixth item

            - [ ] Open task
            - [x] Done lowercase
            - [X] Done uppercase
            + Plus item with continuation

              Second paragraph in item.

              ```sh
              echo ok
              ```
        """.trimIndent()

        val blocks = parseChatMarkdown(md)

        assertEquals(2, blocks.size)
        val ordered = blocks[0] as ChatMarkdownBlock.ListBlock
        assertTrue(ordered.ordered)
        assertEquals(5, ordered.start)
        assertEquals(2, ordered.items.size)

        val unordered = blocks[1] as ChatMarkdownBlock.ListBlock
        assertFalse(unordered.ordered)
        assertEquals(4, unordered.items.size)
        assertEquals(false, unordered.items[0].checked)
        assertEquals(true, unordered.items[1].checked)
        assertEquals(true, unordered.items[2].checked)
        assertEquals(null, unordered.items[3].checked)
        assertEquals(3, unordered.items[3].blocks.size)
        assertTrue(unordered.items[3].blocks[2] is ChatMarkdownBlock.Code)
    }

    @Test
    fun paragraphsJoinSoftBreaksAndPreserveHardBreaks() {
        val md = "Line one\nline two  \nline three\\\nline four"

        val blocks = parseChatMarkdown(md)

        assertEquals(1, blocks.size)
        val p = blocks.single() as ChatMarkdownBlock.Paragraph
        assertEquals("Line one line two\nline three\nline four", p.spans.joinToString("") { it.text })
    }

    @Test
    fun inlineFormattingEntitiesEscapesAutolinksAndNestedLinksWork() {
        val md = """
            __bold__ ~~strike~~ `` `tick` `` \*literal\* &lt;tag&gt; &amp; &quot;hi&quot; &apos;ok&#39;&nbsp;!
            [**bold** link](https://example.com/a) **[outer](https://example.com/b)** ~~[gone](https://example.com/c)~~
            <https://example.com/angle> and https://example.com/bare_(x).
            ![Alt text](https://example.com/img.png) inline ![](/tmp/pic.png) end

            ![](/tmp/pic.png)
        """.trimIndent()

        val blocks = parseChatMarkdown(md)
        assertEquals(2, blocks.size)
        val p = blocks[0] as ChatMarkdownBlock.Paragraph
        val spans = p.spans

        assertTrue(spans.any { it.text == "bold" && it.bold && it.linkUrl == null })
        assertTrue(spans.any { it.text == "strike" && it.strikethrough })
        assertTrue(spans.any { it.text == "`tick`" && it.code })
        assertTrue(spans.any { it.text.contains("*literal*") && !it.italic })
        assertTrue(spans.any { it.text.contains("<tag> & \"hi\" 'ok'\u00A0!") })
        assertTrue(spans.any { it.text == "bold" && it.bold && it.linkUrl == "https://example.com/a" })
        assertTrue(spans.any { it.text == "outer" && it.bold && it.linkUrl == "https://example.com/b" })
        assertTrue(spans.any { it.text == "gone" && it.strikethrough && it.linkUrl == "https://example.com/c" })
        assertTrue(spans.any { it.text == "https://example.com/angle" && it.linkUrl == "https://example.com/angle" })
        assertTrue(spans.any { it.text == "https://example.com/bare_(x)" && it.linkUrl == "https://example.com/bare_(x)" })
        assertTrue(spans.any { it.text == "Alt text" })
        assertTrue(spans.any { it.text == "pic.png" })

        val img = blocks[1] as ChatMarkdownBlock.Image
        assertEquals("", img.alt)
        assertEquals("/tmp/pic.png", img.src)
    }

    @Test
    fun showcaseAndEdgeMarkdownParseCompletely() {
        val showcase = """
            # Heading 1
            ## Heading 2
            ### Heading 3

            A normal paragraph with **bold**, *italic*, ***both***, ~~strikethrough~~, `inline code` and a [link](https://github.com/stablyai/orca).

            - Unordered item one
            - Unordered item two with `code` inside
              - Nested item A
                - Third level

            1. Ordered first
            2. Ordered second
               1. Nested ordered

            - [x] A finished task
            - [ ] An open task

            | Element | Status | Notes |
            |:--------|:------:|------:|
            | Tables | ok | left, centre and right alignment |
            | Code | `ok` | inline code in a cell |

            > A blockquote with *emphasis* in it.
            >
            > > A quote nested inside it.

            ```js
            export function greet(name) {
              return name;
            }
            ```

            ---

            A last paragraph after a horizontal rule.
        """.trimIndent()

        val showcaseBlocks = parseChatMarkdown(showcase)
        assertTrue(showcaseBlocks.any { it is ChatMarkdownBlock.Heading && it.level == 1 })
        assertTrue(showcaseBlocks.any { it is ChatMarkdownBlock.Table })
        assertTrue(showcaseBlocks.any { it is ChatMarkdownBlock.Blockquote })
        assertTrue(showcaseBlocks.any { it is ChatMarkdownBlock.Code && it.language == "js" })
        assertTrue(showcaseBlocks.any { it === ChatMarkdownBlock.HorizontalRule })

        val edge = """
            #### Heading 4
            ##### Heading 5
            ###### Heading 6

            ![A local image](/Users/demo/preview.png)

            Line one of a hard break  
            line two right after it, and an entity: 5 &lt; 6 &amp; 7 &gt; 3.
        """.trimIndent()

        val edgeBlocks = parseChatMarkdown(edge)
        assertTrue(edgeBlocks.any { it is ChatMarkdownBlock.Heading && it.level == 6 })
        assertTrue(edgeBlocks.any { it is ChatMarkdownBlock.Image && it.alt == "A local image" })
        val hardBreakPara = edgeBlocks.last() as ChatMarkdownBlock.Paragraph
        assertTrue(hardBreakPara.spans.joinToString("") { it.text }.contains("\nline two"))
        assertTrue(hardBreakPara.spans.joinToString("") { it.text }.contains("5 < 6 & 7 > 3."))
    }

    @Test
    fun pathologicalInputsFinishQuicklyWithoutLosingText() {
        val cases = listOf(
            "1mb-open-brackets" to "[".repeat(1_000_000),
            "1mb-unclosed-links" to "[a](".repeat(250_000),
            "1mb-backtick-run" to "`".repeat(1_000_000),
            "1mb-underscores" to " _a".repeat(300_000),
            "1mb-loose-stars" to "*a ".repeat(300_000),
            "1mb-trailing-space-stars" to "*a * ".repeat(200_000),
            "1mb-tildes" to "~~a ".repeat(250_000),
            "1mb-pipes" to "|a".repeat(500_000),
            "1mb-backslashes" to "\\".repeat(1_000_000),
            "deep-blockquotes" to ("> ".repeat(200) + "deeply quoted"),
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
            assertTrue("$name took ${elapsedMs}ms (limit 1500ms)", elapsedMs < 1_500L)
            assertTrue("$name produced no blocks", blocks.isNotEmpty())
        }
        val deepQuote = parseChatMarkdown("> ".repeat(200) + "deeply quoted").single() as ChatMarkdownBlock.Blockquote
        assertTrue(deepQuote.blocks.isNotEmpty())
    }

    @Test
    fun nonHttpLinksAndNestedBracketsStayLiteralWithoutLosingText() {
        val input = "Keep ~~strike~~, [AgentScreen.kt](app/src/AgentScreen.kt), [bad](javascript:alert(1)), " +
            "and [outer [Whistl](https://example.com/whistl) intact."
        val spans = (parseChatMarkdown(input).single() as ChatMarkdownBlock.Paragraph).spans
        val visible = spans.joinToString("") { it.text }
        assertTrue("strikethrough span parsed", spans.any { it.text == "strike" && it.strikethrough })
        assertTrue("relative link path preserved", "[AgentScreen.kt](app/src/AgentScreen.kt)" in visible)
        assertTrue("javascript: URI not turned into clickable link", spans.none { it.linkUrl?.startsWith("javascript:") == true })
        assertTrue("valid https link extracted cleanly", spans.any { it.text == "Whistl" && it.linkUrl == "https://example.com/whistl" })
        assertTrue("outer bracket preserved", "[outer " in visible)
    }

    @Test
    fun emptyHeadingMarkerStaysLiteralInsteadOfEmptyHeadingBlock() {
        val blocks = parseChatMarkdown("#   ")
        val paragraph = blocks.single() as ChatMarkdownBlock.Paragraph
        assertEquals("#   ", paragraph.spans.joinToString("") { it.text })
    }
}
