package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatFileChange
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatPrompt
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The prompt outline and the per-call action words (SPEC §2.5). */
class PromptOutlineTest {
    private val items = listOf(
        ChatItem.User(1, "first   prompt\nwith a newline"),
        ChatItem.Assistant(2, "answer"),
        ChatItem.User(3, "second prompt"),
        ChatItem.Tool(4, "t", "Bash", "ls", "", ChatToolStatus.Done),
        ChatItem.User(5, "third prompt"),
        ChatItem.Assistant(6, "answer"),
    )

    @Test
    fun aPastedNoBreakSpaceOrLineSeparatorBecomesOneSpace() {
        // JavaScript's \s covers U+00A0 and U+2028; Kotlin's does not, and the mod collapses both to one space.
        val pasted = listOf(ChatItem.User(1, "rode o\u00A0teste\u2028agora"))
        assertEquals(listOf("rode o teste agora"), promptOutline(pasted, currentId = null).map { it.label })
    }

    @Test
    fun threePromptsAreListedNewestFirstNumberedInReadingOrder() {
        val outline = promptOutline(items, currentId = 3, fromStart = true)
        assertEquals(listOf(5L, 3L, 1L), outline.map { it.id })
        assertEquals(listOf(3, 2, 1), outline.map { it.number })
        assertEquals(listOf("third prompt", "second prompt", "first prompt with a newline"), outline.map { it.label })
        assertEquals(listOf(false, true, false), outline.map { it.current })
    }

    @Test
    fun theIndexNumbersTheWholeSessionAndAnUncoveredPromptHasNoNumber() {
        val index = ChatPromptIndex(listOf(ChatPrompt(70, "oldest"), ChatPrompt(71, "older"), ChatPrompt(1, "first prompt")))
        val outline = promptOutline(items, currentId = 5, index = index)
        assertEquals(listOf(5L, 3L, 1L, 71L, 70L), outline.map { it.id })
        assertEquals(listOf(null, null, 3, 2, 1), outline.map { it.number })
        assertEquals(5L, outline.single { it.current }.id)
        // A finished scan knows that whatever was typed after its last prompt comes next.
        assertEquals(listOf(5, 4, 3, 2, 1), promptOutline(items, 5, index.copy(complete = true)).map { it.number })
        // Without a scan, a window with history before it cannot number anything.
        assertEquals(listOf(null, null, null), promptOutline(items, 5).map { it.number })
    }

    @Test
    fun aLongPromptIsCutTo160CharactersWithAnEllipsis() {
        val long = "word ".repeat(80)
        val label = promptOutline(listOf(ChatItem.User(1, long)), null).single().label
        assertTrue(label.length <= PROMPT_OUTLINE_LABEL_CHARS)
        assertTrue(label.endsWith("…"))
        assertEquals("word ".repeat(32).trim() + "…", label)
    }

    @Test
    fun aToolIsWordedByItsActionAndTense() {
        val running = ChatItem.Tool(1, "t", "Bash", "make", "", ChatToolStatus.Running)
        assertEquals(ToolActionLabel(R.plurals.agent_chat_action_command_live, 1), toolActionLabel(running))
        assertEquals(
            ToolActionLabel(R.plurals.agent_chat_action_command_done, 1),
            toolActionLabel(running.copy(status = ChatToolStatus.Done)),
        )
        val patch = ChatItem.Tool(
            2, "t", "apply_patch", null, "", ChatToolStatus.Done, ChatToolAction.Edit,
            listOf(ChatFileChange("a.kt", 1, 0), ChatFileChange("b.kt", 2, 1)),
        )
        assertEquals(ToolActionLabel(R.plurals.agent_chat_action_edit_done, 2), toolActionLabel(patch))
        assertEquals(
            ToolActionLabel(R.plurals.agent_chat_action_list_done, 1),
            toolActionLabel(ChatItem.Tool(3, "t", "LS", "src", "", ChatToolStatus.Done)),
        )
    }
}
