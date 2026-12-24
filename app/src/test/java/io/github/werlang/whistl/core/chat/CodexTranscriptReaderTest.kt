package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.LocalTranscriptExec
import io.github.werlang.whistl.core.rpc.ExecResult
import java.io.File
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Codex transcript reader over synthetic `$HOME/.codex/sessions` trees on this host (SPEC §2.5). The production fixed
 * shell command runs with `HOME` pointed at the temporary folder, so these are real discovery, tail and pagination tests,
 * isolated from any session on the machine.
 */
class CodexTranscriptReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var script: String
    private lateinit var machine: LocalTranscriptExec
    private var clock: Long = 0L
    private val cwd = "/home/u/project"
    private val uuid = "01a2b3c4-0000-7000-8000-000000000001"
    private val other = "01a2b3c4-0000-7000-8000-000000000002"

    /** A PID above Linux's `pid_max`, so `/proc/<pid>/fd` is absent on every host, as on macOS. */
    private val noProcPid = 999_999_999L

    @Before
    fun setUp() {
        assumeTrue("POSIX base64/head/tail are needed for the filesystem tests", LocalTranscriptExec.available())
        home = temp.newFolder("home")
        File(home, ".codex/sessions").mkdirs()
        machine = LocalTranscriptExec(home)
        script = File(Fixtures.repoRoot(), "app/src/main/assets/${CodexTranscriptCommand.ASSET_PATH}").readText()
        clock = System.currentTimeMillis()
    }

    private fun terminal(
        createdMs: Long = 900_000L,
        argv: List<String> = listOf("codex"),
        pid: Long = 4242L,
        directory: String = cwd,
    ): Terminal = Terminal(
        address = "t1",
        name = "codex",
        argv = argv,
        cwd = directory,
        labels = emptyMap(),
        state = TerminalState.Live,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = createdMs,
        finishedMs = null,
        title = null,
        pid = pid,
        signal = null,
        reason = null,
        keep = false,
        agentApp = "codex",
        foreground = Foreground(pid = pid, name = "codex", argv = argv, cwd = directory),
    )

    private fun reader(subject: Terminal = terminal()): CodexTranscriptReader =
        CodexTranscriptReader(subject, script, machine) { clock }

    private fun locateFrame(
        id: String,
        open: Boolean,
        createdMs: Long = 1_000_000L,
        size: Long = 100L,
        mtimeMs: Long = System.currentTimeMillis(),
        more: Boolean = false,
    ): String {
        val encoded = Base64.getEncoder().encodeToString(meta(id, createdMs = createdMs).toByteArray())
        return buildString {
            append("@whistl-codex 1\n")
            append("@candidate 2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl\n")
            append("@open ${if (open) 1 else 0}\n")
            append("@mtime $mtimeMs\n")
            append("@size $size\n")
            append("@meta\n")
            append(encoded).append('\n')
            append("@more ${if (more) 1 else 0}\n")
            append("@end\n")
        }
    }

    private fun userLine(text: String): String =
        """{"type":"event_msg","payload":{"type":"item_completed","item":{"type":"UserMessage","id":"u","content":[{"type":"text","text":"$text"}]}}}"""

    private fun assistantLine(text: String): String =
        """{"type":"event_msg","payload":{"type":"item_completed","item":{"type":"AgentMessage","id":"a","content":[{"type":"Text","text":"$text"}]}}}"""

    private fun thoughtLine(text: String): String =
        """{"type":"event_msg","payload":{"type":"item_completed","item":{"type":"Reasoning","summary_text":"$text"}}}"""

    private fun toolLine(command: String, output: String): String =
        """{"type":"event_msg","payload":{"type":"item_completed","item":{"type":"CommandExecution","id":"call-1","command":["bash","-lc","$command"],"exit_code":0,"aggregated_output":"$output"}}}"""

    private fun warningLine(text: String): String =
        """{"type":"event_msg","payload":{"type":"warning","message":"$text"}}"""

    private fun userTexts(items: List<ChatItem>): List<String> = items.mapNotNull { (it as? ChatItem.User)?.text }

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

    private fun meta(
        id: String,
        directory: String = cwd,
        createdMs: Long = 1_000_000L,
        parent: String? = null,
        sourceObject: Boolean = false,
    ): String {
        val parentField = if (parent == null) "" else ",\"parent_thread_id\":\"$parent\""
        val source = if (sourceObject) """{"subagent":{"thread_spawn":{"parent_thread_id":"$parent"}}}""" else "\"cli\""
        val timestamp = Instant.ofEpochMilli(createdMs).toString()
        return """{"timestamp":"$timestamp","type":"session_meta","payload":{"id":"$id","session_id":"$id","timestamp":"$timestamp","cwd":"$directory","source":$source$parentField}}"""
    }

    private fun rollout(
        id: String = uuid,
        directory: String = cwd,
        createdMs: Long = 1_000_000L,
        body: String,
        parent: String? = null,
        sourceObject: Boolean = false,
    ): File {
        val file = File(home, ".codex/sessions/2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl")
        file.parentFile?.mkdirs()
        file.writeText(meta(id, directory, createdMs, parent, sourceObject) + "\n" + body)
        return file
    }

    /** A non-interactive `codex exec` run: its originator is `codex_exec` and its `source` is the string `"exec"`. */
    private fun execRollout(id: String, createdMs: Long, body: String): File {
        val timestamp = Instant.ofEpochMilli(createdMs).toString()
        val line = """{"timestamp":"$timestamp","type":"session_meta","payload":{"id":"$id","session_id":"$id","timestamp":"$timestamp","cwd":"$cwd","originator":"codex_exec","source":"exec","thread_source":"user"}}"""
        val file = File(home, ".codex/sessions/2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl")
        file.parentFile?.mkdirs()
        file.writeText(line + "\n" + body)
        return file
    }

    @Test
    fun theAdapterRecognisesCodexByTheCoreAppAndByArgv() {
        val adapter = CodexTranscriptAdapter(script)
        assertTrue(adapter.matches(terminal()))
        assertTrue(adapter.matches(terminal().copy(agentApp = null, argv = listOf("/usr/bin/codex"))))
        assertFalse(
            adapter.matches(
                terminal().copy(
                    agentApp = null,
                    argv = listOf("bash"),
                    foreground = Foreground(pid = 1L, name = "bash", argv = listOf("bash"), cwd = cwd),
                ),
            ),
        )
        assertEquals("codex", adapter.id)
    }

    @Test
    fun theFirstRefreshLocatesByExactCwdThenTheSteadyStateReadsOnlyNewBytes() = runBlocking {
        val file = rollout(body = userLine("hello") + "\n")
        rollout(other, directory = "/home/u/other", createdMs = 1_100_000L, body = userLine("other") + "\n")
        val subject = reader()
        machine.clearCalls()

        val first = subject.refresh()

        assertEquals(ChatReadStatus.Ready, first.status)
        assertEquals(uuid, first.sessionId)
        assertEquals(listOf("hello"), first.items.mapNotNull { (it as? ChatItem.User)?.text })
        assertEquals(2, machine.calls.size)
        assertTrue(machine.calls[0].contains("locate"))
        assertTrue(machine.calls[1].contains("read"))

        file.appendText(assistantLine("hi") + "\n")
        machine.clearCalls()
        val second = subject.refresh()

        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(2, second.items.size)
        assertEquals(1, machine.calls.size)
        assertTrue(machine.calls.single().contains("read"))
    }

    @Test
    fun aSubagentRolloutIsNotChosenEvenWhenItWasWrittenLater() = runBlocking {
        rollout(body = userLine("parent") + "\n")
        rollout(
            other,
            body = userLine("child") + "\n",
            parent = uuid,
            sourceObject = true,
        )

        val read = reader().refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(uuid, read.sessionId)
        assertEquals(listOf("parent"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun aNonInteractiveExecRunInTheSameCwdDoesNotHideTheTuiConversation() = runBlocking {
        rollout(body = userLine("tui question") + "\n" + assistantLine("tui answer") + "\n")
        execRollout(other, createdMs = 1_100_000L, body = userLine("exec prompt") + "\n")
        execRollout("01a2b3c4-0000-7000-8000-000000000003", createdMs = 1_200_000L, body = userLine("exec again") + "\n")

        val read = reader().refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(uuid, read.sessionId)
        assertEquals(listOf("tui question"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
        assertEquals(listOf("tui answer"), read.items.mapNotNull { (it as? ChatItem.Assistant)?.text })
    }

    @Test
    fun anAnnouncedResumeFindsAnOldRolloutThatPredatesTheTerminal() = runBlocking {
        rollout(body = userLine("resumed") + "\n", createdMs = 500_000L)
        val subject = reader(terminal(createdMs = 2_000_000L, argv = listOf("codex", "resume", uuid)))

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(uuid, read.sessionId)
        assertEquals(listOf("resumed"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun twoEquallyPlausibleRolloutsWaitInsteadOfChoosingOne() = runBlocking {
        rollout(body = userLine("one") + "\n", createdMs = 1_000_000L)
        rollout(other, body = userLine("two") + "\n", createdMs = 1_000_000L)
        val subject = reader(terminal(createdMs = 900_000L))
        machine.clearCalls()

        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
        assertEquals(1, machine.calls.size)
        assertTrue(machine.calls.single().contains("locate"))
    }

    @Test
    fun withoutProcTheLsofDescriptorResolvesTwoSameCwdRolloutsToThePidOwn() = runBlocking {
        val mine = rollout(body = userLine("mine") + "\n", createdMs = 1_000_000L)
        rollout(other, body = userLine("sibling") + "\n", createdMs = 1_000_000L)
        machine = LocalTranscriptExec(home, fakeLsof(listOf(mine)))

        val read = reader(terminal(createdMs = 900_000L, pid = noProcPid)).refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(uuid, read.sessionId)
        assertEquals(listOf("mine"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun withoutProcAndWithoutADescriptorTwoSameCwdRolloutsStayAmbiguous() = runBlocking {
        rollout(body = userLine("one") + "\n", createdMs = 1_000_000L)
        rollout(other, body = userLine("two") + "\n", createdMs = 1_000_000L)
        machine = LocalTranscriptExec(home, fakeLsof(emptyList()))

        val read = reader(terminal(createdMs = 900_000L, pid = noProcPid)).refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
    }

    /** A `PATH` whose first `lsof` prints [paths] in `-Fn` field form for any PID, as macOS lsof does. */
    private fun fakeLsof(paths: List<File>): Map<String, String> {
        val bin = temp.newFolder("fake-lsof")
        val data = File(bin, "lsof.out")
        data.writeText(buildString { paths.forEach { append("p1\nf3\nn${it.absolutePath}\n") } })
        val tool = File(bin, "lsof")
        tool.writeText("#!/bin/sh\ncat '${data.absolutePath}'\n")
        tool.setExecutable(true)
        return mapOf("PATH" to bin.absolutePath + File.pathSeparator + System.getenv("PATH").orEmpty())
    }

    @Test
    fun aCompactAndASpacedRolloutOfOneCwdAreAmbiguousInsteadOfSilentlyPickingOne() = runBlocking {
        val spaced = "01a2b3c4-0000-7000-8000-000000000002"
        rollout(body = userLine("compact") + "\n")
        val spacedFile = File(home, ".codex/sessions/2026/11/29/rollout-2026-11-29T10-00-00-$spaced.jsonl")
        spacedFile.writeText(
            """{"type": "session_meta", "payload": {"id": "$spaced", "cwd": "$cwd", "timestamp": "2026-11-29T10:00:00Z"}}""" +
                "\n" + userLine("spaced") + "\n",
        )

        val read = reader(terminal(createdMs = 900_000L)).refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
    }

    @Test
    fun anAnnouncedResumeFindsAnOldSpacedRolloutAlongsideANewerCompactOne() = runBlocking {
        val spaced = "01a2b3c4-0000-7000-8000-000000000002"
        val spacedFile = File(home, ".codex/sessions/2026/11/29/rollout-2026-11-29T10-00-00-$spaced.jsonl")
        spacedFile.parentFile?.mkdirs()
        spacedFile.writeText(
            """{"type": "session_meta", "payload": {"id": "$spaced", "cwd": "$cwd", "timestamp": "2026-11-29T10:00:00Z"}}""" +
                "\n" + userLine("resumed") + "\n",
        )
        spacedFile.setLastModified(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
        rollout(body = userLine("newer") + "\n", createdMs = 1_000_000L)

        val read = reader(terminal(createdMs = 900_000L, argv = listOf("codex", "resume", spaced))).refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(spaced, read.sessionId)
        assertEquals(listOf("resumed"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun truncatingTheRolloutResetsTheWindowInsteadOfMergingTwoConversations() = runBlocking {
        val file = rollout(body = userLine("old one") + "\n" + userLine("old two") + "\n")
        val subject = reader()
        val first = subject.refresh()
        assertEquals(listOf("old two"), userTexts(first.items))
        assertTrue(first.hasEarlier)

        file.writeText(meta(uuid) + "\n" + userLine("fresh") + "\n")
        machine.clearCalls()
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(listOf("fresh"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
        assertEquals(uuid, read.sessionId)
    }

    @Test
    fun aTruncatedCandidateWindowWaitsInsteadOfPickingItsOnlyEntry() = runBlocking {
        machine.nextResult = ExecResult(0, locateFrame(uuid, open = false, more = true), "", false, false)

        val read = reader(terminal(createdMs = 900_000L)).refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
    }

    @Test
    fun aRolloutReplacedByALargerFileAfterTheCursorIsNotMergedWithTheOldConversation() = runBlocking {
        val file = rollout(body = userLine("old one") + "\n" + userLine("old two") + "\n")
        val subject = reader()
        assertEquals(listOf("old two"), userTexts(subject.refresh().items))

        // The same path now holds a newer, larger conversation. An increment at the old cursor lands inside it, so
        // without the first-line check the new tail would be appended to the old items.
        file.writeText(
            meta(other) + "\n" + userLine("new one") + "\n" + userLine("new two") + "\n" + userLine("new three") + "\n",
        )
        machine.clearCalls()
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(other, read.sessionId)
        assertTrue(read.sessionChanged)
        assertEquals(listOf("new three"), userTexts(read.items))
        assertTrue(read.hasEarlier)
    }

    @Test
    fun aRolloutReplacedByAnEqualSizedFileStillAdoptsTheConfirmedNewIdentity() = runBlocking {
        val file = rollout(body = userLine("old one") + "\n")
        val subject = reader()
        assertEquals(listOf("old one"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })
        val replacement = meta(other) + "\n" + userLine("new one") + "\n"
        assertEquals(file.length(), replacement.toByteArray().size.toLong())

        file.writeText(replacement)
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(other, read.sessionId)
        assertEquals(listOf("new one"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun aBackwardPageAfterAnInPlaceReplacementDoesNotMixTheTwoConversations() = runBlocking {
        val line = """{"type":"event_msg","payload":{"type":"warning","message":"%s"}}"""
        val oldBody = buildString {
            repeat(450) { index -> append(line.format("old-$index-" + "x".repeat(600))).append('\n') }
        }
        val file = rollout(body = oldBody)
        val subject = reader()
        val first = subject.refresh()
        assertTrue(first.hasEarlier)
        assertTrue(first.items.all { (it as? ChatItem.Notice)?.detail?.startsWith("old-") == true })

        val newBody = buildString {
            repeat(520) { index -> append(line.format("new-$index-" + "x".repeat(600))).append('\n') }
        }
        file.writeText(meta(other) + "\n" + newBody)
        val page = subject.earlier()

        assertEquals(ChatReadStatus.Ready, page.status)
        assertEquals(other, page.sessionId)
        assertTrue(page.sessionChanged)
        assertTrue(page.items.isNotEmpty())
        assertTrue(page.items.all { (it as? ChatItem.Notice)?.detail?.startsWith("new-") == true })
    }

    @Test
    fun aReplacementThatDoesNotConfirmThisTerminalsCwdIsNeverApplied() = runBlocking {
        val file = rollout(body = userLine("old one") + "\n")
        val subject = reader()
        assertEquals(listOf("old one"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })

        file.writeText(
            meta(other, directory = "/home/u/other") + "\n" + userLine("stranger") + "\n" + userLine("more") + "\n",
        )
        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
        assertNull(read.sessionId)
    }

    @Test
    fun aReplacementByASpawnedAgentRolloutIsNeverApplied() = runBlocking {
        val file = rollout(body = userLine("old one") + "\n")
        val subject = reader()
        assertEquals(listOf("old one"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })

        file.writeText(
            meta(other, parent = uuid, sourceObject = true) + "\n" + userLine("child") + "\n" + userLine("more") + "\n",
        )
        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
    }

    @Test
    fun aReadWithoutAConfirmedSessionLineIsNotApplied() = runBlocking {
        val file = rollout(body = userLine("old one") + "\n")
        val subject = reader()
        assertEquals(listOf("old one"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })

        val start = file.length()
        val appended = assistantLine("unattributed") + "\n"
        val size = start + appended.toByteArray().size
        machine.nextResult = ExecResult(
            code = 0,
            stdout = buildString {
                append("@whistl-codex 1\n@file direct\n@size ").append(size).append('\n')
                append("@start ").append(start).append("\n@data\n")
                append(Base64.getEncoder().encodeToString(appended.toByteArray())).append('\n')
                append("@end\n")
            },
            stderr = "",
            timedOut = false,
            truncated = false,
        )

        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertTrue(read.items.isEmpty())
    }

    @Test
    fun clearFollowsTheRolloutHeldOpenByTheSamePidEvenWhenTheReaderOpenedIdle() = runBlocking {
        rollout(body = userLine("before clear") + "\n")
        val subject = reader(terminal())
        assertEquals(listOf("before clear"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })

        rollout(other, body = userLine("after clear") + "\n", createdMs = 1_100_000L)
        clock += 15_000L
        machine.nextResult = ExecResult(0, locateFrame(other, open = true, createdMs = 1_100_000L), "", false, false)
        machine.clearCalls()
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertTrue(read.sessionChanged)
        assertEquals(other, read.sessionId)
        assertEquals(listOf("after clear"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun aBackwardPageKeepsTheIdsAlreadyOnScreenAndCanReachTheStart() = runBlocking {
        val line = """{"type":"event_msg","payload":{"type":"warning","message":"%s"}}"""
        val body = buildString {
            repeat(450) { index ->
                append(line.format("warning-$index-" + "x".repeat(600))).append('\n')
            }
        }
        rollout(body = body)
        val subject = reader()

        val first = subject.refresh()
        assertEquals(ChatReadStatus.Ready, first.status)
        assertTrue(first.hasEarlier)
        assertTrue(first.items.isNotEmpty())
        val oldLast = first.items.last()

        val earlier = subject.earlier()

        assertEquals(ChatReadStatus.Ready, earlier.status)
        assertTrue(earlier.items.size > first.items.size)
        assertEquals(oldLast, earlier.items.last())
        val earlierById = earlier.items.associateBy { it.id }
        for (item in first.items) assertEquals(item, earlierById[item.id])
        assertFalse(earlier.hasEarlier)
    }

    @Test
    fun aHugePagedWindowDetachesAtTheSixHundredItemCap() = runBlocking {
        val line = """{"type":"event_msg","payload":{"type":"warning","message":"%s"}}"""
        val body = buildString {
            repeat(4200) { index ->
                append(line.format("warning-$index-" + "x".repeat(40))).append('\n')
            }
        }
        rollout(body = body)
        val subject = reader()
        assertEquals(200, subject.refresh().items.size)

        val earlier = subject.earlier()

        assertTrue(earlier.detached)
        assertTrue(earlier.items.size <= 600)
        assertTrue(earlier.hasEarlier)
    }

    @Test
    fun theInitialWindowStartsAtTheMostRecentPromptAndKeepsWhatFollowsIt() = runBlocking {
        val older = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n"
        rollout(
            body = older + userLine("current prompt") + "\n" +
                assistantLine("current answer") + "\n" +
                thoughtLine("checking") + "\n" +
                toolLine("ls", "listed files") + "\n",
        )

        val read = reader().refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        val offset = (meta(uuid) + "\n" + older).toByteArray().size.toLong()
        assertEquals(offset * 4096L, read.items.first().id)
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
        rollout(
            body = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer") + "\n",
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
        rollout(body = assistantLine("only answer") + "\n")
        val assistantOnly = reader().refresh()

        assertEquals(listOf("only answer"), streams(assistantOnly.items))
        assertFalse(assistantOnly.hasEarlier)

        rollout(body = warningLine("careful") + "\n")
        val noticeOnly = reader().refresh()

        assertEquals("careful", (noticeOnly.items.single() as ChatItem.Notice).detail)
        assertEquals(ChatNoticeKind.Harness, (noticeOnly.items.single() as ChatItem.Notice).kind)
        assertFalse(noticeOnly.hasEarlier)
    }

    @Test
    fun aSinglePromptAtTheStartOfTheRolloutHasNoEarlierPages() = runBlocking {
        rollout(body = userLine("only prompt") + "\n" + assistantLine("only answer") + "\n")

        val read = reader().refresh()

        val offset = (meta(uuid) + "\n").toByteArray().size.toLong()
        assertEquals(offset * 4096L, read.items.first().id)
        assertEquals(listOf("only prompt"), userTexts(read.items))
        assertFalse(read.hasEarlier)
    }

    @Test
    fun aLiveAppendKeepsTheInitialTurnAndAddsTheNewPromptAndReply() = runBlocking {
        val file = rollout(
            body = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer") + "\n",
        )
        val subject = reader()
        val initial = subject.refresh()
        val ids = initial.items.map { it.id }

        file.appendText(userLine("new prompt") + "\n" + assistantLine("new answer") + "\n")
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
        rollout(
            body = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer") + "\n",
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
        val file = rollout(body = userLine("start") + "\n" + assistantLine("before background") + "\n")
        val subject = reader()
        val initial = subject.refresh()
        assertEquals(ChatReadStatus.Ready, initial.status)

        val padding = "x".repeat(4_000)
        val delta = buildString {
            repeat(75) { i ->
                append(assistantLine("chunk-$i-$padding")).append('\n')
            }
            append(assistantLine("final codex answer after background")).append('\n')
        }
        assertTrue("delta must exceed one 256 KiB read", delta.toByteArray().size > 256 * 1024)
        file.appendText(delta)

        machine.clearCalls()
        val refreshed = subject.refresh()

        assertEquals(ChatReadStatus.Ready, refreshed.status)
        assertTrue("expected more than one exec to drain the delta", machine.calls.size >= 2)
        assertEquals(
            "final codex answer after background",
            (refreshed.items.last() as ChatItem.Assistant).text,
        )
    }

    @Test
    fun aPartialLastLineIsReadOnceItIsCompleted() = runBlocking {
        val file = rollout(body = "{\"type\":\"event_msg\",\"payload\":{\"type\":\"warning\",\"message\":\"pending\"}}")
        val subject = reader()

        val first = subject.refresh()
        assertTrue(first.items.isEmpty())
        assertEquals(2, machine.calls.size)

        file.appendText("\n")
        machine.clearCalls()
        val second = subject.refresh()

        assertEquals(1, second.items.size)
        assertEquals(1, machine.calls.size)
    }
}
