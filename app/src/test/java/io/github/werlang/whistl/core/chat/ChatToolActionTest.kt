package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The harness-neutral tool action table and the per-turn change summary (SPEC §2.5). */
class ChatToolActionTest {
    private fun action(name: String, title: String? = null) = classifyTool(name, title = title).action

    @Test
    fun namesFromTheModTablesClassify() {
        assertEquals(ChatToolAction.List, action("ls"))
        assertEquals(ChatToolAction.List, action("LS"))
        assertEquals(ChatToolAction.Agent, action("task"))
        assertEquals(ChatToolAction.Plan, action("todowrite"))
        assertEquals(ChatToolAction.Plan, action("TodoWrite"))
        assertEquals(ChatToolAction.Edit, action("write_to_file"))
        assertEquals(ChatToolAction.CodeSearch, action("glob"))
        assertEquals(ChatToolAction.CodeSearch, action("file_search"))
        assertEquals(ChatToolAction.Search, action("read_url_content"))
        assertEquals(ChatToolAction.Read, action("view_file"))
        assertEquals(ChatToolAction.Command, action("Bash"))
        assertEquals(ChatToolAction.Other, action("mcp__linear__search_issues"))
    }

    @Test
    fun unknownNamesFallBackToTheTitle() {
        assertEquals(ChatToolAction.List, action("tool", "Listed 3 directories"))
        assertEquals(ChatToolAction.List, action("tool", "LS src"))
        assertEquals(ChatToolAction.CodeSearch, action("tool", "Searched code for foo"))
        assertEquals(ChatToolAction.CodeSearch, action("tool", "Glob **/*.kt"))
        assertEquals(ChatToolAction.Search, action("tool", "Searched the web 2 times"))
        assertEquals(ChatToolAction.Edit, action("tool", "Edit · src/a.kt"))
        assertEquals(ChatToolAction.Command, action("tool", "Ran npm test"))
        assertEquals(ChatToolAction.Other, action("tool", "Listing"))
        assertEquals(ChatToolAction.Other, action("tool"))
    }

    @Test
    fun aNamedTitleGivesAnEditItsFile() {
        assertEquals(listOf("src/a.kt"), classifyTool("tool", title = "Edit · src/a.kt").changedFiles)
        assertEquals(listOf("a.kt", "b.kt"), classifyTool("tool", title = "Edited 2 files (a.kt, b.kt)").changedFiles)
    }

    @Test
    fun editWithStringsCountsTwoAddedOneRemoved() {
        val input = Json.parseToJsonElement("""{"file_path":"src/a.js","old_string":"x\ny","new_string":"x\nz\nw"}""").jsonObject
        val (action, changes) = toolFacts("edit", input, "src/a.js")
        assertEquals(ChatToolAction.Edit, action)
        assertEquals(listOf(ChatFileChange("src/a.js", 2, 1)), changes)
    }

    @Test
    fun aToolBuiltWithoutInputStillClassifiesByName() {
        assertEquals(ChatToolAction.Command, ChatItem.Tool(1, null, "Bash", "ls", "", ChatToolStatus.Done).action)
    }

    @Test
    fun turnSummaryCountsTwoEditsAndLeavesTheFailedOneOut() {
        val items = listOf(
            ChatItem.User(1, "fix it"),
            ChatItem.Assistant(2, "Looking."),
            edit(3, "src/a.kt", 2, 1),
            edit(4, "src/b.kt", 0, 0),
            edit(5, "src/broken.kt", 9, 9).copy(status = ChatToolStatus.Failed),
            ChatItem.Tool(6, "t6", "Bash", "make", "", ChatToolStatus.Done),
            ChatItem.Assistant(7, "Done."),
            ChatItem.User(8, "thanks"),
            ChatItem.Assistant(9, "You're welcome."),
        )
        val out = withTurnChanges(items)
        val reply = out[6] as ChatItem.Assistant
        assertEquals(listOf("src/a.kt", "src/b.kt"), reply.changedFiles)
        assertEquals(ChangeTotals(files = 2, added = 2, removed = 1), changeTotals(reply.changes))
        assertEquals(ChatFileChange("src/b.kt", 0, 0), reply.changes[1])
        assertEquals(emptyList<ChatFileChange>(), (out[1] as ChatItem.Assistant).changes)
        assertEquals(emptyList<ChatFileChange>(), (out[8] as ChatItem.Assistant).changes)
        assertEquals(items.map { it.id }, out.map { it.id })
    }

    @Test
    fun theSummaryMovesToTheNewestReplyOfTheTurn() {
        val first = withTurnChanges(listOf(ChatItem.User(1, "go"), edit(2, "a.kt", 1, 0), ChatItem.Assistant(3, "one")))
        assertEquals(listOf("a.kt"), (first[2] as ChatItem.Assistant).changedFiles)
        val grown = withTurnChanges(first + ChatItem.Assistant(4, "two"))
        assertEquals(emptyList<String>(), (grown[2] as ChatItem.Assistant).changedFiles)
        assertEquals(listOf("a.kt"), (grown[3] as ChatItem.Assistant).changedFiles)
    }

    private fun edit(id: Long, file: String, added: Int, removed: Int) = ChatItem.Tool(
        id = id,
        toolId = "t$id",
        name = "Edit",
        title = file,
        output = "",
        status = ChatToolStatus.Done,
        action = ChatToolAction.Edit,
        changes = listOf(ChatFileChange(file, added, removed)),
    )
}
