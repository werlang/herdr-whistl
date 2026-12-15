package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Agent pins read and write the shared herdr.pinned label, toggled through the core and migrated from the local store. */
@OptIn(ExperimentalCoroutinesApi::class)
class PinnedAgentsTest {

    private fun terminal(address: String, labels: Map<String, String> = emptyMap(), state: TerminalState = TerminalState.Live) =
        Terminal(
            address = address,
            name = address,
            argv = listOf("sh"),
            cwd = null,
            labels = labels,
            state = state,
            status = null,
            turn = 0,
            exitCode = null,
            createdMs = null,
            finishedMs = null,
            title = null,
            pid = null,
            signal = null,
            reason = null,
            keep = false,
        )

    /** Any non-empty herdr.pinned value means pinned; empty or absent means unpinned. */
    @Test
    fun isPinnedReadsTheHerdrPinnedLabel() {
        assertTrue(Agent(terminal("t1", mapOf(Agent.HERDR_PINNED_LABEL to "1"))).isPinned)
        assertTrue(Agent(terminal("t2", mapOf(Agent.HERDR_PINNED_LABEL to "true"))).isPinned)
        assertFalse(Agent(terminal("t3", mapOf(Agent.HERDR_PINNED_LABEL to ""))).isPinned)
        assertFalse(Agent(terminal("t4")).isPinned)
    }

    /** The pinned set is derived reactively from agents.agents, and toggle sends the opposite SetPinned action. */
    @Test
    fun pinnedIsDerivedFromLabelsAndToggleSendsTheOppositeState() = runTest {
        val fake = FakeAgents()
        fake.agentsFlow.value = listOf(MachineAgent("m1", Agent(terminal("t1")), null))
        val pins = CorePinnedAgents(backgroundScope, fake, MemoryPinnedStore())
        runCurrent()
        assertTrue(pins.pinned.value.isEmpty())

        pins.toggle(PinnedAgents.key("m1", "t1"))
        runCurrent()

        assertEquals(
            listOf(Triple("m1", "t1", AgentAction.SetPinned(true))),
            fake.actions,
        )
        assertEquals(setOf("m1/t1"), pins.pinned.value)

        pins.toggle(PinnedAgents.key("m1", "t1"))
        runCurrent()

        assertEquals(AgentAction.SetPinned(false), fake.actions.last().third)
        assertTrue(pins.pinned.value.isEmpty())
    }

    /** Through the real repositories, toggle writes terminal.label herdr.pinned and updates the reactive pinned set. */
    @Test
    fun toggleThroughTheRealRepositoryWritesTheHerdrPinnedLabel() = runTest {
        val h = RepoStack(this)
        val liveTerminal = terminalJson("t1")
        h.core.terminals += liveTerminal
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(liveTerminal))) }
        val machineId = h.addMachine()
        runCurrent()
        val pins = CorePinnedAgents(backgroundScope, h.agents, MemoryPinnedStore())
        runCurrent()
        val key = PinnedAgents.key(machineId, "t1")
        assertFalse(key in pins.pinned.value)

        pins.toggle(key)
        runCurrent()

        val pinnedRequest = h.core.requests.last { it["method"]?.jsonPrimitive?.content == "terminal.label" }
        assertEquals(
            "1",
            pinnedRequest["params"]?.jsonObject?.get("labels")?.jsonObject?.get("herdr.pinned")?.jsonPrimitive?.content,
        )
        assertTrue(key in pins.pinned.value)

        pins.toggle(key)
        runCurrent()

        val unpinnedRequest = h.core.requests.last { it["method"]?.jsonPrimitive?.content == "terminal.label" }
        assertEquals(
            "",
            unpinnedRequest["params"]?.jsonObject?.get("labels")?.jsonObject?.get("herdr.pinned")?.jsonPrimitive?.content,
        )
        assertFalse(key in pins.pinned.value)
    }

    /** Legacy local pins migrate once when matching live terminals appear, are written to the core, then cleared. */
    @Test
    fun legacyLocalPinsMigrateToTheCoreLabelAndRetireTheStore() = runTest {
        val store = MemoryPinnedStore(setOf("m1/t1"))
        val fake = FakeAgents()
        val pins = CorePinnedAgents(backgroundScope, fake, store)
        runCurrent()

        fake.agentsFlow.value = listOf(
            MachineAgent("m1", Agent(terminal("t1")), null),
            MachineAgent("m1", Agent(terminal("t2")), null),
        )
        runCurrent()

        assertEquals(listOf(Triple("m1", "t1", AgentAction.SetPinned(true))), fake.actions)
        assertTrue("the migrated key is cleared from the local store", store.keys.isEmpty())
        assertEquals(setOf("m1/t1"), pins.pinned.value)

        // A later emission for the already migrated terminal does not send again.
        fake.agentsFlow.value = fake.agentsFlow.value + MachineAgent("m1", Agent(terminal("t3")), null)
        runCurrent()
        assertEquals(1, fake.actions.size)
    }

    /** A finished legacy terminal is not migrated until it is live. */
    @Test
    fun legacyMigrationWaitsForALiveTerminal() = runTest {
        val store = MemoryPinnedStore(setOf("m1/t1"))
        val fake = FakeAgents()
        val pins = CorePinnedAgents(backgroundScope, fake, store)
        runCurrent()

        fake.agentsFlow.value = listOf(
            MachineAgent("m1", Agent(terminal("t1", state = TerminalState.Finished)), null),
        )
        runCurrent()
        assertTrue(fake.actions.isEmpty())
        assertEquals(setOf("m1/t1"), store.keys)

        fake.agentsFlow.value = listOf(
            MachineAgent("m1", Agent(terminal("t1")), null),
        )
        runCurrent()
        assertEquals(listOf(Triple("m1", "t1", AgentAction.SetPinned(true))), fake.actions)
        assertTrue(store.keys.isEmpty())
    }

    private class MemoryPinnedStore(initial: Set<String> = emptySet()) : PinnedAgentsStore {
        var keys: Set<String> = initial

        override fun read(): Set<String> = keys

        override fun write(keys: Set<String>) {
            this.keys = keys
        }
    }

    private class FakeAgents : AgentsRepository {
        val agentsFlow = MutableStateFlow<List<MachineAgent>>(emptyList())
        override val agents: StateFlow<List<MachineAgent>> = agentsFlow
        override val blockedCount: StateFlow<Int> = MutableStateFlow(0)

        val actions = mutableListOf<Triple<String, String, AgentAction>>()

        override suspend fun start(
            machineId: String,
            spaceId: String,
            choice: StartChoice,
            tabId: String?,
        ): StartResult = StartResult.Offline

        override suspend fun act(machineId: String, address: String, action: AgentAction): ActionResult {
            actions += Triple(machineId, address, action)
            if (action is AgentAction.SetPinned) {
                agentsFlow.value = agentsFlow.value.map { item ->
                    if (item.machineId == machineId && item.agent.terminal.address == address) {
                        item.copy(
                            agent = Agent(
                                item.agent.terminal.copy(
                                    labels = item.agent.terminal.labels +
                                        (Agent.HERDR_PINNED_LABEL to if (action.pinned) "1" else ""),
                                ),
                            ),
                        )
                    } else {
                        item
                    }
                }
            }
            return ActionResult.Done
        }
    }
}
