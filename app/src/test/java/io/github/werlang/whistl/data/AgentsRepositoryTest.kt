package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.FakeLinePipe
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.FakeMachineConnector
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.requestIdOf
import io.github.werlang.whistl.support.dataOf
import io.github.werlang.whistl.support.eventLine
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.foregroundJson
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.desktopDocJson
import io.github.werlang.whistl.support.desktopSpaceJson
import io.github.werlang.whistl.support.spaceJson
import io.github.werlang.whistl.support.withId
import io.github.werlang.whistl.support.spacesDocJson
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * [DefaultAgentsRepository] on virtual time (round p3r2). Each event test pushes one notification and asserts the agent
 * list after it. Tests named *Assumed* use a shape that no recording covers; the shape is stated in the test (see
 * `docs/event-shapes.md`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentsRepositoryTest {
    /** Reaches the warning for a failed events subscription; the recording sink replaces the Android logger (phase 7 r6). */
    @get:Rule
    val log = RecordingLog()


    /** A stack with one connected machine seeded with [terminals]. */
    private suspend fun TestScope.connected(terminals: List<JsonObject> = emptyList()): Pair<RepoStack, String> {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, terminals)) }
        val id = h.addMachine()
        runCurrent()
        return h to id
    }

    private fun RepoStack.addresses(): List<String> = agents.agents.value.map { it.agent.terminal.address }

    private fun RepoStack.only() = agents.agents.value.single().agent.terminal

    /** observed: `created` adds the full terminal object under its address. */
    @Test
    fun observedCreatedAddsTheFullTerminal() = runTest {
        val (h, _) = connected()

        h.pushEvent(
            eventLine(
                "created", "t-new", 2,
                terminalJson("t-new", labels = mapOf("whistl.space" to "sp_a"), cwd = "/tmp", title = "fresh"),
            ),
        )
        runCurrent()

        val terminal = h.only()
        assertEquals("t-new", terminal.address)
        assertEquals(TerminalState.Live, terminal.state)
        assertNull(terminal.status)
        assertEquals("sp_a", terminal.labels["whistl.space"])
        assertEquals("/tmp", terminal.cwd)
    }

    /** observed: `labels` replaces the whole label map. */
    @Test
    fun observedLabelsReplacesTheLabelMap() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", labels = mapOf("whistl.space" to "sp_a"))))

        h.pushEvent(eventLine("labels", "t1", 2, dataOf("labels" to JsonObject(mapOf("whistl.space" to JsonPrimitive("sp_b"), "whistl.capture" to JsonPrimitive("1"))))))
        runCurrent()

        assertEquals(mapOf("whistl.space" to "sp_b", "whistl.capture" to "1"), h.only().labels)
    }

    /** observed: `keep` changes the keep flag. */
    @Test
    fun observedKeepChangesTheKeepFlag() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", keep = false)))

        h.pushEvent(eventLine("keep", "t1", 2, dataOf("keep" to JsonPrimitive(true))))
        runCurrent()

        assertTrue(h.only().keep)
    }

    /** observed: `title` changes the title. */
    @Test
    fun observedTitleChangesTheTitle() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))

        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("whistl-title"))))
        runCurrent()

        assertEquals("whistl-title", h.only().title)
    }

    /** observed: a `foreground` event adds the process metadata, and the terminal still lists normally. */
    @Test
    fun observedForegroundAddsTheProcessMetadata() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", status = "working")))

        h.pushEvent(
            eventLine(
                "foreground", "t1", 2,
                foregroundJson(pid = 16854, name = "bash", argv = listOf("bash"), cwd = "/private/tmp"),
            ),
        )
        runCurrent()

        val foreground = h.only().foreground
        assertEquals(16854L, foreground?.pid)
        assertEquals("bash", foreground?.name)
        assertEquals("/private/tmp", foreground?.cwd)
        assertEquals(AgentStatus.Working, h.only().status)
    }

    /** A partial `foreground` event keeps the fields it does not mention; an explicit null clears one. */
    @Test
    fun observedForegroundPartialKeepsOmittedFieldsAndClearsExplicitNull() = runTest {
        val (h, _) = connected(
            listOf(
                terminalJson(
                    "t1",
                    status = "working",
                    foreground = foregroundJson(pid = 100, name = "claude", cwd = "/work"),
                ),
            ),
        )

        h.pushEvent(
            eventLine(
                "foreground", "t1", 2,
                dataOf("name" to JsonPrimitive("claude-code")),
            ),
        )
        runCurrent()
        assertEquals(100L, h.only().foreground?.pid)
        assertEquals("claude-code", h.only().foreground?.name)
        assertEquals("/work", h.only().foreground?.cwd)

        h.pushEvent(
            eventLine(
                "foreground", "t1", 3,
                JsonObject(mapOf("pid" to JsonNull, "name" to JsonPrimitive("claude"))),
            ),
        )
        runCurrent()
        assertNull(h.only().foreground?.pid)
        assertEquals("claude", h.only().foreground?.name)
    }

    /** A restart keeps the same terminal address and clears the stale foreground PID. */
    @Test
    fun observedRestartClearsTheStaleForeground() = runTest {
        val (h, _) = connected(
            listOf(
                terminalJson(
                    "t1",
                    status = "working",
                    foreground = foregroundJson(pid = 222, name = "claude", cwd = "/work"),
                ),
            ),
        )

        h.pushEvent(eventLine("restarted", "t1", 2, JsonObject(emptyMap())))
        runCurrent()

        assertEquals(TerminalState.Live, h.only().state)
        assertNull(h.only().foreground)
    }

    /** observed: `finished` sets the state, exit code, finish time, reason and signal, and keeps the agent listed. */
    @Test
    fun observedFinishedSetsStateAndExitAndKeepsTheAgentListed() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))

        h.pushEvent(
            eventLine(
                "finished", "t1", 2,
                dataOf(
                    "exit_code" to JsonNull,
                    "finished_ms" to JsonPrimitive(1794114200934L),
                    "reason" to JsonPrimitive("killed"),
                    "signal" to JsonPrimitive(1),
                ),
            ),
        )
        runCurrent()

        val terminal = h.only()
        assertEquals(TerminalState.Finished, terminal.state)
        assertNull(terminal.exitCode)
        assertEquals(1794114200934L, terminal.finishedMs)
        assertEquals("killed", terminal.reason)
        assertEquals(1, terminal.signal)
    }

    /** observed: `removed` removes the agent from the list. */
    @Test
    fun observedRemovedRemovesTheAgent() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1"), terminalJson("t2")))

        h.pushEvent(eventLine("removed", "t1", 2, JsonObject(emptyMap())))
        runCurrent()

        assertEquals(listOf("t2"), h.addresses())
    }

    /**
     * assumed shape `{"status": "blocked", "status_ms": …}`: `status` changes the status, and [blockedCount] follows it
     * (the Agents badge).
     */
    @Test
    fun assumedStatusChangesStatusAndFollowsBlockedCount() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", status = "working")))
        assertEquals(0, h.agents.blockedCount.value)

        h.pushEvent(eventLine("status", "t1", 2, dataOf("status" to JsonPrimitive("blocked"), "status_ms" to JsonPrimitive(1L))))
        runCurrent()
        assertEquals(AgentStatus.Blocked, h.only().status)
        assertEquals(1, h.agents.blockedCount.value)

        h.pushEvent(eventLine("status", "t1", 3, dataOf("status" to JsonPrimitive("idle"))))
        runCurrent()
        assertEquals(AgentStatus.Idle, h.only().status)
        assertEquals(0, h.agents.blockedCount.value)
    }

    /** assumed shape `{"turn": 3}`: `turn` changes the turn counter. */
    @Test
    fun assumedTurnChangesTheTurnCounter() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))

        h.pushEvent(eventLine("turn", "t1", 2, dataOf("turn" to JsonPrimitive(3))))
        runCurrent()

        assertEquals(3L, h.only().turn)
    }

    /** assumed shape `{"cols": 120, "rows": 40}`: `size` changes nothing the app models. */
    @Test
    fun assumedSizeChangesNothing() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))
        val before = h.agents.agents.value

        h.pushEvent(eventLine("size", "t1", 2, dataOf("cols" to JsonPrimitive(120), "rows" to JsonPrimitive(40))))
        runCurrent()

        assertEquals(before, h.agents.agents.value)
    }

    /** assumed shape `{}`: `lost` finishes the terminal with reason `lost` (the documented choice) and keeps it listed. */
    @Test
    fun assumedLostFinishesTheTerminalWithReasonLost() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))

        h.pushEvent(eventLine("lost", "t1", 2, JsonObject(emptyMap())))
        runCurrent()

        assertEquals(TerminalState.Finished, h.only().state)
        assertEquals("lost", h.only().reason)
    }

    /** assumed shape `{}`: `restarted` brings a finished terminal back to live and clears its exit. */
    @Test
    fun assumedRestartedRevivesAFinishedTerminal() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", state = "finished")))

        h.pushEvent(eventLine("restarted", "t1", 2, JsonObject(emptyMap())))
        runCurrent()

        val terminal = h.only()
        assertEquals(TerminalState.Live, terminal.state)
        assertNull(terminal.exitCode)
        assertNull(terminal.finishedMs)
    }

    /**
     * assumed shape `{"name": "whistl", "version": 2}` with no terminal: a `doc` event for `whistl` announces the change
     * to the spaces repository, and the agent list does not change.
     */
    @Test
    fun assumedDocAnnouncesTheDocumentChangeAndChangesNoAgent() = runTest {
        val (h, id) = connected(listOf(terminalJson("t1")))
        val before = h.agents.agents.value
        val announced = mutableListOf<String>()
        backgroundScope.launch { h.docChanges.changes.collect { announced += it } }
        runCurrent()

        h.pushEvent(eventLine("doc", null, 2, dataOf("name" to JsonPrimitive("whistl"), "version" to JsonPrimitive(2))))
        runCurrent()

        assertEquals(listOf(id), announced)
        assertEquals(before, h.agents.agents.value)
    }

    /** The recorded heartbeat is a top-level notification (`event_heartbeat.json`) and changes no state. */
    @Test
    fun aRecordedHeartbeatChangesNoState() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))
        val before = h.agents.agents.value

        h.pushEvent("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":2}}""")
        runCurrent()

        assertEquals(before, h.agents.agents.value)
    }

    /**
     * assumed shape `{"terminals": [...]}`: a `missed` event replaces the machine's agents with the snapshot it carries.
     */
    @Test
    fun assumedMissedReplacesTheMachinesAgentsWithTheSnapshot() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1"), terminalJson("t2")))

        h.pushEvent(
            eventLine(
                "missed", null, 2,
                dataOf("terminals" to JsonArray(listOf(terminalJson("t3", status = "done")))),
            ),
        )
        runCurrent()

        assertEquals(listOf("t3"), h.addresses())
        assertEquals(AgentStatus.Done, h.only().status)
    }

    /** An event type this client does not know is ignored and does not crash. */
    @Test
    fun unknownEventTypeIsIgnored() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))
        val before = h.agents.agents.value

        h.pushEvent(eventLine("from_a_newer_hc", "t1", 2, JsonObject(emptyMap())))
        runCurrent()

        assertEquals(before, h.agents.agents.value)
    }

    /** An event for an address that is not in the list changes nothing and does not crash. */
    @Test
    fun eventForAnUnknownAddressDoesNotCrash() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))
        val before = h.agents.agents.value

        h.pushEvent(eventLine("status", "t-missing", 2, dataOf("status" to JsonPrimitive("blocked"))))
        h.pushEvent(eventLine("finished", "t-missing", 3, dataOf("reason" to JsonPrimitive("exited"))))
        runCurrent()

        assertEquals(before, h.agents.agents.value)
    }

    /** The events channel is opened once per session: at most one is open at any step, through a reconnect. */
    @Test
    fun atMostOneEventsSubscriptionIsOpenAtEveryStep() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))
        fun open() = h.connector.eventsPipes.count { !it.isClosed }

        assertEquals(1, h.connector.eventsPipes.size)
        assertEquals(1, open())

        h.connector.lastSession!!.kill()
        runCurrent()
        assertEquals("old session's channel closed before the retry", 0, open())

        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2, h.connector.eventsPipes.size)
        assertEquals(1, open())
    }

    /** A reconnect seeds the machine's agents again from the new snapshot. */
    @Test
    fun reconnectReseedsTheAgentsFromTheNewSnapshot() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1")))
        assertEquals(listOf("t1"), h.addresses())

        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(5, listOf(terminalJson("t9")))) }
        h.connector.lastSession!!.kill()
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(listOf("t9"), h.addresses())
    }

    /** A heartbeat every 15 s keeps the session alive for 60 s: the watchdog never reports a loss. */
    @Test
    fun heartbeatsKeepTheSessionAliveBeyondFortySeconds() = runTest {
        val (h, id) = connected(listOf(terminalJson("t1")))

        repeat(4) { step ->
            advanceTimeBy(15_000L)
            h.pushEvent("""{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":${10L + step}}}""")
            runCurrent()
        }

        assertEquals(0, h.connector.lastSession!!.reportedLosses)
        assertTrue(h.machines.observe(id).value is ConnectionState.Connected)
        assertEquals(listOf("t1"), h.addresses())
    }

    /**
     * 39 s of silence after the last line is not a loss; 40 s of silence reports the loss through the session, the
     * machine goes offline, and its agents leave the list.
     */
    @Test
    fun fortySecondsOfSilenceReportsTheLossAndRemovesTheAgents() = runTest {
        val (h, id) = connected(listOf(terminalJson("t1")))

        advanceTimeBy(39_000L)
        runCurrent()
        assertEquals(0, h.connector.lastSession!!.reportedLosses)

        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(h.connector.lastSession!!.reportedLosses >= 1)
        assertEquals(ConnectionState.Offline, h.machines.observe(id).value)
        assertTrue(h.agents.agents.value.isEmpty())
    }

    /**
     * P7R8 item 3: an event that fails keeps the agents while the machine is connected, and a retry is pending. When the machine
     * then goes offline, its agents leave the list and the pending retry never runs.
     */
    @Test
    fun aMachineThatGoesOfflineAfterAFailedEventLosesItsAgentsAndNoRetryRuns() = runTest {
        val h = RepoStack(this, docChanges = FailingDocumentChanges())
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminalJson("t1")))) }
        h.addMachine()
        runCurrent()
        assertEquals(listOf("t1"), h.addresses())

        h.pushEvent(docEvent())
        runCurrent()
        assertEquals("the agents stay while the machine is still connected", listOf("t1"), h.addresses())

        // The machine retries on its own after a network loss; every retry fails, so it stays offline for the whole test.
        repeat(20) { h.connector.script(FakeMachineConnector.Attempt.Unreachable) }
        h.connector.lastSession!!.kill()
        runCurrent()
        val subscriptions = h.connector.eventsPipes.size
        advanceTimeBy(60_000L)
        runCurrent()

        assertTrue("an offline machine's agents are gone: ${h.addresses()}", h.addresses().isEmpty())
        assertEquals("no retry ran while the machine was offline", subscriptions, h.connector.eventsPipes.size)
    }

    /**
     * P7R8 item 4: an event that fails right after every snapshot backs off, with delays of 1 s, 2 s and 4 s, instead of
     * re-subscribing each second. The retry count resets only after a subscription has stayed up for a while.
     */
    @Test
    fun aPoisonEventAfterEverySnapshotBacksOffInsteadOfRetryingEachSecond() = runTest {
        val h = RepoStack(this, docChanges = FailingDocumentChanges())
        h.connector.eventsPipeFactory = {
            FakeLinePipe { line ->
                push(withId(eventsSnapshot(1, listOf(terminalJson("t1"))), requestIdOf(line)))
                push(docEvent())
            }
        }
        h.addMachine()
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()

        // Subscriptions at 0 s, 1 s, 3 s and 7 s. Re-subscribing each second would open 11 by 10 s.
        assertEquals(4, h.connector.eventsPipes.size)
        assertEquals(listOf("t1"), h.addresses())
    }

    /** A document-change hub whose announcement fails, as an unexpected error in the event handling does. */
    private class FailingDocumentChanges : DocumentChanges() {
        override fun notifyChanged(machineId: String) {
            error("announcing the document change failed")
        }
    }

    /** A document-change hub that records every announcement and still delivers it, as the real one does. */
    private class RecordingDocumentChanges : DocumentChanges() {
        val announced = mutableListOf<String>()

        override fun notifyChanged(machineId: String) {
            announced += machineId
            super.notifyChanged(machineId)
        }
    }

    /** A `doc` event on the events channel: the `whistl` document changed. */
    private fun docEvent(): String = eventLine("doc", null, 2, dataOf("name" to JsonPrimitive("whistl"), "version" to JsonPrimitive(2)))

    /** Each agent carries its machine and its matched space: label, then cwd, then "No space". */
    @Test
    fun agentsCarryTheirMatchedSpace() = runTest {
        val h = RepoStack(this)
        h.core.value = spacesDocJson(
            listOf(
                spaceJson("sp_a", "web", "/home/u/web"),
                spaceJson("sp_b", "api", "/home/u/api/"),
            ),
        )
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    1,
                    listOf(
                        terminalJson("t-label", labels = mapOf("whistl.space" to "sp_b"), cwd = "/home/u/web"),
                        terminalJson("t-cwd", cwd = "/home/u/api"),
                        terminalJson("t-none", cwd = "/tmp"),
                    ),
                ),
            )
        }
        h.addMachine()
        runCurrent()

        val matched = h.agents.agents.value.associate { it.agent.terminal.address to it.spaceId }
        assertEquals(mapOf("t-label" to "sp_b", "t-cwd" to "sp_b", "t-none" to null), matched)
    }

    /**
     * Sub-agents inherit the doc space of their parent/ancestor on the same machine; unknown parents and cycles resolve to
     * no space without hanging.
     */
    @Test
    fun subAgentsInheritTheirAncestorsSpaceAndCyclesResolveToNoSpace() = runTest {
        val h = RepoStack(this)
        h.core.desktop = desktopDocJson(listOf(desktopSpaceJson("sp_a", "web", "/home/u/web")))
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    1,
                    listOf(
                        terminalJson("t-parent", labels = mapOf("herdr.space" to "sp_a")),
                        terminalJson("t-child", labels = emptyMap(), parent = "t-parent"),
                        terminalJson("t-grandchild", labels = emptyMap(), parent = "t-child"),
                        terminalJson("t-orphan", labels = emptyMap(), parent = "t-missing"),
                        terminalJson("t-cycle-a", labels = emptyMap(), parent = "t-cycle-b"),
                        terminalJson("t-cycle-b", labels = emptyMap(), parent = "t-cycle-a"),
                    ),
                ),
            )
        }
        h.addMachine()
        runCurrent()

        val matched = h.agents.agents.value.associate { it.agent.terminal.address to it.space?.id }
        assertEquals(
            mapOf(
                "t-parent" to "sp_a",
                "t-child" to "sp_a",
                "t-grandchild" to "sp_a",
                "t-orphan" to null,
                "t-cycle-a" to null,
                "t-cycle-b" to null,
            ),
            matched,
        )
    }

    /**
     * A terminal the desktop started with a `herdr.space` this app does not know asks for the document to be read again,
     * once for that (machine, label): the adopted space then arrives without waiting for a `doc` event (0.7.3).
     */
    @Test
    fun anUnknownDesktopSpaceAsksForTheDocumentOnce() = runTest {
        val changes = RecordingDocumentChanges()
        val h = RepoStack(this, docChanges = changes)
        h.connector.eventsPipeFactory = {
            snapshotPipe(eventsSnapshot(1, listOf(terminalJson("t1", labels = mapOf("herdr.space" to "sp_unknown")))))
        }
        h.addMachine()
        runCurrent()

        assertEquals(1, changes.announced.size)

        // A later event on the same terminal is observed again: the label must not ask a second time, or a space the
        // desktop does not hold would keep the repository refreshing forever.
        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("desktop"))))
        runCurrent()

        assertEquals("one ask per (machine, label)", 1, changes.announced.size)
    }

    /** The same safety net covers `herdr.tab`, and it, too, asks once for its (machine, label) pair. */
    @Test
    fun anUnknownDesktopTabAsksForTheDocumentOnce() = runTest {
        val changes = RecordingDocumentChanges()
        val h = RepoStack(this, docChanges = changes)
        h.connector.eventsPipeFactory = {
            snapshotPipe(eventsSnapshot(1, listOf(terminalJson("t1", labels = mapOf("herdr.tab" to "tb_unknown")))))
        }
        h.addMachine()
        runCurrent()

        assertEquals(1, changes.announced.size)

        h.pushEvent(eventLine("title", "t1", 2, dataOf("title" to JsonPrimitive("desktop"))))
        runCurrent()

        assertEquals(1, changes.announced.size)
    }

    /** A desktop label that names a space here, or a tab that maps to one, asks for nothing. */
    @Test
    fun knownDesktopLabelsDoNotAskForARead() = runTest {
        val changes = RecordingDocumentChanges()
        val h = RepoStack(this, docChanges = changes)
        h.core.value = spacesDocJson(listOf(spaceJson("sp_a", "a", "/a")))
        h.core.desktop = JsonObject(
            mapOf(
                "spaces" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive("sp_a"),
                                "name" to JsonPrimitive("a"),
                                "folder" to JsonPrimitive("/a"),
                                "tabs" to JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("tb1"))))),
                            ),
                        ),
                    ),
                ),
            ),
        )
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        h.addMachine()
        runCurrent()
        assertEquals(listOf("sp_a"), h.spaces.groups().value.single().spaces.map { it.id })

        h.pushEvent(
            eventLine(
                "created", "t1", 2,
                terminalJson("t1", labels = mapOf("herdr.space" to "sp_a", "herdr.tab" to "tb1")),
            ),
        )
        runCurrent()

        assertTrue("both labels resolve: ${changes.announced}", changes.announced.isEmpty())
    }

    /** Removing a machine removes its agents and releases its lease. */
    @Test
    fun removingAMachineRemovesItsAgents() = runTest {
        val (h, id) = connected(listOf(terminalJson("t1")))
        assertEquals(1, h.agents.agents.value.size)

        h.machines.remove(id)
        runCurrent()

        assertTrue(h.agents.agents.value.isEmpty())
        assertEquals(0, h.connector.sessionsOpened - h.connector.sessionsClosed)
    }

    /** Until a machine is connected, no agents are shown and the badge stays hidden. */
    @Test
    fun noAgentsAreShownWhileNoMachineIsConnected() = runTest {
        val h = RepoStack(this)
        h.connector.script(FakeMachineConnector.Attempt.Unreachable)
        h.addMachine()
        runCurrent()

        assertTrue(h.agents.agents.value.isEmpty())
        assertEquals(0, h.agents.blockedCount.value)
    }

    /**
     * observed `finished` on a blocked agent: it stays listed with the status it kept, but the badge drops it, because a
     * finished program cannot be waiting for the user (round p3r3).
     */
    @Test
    fun blockedThenFinishedLeavesTheBadge() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", status = "blocked")))
        assertEquals(1, h.agents.blockedCount.value)

        h.pushEvent(eventLine("finished", "t1", 2, dataOf("exit_code" to JsonNull, "reason" to JsonPrimitive("exited"))))
        runCurrent()

        assertEquals(TerminalState.Finished, h.only().state)
        assertEquals(AgentStatus.Blocked, h.only().status)
        assertEquals(0, h.agents.blockedCount.value)
    }

    /**
     * assumed shape `{}`: `restarted` makes the terminal live again. The reducer keeps the status it had, which is
     * `blocked`, so the terminal is live and blocked again and the badge counts it again (round p3r3). Expectation: 1.
     */
    @Test
    fun assumedRestartedBringsTheBlockedAgentBackToTheBadge() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", status = "blocked")))
        h.pushEvent(eventLine("finished", "t1", 2, dataOf("exit_code" to JsonNull)))
        runCurrent()
        assertEquals(0, h.agents.blockedCount.value)

        h.pushEvent(eventLine("restarted", "t1", 3, JsonObject(emptyMap())))
        runCurrent()

        assertEquals(TerminalState.Live, h.only().state)
        assertEquals(AgentStatus.Blocked, h.only().status)
        assertEquals(1, h.agents.blockedCount.value)
    }

    /**
     * assumed shape `{}`: `lost` finishes a blocked agent (reason `lost`). It is no longer waiting, so the badge drops it,
     * and the agent stays listed (round p3r3).
     */
    @Test
    fun assumedLostOnABlockedAgentIsNotCounted() = runTest {
        val (h, _) = connected(listOf(terminalJson("t1", status = "blocked")))
        assertEquals(1, h.agents.blockedCount.value)

        h.pushEvent(eventLine("lost", "t1", 2, JsonObject(emptyMap())))
        runCurrent()

        assertEquals(TerminalState.Finished, h.only().state)
        assertEquals(0, h.agents.blockedCount.value)
        assertEquals(listOf("t1"), h.addresses())
    }

    /**
     * A finished blocked terminal in the snapshot is listed but not counted, and beside a live blocked one only the live
     * one counts (round p3r3).
     */
    @Test
    fun onlyTheLiveBlockedAgentIsCountedBesideAFinishedBlockedOne() = runTest {
        val (h, _) = connected(
            listOf(
                terminalJson("t1", status = "blocked"),
                terminalJson("t2", state = "finished", status = "blocked"),
            ),
        )

        assertEquals(2, h.agents.agents.value.size)
        assertEquals(1, h.agents.blockedCount.value)
    }

    /**
     * A subscription that fails with an unexpected error (here the answer to `events.subscribe` is a number, not a snapshot)
     * keeps the machine connected and is retried on the same client, so the agents come back without a reconnect (phase 7 r5
     * amendment U4). Before this, the failure emptied the list, and nothing resubscribed while the machine stayed connected.
     */
    @Test
    fun aSubscriptionErrorIsRetriedWhileConnected() = runTest {
        val h = RepoStack(this)
        val answers = ArrayDeque(
            listOf(FakeLinePipe { line -> push(withId(JsonObject(mapOf("jsonrpc" to JsonPrimitive("2.0"), "result" to JsonPrimitive(7))), requestIdOf(line))) }),
        )
        h.connector.eventsPipeFactory = { answers.removeFirstOrNull() ?: snapshotPipe(eventsSnapshot(2, listOf(terminalJson("t1")))) }
        h.addMachine()
        runCurrent()
        assertEquals(emptyList<String>(), h.addresses())

        advanceTimeBy(1_500)
        runCurrent()

        assertEquals(listOf("t1"), h.addresses())
    }

    /**
     * Regression: concurrent active (`working`) agents receiving interleaved bursts of `title`, `foreground`, `turn`,
     * `keep`, `labels`, and repeated `status = working` pings while the clock advances must not advance `updatedMs` or
     * reorder [sortForAgentsScreen].
     */
    @Test
    fun metadataChurnAndRepeatedSameStatusDoNotReorderActiveAgents() = runTest {
        var now = 1_000L
        val h = RepoStack(this, clock = Clock { now })
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    seq = 1,
                    terminals = listOf(
                        terminalJson("t1", status = "working"),
                        terminalJson("t2", status = "working"),
                        terminalJson("t3", status = "working"),
                    ),
                ),
            )
        }
        h.addMachine()
        runCurrent()

        val initialStamps = h.agents.agents.value.associate { it.agent.terminal.address to it.updatedMs }
        assertEquals(mapOf("t1" to 1_000L, "t2" to 1_000L, "t3" to 1_000L), initialStamps)
        val initialOrder = sortForAgentsScreen(h.agents.agents.value).map { it.agent.terminal.address }
        assertEquals(listOf("t1", "t2", "t3"), initialOrder)

        var seq = 2L
        val bursts = listOf(
            eventLine("title", "t3", seq++, dataOf("title" to JsonPrimitive("⠋ thinking"))),
            eventLine("foreground", "t2", seq++, dataOf("foreground" to foregroundJson(101L, "git", listOf("git", "status")))),
            eventLine("turn", "t3", seq++, dataOf("turn" to JsonPrimitive(2))),
            eventLine("keep", "t2", seq++, dataOf("keep" to JsonPrimitive(true))),
            eventLine("labels", "t1", seq++, dataOf("labels" to JsonObject(mapOf("whistl.space" to JsonPrimitive("web"), "custom" to JsonPrimitive("a"))))),
            eventLine("status", "t3", seq++, dataOf("status" to JsonPrimitive("working"))),
            eventLine("status", "t2", seq++, dataOf("status" to buildJsonObject { put("app", "claude-code"); put("state", "working") })),
            eventLine("title", "t2", seq++, dataOf("title" to JsonPrimitive("⠙ running"))),
            eventLine("foreground", "t3", seq++, dataOf("foreground" to foregroundJson(102L, "pytest", listOf("pytest")))),
            eventLine("turn", "t1", seq++, dataOf("turn" to JsonPrimitive(5))),
        )

        for (line in bursts) {
            now += 100L
            h.pushEvent(line)
            runCurrent()
            assertEquals(initialStamps, h.agents.agents.value.associate { it.agent.terminal.address to it.updatedMs })
            assertEquals(initialOrder, sortForAgentsScreen(h.agents.agents.value).map { it.agent.terminal.address })
        }
    }

    /**
     * Order-significant transitions (`created`, `status` changes, `finished`/`restarted`, and `missed` with a real
     * status change vs metadata-only change) advance `updatedMs` only on affected agents and reorder predictably.
     */
    @Test
    fun orderSignificantTransitionsAdvanceUpdatedMsAndReorderPredictably() = runTest {
        var now = 1_000L
        val h = RepoStack(this, clock = Clock { now })
        h.connector.eventsPipeFactory = {
            snapshotPipe(
                eventsSnapshot(
                    seq = 1,
                    terminals = listOf(
                        terminalJson("t1", status = "working"),
                        terminalJson("t2", status = "idle"),
                    ),
                ),
            )
        }
        h.addMachine()
        runCurrent()

        fun stamps(): Map<String, Long> = h.agents.agents.value.associate { it.agent.terminal.address to it.updatedMs }
        fun sortedAddresses(): List<String> = sortForAgentsScreen(h.agents.agents.value).map { it.agent.terminal.address }

        assertEquals(mapOf("t1" to 1_000L, "t2" to 1_000L), stamps())

        // Idle -> Working advances only t2 and puts it ahead of t1.
        now = 2_000L
        h.pushEvent(eventLine("status", "t2", 2L, dataOf("status" to JsonPrimitive("working"))))
        runCurrent()
        assertEquals(mapOf("t1" to 1_000L, "t2" to 2_000L), stamps())
        assertEquals(listOf("t2", "t1"), sortedAddresses())

        // Working -> Blocked on t1 advances t1 and puts it in the attention band ahead of t2.
        now = 3_000L
        h.pushEvent(eventLine("status", "t1", 3L, dataOf("status" to JsonPrimitive("blocked"))))
        runCurrent()
        assertEquals(mapOf("t1" to 3_000L, "t2" to 2_000L), stamps())
        assertEquals(listOf("t1", "t2"), sortedAddresses())

        // Working -> Error on t2 advances t2; both are in attention band, so newer t2 leads t1.
        now = 4_000L
        h.pushEvent(eventLine("status", "t2", 4L, dataOf("status" to JsonPrimitive("error"))))
        runCurrent()
        assertEquals(mapOf("t1" to 3_000L, "t2" to 4_000L), stamps())
        assertEquals(listOf("t2", "t1"), sortedAddresses())

        // Working/Blocked -> Idle on t1 advances t1 and drops it out of the attention band.
        now = 5_000L
        h.pushEvent(eventLine("status", "t1", 5L, dataOf("status" to JsonPrimitive("idle"))))
        runCurrent()
        assertEquals(mapOf("t1" to 5_000L, "t2" to 4_000L), stamps())
        assertEquals(listOf("t2", "t1"), sortedAddresses())

        // created adds t3 with the current clock.
        now = 6_000L
        h.pushEvent(eventLine("created", "t3", 6L, terminalJson("t3", status = "working")))
        runCurrent()
        assertEquals(mapOf("t1" to 5_000L, "t2" to 4_000L, "t3" to 6_000L), stamps())
        assertEquals(listOf("t2", "t3", "t1"), sortedAddresses())

        // finished advances t3 and moves it to the finished band.
        now = 7_000L
        h.pushEvent(eventLine("finished", "t3", 7L, dataOf("exit_code" to JsonPrimitive(0))))
        runCurrent()
        assertEquals(mapOf("t1" to 5_000L, "t2" to 4_000L, "t3" to 7_000L), stamps())
        assertEquals(listOf("t2", "t1", "t3"), sortedAddresses())

        // restarted advances t3 and returns it to live.
        now = 8_000L
        h.pushEvent(eventLine("restarted", "t3", 8L, JsonObject(emptyMap())))
        runCurrent()
        assertEquals(mapOf("t1" to 5_000L, "t2" to 4_000L, "t3" to 8_000L), stamps())
        assertEquals(listOf("t2", "t3", "t1"), sortedAddresses())

        // missed resync with only title/foreground changes does not advance stamps; a real status change does.
        now = 9_000L
        h.pushEvent(
            eventLine(
                "missed",
                null,
                9L,
                dataOf(
                    "terminals" to JsonArray(
                        listOf(
                            terminalJson("t1", status = "idle", title = "new-title", foreground = foregroundJson(55L, "ls")),
                            terminalJson("t2", status = "error"),
                            terminalJson("t3", status = "working"),
                        ),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(mapOf("t1" to 5_000L, "t2" to 4_000L, "t3" to 8_000L), stamps())

        now = 10_000L
        h.pushEvent(
            eventLine(
                "missed",
                null,
                10L,
                dataOf(
                    "terminals" to JsonArray(
                        listOf(
                            terminalJson("t1", status = "working", title = "new-title"),
                            terminalJson("t2", status = "error"),
                            terminalJson("t3", status = "working"),
                        ),
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals(mapOf("t1" to 10_000L, "t2" to 4_000L, "t3" to 8_000L), stamps())
        assertEquals(listOf("t2", "t1", "t3"), sortedAddresses())
    }
}
