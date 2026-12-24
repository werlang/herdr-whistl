package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.LocalTranscriptExec
import io.github.werlang.whistl.support.OpenCodeStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The OpenCode reader over a synthetic SQLite store on this host (SPEC §2.5). The production Python command runs with
 * `HOME` pointed at the temporary folder, so selection, paging and dynamic titles are real; no real session is read.
 */
class OpenCodeTranscriptReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var script: String
    private lateinit var store: OpenCodeStore
    private lateinit var machine: LocalTranscriptExec

    @Before
    fun setUp() {
        assumeTrue("python3 with sqlite3 is needed for the store tests", OpenCodeStore.available())
        home = temp.newFolder("home")
        store = OpenCodeStore(home)
        store.create()
        script = File(Fixtures.repoRoot(), "app/src/main/assets/${OpenCodeTranscriptCommand.ASSET_PATH}").readText()
        machine = LocalTranscriptExec(home)
    }

    private fun terminal(
        title: String? = "OC | Build feature",
        directory: String = "/home/u/project",
        pid: Long = 4242L,
        app: String = "opencode",
        createdMs: Long = 900L,
        address: String = "t1",
    ): Terminal = Terminal(
        address = address,
        name = "opencode",
        argv = listOf("opencode"),
        cwd = directory,
        labels = emptyMap(),
        state = TerminalState.Live,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = createdMs,
        finishedMs = null,
        title = title,
        pid = pid,
        signal = null,
        reason = null,
        keep = false,
        agentApp = app,
        foreground = Foreground(pid = pid, name = "opencode", argv = listOf("opencode"), cwd = directory),
    )

    private fun reader(subject: Terminal = terminal()): OpenCodeTranscriptReader =
        OpenCodeTranscriptReader(subject, script, machine)

    /** Load the two independent conversations used by the terminal isolation tests. */
    private fun twoTerminals() {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-two-terminals.json"))
    }

    /** Insert one synthetic untitled conversation and its user message. */
    private fun insertUntitled(id: String, created: Long) {
        val code = """
            import sqlite3, sys
            c = sqlite3.connect(sys.argv[1])
            c.execute("insert into session_v2 values (?,null,'/home/u/project',null,null,?,?)", (sys.argv[2], int(sys.argv[3]), int(sys.argv[3])))
            c.execute("insert into session_message values (?,?,'user',1,?,?,?)", ('m-' + sys.argv[2], sys.argv[2], int(sys.argv[3]), int(sys.argv[3]), '{"text":"untitled question","files":[]}'))
            c.commit()
            c.close()
        """.trimIndent()
        assertEquals(0, store.python(code, store.database.absolutePath, id, created.toString()).first)
    }

    /** Assert both the identity and the complete visible text of a synthetic conversation. */
    private fun assertConversation(read: ChatRead, id: String, name: String) {
        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(id, read.sessionId)
        assertEquals(listOf("$name question", "$name answer"), read.items.map {
            when (it) {
                is ChatItem.User -> it.text
                is ChatItem.Assistant -> it.text
                else -> error("unexpected item")
            }
        })
    }

    /** Deletes every `ses_main` row so a test can build an exact transcript from scratch. */
    private fun clearMessages() {
        assertEquals(
            0,
            store.python(
                "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); " +
                    "c.execute(\"delete from session_message where session_id='ses_main'\"); c.commit(); c.close()",
                store.database.absolutePath,
            ).first,
        )
    }

    @Test
    fun aTerminalOnTheOpenCodeHomeScreenNeverAdoptsAnotherTerminalsTitledSession() = runBlocking {
        twoTerminals()
        val read = reader(terminal(title = "OpenCode")).refresh()
        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertNull(read.sessionId)
        assertTrue(read.items.isEmpty())
    }

    @Test
    fun aPlaceholderDoesNotAdoptTheOnlyRecentTitledSession() = runBlocking {
        twoTerminals()
        // After the five-second skew allowance, only beta falls within this terminal's window.
        val read = reader(terminal(title = "OpenCode", createdMs = 7_000L)).refresh()
        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertNull(read.sessionId)
        assertTrue(read.items.isEmpty())
    }

    @Test
    fun newSessionUnderTheSamePidDropsTheTitledConversation() = runBlocking {
        twoTerminals()
        val subject = reader(terminal(title = "OC | Alpha work"))
        assertConversation(subject.refresh(), "ses_alpha", "alpha")
        subject.updateTarget(terminal(title = "OpenCode"))
        val read = subject.refresh()
        assertEquals(ChatReadStatus.WaitingMetadata, read.status)
        assertNull(read.sessionId)
        assertTrue(read.items.isEmpty())
        assertTrue(read.sessionChanged)
    }

    @Test
    fun twoTerminalsInTheSameCwdEachReadOnlyTheirOwnSessionAcrossSwitches() = runBlocking {
        twoTerminals()
        val a = reader(terminal(title = "OC | Alpha work"))
        val b = reader(terminal(title = "OC | Beta work", pid = 4243L, createdMs = 1_900L, address = "t2"))
        repeat(2) {
            assertConversation(a.refresh(), "ses_alpha", "alpha")
            assertConversation(b.refresh(), "ses_beta", "beta")
        }
        a.updateTarget(terminal(title = "OpenCode"))
        val home = a.refresh()
        assertEquals(ChatReadStatus.WaitingMetadata, home.status)
        assertTrue(home.items.isEmpty())
        a.updateTarget(terminal(title = "OC | Alpha work"))
        assertConversation(a.refresh(), "ses_alpha", "alpha")
        assertConversation(b.refresh(), "ses_beta", "beta")
    }

    /** A sole sibling and a previously loaded session both remain unattributed until a real title arrives. */
    @Test
    fun placeholderClearsTheLoadedWindowAndWaitsUntilARealTitle() = runBlocking {
        twoTerminals()
        insertUntitled("ses_sibling", 3_000L)
        val subject = reader(terminal(title = "OC | Alpha work"))
        assertConversation(subject.refresh(), "ses_alpha", "alpha")
        subject.updateTarget(terminal(title = "OpenCode"))
        repeat(2) {
            val read = subject.refresh()
            assertEquals(ChatReadStatus.WaitingMetadata, read.status)
            assertNull(read.sessionId)
            assertTrue(read.items.isEmpty())
            assertFalse(read.hasEarlier)
        }
        assertEquals(ChatReadStatus.WaitingMetadata, subject.earlier().status)
        subject.updateTarget(terminal(title = "OC | Beta work"))
        assertConversation(subject.refresh(), "ses_beta", "beta")
    }

    /** Changed titles cannot reuse the previous session or guess from cwd, and recover when unique. */
    @Test
    fun changedTitleWaitsThroughMissingAndDuplicateMatchesThenRecovers() = runBlocking {
        twoTerminals()
        val subject = reader(terminal(title = "OC | Alpha work"))
        assertConversation(subject.refresh(), "ses_alpha", "alpha")
        subject.updateTarget(terminal(title = "OC | Gamma work"))
        assertTrue(subject.refresh().items.isEmpty())
        val insert = """
            import sqlite3, sys
            c = sqlite3.connect(sys.argv[1])
            for id in ('ses_gamma1', 'ses_gamma2'):
                c.execute("insert into session_v2 values (?,null,'/home/u/project','Gamma work',null,3000,3000)", (id,))
            c.commit()
        """.trimIndent()
        assertEquals(0, store.python(insert, store.database.absolutePath).first)
        assertEquals(ChatReadStatus.WaitingMetadata, subject.refresh().status)
        assertTrue(subject.refresh().items.isEmpty())
        assertEquals(0, store.python("import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); c.execute(\"delete from session_v2 where id='ses_gamma2'\"); c.commit()", store.database.absolutePath).first)
        assertEquals("ses_gamma1", subject.refresh().sessionId)
    }

    /** Fresh named readers and strict readers never fall back to a sibling or a bare title. */
    @Test
    fun freshNamedAndStrictUnrecognizedTitlesWaitForAUniqueMatch() = runBlocking {
        twoTerminals()
        val subject = reader(terminal(title = "OC | Missing", createdMs = 7_000L))
        assertEquals(ChatReadStatus.WaitingMetadata, subject.refresh().status)
        subject.updateTarget(terminal(title = "Beta work", createdMs = 7_000L))
        assertEquals(ChatReadStatus.WaitingMetadata, subject.refresh().status)
        subject.updateTarget(terminal(title = "OC | Beta work", createdMs = 7_000L))
        assertConversation(subject.refresh(), "ses_beta", "beta")
    }

    /** A fresh reader cannot attribute the only cwd sibling without a recognized name. */
    @Test
    fun freshUnrecognizedTitlesWaitForUniqueNamedAttribution() = runBlocking {
        twoTerminals()
        assertEquals(0, store.python("import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); c.execute(\"delete from session_v2 where id='ses_alpha'\"); c.commit()", store.database.absolutePath).first)
        for (initialTitle in listOf(null, "Beta work")) {
            val subject = reader(terminal(title = initialTitle))
            val waiting = subject.refresh()
            assertEquals(ChatReadStatus.WaitingMetadata, waiting.status)
            assertNull(waiting.sessionId)
            assertTrue(waiting.items.isEmpty())
            subject.updateTarget(terminal(title = "OC | Beta work"))
            assertConversation(subject.refresh(), "ses_beta", "beta")
            subject.updateTarget(terminal(title = "arbitrary"))
            assertConversation(subject.refresh(), "ses_beta", "beta")
        }
    }

    /** A failed remote read after a title transition cannot restore the old window. */
    @Test
    fun changedTitleKeepsWindowEmptyOnTransientReadFailure() = runBlocking {
        twoTerminals()
        var fail = false
        val exec = ChatExec { argv ->
            if (fail) ExecResult(1, "", "", false, false) else machine.exec(argv)
        }
        val subject = OpenCodeTranscriptReader(terminal(title = "OC | Alpha work"), script, exec)
        assertConversation(subject.refresh(), "ses_alpha", "alpha")
        subject.updateTarget(terminal(title = "OC | Beta work"))
        fail = true
        val failed = subject.refresh()
        assertEquals(ChatReadStatus.ReadError, failed.status)
        assertTrue(failed.items.isEmpty())
        fail = false
        val recovered = subject.refresh()
        assertConversation(recovered, "ses_beta", "beta")
        assertTrue(recovered.sessionChanged)
    }

    /** A late exchange from the previous title cannot erase a newer successful load. */
    @Test
    fun oldInFlightRefreshDoesNotClearTheNewWindow() = runBlocking {
        twoTerminals()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delayNext = false
        val exec = ChatExec { argv ->
            if (delayNext) {
                delayNext = false
                val result = machine.exec(argv)
                entered.complete(Unit)
                release.await()
                result
            } else machine.exec(argv)
        }
        val subject = OpenCodeTranscriptReader(terminal(title = "OC | Alpha work"), script, exec)
        assertConversation(subject.refresh(), "ses_alpha", "alpha")
        delayNext = true
        val old = async { subject.refresh() }
        entered.await()
        subject.updateTarget(terminal(title = "OC | Beta work"))
        assertConversation(subject.refresh(), "ses_beta", "beta")
        release.complete(Unit)
        assertEquals("ses_beta", old.await().sessionId)
        assertConversation(subject.refresh(), "ses_beta", "beta")
    }

    /** A late page cannot merge into a different session resolved under the same title. */
    @Test
    fun oldEarlierPageDoesNotMergeIntoSameTitleReplacement() = runBlocking {
        for (seq in 8L..30L) {
            store.append(seq, "user", """{"text":"u-$seq","files":[]}""", seq * 1_000L)
        }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delayNext = false
        val exec = ChatExec { argv ->
            if (delayNext) {
                delayNext = false
                val result = machine.exec(argv)
                entered.complete(Unit)
                release.await()
                result
            } else machine.exec(argv)
        }
        val subject = OpenCodeTranscriptReader(terminal(), script, exec)
        assertTrue(subject.refresh().hasEarlier)
        delayNext = true
        val old = async { subject.earlier() }
        entered.await()
        val code = """
            import sqlite3, sys
            c = sqlite3.connect(sys.argv[1])
            c.execute("update session_v2 set title='Old work' where id='ses_main'")
            c.execute("update session_v2 set title='Build feature' where id='ses_new'")
            c.execute("insert into session_message values (?,?,?,?,?,?,?)", ('m-new', 'ses_new', 'user', 31, 31000, 31000, '{"text":"new session","files":[]}'))
            c.commit()
            c.close()
        """.trimIndent()
        assertEquals(0, store.python(code, store.database.absolutePath).first)
        val replacement = subject.refresh()
        assertEquals(ChatReadStatus.Ready, replacement.status)
        assertEquals("ses_new", replacement.sessionId)
        assertEquals(listOf("new session"), replacement.items.map { (it as ChatItem.User).text })
        release.complete(Unit)
        val late = old.await()
        assertEquals(ChatReadStatus.Ready, late.status)
        assertEquals(replacement.sessionId, late.sessionId)
        assertEquals(replacement.items, late.items)
        assertEquals(replacement.hasEarlier, late.hasEarlier)
    }

    @Test
    fun refreshFollowsTheTuiTitleInTheExactDirectoryAndSkipsTheChild() = runBlocking {
        val subject = reader()

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals("ses_main", read.sessionId)
        assertEquals(8, read.items.size)
        assertEquals("visible prompt", (read.items[0] as ChatItem.User).text)
        assertEquals(1, (read.items[0] as ChatItem.User).images)
        assertEquals("check the file first", (read.items[1] as ChatItem.Thought).text)
        assertEquals("I will inspect it.", (read.items[2] as ChatItem.Assistant).text)
        assertEquals(ChatToolStatus.Done, (read.items[3] as ChatItem.Tool).status)
        assertEquals(ChatToolStatus.Failed, (read.items[5] as ChatItem.Tool).status)
        assertEquals(ChatNoticeKind.Compacted, (read.items[6] as ChatItem.Notice).kind)
        assertEquals(ChatNoticeKind.Interrupted, (read.items[7] as ChatItem.Notice).kind)
        assertTrue(read.hasEarlier)
        assertTrue(machine.calls.single().contains("poll"))
    }

    @Test
    fun aResumeWithTheSamePidAndANewTitleAdoptsTheNewSession() = runBlocking {
        val subject = reader()
        val first = subject.refresh()
        assertEquals("ses_main", first.sessionId)
        assertFalse(first.sessionChanged)

        subject.updateTarget(terminal(title = "OC | Resumed work"))
        val resumed = subject.refresh()

        assertEquals(ChatReadStatus.Ready, resumed.status)
        assertEquals("ses_new", resumed.sessionId)
        assertTrue(resumed.sessionChanged)
        assertTrue(resumed.items.isEmpty())
        assertTrue(subject.hasEarlier.not())
    }

    @Test
    fun aKnownSessionStaysWhenTheTitleDisappearsAndASiblingUpdates() = runBlocking {
        val subject = reader()
        assertEquals("ses_main", subject.refresh().sessionId)

        store.python(
            "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); "
                + "c.execute('update session_v2 set time_updated=99999 where id=?', ('ses_new',)); c.commit(); c.close()",
            store.database.absolutePath,
        ).also { assertEquals(0, it.first) }
        subject.updateTarget(terminal(title = null))
        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals("ses_main", read.sessionId)
    }

    @Test
    fun aWholeCorruptPageStillAdvancesToTheOlderValidMessages() = runBlocking {
        for (seq in 8L..20L) {
            store.append(seq, "user", """{"text":"u-$seq","files":[]}""", seq * 1_000L)
        }
        for (seq in 21L..41L) {
            store.appendRaw(seq, "assistant", "this row is not JSON", seq * 1_000L)
        }
        for (seq in 42L..61L) {
            store.append(seq, "user", """{"text":"u-$seq","files":[]}""", seq * 1_000L)
        }
        val subject = reader()

        val tail = subject.refresh()
        assertEquals(ChatReadStatus.Ready, tail.status)
        assertEquals("ses_main", tail.sessionId)
        assertEquals(1, tail.items.size)
        assertEquals("u-61", (tail.items.first() as ChatItem.User).text)
        assertTrue(tail.hasEarlier)

        val olderUsers = subject.earlier()

        assertEquals(ChatReadStatus.Ready, olderUsers.status)
        assertEquals(20, olderUsers.items.size)
        assertEquals("u-42", (olderUsers.items.first() as ChatItem.User).text)
        assertTrue(olderUsers.hasEarlier)

        val corruptPage = subject.earlier()

        assertEquals(ChatReadStatus.Ready, corruptPage.status)
        assertEquals("a corrupt page changed the visible window", 20, corruptPage.items.size)
        assertEquals("u-42", (corruptPage.items.first() as ChatItem.User).text)
        assertTrue("the corrupt page did not move to seq 21", corruptPage.hasEarlier)

        val start = subject.earlier()

        assertEquals(ChatReadStatus.Ready, start.status)
        assertEquals("hello world", (start.items.first() as ChatItem.User).text)
        assertTrue(start.items.any { it is ChatItem.User && it.text == "u-8" })
        assertFalse(start.hasEarlier)
    }

    @Test
    fun aChangedRowInTheSameSeqReplacesTheLoadedMessage() = runBlocking {
        val subject = reader()
        subject.refresh()
        store.update(2L, """{"text":"hello again","files":[]}""", 20_000L)

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals("hello again", (read.items.first() as ChatItem.User).text)
    }

    @Test
    fun aBackwardPageUsesTheSameSessionAndKeepsTheIdOfTheNewestItem() = runBlocking {
        for (seq in 8L..30L) {
            store.append(seq, "user", """{"text":"u-$seq","files":[]}""", seq * 1_000L)
        }
        val subject = reader()
        val tail = subject.refresh()
        assertEquals("ses_main", tail.sessionId)
        assertTrue(tail.hasEarlier)
        val newest = tail.items.last() as ChatItem.User
        assertEquals("u-30", newest.text)

        var page = subject.earlier()
        while (page.hasEarlier) page = subject.earlier()

        assertEquals(ChatReadStatus.Ready, page.status)
        assertEquals("ses_main", page.sessionId)
        assertEquals("hello world", (page.items.first() as ChatItem.User).text)
        assertEquals(newest.id, page.items.last().id)
        assertEquals("u-30", (page.items.last() as ChatItem.User).text)
        assertFalse(page.hasEarlier)
    }

    @Test
    fun theInitialWindowStartsAtTheMostRecentPromptAndKeepsItsTrailingItems() = runBlocking {
        val read = reader().refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals(8, read.items.size)
        assertEquals(2L * 4096L, read.items.first().id)
        assertEquals("visible prompt", (read.items[0] as ChatItem.User).text)
        assertEquals(1, (read.items[0] as ChatItem.User).images)
        assertEquals("check the file first", (read.items[1] as ChatItem.Thought).text)
        assertEquals("I will inspect it.", (read.items[2] as ChatItem.Assistant).text)
        assertEquals(ChatToolStatus.Done, (read.items[3] as ChatItem.Tool).status)
        assertEquals("file-a", (read.items[3] as ChatItem.Tool).output)
        assertEquals("The command printed file-a.", (read.items[4] as ChatItem.Assistant).text)
        assertEquals(ChatToolStatus.Failed, (read.items[5] as ChatItem.Tool).status)
        assertEquals(ChatNoticeKind.Compacted, (read.items[6] as ChatItem.Notice).kind)
        assertEquals(ChatNoticeKind.Interrupted, (read.items[7] as ChatItem.Notice).kind)
        assertEquals(listOf("visible prompt"), read.items.filterIsInstance<ChatItem.User>().map { it.text })
        assertTrue(read.hasEarlier)
    }

    @Test
    fun earlierPrependsTheOlderPromptAndKeepsTheIdsOfTheInitialWindow() = runBlocking {
        val subject = reader()
        val initial = subject.refresh()
        val ids = initial.items.map { it.id }

        val page = subject.earlier()

        assertEquals(ChatReadStatus.Ready, page.status)
        assertEquals("hello world", (page.items.first() as ChatItem.User).text)
        assertEquals(
            listOf("hello world", "visible prompt"),
            page.items.filterIsInstance<ChatItem.User>().map { it.text },
        )
        assertEquals(ids, page.items.takeLast(ids.size).map { it.id })
        assertFalse(page.hasEarlier)
    }

    @Test
    fun aTailWithoutAUserPromptIsShownInsteadOfBeingBlanked() = runBlocking {
        clearMessages()
        store.append(1, "assistant", """{"content":[{"type":"text","text":"only answer"}]}""", 1_000L)
        val assistantOnly = reader().refresh()

        assertEquals("only answer", (assistantOnly.items.single() as ChatItem.Assistant).text)
        assertFalse(assistantOnly.hasEarlier)

        clearMessages()
        store.append(1, "idle", """{"outcome":"interrupted"}""", 1_000L)
        val noticeOnly = reader().refresh()

        assertEquals(ChatNoticeKind.Interrupted, (noticeOnly.items.single() as ChatItem.Notice).kind)
        assertFalse(noticeOnly.hasEarlier)
    }

    @Test
    fun aSinglePromptAtTheStartOfTheStoreHasNoEarlierPages() = runBlocking {
        clearMessages()
        store.append(1, "user", """{"text":"only prompt","files":[]}""", 1_000L)

        val read = reader().refresh()

        assertEquals(4_096L, read.items.first().id)
        assertEquals(listOf("only prompt"), read.items.filterIsInstance<ChatItem.User>().map { it.text })
        assertFalse(read.hasEarlier)
    }

    @Test
    fun aLiveAppendKeepsTheInitialTurnAndAddsTheNewPromptAndReply() = runBlocking {
        val subject = reader()
        val initial = subject.refresh()
        val ids = initial.items.map { it.id }
        store.append(8, "user", """{"text":"new prompt","files":[]}""", 20_000L)
        store.append(9, "assistant", """{"content":[{"type":"text","text":"new answer"}]}""", 21_000L)

        val appended = subject.refresh()

        assertEquals(ChatReadStatus.Ready, appended.status)
        assertEquals(ids, appended.items.take(ids.size).map { it.id })
        assertEquals("new prompt", (appended.items[ids.size] as ChatItem.User).text)
        assertEquals("new answer", (appended.items.last() as ChatItem.Assistant).text)
        assertEquals(appended.items.size, appended.items.map { it.id }.distinct().size)
        assertEquals(2, appended.items.filterIsInstance<ChatItem.User>().size)
    }

    @Test
    fun latestAfterPagingBackReappliesTheMinimalWindowAtTheLastPrompt() = runBlocking {
        val subject = reader()
        val initial = subject.refresh()
        val paged = subject.earlier()
        assertEquals("hello world", (paged.items.first() as ChatItem.User).text)

        val latest = subject.latest()

        assertEquals(ChatReadStatus.Ready, latest.status)
        assertEquals(initial.items.map { it.id }, latest.items.map { it.id })
        assertEquals("visible prompt", (latest.items.first() as ChatItem.User).text)
        assertTrue(latest.hasEarlier)
        assertFalse(latest.detached)
    }

    @Test
    fun aMissingInterpreterIsConfirmedByTheProbeSpecificToIt() = runBlocking {
        val exec = FakeExec(code = 127)
        val subject = OpenCodeTranscriptReader(terminal(), script, exec)

        val read = subject.refresh()

        assertEquals(ChatReadStatus.ReadError, read.status)
        assertEquals(ChatReadReason.MissingPython, read.reason)
        assertEquals(2, exec.calls.size)
        assertEquals(OpenCodeTranscriptCommand.probeArgv(), exec.calls[1])

        subject.refresh()
        // The main command is retried, but the probe is not repeated once it confirmed the absence.
        assertEquals(3, exec.calls.size)
        assertEquals(OpenCodeTranscriptCommand.probeArgv(), exec.calls[1])
    }

    @Test
    fun aBrokenSqliteStoreStaysARetryableReadError() = runBlocking {
        val exec = FakeExec(code = 1, stdout = """{"state":"error","error":"sqlite"}""")
        val subject = OpenCodeTranscriptReader(terminal(), script, exec)

        val read = subject.refresh()

        assertEquals(ChatReadStatus.ReadError, read.status)
        assertNull(read.reason)
    }

    @Test
    fun aWalWithoutSidecarsIsARecoverableWaitingState() = runBlocking {
        store.setWal()
        File(store.database.path + "-wal").delete()
        File(store.database.path + "-shm").delete()
        val subject = reader()

        val read = subject.refresh()

        assertEquals(ChatReadStatus.WaitingDatabase, read.status)
        assertTrue(read.items.isEmpty())
        assertTrue(!File(store.database.path + "-wal").exists())
    }

    @Test
    fun aTimeoutIsAReadErrorAndCancellationIsNotAbsorbed() = runBlocking {
        val timeout = FakeExec(code = 0, timedOut = true)
        val timed = OpenCodeTranscriptReader(terminal(), script, timeout)
        assertEquals(ChatReadStatus.ReadError, timed.refresh().status)

        val cancelled = FakeExec(code = 0, cancel = true)
        val subject = OpenCodeTranscriptReader(terminal(), script, cancelled)
        var thrown = false
        try {
            subject.refresh()
        } catch (e: CancellationException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun hydratesV244AssistantPartsInOrderWithAgentTextAndToolStatuses() = runBlocking {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session-parts.json"))
        val subject = reader(terminal(title = "OC | Parts feature"))

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals("ses_parts", read.sessionId)
        assertEquals(5, read.items.size)
        assertEquals("Check the config file", (read.items[0] as ChatItem.User).text)
        assertEquals("Inspect the configuration before answering.", (read.items[1] as ChatItem.Thought).text)
        val completedTool = read.items[2] as ChatItem.Tool
        assertEquals("read", completedTool.name)
        assertEquals("config.json", completedTool.title)
        assertEquals(ChatToolStatus.Done, completedTool.status)
        assertEquals("""{"ok":true}""", completedTool.output)
        val failedTool = read.items[3] as ChatItem.Tool
        assertEquals("read", failedTool.name)
        assertEquals("missing.json", failedTool.title)
        assertEquals(ChatToolStatus.Failed, failedTool.status)
        assertEquals("file not found", failedTool.output)
        assertEquals(
            "The config is valid and missing.json was not found.",
            (read.items[4] as ChatItem.Assistant).text,
        )
    }

    @Test
    fun partUpdateOnBoundaryRowReplacesLoadedAssistantMessage() = runBlocking {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session-parts.json"))
        // Remove the trailing idle row so the assistant row sits at the live cursor boundary.
        assertEquals(
            0,
            store.python(
                "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); c.execute(\"delete from session_message where id='msg_parts_idle'\"); c.commit(); c.close()",
                store.database.absolutePath,
            ).first,
        )
        val subject = reader(terminal(title = "OC | Parts feature"))
        val initial = subject.refresh()
        assertEquals(
            "The config is valid and missing.json was not found.",
            (initial.items.last() as ChatItem.Assistant).text,
        )

        store.updatePart(
            messageId = "msg_parts_a1",
            ordinal = 3,
            dataJson = """{"type":"text","text":"Updated answer after tool completion."}""",
            updatedMs = 1490L,
        )
        val updated = subject.refresh()

        assertEquals(ChatReadStatus.Ready, updated.status)
        assertEquals("Updated answer after tool completion.", (updated.items.last() as ChatItem.Assistant).text)
    }

    @Test
    fun partUpdateAfterIdleRowStillReplacesLoadedAssistantMessage() = runBlocking {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session-parts.json"))
        // Keep msg_parts_idle intact (time_updated > msg_parts_a1.time_updated): the cursor advances past msg_parts_a1.
        val subject = reader(terminal(title = "OC | Parts feature"))
        val initial = subject.refresh()
        assertEquals(ChatReadStatus.Ready, initial.status)
        assertEquals(
            "The config is valid and missing.json was not found.",
            (initial.items.last() as ChatItem.Assistant).text,
        )

        // Update session_part with a timestamp newer than msg_parts_idle (1600) without touching session_message.
        store.updatePart(
            messageId = "msg_parts_a1",
            ordinal = 3,
            dataJson = """{"type":"text","text":"Final tail written after idle row."}""",
            updatedMs = 1700L,
        )
        val updated = subject.refresh()

        assertEquals(ChatReadStatus.Ready, updated.status)
        assertEquals("Final tail written after idle row.", (updated.items.last() as ChatItem.Assistant).text)
    }

    @Test
    fun incrementalPollDrainsWhenMoreFlagIsTrue() = runBlocking {
        clearMessages()
        store.append(1L, "user", """{"text":"start","files":[]}""", 1000L)
        store.append(2L, "assistant", """{"content":[{"type":"text","text":"before"}]}""", 1010L)
        val subject = reader()
        val initial = subject.refresh()
        assertEquals(ChatReadStatus.Ready, initial.status)

        // Insert 28 new rows (> DEFAULT_LIMIT = 20) so the first incremental poll returns more=true.
        for (i in 1..27) {
            store.append(
                2L + i,
                "assistant",
                """{"content":[{"type":"text","text":"step $i"}]}""",
                1010L + i * 10L,
            )
        }
        store.append(
            30L,
            "assistant",
            """{"content":[{"type":"text","text":"final drained reply"}]}""",
            1400L,
        )

        machine.clearCalls()
        val drained = subject.refresh()

        assertEquals(ChatReadStatus.Ready, drained.status)
        assertTrue("expected more than one poll to drain frame.more", machine.calls.size >= 2)
        assertEquals("final drained reply", (drained.items.last() as ChatItem.Assistant).text)
    }

    @Test
    fun anUnknownHarnessDoesNotMatch() {
        val adapter = OpenCodeTranscriptAdapter(script)
        val claude = terminal(app = "claude-code").copy(
            argv = listOf("claude"),
            foreground = Foreground(pid = 4242L, name = "claude", argv = listOf("claude"), cwd = "/home/u/project"),
        )

        assertTrue(adapter.matches(terminal()))
        assertTrue(adapter.matches(terminal(app = "opencode", title = null)))
        assertFalse(adapter.matches(claude))
        assertNotNull(adapter.open("m1", terminal(), machine))
    }

    /** A transport that returns fixed results and records the argv. */
    private class FakeExec(
        private val code: Int,
        private val stdout: String = "",
        private val timedOut: Boolean = false,
        private val truncated: Boolean = false,
        private val cancel: Boolean = false,
    ) : ChatExec {
        val calls: MutableList<List<String>> = mutableListOf()

        override suspend fun exec(argv: List<String>): ExecResult {
            calls += argv
            if (cancel) throw CancellationException("test")
            return ExecResult(code, stdout, "", timedOut, truncated)
        }
    }
}
