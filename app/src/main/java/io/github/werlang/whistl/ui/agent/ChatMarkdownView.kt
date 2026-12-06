package io.github.werlang.whistl.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono
import io.github.werlang.whistl.ui.theme.WhistlTokens

/** The width of a list marker's column: wrapped lines align past the marker, a hanging indent. */
private val LIST_MARKER_WIDTH: Dp = 24.dp

/** Corner radius for fenced code blocks and compact tool cards. */
internal val CHAT_CODE_RADIUS: Dp = 10.dp

/** Corner radius for markdown tables and image attachment cards. */
private val MARKDOWN_CARD_RADIUS: Dp = 8.dp

/** Minimum and maximum natural column widths for GFM tables. */
private val TABLE_MIN_COL_WIDTH: Dp = 56.dp
private val TABLE_MAX_COL_WIDTH: Dp = 260.dp

/**
 * Renders parsed Markdown blocks for an assistant reply or expanded thought.
 *
 * @param text the raw markdown text.
 * @param baseStyle base text style for body paragraphs (defaults to `bodyLarge` for replies; `bodySmall` for thoughts).
 * @param baseColor base text color (defaults to `onSurface` for replies; `tokens.muted` for thoughts).
 */
@Composable
internal fun AssistantMarkdown(
    text: String,
    baseStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    baseColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val blocks = remember(text) { parseChatMarkdown(text) }
    MarkdownBlocks(
        blocks = blocks,
        baseStyle = baseStyle,
        baseColor = baseColor,
        listDepth = 0,
    )
}

@Composable
private fun MarkdownBlocks(
    blocks: List<ChatMarkdownBlock>,
    baseStyle: TextStyle,
    baseColor: Color,
    listDepth: Int,
) {
    val tokens = LocalWhistlTokens.current
    val linkColor = MaterialTheme.colorScheme.primary
    val spacing = if (listDepth > 0) 4.dp else 8.dp
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        blocks.forEach { block ->
            when (block) {
                is ChatMarkdownBlock.Code -> CodeBlockCard(text = block.text, language = block.language)

                is ChatMarkdownBlock.Heading -> MarkdownHeading(
                    block = block,
                    tokens = tokens,
                    linkColor = linkColor,
                )

                is ChatMarkdownBlock.Paragraph -> Text(
                    text = annotatedMarkdown(block.spans, tokens, linkColor),
                    style = baseStyle,
                    color = baseColor,
                    modifier = Modifier.fillMaxWidth(),
                )

                is ChatMarkdownBlock.HorizontalRule -> HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )

                is ChatMarkdownBlock.Blockquote -> MarkdownBlockquote(
                    block = block,
                    baseStyle = baseStyle,
                    tokens = tokens,
                    listDepth = listDepth,
                )

                is ChatMarkdownBlock.ListBlock -> MarkdownList(
                    block = block,
                    baseStyle = baseStyle,
                    baseColor = baseColor,
                    tokens = tokens,
                    listDepth = listDepth,
                )

                is ChatMarkdownBlock.Table -> MarkdownTable(
                    table = block,
                    baseStyle = baseStyle,
                    baseColor = baseColor,
                    tokens = tokens,
                    linkColor = linkColor,
                )

                is ChatMarkdownBlock.Image -> MarkdownImageCard(
                    block = block,
                    baseColor = baseColor,
                    tokens = tokens,
                )
            }
        }
    }
}

@Composable
private fun MarkdownHeading(
    block: ChatMarkdownBlock.Heading,
    tokens: WhistlTokens,
    linkColor: Color,
) {
    val headingStyle = when (block.level) {
        1 -> MaterialTheme.typography.titleLarge
        2 -> MaterialTheme.typography.titleMedium
        3 -> MaterialTheme.typography.titleSmall
        4 -> MaterialTheme.typography.bodyLarge
        else -> MaterialTheme.typography.bodyMedium
    }
    val headingColor = if (block.level >= 6) tokens.muted else MaterialTheme.colorScheme.onSurface
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = annotatedMarkdown(block.spans, tokens, linkColor),
            style = headingStyle.copy(fontWeight = FontWeight.SemiBold),
            color = headingColor,
            modifier = Modifier.fillMaxWidth(),
        )
        if (block.level <= 2) {
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

@Composable
private fun MarkdownBlockquote(
    block: ChatMarkdownBlock.Blockquote,
    baseStyle: TextStyle,
    tokens: WhistlTokens,
    listDepth: Int,
) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val stroke = 3.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - stroke / 2f else stroke / 2f
                drawLine(
                    color = outline,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = stroke,
                )
            }
            .padding(start = 12.dp),
    ) {
        MarkdownBlocks(
            blocks = block.blocks,
            baseStyle = baseStyle,
            baseColor = tokens.muted,
            listDepth = listDepth,
        )
    }
}

@Composable
private fun MarkdownList(
    block: ChatMarkdownBlock.ListBlock,
    baseStyle: TextStyle,
    baseColor: Color,
    tokens: WhistlTokens,
    listDepth: Int,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        block.items.forEachIndexed { index, item ->
            Row(modifier = Modifier.fillMaxWidth()) {
                if (item.checked != null) {
                    Box(
                        modifier = Modifier
                            .widthIn(min = LIST_MARKER_WIDTH)
                            .padding(top = 3.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        val boxShape = RoundedCornerShape(4.dp)
                        if (item.checked) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(boxShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .border(1.5.dp, MaterialTheme.colorScheme.outline, boxShape),
                            )
                        }
                    }
                } else {
                    val marker = if (block.ordered) {
                        "${block.start + index}. " // i18n-ok: markdown ordered list marker
                    } else {
                        when (listDepth % 3) {
                            0 -> "• " // i18n-ok: markdown list bullet
                            1 -> "◦ " // i18n-ok: markdown list bullet
                            else -> "▪ " // i18n-ok: markdown list bullet
                        }
                    }
                    Text(
                        text = marker,
                        style = baseStyle,
                        fontFamily = WhistlMono,
                        color = tokens.muted,
                        softWrap = false,
                        modifier = Modifier.widthIn(min = LIST_MARKER_WIDTH),
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    MarkdownBlocks(
                        blocks = item.blocks,
                        baseStyle = baseStyle,
                        baseColor = baseColor,
                        listDepth = listDepth + 1,
                    )
                }
            }
        }
    }
}

private class TableGridGeometry {
    var colLefts: IntArray = IntArray(0)
    var rowTops: IntArray = IntArray(0)
    var headerHeight: Int = 0
}

@Composable
private fun MarkdownTable(
    table: ChatMarkdownBlock.Table,
    baseStyle: TextStyle,
    baseColor: Color,
    tokens: WhistlTokens,
    linkColor: Color,
) {
    val colCount = table.alignments.size.coerceAtLeast(1)
    val rowCount = 1 + table.rows.size
    val density = LocalDensity.current
    val minColPx = with(density) { TABLE_MIN_COL_WIDTH.roundToPx() }
    val maxColPx = with(density) { TABLE_MAX_COL_WIDTH.roundToPx() }
    val shape = RoundedCornerShape(MARKDOWN_CARD_RADIUS)
    val outline = MaterialTheme.colorScheme.outlineVariant
    val headerBg = tokens.field
    val geometry = remember { TableGridGeometry() }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val viewportWidthPx = constraints.maxWidth
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(1.dp, outline, shape)
                .horizontalScroll(rememberScrollState()),
        ) {
            Layout(
                modifier = Modifier.drawBehind {
                    val stroke = 1.dp.toPx()
                    if (geometry.headerHeight > 0) {
                        drawRect(
                            color = headerBg,
                            topLeft = Offset.Zero,
                            size = Size(size.width, geometry.headerHeight.toFloat()),
                        )
                    }
                    for (r in 1 until geometry.rowTops.size) {
                        val y = geometry.rowTops[r].toFloat()
                        drawLine(
                            color = outline,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = stroke,
                        )
                    }
                    for (c in 1 until geometry.colLefts.size) {
                        val x = geometry.colLefts[c].toFloat()
                        drawLine(
                            color = outline,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = stroke,
                        )
                    }
                },
                content = {
                    // Row 0: headers
                    for (c in 0 until colCount) {
                        val spans = table.headers.getOrElse(c) { emptyList() }
                        TableCell(
                            spans = spans,
                            alignment = table.alignments.getOrElse(c) { ChatTableAlignment.Left },
                            style = baseStyle.copy(fontWeight = FontWeight.SemiBold),
                            color = baseColor,
                            tokens = tokens,
                            linkColor = linkColor,
                        )
                    }
                    // Rows 1..N: body
                    table.rows.forEach { row ->
                        for (c in 0 until colCount) {
                            val spans = row.getOrElse(c) { emptyList() }
                            TableCell(
                                spans = spans,
                                alignment = table.alignments.getOrElse(c) { ChatTableAlignment.Left },
                                style = baseStyle,
                                color = baseColor,
                                tokens = tokens,
                                linkColor = linkColor,
                            )
                        }
                    }
                },
            ) { measurables, _ ->
                val naturalWidths = IntArray(colCount) { c ->
                    var maxW = minColPx
                    for (r in 0 until rowCount) {
                        val w = measurables[r * colCount + c].maxIntrinsicWidth(Constraints.Infinity)
                        if (w > maxW) maxW = w
                    }
                    maxW.coerceIn(minColPx, maxColPx)
                }
                val sumNatural = naturalWidths.sum()
                val colWidths = if (viewportWidthPx != Constraints.Infinity && sumNatural < viewportWidthPx && sumNatural > 0) {
                    val extra = viewportWidthPx - sumNatural
                    var distributed = 0
                    IntArray(colCount) { c ->
                        if (c == colCount - 1) {
                            naturalWidths[c] + (extra - distributed)
                        } else {
                            val share = (extra.toLong() * naturalWidths[c] / sumNatural).toInt()
                            distributed += share
                            naturalWidths[c] + share
                        }
                    }
                } else {
                    naturalWidths
                }

                val rowHeights = IntArray(rowCount)
                val grid = Array<Array<Placeable?>>(rowCount) { arrayOfNulls(colCount) }
                for (r in 0 until rowCount) {
                    var maxH = 0
                    for (c in 0 until colCount) {
                        val p = measurables[r * colCount + c].measure(
                            Constraints(minWidth = colWidths[c], maxWidth = colWidths[c]),
                        )
                        grid[r][c] = p
                        if (p.height > maxH) maxH = p.height
                    }
                    rowHeights[r] = maxH
                }

                val colLefts = IntArray(colCount)
                var xCursor = 0
                for (c in 0 until colCount) {
                    colLefts[c] = xCursor
                    xCursor += colWidths[c]
                }
                val rowTops = IntArray(rowCount)
                var yCursor = 0
                for (r in 0 until rowCount) {
                    rowTops[r] = yCursor
                    yCursor += rowHeights[r]
                }

                geometry.colLefts = colLefts
                geometry.rowTops = rowTops
                geometry.headerHeight = rowHeights.firstOrNull() ?: 0

                layout(width = xCursor, height = yCursor) {
                    for (r in 0 until rowCount) {
                        for (c in 0 until colCount) {
                            grid[r][c]?.placeRelative(x = colLefts[c], y = rowTops[r])
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableCell(
    spans: List<ChatMarkdownSpan>,
    alignment: ChatTableAlignment,
    style: TextStyle,
    color: Color,
    tokens: WhistlTokens,
    linkColor: Color,
) {
    val textAlign = when (alignment) {
        ChatTableAlignment.Left -> TextAlign.Start
        ChatTableAlignment.Center -> TextAlign.Center
        ChatTableAlignment.Right -> TextAlign.End
    }
    Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
        Text(
            text = annotatedMarkdown(spans, tokens, linkColor),
            style = style.copy(textAlign = textAlign),
            color = color,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MarkdownImageCard(
    block: ChatMarkdownBlock.Image,
    baseColor: Color,
    tokens: WhistlTokens,
) {
    val shape = RoundedCornerShape(MARKDOWN_CARD_RADIUS)
    val label = stringResource(R.string.agent_chat_image_attachment)
    val displayAlt = block.alt.ifBlank { block.src.substringAfterLast('/').ifBlank { block.src } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.field)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tokens.muted,
        )
        Text(
            text = displayAlt,
            style = MaterialTheme.typography.bodyMedium,
            color = baseColor,
        )
        Text(
            text = block.src,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = WhistlMono,
            color = tokens.muted,
        )
    }
}

/**
 * A fenced code block with its own discreet surface, soft corners, optional language header, and horizontal scroll so
 * long lines never wrap away or truncate characters.
 */
@Composable
internal fun CodeBlockCard(text: String, language: String?) {
    val tokens = LocalWhistlTokens.current
    val shape = RoundedCornerShape(CHAT_CODE_RADIUS)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.field)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        if (!language.isNullOrBlank()) {
            Text(
                text = language,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = WhistlMono,
                color = tokens.muted,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = WhistlMono,
                color = MaterialTheme.colorScheme.onSurface,
                softWrap = false,
            )
        }
    }
}

/** Builds the styled text of one paragraph, heading, or table cell from its parsed spans. */
internal fun annotatedMarkdown(
    spans: List<ChatMarkdownSpan>,
    tokens: WhistlTokens,
    linkColor: Color,
): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        val baseStyle = SpanStyle(
            fontWeight = if (span.bold) FontWeight.Bold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            textDecoration = if (span.strikethrough) TextDecoration.LineThrough else null,
            fontFamily = if (span.code) WhistlMono else null,
            background = if (span.code) tokens.field else Color.Unspecified,
        )
        val url = span.linkUrl
        if (url != null) {
            val linkDecoration = if (span.strikethrough) {
                TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            } else {
                TextDecoration.Underline
            }
            withLink(
                LinkAnnotation.Url(
                    url = url,
                    styles = TextLinkStyles(
                        style = baseStyle.copy(
                            color = linkColor,
                            textDecoration = linkDecoration,
                        ),
                    ),
                ),
            ) {
                append(span.text)
            }
        } else {
            withStyle(baseStyle) { append(span.text) }
        }
    }
}
