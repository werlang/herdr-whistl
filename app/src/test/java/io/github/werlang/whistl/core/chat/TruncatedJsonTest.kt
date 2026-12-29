package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clipped form of transcript lines larger than one read: always valid JSON, whatever byte the cut falls on. */
class TruncatedJsonTest {

    private val entry = (
        "{\"a\": \"plain é 漢 😀 end\", \"esc\\\"key\\u00e9\": \"q\\\"b\\\\s\\/n\\n\\u00e9\\uD83D\\uDE00\\uD83Dx\", " +
            "\"n\": -12.5e+3, \"t\": true, \"z\": null, \"e\": {}, \"l\": [], \"s\": \"\", " +
            "\"deep\": [[1, 2], {\"k\": [\"x\", {\"y\": \"}],{\"}]}, 7], \"last\": \"v\"}"
        ).toByteArray()

    @Test
    fun everyCutGivesValidJsonOrNull() {
        for (cut in 0..entry.size) {
            val closed = closeTruncatedJson(entry.copyOf(cut))
            if (cut == 0) {
                assertNull(closed)
                continue
            }
            assertNotNull("cut at $cut", closed)
            val text = closed!!.toString(Charsets.UTF_8)
            assertTrue("cut at $cut: $text", Json.parseToJsonElement(text) is JsonObject)
            assertTrue("a character was split at $cut", '\uFFFD' !in text)
        }
        assertArrayEquals("a whole document is unchanged", entry, closeTruncatedJson(entry))
    }

    @Test
    fun aPairOfSurrogateEscapesIsNeverSplit() {
        val text = "{\"a\":\"x\\uD83D\\uDE00\"}".toByteArray()
        for (cut in 7 until text.size - 2) {
            val value = Json.parseToJsonElement(closeTruncatedJson(text.copyOf(cut))!!.toString(Charsets.UTF_8))
            val expected = if (cut < 19) "x" else "x\uD83D\uDE00"
            assertEquals("cut at $cut", expected, value.jsonObject.getValue("a").jsonPrimitive.content)
        }
    }

    @Test
    fun whatHasNoValueBeforeTheCutIsNull() {
        for (text in listOf("", "  ", "tru", "12", "]", "{]", "not json")) assertNull(text, closeTruncatedJson(text.toByteArray()))
    }

    @Test
    fun theFieldsAfterAHugeStringSurviveTheClipWhateverTheTailStartsWith() {
        val line = ("{\"message\":{\"content\":[{\"data\":\"" + "\\\"é\\\\".repeat(20_000) + "\"}]},\"isMeta\":true}").toByteArray()
        for (kept in 40..60) {
            val clipped = clipTranscriptLine(line.copyOf(CLIP_HEAD_BYTES), line.copyOfRange(line.size - kept, line.size))
            val root = Json.parseToJsonElement(clipped.toString(Charsets.UTF_8)).jsonObject
            assertEquals("tail of $kept", "true", root.getValue("isMeta").jsonPrimitive.content)
        }
    }

    @Test
    fun aTailOfAnotherDepthFallsBackToTheClosedStart() {
        val head = "{\"message\":{\"content\":[{\"output\":\"${"a".repeat(100)}".toByteArray()
        val clipped = clipTranscriptLine(head, "bbbb\"},\"uuid\":\"u\"}".toByteArray())
        val root = Json.parseToJsonElement(clipped.toString(Charsets.UTF_8)).jsonObject
        assertEquals(1, root.getValue("message").jsonObject.getValue("content").jsonArray.size)
        assertEquals(0, clipTranscriptLine("no json here".toByteArray(), ByteArray(0)).size)
    }
}
