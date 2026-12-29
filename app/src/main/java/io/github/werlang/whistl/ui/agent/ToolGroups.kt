package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus

/** A run of tool calls and thoughts becomes one group from this many members; a single one keeps its own row. */
private const val GROUP_MIN_MEMBERS: Int = 2

/** How many actions a group's summary names before it counts the rest (the agent-chat mod's `summarizeToolGroup`). */
private const val SUMMARY_CLAUSES: Int = 2

/** A stretch of the conversation the screen draws as one unit. */
sealed interface ChatBlock {
    /** An item with its own row. */
    data class Single(val item: ChatItem) : ChatBlock

    /**
     * Consecutive [ChatItem.Tool] and [ChatItem.Thought] items, in transcript order.
     *
     * @property summary what the one-line header says, computed with the group so drawing it costs nothing.
     */
    data class Group(val members: List<ChatItem>, val summary: ToolGroupSummary) : ChatBlock
}

/**
 * A window and its grouping, kept together so the screen can tell a grouping that belongs to other items.
 *
 * @property items the window.
 * @property blocks the same items, all of them and in the same order.
 */
data class ChatBlocks(val items: List<ChatItem>, val blocks: List<ChatBlock>)

/**
 * One clause of a summary: "Ran 3 commands".
 *
 * @property count the calls, or the distinct files for an edit.
 * @property live whether a call of this action still runs, which puts the clause in the present tense.
 */
data class ToolGroupClause(val action: ChatToolAction, val count: Int, val live: Boolean)

/**
 * What a collapsed group says.
 *
 * @property clauses at most two actions, in transcript order: the running ones first, then commands, edits and agents.
 * @property others the calls no clause covers.
 * @property tools how many calls the group has.
 * @property thoughts how many thoughts it has; the header names them only when there is no call.
 * @property failed how many calls failed.
 * @property action the action every call shares, or `null` when they differ or there is no call.
 * @property activity the subject of the newest call still running, or `null` when none runs.
 */
data class ToolGroupSummary(
    val clauses: List<ToolGroupClause>,
    val others: Int,
    val tools: Int,
    val thoughts: Int,
    val failed: Int,
    val action: ChatToolAction?,
    val running: Boolean,
    val activity: String?,
)

/**
 * Groups each run of tool calls and thoughts. Any other item ends the run, so a reply, a prompt, a question or a notice is
 * never folded away.
 *
 * @param items the window.
 */
fun chatBlocks(items: List<ChatItem>): ChatBlocks {
    val blocks = ArrayList<ChatBlock>()
    var run = ArrayList<ChatItem>()
    fun endRun() {
        if (run.size >= GROUP_MIN_MEMBERS) {
            blocks += ChatBlock.Group(run, summarizeToolGroup(run))
            run = ArrayList()
        } else {
            run.forEach { blocks += ChatBlock.Single(it) }
            run.clear()
        }
    }
    for (item in items) {
        if (item is ChatItem.Tool || item is ChatItem.Thought) {
            run += item
        } else {
            endRun()
            blocks += ChatBlock.Single(item)
        }
    }
    endRun()
    return ChatBlocks(items, blocks)
}

/** Summarizes a group as the agent-chat mod does, leaving the words to the screen. */
fun summarizeToolGroup(members: List<ChatItem>): ToolGroupSummary {
    val tools = members.filterIsInstance<ChatItem.Tool>()
    // A linked map keeps the order in which the actions first appeared.
    val byAction = tools.groupBy { it.action }
    val selected = byAction.entries.withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<Map.Entry<ChatToolAction, List<ChatItem.Tool>>>> { it.value.value.anyRunning() }
                .thenBy { summaryPriority(it.value.key) }
                .thenBy { it.index },
        )
        .take(SUMMARY_CLAUSES)
        .sortedBy { it.index }
        .map { it.value }
    return ToolGroupSummary(
        clauses = selected.map { (action, calls) -> ToolGroupClause(action, actionCount(action, calls), calls.anyRunning()) },
        others = tools.size - selected.sumOf { it.value.size },
        tools = tools.size,
        thoughts = members.size - tools.size,
        failed = tools.count { it.status == ChatToolStatus.Failed },
        action = byAction.keys.singleOrNull(),
        running = tools.anyRunning(),
        activity = tools.lastOrNull { it.status == ChatToolStatus.Running }?.let { it.title ?: it.name },
    )
}

private fun List<ChatItem.Tool>.anyRunning(): Boolean = any { it.status == ChatToolStatus.Running }

/** Edits count the distinct files they name, and one more for each edit that names none; anything else counts calls. */
private fun actionCount(action: ChatToolAction, calls: List<ChatItem.Tool>): Int =
    if (action != ChatToolAction.Edit) {
        calls.size
    } else {
        calls.flatMap { it.changedFiles }.distinct().size + calls.count { it.changes.isEmpty() }
    }

/** What changed something outranks what only looked; the rest comes last. */
private fun summaryPriority(action: ChatToolAction): Int = when (action) {
    ChatToolAction.Command, ChatToolAction.Edit, ChatToolAction.Agent -> 0
    ChatToolAction.Read, ChatToolAction.List, ChatToolAction.CodeSearch, ChatToolAction.Search -> 1
    ChatToolAction.Plan, ChatToolAction.Other -> 2
}

/** One row of the chat list. Every scroll index counts these, never the items. */
internal sealed interface ChatRow {
    /** The lazy-list key. */
    val key: String

    /** An item on its own, or one member of an open group. */
    data class Item(val item: ChatItem, val member: Boolean = false) : ChatRow {
        override val key: String = "chat-item-${item.id}" // i18n-ok: a lazy-list key, not user-visible
    }

    /** A group's header. An open group's members follow as rows of their own, so a long one composes only what shows. */
    data class Group(val group: ChatBlock.Group, val open: Boolean) : ChatRow {
        override val key: String = "chat-group-${group.members.first().id}" // i18n-ok: a lazy-list key, not user-visible
    }
}

/**
 * The rows of the list.
 *
 * @param open the ids of members whose group is open; one is enough, so a group stays open when a page or a new call
 *   extends it.
 */
internal fun chatRows(blocks: ChatBlocks, open: Set<Long>): List<ChatRow> = buildList {
    for (block in blocks.blocks) {
        when (block) {
            is ChatBlock.Single -> add(ChatRow.Item(block.item))
            is ChatBlock.Group -> {
                val expanded = open.isNotEmpty() && block.members.any { it.id in open }
                add(ChatRow.Group(block, expanded))
                if (expanded) block.members.forEach { add(ChatRow.Item(it, member = true)) }
            }
        }
    }
}

/** The row that shows the item: its own, or the header of the closed group that holds it. -1 when it is not loaded. */
internal fun List<ChatRow>.indexOfItem(id: Long): Int = indexOfFirst { row ->
    when (row) {
        is ChatRow.Item -> row.item.id == id
        is ChatRow.Group -> !row.open && row.group.members.any { it.id == id }
    }
}
