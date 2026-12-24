package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.LocalTranscriptExec
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Claude Code transcript reader over synthetic `.claude` files on this host (SPEC §2.5). The production fixed shell
 * command runs with `HOME` pointed at the temporary folder, so these are real resolution and tail tests, isolated from any
 * session on the machine. A [LocalTranscriptExec] records each argv and can inject a transport failure for one call. No
 * fixture in `docs/protocol-fixtures/` is changed.
 */
class ClaudeTranscriptReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var script: String
    private lateinit var machine: LocalTranscriptExec
    private var clock: Long = 0L
    private val pid = 4242L

    @Before
    fun setUp() {
        assumeTrue("POSIX base64/head/tail are needed for the filesystem tests", LocalTranscriptExec.available())
        home = temp.newFolder("home")
        File(home, ".claude/sessions").mkdirs()
        File(home, ".claude/projects").mkdirs()
        machine = LocalTranscriptExec(home)
        script = File(Fixtures.repoRoot(), "app/src/main/assets/${ClaudeTranscriptCommand.ASSET_PATH}").readText()
    }

    private fun terminal(foregroundPid: Long? = pid): Terminal = Terminal(
        address = "t1",
        name = "claude",
        argv = listOf("claude"),
        cwd = "/home/u/project",
        labels = emptyMap(),
        state = TerminalState.Live,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = null,
        finishedMs = null,
        title = null,
        pid = foregroundPid,
        signal = null,
        reason = null,
        keep = false,
        agentApp = "claude-code",
        foreground = foregroundPid?.let {
            Foreground(pid = it, name = "claude", argv = listOf("claude"), cwd = "/home/u/project")
        },
    )

    private fun reader(foregroundPid: Long? = pid): ClaudeTranscriptReader =
        ClaudeTranscriptReader(terminal(foregroundPid), script, machine) { clock }

    private fun writeSession(sessionId: String = "sid1", cwd: String = "/home/u/project") {
        File(home, ".claude/sessions/$pid.json").writeText(
            """{"pid":$pid,"sessionId":"$sessionId","cwd":"$cwd"}""",
        )
    }

    private fun directFile(sessionId: String = "sid1", cwd: String = "/home/u/project"): File {
        val dir = ClaudeSession.projectDir(cwd) ?: error("the test cwd must sanitise")
        val file = File(home, ".claude/projects/$dir/$sessionId.jsonl")
        file.parentFile?.mkdirs()
        return file
    }

    private fun fallbackFile(name: String = "fallback", sessionId: String = "sid1"): File {
        val file = File(home, ".claude/projects/$name/$sessionId.jsonl")
        file.parentFile?.mkdirs()
        return file
    }

    private fun userLine(text: String): String = """{"type":"user","message":{"content":"$text"}}"""
    private fun assistantLine(text: String, id: String = "m1"): String =
        """{"type":"assistant","message":{"id":"$id","content":[{"type":"text","text":"$text"}]}}"""

    private fun assistantPartsLine(text: String, id: String = "m1"): String =
        """{"type":"assistant","message":{"id":"$id","content":[{"type":"text","text":"$text"},""" +
            """{"type":"thinking","thinking":"checking"},""" +
            """{"type":"tool_use","id":"tool-2","name":"Bash","input":{"command":"ls"}}]}}"""

    private fun toolResultLine(toolId: String, output: String): String =
        """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"$toolId","content":"$output"}]}}"""

    private fun harnessWarning(text: String): String =
        """{"type":"system","subtype":"api_error","level":"error","error":{"message":"$text"}}"""

    private fun userTexts(items: List<ChatItem>): List<String> =
        items.mapNotNull { (it as? ChatItem.User)?.text }

    private fun streams(items: List<ChatItem>): List<String> = items.map {
        when (it) {
            is ChatItem.User -> it.text
            is ChatItem.Assistant -> it.text
            is ChatItem.Thought -> it.text
            is ChatItem.Tool -> it.output
            is ChatItem.Question -> it.prompt
            is ChatItem.Notice -> it.kind.name
        }
    }

    @Test
    fun theFirstRefreshRunsMetadataThenTailAndSteadyStateRunsOneCommand() = runBlocking {
        writeSession()
        directFile().writeText(userLine("one") + "\n" + assistantLine("two") + "\n")

        val subject = reader()
        val first = subject.refresh()

        assertEquals(ChatReadStatus.Ready, first.status)
        assertEquals("sid1", first.sessionId)
        assertFalse(first.sessionChanged)
        assertEquals(2, machine.calls.size)
        assertEquals("", machine.calls[0][5])
        assertTrue(machine.calls[1][5].endsWith("/sid1.jsonl"))
        assertEquals(listOf("one", "two"), streams(first.items))
        val ids = first.items.map { it.id }

        machine.clearCalls()
        val second = subject.refresh()
        assertEquals(1, machine.calls.size)
        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(ids, second.items.map { it.id })
        assertEquals(directFile().length().toString(), machine.calls[0][6])

        machine.clearCalls()
        directFile().appendText(userLine("three") + "\n")
        val third = subject.refresh()

        assertEquals(1, machine.calls.size)
        assertEquals(ChatReadStatus.Ready, third.status)
        assertEquals(listOf("one", "two", "three"), streams(third.items))
        assertEquals(ids, third.items.take(2).map { it.id })
        assertNotEquals(ids.last(), third.items.last().id)
    }

    @Test
    fun aPartialLastLineStaysPendingAndThenCompletesWithoutDuplicating() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(userLine("one") + "\n" + userLine("two"))
        val subject = reader()

        val first = subject.refresh()
        assertEquals(listOf("one"), userTexts(first.items))

        file.appendText("\n" + assistantLine("three") + "\n")
        val second = subject.refresh()

        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(listOf("one", "two", "three"), streams(second.items))
    }

    @Test
    fun aMissingJsonlIsWaitingTranscriptAndTheScanMissIsCachedForTenSeconds() = runBlocking {
        writeSession()
        clock = 0L
        val subject = reader()

        assertEquals(ChatReadStatus.WaitingTranscript, subject.refresh().status)
        assertEquals(2, machine.calls.size)
        assertEquals("", machine.calls[0][8])
        assertEquals("sid1", machine.calls[1][8])

        machine.clearCalls()
        clock = 3_000L
        assertEquals(ChatReadStatus.WaitingTranscript, subject.refresh().status)
        assertEquals("", machine.calls[0][8])

        machine.clearCalls()
        clock = 6_000L
        assertEquals(ChatReadStatus.WaitingTranscript, subject.refresh().status)
        assertEquals("", machine.calls[0][8])

        machine.clearCalls()
        clock = 10_000L
        assertEquals(ChatReadStatus.WaitingTranscript, subject.refresh().status)
        assertEquals("sid1", machine.calls[0][8])
    }

    @Test
    fun aScanFoundPathIsCachedAndLaterPollsSendNoScan() = runBlocking {
        writeSession()
        fallbackFile(name = "other-project").writeText(userLine("from the scan") + "\n")
        val subject = reader()

        val found = subject.refresh()
        assertEquals(ChatReadStatus.Ready, found.status)
        assertEquals(listOf("from the scan"), userTexts(found.items))

        machine.clearCalls()
        val second = subject.refresh()
        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals("other-project/sid1.jsonl", machine.calls[0][5])
        assertEquals("", machine.calls[0][8])

        val third = subject.refresh()
        assertEquals(ChatReadStatus.Ready, third.status)
        assertEquals("other-project/sid1.jsonl", machine.calls[1][5])
        assertEquals("", machine.calls[1][8])
    }

    @Test
    fun aNewSessionWithALargerFileIsResetToItsTailAndFlagged() = runBlocking {
        writeSession(sessionId = "sid1")
        directFile("sid1").writeText(userLine("first session") + "\n")
        val subject = reader()
        assertEquals(listOf("first session"), userTexts(subject.refresh().items))

        writeSession(sessionId = "sid2")
        val second = directFile("sid2")
        second.writeText(buildString { repeat(100) { append(userLine("new session $it")); append('\n') } })
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertTrue(read.sessionChanged)
        assertEquals("sid2", read.sessionId)
        assertFalse(userTexts(read.items).contains("first session"))
        assertEquals(listOf("new session 99"), userTexts(read.items))
        assertTrue(read.hasEarlier)
    }

    @Test
    fun everyExecFailureKindKeepsTheItemsAndTheCursorResumes() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(userLine("before") + "\n")
        val subject = reader()
        assertEquals(listOf("before"), userTexts(subject.refresh().items))

        val kinds: List<Pair<String, () -> Unit>> = listOf(
            "exit 1" to { machine.nextResult = ExecResult(1, "", "", timedOut = false, truncated = false) },
            "timed out" to { machine.nextResult = ExecResult(0, "", "", timedOut = true, truncated = false) },
            "truncated" to { machine.nextResult = ExecResult(0, "", "", timedOut = false, truncated = true) },
            "exception" to { machine.nextFailure = IllegalStateException("transport lost") },
            "malformed" to { machine.nextResult = ExecResult(0, "not a frame", "", timedOut = false, truncated = false) },
        )
        var expected = listOf("before")
        kinds.forEachIndexed { index, (label, inject) ->
            inject()
            val failed = subject.refresh()
            assertEquals(label, ChatReadStatus.ReadError, failed.status)
            assertNull(label, failed.reason)
            assertEquals(label, expected, userTexts(failed.items))

            file.appendText(userLine("after-$index") + "\n")
            val recovered = subject.refresh()
            assertEquals(label, ChatReadStatus.Ready, recovered.status)
            expected = expected + "after-$index"
            assertEquals(label, expected, userTexts(recovered.items))
        }
    }

    @Test
    fun aMissingBase64IsAReadErrorWithItsOwnReasonAndKeepsTheItems() = runBlocking {
        writeSession()
        directFile().writeText(userLine("kept") + "\n")
        val subject = reader()
        val first = subject.refresh()

        machine.nextResult = ExecResult(
            3,
            "@whistl-chat 1\n@error nobase64\n",
            "",
            timedOut = false,
            truncated = false,
        )
        val failed = subject.refresh()

        assertEquals(ChatReadStatus.ReadError, failed.status)
        assertEquals(ChatReadReason.NoBase64, failed.reason)
        assertEquals(first.items, failed.items)

        machine.nextFailure = IllegalStateException("transport lost")
        val transport = subject.refresh()
        assertEquals(ChatReadStatus.ReadError, transport.status)
        assertNull(transport.reason)
        assertEquals(first.items, transport.items)
    }

    @Test
    fun aTruncatedFileIsReadFromAFreshTail() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(userLine("old one") + "\n" + userLine("old two") + "\n")
        val subject = reader()
        val first = subject.refresh()
        assertEquals(listOf("old two"), userTexts(first.items))
        assertTrue(first.hasEarlier)

        file.writeText(userLine("new only") + "\n")
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(listOf("new only"), userTexts(read.items))
        assertFalse(read.sessionChanged)
    }

    @Test
    fun theWindowKeepsTheNewestItemsAndBackwardPagingKeepsTheirIds() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(buildString { repeat(5) { append(userLine("head-$it")); append('\n') } })
        val subject = reader()
        val initial = subject.refresh()
        assertEquals(listOf("head-4"), userTexts(initial.items))
        assertTrue(initial.hasEarlier)

        file.appendText(buildString { repeat(250) { append(userLine("tail-$it")); append('\n') } })
        val trimmed = subject.refresh()

        assertEquals(ChatReadStatus.Ready, trimmed.status)
        assertTrue(trimmed.items.isNotEmpty())
        assertTrue("items=${trimmed.items.size}", trimmed.items.size <= 200)
        assertTrue(trimmed.hasEarlier)
        assertFalse(userTexts(trimmed.items).contains("head-0"))
        val ids = trimmed.items.map { it.id }

        val earlier = subject.earlier()

        assertEquals(ChatReadStatus.Ready, earlier.status)
        assertTrue(earlier.items.size > trimmed.items.size)
        assertTrue(userTexts(earlier.items).contains("head-0"))
        assertEquals(ids, earlier.items.takeLast(ids.size).map { it.id })
    }

    @Test
    fun aBackwardPageSurvivesTheNextAppend() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(
            buildString {
                repeat(320) { index ->
                    append(userLine("row-$index-" + "x".repeat(4900)))
                    append('\n')
                }
            },
        )
        val subject = reader()
        var read = subject.refresh()
        assertEquals(ChatReadStatus.Ready, read.status)
        assertTrue(read.hasEarlier)

        repeat(5) { read = subject.earlier() }
        assertTrue("the paged window exceeds the live item cap: ${read.items.size}", read.items.size > 200)
        assertFalse(read.detached)
        val oldest = userTexts(read.items).first()
        val ids = read.items.map { it.id }

        file.appendText(userLine("fresh") + "\n")
        val after = subject.refresh()

        assertEquals(ChatReadStatus.Ready, after.status)
        assertEquals("fresh", userTexts(after.items).last())
        assertTrue("the first prepended item is still shown", userTexts(after.items).contains(oldest))
        assertTrue("every prepended item keeps its id", after.items.map { it.id }.containsAll(ids))
    }

    @Test
    fun aPageInsideOneGiantLineMovesTheWindowAndReachesTheStart() = runBlocking {
        writeSession()
        directFile().writeText(userLine("x".repeat(600 * 1024)) + "\n" + userLine("after") + "\n")
        val subject = reader()
        val first = subject.refresh()
        assertEquals(listOf("after"), userTexts(first.items))
        assertTrue(first.hasEarlier)

        machine.clearCalls()
        val page = subject.earlier()
        assertEquals(ChatReadStatus.Ready, page.status)
        assertEquals(listOf("after"), userTexts(page.items))
        assertEquals(1, machine.calls.size)
        val firstOffset = machine.calls.single()[OFFSET_ARG].toLong()

        machine.clearCalls()
        subject.earlier()
        val secondOffset = machine.calls.single()[OFFSET_ARG].toLong()
        assertTrue(
            "the next tap must move back ($secondOffset vs $firstOffset)",
            secondOffset < firstOffset,
        )

        var taps = 0
        while (subject.hasEarlier && taps < 10) {
            subject.earlier()
            taps++
        }
        assertFalse("the start of the file is reached", subject.hasEarlier)
    }

    @Test
    fun aDetachedRefreshRequestsOnlyOneByte() = runBlocking {
        writeSession()
        directFile().writeText(
            buildString {
                repeat(800) { index ->
                    append(userLine("history-$index-" + "c".repeat(4300)))
                    append('\n')
                }
            },
        )
        val subject = reader()
        var read = subject.refresh()
        assertEquals(ChatReadStatus.Ready, read.status)
        var pages = 0
        while (!read.detached && read.hasEarlier && pages < 40) {
            read = subject.earlier()
            pages++
        }
        assertTrue("detached after $pages pages", read.detached)

        machine.clearCalls()
        val detached = subject.refresh()

        assertTrue(detached.detached)
        assertEquals(1, machine.calls.size)
        assertEquals("1", machine.calls.single()[MAX_BYTES_ARG])
        assertEquals(read.items.map { it.id }, detached.items.map { it.id })
    }

    @Test
    fun aResumeBetweenPagesResetsToTheNewTailInsteadOfMerging() = runBlocking {
        writeSession(sessionId = "sid1")
        val file = directFile("sid1")
        file.writeText(
            buildString {
                repeat(700) { index ->
                    append(userLine("page-$index-" + "a".repeat(800)))
                    append('\n')
                }
            },
        )
        val subject = reader()
        val first = subject.refresh()
        assertEquals(ChatReadStatus.Ready, first.status)
        assertTrue(first.hasEarlier)

        val page = subject.earlier()
        assertEquals(ChatReadStatus.Ready, page.status)
        assertTrue("the first page must leave older bytes", page.hasEarlier)
        assertFalse(page.detached)
        val oldIds = page.items.map { it.id }.toSet()

        writeSession(sessionId = "sid2")
        directFile("sid2").writeText(buildString { repeat(10) { append(userLine("other-$it")); append('\n') } })
        val resumed = subject.earlier()

        assertEquals(ChatReadStatus.Ready, resumed.status)
        assertTrue(resumed.sessionChanged)
        assertEquals("sid2", resumed.sessionId)
        assertTrue(resumed.items.none { it.id in oldIds })
        assertEquals(listOf("other-9"), userTexts(resumed.items))
        assertTrue(resumed.hasEarlier)
    }

    @Test
    fun pagingPastTheHistoryCapDetachesAndLatestRestoresTheTail() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(
            buildString {
                repeat(750) { index ->
                    append(userLine("history-$index-" + "b".repeat(4300)))
                    append('\n')
                }
            },
        )
        val subject = reader()
        var read = subject.refresh()
        assertEquals(ChatReadStatus.Ready, read.status)
        assertTrue(read.hasEarlier)

        var pages = 0
        while (!read.detached && read.hasEarlier && pages < 40) {
            read = subject.earlier()
            pages++
        }

        assertTrue("detached after $pages pages", read.detached)
        val detachedIds = read.items.map { it.id }
        val detachedTexts = userTexts(read.items)

        file.appendText(userLine("fresh-news") + "\n")
        val whileDetached = subject.refresh()

        assertEquals(ChatReadStatus.Ready, whileDetached.status)
        assertTrue(whileDetached.detached)
        assertEquals(detachedIds, whileDetached.items.map { it.id })
        assertEquals(detachedTexts, userTexts(whileDetached.items))

        val latest = subject.latest()

        assertEquals(ChatReadStatus.Ready, latest.status)
        assertFalse(latest.detached)
        assertTrue(userTexts(latest.items).contains("fresh-news"))
        assertTrue(latest.items.size <= 200)
    }

    @Test
    fun theInitialWindowStartsAtTheMostRecentPromptAndKeepsWhatFollowsIt() = runBlocking {
        writeSession()
        val older = userLine("older prompt") + "\n" + assistantLine("older answer", id = "m-old") + "\n"
        val current = userLine("current prompt") + "\n"
        directFile().writeText(
            older + current +
                assistantPartsLine("current answer", id = "m-current") + "\n" +
                toolResultLine("tool-2", "listed files") + "\n",
        )

        val read = reader().refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(older.toByteArray().size.toLong() * 4096L, read.items.first().id)
        assertEquals("current prompt", (read.items.first() as ChatItem.User).text)
        assertEquals(
            listOf("current prompt", "current answer", "checking", "listed files"),
            streams(read.items),
        )
        assertFalse(userTexts(read.items).contains("older prompt"))
        assertTrue(read.hasEarlier)
    }

    @Test
    fun earlierPrependsTheTurnsBeforeTheInitialWindowAndKeepsTheIds() = runBlocking {
        writeSession()
        directFile().writeText(
            userLine("older prompt") + "\n" + assistantLine("older answer", id = "m-old") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer", id = "m-current") + "\n",
        )
        val subject = reader()
        val initial = subject.refresh()
        val ids = initial.items.map { it.id }

        val page = subject.earlier()

        assertEquals(ChatReadStatus.Ready, page.status)
        assertEquals(listOf("older prompt", "current prompt"), userTexts(page.items))
        assertEquals(ids, page.items.takeLast(ids.size).map { it.id })
        assertFalse(page.hasEarlier)
    }

    @Test
    fun aTailWithoutAUserPromptIsShownInsteadOfBeingBlanked() = runBlocking {
        writeSession()
        directFile().writeText(assistantLine("only answer", id = "m-1") + "\n")
        val assistantOnly = reader().refresh()

        assertEquals(listOf("only answer"), streams(assistantOnly.items))
        assertFalse(assistantOnly.hasEarlier)

        directFile().writeText(harnessWarning("careful") + "\n")
        val noticeOnly = reader().refresh()

        assertEquals("careful", (noticeOnly.items.single() as ChatItem.Notice).detail)
        assertEquals(ChatNoticeKind.Harness, (noticeOnly.items.single() as ChatItem.Notice).kind)
        assertFalse(noticeOnly.hasEarlier)
    }

    @Test
    fun aSinglePromptAtTheStartOfTheFileHasNoEarlierPages() = runBlocking {
        writeSession()
        directFile().writeText(userLine("only prompt") + "\n" + assistantLine("only answer") + "\n")

        val read = reader().refresh()

        assertEquals(0L, read.items.first().id)
        assertEquals(listOf("only prompt"), userTexts(read.items))
        assertFalse(read.hasEarlier)
    }

    @Test
    fun aLiveAppendKeepsTheInitialTurnAndAddsTheNewPromptAndReply() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(
            userLine("older prompt") + "\n" + assistantLine("older answer", id = "m-old") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer", id = "m-current") + "\n",
        )
        val subject = reader()
        val initial = subject.refresh()
        val ids = initial.items.map { it.id }

        file.appendText(userLine("new prompt") + "\n" + assistantLine("new answer", id = "m-new") + "\n")
        val appended = subject.refresh()

        assertEquals(ChatReadStatus.Ready, appended.status)
        assertEquals(
            listOf("current prompt", "current answer", "new prompt", "new answer"),
            streams(appended.items),
        )
        assertEquals(ids, appended.items.take(ids.size).map { it.id })
        assertEquals(appended.items.size, appended.items.map { it.id }.distinct().size)
        assertEquals(2, userTexts(appended.items).size)
    }

    @Test
    fun latestAfterPagingBackReappliesTheMinimalWindowAtTheLastPrompt() = runBlocking {
        writeSession()
        directFile().writeText(
            userLine("older prompt") + "\n" + assistantLine("older answer", id = "m-old") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer", id = "m-current") + "\n",
        )
        val subject = reader()
        val initial = subject.refresh()
        val paged = subject.earlier()
        assertEquals(listOf("older prompt", "current prompt"), userTexts(paged.items))

        val latest = subject.latest()

        assertEquals(ChatReadStatus.Ready, latest.status)
        assertEquals(listOf("current prompt"), userTexts(latest.items))
        assertEquals(initial.items.map { it.id }, latest.items.map { it.id })
        assertTrue(latest.hasEarlier)
        assertFalse(latest.detached)
    }

    @Test
    fun incrementalRefreshDrainsDeltaLargerThanOneRead() = runBlocking {
        writeSession()
        val file = directFile()
        file.writeText(userLine("start") + "\n" + assistantLine("before background", id = "m0") + "\n")
        val subject = reader()
        val initial = subject.refresh()
        assertEquals(ChatReadStatus.Ready, initial.status)

        // Append > 256 KiB of incremental lines ending with a final assistant reply.
        val padding = "x".repeat(4_000)
        val delta = buildString {
            repeat(75) { i ->
                append(assistantLine("chunk-$i-$padding", id = "p$i")).append('\n')
            }
            append(assistantLine("final answer after background", id = "m-final")).append('\n')
        }
        assertTrue("delta must exceed one 256 KiB read", delta.toByteArray().size > 256 * 1024)
        file.appendText(delta)

        machine.clearCalls()
        val refreshed = subject.refresh()

        assertEquals(ChatReadStatus.Ready, refreshed.status)
        assertTrue("expected more than one exec to drain the delta", machine.calls.size >= 2)
        assertEquals(
            "final answer after background",
            (refreshed.items.last() as ChatItem.Assistant).text,
        )
    }

    @Test
    fun aMissingForegroundPidIsWaitingMetadataWithoutRunningACommand() = runBlocking {
        writeSession()
        directFile().writeText(userLine("not read") + "\n")
        val subject = reader(foregroundPid = null)

        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertNull(read.sessionId)
        assertFalse(read.hasEarlier)
        assertTrue(read.items.isEmpty())
        assertTrue(machine.calls.isEmpty())
    }

    @Test
    fun theAdapterRecognisesTheClaudeProgramAndOpensAReader() {
        val adapter = ClaudeTranscriptAdapter(script)
        assertTrue(adapter.matches(terminal()))
        assertTrue(adapter.matches(terminal().copy(agentApp = null, argv = emptyList())))
        assertTrue(adapter.matches(terminal().copy(agentApp = null, foreground = Foreground(name = "/usr/local/bin/claude"))))
        assertTrue(adapter.matches(terminal().copy(agentApp = null, foreground = null, argv = listOf("/opt/claude"))))
        assertTrue(adapter.matches(terminal().copy(agentApp = null, foreground = null, argv = listOf("/opt/claude-code"))))
        assertFalse(adapter.matches(terminal().copy(agentApp = null, foreground = null, argv = listOf("bash"))))

        val reader = adapter.open("m1", terminal(), machine)
        assertTrue(reader is ClaudeTranscriptReader)
    }

    private companion object {
        /** The argv position of the read offset: `sh -c <script> <name> <pid> <relPath> <offset> <maxBytes> <scanSid>`. */
        const val OFFSET_ARG: Int = 6

        /** The argv position of the byte cap, after the offset. */
        const val MAX_BYTES_ARG: Int = 7
    }
}
