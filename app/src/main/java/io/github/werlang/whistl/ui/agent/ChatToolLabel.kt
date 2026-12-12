package io.github.werlang.whistl.ui.agent

import androidx.annotation.PluralsRes
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus

/**
 * The words for one tool call: its action in the past tense once it ended, in the present while it runs ("Ran 1 command",
 * "Running 1 command"), as the mod's group headers say it. An edit counts the files it changes.
 *
 * @return the plural resource and its count.
 */
fun toolActionLabel(item: ChatItem.Tool): Pair<Int, Int> {
    val live = item.status == ChatToolStatus.Running
    val count = if (item.action == ChatToolAction.Edit) maxOf(1, item.changes.size) else 1
    return actionLabelRes(item.action, live) to count
}

@PluralsRes
private fun actionLabelRes(action: ChatToolAction, live: Boolean): Int = when (action) {
    ChatToolAction.Read -> if (live) R.plurals.agent_chat_action_read_live else R.plurals.agent_chat_action_read_done
    ChatToolAction.List -> if (live) R.plurals.agent_chat_action_list_live else R.plurals.agent_chat_action_list_done
    ChatToolAction.Edit -> if (live) R.plurals.agent_chat_action_edit_live else R.plurals.agent_chat_action_edit_done
    ChatToolAction.Command -> if (live) R.plurals.agent_chat_action_command_live else R.plurals.agent_chat_action_command_done
    ChatToolAction.CodeSearch -> if (live) R.plurals.agent_chat_action_code_search_live else R.plurals.agent_chat_action_code_search_done
    ChatToolAction.Search -> if (live) R.plurals.agent_chat_action_search_live else R.plurals.agent_chat_action_search_done
    ChatToolAction.Agent -> if (live) R.plurals.agent_chat_action_agent_live else R.plurals.agent_chat_action_agent_done
    ChatToolAction.Plan -> if (live) R.plurals.agent_chat_action_plan_live else R.plurals.agent_chat_action_plan_done
    ChatToolAction.Other -> if (live) R.plurals.agent_chat_action_other_live else R.plurals.agent_chat_action_other_done
}
