package io.github.werlang.whistl.ui.agent

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import io.github.werlang.whistl.ui.theme.WhistlMono

/** The test tag prefix of a group's header; its first member's item id follows it. */
const val AGENT_CHAT_GROUP_TAG: String = "agent-chat-group-"

/** One turn of the icon of a group whose tool still runs, in milliseconds. */
private const val GROUP_SPIN_MS: Int = 1_200

/**
 * What the reader opened, by item id. It lives above the list, so a row scrolled away and back, a page that extends a
 * group and a new call all find it as it was left.
 */
internal class ChatExpansion {
    /** The ids that are open. */
    var open by mutableStateOf(emptySet<Long>())
        private set

    /** Opens or closes one row. */
    fun toggle(id: Long) {
        open = if (id in open) open - id else open + id
    }

    /** Opens or closes a whole group. Every member is recorded, so losing some of them to a trim does not close it. */
    fun toggle(group: ChatBlock.Group) {
        val ids = group.members.map { it.id }
        open = if (ids.any { it in open }) open - ids.toSet() else open + ids
    }

    /** Forgets everything: another conversation may reuse the ids. */
    fun clear() {
        open = emptySet()
    }
}

/**
 * A run of tool calls and thoughts on one 48 dp line: what they did, how many failed, what runs now, and how many calls
 * there are. A tap shows each one under it.
 */
@Composable
internal fun ToolGroupRow(group: ChatBlock.Group, open: Boolean, onToggle: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    val summary = group.summary
    val sentence = toolGroupSentence(summary)
    val failed = if (summary.failed > 0) {
        pluralStringResource(R.plurals.agent_chat_group_failed, summary.failed, summary.failed)
    } else {
        null
    }
    val tools = if (summary.tools > 0) pluralStringResource(R.plurals.agent_chat_group_tools, summary.tools, summary.tools) else null
    val line = summary.activity?.let { stringResource(R.string.agent_chat_group_activity, sentence, it.lineSequence().first()) } ?: sentence
    val description = listOfNotNull(line, failed, tools).joinToString(", ") // i18n-ok: a list separator, not a word
    val state = stringResource(if (open) R.string.agent_chat_group_open else R.string.agent_chat_group_closed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics {
                contentDescription = description
                stateDescription = state
            }
            .testTag(AGENT_CHAT_GROUP_TAG + group.members.first().id)
            .heightIn(min = MinTouchTarget)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (summary.running) {
            SpinningIcon()
        } else {
            Icon(groupIcon(summary), contentDescription = null, tint = tokens.muted, modifier = Modifier.size(16.dp))
        }
        Text(
            // One text, so the activity takes whatever the summary leaves and the line never wraps.
            text = buildAnnotatedString {
                append(line)
                addStyle(SpanStyle(color = tokens.muted), sentence.length.coerceAtMost(line.length), line.length)
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (summary.running) tokens.working else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (failed != null) {
            val error = MaterialTheme.colorScheme.error
            Text(
                text = failed,
                style = MaterialTheme.typography.labelSmall,
                color = error,
                maxLines = 1,
                modifier = Modifier
                    .border(1.dp, error.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        if (summary.tools > 0) {
            Text(
                text = summary.tools.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = WhistlMono,
                color = tokens.muted,
                maxLines = 1,
                modifier = Modifier
                    .background(tokens.field, RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        Icon(
            imageVector = if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = tokens.muted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** The sentence of a group: at most two actions and how many more there were, or how many thoughts when it has no call. */
@Composable
internal fun toolGroupSentence(summary: ToolGroupSummary): String {
    if (summary.tools == 0) return pluralStringResource(R.plurals.agent_chat_group_thoughts, summary.thoughts, summary.thoughts)
    val locale = LocalLocale.current.platformLocale
    val clauses = summary.clauses.mapIndexed { index, clause ->
        val label = toolActionLabel(clause.action, clause.count, clause.live)
        val words = pluralStringResource(label.res, label.count, label.count)
        if (index == 0) words else words.replaceFirstChar { it.lowercase(locale) }
    }
    val others = summary.others
    return when {
        clauses.size == 1 && others == 0 -> clauses[0]
        clauses.size == 1 -> pluralStringResource(R.plurals.agent_chat_group_more, others, others, clauses[0])
        others == 0 -> stringResource(R.string.agent_chat_group_two, clauses[0], clauses[1])
        else -> pluralStringResource(R.plurals.agent_chat_group_two_more, others, others, clauses[0], clauses[1])
    }
}

/** The icon for what every call of the group did; a mixed group has the generic tool. */
private fun groupIcon(summary: ToolGroupSummary): ImageVector = when (summary.action) {
    ChatToolAction.Read -> Icons.AutoMirrored.Filled.List
    ChatToolAction.List -> Icons.Default.Menu
    ChatToolAction.Edit -> Icons.Default.Edit
    ChatToolAction.Command -> Icons.Default.PlayArrow
    ChatToolAction.CodeSearch, ChatToolAction.Search -> Icons.Default.Search
    ChatToolAction.Agent -> Icons.Default.Person
    ChatToolAction.Plan -> Icons.Default.CheckCircle
    ChatToolAction.Other -> Icons.Default.Build
    null -> if (summary.tools == 0) Icons.Default.Info else Icons.Default.Build
}

@Composable
private fun SpinningIcon() {
    val turn = rememberInfiniteTransition(label = "group") // i18n-ok: an animation label for tooling
        .animateFloat(0f, 360f, infiniteRepeatable(tween(GROUP_SPIN_MS, easing = LinearEasing)), label = "turn") // i18n-ok: same
    Icon(
        imageVector = Icons.Default.Refresh,
        contentDescription = null,
        tint = LocalWhistlTokens.current.working,
        // Read in the layer, so a turn redraws the icon without recomposing the row.
        modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = turn.value },
    )
}

/**
 * The indent and the edge of an open group's member. Each member is a row of the list, so the edge also covers the gap
 * above it and reads as one line.
 */
@Composable
internal fun Modifier.groupMember(gap: Dp): Modifier {
    val colour = MaterialTheme.colorScheme.outlineVariant
    return padding(start = 14.dp)
        .drawBehind {
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width else 0f
            drawLine(colour, Offset(x, -gap.toPx()), Offset(x, size.height), strokeWidth = 2.dp.toPx())
        }
        .padding(start = 10.dp)
}
