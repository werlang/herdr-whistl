package io.github.werlang.whistl.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The normalized mapping of Claude Code entries (SPEC §2.5). Every line here is synthetic; no transcript fixture or real
 * session is read. Item ids derive from the line's byte offset, which is why the helper takes explicit offsets for the
 * stability case.
 */
class ClaudeTranscriptMapperTest {

    private fun line(offset: Long, text: String): ClaudeTranscriptLine =
        ClaudeTranscriptLine(offset, text.toByteArray(Charsets.UTF_8))

    private fun map(vararg texts: String): List<ChatItem> =
        ClaudeTranscriptMapper().map(texts.mapIndexed { index, text -> line(index * 100L, text) })

    private fun user(text: String): String = """{"type":"user","message":{"content":"$text"}}"""
    private fun assistantText(text: String, id: String = "m1"): String =
        """{"type":"assistant","message":{"id":"$id","content":[{"type":"text","text":"$text"}]}}"""

    @Test
    fun userTextBecomesAPrompt() {
        val items = map(user("hello"))

        assertEquals(1, items.size)
        assertEquals("hello", (items.single() as ChatItem.User).text)
        assertEquals(0, (items.single() as ChatItem.User).images)
        assertEquals(0L * 4096L, items.single().id)
    }

    @Test
    fun anImagePartIsCountedOnThePrompt() {
        val items = map(
            """{"type":"user","message":{"content":[
                {"type":"text","text":"look"},
                {"type":"image","source":{"type":"base64"}},
                {"type":"image","source":{"type":"base64"}}
            ]}}""",
        )

        val prompt = items.single() as ChatItem.User
        assertEquals("look", prompt.text)
        assertEquals(2, prompt.images)
    }

    @Test
    fun harnessXmlWrappersAreHiddenOrStripped() {
        val items = map(
            user("<system-reminder>hidden</system-reminder>"),
            user("hello <system-reminder>internal</system-reminder> world"),
            user("<bash-stdout>hidden</bash-stdout>"),
            user("<local-command-stdout>hidden</local-command-stdout>"),
            user("real prompt"),
        )

        assertEquals(listOf("hello internal world", "real prompt"), items.map { (it as ChatItem.User).text })
    }

    @Test
    fun assistantTextBecomesAReply() {
        val items = map(assistantText("answer"))

        val reply = items.single() as ChatItem.Assistant
        assertEquals("answer", reply.text)
    }

    @Test
    fun assistantTextSplitAcrossEntriesWithOneMessageIdMergesAndKeepsTheFirstId() {
        val first = line(100L, assistantText("first", id = "m-1"))
        val second = line(200L, assistantText("second", id = "m-1"))
        val items = ClaudeTranscriptMapper().map(listOf(first, second))

        val reply = items.single() as ChatItem.Assistant
        assertEquals("first\n\nsecond", reply.text)
        assertEquals(100L * 4096L, reply.id)
    }

    @Test
    fun thinkingIsKeptOnlyWhenReadable() {
        val items = map(
            """{"type":"assistant","message":{"id":"m1","content":[
                {"type":"thinking","thinking":"first think"},
                {"type":"thinking","thinking":""},
                {"type":"thinking","thinking":"   ","signature":"redacted"},
                {"type":"redacted_thinking","data":"ciphertext"},
                {"type":"text","text":"answer"}
            ]}}""",
        )

        assertEquals(listOf("first think"), items.filterIsInstance<ChatItem.Thought>().map { it.text })
        assertEquals(listOf("answer"), items.filterIsInstance<ChatItem.Assistant>().map { it.text })
    }

    @Test
    fun aToolUseAndItsResultBecomeOneDoneToolWithTheToolUseId() {
        val toolUse = line(
            100L,
            """{"type":"assistant","message":{"id":"m1","content":[
                {"type":"tool_use","id":"tool-1","name":"Bash","input":{"command":"ls -la"}}
            ]}}""",
        )
        val result = line(
            200L,
            """{"type":"user","message":{"content":[
                {"type":"tool_result","tool_use_id":"tool-1","content":"total 0"}
            ]}}""",
        )
        val items = ClaudeTranscriptMapper().map(listOf(toolUse, result))

        val tool = items.single() as ChatItem.Tool
        assertEquals("tool-1", tool.toolId)
        assertEquals("Bash", tool.name)
        assertEquals("ls -la", tool.title)
        assertEquals("total 0", tool.output)
        assertEquals(ChatToolStatus.Done, tool.status)
        assertEquals(100L * 4096L, tool.id)
    }

    @Test
    fun aToolResultWithIsErrorIsFailed() {
        val items = map(
            """{"type":"assistant","message":{"id":"m1","content":[
                {"type":"tool_use","id":"tool-1","name":"Bash","input":{"command":"ls"}}
            ]}}""",
            """{"type":"user","message":{"content":[
                {"type":"tool_result","tool_use_id":"tool-1","is_error":true,"content":"permission denied"}
            ]}}""",
        )

        val tool = items.single() as ChatItem.Tool
        assertEquals(ChatToolStatus.Failed, tool.status)
        assertEquals("permission denied", tool.output)
    }

    @Test
    fun aToolWithoutAResultStaysRunningAndAResultWithoutItsCallIsDropped() {
        val running = map(
            """{"type":"assistant","message":{"id":"m1","content":[
                {"type":"tool_use","id":"tool-1","name":"Read","input":{"file_path":"/tmp/a"}}
            ]}}""",
        )

        val tool = running.single() as ChatItem.Tool
        assertEquals(ChatToolStatus.Running, tool.status)
        assertEquals("/tmp/a", tool.title)

        val orphan = map(
            """{"type":"user","message":{"content":[
                {"type":"tool_result","tool_use_id":"outside-window","content":"lost"}
            ]}}""",
        )
        assertTrue(orphan.isEmpty())
    }

    @Test
    fun systemWarningsAndErrorsBecomeHarnessNotices() {
        val items = map(
            """{"type":"system","subtype":"api_error","level":"error","error":{"message":"overloaded"}}""",
            """{"type":"system","level":"warning","message":"careful"}""",
        )

        val notices = items.filterIsInstance<ChatItem.Notice>()
        assertEquals(2, notices.size)
        assertEquals(ChatNoticeLevel.Error, notices[0].level)
        assertEquals(ChatNoticeKind.Harness, notices[0].kind)
        assertEquals("overloaded", notices[0].detail)
        assertEquals(ChatNoticeLevel.Warning, notices[1].level)
        assertEquals("careful", notices[1].detail)
    }

    @Test
    fun aCompactionSummaryAndItsBoundaryShowOnce() {
        val items = map(
            user("before"),
            """{"type":"user","isCompactSummary":true,"message":{"content":"summary"}}""",
            """{"type":"system","subtype":"compact_boundary"}""",
            user("after"),
        )

        val notices = items.filterIsInstance<ChatItem.Notice>()
        assertEquals(1, notices.size)
        assertEquals(ChatNoticeKind.Compacted, notices.single().kind)
        assertEquals(listOf("before", "after"), items.filterIsInstance<ChatItem.User>().map { it.text })
    }

    @Test
    fun aBoundaryWithoutASummaryStillShowsOneCompactedNotice() {
        val items = map("""{"type":"system","subtype":"compact_boundary"}""")

        assertEquals(ChatNoticeKind.Compacted, (items.single() as ChatItem.Notice).kind)
    }

    @Test
    fun anInterruptionBecomesAnInterruptedNotice() {
        val items = map(user("[Request interrupted by user]"))

        val notice = items.single() as ChatItem.Notice
        assertEquals(ChatNoticeKind.Interrupted, notice.kind)
        assertEquals(ChatNoticeLevel.Info, notice.level)
    }

    @Test
    fun aModelCommandBecomesASettingCommandNotice() {
        val items = map(
            user("<command-name>/model</command-name><command-args>sonnet</command-args>"),
            user("<command-name>/effort</command-name>"),
            user("<command-name>/review</command-name>"),
        )

        val notices = items.filterIsInstance<ChatItem.Notice>()
        assertEquals(2, notices.size)
        assertEquals(ChatNoticeKind.Command, notices[0].kind)
        assertEquals("/model sonnet", notices[0].detail)
        assertEquals("/effort", notices[1].detail)
    }

    @Test
    fun localCommandStderrBecomesACommandError() {
        val items = map(user("<local-command-stderr>command not found</local-command-stderr>"))

        val notice = items.single() as ChatItem.Notice
        assertEquals(ChatNoticeKind.CommandError, notice.kind)
        assertEquals(ChatNoticeLevel.Warning, notice.level)
        assertEquals("command not found", notice.detail)
    }

    @Test
    fun aQueuedHumanPromptIsShownOnceWhenTheRealEntryArrives() {
        val items = map(
            """{"type":"attachment","attachment":{"type":"queued_command","origin":{"kind":"human"},"prompt":"queued text"}}""",
            user("queued text"),
        )

        assertEquals(1, items.size)
        assertEquals("queued text", (items.single() as ChatItem.User).text)
    }

    @Test
    fun aMalformedLineIsSkippedAndItsNeighboursAreKept() {
        val items = map(
            user("before"),
            "not json at all",
            """["not", "an", "object"]""",
            user("after"),
        )

        assertEquals(listOf("before", "after"), items.filterIsInstance<ChatItem.User>().map { it.text })
    }

    @Test
    fun aSidechainIsIgnored() {
        val items = map(
            """{"type":"assistant","isSidechain":true,"message":{"content":[{"type":"text","text":"side"}]}}""",
            user("main"),
        )

        assertEquals(listOf("main"), items.filterIsInstance<ChatItem.User>().map { it.text })
        assertTrue(items.filterIsInstance<ChatItem.Assistant>().isEmpty())
    }

    @Test
    fun textIsClippedSoOneEntryCannotExhaustThePhone() {
        val items = map(user("a".repeat(20_000)))

        val text = (items.single() as ChatItem.User).text
        assertEquals(8_000, text.length)
        assertTrue(text.endsWith("…"))
    }

    @Test
    fun idsAreStableWhenOlderLinesArePrepended() {
        val l1 = line(0L, user("one"))
        val l2 = line(100L, user("two"))
        val l3 = line(200L, assistantText("three", id = "m-3"))
        val l4 = line(300L, user("four"))
        val l5 = line(400L, assistantText("five", id = "m-5"))
        val mapper = ClaudeTranscriptMapper()

        val tail = mapper.map(listOf(l3, l4, l5))
        val withHistory = mapper.map(listOf(l1, l2, l3, l4, l5))

        assertEquals(tail.map { it.id }, withHistory.drop(2).map { it.id })
        assertEquals(tail.map { it.id }.toSet().size, tail.size)
    }

    @Test
    fun idsUseTheItemIndexInsideItsLine() {
        val items = map(
            """{"type":"assistant","message":{"id":"m1","content":[
                {"type":"thinking","thinking":"think"},
                {"type":"text","text":"answer"},
                {"type":"tool_use","id":"tool-1","name":"Read","input":{"file_path":"/tmp/a"}}
            ]}}""",
        )

        assertEquals(listOf(0L * 4096L + 0, 0L * 4096L + 1, 0L * 4096L + 2), items.map { it.id })
        assertFalse(items[0] is ChatItem.Tool)
    }
}
