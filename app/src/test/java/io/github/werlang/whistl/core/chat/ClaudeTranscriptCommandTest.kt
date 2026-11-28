package io.github.werlang.whistl.core.chat

import java.util.Base64
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixed transcript command's argv validation and frame parser, plus the session-path rules (SPEC §2.5). Everything
 * here is synthetic: the script itself is covered by the filesystem reader test.
 */
class ClaudeTranscriptCommandTest {

    private val script = "printf '@end\\n'"

    private fun request(
        pid: String = "4242",
        relPath: String? = "-home-u-project/sid1.jsonl",
        offset: Long = -1L,
        maxBytes: Int = ClaudeTranscriptCommand.MAX_BYTES,
        scanSid: String? = null,
        endOffset: Long? = null,
    ): ClaudeTranscriptRequest = ClaudeTranscriptRequest(pid, relPath, offset, maxBytes, scanSid, endOffset)

    private fun argv(request: ClaudeTranscriptRequest = request()): List<String> =
        ClaudeTranscriptCommand.argv(script, request)

    @Test
    fun argvPassesEveryValueAsAPositionalParameter() {
        val argv = argv(
            request(
                pid = "4242",
                relPath = "-home-u-project/sid1.jsonl",
                offset = 120,
                maxBytes = 1024,
                scanSid = "sid1",
                endOffset = 300,
            ),
        )

        assertEquals("sh", argv[0])
        assertEquals("-c", argv[1])
        assertEquals(script, argv[2])
        assertEquals("whistl-chat", argv[3])
        assertEquals("4242", argv[4])
        assertEquals("-home-u-project/sid1.jsonl", argv[5])
        assertEquals("120", argv[6])
        assertEquals("1024", argv[7])
        assertEquals("sid1", argv[8])
        assertEquals("300", argv[9])
    }

    /** The PID grammar is exactly `[1-9][0-9]{0,9}`. */
    @Test
    fun pidValidationAcceptsOnlyPositiveTenDigitDecimals() {
        listOf("0", "-1", "01", "12345678901", "abc", "", "12; rm -rf ~").forEach { pid ->
            assertThrows("pid '$pid'", IllegalArgumentException::class.java) { argv(request(pid = pid)) }
        }
        assertEquals("1", argv(request(pid = "1"))[4])
        assertEquals("4294967295", argv(request(pid = "4294967295"))[4])
    }

    /** The relative path must be exactly `<dir>/<sessionId>.jsonl`, with no traversal or extra separator. */
    @Test
    fun relPathValidationAcceptsOnlyOneSafeDirectoryAndSession() {
        listOf(
            "../sid.jsonl",
            "a/b/c.jsonl",
            "dir/.jsonl",
            "dir/x",
            "/abs/x.jsonl",
            "dir with space/x.jsonl",
            "dir/x y.jsonl",
            "dir\\x.jsonl",
        ).forEach { path ->
            assertThrows("relPath '$path'", IllegalArgumentException::class.java) { argv(request(relPath = path)) }
        }

        assertEquals("abc-DEF-123/session-1.jsonl", argv(request(relPath = "abc-DEF-123/session-1.jsonl"))[5])
        assertEquals("", argv(request(relPath = null))[5])
        assertEquals("", argv(request(relPath = ""))[5])
    }

    /** The directory and session id length limits are part of the path grammar. */
    @Test
    fun relPathLengthLimitsAreEnforced() {
        val longDir = "a".repeat(256)
        val longSid = "a".repeat(129)
        assertThrows(IllegalArgumentException::class.java) { argv(request(relPath = "$longDir/sid.jsonl")) }
        assertThrows(IllegalArgumentException::class.java) { argv(request(relPath = "dir/$longSid.jsonl")) }
        val longest = "a".repeat(255) + "/" + "a".repeat(128) + ".jsonl"
        assertEquals(longest, argv(request(relPath = longest))[5])
    }

    /** A scan session id uses the same grammar as a session id, and an empty one means no scan. */
    @Test
    fun scanSessionIdValidation() {
        listOf("../x", "a/b", "a b", "a".repeat(129)).forEach { sid ->
            assertThrows("scanSid '$sid'", IllegalArgumentException::class.java) { argv(request(scanSid = sid)) }
        }
        assertEquals("sid-1", argv(request(scanSid = "sid-1"))[8])
        assertEquals("", argv(request(scanSid = ""))[8])
        assertEquals("", argv(request(scanSid = null))[8])
    }

    /** `maxBytes` is clamped to 1..262144 and the offset must be -1 or non-negative. */
    @Test
    fun byteCapClampsAndOffsetBelowMinusOneIsRejected() {
        assertEquals("1", argv(request(maxBytes = 0))[7])
        assertEquals("1", argv(request(maxBytes = -500))[7])
        assertEquals("262144", argv(request(maxBytes = 300_000))[7])
        assertEquals("1234", argv(request(maxBytes = 1_234))[7])

        assertEquals("-1", argv(request(offset = -1))[6])
        assertEquals("0", argv(request(offset = 0))[6])
        assertThrows(IllegalArgumentException::class.java) { argv(request(offset = -2)) }
    }

    /** The optional backward-page end is the last positional parameter and is validated against the start. */
    @Test
    fun anEndOffsetIsOptionalAndMustNotPrecedeTheStart() {
        assertEquals("500", argv(request(offset = 100, endOffset = 500))[9])
        assertEquals("100", argv(request(offset = 100, endOffset = 100))[9])
        assertEquals(9, argv(request(offset = 100, endOffset = null)).size)
        assertThrows(IllegalArgumentException::class.java) { argv(request(offset = 100, endOffset = 99)) }
        assertThrows(IllegalArgumentException::class.java) { argv(request(offset = 100, endOffset = -1)) }
    }

    /** macOS `wc -c` pads its answer with spaces; the parser trims around the number. */
    @Test
    fun parseAcceptsAPaddedSizeLine() {
        val stdout = frameText(size = 119).replace("@size 119", "@size    119")

        val frame = ClaudeTranscriptCommand.parse(stdout) as ClaudeTranscriptFrame.Read

        assertEquals(119L, frame.size)
    }

    /** An unknown section is malformed, never silently accepted. */
    @Test
    fun anUnknownSectionIsNotPartOfTheFrame() {
        val stdout = frameText().replace("@end\n", "@id 12345\n@end\n")

        assertEquals(
            ClaudeTranscriptFrame.Error(ClaudeTranscriptError.Malformed),
            ClaudeTranscriptCommand.parse(stdout),
        )
    }

    /** A frame builder for parser cases. */
    private fun frameText(
        metadata: List<String>? = listOf("bWV0YQ=="),
        file: String = "@file direct",
        size: Long? = 4,
        start: Long? = 0,
        data: List<String>? = listOf("ZGF0YQ=="),
        end: Boolean = true,
    ): String = buildString {
        append("@whistl-chat 1\n")
        if (metadata == null) {
            append("@nometa\n")
        } else {
            append("@meta\n")
            metadata.forEach { append(it).append('\n') }
        }
        append(file).append('\n')
        size?.let { append("@size $it\n") }
        start?.let { append("@start $it\n") }
        if (data != null) {
            append("@data\n")
            data.forEach { append(it).append('\n') }
        }
        if (end) append("@end\n")
    }

    @Test
    fun parseReadsMetadataAndADataFrame() {
        val metadata = Base64.getEncoder().encodeToString("""{"sessionId":"sid1"}""".toByteArray())
        val data = Base64.getEncoder().encodeToString("line\n".toByteArray())
        val stdout = frameText(metadata = listOf(metadata), data = listOf(data), size = 5)

        val frame = ClaudeTranscriptCommand.parse(stdout) as ClaudeTranscriptFrame.Read

        assertEquals(ClaudeTranscriptFile.Direct, frame.file)
        assertEquals(5L, frame.size)
        assertEquals(0L, frame.start)
        assertEquals("line\n", String(frame.data, Charsets.UTF_8))
        assertEquals("""{"sessionId":"sid1"}""", String(frame.metadata ?: ByteArray(0), Charsets.UTF_8))
    }

    @Test
    fun parseReportsAFixedErrorAndNeverThrows() {
        val frame = ClaudeTranscriptCommand.parse("@whistl-chat 1\n@error nobase64\n@end")
        assertEquals(ClaudeTranscriptError.NoBase64, (frame as ClaudeTranscriptFrame.Error).error)
        assertTrue(ClaudeTranscriptCommand.parse("not a frame") is ClaudeTranscriptFrame.Error)
    }

    @Test
    fun parseAcceptsAFoundFallbackDirectory() {
        val frame = ClaudeTranscriptCommand.parse(
            frameText(file = "@file found -home-u-project", size = 0, data = emptyList()),
        ) as ClaudeTranscriptFrame.Read
        assertEquals(ClaudeTranscriptFile.Found("-home-u-project"), frame.file)
    }

    /** GNU base64 wraps at 76 columns and macOS does not; the parser accepts both. */
    @Test
    fun wrappedAndUnwrappedBase64DecodeToTheSameBytes() {
        val metadata = ByteArray(200) { (it % 251).toByte() }
        val data = "line one\nline two €\n".toByteArray(Charsets.UTF_8)
        val metadataB64 = Base64.getEncoder().encodeToString(metadata)
        val dataB64 = Base64.getEncoder().encodeToString(data)

        val wrapped = ClaudeTranscriptCommand.parse(
            frameText(metadata = metadataB64.chunked(76), data = dataB64.chunked(76), size = data.size.toLong()),
        ) as ClaudeTranscriptFrame.Read
        assertArrayEquals(metadata, wrapped.metadata)
        assertArrayEquals(data, wrapped.data)

        val unwrapped = ClaudeTranscriptCommand.parse(
            frameText(metadata = listOf(metadataB64), data = listOf(dataB64), size = data.size.toLong()),
        ) as ClaudeTranscriptFrame.Read
        assertArrayEquals(metadata, unwrapped.metadata)
        assertArrayEquals(data, unwrapped.data)
    }

    /** The metadata section may be absent; `@nometa` decodes to null bytes. */
    @Test
    fun aNoMetaSectionHasNullMetadata() {
        val frame = ClaudeTranscriptCommand.parse(frameText(metadata = null, size = 4)) as ClaudeTranscriptFrame.Read
        assertNull(frame.metadata)
        assertEquals(ClaudeTranscriptFile.Direct, frame.file)
        assertEquals(4L, frame.size)
        assertEquals(0L, frame.start)
        assertArrayEquals("data".toByteArray(), frame.data)
    }

    /** A missing file has no size, start or data and still parses. */
    @Test
    fun aMissingFileParsesWithoutSizeStartOrData() {
        val frame = ClaudeTranscriptCommand.parse(
            frameText(file = "@file missing", size = null, start = null, data = null),
        ) as ClaudeTranscriptFrame.Read

        assertEquals(ClaudeTranscriptFile.Missing, frame.file)
        assertEquals(0L, frame.size)
        assertEquals(0L, frame.start)
        assertArrayEquals(ByteArray(0), frame.data)
    }

    /** Garbage, a truncated frame, bad base64 and an unknown section are all Malformed, never an exception. */
    @Test
    fun garbageTruncationAndBadBase64AreMalformed() {
        val malformed = ClaudeTranscriptFrame.Error(ClaudeTranscriptError.Malformed)
        assertEquals(malformed, ClaudeTranscriptCommand.parse("not a frame\n"))
        assertEquals(malformed, ClaudeTranscriptCommand.parse(""))
        assertEquals(malformed, ClaudeTranscriptCommand.parse(frameText(end = false)))
        assertEquals(malformed, ClaudeTranscriptCommand.parse(frameText(metadata = listOf("@@@@"))))
        assertEquals(malformed, ClaudeTranscriptCommand.parse(frameText(file = "@file found bad/dir")))
        assertEquals(malformed, ClaudeTranscriptCommand.parse(frameText(file = "@file elsewhere")))
        assertEquals(malformed, ClaudeTranscriptCommand.parse(frameText() + "@unknown\n"))
    }

    /** A malformed metadata document makes the session unavailable, not the reader. */
    @Test
    fun sessionMetadataParsingIsLenientAboutUnknownKeysAndStrictAboutIds() {
        val valid = sessionMetadata("session-1", "/home/u/project")
        val session = ClaudeSession.parse(valid)
        assertEquals("session-1", session?.sessionId)
        assertEquals("/home/u/project", session?.cwd)
        assertEquals("-home-u-project", session?.projectDir)
        assertEquals("-home-u-project/session-1.jsonl", session?.relPath)

        assertNull(ClaudeSession.parse("not json".toByteArray()))
        assertNull(ClaudeSession.parse(null))
        assertNull(ClaudeSession.parse(ByteArray(0)))
        listOf("../x", "a/b", "a b", "", "a".repeat(129)).forEach { sid ->
            assertNull("sessionId '$sid'", ClaudeSession.parse(sessionMetadata(sid, "/tmp")))
        }
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        assertEquals(uuid, ClaudeSession.parse(sessionMetadata(uuid, "/tmp"))?.sessionId)
    }

    /** The project directory is exactly Claude Code's `replace(/[^a-zA-Z0-9]/g, "-")`. */
    @Test
    fun theProjectDirectoryMatchesClaudeCodesUtf16Rule() {
        val session = ClaudeSession.parse(
            """{"sessionId":"sid-1","cwd":"/home/João/ ação/🙂"}""".toByteArray(),
        )
        assertEquals("sid-1", session?.sessionId)
        assertEquals("-home-Jo-o--a--o---", session?.projectDir)

        assertEquals("-home-u-project", ClaudeSession.projectDir("/home/u/project"))
        assertEquals("-tmp-a-b-c-d", ClaudeSession.projectDir("/tmp/a b.c/d"))
        assertEquals("-", ClaudeSession.projectDir("日"))
        assertEquals("--", ClaudeSession.projectDir("🚀"))
        assertEquals("--", ClaudeSession.projectDir("日本"))
        assertEquals("abc123", ClaudeSession.projectDir("abc123"))
        assertNull(ClaudeSession.projectDir(""))
        assertNull(ClaudeSession.projectDir(null))
        assertNull(ClaudeSession.projectDir("a".repeat(256)))
        assertEquals(255, ClaudeSession.projectDir("a".repeat(255))?.length)
    }

    /** A session with no usable cwd has no direct path, so the scan can still find it. */
    @Test
    fun aSessionWithoutAUsableCwdHasNoRelPath() {
        val noCwd = ClaudeSession.parse("""{"sessionId":"sid"}""".toByteArray())
        assertEquals("sid", noCwd?.sessionId)
        assertNull(noCwd?.projectDir)
        assertNull(noCwd?.relPath)

        val tooLong = ClaudeSession.parse(sessionMetadata("sid", "a".repeat(256)))
        assertNull(tooLong?.projectDir)
        assertNull(tooLong?.relPath)
    }

    /** A Unicode cwd decodes as UTF-8 and sanitises one dash per UTF-16 unit. */
    @Test
    fun unicodeCwdDecodesAndSanitises() {
        val cwd = "/tmp/プロジェクト/café 🚀"
        val session = ClaudeSession.parse(sessionMetadata("sid", cwd))
        assertEquals(cwd, session?.cwd)
        assertEquals("-tmp-" + "-".repeat(7) + "caf" + "-".repeat(4), session?.projectDir)
        assertTrue(session?.relPath?.endsWith("/sid.jsonl") == true)
    }

    private fun sessionMetadata(sessionId: String, cwd: String?): ByteArray = buildJsonObject {
        put("pid", 4242)
        put("sessionId", sessionId)
        if (cwd != null) put("cwd", cwd)
        put("unknown", true)
    }.toString().toByteArray(Charsets.UTF_8)
}
