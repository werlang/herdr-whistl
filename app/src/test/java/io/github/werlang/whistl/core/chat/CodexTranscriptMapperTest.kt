package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.support.Fixtures
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Codex rollout mapper over synthetic fixtures in `app/src/test/resources/codex/`.
 *
 * The fixtures hold one line per event/type: user, assistant, thought, two interleaved tool calls with their results,
 * the mirrored `response_item` message/reasoning entries, a system wrapper, a compaction, a warning and a corrupted
 * line. Every string is synthetic; no captured rollout is copied.
 */
class CodexTranscriptMapperTest {

    /** Splits synthetic JSON lines; the splitter only ends a line at a newline, so the text ends with one. */
    private fun jsonLines(json: String): List<ClaudeTranscriptLine> =
        splitTranscriptLines(0, (json.trimEnd() + "\n").toByteArray(), dropLeadingPartial = false).lines

    private fun lines(name: String): List<ClaudeTranscriptLine> {
        val file = File(Fixtures.repoRoot(), "app/src/test/resources/codex/$name")
        val bytes = file.readBytes()
        return splitTranscriptLines(0, bytes, dropLeadingPartial = false).lines
    }

    private fun mapped(name: String): CodexMappedTranscript =
        CodexTranscriptMapper().mapDetailed(lines(name))

    @Test
    fun everyVisibleEventTypeIsMappedOnceAndMirrorsAreNotDuplicated() {
        val mapped = mapped("codex-events.jsonl")
        val items = mapped.items

        assertEquals(
            listOf("You", "Assistant", "Thought", "send_message", "wait_agent", "Compacted", "Harness", "You"),
            items.map { label(it) },
        )
        assertEquals(1, items.count { it is ChatItem.User && it.text == "hello codex" })
        assertEquals(1, items.count { it is ChatItem.Assistant && it.text == "hi there" })
        assertEquals(1, items.count { it is ChatItem.Thought && it.text == "weighing options" })
        assertEquals(2, items.count { it is ChatItem.User })
        assertEquals(1, items.count { it is ChatItem.Assistant })
        assertEquals(1, items.count { it is ChatItem.Thought })
        assertEquals(2, items.count { it is ChatItem.Tool })

        val tools = items.filterIsInstance<ChatItem.Tool>()
        val first = tools.single { it.toolId == "call-1" }
        val second = tools.single { it.toolId == "call-2" }
        assertEquals("send_message", first.name)
        assertEquals("ask peer", first.title)
        assertEquals("file-a\nfile-b", first.output)
        assertEquals(ChatToolStatus.Done, first.status)
        assertEquals("wait_agent", second.name)
        assertEquals("wait peer", second.title)
        assertEquals("/home/u/project", second.output)
        assertEquals(ChatToolStatus.Done, second.status)

        val notices = items.filterIsInstance<ChatItem.Notice>()
        assertEquals(listOf(ChatNoticeKind.Compacted, ChatNoticeKind.Harness), notices.map { it.kind })
        assertEquals("slow network", notices.last().detail)
    }

    @Test
    fun theSystemWrapperIsDroppedAndInlineHarnessNoiseIsStrippedFromRealText() {
        val items = mapped("codex-events.jsonl").items
        assertFalse(items.any { it is ChatItem.User && it.text.contains("environment_context") })
        assertFalse(items.any { it is ChatItem.User && it.text.contains("system-reminder") })
        assertTrue(items.any { it is ChatItem.User && it.text == "real prompt" })
    }

    @Test
    fun aCorruptedLineContributesNothingAndDoesNotFailTheWindow() {
        val lines = lines("codex-events.jsonl")
        val mapped = mapped("codex-events.jsonl")

        assertEquals(lines.size, mapped.perLine.size)
        assertEquals(0, mapped.perLine.last())
        assertEquals(mapped.items.size, mapped.perLine.sum())
        assertTrue(lines.last().text.startsWith("{\"timestamp\":\"2026-11-29T10:00:10Z\""))
    }

    @Test
    fun itemIdsAreStableWhenTheSameLinesMoveToAnotherOffset() {
        val lines = lines("codex-events.jsonl")
        val shifted = lines.map { ClaudeTranscriptLine(it.offset + 1234L, it.bytes) }

        val original = CodexTranscriptMapper().map(lines)
        val moved = CodexTranscriptMapper().map(shifted)

        assertEquals(original.size, moved.size)
        original.zip(moved).forEach { (before, after) ->
            assertEquals(before.id + 1234L * 4096L, after.id)
        }
    }

    @Test
    fun completedCommandItemsUseTheirInlineOutputAndSuppressTheMirroredCall() {
        val items = mapped("codex-command.jsonl").items
        val tools = items.filterIsInstance<ChatItem.Tool>()

        assertEquals(3, tools.size)
        val command = tools.single { it.name == "exec_command" }
        assertEquals("echo hi", command.title)
        assertEquals("hi\n", command.output)
        assertEquals(ChatToolStatus.Done, command.status)
        assertEquals("exec-1", command.toolId)
        assertEquals("apply_patch", tools.single { it.name == "apply_patch" }.name)
        assertEquals("Main.kt", tools.single { it.name == "apply_patch" }.title)
        // The independent response tool survives beside the event command, and neither its exec mirror nor the
        // SubAgentActivity mirror is shown twice.
        val peer = tools.single { it.name == "send_message" }
        assertEquals("notify peer", peer.title)
        assertEquals("sent", peer.output)
        assertEquals(ChatToolStatus.Done, peer.status)
        assertEquals(1, tools.count { it.name == "send_message" })
        assertFalse(tools.any { it.toolId == "call-mirror" })
        assertEquals(1, items.count { it is ChatItem.Assistant })
    }

    /**
     * A patch arrives twice in a rollout: as the call and as the `FileChange` event that carries its diffs. The call is
     * mirrored, so one row stands for the edit and its count comes from the event — the mod reads only the events.
     */
    @Test
    fun aPatchCallIsShownOnceAndCountsTheEvent() {
        val mapped = CodexTranscriptMapper().mapDetailed(
            jsonLines(
                """
                {"type":"response_item","payload":{"type":"custom_tool_call","id":"c1","call_id":"call-p","name":"apply_patch","input":"*** Begin Patch\n*** Update File: A.kt\n@@\n-a\n+b\n*** Update File: B.kt\n@@\n-c\n+d\n*** Update File: C.kt\n@@\n-e\n+f\n*** End Patch","status":"completed"}}
                {"type":"event_msg","payload":{"type":"item_completed","item":{"type":"FileChange","id":"i1","changes":{"/w/A.kt":{"type":"update","unified_diff":"@@ -1 +1 @@\n-a\n+b"},"/w/B.kt":{"type":"update","unified_diff":"@@ -1 +1 @@\n-c\n+d"},"/w/C.kt":{"type":"update","unified_diff":"@@ -1 +1 @@\n-e\n+f"}}}}}
                """.trimIndent(),
            ),
        )
        val patches = mapped.items.filterIsInstance<ChatItem.Tool>().filter { it.name == "apply_patch" }
        assertEquals("one row per patch, the call is mirrored", 1, patches.size)
        assertEquals("the count comes from the FileChange", 3, patches.single().changes.size)
    }

    /** A declined patch changed nothing: it is a failed row and its files stay out of the turn's summary. */
    @Test
    fun aDeclinedPatchIsAFailedRowWithNoCounts() {
        val mapped = CodexTranscriptMapper().mapDetailed(
            jsonLines(
                """
                {"type":"event_msg","payload":{"type":"item_completed","item":{"type":"FileChange","id":"i2","status":"declined","changes":{"/w/A.kt":{"type":"update","unified_diff":"@@ -1 +1 @@\n-a\n+b"}}}}}
                """.trimIndent(),
            ),
        )
        val patch = mapped.items.filterIsInstance<ChatItem.Tool>().single { it.name == "apply_patch" }
        assertEquals(ChatToolStatus.Failed, patch.status)
        // The row keeps what the event said; what a declined patch must not do is reach the turn's summary.
        val reply = withTurnChanges(mapped.items + ChatItem.Assistant(9L, "done")).last() as ChatItem.Assistant
        assertTrue("a declined patch counts nothing", reply.changes.isEmpty())
    }

    private fun label(item: ChatItem): String = when (item) {
        is ChatItem.User -> "You"
        is ChatItem.Assistant -> "Assistant"
        is ChatItem.Thought -> "Thought"
        is ChatItem.Tool -> item.name
        is ChatItem.Question -> item.prompt
        is ChatItem.Notice -> when (item.kind) {
            ChatNoticeKind.Compacted -> "Compacted"
            ChatNoticeKind.Interrupted -> "Interrupted"
            ChatNoticeKind.TurnFailed -> "TurnFailed"
            ChatNoticeKind.Command -> "Command"
            ChatNoticeKind.CommandError -> "CommandError"
            ChatNoticeKind.Harness -> "Harness"
        }
    }
}