package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.DefaultSettingsRepository
import io.github.werlang.whistl.data.MachineAgent
import io.github.werlang.whistl.data.TerminalAction
import io.github.werlang.whistl.data.TerminalHandle
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.data.TerminalRepository
import io.github.werlang.whistl.data.TerminalScreen
import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.domain.CellRun
import io.github.werlang.whistl.domain.Machine
import io.github.werlang.whistl.domain.MouseTrackingMode
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.FakePins
import io.github.werlang.whistl.support.InMemorySettingsStore
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.ScriptedMachines
import io.github.werlang.whistl.support.StaticAgents
import io.github.werlang.whistl.support.testHello
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Verifies [AgentViewModel.onTerminalClick] by asserting on the actual bytes written to [TerminalHandle.write].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentViewModelMouseTest {

    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val log = RecordingLog()

    private class RecordingHandle(frame: TerminalFrame, reach: TerminalReach = TerminalReach.Connected) : TerminalHandle {
        val writes = mutableListOf<ByteArray>()
        private val output = MutableStateFlow(TerminalScreen(frame, reach))
        override val screen: StateFlow<TerminalScreen> = output.asStateFlow()

        override suspend fun send(text: String, force: Boolean): TerminalAction = TerminalAction.Done
        override suspend fun keys(names: List<String>): TerminalAction = TerminalAction.Done
        override suspend fun write(bytes: ByteArray): TerminalAction {
            writes += bytes.copyOf()
            return TerminalAction.Done
        }
        override suspend fun interrupt(): TerminalAction = TerminalAction.Done
        override suspend fun stopAndRemove(): TerminalAction = TerminalAction.Done
        override fun resize(cols: Int, rows: Int) = Unit
        override fun close() = Unit
    }

    private fun TestScope.openWithFrame(
        frame: TerminalFrame,
        connected: Boolean = true,
    ): Pair<AgentViewModel, RecordingHandle> {
        val handle = RecordingHandle(frame, if (connected) TerminalReach.Connected else TerminalReach.Offline)
        val repo = object : TerminalRepository {
            override suspend fun open(machineId: String, address: String): TerminalHandle = handle
        }
        val machine = Machine(id = "m1", name = "box", host = "box.local", port = 22, user = "dev")
        val machines = ScriptedMachines().apply {
            put(machine, if (connected) ConnectionState.Connected(testHello()) else ConnectionState.Offline)
        }
        val terminal = Terminal(
            address = "t1",
            name = "claude",
            argv = listOf("claude"),
            cwd = "/home/dev",
            labels = emptyMap(),
            state = TerminalState.Live,
            status = null,
            turn = 0L,
            exitCode = null,
            createdMs = null,
            finishedMs = null,
            title = null,
            pid = null,
            signal = null,
            reason = null,
            keep = false,
        )
        val agents = StaticAgents(
            listOf(MachineAgent(machineId = "m1", agent = Agent(terminal = terminal), space = null)),
        )
        val vm = AgentViewModel(
            terminals = repo,
            agents = agents,
            machines = machines,
            settings = DefaultSettingsRepository(InMemorySettingsStore()),
            machineId = "m1",
            address = "t1",
            pins = FakePins(),
        )
        backgroundScope.launch { vm.state.collect() }
        runCurrent()
        return vm to handle
    }

    private fun frame(mode: MouseTrackingMode, sgr: Boolean): TerminalFrame = TerminalFrame(
        lines = List(10) { listOf(CellRun("line $it", col = 0, cells = 6)) },
        screenStart = 0,
        cursorLine = 0,
        cols = 80,
        rows = 10,
        mouseTrackingMode = mode,
        sgrMouseModeEnabled = sgr,
    )

    @Test
    fun mouseTrackingNoneWritesZeroBytes() = runTest {
        val (vm, handle) = openWithFrame(frame(MouseTrackingMode.None, sgr = true))
        vm.onTerminalClick(5, 3)
        runCurrent()
        assertTrue("Expected no bytes written when mouseTrackingMode is None", handle.writes.isEmpty())
    }

    @Test
    fun clickWithSgrWritesExactSgrSequence() = runTest {
        val (vm, handle) = openWithFrame(frame(MouseTrackingMode.Click, sgr = true))
        vm.onTerminalClick(5, 3)
        runCurrent()
        assertEquals(1, handle.writes.size)
        assertEquals("\u001b[<0;5;3M\u001b[<0;5;3m", String(handle.writes.single(), Charsets.US_ASCII))
    }

    @Test
    fun clickWithoutSgrWritesClassicCsiMBytes() = runTest {
        val (vm, handle) = openWithFrame(frame(MouseTrackingMode.Click, sgr = false))
        vm.onTerminalClick(5, 3)
        runCurrent()
        assertEquals(1, handle.writes.size)
        assertArrayEquals(
            byteArrayOf(
                0x1B, '['.code.toByte(), 'M'.code.toByte(), 32, (32 + 5).toByte(), (32 + 3).toByte(),
                0x1B, '['.code.toByte(), 'M'.code.toByte(), 35, (32 + 5).toByte(), (32 + 3).toByte(),
            ),
            handle.writes.single(),
        )
    }

    @Test
    fun offlineTerminalWritesZeroBytes() = runTest {
        val (vm, handle) = openWithFrame(frame(MouseTrackingMode.Click, sgr = true), connected = false)
        vm.onTerminalClick(5, 3)
        runCurrent()
        assertTrue("Expected no bytes written while offline", handle.writes.isEmpty())
    }

    @Test
    fun clickInChatModeWritesZeroBytes() = runTest {
        val (vm, handle) = openWithFrame(frame(MouseTrackingMode.Click, sgr = true))
        vm.onMode(AgentViewMode.Chat)
        runCurrent()
        vm.onTerminalClick(5, 3)
        runCurrent()
        assertTrue("Expected no bytes written while in Chat mode", handle.writes.isEmpty())
    }

    @Test
    fun clickOutsideFrameGridWritesZeroBytes() = runTest {
        val (vm, handle) = openWithFrame(frame(MouseTrackingMode.Click, sgr = true))
        vm.onTerminalClick(81, 3)
        vm.onTerminalClick(5, 11)
        vm.onTerminalClick(0, 1)
        runCurrent()
        assertTrue("Expected no bytes written for out-of-grid coordinates", handle.writes.isEmpty())
    }
}
