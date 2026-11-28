package io.github.werlang.whistl.core.rpc

import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.support.Fixtures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The optional `foreground` object of a terminal, decoded from the recorded fixtures (observed; `docs/event-shapes.md`).
 * The fixtures are read, never changed.
 */
class ForegroundWireTest {

    /** A terminal entry with only the fields the foreground tests need. */
    private fun terminal(foreground: JsonElement?): JsonObject = JsonObject(
        buildMap {
            put("address", JsonPrimitive("t1"))
            put("state", JsonPrimitive("live"))
            if (foreground != null) put("foreground", foreground)
        },
    )

    private fun decode(foreground: JsonElement?): TerminalDecode =
        decodeTerminals(listOf(terminal(foreground)))

    /** The recorded `terminal.list` carries the full foreground object for both a Claude and a bash process. */
    @Test
    fun terminalListDecodesTheForegroundPidNameArgvAndCwd() {
        val entries = Fixtures.load("terminal_list_agent_status.json").response.getValue("result")
            .let { it as JsonObject }.getValue("terminals").jsonArray
        val decoded = decodeTerminals(entries)

        assertEquals(0, decoded.skipped)
        val claude = decoded.terminals.first { it.address == "t3s" }.foreground
        assertEquals(Foreground(pid = 2226972L, name = "claude", argv = listOf("claude"), cwd = "/root"), claude)

        val bash = decoded.terminals.first { it.address == "t40" }.foreground
        assertEquals(
            Foreground(pid = 2236537L, name = "bash", argv = listOf("bash", "--norc", "--noprofile"), cwd = "/root"),
            bash,
        )
    }

    /** The recorded events snapshot carries the same objects, decoded by the same production path. */
    @Test
    fun eventsSnapshotDecodesTheForegroundPidNameArgvAndCwd() {
        val entries = Fixtures.load("events_snapshot_agent_status.json").response.getValue("result")
            .let { it as JsonObject }.getValue("terminals").jsonArray
        val decoded = decodeTerminals(entries)

        assertEquals(0, decoded.skipped)
        val claude = decoded.terminals.first { it.address == "t3s" }.foreground
        assertEquals(Foreground(pid = 2226972L, name = "claude", argv = listOf("claude"), cwd = "/root"), claude)
        val bash = decoded.terminals.first { it.address == "t40" }.foreground
        assertEquals(listOf("bash", "--norc", "--noprofile"), bash?.argv)
    }

    /** The subscribe snapshot decodes the foreground too. */
    @Test
    fun subscribeSnapshotDecodesTheForeground() {
        val entries = Fixtures.load("subscribe.json").response.getValue("result")
            .let { it as JsonObject }.getValue("terminals").jsonArray
        val decoded = decodeTerminals(entries)

        assertEquals(0, decoded.skipped)
        val foreground = decoded.terminals.first().foreground
        assertEquals(4242L, foreground?.pid)
        assertEquals("bash", foreground?.name)
        assertEquals(listOf("sh", "-c", "echo whistl-fixture ready; sleep 60"), foreground?.argv)
        assertEquals("/private/tmp", foreground?.cwd)
    }

    /** A missing object and a value of another shape both decode to no foreground, and the terminal survives. */
    @Test
    fun aMissingOrNonObjectForegroundIsNullAndKeepsTheTerminal() {
        val missing = decode(null)
        assertEquals(1, missing.terminals.size)
        assertNull(missing.terminals.single().foreground)

        val text = decode(JsonPrimitive("not an object"))
        assertEquals(1, text.terminals.size)
        assertNull(text.terminals.single().foreground)

        val array = decode(Json.parseToJsonElement("""[{"pid":1}]"""))
        assertEquals(1, array.terminals.size)
        assertNull(array.terminals.single().foreground)
    }

    /** A partial object keeps every field it does have; the ones it omits stay absent. */
    @Test
    fun aPartialForegroundKeepsTheFieldsItHas() {
        val decoded = decode(Json.parseToJsonElement("""{"pid":77,"name":"claude"}"""))
        val foreground = decoded.terminals.single().foreground

        assertEquals(77L, foreground?.pid)
        assertEquals("claude", foreground?.name)
        assertEquals(emptyList<String>(), foreground?.argv)
        assertNull(foreground?.cwd)
    }

    /** Wrong-typed fields are ignored without dropping the terminal or the fields that do decode. */
    @Test
    fun wrongTypedForegroundFieldsAreIgnoredAndTheTerminalSurvives() {
        val decoded = decode(
            Json.parseToJsonElement(
                """{"pid":{"bad":1},"name":7,"cwd":[],"argv":"not-an-array"}""",
            ),
        )
        assertEquals(1, decoded.terminals.size)
        assertEquals("t1", decoded.terminals.single().address)
        assertNull(decoded.terminals.single().foreground)

        val mixed = decode(Json.parseToJsonElement("""{"pid":77,"name":7,"argv":"no","cwd":[]}"""))
        assertEquals(1, mixed.terminals.size)
        assertEquals(Foreground(pid = 77L), mixed.terminals.single().foreground)
    }

    /** An explicit null is the same as an absent foreground object. */
    @Test
    fun anExplicitNullForegroundIsNull() {
        val decoded = decode(JsonNull)
        assertEquals(1, decoded.terminals.size)
        assertNull(decoded.terminals.single().foreground)
    }
}
