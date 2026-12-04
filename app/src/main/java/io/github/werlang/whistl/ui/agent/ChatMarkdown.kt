package io.github.werlang.whistl.ui.agent

/**
 * One block of the markdown subset the chat renders for an assistant's text (V13). The parser is pure Kotlin so a
 * JVM test can check it without Compose; the screen turns the spans into an `AnnotatedString`.
 */
sealed interface ChatMarkdownBlock {
    /**
     * One line or list item of running text.
     *
     * @property spans the inline runs, in order.
     * @property listMarker the `- ` or `1. ` marker when the line is a list item, else `null`.
     * @property indentLevel nesting depth for indented list items (0 for top-level).
     */
    data class Paragraph(
        val spans: List<ChatMarkdownSpan>,
        val listMarker: String? = null,
        val indentLevel: Int = 0,
    ) : ChatMarkdownBlock

    /**
     * A heading line (`#` through `######`).
     *
     * @property level heading depth from 1 to 6.
     * @property spans the inline runs inside the heading.
     */
    data class Heading(
        val level: Int,
        val spans: List<ChatMarkdownSpan>,
    ) : ChatMarkdownBlock

    /**
     * A fenced code block, without its opening/closing fences.
     *
     * @property text the block's lines, joined with newlines, preserving spaces and blank lines.
     * @property language optional language identifier from the opening fence (e.g., `kotlin`), or `null`.
     */
    data class Code(
        val text: String,
        val language: String? = null,
    ) : ChatMarkdownBlock
}

/**
 * One inline run of a [ChatMarkdownBlock.Paragraph] or [ChatMarkdownBlock.Heading].
 *
 * @property text the run's visible text.
 * @property bold whether it was written as `**bold**` or `***bold italic***`.
 * @property italic whether it was written as `*italic*`, `_italic_`, or `***bold italic***`.
 * @property code whether it was written as `` `code` ``.
 * @property linkUrl the target URL when written as `[label](url)`, else `null`.
 */
data class ChatMarkdownSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val linkUrl: String? = null,
)

/** The ordered-list marker the parser recognises: one to three digits and a full stop. */
private val ORDERED_MARKER: Regex = Regex("^(\\d{1,3}\\.)\\s+")

/** ATX heading prefix: 1 to 6 `#` characters followed by whitespace. */
private val HEADING_PREFIX: Regex = Regex("^(#{1,6})\\s+(.*)$") // i18n-ok: markdown heading regex, not user-visible text

/** Maximum list nesting depth applied in layout. */
private const val MAX_INDENT_LEVEL: Int = 4

/**
 * Parses the assistant's text into headings, paragraphs, indented list items and fenced code blocks.
 * Supports `**bold**`, `*italic*`, `_italic_`, `***bold italic***`, inline `` `code` ``, `[label](url)` links,
 * `#`–`######` headings, `- ` / `* ` / `1. ` lists (including nested indentation), and fenced code blocks of 3 or more
 * backticks with optional language headers. The parser never throws and an unterminated fence still renders its
 * collected text verbatim.
 *
 * @param text the assistant's plain text.
 * @return the blocks, in order. Blank lines outside a fence are dropped; blank lines inside a fence are kept.
 */
fun parseChatMarkdown(text: String): List<ChatMarkdownBlock> {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val blocks = mutableListOf<ChatMarkdownBlock>()
    val codeLines = mutableListOf<String>()
    var fenceLength = 0
    var fenceLanguage: String? = null

    normalized.split('\n').forEach { line ->
        val trimmedStart = line.trimStart()
        if (fenceLength > 0) {
            val closingTicks = countLeadingBackticks(trimmedStart)
            if (closingTicks >= fenceLength && trimmedStart.substring(closingTicks).isBlank()) {
                blocks += ChatMarkdownBlock.Code(codeLines.joinToString("\n"), fenceLanguage) // i18n-ok: newline separator for verbatim code block
                codeLines.clear()
                fenceLength = 0
                fenceLanguage = null
            } else {
                codeLines += line
            }
            return@forEach
        }

        val openingTicks = countLeadingBackticks(trimmedStart)
        if (openingTicks >= 3) {
            val info = trimmedStart.substring(openingTicks).trim()
            if ('`' !in info) {
                fenceLength = openingTicks
                fenceLanguage = info.substringBefore(' ').takeIf { it.isNotEmpty() }
                codeLines.clear()
                return@forEach
            }
        }

        if (line.isBlank()) return@forEach

        val heading = HEADING_PREFIX.matchEntire(trimmedStart)
        if (heading != null) {
            val level = heading.groupValues[1].length
            val content = heading.groupValues[2].trimEnd()
            blocks += ChatMarkdownBlock.Heading(level, parseInline(content))
            return@forEach
        }

        val indentLevel = indentLevelOf(line)
        val marker = listMarkerOf(trimmedStart)
        if (marker != null) {
            val body = trimmedStart.substring(marker.rawLength)
            blocks += ChatMarkdownBlock.Paragraph(
                spans = parseInline(body),
                listMarker = marker.display,
                indentLevel = indentLevel,
            )
        } else {
            blocks += ChatMarkdownBlock.Paragraph(parseInline(line))
        }
    }

    if (fenceLength > 0) {
        blocks += ChatMarkdownBlock.Code(codeLines.joinToString("\n"), fenceLanguage) // i18n-ok: newline separator for verbatim code block
    }
    return blocks
}

private fun countLeadingBackticks(text: String): Int {
    var count = 0
    while (count < text.length && text[count] == '`') count++
    return count
}

private fun indentLevelOf(line: String): Int {
    var spaces = 0
    for (ch in line) {
        when (ch) {
            ' ' -> spaces++
            '\t' -> spaces += 2
            else -> break
        }
    }
    return (spaces / 2).coerceAtMost(MAX_INDENT_LEVEL)
}

private data class ListMarker(val display: String, val rawLength: Int)

/** The list marker at the start of [trimmed], or `null` when the line is not a list item. */
private fun listMarkerOf(trimmed: String): ListMarker? = when {
    trimmed.startsWith("- ") -> ListMarker("- ", 2)
    trimmed.startsWith("* ") -> ListMarker("- ", 2)
    else -> ORDERED_MARKER.find(trimmed)?.let { match ->
        ListMarker(match.groupValues[1] + ' ', match.value.length)
    }
}

/**
 * Splits one line into plain, bold, italic, inline-code and link runs. Unclosed markers stay literal text, and
 * underscores inside identifiers (`foo_bar_baz`) stay literal.
 */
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
        // Inline code: supports one or more backticks so `` `code` `` works cleanly.
        if (text[index] == '`') {
            val tickCount = countBackticksAt(text, index)
            val delimiter = "`".repeat(tickCount)
            val end = text.indexOf(delimiter, startIndex = index + tickCount)
            if (end > index + tickCount) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + tickCount, end), code = true)
                index = end + tickCount
                continue
            }
        }

        // Link: [label](url)
        if (text[index] == '[') {
            val closeBracket = text.indexOf(']', startIndex = index + 1)
            if (closeBracket > index + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', startIndex = closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    if (url.isNotEmpty() && url.none(Char::isWhitespace)) {
                        flush()
                        val label = text.substring(index + 1, closeBracket)
                        spans += ChatMarkdownSpan(label, linkUrl = url)
                        index = closeParen + 1
                        continue
                    }
                }
            }
        }

        // Bold + italic: ***text***
        if (text.startsWith("***", index)) {
            val end = text.indexOf("***", startIndex = index + 3)
            if (end > index + 3) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + 3, end), bold = true, italic = true)
                index = end + 3
                continue
            }
        }

        // Bold: **text**
        if (text.startsWith("**", index)) {
            val end = text.indexOf("**", startIndex = index + 2)
            if (end > index + 2) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + 2, end), bold = true)
                index = end + 2
                continue
            }
        }

        // Italic: *text* (not followed by space, not **)
        if (text[index] == '*' && !text.startsWith("**", index) && index + 1 < text.length && !text[index + 1].isWhitespace()) {
            val end = findClosingSingle(text, '*', startIndex = index + 1)
            if (end > index + 1 && !text[end - 1].isWhitespace()) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + 1, end), italic = true)
                index = end + 1
                continue
            }
        }

        // Italic: _text_ (word-boundary guarded so snake_case_names stay literal)
        if (text[index] == '_' &&
            !text.startsWith("__", index) &&
            (index == 0 || !text[index - 1].isLetterOrDigit()) &&
            index + 1 < text.length &&
            !text[index + 1].isWhitespace()
        ) {
            val end = findClosingUnderscore(text, startIndex = index + 1)
            if (end > index + 1 && !text[end - 1].isWhitespace()) {
                flush()
                spans += ChatMarkdownSpan(text.substring(index + 1, end), italic = true)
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

private fun countBackticksAt(text: String, start: Int): Int {
    var count = 0
    while (start + count < text.length && text[start + count] == '`') count++
    return count
}

private fun findClosingSingle(text: String, marker: Char, startIndex: Int): Int {
    var i = startIndex
    while (i < text.length) {
        if (text[i] == marker) {
            val doubled = i + 1 < text.length && text[i + 1] == marker
            if (!doubled) return i
            i += 2
            continue
        }
        i++
    }
    return -1
}

private fun findClosingUnderscore(text: String, startIndex: Int): Int {
    var i = startIndex
    while (i < text.length) {
        if (text[i] == '_') {
            val followedByWord = i + 1 < text.length && text[i + 1].isLetterOrDigit()
            val doubled = i + 1 < text.length && text[i + 1] == '_'
            if (!followedByWord && !doubled) return i
            if (doubled) {
                i += 2
                continue
            }
        }
        i++
    }
    return -1
}
