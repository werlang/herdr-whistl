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
    ): Terminal = Terminal(
        address = "t1",
        name = "opencode",
        argv = listOf("opencode"),
        cwd = directory,
        labels = emptyMap(),
        state = TerminalState.Live,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = 900L,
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

    @Test
    fun refreshFollowsTheTuiTitleInTheExactDirectoryAndSkipsTheChild() = runBlocking {
        val subject = reader()

        val read = subject.refresh()

        assertEquals(ChatReadStatus.Ready, read.status)
        assertEquals("ses_main", read.sessionId)
        assertEquals(9, read.items.size)
        assertEquals("hello world", (read.items[0] as ChatItem.User).text)
        assertEquals("visible prompt", (read.items[1] as ChatItem.User).text)
        assertEquals(1, (read.items[1] as ChatItem.User).images)
        assertEquals("check the file first", (read.items[2] as ChatItem.Thought).text)
        assertEquals("I will inspect it.", (read.items[3] as ChatItem.Assistant).text)
        assertEquals(ChatToolStatus.Done, (read.items[4] as ChatItem.Tool).status)
        assertEquals(ChatToolStatus.Failed, (read.items[6] as ChatItem.Tool).status)
        assertEquals(ChatNoticeKind.Compacted, (read.items[7] as ChatItem.Notice).kind)
        assertEquals(ChatNoticeKind.Interrupted, (read.items[8] as ChatItem.Notice).kind)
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
        for (seq in 21L..40L) {
            store.appendRaw(seq, "assistant", "this row is not JSON", seq * 1_000L)
        }
        for (seq in 41L..60L) {
            store.append(seq, "user", """{"text":"u-$seq","files":[]}""", seq * 1_000L)
        }
        val subject = reader()

        val tail = subject.refresh()
        assertEquals(ChatReadStatus.Ready, tail.status)
        assertEquals("ses_main", tail.sessionId)
        assertEquals(20, tail.items.size)
        assertEquals("u-41", (tail.items.first() as ChatItem.User).text)
        assertTrue(tail.hasEarlier)

        val corruptPage = subject.earlier()

        assertEquals(ChatReadStatus.Ready, corruptPage.status)
        assertEquals("a corrupt page changed the visible window", 20, corruptPage.items.size)
        assertEquals("u-41", (corruptPage.items.first() as ChatItem.User).text)
        assertTrue("the corrupt page did not move to seq 21", corruptPage.hasEarlier)

        val older = subject.earlier()

        assertEquals(ChatReadStatus.Ready, older.status)
        assertEquals("hello world", (older.items.first() as ChatItem.User).text)
        assertTrue(older.items.any { it is ChatItem.User && it.text == "u-8" })
        assertFalse(older.hasEarlier)
    }

    @Test
    fun aChangedRowInTheSameSeqReplacesTheLoadedMessage() = runBlocking {
        val subject = reader()
        subject.refresh()
        store.update(1L, """{"text":"hello again","files":[]}""", 20_000L)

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

        val page = subject.earlier()

        assertEquals(ChatReadStatus.Ready, page.status)
        assertEquals("ses_main", page.sessionId)
        assertEquals("hello world", (page.items.first() as ChatItem.User).text)
        assertEquals(newest.id, page.items.last().id)
        assertEquals("u-30", (page.items.last() as ChatItem.User).text)
        assertFalse(page.hasEarlier)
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
