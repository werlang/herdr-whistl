package io.github.werlang.whistl.core.chat

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixed Codex command's argv and frame contract (SPEC §2.5, §5). */
class CodexTranscriptCommandTest {

    private val uuid = "01a2b3c4-0000-7000-8000-000000000001"
    private val meta =
        """{"timestamp":"2026-11-29T10:00:00Z","type":"session_meta","payload":{"id":"$uuid","session_id":"$uuid","cwd":"/home/u/project","source":"cli","thread_source":"user"}}"""

    private fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())

    @Test
    fun locateArgvKeepsTheScriptAndEveryValueInItsOwnArgument() {
        val script = "#!/bin/sh\necho 'body with spaces' >&2\n"
        val argv = CodexTranscriptCommand.locateArgv(
            script,
            CodexLocateRequest(
                cwd = "/home/u/project with space's",
                createdMs = 123456L,
                resumeId = uuid,
                pid = "4242",
                maxCandidates = 8,
                metaMaxBytes = 1024,
            ),
        )

        assertEquals(
            listOf(
                "sh", "-c", script, "whistl-codex", "locate", "/home/u/project with space's",
                "123456", uuid, "4242", "8", "1024",
            ),
            argv,
        )
        assertEquals(script, argv[2])
    }

    @Test
    fun readArgvKeepsTheRelativePathAndOffsetsInTheirOwnArguments() {
        val script = "#!/bin/sh\n"
        val rel = "2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl"
        val argv = CodexTranscriptCommand.readArgv(
            script,
            CodexReadRequest(relPath = rel, offset = 4096L, maxBytes = 8192, endOffset = 9000L),
        )

        assertEquals(
            listOf("sh", "-c", script, "whistl-codex", "read", rel, "4096", "8192", "9000", "65536"),
            argv,
        )
        assertEquals("", CodexTranscriptCommand.readArgv(script, CodexReadRequest(rel))[8])
    }

    @Test
    fun locateArgvRejectsValuesTheShellMustNeverSee() {
        val script = "#!/bin/sh\n"
        for (request in listOf(
            CodexLocateRequest(cwd = "", createdMs = 0L),
            CodexLocateRequest(cwd = "/tmp/a\nb", createdMs = 0L),
            CodexLocateRequest(cwd = "/home/u/project", createdMs = -1L),
            CodexLocateRequest(cwd = "/home/u/project", createdMs = 0L, resumeId = "not-a-uuid"),
            CodexLocateRequest(cwd = "/home/u/project", createdMs = 0L, resumeId = "$uuid extra"),
            CodexLocateRequest(cwd = "/home/u/project", createdMs = 0L, pid = "0"),
            CodexLocateRequest(cwd = "/home/u/project", createdMs = 0L, pid = "42x"),
        )) {
            val failed = runCatching { CodexTranscriptCommand.locateArgv(script, request) }.isFailure
            assertTrue("expected rejection for $request", failed)
        }
    }

    @Test
    fun readArgvRejectsTraversalAndBadOffsets() {
        val script = "#!/bin/sh\n"
        for (request in listOf(
            CodexReadRequest(relPath = "../rollout.jsonl"),
            CodexReadRequest(relPath = "/2026/11/29/rollout-x.jsonl"),
            CodexReadRequest(relPath = "2026/11/29/other.jsonl"),
            CodexReadRequest(relPath = "2026/11/29/rollout-x.jsonl", offset = -2L),
            CodexReadRequest(relPath = "2026/11/29/rollout-x.jsonl", offset = 10L, endOffset = 9L),
        )) {
            val failed = runCatching { CodexTranscriptCommand.readArgv(script, request) }.isFailure
            assertTrue("expected rejection for $request", failed)
        }
    }

    @Test
    fun parseLocateReadsEachCandidateWithItsFirstLine() {
        val stdout = """
            @whistl-codex 1
            @candidate 2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl
            @open 1
            @mtime 1700000000
            @size 321
            @meta
            ${b64(meta)}
            @end
        """.trimIndent()

        val frame = CodexTranscriptCommand.parseLocate(stdout).getOrThrow()

        assertEquals(1, frame.candidates.size)
        val candidate = frame.candidates.single()
        assertEquals("2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl", candidate.relPath)
        assertEquals(1_700_000_000L, candidate.mtimeMs)
        assertEquals(321L, candidate.size)
        assertTrue(candidate.openByPid)
        assertEquals(uuid, candidate.meta?.sessionId)
        assertEquals("/home/u/project", candidate.meta?.cwd)
        assertEquals(
            java.time.Instant.parse("2026-11-29T10:00:00Z").toEpochMilli(),
            candidate.meta?.createdMs,
        )
    }

    @Test
    fun parseLocateReadsTheTruncationFlagAndRejectsAnInvalidOne() {
        val frame = CodexTranscriptCommand.parseLocate(
            "@whistl-codex 1\n@candidate 2026/11/29/rollout-x.jsonl\n@mtime 1\n@size 2\n@meta\n\n@more 1\n@end\n",
        ).getOrThrow()
        assertTrue(frame.windowTruncated)

        val plain = CodexTranscriptCommand.parseLocate(
            "@whistl-codex 1\n@candidate 2026/11/29/rollout-x.jsonl\n@mtime 1\n@size 2\n@meta\n\n@end\n",
        ).getOrThrow()
        assertFalse(plain.windowTruncated)

        for (stdout in listOf(
            "@whistl-codex 1\n@more 2\n@end\n",
            "@whistl-codex 1\n@more 1\n@more 0\n@end\n",
        )) {
            val error = CodexTranscriptCommand.parseLocate(stdout).exceptionOrNull()
            assertTrue(stdout, error is CodexTranscriptErrorException)
        }
    }

    @Test
    fun parseLocateRejectsATruncatedOrInvalidFrame() {
        for (stdout in listOf(
            "@whistl-codex 1\n@candidate ../rollout.jsonl\n@end\n",
            "@whistl-codex 1\n@candidate 2026/11/29/rollout-x.jsonl\n@mtime 0\n@size 1\n@meta\n\n",
            "@whistl-codex 1\n@candidate 2026/11/29/rollout-x.jsonl\n@mtime nope\n@end\n",
            "not the header\n@end\n",
        )) {
            val error = CodexTranscriptCommand.parseLocate(stdout).exceptionOrNull()
            assertTrue(stdout, error is CodexTranscriptErrorException)
            assertEquals(CodexTranscriptError.Malformed, (error as CodexTranscriptErrorException).error)
        }
    }

    @Test
    fun parseReadReadsTheSessionAndTheDataWindow() {
        val data = "hello\n"
        val stdout = """
            @whistl-codex 1
            @file direct
            @size 100
            @start 0
            @session
            ${b64(meta)}
            @data
            ${b64(data)}
            @end
        """.trimIndent()

        val frame = CodexTranscriptCommand.parseRead(stdout).getOrThrow()

        assertTrue(frame.filePresent)
        assertEquals(100L, frame.size)
        assertEquals(0L, frame.start)
        assertArrayEquals(data.toByteArray(), frame.data)
        assertEquals(uuid, frame.session?.sessionId)
    }

    @Test
    fun parseReadAcceptsAMissingFileAndRejectsTrailingGarbage() {
        val missing = CodexTranscriptCommand.parseRead("@whistl-codex 1\n@file missing\n@end\n")
            .getOrThrow()
        assertFalse(missing.filePresent)
        assertEquals(0L, missing.size)
        assertNotNull(missing.data)

        val truncated = CodexTranscriptCommand.parseRead(
            "@whistl-codex 1\n@file direct\n@size 1\n@start 0\n@data\n\n@end\nextra\n",
        )
        assertTrue(truncated.exceptionOrNull() is CodexTranscriptErrorException)
    }

    @Test
    fun resumeHintAcceptsTheCliFormsAndRejectsAmbiguity() {
        assertEquals(uuid, CodexCommandLine.resumeId(listOf("codex", "resume", uuid)))
        assertEquals(uuid, CodexCommandLine.resumeId(listOf("/usr/bin/codex", "exec", "resume", uuid)))
        assertEquals(uuid, CodexCommandLine.resumeId(listOf("codex", "--resume", uuid)))
        assertNull(CodexCommandLine.resumeId(listOf("codex")))
        assertNull(CodexCommandLine.resumeId(listOf("bash", "resume", uuid)))
        assertNull(CodexCommandLine.resumeId(listOf("codex", "resume", uuid, "resume", "01a2b3c4-0000-7000-8000-000000000002")))
        assertNull(CodexCommandLine.resumeId(listOf("codex", "resume", "last")))
    }
}
