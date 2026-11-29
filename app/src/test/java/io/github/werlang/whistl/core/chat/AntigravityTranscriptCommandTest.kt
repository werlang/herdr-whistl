package io.github.werlang.whistl.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixed Antigravity command's argv positions and section parser (SPEC §2.5). Every frame here is synthetic; no
 * machine is contacted and no real transcript is read.
 */
class AntigravityTranscriptCommandTest {

    private val script = "#!/bin/sh\n# test body\n"
    private val uuid = "01a2b3c4-0000-7000-8000-000000000001"
    private val cwd = "/home/u/project"

    @Test
    fun locateArgvKeepsEveryValueInItsOwnPosition() {
        val argv = AntigravityTranscriptCommand.locateArgv(
            script,
            AntigravityLocateRequest(
                cwd = cwd,
                createdMs = 1234L,
                sessionHint = uuid,
                pid = "4242",
                currentRelPath = "$uuid/.system_generated/logs/transcript_full.jsonl",
            ),
        )

        assertEquals(
            listOf(
                "sh",
                "-c",
                script,
                "whistl-antigravity",
                "locate",
                cwd,
                "1234",
                uuid,
                "4242",
                "16",
                "$uuid/.system_generated/logs/transcript_full.jsonl",
                "1",
            ),
            argv,
        )
    }

    @Test
    fun anEmptyCwdAndAnInitialHintKeepTheirPositions() {
        val argv = AntigravityTranscriptCommand.locateArgv(
            script,
            AntigravityLocateRequest(
                cwd = "",
                createdMs = 0L,
                sessionHint = uuid,
                sessionHintFromInitial = true,
                pid = "4242",
            ),
        )

        assertEquals("", argv[5])
        assertEquals(uuid, argv[7])
        assertEquals("0", argv[11])
    }

    @Test
    fun aNonUuidHintANonTranscriptPathOrANegativeCreationTimeIsRefusedBeforeTheCommandRuns() {
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityTranscriptCommand.locateArgv(
                script,
                AntigravityLocateRequest(cwd = cwd, createdMs = 0L, sessionHint = "../../etc/passwd"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityTranscriptCommand.locateArgv(
                script,
                AntigravityLocateRequest(
                    cwd = cwd,
                    createdMs = 0L,
                    currentRelPath = "$uuid/.system_generated/logs/other.jsonl",
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityTranscriptCommand.locateArgv(script, AntigravityLocateRequest(cwd = cwd, createdMs = -1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityTranscriptCommand.locateArgv(
                script,
                AntigravityLocateRequest(cwd = "two\nlines", createdMs = 0L),
            )
        }
    }

    @Test
    fun readArgvCarriesTheWindowAsSeparatePositions() {
        val rel = "$uuid/.system_generated/logs/transcript.jsonl"
        val argv = AntigravityTranscriptCommand.readArgv(
            script,
            AntigravityReadRequest(relPath = rel, offset = 10L, maxBytes = 200, endOffset = 500L),
        )

        assertEquals(
            listOf("sh", "-c", script, "whistl-antigravity", "read", rel, "10", "200", "500"),
            argv,
        )
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityTranscriptCommand.readArgv(
                script,
                AntigravityReadRequest(relPath = "../../$uuid/transcript.jsonl"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AntigravityTranscriptCommand.readArgv(
                script,
                AntigravityReadRequest(relPath = rel, offset = 10L, endOffset = 9L),
            )
        }
    }

    @Test
    fun locateParsesEverySectionAndTheTruncatedWindowFlag() {
        val output = buildString {
            append("@whistl-antigravity 1\n")
            append("@candidate $uuid/.system_generated/logs/transcript_full.jsonl\n")
            append("@open 1\n")
            append("@hint 0\n")
            append("@created 1000\n")
            append("@mtime 2000\n")
            append("@size 3000\n")
            append("@cwd 1\n")
            append("@more 1\n")
            append("@end\n")
        }

        val frame = AntigravityTranscriptCommand.parseLocate(output).getOrThrow()
        val candidate = frame.candidates.single()

        assertEquals(uuid, candidate.sessionId)
        assertTrue(candidate.openByPid)
        assertFalse(candidate.hinted)
        assertEquals(1000L, candidate.createdMs)
        assertEquals(2000L, candidate.mtimeMs)
        assertEquals(3000L, candidate.size)
        assertTrue(candidate.cwdProven)
        assertTrue(frame.windowTruncated)
    }

    @Test
    fun aMalformedLocateFrameIsAFixedErrorAndNeverThrows() {
        val missingEnd = "@whistl-antigravity 1\n@candidate $uuid/.system_generated/logs/transcript.jsonl\n"
        assertEquals(
            AntigravityTranscriptError.Malformed,
            (AntigravityTranscriptCommand.parseLocate(missingEnd).exceptionOrNull()
                as AntigravityTranscriptErrorException).error,
        )
        val badPath = "@whistl-antigravity 1\n@candidate ../../etc/passwd\n@end\n"
        assertEquals(
            AntigravityTranscriptError.Malformed,
            (AntigravityTranscriptCommand.parseLocate(badPath).exceptionOrNull()
                as AntigravityTranscriptErrorException).error,
        )
        assertEquals(
            AntigravityTranscriptError.NoBase64,
            (AntigravityTranscriptCommand.parseLocate("@error nobase64\n").exceptionOrNull()
                as AntigravityTranscriptErrorException).error,
        )
    }

    @Test
    fun readParsesAMissingFileAndADirectWindow() {
        val missing = AntigravityTranscriptCommand.parseRead(
            "@whistl-antigravity 1\n@file missing\n@end\n",
        ).getOrThrow()
        assertFalse(missing.filePresent)
        assertEquals(0L, missing.size)
        assertNull(missing.fileId)

        val encoded = java.util.Base64.getEncoder().encodeToString("one\ntwo\n".toByteArray())
        val direct = AntigravityTranscriptCommand.parseRead(
            "@whistl-antigravity 1\n@file direct\n@size 8\n@fileid 46:9\n@start 0\n@data\n$encoded\n@end\n",
        ).getOrThrow()
        assertTrue(direct.filePresent)
        assertEquals(8L, direct.size)
        assertEquals("46:9", direct.fileId)
        assertEquals("one\ntwo\n", direct.data.toString(Charsets.UTF_8))
    }

    @Test
    fun readRejectsAnInvalidFileIdOrASectionOutOfOrder() {
        val badId = "@whistl-antigravity 1\n@file direct\n@size 1\n@fileid ../x\n@start 0\n@data\n\n@end\n"
        assertEquals(
            AntigravityTranscriptError.Malformed,
            (AntigravityTranscriptCommand.parseRead(badId).exceptionOrNull()
                as AntigravityTranscriptErrorException).error,
        )
        val noEnd = "@whistl-antigravity 1\n@file direct\n@size 1\n@start 0\n@data\n\n"
        assertEquals(
            AntigravityTranscriptError.Malformed,
            (AntigravityTranscriptCommand.parseRead(noEnd).exceptionOrNull()
                as AntigravityTranscriptErrorException).error,
        )
    }
}
