package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.HcEvent
import io.github.werlang.whistl.core.rpc.TerminalEventKind
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A `status` event whose status is hc's object form, `{"app":"claude-code","state":"working"}`, sets the status from its
 * `state` (phase 7 r5). The string form still works. Before the fix the object read as no status, so a Claude agent's
 * status changes were lost.
 */
class AgentStatusEventTest {

    private fun terminal(address: String): Terminal = Terminal(
        address = address, name = null, argv = emptyList(), cwd = null, labels = emptyMap(),
        state = TerminalState.Live, status = null, turn = 0, exitCode = null, createdMs = null, finishedMs = null,
        title = null, pid = null, signal = null, reason = null, keep = false,
    )

    private fun statusEvent(data: JsonObject): HcEvent.TerminalChanged =
        HcEvent.TerminalChanged(seq = 1L, terminal = "t1", kind = TerminalEventKind.Status, data = data)

    /** The object form sets the status from `state` and the app from `app`. */
    @Test
    fun aStatusObjectSetsTheStatusFromItsState() {
        val data = buildJsonObject { put("status", buildJsonObject { put("app", "claude-code"); put("state", "working") }) }
        val after = AgentEventReducer.apply(mapOf("t1" to terminal("t1")), statusEvent(data))
        assertEquals(AgentStatus.Working, after.getValue("t1").status)
        assertEquals("claude-code", after.getValue("t1").agentApp)
    }

    /** A later string/state-only event changes the status but keeps the agent app already known. */
    @Test
    fun aStringStatusKeepsTheAgentApp() {
        val withApp = terminal("t1").copy(agentApp = "codex", status = AgentStatus.Idle)
        val data = buildJsonObject { put("status", "done") }
        val after = AgentEventReducer.apply(mapOf("t1" to withApp), statusEvent(data))
        assertEquals(AgentStatus.Done, after.getValue("t1").status)
        assertEquals("codex", after.getValue("t1").agentApp)
    }

    /** The plain string form still sets the status. */
    @Test
    fun aStatusStringSetsTheStatus() {
        val data = buildJsonObject { put("status", "done") }
        val after = AgentEventReducer.apply(mapOf("t1" to terminal("t1")), statusEvent(data))
        assertEquals(AgentStatus.Done, after.getValue("t1").status)
    }

    /** A flat status event (`{"app": ..., "state": ...}` without a nested `status` key) updates status and app. */
    @Test
    fun aFlatStatusObjectUpdatesStatusAndApp() {
        val data = buildJsonObject {
            put("app", "codex")
            put("state", "working")
        }
        val after = AgentEventReducer.apply(mapOf("t1" to terminal("t1")), statusEvent(data))
        assertEquals(AgentStatus.Working, after.getValue("t1").status)
        assertEquals("codex", after.getValue("t1").agentApp)
    }

    /** An empty status event does not wipe the existing status. */
    @Test
    fun anEmptyStatusEventKeepsExistingStatus() {
        val existing = terminal("t1").copy(status = AgentStatus.Idle, agentApp = "claude-code")
        val after = AgentEventReducer.apply(mapOf("t1" to existing), statusEvent(JsonObject(emptyMap())))
        assertEquals(AgentStatus.Idle, after.getValue("t1").status)
        assertEquals("claude-code", after.getValue("t1").agentApp)
    }

    /** Mixed-case or whitespace-padded wire status values normalize cleanly, and unknown variants stay null. */
    @Test
    fun statusParsingNormalizesCaseAndWhitespace() {
        assertEquals(AgentStatus.Working, AgentStatus.fromWire(" Working "))
        assertEquals(AgentStatus.Blocked, AgentStatus.fromWire("BLOCKED"))
        assertEquals(null, AgentStatus.fromWire("unknown_state"))
        assertEquals(null, AgentStatus.fromWire("   "))
    }

    /** A status event carrying neither `status` nor `state` (e.g. only `app`) neither wipes nor invents a status. */
    @Test
    fun statusEventWithoutStatusOrStateKeepsExistingStatus() {
        val existing = terminal("t1").copy(status = AgentStatus.Working, agentApp = "claude-code")
        val data = buildJsonObject { put("app", "codex") }
        val after = AgentEventReducer.apply(mapOf("t1" to existing), statusEvent(data))
        assertEquals(AgentStatus.Working, after.getValue("t1").status)
        assertEquals("claude-code", after.getValue("t1").agentApp)

        val plain = terminal("t1")
        val afterPlain = AgentEventReducer.apply(mapOf("t1" to plain), statusEvent(data))
        assertEquals(null, afterPlain.getValue("t1").status)
    }
}
