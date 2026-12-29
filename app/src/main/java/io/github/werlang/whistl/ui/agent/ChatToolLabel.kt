package io.github.werlang.whistl.ui.agent

import androidx.annotation.PluralsRes
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus

/**
 * The words for an action: the past tense once it ended, the present while it runs ("Ran 1 command", "Running 3
 * commands"). A row and a group's summary share them.
 *
 * @property res the plural resource.
 * @property count how many calls, or how many files for an edit.
 */
data class ToolActionLabel(@param:PluralsRes val res: Int, val count: Int)

/** The label of one call: only an edit has a count that varies, the files it changes. */
fun toolActionLabel(item: ChatItem.Tool): ToolActionLabel = toolActionLabel(
    action = item.action,
    count = if (item.action == ChatToolAction.Edit) maxOf(1, item.changes.size) else 1,
    live = item.status == ChatToolStatus.Running,
)

/** The label of [count] operations of one [action]. */
fun toolActionLabel(action: ChatToolAction, count: Int, live: Boolean): ToolActionLabel =
    ToolActionLabel(actionPluralRes(action, live), count)

@PluralsRes
private fun actionPluralRes(action: ChatToolAction, live: Boolean): Int = when (action) {
    ChatToolAction.Edit -> if (live) R.plurals.agent_chat_action_edit_live else R.plurals.agent_chat_action_edit_done
    ChatToolAction.Read -> if (live) R.plurals.agent_chat_action_read_live else R.plurals.agent_chat_action_read_done
    ChatToolAction.List -> if (live) R.plurals.agent_chat_action_list_live else R.plurals.agent_chat_action_list_done
    ChatToolAction.Command -> if (live) R.plurals.agent_chat_action_command_live else R.plurals.agent_chat_action_command_done
    ChatToolAction.CodeSearch -> if (live) R.plurals.agent_chat_action_code_search_live else R.plurals.agent_chat_action_code_search_done
    ChatToolAction.Search -> if (live) R.plurals.agent_chat_action_search_live else R.plurals.agent_chat_action_search_done
    ChatToolAction.Agent -> if (live) R.plurals.agent_chat_action_agent_live else R.plurals.agent_chat_action_agent_done
    ChatToolAction.Plan -> if (live) R.plurals.agent_chat_action_plan_live else R.plurals.agent_chat_action_plan_done
    ChatToolAction.Other -> if (live) R.plurals.agent_chat_action_other_live else R.plurals.agent_chat_action_other_done
}
