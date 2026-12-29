package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.chat.ChatHarnessIdentity
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.KnownAgents
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.FakePins
import io.github.werlang.whistl.support.InMemorySettingsStore
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.terminalJson
import io.github.werlang.whistl.ui.agent.AgentViewMode
import io.github.werlang.whistl.ui.agent.AgentViewModel
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatUnsupportedReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * The final chat harness matrix (SPEC §2.5): the four adapters AppContainer registers, every other [KnownAgents.table]
 * entry named by its canonical display name, and unknown programs named defensively. The unsupported agents open Chat
 * with the reason and never enter a read poll.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatHarnessMatrixTest {

    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val log = RecordingLog()

    /** A chat loop left running must fail this class in bounded wall time, never spin the gate for half an hour. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    private val supportedByAdapter: Map<String, String> = mapOf(
        "claude" to "Claude Code",
        "codex" to "Codex",
        "opencode" to "OpenCode",
        "agy" to "Antigravity",
    )

    private fun service(stack: RepoStack): MachineChatTranscriptService = MachineChatTranscriptService(
        machines = stack.machines,
        claudeScript = "# test",
        codexScript = "# test",
        openCodeScript = "# test",
        antigravityScript = "# test",
    )

    private fun terminal(
        agentApp: String?,
        argv: List<String> = emptyList(),
        name: String? = null,
        foreground: Foreground? = null,
    ): Terminal = Terminal(
        address = "t1",
        name = name,
        argv = argv,
        cwd = "/home/u/project",
        labels = emptyMap(),
        state = TerminalState.Live,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = 1_000L,
        finishedMs = null,
        title = null,
        pid = null,
        signal = null,
        reason = null,
        keep = false,
        agentApp = agentApp,
        foreground = foreground,
    )

    @Test
    fun everyKnownAgentIsEitherSupportedByTheFourAdaptersOrNamedByItsCanonicalDisplayName() = runTest {
        val stack = RepoStack(this)
        val matrix = service(stack)

        for (agent in KnownAgents.table) {
            val identity = matrix.identify(terminal(agentApp = agent.id, argv = agent.argv, name = agent.displayName))
            assertTrue("${agent.id} must offer a name", !identity.displayName.isNullOrBlank())
            if (agent.id in supportedByAdapter) {
                assertTrue("${agent.id} must be read by an adapter", identity is ChatHarnessIdentity.Supported)
                assertEquals(supportedByAdapter.getValue(agent.id), identity.displayName)
            } else {
                assertTrue("${agent.id} must not be read", identity is ChatHarnessIdentity.Unsupported)
                assertEquals(agent.displayName, identity.displayName)
            }
        }
    }

    @Test
    fun anUnknownProgramUsesItsOwnIdentityAndNeverTheTerminalDisplayNameOrStaleArgv() = runTest {
        val stack = RepoStack(this)
        val matrix = service(stack)

        val unknown = matrix.identify(
            terminal(agentApp = "mystery-cli", argv = listOf("bash"), name = "Friendly Chat"),
        )
        assertEquals(ChatHarnessIdentity.Unsupported("mystery-cli"), unknown)

        val foregroundShell = terminal(
            agentApp = "claude-code",
            argv = listOf("claude"),
            foreground = Foreground(pid = 7L, name = "bash", argv = listOf("bash"), cwd = "/home/u/project"),
        )
        assertEquals("a shell under another PID inherits no agent", ChatHarnessIdentity.Unsupported(null), matrix.identify(foregroundShell))

        val wrapper = terminal(
            agentApp = "claude-code",
            argv = listOf("claude"),
            foreground = Foreground(
                pid = 7L,
                name = "sh",
                argv = listOf("sh", "-c", "exec codex"),
                cwd = "/home/u/project",
            ),
        )
        assertEquals(ChatHarnessIdentity.Supported("codex", "Codex"), matrix.identify(wrapper))
    }

    @Test
    fun aWrapperPromptThatNamesAnotherAgentStaysData() = runTest {
        val stack = RepoStack(this)
        val matrix = service(stack)

        val prompt = terminal(
            agentApp = null,
            argv = listOf("node", "/tmp/another-cli.js", "--prompt", "compare codex and claude"),
        )
        assertEquals(ChatHarnessIdentity.Unsupported("another-cli.js"), matrix.identify(prompt))

        val shell = terminal(
            agentApp = null,
            foreground = Foreground(
                pid = 7L,
                name = "sh",
                argv = listOf("sh", "-c", "echo \"claude --conversation 01a2b3c4-0000-7000-8000-000000000001\""),
                cwd = "/home/u/project",
            ),
        )
        assertFalse(matrix.identify(shell) is ChatHarnessIdentity.Supported)
    }

    @Test
    fun aShellEnvOrRuntimeStillReachesTheProgramInTheProgramPosition() = runTest {
        val stack = RepoStack(this)
        val matrix = service(stack)

        val shellExec = terminal(
            agentApp = null,
            foreground = Foreground(pid = 7L, name = "sh", argv = listOf("sh", "-c", "exec codex"), cwd = "/home/u/project"),
        )
        assertEquals(ChatHarnessIdentity.Supported("codex", "Codex"), matrix.identify(shellExec))

        val env = terminal(
            agentApp = null,
            foreground = Foreground(pid = 7L, name = "env", argv = listOf("env", "FOO=1", "claude"), cwd = "/home/u/project"),
        )
        assertEquals(ChatHarnessIdentity.Supported("claude-code", "Claude Code"), matrix.identify(env))

        val runtime = terminal(
            agentApp = null,
            foreground = Foreground(pid = 7L, name = "node", argv = listOf("node", "/opt/codex"), cwd = "/home/u/project"),
        )
        assertEquals(ChatHarnessIdentity.Supported("codex", "Codex"), matrix.identify(runtime))
    }

    @Test
    fun aPartialForegroundFallsBackToThePositiveAgentAppButAKnownOneOverridesIt() = runTest {
        val stack = RepoStack(this)
        val matrix = service(stack)

        val partial = terminal(
            agentApp = "codex",
            argv = listOf("bash"),
            foreground = Foreground(pid = 7L),
        )
        assertEquals(ChatHarnessIdentity.Supported("codex", "Codex"), matrix.identify(partial))

        val known = terminal(
            agentApp = "claude-code",
            argv = listOf("claude"),
            foreground = Foreground(pid = 7L, name = "opencode", argv = listOf("opencode"), cwd = "/home/u/project"),
        )
        assertEquals(ChatHarnessIdentity.Supported("opencode", "OpenCode"), matrix.identify(known))
    }

    @Test
    fun everyKnownAgentWithoutAnAdapterOpensChatWithItsNameAndNoPollRuns() = runTest {
        val unsupported = KnownAgents.table.filter { it.id !in supportedByAdapter }
        for (agent in unsupported) {
            val stack = RepoStack(this)
            val matrix = service(stack)
            val terminal = terminalJson("t1", status = "idle", app = agent.id, name = agent.displayName)
            val vm = openAgent(stack, matrix, terminal)
            val execsBefore = stack.core.methods.count { it == "machine.exec" }

            vm.onScreenVisible(true)
            vm.onLifecycleStarted(true)
            vm.onMode(AgentViewMode.Chat)
            runCurrent()

            assertEquals("${agent.id} must open Chat", AgentViewMode.Chat, vm.state.value.mode)
            assertEquals(ChatAvailability.Unsupported, vm.state.value.chat.availability)
            assertEquals(ChatUnsupportedReason.NoAdapter, vm.state.value.chat.unsupportedReason)
            assertEquals(agent.displayName, vm.state.value.chat.unsupportedHarness)
            assertFalse(vm.state.value.chatEnabled)
            assertEquals(
                "Chat must not read ${agent.id}",
                execsBefore,
                stack.core.methods.count { it == "machine.exec" },
            )
        }
    }

    @Test
    fun anUnknownAgentShowsItsDefensiveIdentityAndNotTheTerminalName() = runTest {
        val stack = RepoStack(this)
        val matrix = service(stack)
        val vm = openAgent(
            stack,
            matrix,
            terminalJson("t1", status = "idle", app = "mystery-cli", name = "Friendly Chat"),
        )
        val execsBefore = stack.core.methods.count { it == "machine.exec" }

        vm.onScreenVisible(true)
        vm.onLifecycleStarted(true)
        vm.onMode(AgentViewMode.Chat)
        runCurrent()

        assertEquals(ChatAvailability.Unsupported, vm.state.value.chat.availability)
        assertEquals("mystery-cli", vm.state.value.chat.unsupportedHarness)
        assertEquals(execsBefore, stack.core.methods.count { it == "machine.exec" })
    }

    @Test
    fun transportLostDuringChatExecReportsLostOnLease() = runTest {
        val stack = RepoStack(this)
        var reportedLost = 0
        val brokenPipe = object : io.github.werlang.whistl.core.rpc.LinePipe {
            override suspend fun readLine(): String? = null
            override suspend fun writeLine(line: String) {
                throw io.github.werlang.whistl.core.rpc.TransportLost("half-open socket")
            }
            override suspend fun close() = Unit
        }
        val rpc = io.github.werlang.whistl.core.rpc.JsonRpcConnection(brokenPipe, backgroundScope)
        val brokenClient = io.github.werlang.whistl.core.rpc.HcClient(
            command = rpc,
            openEventsPipe = { throw io.github.werlang.whistl.core.rpc.TransportLost("unused") },
            scope = backgroundScope,
        )
        val recordingMachines = object : MachinesRepository by stack.machines {
            override suspend fun acquire(id: String): MachineLease = object : MachineLease {
                override val machineId: String = id
                override fun client(): io.github.werlang.whistl.core.rpc.HcClient = brokenClient
                override suspend fun openStream(): io.github.werlang.whistl.core.rpc.FramedSession =
                    throw io.github.werlang.whistl.core.rpc.TransportLost("unused")
                override fun reportLost(
                    client: io.github.werlang.whistl.core.rpc.HcClient,
                    cause: io.github.werlang.whistl.core.rpc.TransportLost,
                ) {
                    if (client === brokenClient) reportedLost++
                }
                override suspend fun release() = Unit
            }
        }
        val chatService = MachineChatTranscriptService(
            machines = recordingMachines,
            claudeScript = "# test",
            codexScript = "# test",
            openCodeScript = "# test",
            antigravityScript = "# test",
        )
        val reader = chatService.open(
            "m1",
            terminal(
                agentApp = "claude-code",
                argv = listOf("claude"),
                foreground = Foreground(pid = 7L, name = "claude", argv = listOf("claude"), cwd = "/home/u/project"),
            ),
        )!!

        val read = reader.refresh()

        assertEquals(io.github.werlang.whistl.core.chat.ChatReadStatus.ReadError, read.status)
        assertEquals("TransportLost from machine.exec must be reported on the lease", 1, reportedLost)
    }

    private suspend fun TestScope.openAgent(
        stack: RepoStack,
        matrix: MachineChatTranscriptService,
        terminal: JsonObject,
    ): AgentViewModel {
        if (stack.core.terminals.isEmpty()) {
            stack.core.terminals += terminal
            stack.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
            stack.addMachine()
            runCurrent()
        }
        val vm = AgentViewModel(
            stack.terminals,
            stack.agents,
            stack.machines,
            DefaultSettingsRepository(InMemorySettingsStore()),
            "m1",
            "t1",
            FakePins(),
            chat = matrix,
            chatWork = main.dispatcher,
        )
        runCurrent()
        return vm
    }
}
