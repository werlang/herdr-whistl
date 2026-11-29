package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.support.Fixtures
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The OpenCode mapper over the synthetic fixture: one user row, one wrapped user row, one assistant row carrying
 * thinking, a completed tool result and a later text, one failed tool, a compaction, an interruption and a corrupt row.
 * No real session is read.
 */
class OpenCodeTranscriptMapperTest {

    private fun messages(): List<OpenCodeMessage> {
        val root = Json.parseToJsonElement(
            File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session.json").readText(),
        ) as JsonObject
        return (root["messages"] as JsonArray).map { element ->
            val row = element as JsonObject
            val data = row["data"] ?: row["rawData"]
            OpenCodeMessage(
                seq = row["seq"]!!.jsonPrimitive.long,
                type = row["type"]!!.jsonPrimitive.content,
                timeUpdated = row["timeUpdated"]!!.jsonPrimitive.long,
                data = data,
                size = row.toString().length.toLong(),
                fingerprint = row.toString().hashCode().toString(),
            )
        }
    }

    @Test
    fun mapsEveryVisibleRowAndSkipsTheCorruptOne() {
        val items = OpenCodeTranscriptMapper().map(messages())

        assertEquals(9, items.size)
        assertEquals("hello world", (items[0] as ChatItem.User).text)
        assertEquals(0, (items[0] as ChatItem.User).images)

        val wrapped = items[1] as ChatItem.User
        assertEquals("visible prompt", wrapped.text)
        assertEquals(1, wrapped.images)

        assertTrue(items[2] is ChatItem.Thought)
        assertEquals("check the file first", (items[2] as ChatItem.Thought).text)

        val reply = items[3] as ChatItem.Assistant
        assertEquals("I will inspect it.", reply.text)

        val tool = items[4] as ChatItem.Tool
        assertEquals("bash", tool.name)
        assertEquals("printf file-a", tool.title)
        assertEquals("file-a", tool.output)
        assertEquals(ChatToolStatus.Done, tool.status)

        val secondReply = items[5] as ChatItem.Assistant
        assertEquals("The command printed file-a.", secondReply.text)

        val failed = items[6] as ChatItem.Tool
        assertEquals(ChatToolStatus.Failed, failed.status)
        assertEquals("file not found", failed.output)

        assertEquals(2, items.count { it is ChatItem.Notice })
        assertFalse(items.any { it is ChatItem.Assistant && it.text.contains("this row is not JSON") })
    }

    @Test
    fun emitsCompactionAndInterruptionNoticesAndIgnoresTheCorruptRow() {
        val items = OpenCodeTranscriptMapper().map(
            messages().filter { it.type == "compaction" || it.type == "idle" },
        )

        assertEquals(2, items.size)
        assertEquals(ChatNoticeKind.Compacted, (items[0] as ChatItem.Notice).kind)
        assertEquals(ChatNoticeKind.Interrupted, (items[1] as ChatItem.Notice).kind)
    }

    @Test
    fun aFailedTurnUsesItsOwnNoticeKind() {
        val row = OpenCodeMessage(
            seq = 10,
            type = "idle",
            timeUpdated = 10,
            data = Json.parseToJsonElement("""{"outcome":"failed"}"""),
            size = 20,
            fingerprint = "f",
        )

        val notice = OpenCodeTranscriptMapper().map(listOf(row)).single() as ChatItem.Notice

        assertEquals(ChatNoticeKind.TurnFailed, notice.kind)
        assertEquals(ChatNoticeLevel.Error, notice.level)
        assertNull(notice.detail)
    }

    @Test
    fun idsAreStableForTheSameSeqAndPart() {
        val first = OpenCodeTranscriptMapper().map(messages())
        val second = OpenCodeTranscriptMapper().map(messages())

        assertEquals(first.map { it.id }, second.map { it.id })
        assertEquals(1L * 4096 + 0, first[0].id)
        assertEquals(2L * 4096 + 0, first[1].id)
        assertEquals(3L * 4096 + 2, first[4].id)
    }

    @Test
    fun aToolKeepsItsStatusAndEmbeddedResultWhenTheRowIsClipped() {
        val huge = "x".repeat(40_000)
        val row = OpenCodeMessage(
            seq = 9,
            type = "assistant",
            timeUpdated = 9,
            data = Json.parseToJsonElement(
                """
                {"content":[{"type":"tool","name":"bash","state":{"status":"error","input":{"command":"$huge"},
                "error":{"message":"$huge"}}}]}
                """.trimIndent(),
            ),
            size = 40_000,
            fingerprint = "f",
        )

        val tool = OpenCodeTranscriptMapper().map(listOf(row)).single() as ChatItem.Tool

        assertEquals(ChatToolStatus.Failed, tool.status)
        assertTrue(tool.output.length <= 8_000)
        assertTrue(tool.title!!.length <= 240)
    }
}
