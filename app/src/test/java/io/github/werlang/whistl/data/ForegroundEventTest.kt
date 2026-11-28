package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.HcEvent
import io.github.werlang.whistl.core.rpc.TerminalEventKind
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The `foreground` event's partial-update rules and the events that clear it (`docs/event-shapes.md`: observed). The
 * reducer is pure, so every case checks the map it returns rather than any stored state.
 */
class ForegroundEventTest {

    private val process = Foreground(pid = 100L, name = "claude", argv = listOf("claude", "-c"), cwd = "/work")

    private fun terminal(address: String = "t1", foreground: Foreground? = process): Terminal = Terminal(
        address = address,
        name = null,
        argv = emptyList(),
        cwd = null,
        labels = emptyMap(),
        state = TerminalState.Live,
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
        foreground = foreground,
    )

    private fun event(
        kind: TerminalEventKind = TerminalEventKind.Foreground,
        data: JsonObject = JsonObject(emptyMap()),
        address: String = "t1",
    ): HcEvent.TerminalChanged = HcEvent.TerminalChanged(seq = 1L, terminal = address, kind = kind, data = data)

    private fun apply(
        data: JsonObject = JsonObject(emptyMap()),
        current: Terminal = terminal(),
    ): Terminal = AgentEventReducer.apply(mapOf(current.address to current), event(data = data)).getValue(current.address)

    /** A full event replaces every field. */
    @Test
    fun aFullForegroundEventSetsPidNameArgvAndCwd() {
        val data = buildJsonObject {
            put("pid", 16854)
            put("name", "bash")
            put("argv", buildJsonArray { add(JsonPrimitive("bash")); add(JsonPrimitive("--norc")) })
            put("cwd", "/private/tmp")
        }

        assertEquals(
            Foreground(pid = 16854L, name = "bash", argv = listOf("bash", "--norc"), cwd = "/private/tmp"),
            apply(data).foreground,
        )
    }

    /** Only the pid arrives: the name, argv and cwd keep their previous values. */
    @Test
    fun aPartialForegroundEventKeepsTheOmittedFields() {
        val after = apply(buildJsonObject { put("pid", 200) })

        assertEquals(Foreground(pid = 200L, name = "claude", argv = listOf("claude", "-c"), cwd = "/work"), after.foreground)
    }

    /** An explicit null clears only the field it names. */
    @Test
    fun anExplicitNullPidClearsOnlyThePid() {
        val after = apply(buildJsonObject { put("pid", JsonNull) })

        assertNull(after.foreground?.pid)
        assertEquals("claude", after.foreground?.name)
        assertEquals(listOf("claude", "-c"), after.foreground?.argv)
        assertEquals("/work", after.foreground?.cwd)
    }

    /** `{"foreground": null}` clears the whole object. */
    @Test
    fun aNullForegroundClearsEveryField() {
        val after = apply(buildJsonObject { put("foreground", JsonNull) })

        assertNull(after.foreground)
    }

    /** An empty object changes nothing. */
    @Test
    fun anEmptyForegroundEventChangesNothing() {
        val before = terminal()
        val after = apply(JsonObject(emptyMap()), before)

        assertEquals(before.foreground, after.foreground)
    }

    /** A wrong-typed field keeps its old value instead of clearing it. */
    @Test
    fun aWrongTypedFieldKeepsTheOldValue() {
        val data = buildJsonObject {
            put("pid", buildJsonObject { put("bad", 1) })
            put("name", 7)
            put("argv", "not-an-array")
            put("cwd", JsonArray(emptyList()))
        }
        val after = apply(data)

        assertEquals(process, after.foreground)
    }

    /** Restarted, finished and lost each clear the stale foreground. */
    @Test
    fun restartFinishedAndLostClearTheForeground() {
        listOf(TerminalEventKind.Restarted, TerminalEventKind.Finished, TerminalEventKind.Lost).forEach { kind ->
            val before = terminal()
            val after = AgentEventReducer.apply(
                mapOf(before.address to before),
                event(kind = kind, data = JsonObject(emptyMap())),
            ).getValue(before.address)
            assertNull("$kind must clear the foreground", after.foreground)
        }
    }

    /** An event for an address the map does not hold leaves the map unchanged. */
    @Test
    fun anEventForAnUnknownAddressChangesNothing() {
        val before = mapOf("t1" to terminal())
        val after = AgentEventReducer.apply(before, event(address = "t2", data = buildJsonObject { put("pid", 1) }))

        assertSame(before, after)
    }
}
