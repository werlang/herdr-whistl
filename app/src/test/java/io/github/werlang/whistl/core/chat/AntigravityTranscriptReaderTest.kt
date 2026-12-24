package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.AntigravityStore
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
 * The Antigravity reader over a synthetic `$HOME/.gemini/antigravity-cli/brain` tree (SPEC §2.5). The production fixed
 * shell command runs against temporary files, so discovery, offsets, truncation, file replacement and pagination are real
 * while no conversation from this machine is read.
 */
class AntigravityTranscriptReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var brain: File
    private lateinit var store: AntigravityStore
    private lateinit var script: String
    private lateinit var machine: LocalTranscriptExec
    private var clock: Long = 0L
    private val cwd = "/home/u/project"
    private val uuid = "01a2b3c4-0000-7000-8000-000000000001"
    private val other = "01a2b3c4-0000-7000-8000-000000000002"

    @Before
    fun setUp() {
        assumeTrue("POSIX base64/head/tail are needed for the filesystem tests", LocalTranscriptExec.available())
        home = temp.newFolder("home")
        brain = File(home, ".gemini/antigravity-cli/brain")
        brain.mkdirs()
        store = AntigravityStore(home)
        machine = LocalTranscriptExec(home)
        script = File(Fixtures.repoRoot(), "app/src/main/assets/${AntigravityTranscriptCommand.ASSET_PATH}").readText()
        clock = System.currentTimeMillis()
    }

    private fun terminal(
        createdMs: Long = 900_000L,
        argv: List<String> = listOf("agy"),
        pid: Long = 4242L,
        directory: String? = cwd,
    ): Terminal = Terminal(
        address = "t1",
        name = "antigravity",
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
        agentApp = "antigravity",
        foreground = Foreground(pid = pid, name = "agy", argv = argv, cwd = directory),
    )

    /** Creates the synthetic summaries database; metadata tests skip when python3 is unavailable. */
    private fun metadata(vararg rows: AntigravityStore.Row) {
        assumeTrue("python3 with sqlite3 is needed for the metadata fallback", AntigravityStore.available())
        store.create(*rows)
    }

    /** A `file:` URI for [path], as Antigravity writes it into `workspace_uris`. */
    private fun uri(path: String = cwd): String = File(path).toURI().toString()

    private fun reader(subject: Terminal = terminal()): AntigravityTranscriptReader =
        AntigravityTranscriptReader(subject, script, machine) { clock }

    private fun userLine(text: String): String =
        """{"type":"USER_INPUT","content":"$text","source":"USER_EXPLICIT","status":"DONE","step_index":0}"""

    private fun assistantLine(text: String): String =
        """{"type":"PLANNER_RESPONSE","thinking":"","content":"$text","source":"MODEL","status":"DONE","step_index":1}"""

    private fun assistantWithToolLine(thinking: String, callId: String, command: String): String =
        """{"type":"PLANNER_RESPONSE","thinking":"$thinking","content":"","source":"MODEL","status":"DONE","step_index":1,"tool_calls":[{"id":"$callId","name":"run_command","args":{"command":"$command"}}]}"""

    private fun toolResultLine(callId: String, output: String): String =
        """{"type":"GENERIC","content":"$output","tool_call_id":"$callId","status":"DONE"}"""

    private fun warningLine(text: String): String =
        """{"type":"WARNING_MESSAGE","content":"$text"}"""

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

    private fun transcript(
        id: String = uuid,
        name: String = "transcript_full.jsonl",
        body: String,
    ): File {
        val file = File(brain, "$id/.system_generated/logs/$name")
        file.parentFile?.mkdirs()
        file.writeText(body)
        return file
    }

    private fun replaceFile(file: File, body: String) {
        val replacement = File(file.parentFile, "${file.name}.new")
        replacement.writeText(body)
        file.delete()
        replacement.renameTo(file)
    }

    private fun rel(id: String = uuid, name: String = "transcript_full.jsonl"): String =
        "$id/.system_generated/logs/$name"

    @Test
    fun theFirstRefreshLocatesTheExactWorkspaceMetadataTranscriptAndTheSteadyStateReadsOnlyNewBytes() = runBlocking {
        val file = transcript(body = userLine("hello") + "\n")
        transcript(other, body = userLine("other") + "\n")
        metadata(
            AntigravityStore.Row(uuid, listOf(uri())),
            AntigravityStore.Row(other, listOf(uri("/home/u/other"))),
        )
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
        assertEquals(listOf("hello"), second.items.mapNotNull { (it as? ChatItem.User)?.text })
        assertEquals(listOf("hi"), second.items.mapNotNull { (it as? ChatItem.Assistant)?.text })
        assertEquals(1, machine.calls.size)
        assertTrue(machine.calls.single().contains("read"))
    }

    @Test
    fun aConfirmedSessionSurvivesTheDescriptorDisappearingEvenWhenAStaleResumeArgvRemains() = runBlocking {
        transcript(body = userLine("confirmed") + "\n")
        transcript(other, body = userLine("stale argv") + "\n")
        val lock = File(home, ".gemini/antigravity-cli/presence/$uuid.lock")
        lock.parentFile?.mkdirs()
        lock.writeText("")
        val holder = holdOpen(lock) ?: return@runBlocking
        lateinit var subject: AntigravityTranscriptReader
        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the presence lock", waitForOpen(holder.pid, lock))
            subject = reader(
                terminal(foregroundArgv = listOf("agy", "--conversation", other), pid = holder.pid),
            )
            val first = subject.refresh()

            assertEquals(ChatReadStatus.Ready, first.status)
            assertEquals(uuid, first.sessionId)
            assertEquals(listOf("confirmed"), first.items.mapNotNull { (it as? ChatItem.User)?.text })
        } finally {
            holder.close()
        }

        clock += 11_000L
        machine.clearCalls()
        val second = subject.refresh()

        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(uuid, second.sessionId)
        assertFalse(second.sessionChanged)
        assertEquals(listOf("confirmed"), second.items.mapNotNull { (it as? ChatItem.User)?.text })

        clock += 11_000L
        val third = subject.refresh()

        assertEquals(ChatReadStatus.Ready, third.status)
        assertEquals(uuid, third.sessionId)
        assertEquals(listOf("confirmed"), third.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun aPendingResumeHintOnTheFirstLocateWaitsInsteadOfAdoptingTheCwdConversation() = runBlocking {
        transcript(body = userLine("cwd candidate") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader(terminal(foregroundArgv = listOf("agy", "--conversation", other)))

        val first = subject.refresh()

        assertEquals(ChatReadStatus.WaitingTranscript, first.status)
        assertEquals(other, first.sessionId)
        assertTrue(first.items.isEmpty())

        machine.clearCalls()
        val second = subject.refresh()

        assertEquals(ChatReadStatus.WaitingTranscript, second.status)
        assertEquals(other, second.sessionId)
        assertTrue(second.items.isEmpty())
    }

    @Test
    fun onlyAResumeFlagNamesTheSessionAndLabelsOrPromptTextDoNot() {
        val labelled = terminal().copy(
            labels = mapOf("whistl.name" to other, "whistl.space" to other),
        )
        assertNull(AntigravityCommandLine.sessionHint(labelled))

        val prompt = terminal(foregroundArgv = listOf("agy", "--prompt", "compare $other and $uuid"))
        assertNull(AntigravityCommandLine.sessionHint(prompt))

        val resumed = terminal(foregroundArgv = listOf("agy", "--prompt", "use $other", "--conversation", uuid))
        assertEquals(AntigravitySessionHint(uuid), AntigravityCommandLine.sessionHint(resumed))

        val shell = terminal(foregroundArgv = listOf("sh", "-c", "exec agy --resume $uuid"))
        assertEquals(AntigravitySessionHint(uuid), AntigravityCommandLine.sessionHint(shell))

        val otherCli = terminal(foregroundArgv = listOf("node", "/tmp/another-cli.js", "--conversation", uuid))
        assertNull(AntigravityCommandLine.sessionHint(otherCli))
    }

    @Test
    fun aLabelUuidNeverOverridesTheWorkspaceMetadataConversation() = runBlocking {
        transcript(body = userLine("target") + "\n")
        transcript(other, body = userLine("other") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader(
            terminal(foregroundArgv = listOf("agy", "--prompt", "mentions $other")).copy(
                labels = mapOf("whistl.name" to other, "whistl.space" to other),
            ),
        )

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(uuid, read.sessionId)
        assertEquals(listOf("target"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun aPendingSessionNamedByTheCurrentDescriptorWaitsWithoutFallingBackToAnotherConversation() = runBlocking {
        transcript(body = userLine("loaded") + "\n")
        val lock = File(home, ".gemini/antigravity-cli/presence/$other.lock")
        lock.parentFile?.mkdirs()
        lock.writeText("")
        val holder = holdOpen(lock) ?: return@runBlocking
        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the presence lock", waitForOpen(holder.pid, lock))
            val subject = reader(
                terminal(foregroundArgv = listOf("agy", "--conversation", uuid), pid = holder.pid),
            )

            val first = subject.refresh()

            assertEquals(ChatReadStatus.WaitingTranscript, first.status)
            assertEquals(other, first.sessionId)
            assertTrue(first.items.isEmpty())

            machine.clearCalls()
            val second = subject.refresh()

            assertEquals(ChatReadStatus.WaitingTranscript, second.status)
            assertEquals(other, second.sessionId)
            assertTrue(second.items.isEmpty())
        } finally {
            holder.close()
        }
    }

    @Test
    fun anOldInitialHintDoesNotRevertTheLoadedConversation() = runBlocking {
        transcript(body = userLine("target") + "\n")
        transcript(other, body = userLine("old hint") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        assertEquals(uuid, subject.refresh().sessionId)

        subject.updateTarget(
            terminal(directory = null).copy(
                cwd = null,
                argv = listOf("agy", "--conversation", other),
                foreground = null,
            ),
        )
        clock += 11_000L
        val second = subject.refresh()

        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(uuid, second.sessionId)
        assertEquals(listOf("target"), second.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun anEmptyCwdStillLocatesByHint() = runBlocking {
        transcript(body = userLine("hinted") + "\n")
        val argv = listOf("agy", "--conversation", uuid)
        val subject = reader(
            terminal(directory = null).copy(
                cwd = null,
                foreground = Foreground(pid = 4242L, name = "agy", argv = argv, cwd = null),
            ),
        )

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(uuid, read.sessionId)
        assertEquals(listOf("hinted"), read.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun aTruncatedFileIsReadAgainFromItsTailInsteadOfMergingTwoConversations() = runBlocking {
        val file = transcript(body = userLine("first") + "\n" + assistantLine("older answer") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        val first = subject.refresh()
        assertEquals(1, first.items.count { it is ChatItem.User })
        assertEquals(1, first.items.count { it is ChatItem.Assistant })

        file.writeText(userLine("new") + "\n")
        machine.clearCalls()
        val second = subject.refresh()

        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(listOf("new"), second.items.mapNotNull { (it as? ChatItem.User)?.text })
        assertFalse(second.items.any { it is ChatItem.Assistant })
        assertTrue(machine.calls.size <= 2)
    }

    @Test
    fun aReplacedFileOfTheSameSizeIsDetectedByItsFileId() = runBlocking {
        val one = userLine("one")
        val two = userLine("two")
        assertEquals("the fixture lines must have the same size", one.length, two.length)
        val file = transcript(body = one + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        val first = subject.refresh()
        assertEquals(listOf("one"), first.items.mapNotNull { (it as? ChatItem.User)?.text })

        replaceFile(file, two + "\n")
        machine.clearCalls()
        val second = subject.refresh()

        assertEquals(ChatReadStatus.Ready, second.status)
        assertEquals(listOf("two"), second.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun theFullTranscriptReplacesTheCompressedOneAfterTheQuietInterval() = runBlocking {
        transcript(name = "transcript.jsonl", body = userLine("compressed") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        assertEquals(listOf("compressed"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })

        transcript(body = userLine("full") + "\n")
        clock += 11_000L
        val second = subject.refresh()

        assertTrue(second.sessionChanged)
        assertEquals(listOf("full"), second.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun theFullTranscriptUpgradesTheLoadedSessionWithoutCwdHintOrDescriptor() = runBlocking {
        transcript(name = "transcript.jsonl", body = userLine("compressed") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        assertEquals(listOf("compressed"), subject.refresh().items.mapNotNull { (it as? ChatItem.User)?.text })

        val noCwd = terminal(directory = null).copy(
            cwd = null,
            foreground = Foreground(pid = 4242L, name = "agy", argv = listOf("agy"), cwd = null),
        )
        subject.updateTarget(noCwd)
        transcript(body = userLine("full") + "\n")
        clock += 11_000L
        val second = subject.refresh()

        assertTrue(second.sessionChanged)
        assertEquals(listOf("full"), second.items.mapNotNull { (it as? ChatItem.User)?.text })
    }

    @Test
    fun twoEquallyPlausibleMetadataTranscriptsWaitInsteadOfGuessing() = runBlocking {
        transcript(body = userLine("one") + "\n")
        transcript(other, body = userLine("two") + "\n")
        metadata(
            AntigravityStore.Row(uuid, listOf(uri())),
            AntigravityStore.Row(other, listOf(uri())),
        )
        val subject = reader(terminal(createdMs = 0L))
        machine.clearCalls()

        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertEquals(1, machine.calls.size)
        assertTrue(machine.calls.single().contains("locate"))
    }

    @Test
    fun aBackwardPageKeepsTheIdsOfTheMessagesAlreadyOnScreen() = runBlocking {
        val body = buildString {
            repeat(400) { index ->
                append(userLine("message-$index-" + "x".repeat(900))).append('\n')
            }
        }
        transcript(body = body)
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        machine.clearCalls()
        val first = subject.refresh()
        assertTrue(first.items.isNotEmpty())
        assertTrue(subject.hasEarlier)
        val newestId = first.items.last().id
        val newestText = (first.items.last() as ChatItem.User).text

        val earlier = subject.earlier()

        assertEquals(ChatReadStatus.Ready, earlier.status)
        assertTrue(earlier.items.size > first.items.size)
        val stillThere = earlier.items.single { it.id == newestId } as ChatItem.User
        assertEquals(newestText, stillThere.text)
    }

    @Test
    fun theInitialWindowStartsAtTheMostRecentPromptAndKeepsWhatFollowsIt() = runBlocking {
        val older = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n"
        transcript(
            body = older + userLine("current prompt") + "\n" +
                assistantLine("current answer") + "\n" +
                assistantWithToolLine("checking", "call-2", "ls") + "\n" +
                toolResultLine("call-2", "listed files") + "\n",
        )
        metadata(AntigravityStore.Row(uuid, listOf(uri())))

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
        transcript(
            body = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer") + "\n",
        )
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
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
        transcript(body = assistantLine("only answer") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val assistantOnly = reader().refresh()

        assertEquals(listOf("only answer"), streams(assistantOnly.items))
        assertFalse(assistantOnly.hasEarlier)

        transcript(body = warningLine("careful") + "\n")
        val noticeOnly = reader().refresh()

        assertEquals("careful", (noticeOnly.items.single() as ChatItem.Notice).detail)
        assertEquals(ChatNoticeKind.Harness, (noticeOnly.items.single() as ChatItem.Notice).kind)
        assertFalse(noticeOnly.hasEarlier)
    }

    @Test
    fun aSinglePromptAtTheStartOfTheTranscriptHasNoEarlierPages() = runBlocking {
        transcript(body = userLine("only prompt") + "\n" + assistantLine("only answer") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))

        val read = reader().refresh()

        assertEquals(0L, read.items.first().id)
        assertEquals(listOf("only prompt"), userTexts(read.items))
        assertFalse(read.hasEarlier)
    }

    @Test
    fun aLiveAppendKeepsTheInitialTurnAndAddsTheNewPromptAndReply() = runBlocking {
        val file = transcript(
            body = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer") + "\n",
        )
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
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
        transcript(
            body = userLine("older prompt") + "\n" + assistantLine("older answer") + "\n" +
                userLine("current prompt") + "\n" + assistantLine("current answer") + "\n",
        )
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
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
    fun aMissingTranscriptIsWaitingAndKeepsItsName() = runBlocking {
        val file = transcript(body = userLine("hello") + "\n")
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val subject = reader()
        assertEquals(ChatReadStatus.Ready, subject.refresh().status)

        file.delete()
        clock += 11_000L
        val second = subject.refresh()

        assertEquals(ChatReadStatus.WaitingTranscript, second.status)
        assertEquals(uuid, second.sessionId)
    }

    @Test
    fun incrementalRefreshDrainsDeltaLargerThanOneRead() = runBlocking {
        val id = "11111111-2222-4333-8444-555555555555"
        val file = transcript(
            id = id,
            body = userLine("start") + "\n" + assistantLine("before background") + "\n",
        )
        val subject = reader(terminal(foregroundArgv = listOf("agy", "--resume", id)))
        val initial = subject.refresh()
        assertEquals(ChatReadStatus.Ready, initial.status)

        val padding = "x".repeat(4_000)
        val delta = buildString {
            repeat(75) { i ->
                append(assistantLine("chunk-$i-$padding")).append('\n')
            }
            append(assistantLine("final antigravity answer after background")).append('\n')
        }
        assertTrue("delta must exceed one 256 KiB read", delta.toByteArray().size > 256 * 1024)
        file.appendText(delta)

        machine.clearCalls()
        val refreshed = subject.refresh()

        assertEquals(ChatReadStatus.Ready, refreshed.status)
        assertTrue("expected more than one exec to drain the delta", machine.calls.size >= 2)
        assertEquals(
            "final antigravity answer after background",
            (refreshed.items.last() as ChatItem.Assistant).text,
        )
    }

    @Test
    fun theAdapterUsesTheForegroundProcessAndNeverAStaleTerminalArgvOrTheDisplayName() {
        val adapter = AntigravityTranscriptAdapter(script)

        assertTrue(adapter.matches(terminal(foregroundArgv = listOf("agy"))))
        assertTrue(adapter.matches(terminal(foregroundArgv = listOf("sh", "-c", "exec agy"))))
        assertTrue(adapter.matches(terminal().copy(agentApp = "agy", foreground = null)))
        assertFalse(
            adapter.matches(
                terminal(foregroundArgv = listOf("bash")).copy(
                    argv = listOf("agy"),
                    foreground = Foreground(pid = 7L, name = "bash", argv = listOf("bash"), cwd = cwd),
                ),
            ),
        )
        assertFalse(
            adapter.matches(
                terminal().copy(
                    name = "Antigravity",
                    argv = listOf("bash"),
                    foreground = null,
                    agentApp = null,
                ),
            ),
        )
        assertEquals("antigravity", adapter.id)
        val plainShell = terminal(foregroundArgv = listOf("bash")).copy(
            agentApp = null,
            name = "Antigravity",
            foreground = Foreground(pid = 4242L, name = "bash", argv = listOf("bash"), cwd = cwd),
        )
        assertNull(ChatHarnessNames.unsupported(plainShell))
        assertNotEquals("Antigravity", ChatHarnessNames.unsupported(plainShell))
    }

    /** A terminal whose foreground argv is the session hint carrier. */
    private fun terminal(foregroundArgv: List<String>, pid: Long = 4242L): Terminal = terminal(pid = pid).copy(
        foreground = Foreground(pid = pid, name = "agy", argv = foregroundArgv, cwd = cwd),
    )

    /** A shell that keeps [files] open on descriptors 3..n, so `/proc/<pid>/fd` can name them. */
    private class Holder(val process: Process, val pid: Long) : AutoCloseable {
        override fun close() {
            process.destroyForcibly()
        }
    }

    /** Starts a holder for [files] and waits for its PID, or returns `null` when the fixture cannot start. */
    private fun holdOpen(vararg files: File): Holder? {
        if (files.isEmpty()) return null
        val pidFile = File(temp.newFolder("holder"), "pid")
        val command = buildString {
            append("echo \$\$ > \"\$1\"; ")
            files.indices.forEach { index ->
                append("exec ${index + 3}<\"\$${index + 2}\"; ")
            }
            append("sleep 30")
        }
        val argv = mutableListOf("sh", "-c", command, "sh", pidFile.absolutePath)
        files.forEach { argv += it.absolutePath }
        val process = ProcessBuilder(argv).start()
        val pid = waitForPid(pidFile)
        if (pid == null) {
            process.destroyForcibly()
            return null
        }
        return Holder(process, pid)
    }

    /** Waits for the holder shell to write its own PID, so the test needs no JVM-only `Process.pid()` API. */
    private fun waitForPid(file: File): Long? {
        repeat(200) {
            val pid = try {
                file.readText().trim().toLongOrNull()
            } catch (e: Exception) {
                null
            }
            if (pid != null && pid > 0L) return pid
            Thread.sleep(10L)
        }
        return null
    }

    /** Waits for the holder shell to open [file] on a descriptor so `/proc/<pid>/fd` can name it. */
    private fun waitForOpen(pid: Long, file: File): Boolean {
        val directory = File("/proc/$pid/fd")
        repeat(200) {
            val open = directory.listFiles()?.any { descriptor ->
                try {
                    descriptor.canonicalFile == file.canonicalFile
                } catch (e: Exception) {
                    false
                }
            } == true
            if (open) return true
            Thread.sleep(10L)
        }
        return false
    }
}
