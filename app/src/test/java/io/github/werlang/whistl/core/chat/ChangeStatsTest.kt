package io.github.werlang.whistl.core.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The port of the agent-chat mod's change-stats.js. Every expected value here was produced by running the mod's own
 * JavaScript on the same input, so the phone and the desktop count one turn alike.
 */
class ChangeStatsTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun lineDeltaIsAMultisetDifference() {
        assertEquals(LineDelta(added = 2, removed = 1), lineDelta("a\nb\nc", "a\nB\nc\nd"))
    }

    @Test
    fun unifiedDiffCountsUnderTheNewName() {
        assertEquals(
            listOf(ChatFileChange("x.js", 2, 1)),
            patchChanges("--- a/x.js\n+++ b/x.js\n@@ -1,2 +1,3 @@\n a\n-b\n+B\n+c"),
        )
    }

    @Test
    fun editCountsItsOldAndNewStrings() {
        val input = json("""{"file_path":"src/a.js","old_string":"x\ny","new_string":"x\nz\nw"}""")
        assertEquals(listOf(ChatFileChange("src/a.js", 2, 1)), toolChanges(input))
    }

    @Test
    fun anEmptyPatchIsAbsentAndTheOldAndNewStringsStillCount() {
        // The mod tests `if (patch)`, so "" is falsy and its old/new text counts; a tool that writes an empty diff
        // beside real strings must not report zero.
        val input = json("""{"file_path":"a.kt","patch":"","old_string":"a","new_string":"b"}""")
        assertEquals(listOf(ChatFileChange("a.kt", 1, 1)), toolChanges(input))
    }

    @Test
    fun wholeFileWriteCountsEveryLineAsAdded() {
        val input = json("""{"file_path":"n.js","content":"l1\nl2\n"}""")
        assertEquals(listOf(ChatFileChange("n.js", 2, 0)), toolChanges(input))
    }

    @Test
    fun totalsAddUpAcrossFiles() {
        assertEquals(
            ChangeTotals(files = 2, added = 5, removed = 1),
            changeTotals(listOf(ChatFileChange("a", 2, 1), ChatFileChange("b", 3, 0))),
        )
    }

    @Test
    fun patchEnvelopeCountsPerFile() {
        val patch = "*** Begin Patch\n*** Update File: a.kt\n@@\n-x\n+y\n+z\n*** Add File: b.kt\n+1\n+2\n*** End Patch"
        assertEquals(listOf(ChatFileChange("a.kt", 2, 1), ChatFileChange("b.kt", 2, 0)), patchChanges(patch))
    }

    @Test
    fun headerLikeLinesInsideAHunkAreContent() {
        val diff = "--- a/q.sql\n+++ b/q.sql\n@@ -1,2 +1,2 @@\n--- old comment\n+++ new comment\n x"
        assertEquals(listOf(ChatFileChange("q.sql", 1, 1)), patchChanges(diff))
    }

    @Test
    fun deletedFileCountsUnderItsOldName() {
        assertEquals(
            listOf(ChatFileChange("gone.js", 0, 2)),
            patchChanges("--- a/gone.js\n+++ /dev/null\n@@ -1,2 +0,0 @@\n-a\n-b"),
        )
    }

    @Test
    fun multiEditAddsItsChunks() {
        val input = json("""{"file_path":"m.kt","edits":[{"old_string":"a","new_string":"b\nc"},{"old_string":"d\ne","new_string":""}]}""")
        assertEquals(listOf(ChatFileChange("m.kt", 2, 3)), toolChanges(input))
    }

    @Test
    fun codexChangesCountDiffsAndWholeFiles() {
        val input = json(
            """{"changes":[{"path":"c.rs","diff":"@@ -1 +1,2 @@\n-a\n+b\n+c"},""" +
                """{"path":"d.rs","type":"delete","content":"1\n2\n3\n"},{"path":"e.rs","type":"add","content":"x"}]}""",
        )
        assertEquals(
            listOf(ChatFileChange("c.rs", 2, 1), ChatFileChange("d.rs", 0, 3), ChatFileChange("e.rs", 1, 0)),
            toolChanges(input),
        )
    }

    @Test
    fun rawPatchInputIsReadAsAnEnvelope() {
        val input = json("""{"input":"*** Begin Patch\n*** Update File: p.py\n@@\n-a\n+b\n*** End Patch"}""")
        assertEquals(listOf(ChatFileChange("p.py", 1, 1)), toolChanges(input))
    }

    @Test
    fun antigravityReplacementChunksCount() {
        val input = json("""{"TargetFile":"ag.ts","ReplacementChunks":[{"TargetContent":"a\nb","ReplacementContent":"a\nc\nd"}]}""")
        assertEquals(listOf(ChatFileChange("ag.ts", 2, 1)), toolChanges(input))
    }

    @Test
    fun aNamedFileWithoutTextCountsZero() {
        assertEquals(listOf(ChatFileChange("src/Main.kt", 0, 0)), callChanges(json("""{"paths":["src/Main.kt"]}"""), listOf("src/Main.kt")))
    }

    @Test
    fun codexChangesKeyedByPathAreNormalized() {
        val changes = codexFileChanges(json("""{"a.kt":{"type":"update","unified_diff":"@@ -1 +1 @@\n-a\n+b"}}"""))
        assertEquals(listOf(ChatFileChange("a.kt", 1, 1)), toolChanges(JsonObject(mapOf("changes" to changes))))
    }

    @Test
    fun summaryLeavesFailedEditsAndOtherActionsOut() {
        val ok = ChatItem.Tool(1, "t1", "Edit", "a.kt", "", ChatToolStatus.Done, ChatToolAction.Edit, listOf(ChatFileChange("a.kt", 2, 1)))
        val again = ok.copy(id = 2, changes = listOf(ChatFileChange("a.kt", 1, 0)))
        val failed = ok.copy(id = 3, status = ChatToolStatus.Failed, changes = listOf(ChatFileChange("bad.kt", 5, 5)))
        val bash = ChatItem.Tool(4, "t4", "Bash", "ls", "", ChatToolStatus.Done)
        assertEquals(listOf(ChatFileChange("a.kt", 3, 1)), summarizeChanges(listOf(ok, again, failed, bash)))
    }
}
