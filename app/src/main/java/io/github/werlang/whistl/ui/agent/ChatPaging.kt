package io.github.werlang.whistl.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens
import kotlin.math.abs

/** The test tag of the notice over the top of the chat list: loading earlier messages, or Retry. */
const val AGENT_CHAT_EARLIER_TAG: String = "agent-chat-earlier"

/** The test tag of the notice over the bottom of a history window: loading newer messages, or Retry. */
const val AGENT_CHAT_LATER_TAG: String = "agent-chat-later"

/** The test tag of the notice of a jump to a prompt that is not loaded. */
const val AGENT_CHAT_SEEK_TAG: String = "agent-chat-seek"

/** A page is asked for this many viewports before the edge of the loaded window. */
internal const val CHAT_PAGE_AHEAD_VIEWPORTS: Float = 1.5f

/** The most pages one scroll of the user loads in a row, in the direction it goes. */
internal const val CHAT_PAGES_PER_GESTURE: Int = 8

/** The most pages loaded with no scroll at all: enough to fill the screen when a conversation opens. */
internal const val CHAT_PAGES_UNASKED: Int = 3

/** How far a `LazyColumn` surely follows a row by its key: it looks about a hundred rows around the old index. */
private const val LAZY_KEY_REACH: Int = 100

/** Which way the user moves through the conversation. */
internal enum class ChatPageWay { Earlier, Later }

/**
 * How many pages may still load without the user doing anything, and which way. Every scroll of theirs renews it, so
 * holding the top of the list never walks a long session by itself, and a jump to a prompt loads nothing until they move.
 * What a gesture did not use ends with it: a page it did not need then must not leave the live tail later.
 *
 * Pages load only the way of the last scroll. A window at its caps may fit the screen, so both of its edges are near at
 * once; loading at both would make each page drop what the other one brought.
 */
internal class ChatPageBudget {
    /** The way of the gesture whose pages may still load, or `null` without one: then only earlier pages fill the screen. */
    var way: ChatPageWay? by mutableStateOf(null)
        private set

    /** Whether the current gesture moved already, and how far it went against [way]. */
    private var moved: Boolean by mutableStateOf(false)
    private var turned: Float = 0f

    /** Changes at every gesture, so an effect that spent its pages looks again. */
    var gestures by mutableIntStateOf(0)
        private set
    private var earlier: Int = CHAT_PAGES_UNASKED
    private var later: Int = 0

    /** Whether the user let go of the list and the pages of that gesture may still load. */
    val chaining: Boolean get() = way != null && !moved

    /** The list rests, or a new drag took over: the next movement is another gesture. */
    fun rest() {
        moved = false
    }

    /**
     * The user asked the list to move, whether or not it could. The first movement of a gesture renews the pages, so none
     * loads before its way is known. A gesture that turns back counts the new way once it went further than a finger slips
     * while it rests.
     *
     * @param delta the movement in pixels; positive goes to earlier messages.
     * @param slop how far a finger may slip.
     */
    fun move(delta: Float, slop: Float) {
        if (delta == 0f) return
        val next = if (delta > 0f) ChatPageWay.Earlier else ChatPageWay.Later
        turned = if (next == way) 0f else turned + abs(delta)
        if (!moved) renew(next) else if (turned > slop) turn(next)
        moved = true
    }

    /** The user tapped Retry on the page that failed that way. */
    fun retry(failed: ChatPageWay) = renew(failed)

    private fun renew(next: ChatPageWay) {
        earlier = CHAT_PAGES_PER_GESTURE
        later = CHAT_PAGES_PER_GESTURE
        turn(next)
        gestures++
    }

    private fun turn(next: ChatPageWay) {
        way = next
        turned = 0f
    }

    /** Another conversation, or its live tail, is showing. */
    fun reset() {
        earlier = CHAT_PAGES_UNASKED
        later = 0
        way = null
    }

    /** Nothing more loads until the user moves: the window was placed at a prompt, or the last gesture needs no page. */
    fun hold() {
        earlier = 0
        later = 0
        way = null
    }

    /** @return whether one more earlier page may load, counting it. */
    fun takeEarlier(): Boolean = (earlier > 0).also { if (it) earlier-- }

    /** @return whether one more later page may load, counting it. */
    fun takeLater(): Boolean = (later > 0).also { if (it) later-- }
}

/** How much of the list is above the viewport, in viewports. Rows not laid out count as an average visible row. */
internal fun LazyListLayoutInfo.viewportsBefore(): Float {
    val first = visibleItemsInfo.firstOrNull() ?: return 0f
    return (first.index * averageRow() - first.offset) / viewportHeight()
}

/** How much of the list is below the viewport, in viewports. */
internal fun LazyListLayoutInfo.viewportsAfter(): Float {
    val last = visibleItemsInfo.lastOrNull() ?: return 0f
    val hidden = last.offset + last.size - (viewportEndOffset - afterContentPadding)
    return ((totalItemsCount - 1 - last.index) * averageRow() + hidden) / viewportHeight()
}

private fun LazyListLayoutInfo.averageRow(): Float =
    visibleItemsInfo.sumOf { it.size }.toFloat() / visibleItemsInfo.size + mainAxisItemSpacing

private fun LazyListLayoutInfo.viewportHeight(): Float =
    (viewportEndOffset - afterContentPadding - viewportStartOffset - beforeContentPadding).coerceAtLeast(1).toFloat()

/** Where the list must be put so that what is being read does not move. */
internal data class ChatAnchor(val index: Int, val scrollOffset: Int)

/**
 * Finds where the reading position went when the rows changed. A `LazyColumn` follows its first visible row by key, but
 * only when that key still exists and moved a short way: a long page, or a page that extends the group being read, would
 * leave it at the old index, over other messages.
 *
 * @param before the rows of the last layout.
 * @param after the rows of the next one.
 * @param first the first visible row of the last layout, and [offset] how much of it was scrolled away.
 * @param visible the index and the top of each row of the last layout.
 * @return the position to ask for, or `null` when the list resolves it by itself; asking then would only stop a fling.
 */
internal fun chatAnchor(
    before: List<ChatRow>,
    after: List<ChatRow>,
    first: Int,
    offset: Int,
    visible: List<Pair<Int, Int>>,
): ChatAnchor? {
    val row = before.getOrNull(first) ?: return null
    val byKey = after.indexOfFirst { it.key == row.key }
    if (byKey >= 0) return if (abs(byKey - first) <= LAZY_KEY_REACH) null else ChatAnchor(byKey, offset)
    val itemId = when (row) {
        is ChatRow.Item -> row.item.id
        is ChatRow.Group -> row.group.members.first().id
    }
    val holder = after.indexOfItem(itemId)
    // A closed group keeps its height whatever it gains, and a row whose top shows keeps that top. A row cut by the edge
    // that changed its height does not, so the next surviving row is held instead.
    val sameShape = if (row is ChatRow.Group) !row.open else offset == 0
    if (!sameShape || holder < 0) {
        for ((index, top) in visible) {
            if (index <= first) continue
            val key = before.getOrNull(index)?.key ?: continue
            val moved = after.indexOfFirst { it.key == key }
            if (moved >= 0) return ChatAnchor(moved, -top)
        }
    }
    return if (holder < 0) null else ChatAnchor(holder, offset)
}

/**
 * A page of history in flight, or the way to ask again for one that failed. It floats over the list, so it neither takes a
 * row nor moves what is being read.
 *
 * @param retryDescription what Retry does, for a screen reader.
 */
@Composable
internal fun ChatPageNotice(
    loading: Boolean,
    text: String,
    retryDescription: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (loading) {
        ChatPill(modifier) { ChatProgress(text) }
    } else {
        Box(
            modifier = modifier
                .heightIn(min = MinTouchTarget)
                .clickable(role = Role.Button, onClick = onRetry)
                .semantics { contentDescription = retryDescription },
            contentAlignment = Alignment.Center,
        ) {
            ChatPill {
                Text(
                    text = stringResource(R.string.agent_chat_retry),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * A jump to a prompt that is not loaded: in flight with Cancel, or failed with Retry. The prompt sheet and the list show
 * the same words.
 */
@Composable
internal fun ChatSeekNotice(failed: Boolean, onRetry: (() -> Unit)?, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    ChatPill(modifier.testTag(AGENT_CHAT_SEEK_TAG)) {
        if (failed) {
            Text(
                text = stringResource(R.string.agent_chat_outline_open_failed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                    Text(stringResource(R.string.agent_chat_retry))
                }
            }
        } else {
            ChatProgress(stringResource(R.string.agent_chat_outline_opening), Modifier.weight(1f, fill = false))
        }
        TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = MinTouchTarget)) {
            Text(stringResource(if (failed) R.string.agent_chat_outline_dismiss else R.string.agent_chat_outline_cancel))
        }
    }
}

@Composable
private fun ChatPill(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = LocalWhistlTokens.current.field,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** A small spinner and what it waits for. */
@Composable
internal fun ChatProgress(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        Text(text = text, style = MaterialTheme.typography.labelMedium, color = LocalWhistlTokens.current.muted)
    }
}
