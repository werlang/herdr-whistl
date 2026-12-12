package io.github.werlang.whistl.ui.agent

import androidx.annotation.StringRes
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus

/**
 * The words for one tool call: its action in the past tense once it ended, in the present while it runs ("Ran 1 command",
 * "Running 1 command"), in the mod's singular forms. A row is one call, so only an edit has a count that varies (the files
 * it changes); every other action is a plain string.
 *
 * @property res a plural resource when [count] is set, a string resource otherwise.
 * @property count the files an edit changes, or `null`.
 */
data class ToolActionLabel(val res: Int, val count: Int?)

/** The label of [item]. */
fun toolActionLabel(item: ChatItem.Tool): ToolActionLabel {
    val live = item.status == ChatToolStatus.Running
    return when (item.action) {
        ChatToolAction.Edit -> ToolActionLabel(
            if (live) R.plurals.agent_chat_action_edit_live else R.plurals.agent_chat_action_edit_done,
            maxOf(1, item.changes.size),
        )
        else -> ToolActionLabel(actionStringRes(item.action, live), null)
    }
}

@StringRes
private fun actionStringRes(action: ChatToolAction, live: Boolean): Int = when (action) {
    ChatToolAction.Read -> if (live) R.string.agent_chat_action_read_live else R.string.agent_chat_action_read_done
    ChatToolAction.List -> if (live) R.string.agent_chat_action_list_live else R.string.agent_chat_action_list_done
    ChatToolAction.Command -> if (live) R.string.agent_chat_action_command_live else R.string.agent_chat_action_command_done
    ChatToolAction.CodeSearch -> if (live) R.string.agent_chat_action_code_search_live else R.string.agent_chat_action_code_search_done
    ChatToolAction.Search -> if (live) R.string.agent_chat_action_search_live else R.string.agent_chat_action_search_done
    ChatToolAction.Agent -> if (live) R.string.agent_chat_action_agent_live else R.string.agent_chat_action_agent_done
    ChatToolAction.Plan -> if (live) R.string.agent_chat_action_plan_live else R.string.agent_chat_action_plan_done
    ChatToolAction.Edit, ChatToolAction.Other ->
        if (live) R.string.agent_chat_action_other_live else R.string.agent_chat_action_other_done
}
