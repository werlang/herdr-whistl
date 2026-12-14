package io.github.werlang.whistl.ui.agent

import androidx.compose.ui.text.input.TextFieldValue
import io.github.werlang.whistl.data.DefaultSendModes
import io.github.werlang.whistl.data.DefaultSettingsRepository
import io.github.werlang.whistl.data.InMemorySendModesStore
import io.github.werlang.whistl.data.SendMode
import io.github.werlang.whistl.data.SendModes
import io.github.werlang.whistl.support.FakePins
import io.github.werlang.whistl.support.InMemorySettingsStore
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.dataOf
import io.github.werlang.whistl.support.eventLine
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Per-terminal send mode (`steer` / `queue`) behaviour in [AgentViewModel] and [DefaultSendModes] (SPEC §2.5).
 *
 * Verifies the desktop mod's rules: each terminal defaults to `steer` and persists its own toggle, `working` + `queue`
 * holds messages in FIFO order without calling `terminal.send` until the agent becomes `idle` or `done`, and `working`
 * + `steer` sends immediately.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentSendModeViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val log = RecordingLog()

    private fun RepoStack.sentTexts(): List<String> = core.requests
        .filter { it.getValue("method").jsonPrimitive.content == "terminal.send" }
        .map { it.getValue("params").jsonObject.getValue("text").jsonPrimitive.content }

    private suspend fun TestScope.openAgent(
        address: String = "t1",
        status: String? = "working",
        sendModes: SendModes = DefaultSendModes(),
        extraTerminals: List<JsonObject> = emptyList(),
    ): Pair<RepoStack, AgentViewModel> {
        val h = RepoStack(this)
        val primary = terminalJson(address, state = "live", status = status)
        val all = listOf(primary) + extraTerminals
        h.core.terminals += all
        all.forEach { term ->
            h.core.screens[term.getValue("address").jsonPrimitive.content] = ""
        }
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, all)) }
        h.addMachine()
        runCurrent()
        val vm = AgentViewModel(
            terminals = h.terminals,
            agents = h.agents,
            machines = h.machines,
            settings = DefaultSettingsRepository(InMemorySettingsStore()),
            machineId = "m1",
            address = address,
            pins = FakePins(),
            sendModes = sendModes,
        )
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        return h to vm
    }

    /** Unseen terminals default to Steer, and toggling persists per terminal without affecting sibling terminals. */
    @Test
    fun sendModeDefaultsToSteerAndPersistsPerTerminal() = runTest {
        val store = InMemorySendModesStore()
        val modes = DefaultSendModes(store)
        val (h, vm1) = openAgent(
            address = "t1",
            status = "working",
            sendModes = modes,
            extraTerminals = listOf(terminalJson("t2", state = "live", status = "working")),
        )

        assertEquals(SendMode.Steer, vm1.state.value.sendMode)
        vm1.onOpenMenu()
        assertTrue(vm1.state.value.menuOpen)

        vm1.onToggleSendMode()
        runCurrent()
        assertEquals(SendMode.Queue, vm1.state.value.sendMode)
        assertFalse("toggling send mode closes the menu", vm1.state.value.menuOpen)
        assertEquals(SendMode.Queue, store.read()[SendModes.key("m1", "t1")])

        // Re-opening on a fresh DefaultSendModes backed by the same store restores Queue for t1 and Steer for t2.
        val reloaded = DefaultSendModes(store)
        val vm1Reloaded = AgentViewModel(
            terminals = h.terminals,
            agents = h.agents,
            machines = h.machines,
            settings = DefaultSettingsRepository(InMemorySettingsStore()),
            machineId = "m1",
            address = "t1",
            pins = FakePins(),
            sendModes = reloaded,
        )
        val vm2 = AgentViewModel(
            terminals = h.terminals,
            agents = h.agents,
            machines = h.machines,
            settings = DefaultSettingsRepository(InMemorySettingsStore()),
            machineId = "m1",
            address = "t2",
            pins = FakePins(),
            sendModes = reloaded,
        )
        runCurrent()
        assertEquals(SendMode.Queue, vm1Reloaded.state.value.sendMode)
        assertEquals(SendMode.Steer, vm2.state.value.sendMode)
    }

    /** While working in Steer mode, Send dispatches immediately via `terminal.send`. */
    @Test
    fun workingInSteerModeSendsImmediately() = runTest {
        val (h, vm) = openAgent(status = "working")
        assertEquals(SendMode.Steer, vm.state.value.sendMode)

        vm.onInputChange(TextFieldValue("change direction now"))
        vm.onSend()
        runCurrent()

        assertEquals(listOf("change direction now"), h.sentTexts())
        assertEquals("", vm.state.value.input.text)
        assertEquals(0, vm.state.value.queuedCount)
    }

    /** While working in Queue mode, Send holds messages and drains them in FIFO order once the agent becomes idle. */
    @Test
    fun workingInQueueModeHoldsAndDrainsInOrderOnIdle() = runTest {
        val (h, vm) = openAgent(status = "working")
        vm.onToggleSendMode()
        runCurrent()
        assertEquals(SendMode.Queue, vm.state.value.sendMode)

        vm.onInputChange(TextFieldValue("first"))
        vm.onSend()
        runCurrent()
        vm.onInputChange(TextFieldValue("second"))
        vm.onSend()
        runCurrent()
        vm.onInputChange(TextFieldValue("third"))
        vm.onSend()
        runCurrent()

        assertTrue("working + queue must not send immediately", h.sentTexts().isEmpty())
        assertEquals("", vm.state.value.input.text)
        assertEquals(3, vm.state.value.queuedCount)
        assertEquals(AgentNotice.Queued, vm.state.value.notice)

        h.pushEvent(eventLine("status", "t1", seq = 2, data = dataOf("status" to JsonPrimitive("idle"))))
        runCurrent()

        assertEquals(listOf("first", "second", "third"), h.sentTexts())
        assertEquals(0, vm.state.value.queuedCount)
    }

    /** Transitioning from working to done also drains queued messages in order (matching the mod's `["idle", "done"]`). */
    @Test
    fun workingInQueueModeDrainsWhenAgentBecomesDone() = runTest {
        val (h, vm) = openAgent(status = "working")
        vm.onToggleSendMode()
        runCurrent()

        vm.onInputChange(TextFieldValue("follow up 1"))
        vm.onSend()
        vm.onInputChange(TextFieldValue("follow up 2"))
        vm.onSend()
        runCurrent()
        assertTrue(h.sentTexts().isEmpty())

        h.pushEvent(eventLine("status", "t1", seq = 2, data = dataOf("status" to JsonPrimitive("done"))))
        runCurrent()

        assertEquals(listOf("follow up 1", "follow up 2"), h.sentTexts())
        assertEquals(0, vm.state.value.queuedCount)
    }

    /** In Queue mode, a message sent while the agent is already idle or blocked goes out immediately. */
    @Test
    fun idleOrBlockedInQueueModeStillSendsImmediately() = runTest {
        val (h, vm) = openAgent(status = "idle")
        vm.onToggleSendMode()
        runCurrent()

        vm.onInputChange(TextFieldValue("ready now"))
        vm.onSend()
        runCurrent()

        assertEquals(listOf("ready now"), h.sentTexts())
        assertEquals(0, vm.state.value.queuedCount)
    }
}
