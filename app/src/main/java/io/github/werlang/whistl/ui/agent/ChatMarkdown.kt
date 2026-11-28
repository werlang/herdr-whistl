package io.github.werlang.whistl.ui.agent

/**
 * One block of the light markdown subset the chat renders for an assistant's text (V13). The parser is pure Kotlin so a
 * JVM test can check it without Compose; the screen turns the spans into an `AnnotatedString`.
 */
sealed interface ChatMarkdownBlock {
    /**
     * One line of running text.
     *
     * @property spans the inline runs, in order.
     * @property listMarker the `- ` or `1. ` marker when the line is a list item, else `null`.
     */
    data class Paragraph(val spans: List<ChatMarkdownSpan>, val listMarker: String? = null) : ChatMarkdownBlock

    /**
     * A fenced code block, without its ``` fences.
     *
     * @property text the block's lines, joined with newlines.
     */
    data class Code(val text: String) : ChatMarkdownBlock
}

/**
 * One inline run of a [ChatMarkdownBlock.Paragraph].
 *
 * @property text the run's text.
 * @property bold whether it was written as `**bold**`.
 * @property code whether it was written as `` `code` ``.
 */
data class ChatMarkdownSpan(val text: String, val bold: Boolean = false, val code: Boolean = false)

/** The ordered-list marker the parser recognises: one to three digits and a full stop. */
private val ORDERED_MARKER: Regex = Regex("^(\\d{1,3}\\.)\\s+")

/**
 * Parses the assistant's text into paragraphs, list items and fenced code blocks. `**bold**` and inline `` `code` `` are
 * understood inside a paragraph; a fence line starts or ends a code block; `- ` and `1. ` lines become list items. The
 * parser never throws and an unterminated fence still renders its collected text.
 *
 * @param text the assistant's plain text.
 * @return the blocks, in order. Blank lines outside a fence are dropped.
 */
fun parseChatMarkdown(text: String): List<ChatMarkdownBlock> {
    val blocks = mutableListOf<ChatMarkdownBlock>()
    val code = StringBuilder()
    var inCode = false
    text.split('\n').forEach { line ->
        if (line.trimStart().startsWith("```")) {
            if (inCode) {
                blocks += ChatMarkdownBlock.Code(code.toString())
                code.setLength(0)
            }
            inCode = !inCode
            return@forEach
        }
        if (inCode) {
            if (code.isNotEmpty()) code.append('\n')
            code.append(line)
            return@forEach
        }
        if (line.isBlank()) return@forEach
        val marker = listMarkerOf(line)
        if (marker != null) {
            blocks += ChatMarkdownBlock.Paragraph(parseInline(line.substring(marker.length)), marker)
        } else {
            blocks += ChatMarkdownBlock.Paragraph(parseInline(line))
        }
    }
    if (inCode) blocks += ChatMarkdownBlock.Code(code.toString())
    return blocks
}

/** The list marker at the start of [line], including its trailing space, or `null` when the line is not a list item. */
private fun listMarkerOf(line: String): String? = when {
    line.startsWith("- ") -> "- "
    else -> ORDERED_MARKER.find(line)?.let { it.groupValues[1] + ' ' }
}

/** Splits one line into plain, bold and inline-code runs. An unclosed marker stays literal text. */
private fun parseInline(text: String): List<ChatMarkdownSpan> {
    val spans = mutableListOf<ChatMarkdownSpan>()
    val plain = StringBuilder()
    var index = 0

    fun flush() {
        if (plain.isNotEmpty()) {
            spans += ChatMarkdownSpan(plain.toString())
            plain.setLength(0)
        }
    }

    while (index < text.length) {
        if (text.startsWith("**", index)) {
            val end = text.indexOf("**", startIndex = index + 2)
            if (end > index + 2) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + 2, end), bold = true)
                index = end + 2
                continue
            }
        }
        if (text[index] == '`') {
            val end = text.indexOf('`', startIndex = index + 1)
            if (end > index + 1) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + 1, end), code = true)
                index = end + 1
                continue
            }
        }
        plain.append(text[index])
        index++
    }
    flush()
    return spans
}
