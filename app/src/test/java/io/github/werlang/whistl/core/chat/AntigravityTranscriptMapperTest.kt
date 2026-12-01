package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.support.Fixtures
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Antigravity mapper over a synthetic fixture in `app/src/test/resources/antigravity/`.
 *
 * The fixture holds one line per visible kind: user, wrapped user, model thinking, assistant text, tool calls, results,
 * a system message, an error, a warning, a compaction checkpoint, a user turn with an image, one explicit tool id and a
 * corrupted line. Every string is synthetic; no captured transcript is copied.
 */
class AntigravityTranscriptMapperTest {

    private fun lines(): List<ClaudeTranscriptLine> {
        val file = File(Fixtures.repoRoot(), "app/src/test/resources/antigravity/transcript.jsonl")
        return splitTranscriptLines(0, file.readBytes(), dropLeadingPartial = false).lines
    }

    private fun mapped(): AntigravityMappedTranscript = AntigravityTranscriptMapper().mapDetailed(lines())

    @Test
    fun everyVisibleKindIsMappedOnceAndASystemMessageIsFiltered() {
        val items = mapped().items

        assertEquals(
            listOf(
                "You", "You", "You", "Thought", "Assistant", "run_command", "read_file", "edit_file", "write_file",
                "Notice", "Notice", "Notice", "You",
            ),
            items.map { label(it) },
        )
        assertEquals(1, items.count { it is ChatItem.User && it.text == "hello antigravity" })
        assertEquals(1, items.count { it is ChatItem.User && it.text == "real prompt" })
        assertEquals(1, items.count { it is ChatItem.User && it.text == "keep this" })
        assertFalse(items.any { it is ChatItem.User && it.text.contains("injected context") })
        assertFalse(items.any { it is ChatItem.User && it.text.contains("ignore this") })
    }

    @Test
    fun toolResultsArePairedInTheFormatsProvenOrderAndAStrayIdIsNeverUsed() {
        val tools = mapped().items.filterIsInstance<ChatItem.Tool>()

        val run = tools.single { it.name == "run_command" }
        assertEquals("run tests", run.title)
        assertEquals("test ok", run.output)
        assertEquals(ChatToolStatus.Done, run.status)

        val read = tools.single { it.name == "read_file" }
        assertEquals("lib.rs", read.title)
        assertEquals("file body", read.output)
        assertEquals(ChatToolStatus.Done, read.status)

        val edit = tools.single { it.name == "edit_file" }
        assertEquals("lib.rs", edit.title)
        assertEquals("botched", edit.output)
        assertEquals(ChatToolStatus.Failed, edit.status)

        val write = tools.single { it.name == "write_file" }
        assertEquals("call-1", write.toolId)
        assertEquals("written", write.output)
        assertEquals(ChatToolStatus.Done, write.status)
        assertFalse("an unknown tool_call_id must not be paired with another call", write.output.contains("stray"))
    }

    @Test
    fun noticesCarryTheCompactionTheWarningAndTheError() {
        val notices = mapped().items.filterIsInstance<ChatItem.Notice>()

        assertEquals(
            listOf(ChatNoticeKind.Harness, ChatNoticeKind.Harness, ChatNoticeKind.Compacted),
            notices.map { it.kind },
        )
        assertEquals(ChatNoticeLevel.Error, notices[0].level)
        assertEquals("model failed", notices[0].detail)
        assertEquals(ChatNoticeLevel.Warning, notices[1].level)
        assertEquals("slow network", notices[1].detail)
        assertEquals(ChatNoticeLevel.Info, notices[2].level)
    }

    @Test
    fun anImageOnlyTurnCarriesItsCountAndTheCorruptLineContributesNothing() {
        val mapped = mapped()
        val images = mapped.items.filterIsInstance<ChatItem.User>().last()

        assertEquals("look", images.text)
        assertEquals(1, images.images)
        assertEquals(0, mapped.perLine.last())
        assertTrue(lines().last().text.startsWith("{\"type\":\"USER_INPUT\","))
        assertEquals(mapped.items.size, mapped.perLine.sum())
    }

    @Test
    fun anItemsIdDependsOnItsLineOffsetAndNotOnTheWindowStart() {
        val all = lines()
        val assistant = AntigravityTranscriptMapper().map(all).single { it is ChatItem.Assistant && it.text == "hi there" }
        val laterWindow = AntigravityTranscriptMapper().map(all.drop(5))
        val later = laterWindow.single { it is ChatItem.Assistant && it.text == "hi there" }

        assertEquals(all[5].offset * 4096L, assistant.id)
        assertEquals(assistant.id, later.id)
    }

    private fun label(item: ChatItem): String = when (item) {
        is ChatItem.User -> "You"
        is ChatItem.Assistant -> "Assistant"
        is ChatItem.Thought -> "Thought"
        is ChatItem.Tool -> item.name
        is ChatItem.Question -> item.prompt
        is ChatItem.Notice -> "Notice"
    }
}
