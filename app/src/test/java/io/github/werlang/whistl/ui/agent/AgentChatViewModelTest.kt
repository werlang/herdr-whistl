package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatQuestionStatus
import io.github.werlang.whistl.core.chat.ChatHarnessIdentity
import io.github.werlang.whistl.core.chat.ChatPrompt
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatRead
import io.github.werlang.whistl.core.chat.ChatReadReason
import io.github.werlang.whistl.core.chat.ChatReadStatus
import io.github.werlang.whistl.core.chat.ChatTranscriptReader
import io.github.werlang.whistl.core.chat.ChatTranscriptService
import io.github.werlang.whistl.core.chat.ClaudeSession
import io.github.werlang.whistl.core.chat.ClaudeTranscriptCommand
import io.github.werlang.whistl.core.chat.ClaudeTranscriptReader
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.support.FakeMachineConnector
import io.github.werlang.whistl.support.FakePins
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.InMemorySettingsStore
import io.github.werlang.whistl.support.LocalTranscriptExec
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.dataOf
import io.github.werlang.whistl.support.eventLine
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.foregroundJson
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import kotlin.coroutines.CoroutineContext

/**
 * The Agent screen's chat polling (SPEC §2.5): immediate on selection, about every three seconds while Chat is selected,
 * visible and started, single-flight, discarded when the mode changes, and woken only by a change of this terminal's chat
 * target (V1) or by a connection coming back. The transcript service is a fake; no machine, process or real session is
 * involved.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentChatViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val log = RecordingLog()

    @get:Rule
    val temp = TemporaryFolder()

    /** A chat loop left running must fail this class in bounded wall time, never spin the gate for half an hour (G1). */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    /** Every agent opened by the current test, so its chat poll loop is stopped before the test's final cleanup. */
    private val agents = mutableListOf<AgentViewModel>()

    /** A fake transcript service whose reads the test scripts and counts. */
    private class FakeChat : ChatTranscriptService {
        var supported = true
        var refreshCount = 0
        var earlierCount = 0
        var latestCount = 0
        var openPids = mutableListOf<Long?>()

        /** Told the name of each reader method as it is called. */
        var onCall: (String) -> Unit = {}
        var nextRead: () -> ChatRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "hello"))) }
        var nextEarlier: () -> ChatRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "hello"))) }
        var nextLatest: () -> ChatRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "hello"))) }
        var gate: CompletableDeferred<Unit>? = null
        var earlierGate: CompletableDeferred<Unit>? = null
        var latestGate: CompletableDeferred<Unit>? = null
        var laterCount = 0
        var laterGate: CompletableDeferred<Unit>? = null
        var nextLater: () -> ChatRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "hello"))) }
        var seeks = mutableListOf<Long>()
        var seekGate: CompletableDeferred<Unit>? = null
        var nextSeek: (Long) -> ChatRead = { id -> ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(id, "prompt")), detached = true) }
        var indexCount = 0
        var indexGate: CompletableDeferred<Unit>? = null
        var nextIndex: () -> ChatPromptIndex = { ChatPromptIndex(complete = true) }

        /** Every `updateReading` value, and how many window reads were inside the reader at once at most. */
        var tails = mutableListOf<Boolean>()
        var maxConcurrentReads = 0
        private var reads = 0

        private suspend fun <T> reading(block: suspend () -> T): T {
            reads++
            maxConcurrentReads = maxOf(maxConcurrentReads, reads)
            return try {
                block()
            } finally {
                reads--
            }
        }

        /** What the fake says the terminal runs; tests can change it to simulate an `exec` to another harness. */
        var identity: (Terminal) -> ChatHarnessIdentity = {
            if (supported) {
                ChatHarnessIdentity.Supported("claude-code", "Claude Code")
            } else {
                ChatHarnessIdentity.Unsupported(null)
            }
        }

        override fun identify(terminal: Terminal): ChatHarnessIdentity = identity(terminal)

        override fun supports(terminal: Terminal): Boolean = supported

        override fun open(machineId: String, terminal: Terminal): ChatTranscriptReader? {
            if (!supported) return null
            openPids += terminal.foreground?.pid
            return object : ChatTranscriptReader {
                override val hasEarlier: Boolean = true

                override fun updateTarget(terminal: Terminal) = onCall("updateTarget")

                override fun updateReading(atTail: Boolean) {
                    onCall("updateReading")
                    tails += atTail
                }

                override suspend fun refresh(): ChatRead = reading {
                    onCall("refresh")
                    refreshCount++
                    gate?.await()
                    nextRead()
                }

                override suspend fun earlier(): ChatRead = reading {
                    onCall("earlier")
                    earlierCount++
                    earlierGate?.await()
                    nextEarlier()
                }

                override suspend fun later(): ChatRead = reading {
                    onCall("later")
                    laterCount++
                    laterGate?.await()
                    nextLater()
                }

                override suspend fun seek(promptId: Long): ChatRead = reading {
                    onCall("seek")
                    seeks += promptId
                    seekGate?.await()
                    nextSeek(promptId)
                }

                override suspend fun indexPrompts(): ChatPromptIndex {
                    onCall("indexPrompts")
                    indexCount++
                    indexGate?.await()
                    return nextIndex()
                }

                override suspend fun latest(): ChatRead = reading {
                    onCall("latest")
                    latestCount++
                    latestGate?.await()
                    nextLatest()
                }
            }
        }
    }

    /**
     * `runTest` with a guaranteed chat teardown. A poll loop left running is an endless stream of virtual-time tasks, and
     * `runTest`'s end-of-test `advanceUntilIdle` would advance through them forever instead of returning (G1). However a
     * test ends, every agent it opened is switched away from Chat and made invisible and stopped here, which cancels the
     * loop's job; the scheduler is then drained with `runCurrent`, never `advanceUntilIdle`.
     */
    private fun chatTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            agents.forEach { vm ->
                vm.onMode(AgentViewMode.Terminal)
                vm.onScreenVisible(false)
                vm.onLifecycleStarted(false)
            }
            runCurrent()
        }
    }

    private suspend fun TestScope.openAgent(
        chat: ChatTranscriptService,
        terminal: JsonObject = terminalJson("t1", status = "working", app = "claude-code"),
        others: List<JsonObject> = emptyList(),
        chatWork: CoroutineDispatcher = main.dispatcher,
    ): Pair<RepoStack, AgentViewModel> {
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.terminals += others
        h.connector.eventsPipeFactory = {
            snapshotPipe(eventsSnapshot(1, listOf(terminal) + others))
        }
        h.addMachine()
        runCurrent()
        val vm = AgentViewModel(
            h.terminals,
            h.agents,
            h.machines,
            io.github.werlang.whistl.data.DefaultSettingsRepository(InMemorySettingsStore()),
            "m1",
            "t1",
            FakePins(),
            chat = chat,
            chatWork = chatWork,
        )
        runCurrent()
        agents += vm
        return h to vm
    }

    /** Selects Chat on a visible, started screen. */
    private fun AgentViewModel.startChat() {
        onScreenVisible(true)
        onLifecycleStarted(true)
        onMode(AgentViewMode.Chat)
    }

    /** Every call to the reader, the index included, runs on the injected dispatcher, one at a time, and never on Main. */
    @Test
    fun everyReaderCallRunsOnTheInjectedDispatcher() = chatTest {
        val work = object : CoroutineDispatcher() {
            private val target = StandardTestDispatcher(testScheduler)
            var inside = false
            override fun dispatch(context: CoroutineContext, block: Runnable) = target.dispatch(context) {
                inside = true
                try {
                    block.run()
                } finally {
                    inside = false
                }
            }
        }
        val outside = mutableListOf<String>()
        val calls = mutableListOf<String>()
        fun call(name: String) {
            calls += name
            if (!work.inside) outside += name
        }
        val old = ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "one"), ChatItem.Assistant(2, "two")), hasEarlier = true, detached = true)
        val fake = FakeChat().apply {
            onCall = ::call
            nextRead = { old }
            nextEarlier = { old }
            nextLater = { old }
            nextSeek = { old }
            nextLatest = { old }
        }
        val (_, vm) = openAgent(fake, chatWork = work)
        vm.startChat()
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        vm.onLoadLaterChat()
        runCurrent()
        vm.onSeekPrompt(99)
        runCurrent()
        vm.onOutlineOpen(true)
        runCurrent()
        vm.onJumpToLatestChat()
        runCurrent()

        assertEquals(setOf("updateTarget", "updateReading", "refresh", "earlier", "later", "seek", "indexPrompts", "latest"), calls.toSet())
        assertEquals("reader calls outside the dispatcher", emptyList<String>(), outside)
        // The grouping comes with the window, so the main thread never does it.
        val chat = vm.state.value.chat
        assertTrue(chat.blocks!!.items === chat.items)
    }

    @Test
    fun aPageOfAFinishedAgentKeepsSayingItFinished() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(2, "new")), hasEarlier = true) }
        }
        val (_, vm) = openAgent(fake, terminal = terminalJson("t1", status = "idle", app = "claude-code", state = "finished"))
        vm.startChat()
        runCurrent()
        assertEquals(ChatAvailability.Finished, vm.state.value.chat.availability)
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        assertEquals(1, fake.earlierCount)
        assertEquals(ChatAvailability.Finished, vm.state.value.chat.availability)
    }

    @Test
    fun chatIsNotPolledUntilSelectedVisibleAndStarted() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)

        vm.onMode(AgentViewMode.Chat)
        runCurrent()
        vm.onScreenVisible(true)
        runCurrent()
        assertEquals(0, fake.refreshCount)

        vm.onLifecycleStarted(true)
        runCurrent()
        assertEquals(1, fake.refreshCount)
        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)
    }

    @Test
    fun chatPollsAboutEveryThreeSecondsOnlyWhileSelected() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(1, fake.refreshCount)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(2, fake.refreshCount)

        vm.onMode(AgentViewMode.Terminal)
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("switching to Terminal stops every read", 2, fake.refreshCount)
    }

    @Test
    fun aStoppedAppPausesPollingAndStartingReadsAtOnce() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        vm.onLifecycleStarted(false)
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, fake.refreshCount)

        vm.onLifecycleStarted(true)
        runCurrent()
        assertEquals(2, fake.refreshCount)
    }

    @Test
    fun anUnsupportedTerminalOpensChatWithItsReasonAndDoesNotRead() = chatTest {
        val fake = FakeChat().apply { supported = false }
        val (_, vm) = openAgent(fake)
        vm.onScreenVisible(true)
        vm.onLifecycleStarted(true)
        vm.onMode(AgentViewMode.Chat)
        runCurrent()

        assertFalse("the terminal has no chat adapter", vm.state.value.chatEnabled)
        assertEquals("the switch is never disabled", AgentViewMode.Chat, vm.state.value.mode)
        assertEquals(ChatAvailability.Unsupported, vm.state.value.chat.availability)
        assertEquals(0, fake.refreshCount)
        assertTrue("no reader is opened for an unsupported terminal", fake.openPids.isEmpty())
    }

    @Test
    fun aShellThatStartsClaudeBecomesSupportedWithoutLeavingTheScreen() = chatTest {
        val fake = FakeChat().apply { supported = false }
        val (h, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertFalse(vm.state.value.chatEnabled)

        fake.supported = true
        h.pushEvent(
            eventLine("foreground", "t1", 2, foregroundJson(pid = 7, name = "claude")),
        )
        runCurrent()

        assertTrue("the terminal gains a chat adapter once the foreground is Claude Code", vm.state.value.chatEnabled)
        vm.onMode(AgentViewMode.Chat)
        runCurrent()
        assertTrue(fake.openPids.isNotEmpty())
    }

    @Test
    fun offlineAndConnectingReadNothingAndKeepTheItems() = chatTest {
        val fake = FakeChat()
        val (h, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)
        val items = vm.state.value.chat.items
        assertTrue(items.isNotEmpty())

        // Keep the machine offline: the repository retries by itself at 1 s, 3 s and 7 s, so three failed opens cover the
        // whole window; a healthy retry would reconnect and reading again would be correct, not a leak.
        h.connector.script(
            FakeMachineConnector.Attempt.Unreachable,
            FakeMachineConnector.Attempt.Unreachable,
            FakeMachineConnector.Attempt.Unreachable,
        )
        h.connector.lastSession!!.kill()
        advanceTimeBy(500)
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals("the loop never reads a disconnected machine", 1, fake.refreshCount)
        assertEquals(items, vm.state.value.chat.items)
        assertEquals(ChatAvailability.Offline, vm.state.value.chat.availability)

        val before = fake.refreshCount
        vm.onReconnect()
        runCurrent()
        // Reconnecting wakes immediately once the terminal reappears in the snapshot, instead of waiting 3 s.
        assertEquals("reconnecting reads again at once", before + 1, fake.refreshCount)
        advanceTimeBy(3_500)
        runCurrent()
        assertEquals("steady poll resumes after reconnect", before + 2, fake.refreshCount)
    }

    @Test
    fun statusAndTurnEventsOfAnyAgentDoNotWakeThePoll() = chatTest {
        val fake = FakeChat()
        val other = terminalJson(
            "t2",
            status = "idle",
            app = "claude-code",
            foreground = foregroundJson(pid = 9, name = "claude"),
        )
        val (h, vm) = openAgent(fake, others = listOf(other))
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        repeat(50) { index ->
            h.pushEvent(
                eventLine(
                    "status",
                    "t2",
                    2L + index * 2,
                    dataOf("status" to JsonPrimitive(if (index % 2 == 0) "working" else "idle")),
                ),
            )
            h.pushEvent(
                eventLine("turn", "t1", 3L + index * 2, dataOf("turn" to JsonPrimitive(index + 1L))),
            )
            advanceTimeBy(10)
            runCurrent()
        }

        assertEquals("a status or turn event is not a chat target change", 1, fake.refreshCount)
    }

    @Test
    fun aTurnChangeDuringAnInFlightReadDoesNotDiscardIt() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            this.gate = gate
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "kept"))) }
        }
        val (h, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        h.pushEvent(eventLine("turn", "t1", 2, dataOf("turn" to JsonPrimitive(7L))))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)
        assertEquals(listOf("kept"), vm.state.value.chat.items.map { (it as ChatItem.Assistant).text })
    }

    @Test
    fun anErrorBacksOffToSixTwelveTwentyFourThenThirtySeconds() = chatTest {
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.ReadError) } }
        val (h, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        advanceTimeBy(5_999)
        runCurrent()
        assertEquals("the first retry waits six seconds", 1, fake.refreshCount)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, fake.refreshCount)

        advanceTimeBy(11_999)
        runCurrent()
        assertEquals("the second retry waits twelve seconds", 2, fake.refreshCount)
        // hc heartbeats every 15 s, but the fake events pipe is silent: without a line the machine would drop and
        // reconnect after the 40 s watchdog, in the middle of the waits this test measures.
        h.pushEvent("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":20}}""")
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, fake.refreshCount)

        advanceTimeBy(23_999)
        runCurrent()
        assertEquals("the third retry waits twenty-four seconds", 3, fake.refreshCount)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(4, fake.refreshCount)

        h.pushEvent("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":21}}""")
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals("then it waits thirty seconds", 4, fake.refreshCount)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(5, fake.refreshCount)

        h.pushEvent("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":22}}""")
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "back"))) }
        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(5, fake.refreshCount)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(6, fake.refreshCount)
        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)

        advanceTimeBy(2_999)
        runCurrent()
        assertEquals("a successful read resets the cadence to three seconds", 6, fake.refreshCount)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(7, fake.refreshCount)
    }

    @Test
    fun retryReadsAtOnceAndResetsTheBackoff() = chatTest {
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.ReadError) } }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        advanceTimeBy(1_000)
        runCurrent()
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "ok"))) }
        vm.onRetryChat()
        runCurrent()
        assertEquals("Retry reads now", 2, fake.refreshCount)
        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)

        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(2, fake.refreshCount)
        advanceTimeBy(2)
        runCurrent()
        assertEquals("the cadence is three seconds again", 3, fake.refreshCount)
    }

    @Test
    fun waitingMetadataIsShownHonestlyWithoutAnExtraRpcCall() = chatTest {
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.WaitingMetadata) } }
        val (_, vm) = openAgent(fake, terminalJson("t1", status = "working", app = "claude-code", foreground = null))
        vm.startChat()
        runCurrent()

        assertEquals(ChatAvailability.WaitingMetadata, vm.state.value.chat.availability)
        assertEquals(1, fake.refreshCount)
        assertEquals(listOf(null), fake.openPids)
    }

    @Test
    fun aNewForegroundPidReopensTheReaderAndDiscardsTheOldTarget() = chatTest {
        val fake = FakeChat()
        val (h, vm) = openAgent(
            fake,
            terminalJson(
                "t1",
                status = "working",
                app = "claude-code",
                foreground = foregroundJson(pid = 1, name = "claude"),
            ),
        )
        vm.startChat()
        runCurrent()
        assertEquals(listOf(1L), fake.openPids)

        h.pushEvent(
            eventLine(
                "foreground", "t1", 2,
                foregroundJson(pid = 2, name = "claude"),
            ),
        )
        runCurrent()

        assertEquals(listOf(1L, 2L), fake.openPids)
        assertTrue(fake.refreshCount >= 2)
    }

    /** A replacement PID clears the old OpenCode window before its new reader can time out. */
    @Test
    fun openCodePidReplacementClearsSameTitleWindowBeforeTimeout() = chatTest {
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "old conversation")), hasEarlier = true) }
        }
        val (h, vm) = openAgent(fake, terminalJson("t1", status = "working", app = "opencode", title = "OC | Alpha", foreground = foregroundJson(pid = 7, name = "opencode")))
        vm.startChat()
        runCurrent()
        assertEquals(1, vm.state.value.chat.items.size)
        fake.gate = CompletableDeferred()
        h.pushEvent(eventLine("foreground", "t1", 2, foregroundJson(pid = 8, name = "opencode")))
        runCurrent()
        assertEquals(listOf(7L, 8L), fake.openPids)
        assertTrue(vm.state.value.chat.items.isEmpty())
        assertFalse(vm.state.value.chat.hasEarlier)
        advanceTimeBy(8_001)
        runCurrent()
        assertEquals(ChatAvailability.ReadError, vm.state.value.chat.availability)
        assertTrue(vm.state.value.chat.items.isEmpty())
    }

    @Test
    fun switchingAwayWhileAReadIsInFlightDiscardsItsResult() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            this.gate = gate
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "late"))) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        vm.onMode(AgentViewMode.Terminal)
        gate.complete(Unit)
        runCurrent()

        assertEquals(ChatAvailability.Loading, vm.state.value.chat.availability)
        assertTrue(vm.state.value.chat.items.isEmpty())
    }

    @Test
    fun aTitleChangeWhileAReadIsInFlightDoesNotPublishTheOldConversation() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            this.gate = gate
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "old title session"))) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode", title = "OC | First"))
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("OC | Second"))))
        runCurrent()

        val updated = h.agents.agents.value.single { it.machineId == "m1" && it.agent.terminal.address == "t1" }
        assertEquals("OC | Second", updated.agent.terminal.title)
        assertEquals("the title change must not start another read", 1, fake.refreshCount)

        gate.complete(Unit)
        runCurrent()

        assertEquals(1, fake.refreshCount)
        assertTrue("the result of the old title was published", vm.state.value.chat.items.isEmpty())

        // The discarded read retries promptly instead of sleeping the full 3 s poll interval.
        fake.gate = null
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(2, "second title session"))) }
        advanceTimeBy(300)
        runCurrent()
        assertEquals(2, fake.refreshCount)
        assertEquals(
            listOf("second title session"),
            vm.state.value.chat.items.map { (it as ChatItem.Assistant).text },
        )
    }

    /** A poll started under a real title cannot publish after the placeholder replaces it. */
    @Test
    fun openCodePlaceholderRejectsAnInFlightPoll() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            this.gate = gate
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "late"))) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode", title = "OC | First"))
        vm.startChat()
        runCurrent()
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("OpenCode"))))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(ChatAvailability.WaitingMetadata, vm.state.value.chat.availability)
        assertTrue(vm.state.value.chat.items.isEmpty())
    }

    /** The placeholder clears an existing window and blocks a late earlier page, then a real title can recover. */
    @Test
    fun openCodePlaceholderClearsWindowAndRejectsAnInFlightPage() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "loaded")), hasEarlier = true) }
            earlierGate = gate
            nextEarlier = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(2, "old page"))) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode", title = "OC | First"))
        vm.startChat()
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        assertTrue(vm.state.value.chat.loadingEarlier)
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("OpenCode"))))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(ChatAvailability.WaitingMetadata, vm.state.value.chat.availability)
        assertTrue(vm.state.value.chat.items.isEmpty())
        assertFalse(vm.state.value.chat.hasEarlier)
        assertFalse(vm.state.value.chat.loadingEarlier)
        assertFalse(vm.state.value.chat.earlierFailed)
        advanceTimeBy(3_001)
        runCurrent()
        assertTrue(vm.state.value.chat.items.isEmpty())
        h.pushEvent(eventLine("title", "t1", 3, dataOf("title" to JsonPrimitive("OC | Second"))))
        runCurrent()
        assertEquals(listOf(ChatItem.Assistant(1, "loaded")), vm.state.value.chat.items)
    }

    /** A timed-out scheduled read after a title change cannot publish the old window or an old page. */
    @Test
    fun openCodeTitleTransitionClearsWindowBeforeTimeoutAndRejectsOldPage() = chatTest {
        val pageGate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "old")), hasEarlier = true) }
            earlierGate = pageGate
            nextEarlier = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(2, "old page"))) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode", title = "OC | First"))
        vm.startChat()
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        fake.gate = CompletableDeferred()
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("OC | Second"))))
        runCurrent()
        advanceTimeBy(3_001)
        runCurrent()
        assertTrue(vm.state.value.chat.items.isEmpty())
        pageGate.complete(Unit)
        runCurrent()
        advanceTimeBy(8_001)
        runCurrent()
        assertEquals(ChatAvailability.ReadError, vm.state.value.chat.availability)
        assertTrue(vm.state.value.chat.items.isEmpty())
        assertFalse(vm.state.value.chat.loadingEarlier)
        fake.gate = null
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(3, "new"))) }
        advanceTimeBy(6_001)
        runCurrent()
        assertEquals(listOf(ChatItem.Assistant(3, "new")), vm.state.value.chat.items)
    }

    /** Before the next poll, neither action may use a reader bound to the previous OpenCode title. */
    @Test
    fun openCodeActionsWaitForTheReaderToBindTheNewTitle() = chatTest {
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "old")), hasEarlier = true, detached = true) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode", title = "OC | First"))
        vm.startChat()
        runCurrent()
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("OC | Second"))))
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        vm.onJumpToLatestChat()
        runCurrent()
        assertEquals(0, fake.earlierCount)
        assertEquals(0, fake.latestCount)
        assertFalse(vm.state.value.chat.loadingEarlier)
    }

    /** Stopping invalidates an old page without allowing it to clear a newer request. */
    @Test
    fun stoppingChatClearsLoadingAndOldPageCannotClearNewRequest() = chatTest {
        val oldGate = CompletableDeferred<Unit>()
        val newGate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, hasEarlier = true) }
            earlierGate = oldGate
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        vm.onMode(AgentViewMode.Terminal)
        assertFalse(vm.state.value.chat.loadingEarlier)
        fake.earlierGate = newGate
        vm.startChat()
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        assertTrue(vm.state.value.chat.loadingEarlier)
        oldGate.complete(Unit)
        runCurrent()
        assertTrue(vm.state.value.chat.loadingEarlier)
        newGate.complete(Unit)
        runCurrent()
        assertFalse(vm.state.value.chat.loadingEarlier)
    }

    /** An earlier-page failure cannot preserve its error or the old window under the shared placeholder. */
    @Test
    fun openCodePlaceholderClearsPreviousPageError() = chatTest {
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("opencode", "OpenCode") }
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "loaded")), hasEarlier = true) }
            nextEarlier = { ChatRead(ChatReadStatus.ReadError, listOf(ChatItem.Assistant(1, "loaded"))) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode", title = "OC | First"))
        vm.startChat()
        runCurrent()
        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        assertTrue(vm.state.value.chat.earlierFailed)
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("OpenCode"))))
        runCurrent()
        assertEquals(ChatAvailability.WaitingMetadata, vm.state.value.chat.availability)
        assertTrue(vm.state.value.chat.items.isEmpty())
        assertFalse(vm.state.value.chat.earlierFailed)
        assertFalse(vm.state.value.chat.hasEarlier)
    }

    @Test
    fun theEarlierPageIsRequestedFromTheOpenReader() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(2, "new")), hasEarlier = true) }
            nextEarlier = {
                ChatRead(
                    ChatReadStatus.Ready,
                    listOf(ChatItem.User(1, "old"), ChatItem.Assistant(2, "new")),
                    hasEarlier = false,
                )
            }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertTrue(vm.state.value.chat.hasEarlier)

        vm.onLoadEarlierChat(asked = true)
        runCurrent()

        assertEquals(1, fake.earlierCount)
        assertEquals(listOf("old", "new"), vm.state.value.chat.items.map {
            if (it is ChatItem.User) it.text else (it as ChatItem.Assistant).text
        })
        assertEquals(false, vm.state.value.chat.hasEarlier)
    }

    @Test
    fun aJumpWaitsForThePollInFlightAndItsWindowIsTheOneShown() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        val pollGate = CompletableDeferred<Unit>()
        fake.gate = pollGate
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals("a poll is in flight", 2, fake.refreshCount)

        vm.onSeekPrompt(40_960L)
        runCurrent()
        assertEquals(40_960L, vm.state.value.chat.seekingPrompt)
        assertTrue("the reader is not entered twice", fake.seeks.isEmpty())

        fake.gate = null
        pollGate.complete(Unit)
        runCurrent()

        assertEquals(listOf(40_960L), fake.seeks)
        assertEquals(1, fake.maxConcurrentReads)
        val chat = vm.state.value.chat
        assertEquals(listOf<ChatItem>(ChatItem.User(40_960L, "prompt")), chat.items)
        assertTrue(chat.detached)
        assertNull(chat.seekingPrompt)
        assertFalse(chat.seekFailed)
    }

    @Test
    fun aPollWaitsForTheJumpInFlight() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        fake.seekGate = CompletableDeferred()
        vm.onSeekPrompt(8_192L)
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals("the poll stands behind the jump", 1, fake.refreshCount)
        // A page gets its own, longer limit than a poll.
        advanceTimeBy(6_000)
        runCurrent()
        assertEquals(8_192L, vm.state.value.chat.seekingPrompt)
        advanceTimeBy(11_001)
        runCurrent()
        assertTrue("twenty seconds are the limit", vm.state.value.chat.seekFailed)
        assertNull(vm.state.value.chat.seekingPrompt)
        assertEquals(1, fake.maxConcurrentReads)
        assertEquals(2, fake.refreshCount)
    }

    @Test
    fun aPromptInTheWindowNeedsNoReadAndCancelKeepsTheWindow() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "shown"), ChatItem.Assistant(2, "hello"))) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        val before = vm.state.value.chat

        vm.onSeekPrompt(1)
        runCurrent()
        assertTrue(fake.seeks.isEmpty())
        assertEquals(before, vm.state.value.chat)

        val gate = CompletableDeferred<Unit>()
        fake.seekGate = gate
        vm.onSeekPrompt(4_096L)
        runCurrent()
        vm.onCancelSeek()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(4_096L), fake.seeks)
        assertEquals("a cancelled jump publishes nothing", before, vm.state.value.chat)

        fake.nextSeek = { ChatRead(ChatReadStatus.ReadError) }
        vm.onSeekPrompt(4_096L)
        runCurrent()
        assertEquals(before.copy(seekFailed = true), vm.state.value.chat)
        vm.onCancelSeek()
        runCurrent()
        assertEquals(before, vm.state.value.chat)
    }

    @Test
    fun aLaterPageIsReadOnlyWhileDetachedAndReportsTheReadingEdge() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        vm.onLoadLaterChat()
        runCurrent()
        assertEquals(0, fake.laterCount)

        vm.onSeekPrompt(4_096L)
        vm.onChatReadingTail(false)
        runCurrent()
        fake.nextLater = { ChatRead(ChatReadStatus.ReadError) }
        val gate = CompletableDeferred<Unit>()
        fake.laterGate = gate
        vm.onLoadLaterChat()
        runCurrent()
        assertTrue(vm.state.value.chat.loadingLater)
        gate.complete(Unit)
        runCurrent()
        assertTrue(vm.state.value.chat.laterFailed)
        assertFalse(vm.state.value.chat.loadingLater)
        assertEquals("the reader is told where the person reads", false, fake.tails.last())

        fake.nextLater = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(4_096L, "prompt"), ChatItem.Assistant(8_192L, "end"))) }
        vm.onLoadLaterChat()
        runCurrent()
        val chat = vm.state.value.chat
        assertEquals(2, chat.items.size)
        assertFalse(chat.detached || chat.laterFailed || chat.loadingLater)
    }

    /** The production Claude reader over a synthetic transcript, behind the service the view model asks. */
    private fun claudeOver(vararg lines: String): ChatTranscriptService {
        val home = temp.newFolder()
        File(home, ".claude/sessions").mkdirs()
        File(home, ".claude/sessions/$READER_PID.json").writeText("""{"pid":$READER_PID,"sessionId":"sid1","cwd":"/home/u/project"}""")
        val file = File(home, ".claude/projects/${ClaudeSession.projectDir("/home/u/project")}/sid1.jsonl")
        file.parentFile!!.mkdirs()
        file.writeText(lines.joinToString("") { it + "\n" })
        val script = File(Fixtures.repoRoot(), "app/src/main/assets/${ClaudeTranscriptCommand.ASSET_PATH}").readText()
        return object : ChatTranscriptService {
            override fun identify(terminal: Terminal) = ChatHarnessIdentity.Supported("claude-code", "Claude Code")

            override fun open(machineId: String, terminal: Terminal): ChatTranscriptReader =
                ClaudeTranscriptReader(terminal, script, LocalTranscriptExec(home))
        }
    }

    /**
     * The last turn is over the caps and draws as one closed group, so its last row never leaves the screen and the person
     * still reads the tail. Their gestures must reach its prompt and the turns before it all the same.
     */
    @Test
    fun askedPagesReachThePromptOfATurnOverTheCapsWhileItsLastRowIsVisible() = chatTest {
        assumeTrue(LocalTranscriptExec.available())
        fun user(text: String) = """{"type":"user","message":{"content":"$text"}}"""
        fun reply(text: String) = """{"type":"assistant","message":{"content":[{"type":"text","text":"$text"}]}}"""
        val command = "x".repeat(15_000)
        val calls = Array(400) {
            """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t$it","name":"Bash","input":{"command":"$command"}}]}}"""
        }
        val service = claudeOver(user("old"), reply("old reply"), user("big"), *calls, reply("done"))
        val terminal = terminalJson(
            "t1", status = "working", app = "claude-code",
            foreground = foregroundJson(READER_PID, "claude", cwd = "/home/u/project"),
        )
        val (_, vm) = openAgent(service, terminal = terminal)
        vm.startChat()
        runCurrent()
        fun chat() = vm.state.value.chat
        fun shows(text: String) = chat().items.any { (it as? ChatItem.User)?.text == text || (it as? ChatItem.Assistant)?.text == text }
        assertTrue(shows("done") && chat().hasEarlier)

        repeat(40) {
            vm.onLoadEarlierChat(asked = false)
            runCurrent()
        }
        assertTrue("pages nobody asked for leave the tail live", !chat().detached && shows("done"))
        assertFalse(shows("big"))

        var asked = 0
        while (chat().hasEarlier && asked++ < 60) {
            vm.onLoadEarlierChat(asked = true)
            runCurrent()
        }
        assertTrue("the prompt of the turn was not reached after $asked pages", shows("big"))
        assertTrue(shows("old") && chat().detached)

        // Down again, page by page, to the live end.
        var later = 0
        while (chat().detached && later++ < 60) {
            vm.onLoadLaterChat()
            runCurrent()
        }
        assertTrue("not live after $later pages", !chat().detached && shows("done"))

        // The button goes there at once.
        while (!chat().detached && chat().hasEarlier) {
            vm.onLoadEarlierChat(asked = true)
            runCurrent()
        }
        assertTrue(chat().detached)
        vm.onJumpToLatestChat()
        runCurrent()
        assertTrue(!chat().detached && shows("done"))
    }

    @Test
    fun theOutlineScansUntilCompleteAndClosingItStopsTheScan() = chatTest {
        val fake = FakeChat()
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals("nothing is scanned before the outline opens", 0, fake.indexCount)

        val found = mutableListOf<ChatPrompt>()
        fake.nextIndex = {
            found += ChatPrompt(found.size * 4_096L, "p-${found.size}")
            ChatPromptIndex(found.toList(), complete = found.size == 3)
        }
        vm.onOutlineOpen(true)
        runCurrent()
        assertEquals(3, fake.indexCount)
        assertEquals(3, vm.state.value.chat.promptIndex?.prompts?.size)
        assertFalse(vm.state.value.chat.indexing)
        advanceTimeBy(6_001)
        runCurrent()
        assertEquals("a complete index is not scanned again by polls", 3, fake.indexCount)
        vm.onOutlineOpen(false)

        val gate = CompletableDeferred<Unit>()
        fake.indexGate = gate
        vm.onOutlineOpen(true)
        runCurrent()
        assertTrue(vm.state.value.chat.indexing)
        vm.onOutlineOpen(false)
        gate.complete(Unit)
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals("closing cancels the call and starts no other", 4, fake.indexCount)
        assertFalse(vm.state.value.chat.indexing)
        assertEquals("what was found stays", 3, vm.state.value.chat.promptIndex?.prompts?.size)
    }

    @Test
    fun aFailedScanIsTriedAgainByTheNextPollAndDoesNotHoldThePollBack() = chatTest {
        val fake = FakeChat().apply { nextIndex = { ChatPromptIndex(failed = true) } }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        vm.onOutlineOpen(true)
        runCurrent()
        assertEquals(1, fake.indexCount)
        assertEquals(true, vm.state.value.chat.promptIndex?.failed)

        fake.indexGate = CompletableDeferred()
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(2, fake.indexCount)
        val polls = fake.refreshCount
        advanceTimeBy(6_001)
        runCurrent()
        assertEquals("the window is polled while a block is scanned", polls + 2, fake.refreshCount)
        assertEquals("one scan at a time", 2, fake.indexCount)
    }

    @Test
    fun aNewSessionDropsTheIndexAndScansTheNewOne() = chatTest {
        val fake = FakeChat().apply { nextIndex = { ChatPromptIndex(listOf(ChatPrompt(0, "old")), complete = true) } }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        vm.onOutlineOpen(true)
        runCurrent()
        assertEquals("old", vm.state.value.chat.promptIndex?.prompts?.single()?.text)

        val gate = CompletableDeferred<Unit>()
        fake.indexGate = gate
        fake.nextIndex = { ChatPromptIndex(listOf(ChatPrompt(0, "new")), complete = true) }
        var changed = true
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(5, "hi")), sessionChanged = changed).also { changed = false } }
        advanceTimeBy(3_001)
        runCurrent()
        assertNull(vm.state.value.chat.promptIndex)
        assertTrue(vm.state.value.chat.indexing)
        gate.complete(Unit)
        runCurrent()
        assertEquals("new", vm.state.value.chat.promptIndex?.prompts?.single()?.text)
    }

    @Test
    fun aNewSessionShowsTheNoticeUntilTheNextInteractionOrTenSeconds() = chatTest {
        var first = true
        val fake = FakeChat().apply {
            nextRead = {
                if (first) {
                    first = false
                    ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "new session")), sessionChanged = true)
                } else {
                    ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "new session")))
                }
            }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertTrue("the notice is shown after a session change", vm.state.value.chat.sessionNotice)

        advanceTimeBy(9_999)
        runCurrent()
        assertTrue(vm.state.value.chat.sessionNotice)
        advanceTimeBy(2)
        runCurrent()
        assertFalse("the notice is transient", vm.state.value.chat.sessionNotice)

        first = true
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(vm.state.value.chat.sessionNotice)
        vm.onInputChange(androidx.compose.ui.text.input.TextFieldValue("x"))
        assertFalse("the next interaction hides the notice", vm.state.value.chat.sessionNotice)
    }

    @Test
    fun anEarlierPageFromAReplacedHarnessIsNotPublished() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { terminal ->
                when (terminal.foreground?.name) {
                    "codex" -> ChatHarnessIdentity.Supported("codex", "Codex")
                    else -> ChatHarnessIdentity.Supported("claude-code", "Claude Code")
                }
            }
            nextRead = {
                ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(2, "current")), hasEarlier = true)
            }
            nextEarlier = {
                ChatRead(
                    ChatReadStatus.Ready,
                    listOf(ChatItem.User(1, "earlier from the old harness"), ChatItem.Assistant(2, "current")),
                    hasEarlier = false,
                )
            }
            earlierGate = gate
        }
        val (h, vm) = openAgent(
            fake,
            terminal = terminalJson(
                "t1",
                status = "working",
                app = "claude-code",
                foreground = foregroundJson(pid = 7, name = "claude"),
            ),
        )
        vm.startChat()
        runCurrent()
        assertTrue(vm.state.value.chat.hasEarlier)

        vm.onLoadEarlierChat(asked = true)
        runCurrent()
        assertEquals(1, fake.earlierCount)

        h.pushEvent(eventLine("foreground", "t1", 2, foregroundJson(pid = 7, name = "codex")))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertFalse(vm.state.value.chat.loadingEarlier)
        assertTrue(
            "the old harness's earlier page must not be published",
            vm.state.value.chat.items.none { it is ChatItem.User && it.text.contains("earlier from the old harness") },
        )
    }

    @Test
    fun aJumpToLatestFromAReplacedHarnessIsNotPublished() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { terminal ->
                when (terminal.foreground?.name) {
                    "codex" -> ChatHarnessIdentity.Supported("codex", "Codex")
                    else -> ChatHarnessIdentity.Supported("claude-code", "Claude Code")
                }
            }
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "history")), detached = true) }
            nextLatest = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(2, "latest from the old harness"))) }
            latestGate = gate
        }
        val (h, vm) = openAgent(
            fake,
            terminal = terminalJson(
                "t1",
                status = "working",
                app = "claude-code",
                foreground = foregroundJson(pid = 7, name = "claude"),
            ),
        )
        vm.startChat()
        runCurrent()
        assertTrue(vm.state.value.chat.detached)

        vm.onJumpToLatestChat()
        runCurrent()
        assertEquals(1, fake.latestCount)

        h.pushEvent(eventLine("foreground", "t1", 2, foregroundJson(pid = 7, name = "codex")))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertTrue(
            "the old harness's latest page must not be published",
            vm.state.value.chat.items.none { it is ChatItem.User && it.text.contains("latest from the old harness") },
        )
    }

    @Test
    fun aDetachedWindowOffersJumpToLatest() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "history")), detached = true) }
            nextLatest = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(2, "latest"))) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertTrue(vm.state.value.chat.detached)

        vm.onJumpToLatestChat()
        runCurrent()

        assertEquals(1, fake.latestCount)
        assertFalse(vm.state.value.chat.detached)
        assertEquals(listOf("latest"), vm.state.value.chat.items.map { (it as ChatItem.User).text })
    }

    @Test
    fun aMachineWithoutBase64HasItsOwnAvailability() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.ReadError, reason = ChatReadReason.NoBase64) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()

        assertEquals(ChatAvailability.NoBase64, vm.state.value.chat.availability)
        assertEquals(1, fake.refreshCount)
    }

    @Test
    fun aMissingPythonInterpreterIsUnsupportedWithItsOwnReason() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.ReadError, reason = ChatReadReason.MissingPython) }
        }
        val (_, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode"))
        vm.startChat()
        runCurrent()

        assertEquals(ChatAvailability.Unsupported, vm.state.value.chat.availability)
        assertEquals(ChatUnsupportedReason.MissingPython, vm.state.value.chat.unsupportedReason)
        assertEquals(1, fake.refreshCount)
    }

    @Test
    fun aHarnessChangeUnderTheSamePidReplacesTheReaderAndDiscardsTheInFlightRead() = chatTest {
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        val fake = FakeChat().apply {
            this.gate = gate
            identity = { terminal ->
                when (terminal.foreground?.name) {
                    "codex" -> ChatHarnessIdentity.Supported("codex", "Codex")
                    else -> ChatHarnessIdentity.Supported("claude-code", "Claude Code")
                }
            }
            nextRead = {
                reads++
                ChatRead(
                    ChatReadStatus.Ready,
                    listOf(ChatItem.Assistant(1, if (reads == 1) "old harness" else "new harness")),
                )
            }
        }
        val (h, vm) = openAgent(
            fake,
            terminal = terminalJson(
                "t1",
                status = "working",
                app = "claude-code",
                foreground = foregroundJson(pid = 7, name = "claude"),
            ),
        )
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        h.pushEvent(eventLine("foreground", "t1", 2, foregroundJson(pid = 7, name = "codex")))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        // The old harness read is discarded, and the wake queued by the harness change opens and reads the new harness
        // immediately without sleeping 3 s.
        assertEquals("a new reader is opened for the new harness", listOf(7L, 7L), fake.openPids)
        assertEquals(2, fake.refreshCount)
        assertEquals(
            listOf("new harness"),
            vm.state.value.chat.items.map { (it as ChatItem.Assistant).text },
        )
    }

    @Test
    fun aMissingPythonReasonDoesNotSurviveAHarnessChangeUnderTheSamePid() = chatTest {
        val fake = FakeChat().apply {
            identity = { terminal ->
                when (terminal.foreground?.name) {
                    "codex" -> ChatHarnessIdentity.Supported("codex", "Codex")
                    else -> ChatHarnessIdentity.Supported("opencode", "OpenCode")
                }
            }
            nextRead = { ChatRead(ChatReadStatus.ReadError, reason = ChatReadReason.MissingPython) }
        }
        val (h, vm) = openAgent(
            fake,
            terminal = terminalJson(
                "t1",
                status = "working",
                app = "opencode",
                foreground = foregroundJson(pid = 7, name = "opencode"),
            ),
        )
        vm.startChat()
        runCurrent()
        assertEquals(ChatAvailability.Unsupported, vm.state.value.chat.availability)
        assertEquals(ChatUnsupportedReason.MissingPython, vm.state.value.chat.unsupportedReason)

        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "codex reply"))) }
        h.pushEvent(eventLine("foreground", "t1", 2, foregroundJson(pid = 7, name = "codex")))
        runCurrent()
        advanceTimeBy(3_001)
        runCurrent()

        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)
        assertNull(vm.state.value.chat.unsupportedReason)
        assertNull(vm.state.value.chat.unsupportedHarness)
        assertEquals(listOf("codex reply"), vm.state.value.chat.items.map { (it as ChatItem.Assistant).text })
    }

    @Test
    fun aWalDatabaseWithoutSidecarsIsARecoverableAvailability() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.WaitingDatabase) }
        }
        val (_, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "opencode"))
        vm.startChat()
        runCurrent()

        assertEquals(ChatAvailability.WaitingDatabase, vm.state.value.chat.availability)
        assertEquals(1, fake.refreshCount)
    }

    @Test
    fun answeringActiveQuestionSendsDownAndEnterOnceAndGuardsDoubleSend() = chatTest {
        val question = ChatItem.Question(
            id = 42,
            prompt = "Pick one",
            options = listOf(
                ChatItem.Question.Option("First"),
                ChatItem.Question.Option("Second"),
            ),
            status = ChatQuestionStatus.Running,
        )
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(question)) } }
        val (h, vm) = openAgent(fake)
        val sentKeys = mutableListOf<List<String>>()
        h.connector.commandReply = { request ->
            if (request.getValue("method").jsonPrimitive.content == "terminal.keys") {
                sentKeys += request.getValue("params").jsonObject.getValue("keys").jsonArray
                    .map { it.jsonPrimitive.content }
            }
            h.core.handle(request) ?: error("unexpected ${request.getValue("method")}")
        }
        vm.startChat()
        runCurrent()

        vm.onAnswerQuestion(42, 1)
        vm.onAnswerQuestion(42, 0)
        vm.onCancelQuestion(42)
        runCurrent()

        assertEquals(listOf(listOf("down", "enter")), sentKeys)
        assertTrue(42L in vm.state.value.chat.answeringQuestionIds)
    }

    @Test
    fun cancellingActiveQuestionSendsEscOnceAndGuardsDoubleSend() = chatTest {
        val question = ChatItem.Question(
            id = 43,
            prompt = "Pick one",
            options = listOf(ChatItem.Question.Option("First")),
            status = ChatQuestionStatus.Running,
        )
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(question)) } }
        val (h, vm) = openAgent(fake)
        val sentKeys = mutableListOf<List<String>>()
        h.connector.commandReply = { request ->
            if (request.getValue("method").jsonPrimitive.content == "terminal.keys") {
                sentKeys += request.getValue("params").jsonObject.getValue("keys").jsonArray
                    .map { it.jsonPrimitive.content }
            }
            h.core.handle(request) ?: error("unexpected ${request.getValue("method")}")
        }
        vm.startChat()
        runCurrent()

        vm.onCancelQuestion(43)
        vm.onCancelQuestion(43)
        runCurrent()

        assertEquals(listOf(listOf("esc")), sentKeys)
        assertTrue(43L in vm.state.value.chat.answeringQuestionIds)
    }

    @Test
    fun supersededOrOfflineQuestionIgnoresAnswerAndCancel() = chatTest {
        val question = ChatItem.Question(
            id = 44,
            prompt = "Pick one",
            options = listOf(ChatItem.Question.Option("First"), ChatItem.Question.Option("Second")),
            status = ChatQuestionStatus.Running,
        )
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(question, ChatItem.User(45, "First"))) }
        }
        val (h, vm) = openAgent(fake)
        val sentKeys = mutableListOf<List<String>>()
        h.connector.commandReply = { request ->
            if (request.getValue("method").jsonPrimitive.content == "terminal.keys") {
                sentKeys += request.getValue("params").jsonObject.getValue("keys").jsonArray
                    .map { it.jsonPrimitive.content }
            }
            h.core.handle(request) ?: error("unexpected ${request.getValue("method")}")
        }
        vm.startChat()
        runCurrent()

        vm.onAnswerQuestion(44, 1)
        vm.onCancelQuestion(44)
        runCurrent()

        assertTrue("question followed by User must not send keys", sentKeys.isEmpty())
        assertTrue(vm.state.value.chat.answeringQuestionIds.isEmpty())
    }

    @Test
    fun questionAnswerAndCancelDoNotFireInTerminalMode() = chatTest {
        val question = ChatItem.Question(
            id = 46,
            prompt = "Pick one",
            options = listOf(ChatItem.Question.Option("First"), ChatItem.Question.Option("Second")),
            status = ChatQuestionStatus.Running,
        )
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(question)) } }
        val (h, vm) = openAgent(fake)
        val sentKeys = mutableListOf<List<String>>()
        h.connector.commandReply = { request ->
            if (request.getValue("method").jsonPrimitive.content == "terminal.keys") {
                sentKeys += request.getValue("params").jsonObject.getValue("keys").jsonArray
                    .map { it.jsonPrimitive.content }
            }
            h.core.handle(request) ?: error("unexpected ${request.getValue("method")}")
        }
        vm.startChat()
        runCurrent()

        vm.onMode(AgentViewMode.Terminal)
        runCurrent()

        vm.onAnswerQuestion(46, 0)
        vm.onCancelQuestion(46)
        runCurrent()

        assertTrue("keys must not be sent while in Terminal mode", sentKeys.isEmpty())
        assertTrue(vm.state.value.chat.answeringQuestionIds.isEmpty())
    }

    @Test
    fun outOfRangeOptionIndexDoesNotSendOrLockCard() = chatTest {
        val question = ChatItem.Question(
            id = 47,
            prompt = "Pick one",
            options = listOf(ChatItem.Question.Option("First"), ChatItem.Question.Option("Second")),
            status = ChatQuestionStatus.Running,
        )
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(question)) } }
        val (h, vm) = openAgent(fake)
        val sentKeys = mutableListOf<List<String>>()
        h.connector.commandReply = { request ->
            if (request.getValue("method").jsonPrimitive.content == "terminal.keys") {
                sentKeys += request.getValue("params").jsonObject.getValue("keys").jsonArray
                    .map { it.jsonPrimitive.content }
            }
            h.core.handle(request) ?: error("unexpected ${request.getValue("method")}")
        }
        vm.startChat()
        runCurrent()

        vm.onAnswerQuestion(47, -1)
        vm.onAnswerQuestion(47, 2)
        runCurrent()
        assertTrue(sentKeys.isEmpty())
        assertTrue(vm.state.value.chat.answeringQuestionIds.isEmpty())

        vm.onAnswerQuestion(47, 1)
        runCurrent()
        assertEquals(listOf(listOf("down", "enter")), sentKeys)
    }

    @Test
    fun sessionChangeClearsAnsweringGuardForNewSession() = chatTest {
        val question = ChatItem.Question(
            id = 48,
            prompt = "Pick one",
            options = listOf(ChatItem.Question.Option("First"), ChatItem.Question.Option("Second")),
            status = ChatQuestionStatus.Running,
        )
        var changed = false
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(question), sessionChanged = changed) }
        }
        val (h, vm) = openAgent(fake)
        val sentKeys = mutableListOf<List<String>>()
        h.connector.commandReply = { request ->
            if (request.getValue("method").jsonPrimitive.content == "terminal.keys") {
                sentKeys += request.getValue("params").jsonObject.getValue("keys").jsonArray
                    .map { it.jsonPrimitive.content }
            }
            h.core.handle(request) ?: error("unexpected ${request.getValue("method")}")
        }
        vm.startChat()
        runCurrent()

        vm.onAnswerQuestion(48, 0)
        runCurrent()
        assertTrue(48L in vm.state.value.chat.answeringQuestionIds)

        changed = true
        advanceTimeBy(3_000)
        runCurrent()
        assertFalse("new session must clear answering guard", 48L in vm.state.value.chat.answeringQuestionIds)

        vm.onAnswerQuestion(48, 1)
        runCurrent()
        assertEquals(listOf(listOf("enter"), listOf("down", "enter")), sentKeys)
    }

    /**
     * Switching to Chat persists in [io.github.werlang.whistl.data.SettingsStore] so the next opened supported agent
     * starts in Chat even across ViewModel/repository recreation; an unsupported agent falls back to Terminal without
     * overwriting the persisted Chat preference.
     */
    @Test
    fun lastChosenModePersistsAcrossAgentsAndUnsupportedFallsBackToTerminal() = chatTest {
        val store = InMemorySettingsStore()
        val fake = FakeChat().apply {
            identity = { terminal ->
                if (terminal.address == "t-unsupported") {
                    ChatHarnessIdentity.Unsupported(null)
                } else {
                    ChatHarnessIdentity.Supported("claude-code", "Claude Code")
                }
            }
        }
        val termA = terminalJson("t-a", status = "working", app = "claude-code")
        val termB = terminalJson("t-b", status = "idle", app = "claude-code")
        val termUnsupported = terminalJson("t-unsupported", status = null)
        val h = RepoStack(this)
        h.core.terminals += listOf(termA, termB, termUnsupported)
        h.connector.eventsPipeFactory = {
            snapshotPipe(eventsSnapshot(1, listOf(termA, termB, termUnsupported)))
        }
        h.addMachine()
        runCurrent()

        fun openWithFreshSettings(address: String): AgentViewModel {
            val freshSettings = io.github.werlang.whistl.data.DefaultSettingsRepository(store)
            val vm = AgentViewModel(
                h.terminals,
                h.agents,
                h.machines,
                freshSettings,
                "m1",
                address,
                FakePins(),
                chat = fake,
                chatWork = main.dispatcher,
            )
            agents += vm
            return vm
        }

        // Agent A starts in Terminal (default) and switches to Chat.
        val vmA = openWithFreshSettings("t-a")
        runCurrent()
        assertEquals(AgentViewMode.Terminal, vmA.state.value.mode)
        vmA.onMode(AgentViewMode.Chat)
        runCurrent()
        assertEquals(AgentViewMode.Chat, vmA.state.value.mode)

        // Agent B (recreated ViewModel + repository over the same store) opens in Chat.
        val vmB = openWithFreshSettings("t-b")
        runCurrent()
        assertEquals(AgentViewMode.Chat, vmB.state.value.mode)

        // Unsupported agent falls back to Terminal so the shell is never hidden, while keeping Chat saved in the store.
        val vmUnsupported = openWithFreshSettings("t-unsupported")
        runCurrent()
        assertEquals(AgentViewMode.Terminal, vmUnsupported.state.value.mode)
        assertEquals(
            AgentViewMode.Chat,
            io.github.werlang.whistl.data.DefaultSettingsRepository(store).settings.value.agentViewMode,
        )

        // Opening another supported agent still honours the persisted Chat preference.
        val vmBAgain = openWithFreshSettings("t-b")
        runCurrent()
        assertEquals(AgentViewMode.Chat, vmBAgain.state.value.mode)

        // Manual toggle on an unsupported terminal moves freely to Chat and back to Terminal without getting stuck.
        vmUnsupported.onMode(AgentViewMode.Chat)
        runCurrent()
        assertEquals(AgentViewMode.Chat, vmUnsupported.state.value.mode)
        assertEquals(ChatAvailability.Unsupported, vmUnsupported.state.value.chat.availability)
        vmUnsupported.onMode(AgentViewMode.Terminal)
        runCurrent()
        assertEquals(AgentViewMode.Terminal, vmUnsupported.state.value.mode)

        // Switching mode on one agent does not retroactively change an already-open agent's active surface.
        val sharedSettings = io.github.werlang.whistl.data.DefaultSettingsRepository(store)
        sharedSettings.setAgentViewMode(AgentViewMode.Terminal)
        val openA = AgentViewModel(h.terminals, h.agents, h.machines, sharedSettings, "m1", "t-a", FakePins(), chat = fake, chatWork = main.dispatcher)
        val openB = AgentViewModel(h.terminals, h.agents, h.machines, sharedSettings, "m1", "t-b", FakePins(), chat = fake, chatWork = main.dispatcher)
        agents += listOf(openA, openB)
        runCurrent()
        assertEquals(AgentViewMode.Terminal, openA.state.value.mode)
        assertEquals(AgentViewMode.Terminal, openB.state.value.mode)

        openB.onMode(AgentViewMode.Chat)
        runCurrent()
        assertEquals(AgentViewMode.Chat, openB.state.value.mode)
        assertEquals(AgentViewMode.Terminal, openA.state.value.mode)
    }

    private val revealText = "The parser rejects an empty line before it reaches the tokenizer. I will look at the branch " +
        "that returns early and then run the failing test again to confirm the fix."

    /** Advances the reveal clock one step at a time until it ends, returning every length drawn on the way. */
    private fun TestScope.drainReveal(vm: AgentViewModel): List<Int> {
        val drawn = mutableListOf<Int>()
        vm.state.value.chat.reveal?.let { drawn += it.shown }
        repeat(200) {
            if (vm.state.value.chat.reveal == null) return drawn
            advanceTimeBy(REVEAL_STEP_MS)
            runCurrent()
            vm.state.value.chat.reveal?.let { drawn += it.shown }
        }
        return drawn
    }

    @Test
    fun aNewReplyOnTheLiveTailIsRevealedInStepsAndEndsWhole() = chatTest {
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"))) } }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertNull("the first read has nothing new to the reader", vm.state.value.chat.reveal)

        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, revealText))) }
        advanceTimeBy(3_001)
        runCurrent()
        val first = vm.state.value.chat.reveal
        assertEquals(2L, first?.itemId)
        assertEquals("the first step is drawn at once", nextRevealLength(revealText, 0), first?.shown)
        assertEquals("items keep the whole text, for copying", revealText, (vm.state.value.chat.items[1] as ChatItem.Assistant).text)

        val drawn = drainReveal(vm)
        assertTrue("revealed in more than one step: $drawn", drawn.size > 1)
        assertEquals(drawn.sorted(), drawn)
        assertNull(vm.state.value.chat.reveal)
        assertEquals(revealText, (vm.state.value.chat.items[1] as ChatItem.Assistant).text)
    }

    @Test
    fun aPollDuringARevealContinuesItInsteadOfRestarting() = chatTest {
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"))) } }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        val long = (0 until 300).joinToString(" ") { "word$it" }
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, long))) }
        advanceTimeBy(3_001)
        runCurrent()
        // Run the clock up to just before the next poll, then let the poll land with the same reply.
        advanceTimeBy(2_940)
        runCurrent()
        val before = vm.state.value.chat.reveal?.shown ?: error("the reveal ended before the poll")
        advanceTimeBy(61)
        runCurrent()
        assertTrue("the poll kept the reveal going", fake.refreshCount >= 3)
        // Still revealing, and further along: ending it here would be a restart too.
        val after = vm.state.value.chat.reveal?.shown ?: error("the poll ended the reveal")
        assertTrue("never restarted: $before then $after", after > before)
    }

    @Test
    fun theFirstReadShowsTheNewestReplyAtOnce() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, revealText))) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertNull(vm.state.value.chat.reveal)
        advanceTimeBy(3_001)
        runCurrent()
        assertNull("the same reply on a later poll is not new either", vm.state.value.chat.reveal)
    }

    @Test
    fun leavingChatOrScrollingUpFinishesTheReveal() = chatTest {
        val fake = FakeChat().apply { nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"))) } }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, revealText))) }
        advanceTimeBy(3_001)
        runCurrent()
        assertTrue(vm.state.value.chat.reveal != null)

        vm.onMode(AgentViewMode.Terminal)
        runCurrent()
        assertNull("leaving Chat shows the reply in full", vm.state.value.chat.reveal)

        // Back in Chat, the first read is a first read again: a reply that arrived meanwhile is not typed out.
        fake.nextRead = {
            ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, revealText), ChatItem.Assistant(3, revealText + " Again.")))
        }
        vm.onMode(AgentViewMode.Chat)
        runCurrent()
        assertNull(vm.state.value.chat.reveal)

        fake.nextRead = {
            ChatRead(
                ChatReadStatus.Ready,
                listOf(ChatItem.User(1, "why?"), ChatItem.Assistant(2, revealText), ChatItem.Assistant(3, revealText + " Again."), ChatItem.Assistant(4, "A later reply.")),
            )
        }
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(4L, vm.state.value.chat.reveal?.itemId)
        vm.onChatReadingTail(false)
        assertNull("scrolling up shows the reply in full", vm.state.value.chat.reveal)
    }

    @Test
    fun aTurnsEditsAreSummarizedOnItsLastReply() = chatTest {
        val edit = ChatItem.Tool(
            2, "t2", "Edit", "a.kt", "", io.github.werlang.whistl.core.chat.ChatToolStatus.Done,
            io.github.werlang.whistl.core.chat.ChatToolAction.Edit,
            listOf(io.github.werlang.whistl.core.chat.ChatFileChange("a.kt", 3, 1)),
        )
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "fix"), edit, ChatItem.Assistant(3, "Fixed."))) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(listOf("a.kt"), (vm.state.value.chat.items[2] as ChatItem.Assistant).changedFiles)
    }

    @Test
    fun aTitleChangeDuringInFlightReadDoesNotDiscardClaudeOrCodex() = chatTest {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeChat().apply {
            identity = { ChatHarnessIdentity.Supported("claude-code", "Claude Code") }
            this.gate = gate
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "final reply"))) }
        }
        val (h, vm) = openAgent(
            fake,
            terminal = terminalJson("t1", status = "working", app = "claude-code", title = "⠋ Working"),
        )
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        // Claude Code spinner / completion title update arrives while the read is in flight.
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("✳ Done"))))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)
        assertEquals(
            listOf("final reply"),
            vm.state.value.chat.items.map { (it as ChatItem.Assistant).text },
        )
    }

    @Test
    fun leavingWorkingWakesChatPollImmediatelyAndResetsBackoff() = chatTest {
        var fail = true
        val fake = FakeChat().apply {
            nextRead = {
                if (fail) ChatRead(ChatReadStatus.ReadError)
                else ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "turn finished")))
            }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "claude-code"))
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)
        assertEquals(ChatAvailability.ReadError, vm.state.value.chat.availability)

        // Even while backed off to 6 s, transitioning Working -> Done wakes the poll immediately.
        fail = false
        h.pushEvent(eventLine("status", "t1", 2, dataOf("status" to JsonPrimitive("done"))))
        runCurrent()

        assertEquals(2, fake.refreshCount)
        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)
        assertEquals(
            listOf("turn finished"),
            vm.state.value.chat.items.map { (it as ChatItem.Assistant).text },
        )
    }

    @Test
    fun finishedTerminalReadsFinalTailOnceBeforeReportingFinished() = chatTest {
        var reply = "before exit"
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, reply))) }
        }
        val (h, vm) = openAgent(fake, terminal = terminalJson("t1", status = "working", app = "claude-code"))
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)
        assertEquals(listOf("before exit"), vm.state.value.chat.items.map { (it as ChatItem.Assistant).text })

        reply = "final message before process exit"
        h.pushEvent(
            eventLine(
                "finished",
                "t1",
                2,
                dataOf("exit_code" to JsonPrimitive(0), "finished_ms" to JsonPrimitive(2_000L)),
            ),
        )
        runCurrent()

        assertEquals("expected one final refresh on Finished", 2, fake.refreshCount)
        assertEquals(ChatAvailability.Finished, vm.state.value.chat.availability)
        assertEquals(
            listOf("final message before process exit"),
            vm.state.value.chat.items.map { (it as ChatItem.Assistant).text },
        )

        // Subsequent scheduled polls do not re-read the finished terminal.
        advanceTimeBy(3_500)
        runCurrent()
        assertEquals(2, fake.refreshCount)
    }

    @Test
    fun reconnectingBeforeSnapshotStillWakesWhenTerminalReappears() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "initial"))) }
        }
        val term = terminalJson("t1", status = "working", app = "claude-code")
        val (h, vm) = openAgent(fake, terminal = term)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        // Drop the connection while the app is stopped; the terminal disappears from agentsRepo.
        vm.onLifecycleStarted(false)
        runCurrent()
        var heldPipe: io.github.werlang.whistl.support.FakeLinePipe? = null
        var heldRequestId = 1L
        h.connector.eventsPipeFactory = {
            io.github.werlang.whistl.support.FakeLinePipe { line ->
                heldPipe = this
                heldRequestId = io.github.werlang.whistl.support.requestIdOf(line)
            }
        }
        h.connector.script(
            FakeMachineConnector.Attempt.Unreachable,
            FakeMachineConnector.Attempt.Unreachable,
            FakeMachineConnector.Attempt.Unreachable,
        )
        h.connector.lastSession!!.kill()
        advanceTimeBy(500)
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(h.agents.agents.value.isEmpty())

        // Reconnect: Connected fires before the events snapshot repopulates the terminal -> transient Offline.
        fake.nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.Assistant(1, "after reconnect"))) }
        vm.onLifecycleStarted(true)
        vm.onReconnect()
        runCurrent()
        assertEquals("poll cannot read while snapshot is still absent", 1, fake.refreshCount)
        assertEquals(ChatAvailability.Offline, vm.state.value.chat.availability)

        // When the snapshot arrives, Chat must wake immediately without waiting 3 s.
        heldPipe!!.push(io.github.werlang.whistl.support.withId(eventsSnapshot(1, listOf(term)), heldRequestId))
        runCurrent()

        assertEquals("terminal reappearing in snapshot must wake poll immediately", 2, fake.refreshCount)
        assertEquals(ChatAvailability.Ready, vm.state.value.chat.availability)
        assertEquals(
            listOf("after reconnect"),
            vm.state.value.chat.items.map { (it as ChatItem.Assistant).text },
        )
    }

    @Test
    fun onStopThenOnStartPublishesAccumulatedTurnWholeWithoutReveal() = chatTest {
        val fake = FakeChat().apply {
            nextRead = { ChatRead(ChatReadStatus.Ready, listOf(ChatItem.User(1, "hi"), ChatItem.Assistant(2, "first"))) }
        }
        val (_, vm) = openAgent(fake)
        vm.startChat()
        runCurrent()
        assertEquals(1, fake.refreshCount)

        vm.onLifecycleStarted(false)
        runCurrent()

        val longReply = "A complete reply written while the app was in the background, long enough to pace if primed."
        fake.nextRead = {
            ChatRead(
                ChatReadStatus.Ready,
                listOf(
                    ChatItem.User(1, "hi"),
                    ChatItem.Assistant(2, "first"),
                    ChatItem.Thought(3, "thinking"),
                    ChatItem.Assistant(4, longReply),
                ),
            )
        }

        vm.onLifecycleStarted(true)
        runCurrent()

        assertEquals(2, fake.refreshCount)
        assertNull("returning from background must publish whole without paced reveal", vm.state.value.chat.reveal)
        assertEquals(longReply, (vm.state.value.chat.items.last() as ChatItem.Assistant).text)
    }

    private companion object {
        /** A PID no process of this host has. */
        const val READER_PID: Long = 999_999_999L
    }
}
