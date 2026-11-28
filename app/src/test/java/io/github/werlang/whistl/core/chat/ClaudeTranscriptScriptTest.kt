package io.github.werlang.whistl.core.chat

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Runs the real `app/src/main/assets/chat/claude-transcript.sh` against synthetic `.claude` files with `HOME` pointed at
 * a temporary folder (SPEC §2.5). The argv comes from the production [ClaudeTranscriptCommand.argv] and the output is
 * parsed by the production [ClaudeTranscriptCommand.parse], so this covers the script and the Kotlin contract together.
 */
class ClaudeTranscriptScriptTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private val pid = "4242"
    private val sid = "sid-1"
    private val cwd = "/home/u/project"

    @Before
    fun setUp() {
        assumeTrue("sh is needed to run the transcript command", shAvailable())
        home = temp.newFolder("home")
        File(home, ".claude/sessions").mkdirs()
        File(home, ".claude/projects").mkdirs()
    }

    /** The real asset, from the module directory or the repository root. */
    private fun script(): String {
        val candidates = listOf(
            File("src/main/assets/chat/claude-transcript.sh"),
            File("app/src/main/assets/chat/claude-transcript.sh"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("claude-transcript.sh not found at ${candidates.joinToString { it.absolutePath }}")
        return file.readText()
    }

    /** Runs one request on this host and parses its stdout with the production parser. */
    private fun execute(request: ClaudeTranscriptRequest): ClaudeTranscriptFrame.Read {
        val argv = ClaudeTranscriptCommand.argv(script(), request)
        val process = ProcessBuilder(argv)
            .apply { environment()["HOME"] = home.absolutePath }
            .start()
        val stdout = process.inputStream.use { it.readBytes() }
        val stderr = process.errorStream.use { it.readBytes() }
        val finished = process.waitFor(20, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        val code = if (finished) process.exitValue() else 124
        assertEquals("command failed; stderr=${stderr.toString(Charsets.UTF_8)}", 0, code)
        val output = stdout.toString(Charsets.UTF_8)
        val frame = ClaudeTranscriptCommand.parse(output)
        assertTrue("output was not a read frame:\n$output", frame is ClaudeTranscriptFrame.Read)
        return frame as ClaudeTranscriptFrame.Read
    }

    private fun request(
        relPath: String? = null,
        offset: Long = -1L,
        maxBytes: Int = ClaudeTranscriptCommand.MAX_BYTES,
        scanSid: String? = null,
    ): ClaudeTranscriptRequest = ClaudeTranscriptRequest(
        pid = pid,
        relPath = relPath,
        offset = offset,
        maxBytes = maxBytes,
        scanSid = scanSid,
    )

    private fun writeSession(sessionId: String = sid, directory: String = cwd) {
        val file = File(home, ".claude/sessions/$pid.json")
        file.parentFile?.mkdirs()
        file.writeText(
            buildJsonObject {
                put("pid", pid.toLong())
                put("sessionId", sessionId)
                put("cwd", directory)
            }.toString(),
        )
    }

    private fun projectFile(directory: String, sessionId: String = sid): File {
        val file = File(File(File(home, ".claude/projects"), directory), "$sessionId.jsonl")
        file.parentFile?.mkdirs()
        return file
    }

    private fun directFile(sessionId: String = sid, directory: String = cwd): File =
        projectFile(ClaudeSession.projectDir(directory) ?: error("no project directory"), sessionId)

    private fun readSession(): ClaudeSession {
        val frame = execute(request())
        return ClaudeSession.parse(frame.metadata) ?: error("session metadata did not parse")
    }

    private fun userLine(text: String): String = """{"type":"user","message":{"content":"$text"}}"""

    /** Runs one request and returns its stdout without parsing, for assertions about the frame itself. */
    private fun rawOutput(request: ClaudeTranscriptRequest, extraPath: String? = null): String {
        val argv = ClaudeTranscriptCommand.argv(script(), request)
        val builder = ProcessBuilder(argv)
        val environment = builder.environment()
        environment["HOME"] = home.absolutePath
        if (extraPath != null) {
            environment["PATH"] = "$extraPath:" + (environment["PATH"] ?: "/usr/bin:/bin")
        }
        val process = builder.start()
        val stdout = process.inputStream.use { it.readBytes() }
        val stderr = process.errorStream.use { it.readBytes() }
        val finished = process.waitFor(20, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        val code = if (finished) process.exitValue() else 124
        assertEquals("command failed; stderr=${stderr.toString(Charsets.UTF_8)}", 0, code)
        return stdout.toString(Charsets.UTF_8)
    }

    private fun texts(chunk: ClaudeTranscriptLines): List<String> = chunk.lines.map { it.bytes.toString(Charsets.UTF_8) }

    /** A tail read starts at `size - maxBytes`, and the line helper drops the partial line it lands in. */
    @Test
    fun aTailReadStartsAtTheBoundedWindowAndDropsTheLeadingPartialLine() {
        writeSession()
        // Every line is 20 bytes plus '\n', so size - 100 always lands inside a line (840 - 100 = 740; 740 % 21 = 5).
        val content = buildString {
            repeat(40) { index -> append("line-${index.toString().padStart(3, '0')}-" + "x".repeat(11)).append('\n') }
        }
        val file = directFile()
        file.writeText(content)

        val frame = execute(request(relPath = readSession().relPath, maxBytes = 100))

        assertEquals(file.length(), frame.size)
        // A mid-line tail window starts exactly at size - maxBytes; the line helper drops the partial prefix.
        assertEquals(file.length() - 100, frame.start)
        assertEquals(100, frame.data.size)
        assertEquals(ClaudeTranscriptFile.Direct, frame.file)

        val firstLineStart = content.indexOf('\n', frame.start.toInt()) + 1
        assertTrue("the window must start inside a line", firstLineStart.toLong() > frame.start)
        val chunk = splitTranscriptLines(frame.start, frame.data, dropLeadingPartial = true)
        assertEquals(firstLineStart.toLong(), chunk.lines.first().offset)
        val firstLineEnd = content.indexOf('\n', firstLineStart)
        assertEquals(content.substring(firstLineStart, firstLineEnd), texts(chunk).first())
    }

    /** Appending exactly one line makes the next increment from the cursor return exactly that line. */
    @Test
    fun anIncrementFromTheCursorReturnsExactlyTheAppendedLine() {
        writeSession()
        val file = directFile()
        file.writeText(userLine("one") + "\n" + userLine("two") + "\n")
        val relPath = readSession().relPath

        val first = execute(request(relPath = relPath))
        val firstChunk = splitTranscriptLines(first.start, first.data, dropLeadingPartial = first.start > 0)
        val cursor = firstChunk.cursor
        assertEquals(first.size, cursor)

        file.appendText(userLine("three") + "\n")
        val next = execute(request(relPath = relPath, offset = cursor))

        assertEquals(cursor, next.start)
        val nextChunk = splitTranscriptLines(next.start, next.data, dropLeadingPartial = false)
        assertEquals(listOf(userLine("three")), texts(nextChunk))
        assertEquals(file.length(), nextChunk.cursor)
    }

    /** A last line without `\n` stays pending with the cursor unchanged, then arrives once completed. */
    @Test
    fun aPartialLastLineStaysPendingUntilItIsCompleted() {
        writeSession()
        val file = directFile()
        file.writeText("one\ntwo")
        val relPath = readSession().relPath

        val first = execute(request(relPath = relPath))
        val firstChunk = splitTranscriptLines(first.start, first.data, dropLeadingPartial = first.start > 0)
        assertEquals(listOf("one"), texts(firstChunk))
        val pending = firstChunk.cursor
        assertEquals(4L, pending)

        val partial = execute(request(relPath = relPath, offset = pending))
        val partialChunk = splitTranscriptLines(partial.start, partial.data, dropLeadingPartial = false)
        assertTrue(partialChunk.lines.isEmpty())
        assertEquals(pending, partialChunk.cursor)

        file.appendText("\n")
        val completed = execute(request(relPath = relPath, offset = partialChunk.cursor))
        val completedChunk = splitTranscriptLines(completed.start, completed.data, dropLeadingPartial = false)
        assertEquals(listOf("two"), texts(completedChunk))
        assertEquals(8L, completedChunk.cursor)
    }

    /** Metadata exists but the JSONL file does not yet: the command reports a missing file, not an error. */
    @Test
    fun metadataWithoutAJsonlFileReportsMissing() {
        writeSession()
        val relPath = readSession().relPath

        val frame = execute(request(relPath = relPath))

        assertEquals(ClaudeTranscriptFile.Missing, frame.file)
        assertNotNull(frame.metadata)
        assertEquals(sid, ClaudeSession.parse(frame.metadata)?.sessionId)
        assertEquals(0L, frame.size)
        assertEquals(0L, frame.start)
        assertTrue(frame.data.isEmpty())
    }

    /** No session metadata file: the command says nometa and still reports the missing file. */
    @Test
    fun noMetadataReportsNoMeta() {
        val frame = execute(request())

        assertNull(frame.metadata)
        assertEquals(ClaudeTranscriptFile.Missing, frame.file)
        assertTrue(frame.data.isEmpty())
    }

    /** A new session id is exposed even when the old reader cursor would still be valid in the new, larger file. */
    @Test
    fun aSessionSwitchExposesTheNewSessionIdAndReadsItsTail() {
        writeSession(sessionId = "sid-1")
        val firstFile = directFile(sessionId = "sid-1")
        firstFile.writeText(userLine("old session") + "\n")
        val old = readSession()
        val oldFrame = execute(request(relPath = old.relPath))
        val oldCursor = splitTranscriptLines(oldFrame.start, oldFrame.data, dropLeadingPartial = oldFrame.start > 0).cursor

        writeSession(sessionId = "sid-2")
        val secondFile = projectFile(ClaudeSession.projectDir(cwd)!!, "sid-2")
        secondFile.writeText(buildString { repeat(100) { append(userLine("new session $it")).append('\n') } })
        assertTrue("the new file must be larger than the old cursor", secondFile.length() > oldCursor)

        val fresh = readSession()
        assertEquals("sid-2", fresh.sessionId)
        assertNotEquals(old.sessionId, fresh.sessionId)

        val tail = execute(request(relPath = fresh.relPath))
        val chunk = splitTranscriptLines(tail.start, tail.data, dropLeadingPartial = tail.start > 0)
        assertEquals(userLine("new session 99"), texts(chunk).last())
        assertEquals(secondFile.length(), tail.size)
    }

    /** A file only under another project directory is found by the scan, and its relative path then reads directly. */
    @Test
    fun theScanFindsAFileUnderAnotherProjectDirectoryAndTheDirectPathThenWorks() {
        writeSession(directory = "/home/u/direct")
        val direct = ClaudeSession.projectDir("/home/u/direct")!!
        projectFile("other-project").writeText(userLine("from the scan") + "\n")

        val scanned = execute(request(relPath = "$direct/$sid.jsonl", scanSid = sid))
        assertEquals(ClaudeTranscriptFile.Found("other-project"), scanned.file)

        val directRequest = execute(request(relPath = "other-project/$sid.jsonl"))
        assertEquals(ClaudeTranscriptFile.Direct, directRequest.file)
        val chunk = splitTranscriptLines(directRequest.start, directRequest.data, dropLeadingPartial = false)
        assertEquals(listOf(userLine("from the scan")), texts(chunk))
    }

    /** A Unicode cwd decodes and sanitises to the directory Claude Code uses, including two dashes for the emoji. */
    @Test
    fun aUnicodeCwdDecodesAndFindsTheDirectFile() {
        val unicodeCwd = "/tmp/プロジェクト/café 🚀"
        val expectedDir = "-tmp-" + "-".repeat(7) + "caf" + "-".repeat(4)
        writeSession(directory = unicodeCwd)
        projectFile(expectedDir).writeText(userLine("unicode path") + "\n")

        val session = readSession()
        assertEquals(unicodeCwd, session.cwd)
        assertEquals(expectedDir, session.projectDir)
        assertEquals("$expectedDir/$sid.jsonl", session.relPath)

        val frame = execute(request(relPath = session.relPath))
        assertEquals(ClaudeTranscriptFile.Direct, frame.file)
        val chunk = splitTranscriptLines(frame.start, frame.data, dropLeadingPartial = false)
        assertEquals(listOf(userLine("unicode path")), texts(chunk))
    }

    /** A window that lands exactly on a line start still returns that first complete line. */
    @Test
    fun aTailWindowStartingExactlyAtALineStartKeepsItsFirstLine() {
        writeSession()
        val content = buildString {
            repeat(40) { index -> append("line-${index.toString().padStart(3, '0')}-" + "x".repeat(11)).append('\n') }
        }
        val file = directFile()
        file.writeText(content)
        val lineLength = 21
        val firstLineIndex = 30
        val maxBytes = content.length - firstLineIndex * lineLength
        assertEquals("the window must start exactly at a line start", 0, (file.length() - maxBytes) % lineLength)

        val frame = execute(request(relPath = readSession().relPath, maxBytes = maxBytes))
        val chunk = splitTranscriptLines(frame.start, frame.data, dropLeadingPartial = true)

        // The script moves the window one byte back onto the previous newline; the splitter then keeps line 30.
        assertEquals(firstLineIndex * lineLength - 1L, frame.start)
        assertEquals("line-030-" + "x".repeat(11), texts(chunk).first())
        assertEquals(10, chunk.lines.size)
    }

    /** No identity section: the frame carries only size and start for rotation detection. */
    @Test
    fun theFrameHasNoUnknownSection() {
        writeSession()
        directFile().writeText(userLine("no extra section") + "\n")

        val output = rawOutput(request(relPath = readSession().relPath))

        assertFalse(output.lineSequence().any { line -> line.startsWith("@id ") })
    }

    /** macOS `wc -c` pads its answer; the printed `@size` is still a bare number. */
    @Test
    fun theSizeLineHasNoPaddingEvenWhenWcPrintsSome() {
        writeSession()
        directFile().writeText(userLine("padded wc") + "\n")
        val realWc = listOf("/usr/bin/wc", "/bin/wc").firstOrNull { File(it).canExecute() }
        assumeTrue("no absolute wc to wrap on this host", realWc != null)
        val bin = temp.newFolder("padded-bin")
        File(bin, "wc").apply {
            writeText("#!/bin/sh\nout=\$($realWc \"\$@\")\nprintf '   %s\\n' \"\$out\"\n")
            setExecutable(true)
        }

        val output = rawOutput(request(relPath = readSession().relPath), extraPath = bin.absolutePath)
        val sizeLine = output.lineSequence().first { line -> line.startsWith("@size") }

        assertTrue("padded @size: [$sizeLine]", sizeLine.matches(Regex("@size [0-9]+")))
    }

    private companion object {
        /** Whether this host can run a POSIX `sh`; tests skip cleanly otherwise. */
        fun shAvailable(): Boolean = try {
            val process = ProcessBuilder("sh", "-c", "exit 0").start()
            process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
        } catch (e: Exception) {
            false
        }
    }
}
