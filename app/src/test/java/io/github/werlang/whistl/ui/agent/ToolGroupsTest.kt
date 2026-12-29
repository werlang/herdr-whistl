package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatFileChange
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatNoticeKind
import io.github.werlang.whistl.core.chat.ChatNoticeLevel
import io.github.werlang.whistl.core.chat.ChatQuestionStatus
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grouping of tool calls and thoughts, its summary, and the anchor over grouped rows (SPEC §2.5). */
class ToolGroupsTest {
    private fun tool(
        id: Long,
        action: ChatToolAction = ChatToolAction.Command,
        status: ChatToolStatus = ChatToolStatus.Done,
        vararg files: String,
    ) = ChatItem.Tool(id, "t$id", "tool", "subject $id", "", status, action, files.map { ChatFileChange(it, 1, 0) })

    private fun ChatBlocks.flat(): List<ChatItem> = blocks.flatMap {
        when (it) {
            is ChatBlock.Single -> listOf(it.item)
            is ChatBlock.Group -> it.members
        }
    }

    @Test
    fun aRunOfTwoIsAGroupAnythingElseEndsItAndNothingIsLost() {
        val breakers = listOf(
            ChatItem.Assistant(10, "a"),
            ChatItem.User(11, "u"),
            ChatItem.Question(12, "q", emptyList(), ChatQuestionStatus.Answered),
            ChatItem.Notice(13, ChatNoticeLevel.Info, ChatNoticeKind.Compacted),
        )
        val items = buildList {
            add(tool(1))
            breakers.forEachIndexed { index, item ->
                add(item)
                add(tool(100L + index * 2))
                add(ChatItem.Thought(101L + index * 2, "why"))
            }
        }
        val blocks = chatBlocks(items)
        assertEquals("nothing may be lost or reordered", items, blocks.flat())
        assertEquals("a run of one keeps its own row", ChatBlock.Single(items[0]), blocks.blocks[0])
        assertEquals(listOf(2, 2, 2, 2), blocks.blocks.filterIsInstance<ChatBlock.Group>().map { it.members.size })
    }

    @Test
    fun theSummaryNamesTwoActionsByPriorityInTranscriptOrder() {
        val done = summarizeToolGroup(
            listOf(
                tool(1, ChatToolAction.Read), tool(2, ChatToolAction.Read), tool(3, ChatToolAction.Plan),
                tool(4, ChatToolAction.Edit, ChatToolStatus.Done, "a.kt", "b.kt"),
                tool(5, ChatToolAction.Edit, ChatToolStatus.Failed, "a.kt"),
                tool(6), ChatItem.Thought(7, "why"),
            ),
        )
        // Edits count distinct files, and the plan and both reads are left for the count.
        assertEquals(
            listOf(ToolGroupClause(ChatToolAction.Edit, 2, false), ToolGroupClause(ChatToolAction.Command, 1, false)),
            done.clauses,
        )
        assertEquals(3, done.others)
        assertEquals(6, done.tools)
        assertEquals(1, done.failed)
        assertNull(done.action)
        assertNull(done.activity)

        // What runs now always makes the sentence, even at the lowest priority.
        val live = summarizeToolGroup(listOf(tool(1), tool(2, ChatToolAction.Edit), tool(3, ChatToolAction.Plan, ChatToolStatus.Running)))
        assertEquals(listOf(ChatToolAction.Command, ChatToolAction.Plan), live.clauses.map { it.action })
        assertEquals(listOf(false, true), live.clauses.map { it.live })
        assertEquals("subject 3", live.activity)
        assertTrue(live.running)
    }

    @Test
    fun anOpenGroupStaysOpenWhenAPageOrANewCallExtendsIt() {
        val rows = chatRows(chatBlocks(listOf(tool(1), tool(2), tool(3), tool(4))), open = setOf(2L, 3L))
        assertEquals(listOf("chat-group-1", "chat-item-1", "chat-item-2", "chat-item-3", "chat-item-4"), rows.map { it.key })
        assertEquals("an open group's member is its own row", 3, rows.indexOfItem(3))
        assertEquals("a closed group holds its members", 0, chatRows(chatBlocks(listOf(tool(1), tool(2))), emptySet()).indexOfItem(2))
    }

    @Test
    fun theAnchorAsksOnlyWhenTheListCannotFollowByItself() {
        fun reply(id: Long) = ChatItem.Assistant(id, "r$id")
        fun rows(items: List<ChatItem>) = chatRows(chatBlocks(items), emptySet())
        val page = (1000L until 1100L).map { reply(it) }
        val before = rows(listOf(reply(1), reply(2)))
        assertNull(chatAnchor(before, rows(page + reply(1) + reply(2)), 1, 7, emptyList()))
        assertEquals(ChatAnchor(102, 7), chatAnchor(before, rows(listOf(reply(999)) + page + reply(1) + reply(2)), 1, 7, emptyList()))

        // The page ends in calls that join the group being read: its key changes and its height does not.
        val group = rows(listOf(tool(1), tool(2), reply(3)))
        assertEquals(ChatAnchor(1, 7), chatAnchor(group, rows(listOf(reply(8), tool(9), tool(1), tool(2), reply(3))), 0, 7, emptyList()))
        // A single call cut by the edge becomes a shorter group, so the row under it is held.
        val single = rows(listOf(tool(1), reply(3)))
        assertEquals(ChatAnchor(2, -40), chatAnchor(single, rows(listOf(reply(8), tool(9), tool(1), reply(3))), 0, 20, listOf(0 to -20, 1 to 40)))
    }
}
