package io.github.werlang.whistl.ui.agent

/**
 * One block of the markdown subset the chat renders for an assistant's text or expanded thought (V13).
 * The parser is pure Kotlin so a JVM test can check it without Compose; the screen renders each block
 * with Compose and `AnnotatedString`.
 */
sealed interface ChatMarkdownBlock {
    /**
     * One paragraph of running text, with soft line breaks joined by spaces and hard breaks (`  \n` or `\\\n`)
     * preserved as newlines.
     *
     * @property spans the inline runs, in order.
     */
    data class Paragraph(
        val spans: List<ChatMarkdownSpan>,
    ) : ChatMarkdownBlock

    /**
     * An ATX heading line (`#` through `######`).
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

    /**
     * A blockquote (`> ...`), containing recursively parsed inner blocks.
     *
     * @property blocks the inner blocks inside the quote.
     */
    data class Blockquote(
        val blocks: List<ChatMarkdownBlock>,
    ) : ChatMarkdownBlock

    /** A horizontal rule (`---`, `***`, `___`). */
    data object HorizontalRule : ChatMarkdownBlock

    /**
     * An ordered or unordered list, supporting multi-level nesting, multi-block items, and GFM task checkboxes.
     *
     * @property ordered `true` for numbered lists (`1. `, `1) `), `false` for bulleted lists (`- `, `* `, `+ `).
     * @property start starting number for ordered lists (defaults to `1`).
     * @property items the list items, in order.
     */
    data class ListBlock(
        val ordered: Boolean,
        val start: Int = 1,
        val items: List<ChatMarkdownListItem>,
    ) : ChatMarkdownBlock

    /**
     * A GFM pipe table with normalized column counts.
     *
     * @property alignments per-column alignment parsed from the delimiter row.
     * @property headers inline spans for each header cell.
     * @property rows body rows, each containing inline spans per cell.
     */
    data class Table(
        val alignments: List<ChatTableAlignment>,
        val headers: List<List<ChatMarkdownSpan>>,
        val rows: List<List<List<ChatMarkdownSpan>>>,
    ) : ChatMarkdownBlock

    /**
     * A standalone image line (`![alt](src)`).
     *
     * @property alt alternative text (may be empty).
     * @property src image path or URL.
     */
    data class Image(
        val alt: String,
        val src: String,
    ) : ChatMarkdownBlock
}

/**
 * One item in a [ChatMarkdownBlock.ListBlock].
 *
 * @property checked `true`/`false` for GFM task list items (`[x]`/`[ ]`), or `null` for regular list items.
 * @property blocks the blocks inside this list item (paragraphs, sub-lists, code blocks, blockquotes).
 */
data class ChatMarkdownListItem(
    val checked: Boolean? = null,
    val blocks: List<ChatMarkdownBlock>,
)

/** Column text alignment in a [ChatMarkdownBlock.Table]. */
enum class ChatTableAlignment { Left, Center, Right }

/**
 * One inline run of a [ChatMarkdownBlock.Paragraph], [ChatMarkdownBlock.Heading], or [ChatMarkdownBlock.Table] cell.
 *
 * @property text the run's visible text.
 * @property bold whether it was written as `**bold**`, `__bold__`, or `***bold italic***`.
 * @property italic whether it was written as `*italic*`, `_italic_`, or `***bold italic***`.
 * @property strikethrough whether it was written as `~~strikethrough~~`.
 * @property code whether it was written as `` `code` ``.
 * @property linkUrl the target `http://` or `https://` URL when written as a link or autolink, else `null`.
 */
data class ChatMarkdownSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strikethrough: Boolean = false,
    val code: Boolean = false,
    val linkUrl: String? = null,
)

/** Maximum block nesting depth (blockquotes and nested lists). */
private const val MAX_NESTING_DEPTH: Int = 8

/** Maximum inline formatting recursion depth. */
private const val MAX_INLINE_DEPTH: Int = 4

/** Maximum leading spaces allowed for top-level block prefixes like fences, headings, rules, and quotes. */
private const val MAX_LEADING_BLOCK_SPACES: Int = 3

/** GFM table delimiter row: optional pipes, at least one hyphen per cell, optional colons. */
private val TABLE_DELIMITER_REGEX: Regex =
    Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$") // i18n-ok: markdown table delimiter regex

/** Standalone image block: `![alt](src)` with optional `"title"`. */
private val IMAGE_BLOCK_REGEX: Regex =
    Regex("^\\s*!\\[([^\\]]*)\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)\\s*$") // i18n-ok: markdown image regex

/** List item line: leading spaces, bullet (`-`, `*`, `+`) or 1-9 digits + `.`/`)`, whitespace, and body. */
private val LIST_ITEM_REGEX: Regex =
    Regex("^( *)([-*+]|\\d{1,9}[.)])([ \\t]+)(.*)$") // i18n-ok: markdown list item regex

/** GFM task list item prefix: `[ ] `, `[x] `, or `[X] `. */
private val TASK_PREFIX_REGEX: Regex =
    Regex("^\\[([ xX])\\][ \\t]+(.*)$") // i18n-ok: markdown task item regex

/** Empty ATX heading marker (`#`..`######` followed only by whitespace) that falls back to literal text. */
private val EMPTY_ATX_HEADING_REGEX: Regex =
    Regex("^ {0,3}#{1,6}[ \\t]+$") // i18n-ok: markdown empty ATX heading marker regex

/**
 * Parses markdown text into structured blocks (`Paragraph`, `Heading`, `Code`, `Blockquote`, `HorizontalRule`,
 * `ListBlock`, `Table`, `Image`) in strict O(n) worst-case time without external dependencies.
 *
 * @param text the markdown source text.
 * @return the parsed blocks in document order.
 */
fun parseChatMarkdown(text: String): List<ChatMarkdownBlock> {
    if (text.isEmpty()) return emptyList()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    return parseLines(normalized.split('\n'), depth = 0)
}

private fun parseLines(lines: List<String>, depth: Int): List<ChatMarkdownBlock> {
    val blocks = mutableListOf<ChatMarkdownBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.isBlank()) {
            i++
            continue
        }

        // 1. Fenced code block (``` or ~~~, 0-3 leading spaces).
        val fence = matchFenceOpen(line)
        if (fence != null) {
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size) {
                val next = lines[i]
                if (isFenceClose(next, fence.char, fence.length)) {
                    i++
                    break
                }
                codeLines += next
                i++
            }
            blocks += ChatMarkdownBlock.Code(
                text = codeLines.joinToString("\n"), // i18n-ok: newline separator for verbatim code block
                language = fence.language,
            )
            continue
        }

        // 2. ATX Heading (# to ######, 0-3 leading spaces, non-empty content).
        val heading = parseAtxHeading(line)
        if (heading != null) {
            blocks += ChatMarkdownBlock.Heading(heading.first, parseInline(heading.second))
            i++
            continue
        }

        // 3. Table (checked before HR so `---|---` or `| a |\n---` is not misread as HR).
        if (i + 1 < lines.size && isTableStart(line, lines[i + 1])) {
            val alignments = parseTableAlignments(lines[i + 1])
            val headerCells = splitTableRow(line)
            val rawRows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size) {
                val rowLine = lines[i]
                if (rowLine.isBlank() || '|' !in rowLine || startsNonTableBlock(rowLine, depth)) break
                rawRows += splitTableRow(rowLine)
                i++
            }
            val colCount = maxOf(headerCells.size, alignments.size).coerceAtLeast(1)
            val normAlignments = List(colCount) { idx -> alignments.getOrElse(idx) { ChatTableAlignment.Left } }
            val normHeaders = List(colCount) { idx ->
                headerCells.getOrNull(idx)?.let { parseInline(unescapeTablePipesOutsideCode(it)) } ?: emptyList()
            }
            val normRows = rawRows.map { row ->
                List(colCount) { idx ->
                    row.getOrNull(idx)?.let { parseInline(unescapeTablePipesOutsideCode(it)) } ?: emptyList()
                }
            }
            blocks += ChatMarkdownBlock.Table(normAlignments, normHeaders, normRows)
            continue
        }

        // 4. Horizontal rule (---, ***, ___). Checked before lists so `* * *` and `- - -` are rules.
        if (isHorizontalRule(line)) {
            blocks += ChatMarkdownBlock.HorizontalRule
            i++
            continue
        }

        // 5. Blockquote (> ...), bounded by MAX_NESTING_DEPTH.
        if (depth < MAX_NESTING_DEPTH && isBlockquoteLine(line)) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && isBlockquoteLine(lines[i])) {
                quoteLines += stripBlockquotePrefix(lines[i])
                i++
            }
            blocks += ChatMarkdownBlock.Blockquote(parseLines(quoteLines, depth + 1))
            continue
        }

        // 6. Standalone image line (![alt](src)).
        val imageMatch = IMAGE_BLOCK_REGEX.matchEntire(line)
        if (imageMatch != null) {
            blocks += ChatMarkdownBlock.Image(
                alt = imageMatch.groupValues[1].trim(),
                src = imageMatch.groupValues[2].trim(),
            )
            i++
            continue
        }

        // 7. Ordered / unordered / task list, bounded by MAX_NESTING_DEPTH.
        val firstItem = if (depth < MAX_NESTING_DEPTH) matchListItem(line) else null
        if (firstItem != null && firstItem.indent < 4) {
            val listIndent = firstItem.indent
            val ordered = firstItem.ordered
            val start = firstItem.start
            val items = mutableListOf<ChatMarkdownListItem>()
            while (i < lines.size) {
                val itemMatch = matchListItem(lines[i]) ?: break
                if (itemMatch.indent != listIndent || itemMatch.ordered != ordered) break
                val contentIndent = itemMatch.indent + itemMatch.markerAndSpaceLength
                val body = mutableListOf(itemMatch.body)
                i++
                while (i < lines.size) {
                    val next = lines[i]
                    if (next.isBlank()) {
                        var j = i + 1
                        while (j < lines.size && lines[j].isBlank()) j++
                        if (j < lines.size && spaceIndentOf(lines[j]) > listIndent) {
                            body += ""
                            i++
                            continue
                        }
                        break
                    }
                    if (spaceIndentOf(next) <= listIndent) break
                    val stripCount = minOf(spaceIndentOf(next), contentIndent)
                    body += dropLeadingIndent(next, stripCount)
                    i++
                }
                val taskMatch = TASK_PREFIX_REGEX.matchEntire(body[0])
                val checked = if (taskMatch != null) {
                    body[0] = taskMatch.groupValues[2]
                    taskMatch.groupValues[1].equals("x", ignoreCase = true)
                } else {
                    null
                }
                items += ChatMarkdownListItem(
                    checked = checked,
                    blocks = parseLines(body, depth + 1),
                )
            }
            blocks += ChatMarkdownBlock.ListBlock(ordered = ordered, start = start, items = items)
            continue
        }

        // 8. Paragraph: join contiguous non-block lines with soft/hard line breaks.
        val paraLines = mutableListOf(line)
        i++
        while (i < lines.size && lines[i].isNotBlank() && !startsBlock(lines, i, depth)) {
            paraLines += lines[i]
            i++
        }
        val joined = joinParagraphLines(paraLines)
        blocks += ChatMarkdownBlock.Paragraph(parseInline(joined))
    }
    return blocks
}

private data class FenceOpen(val char: Char, val length: Int, val language: String?)

private fun matchFenceOpen(line: String): FenceOpen? {
    val spaces = countLeadingSpaces(line, MAX_LEADING_BLOCK_SPACES + 1)
    if (spaces > MAX_LEADING_BLOCK_SPACES || spaces >= line.length) return null
    val ch = line[spaces]
    if (ch != '`' && ch != '~') return null
    var len = 0
    while (spaces + len < line.length && line[spaces + len] == ch) len++
    if (len < 3) return null
    val info = line.substring(spaces + len).trim()
    if (ch == '`' && '`' in info) return null
    val language = info.substringBefore(' ').substringBefore('\t').takeIf { it.isNotEmpty() }
    return FenceOpen(ch, len, language)
}

private fun isFenceClose(line: String, fenceChar: Char, fenceLength: Int): Boolean {
    val spaces = countLeadingSpaces(line, MAX_LEADING_BLOCK_SPACES + 1)
    if (spaces > MAX_LEADING_BLOCK_SPACES || spaces >= line.length) return false
    var len = 0
    while (spaces + len < line.length && line[spaces + len] == fenceChar) len++
    return len >= fenceLength && line.substring(spaces + len).isBlank()
}

private fun parseAtxHeading(line: String): Pair<Int, String>? {
    val spaces = countLeadingSpaces(line, MAX_LEADING_BLOCK_SPACES + 1)
    if (spaces > MAX_LEADING_BLOCK_SPACES || spaces >= line.length) return null
    var level = 0
    while (spaces + level < line.length && line[spaces + level] == '#' && level <= 6) level++
    if (level !in 1..6) return null
    val afterHashes = spaces + level
    if (afterHashes >= line.length) return null
    val sep = line[afterHashes]
    if (sep != ' ' && sep != '\t') return null
    var content = line.substring(afterHashes + 1).trim()
    if (content.isEmpty()) return null
    // Strip optional closing ATX hashes preceded by whitespace.
    if (content.endsWith('#')) {
        var idx = content.length - 1
        while (idx >= 0 && content[idx] == '#') idx--
        if (idx < 0) return null
        if (content[idx] == ' ' || content[idx] == '\t') {
            content = content.substring(0, idx).trimEnd()
        }
    }
    if (content.isEmpty()) return null
    return level to content
}

private fun isHorizontalRule(line: String): Boolean {
    val spaces = countLeadingSpaces(line, MAX_LEADING_BLOCK_SPACES + 1)
    if (spaces > MAX_LEADING_BLOCK_SPACES || spaces >= line.length) return false
    val marker = line[spaces]
    if (marker != '-' && marker != '*' && marker != '_') return false
    var count = 0
    for (idx in spaces until line.length) {
        val c = line[idx]
        when {
            c == marker -> count++
            c != ' ' && c != '\t' -> return false
        }
    }
    return count >= 3
}

private fun isBlockquoteLine(line: String): Boolean {
    val spaces = countLeadingSpaces(line, MAX_LEADING_BLOCK_SPACES + 1)
    return spaces <= MAX_LEADING_BLOCK_SPACES && spaces < line.length && line[spaces] == '>'
}

private fun stripBlockquotePrefix(line: String): String {
    val spaces = countLeadingSpaces(line, MAX_LEADING_BLOCK_SPACES + 1)
    val afterGt = spaces + 1
    return if (afterGt < line.length && line[afterGt] == ' ') {
        line.substring(afterGt + 1)
    } else if (afterGt < line.length) {
        line.substring(afterGt)
    } else {
        ""
    }
}

private fun isTableStart(headerLine: String, delimiterLine: String): Boolean {
    if (headerLine.isBlank() || '|' !in headerLine) return false
    if ('-' !in delimiterLine || !TABLE_DELIMITER_REGEX.matches(delimiterLine)) return false
    if ('|' in delimiterLine) return true
    val trimmedHeader = headerLine.trim()
    return trimmedHeader.startsWith('|') || trimmedHeader.endsWith('|')
}

private fun parseTableAlignments(delimiterLine: String): List<ChatTableAlignment> =
    splitTableRow(delimiterLine).map { cell ->
        val t = cell.trim()
        val left = t.startsWith(':')
        val right = t.endsWith(':')
        when {
            left && right -> ChatTableAlignment.Center
            right -> ChatTableAlignment.Right
            else -> ChatTableAlignment.Left
        }
    }

private fun splitTableRow(line: String): List<String> {
    var trimmed = line.trim()
    if (trimmed.startsWith('|')) {
        trimmed = trimmed.substring(1)
    }
    if (trimmed.endsWith('|') && !isEscapedAt(trimmed, trimmed.length - 1)) {
        trimmed = trimmed.substring(0, trimmed.length - 1)
    }
    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var i = 0
    var codeTickCount = 0
    while (i < trimmed.length) {
        val ch = trimmed[i]
        if (ch == '\\' && codeTickCount == 0 && i + 1 < trimmed.length) {
            current.append(ch).append(trimmed[i + 1])
            i += 2
            continue
        }
        if (ch == '`') {
            val run = countBackticksAt(trimmed, i)
            if (codeTickCount == 0) {
                codeTickCount = run
            } else if (run == codeTickCount) {
                codeTickCount = 0
            }
            current.append(trimmed, i, i + run)
            i += run
            continue
        }
        if (ch == '|' && codeTickCount == 0) {
            cells += current.toString().trim()
            current.setLength(0)
            i++
            continue
        }
        current.append(ch)
        i++
    }
    cells += current.toString().trim()
    return cells
}

private fun unescapeTablePipesOutsideCode(cell: String): String {
    if ("\\|" !in cell) return cell
    val out = StringBuilder(cell.length)
    var i = 0
    var codeTickCount = 0
    while (i < cell.length) {
        val ch = cell[i]
        if (ch == '`') {
            val run = countBackticksAt(cell, i)
            if (codeTickCount == 0) {
                codeTickCount = run
            } else if (run == codeTickCount) {
                codeTickCount = 0
            }
            out.append(cell, i, i + run)
            i += run
            continue
        }
        if (ch == '\\' && codeTickCount == 0 && i + 1 < cell.length && cell[i + 1] == '|') {
            out.append('|')
            i += 2
            continue
        }
        out.append(ch)
        i++
    }
    return out.toString()
}

private fun isEscapedAt(text: String, index: Int): Boolean {
    var backslashes = 0
    var i = index - 1
    while (i >= 0 && text[i] == '\\') {
        backslashes++
        i--
    }
    return backslashes % 2 == 1
}

private data class ListItemMatch(
    val indent: Int,
    val ordered: Boolean,
    val start: Int,
    val markerAndSpaceLength: Int,
    val body: String,
)

private fun matchListItem(line: String): ListItemMatch? {
    val expanded = if (line.startsWith('\t')) expandLeadingTabs(line) else line
    val m = LIST_ITEM_REGEX.matchEntire(expanded) ?: return null
    val indent = m.groupValues[1].length
    val marker = m.groupValues[2]
    val sep = m.groupValues[3]
    val body = m.groupValues[4]
    val ordered = marker[0].isDigit()
    val start = if (ordered) marker.dropLast(1).toIntOrNull() ?: 1 else 1
    return ListItemMatch(
        indent = indent,
        ordered = ordered,
        start = start,
        markerAndSpaceLength = marker.length + sep.length,
        body = body,
    )
}

private fun expandLeadingTabs(line: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < line.length && (line[i] == ' ' || line[i] == '\t')) {
        if (line[i] == '\t') out.append("  ") else out.append(' ')
        i++
    }
    out.append(line, i, line.length)
    return out.toString()
}

private fun spaceIndentOf(line: String): Int {
    var count = 0
    for (ch in line) {
        when (ch) {
            ' ' -> count++
            '\t' -> count += 2
            else -> break
        }
    }
    return count
}

private fun dropLeadingIndent(line: String, spacesToDrop: Int): String {
    var remaining = spacesToDrop
    var i = 0
    while (i < line.length && remaining > 0) {
        when (line[i]) {
            ' ' -> {
                remaining--
                i++
            }
            '\t' -> {
                remaining -= 2
                i++
            }
            else -> break
        }
    }
    return line.substring(i)
}

private fun countLeadingSpaces(line: String, limit: Int): Int {
    var count = 0
    while (count < line.length && count < limit && line[count] == ' ') count++
    return count
}

private fun startsNonTableBlock(line: String, depth: Int): Boolean {
    if (matchFenceOpen(line) != null) return true
    if (parseAtxHeading(line) != null) return true
    if (isHorizontalRule(line)) return true
    if (depth < MAX_NESTING_DEPTH && isBlockquoteLine(line)) return true
    if (depth < MAX_NESTING_DEPTH) {
        val list = matchListItem(line)
        if (list != null && list.indent < 4) return true
    }
    return false
}

private fun startsBlock(lines: List<String>, index: Int, depth: Int): Boolean {
    val line = lines[index]
    if (startsNonTableBlock(line, depth)) return true
    if (IMAGE_BLOCK_REGEX.matches(line)) return true
    if (index + 1 < lines.size && isTableStart(line, lines[index + 1])) return true
    return false
}

private fun joinParagraphLines(lines: List<String>): String {
    if (lines.size == 1) {
        val single = lines[0]
        return if (EMPTY_ATX_HEADING_REGEX.matches(single)) single.trimStart() else single.trim()
    }
    val sb = StringBuilder()
    for (idx in lines.indices) {
        val raw = lines[idx]
        if (idx < lines.size - 1) {
            val hardBackslash = raw.endsWith('\\') && !isEscapedAt(raw, raw.length - 1)
            val hardSpaces = !hardBackslash && raw.endsWith("  ")
            val trimmedStart = if (idx == 0) raw.trimStart() else raw.trimStart()
            when {
                hardBackslash -> sb.append(trimmedStart.dropLast(1)).append('\n')
                hardSpaces -> sb.append(trimmedStart.trimEnd()).append('\n')
                else -> sb.append(trimmedStart.trimEnd()).append(' ')
            }
        } else {
            sb.append(raw.trim())
        }
    }
    return sb.toString()
}

private val HTML_ENTITIES: List<Pair<String, String>> = listOf(
    "&lt;" to "<",
    "&gt;" to ">",
    "&amp;" to "&",
    "&quot;" to "\"",
    "&apos;" to "'",
    "&#39;" to "'",
    "&nbsp;" to "\u00A0",
)

private const val ESCAPABLE_PUNCTUATION: String = "\\`*_{}[]()#+-.!|~<>" // i18n-ok: CommonMark ASCII punctuation

/**
 * Parses inline markdown (inline code, escapes, HTML entities, images, links, autolinks, bare URLs,
 * bold, italic, strikethrough) in strict O(n) worst-case time with bounded recursion [MAX_INLINE_DEPTH].
 */
private fun parseInline(text: String, depth: Int = 0): List<ChatMarkdownSpan> {
    if (text.isEmpty()) return emptyList()
    val spans = mutableListOf<ChatMarkdownSpan>()
    val plain = StringBuilder()
    var index = 0

    // Monotonic search cursors and negative caches keep pathological inputs linear.
    var failedBacktickCounts: MutableSet<Int>? = null
    var nextCloseBracket = -2
    var nextCloseParen = -2
    var noMoreTripleStar = false
    var noMoreDoubleStar = false
    var noMoreDoubleUnderscore = false
    var noMoreStrikethrough = false
    var noMoreSingleStar = false
    var failedSingleStarAt = -1
    var noMoreUnderscore = false
    var failedUnderscoreAt = -1
    var noMoreAngleLink = false

    fun flush() {
        if (plain.isNotEmpty()) {
            spans += ChatMarkdownSpan(plain.toString())
            plain.setLength(0)
        }
    }

    while (index < text.length) {
        val ch = text[index]

        // 1. Backslash escape.
        if (ch == '\\' && index + 1 < text.length && text[index + 1] in ESCAPABLE_PUNCTUATION) {
            plain.append(text[index + 1])
            index += 2
            continue
        }

        // 2. Inline code (`...` with 1+ backticks; content is verbatim).
        if (ch == '`') {
            val tickCount = countBackticksAt(text, index)
            val alreadyFailed = failedBacktickCounts?.contains(tickCount) == true
            val end = if (alreadyFailed) -1 else findClosingBackticks(text, index + tickCount, tickCount)
            if (end > index + tickCount) {
                flush()
                var codeText = text.substring(index + tickCount, end)
                if (codeText.length >= 2 && codeText.startsWith(' ') && codeText.endsWith(' ') && codeText.any { it != ' ' }) {
                    codeText = codeText.substring(1, codeText.length - 1)
                }
                spans += ChatMarkdownSpan(codeText, code = true)
                index = end + tickCount
                continue
            }
            if (end < 0) {
                val failed = failedBacktickCounts ?: HashSet<Int>().also { failedBacktickCounts = it }
                failed += tickCount
            }
            plain.append(text, index, index + tickCount)
            index += tickCount
            continue
        }

        // 3. Common HTML entities.
        if (ch == '&') {
            var matchedEntity: Pair<String, String>? = null
            for (entry in HTML_ENTITIES) {
                if (text.startsWith(entry.first, index)) {
                    matchedEntity = entry
                    break
                }
            }
            if (matchedEntity != null) {
                plain.append(matchedEntity.second)
                index += matchedEntity.first.length
                continue
            }
        }

        // 4. Inline image: ![alt](src) -> readable label without crashing URI or leaking raw syntax.
        if (ch == '!' && index + 1 < text.length && text[index + 1] == '[' && nextCloseBracket != -1) {
            if (nextCloseBracket <= index + 1) {
                nextCloseBracket = text.indexOf(']', startIndex = index + 2)
            }
            val closeBracket = nextCloseBracket
            if (closeBracket > index + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(' && nextCloseParen != -1) {
                if (nextCloseParen <= closeBracket + 1) {
                    nextCloseParen = text.indexOf(')', startIndex = closeBracket + 2)
                }
                val closeParen = nextCloseParen
                val nestedOpen = text.indexOf('[', startIndex = index + 2)
                if (closeParen > closeBracket + 2 && (nestedOpen < 0 || nestedOpen >= closeBracket)) {
                    val alt = text.substring(index + 2, closeBracket).trim()
                    val rawTarget = text.substring(closeBracket + 2, closeParen).trim()
                    val src = rawTarget.substringBefore(' ').substringBefore('\t')
                    if (src.isNotEmpty()) {
                        flush()
                        val display = alt.ifBlank { src.substringAfterLast('/').ifBlank { src } }
                        spans += ChatMarkdownSpan(display)
                        index = closeParen + 1
                        continue
                    }
                }
            }
        }

        // 5. Angle-bracket autolink: <https://...> or <http://...>.
        if (ch == '<' && !noMoreAngleLink && (text.startsWith("<https://", index, ignoreCase = true) || text.startsWith("<http://", index, ignoreCase = true))) {
            val end = text.indexOf('>', startIndex = index + 1)
            if (end < 0) {
                noMoreAngleLink = true
            } else {
                val url = text.substring(index + 1, end)
                if (isHttpUrl(url)) {
                    flush()
                    spans += ChatMarkdownSpan(url, linkUrl = url)
                    index = end + 1
                    continue
                }
            }
        }

        // 6. Markdown link: [label](http://... or https://...), supporting nested formatting inside label.
        if (ch == '[' && nextCloseBracket != -1) {
            if (nextCloseBracket <= index) {
                nextCloseBracket = text.indexOf(']', startIndex = index + 1)
            }
            val closeBracket = nextCloseBracket
            if (closeBracket > index + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(' && nextCloseParen != -1) {
                if (nextCloseParen <= closeBracket + 1) {
                    nextCloseParen = text.indexOf(')', startIndex = closeBracket + 2)
                }
                val closeParen = nextCloseParen
                if (closeParen > closeBracket + 2) {
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    val nestedOpen = text.indexOf('[', startIndex = index + 1)
                    if (isHttpUrl(url) && (nestedOpen < 0 || nestedOpen >= closeBracket)) {
                        flush()
                        val label = text.substring(index + 1, closeBracket)
                        if (depth < MAX_INLINE_DEPTH) {
                            val innerSpans = parseInline(label, depth + 1)
                            if (innerSpans.isEmpty()) {
                                spans += ChatMarkdownSpan(label, linkUrl = url)
                            } else {
                                innerSpans.forEach { spans += it.copy(linkUrl = url) }
                            }
                        } else {
                            spans += ChatMarkdownSpan(label, linkUrl = url)
                        }
                        index = closeParen + 1
                        continue
                    }
                }
            }
        }

        // 7. Bare URL autolink: https://... or http://...
        if ((ch == 'h' || ch == 'H') &&
            (index == 0 || !text[index - 1].isLetterOrDigit()) &&
            (text.startsWith("https://", index, ignoreCase = true) || text.startsWith("http://", index, ignoreCase = true))
        ) {
            var end = index
            while (end < text.length && !text[end].isWhitespace() && text[end] !in "<>\"'") {
                end++
            }
            var url = text.substring(index, end)
            while (url.isNotEmpty() && url.last() in ".,;:!?") {
                url = url.dropLast(1)
            }
            while (url.endsWith(')') && url.count { it == ')' } > url.count { it == '(' }) {
                url = url.dropLast(1)
            }
            if (isHttpUrl(url)) {
                flush()
                spans += ChatMarkdownSpan(url, linkUrl = url)
                index += url.length
                continue
            }
        }

        // 8. Bold + italic: ***text***
        if (!noMoreTripleStar && ch == '*' && text.startsWith("***", index)) {
            val end = text.indexOf("***", startIndex = index + 3)
            if (end > index + 3) {
                flush()
                val inner = text.substring(index + 3, end)
                appendWrappedSpans(spans, inner, depth, bold = true, italic = true)
                index = end + 3
                continue
            }
            if (end < 0) noMoreTripleStar = true
        }

        // 9. Bold: **text**
        if (!noMoreDoubleStar && ch == '*' && text.startsWith("**", index)) {
            val end = text.indexOf("**", startIndex = index + 2)
            if (end > index + 2) {
                flush()
                val inner = text.substring(index + 2, end)
                appendWrappedSpans(spans, inner, depth, bold = true)
                index = end + 2
                continue
            }
            if (end < 0) noMoreDoubleStar = true
        }

        // 10. Bold: __text__ (word-boundary guarded).
        if (!noMoreDoubleUnderscore &&
            ch == '_' &&
            text.startsWith("__", index) &&
            (index == 0 || !text[index - 1].isLetterOrDigit()) &&
            index + 2 < text.length &&
            !text[index + 2].isWhitespace()
        ) {
            val end = findClosingDoubleUnderscore(text, startIndex = index + 2)
            if (end > index + 2 && !text[end - 1].isWhitespace()) {
                flush()
                val inner = text.substring(index + 2, end)
                appendWrappedSpans(spans, inner, depth, bold = true)
                index = end + 2
                continue
            }
            if (end < 0) noMoreDoubleUnderscore = true
        }

        // 11. Strikethrough: ~~text~~
        if (!noMoreStrikethrough && ch == '~' && text.startsWith("~~", index)) {
            val end = text.indexOf("~~", startIndex = index + 2)
            if (end > index + 2) {
                flush()
                val inner = text.substring(index + 2, end)
                appendWrappedSpans(spans, inner, depth, strikethrough = true)
                index = end + 2
                continue
            }
            if (end < 0) noMoreStrikethrough = true
        }

        // 12. Italic: *text* (not followed by space, not **)
        if (index >= failedSingleStarAt) failedSingleStarAt = -1
        if (!noMoreSingleStar &&
            failedSingleStarAt < 0 &&
            ch == '*' &&
            !text.startsWith("**", index) &&
            index + 1 < text.length &&
            !text[index + 1].isWhitespace()
        ) {
            val end = findClosingSingle(text, '*', startIndex = index + 1)
            if (end > index + 1) {
                if (!text[end - 1].isWhitespace()) {
                    flush()
                    val inner = text.substring(index + 1, end)
                    appendWrappedSpans(spans, inner, depth, italic = true)
                    index = end + 1
                    continue
                } else {
                    failedSingleStarAt = end
                }
            } else if (end < 0) {
                noMoreSingleStar = true
            }
        }

        // 13. Italic: _text_ (word-boundary guarded so snake_case_names stay literal).
        if (index >= failedUnderscoreAt) failedUnderscoreAt = -1
        if (!noMoreUnderscore &&
            failedUnderscoreAt < 0 &&
            ch == '_' &&
            !text.startsWith("__", index) &&
            (index == 0 || !text[index - 1].isLetterOrDigit()) &&
            index + 1 < text.length &&
            !text[index + 1].isWhitespace()
        ) {
            val end = findClosingUnderscore(text, startIndex = index + 1)
            if (end > index + 1) {
                if (!text[end - 1].isWhitespace()) {
                    flush()
                    val inner = text.substring(index + 1, end)
                    appendWrappedSpans(spans, inner, depth, italic = true)
                    index = end + 1
                    continue
                } else {
                    failedUnderscoreAt = end
                }
            } else if (end < 0) {
                noMoreUnderscore = true
            }
        }

        plain.append(ch)
        index++
    }
    flush()
    return spans
}

private fun appendWrappedSpans(
    target: MutableList<ChatMarkdownSpan>,
    inner: String,
    depth: Int,
    bold: Boolean = false,
    italic: Boolean = false,
    strikethrough: Boolean = false,
) {
    if (depth < MAX_INLINE_DEPTH) {
        val innerSpans = parseInline(inner, depth + 1)
        if (innerSpans.isEmpty()) {
            target += ChatMarkdownSpan(inner, bold = bold, italic = italic, strikethrough = strikethrough)
        } else {
            innerSpans.forEach { span ->
                target += span.copy(
                    bold = span.bold || bold,
                    italic = span.italic || italic,
                    strikethrough = span.strikethrough || strikethrough,
                )
            }
        }
    } else {
        target += ChatMarkdownSpan(inner, bold = bold, italic = italic, strikethrough = strikethrough)
    }
}

private fun countBackticksAt(text: String, start: Int): Int {
    var count = 0
    while (start + count < text.length && text[start + count] == '`') count++
    return count
}

private fun findClosingBackticks(text: String, startIndex: Int, tickCount: Int): Int {
    var i = startIndex
    while (i < text.length) {
        if (text[i] == '`') {
            val run = countBackticksAt(text, i)
            if (run == tickCount) return i
            i += run
            continue
        }
        i++
    }
    return -1
}

private fun isHttpUrl(url: String): Boolean =
    url.none(Char::isWhitespace) &&
        (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) && // i18n-ok: URL scheme prefixes
        url.length > url.indexOf("://") + 3 // i18n-ok: URL scheme delimiter

private fun findClosingSingle(text: String, marker: Char, startIndex: Int): Int {
    var i = startIndex
    while (i < text.length) {
        if (text[i] == '\\' && i + 1 < text.length) {
            i += 2
            continue
        }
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
        if (text[i] == '\\' && i + 1 < text.length) {
            i += 2
            continue
        }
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

private fun findClosingDoubleUnderscore(text: String, startIndex: Int): Int {
    var i = startIndex
    while (i + 1 < text.length) {
        if (text[i] == '\\') {
            i += 2
            continue
        }
        if (text[i] == '_' && text[i + 1] == '_') {
            val followedByWord = i + 2 < text.length && text[i + 2].isLetterOrDigit()
            if (!followedByWord) return i
        }
        i++
    }
    return -1
}
