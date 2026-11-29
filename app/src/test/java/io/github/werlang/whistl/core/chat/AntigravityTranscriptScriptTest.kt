package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.support.AntigravityStore
import io.github.werlang.whistl.support.Fixtures
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Runs the real `app/src/main/assets/chat/antigravity-transcript.sh` against a synthetic
 * `$HOME/.gemini/antigravity-cli/brain` tree, with the production argv builders and parsers (SPEC §2.5). No transcript
 * from this machine is read or copied.
 */
class AntigravityTranscriptScriptTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var brain: File
    private lateinit var store: AntigravityStore
    private val uuid = "01a2b3c4-0000-7000-8000-000000000001"
    private val other = "01a2b3c4-0000-7000-8000-000000000002"
    private val third = "01a2b3c4-0000-7000-8000-000000000003"
    private val cwd = "/home/u/project"

    @Before
    fun setUp() {
        assumeTrue("POSIX base64/head/tail are needed for the filesystem tests", available())
        home = temp.newFolder("home")
        brain = File(home, ".gemini/antigravity-cli/brain")
        brain.mkdirs()
        store = AntigravityStore(home)
    }

    /** Creates the synthetic summaries database; the metadata fallback is skipped when python3 is unavailable. */
    private fun metadata(vararg rows: AntigravityStore.Row) {
        assumeTrue("python3 with sqlite3 is needed for the metadata fallback", AntigravityStore.available())
        store.create(*rows)
    }

    /** A `file:` URI for [path], as Antigravity writes it into `workspace_uris`. */
    private fun uri(path: String = cwd): String = File(path).toURI().toString()

    private fun script(): String =
        File(Fixtures.repoRoot(), "app/src/main/assets/${AntigravityTranscriptCommand.ASSET_PATH}").readText()

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun transcript(
        id: String = uuid,
        name: String = "transcript_full.jsonl",
        body: String = """{"type":"USER_INPUT","content":"hello","source":"USER_EXPLICIT","status":"DONE","step_index":0}""" + "\n",
    ): File {
        val file = File(brain, "$id/.system_generated/logs/$name")
        file.parentFile?.mkdirs()
        file.writeText(body)
        return file
    }

    private fun toolCallLine(directory: String = cwd): String =
        """{"type":"PLANNER_RESPONSE","content":"","source":"MODEL","status":"DONE","step_index":0,"tool_calls":[{"name":"run_command","args":{"CommandLine":"pwd","Cwd":${jsonString(directory)}}}]}""" + "\n"

    private fun userLine(text: String): String =
        """{"type":"USER_INPUT","content":"$text"}""" + "\n"

    private fun execute(
        argv: List<String>,
        environment: Map<String, String> = emptyMap(),
        expectedCode: Int? = 0,
    ): Int {
        val builder = ProcessBuilder(argv)
        val env = builder.environment()
        env["HOME"] = home.absolutePath
        environment.forEach { (key, value) -> env[key] = value }
        val process = builder.start()
        val stdout = process.inputStream.use { it.readBytes() }
        val stderr = process.errorStream.use { it.readBytes() }
        val finished = process.waitFor(20, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        val code = if (finished) process.exitValue() else 124
        lastStdout = stdout.toString(Charsets.UTF_8)
        if (expectedCode != null) {
            assertEquals("command failed; stderr=${stderr.toString(Charsets.UTF_8)}", expectedCode, code)
        }
        return code
    }

    private var lastStdout: String = ""

    private fun locate(
        cwd: String = this.cwd,
        createdMs: Long = 0L,
        hint: String? = null,
        hintInitial: Boolean = false,
        pid: String? = null,
        maxCandidates: Int = AntigravityTranscriptCommand.DEFAULT_MAX_CANDIDATES,
        current: String? = null,
    ): AntigravityLocateFrame {
        execute(
            AntigravityTranscriptCommand.locateArgv(
                script(),
                AntigravityLocateRequest(
                    cwd = cwd,
                    createdMs = createdMs,
                    sessionHint = hint,
                    sessionHintFromInitial = hintInitial,
                    pid = pid,
                    currentRelPath = current,
                    maxCandidates = maxCandidates,
                ),
            ),
        )
        return AntigravityTranscriptCommand.parseLocate(lastStdout).getOrThrow()
    }

    private fun read(
        rel: String,
        offset: Long = -1L,
        maxBytes: Int = AntigravityTranscriptCommand.MAX_BYTES,
        endOffset: Long? = null,
    ): AntigravityTranscriptFrame {
        execute(AntigravityTranscriptCommand.readArgv(script(), AntigravityReadRequest(rel, offset, maxBytes, endOffset)))
        return AntigravityTranscriptCommand.parseRead(lastStdout).getOrThrow()
    }

    /** Locates with a PATH that has the POSIX tools but no `python3`. */
    private fun executeWithPath(bin: File, hint: String?): AntigravityLocateFrame {
        execute(
            AntigravityTranscriptCommand.locateArgv(
                script(),
                AntigravityLocateRequest(cwd = cwd, createdMs = 0L, sessionHint = hint),
            ),
            mapOf("PATH" to bin.absolutePath),
        )
        return AntigravityTranscriptCommand.parseLocate(lastStdout).getOrThrow()
    }

    /** Reads with the same `python3`-free PATH used by [executeWithPath]. */
    private fun readWithPath(bin: File, rel: String): AntigravityTranscriptFrame {
        execute(
            AntigravityTranscriptCommand.readArgv(
                script(),
                AntigravityReadRequest(relPath = rel, offset = -1L, maxBytes = 4096),
            ),
            mapOf("PATH" to bin.absolutePath),
        )
        return AntigravityTranscriptCommand.parseRead(lastStdout).getOrThrow()
    }

    /**
     * Finds [name] where this host really keeps it, checking that the file is executable before it is linked into a
     * restricted fixture PATH. Linux usually merges `/usr/bin` into `/bin`, while macOS keeps BSD utilities such as
     * `base64`, `head`, `tail`, `wc` and `stat` under `/usr/bin`; a hard-coded `/bin` link would dangle there.
     */
    private fun hostExecutable(name: String): File {
        val directories = System.getenv("PATH").orEmpty()
            .split(File.pathSeparator)
            .filter { it.isNotEmpty() }
            .plus(listOf("/usr/bin", "/bin"))
            .distinct()
        return directories.asSequence()
            .map { File(it, name) }
            .firstOrNull { it.isFile && it.canExecute() }
            ?: error("no executable $name on PATH, /usr/bin or /bin")
    }

    @Test
    fun anExplicitSessionHintOutranksTheMetadataFallback() {
        val wanted = transcript()
        transcript(other, body = toolCallLine())

        val frame = locate(hint = uuid)

        assertEquals(1, frame.candidates.size)
        assertEquals(wanted.absolutePath, File(brain, frame.candidates.single().relPath).absolutePath)
        assertTrue(frame.candidates.single().hinted)
        assertFalse(frame.candidates.single().openByPid)
    }

    @Test
    fun theMetadataFallbackOnlyReturnsARootConversationWhoseWorkspaceUriMatchesExactly() {
        val wanted = transcript(body = userLine("metadata proof"))
        transcript(third, body = userLine("nested"))
        transcript(other, body = toolCallLine("/home/u/other"))
        metadata(
            AntigravityStore.Row(uuid, listOf(uri())),
            AntigravityStore.Row(third, listOf(uri()), parent = uuid),
            AntigravityStore.Row(other, listOf(uri(cwd + "-archive"))),
        )

        val frame = locate()

        assertEquals(1, frame.candidates.size)
        assertEquals(wanted.absolutePath, File(brain, frame.candidates.single().relPath).absolutePath)
        assertTrue(frame.candidates.single().cwdProven)
        assertFalse(frame.candidates.any { it.sessionId == third })
        assertFalse(frame.candidates.any { it.sessionId == other })
    }

    @Test
    fun aTranscriptOlderThanTheTerminalIsNotAdoptedByTheFallback() {
        transcript()
        metadata(AntigravityStore.Row(uuid, listOf(uri())))

        val frame = locate(createdMs = System.currentTimeMillis() + 60_000L)

        assertTrue(frame.candidates.isEmpty())
    }

    @Test
    fun theFullTranscriptIsPreferredOverTheCompressedOne() {
        transcript(name = "transcript.jsonl")
        val full = transcript()
        metadata(AntigravityStore.Row(uuid, listOf(uri())))

        val frame = locate()

        assertEquals(1, frame.candidates.size)
        assertEquals(full.absolutePath, File(brain, frame.candidates.single().relPath).absolutePath)
        assertTrue(frame.candidates.single().relPath.endsWith("/transcript_full.jsonl"))
    }

    @Test
    fun theMetadataFallbackWithoutPythonStillLeavesTheHintAndReadPathsWorking() {
        val wanted = transcript()
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val bin = temp.newFolder("bin")
        listOf("sh", "base64", "head", "tail", "wc", "stat").forEach { name ->
            java.nio.file.Files.createSymbolicLink(File(bin, name).toPath(), hostExecutable(name).toPath())
        }

        val frame = executeWithPath(bin, hint = uuid)
        val readFrame = readWithPath(bin, "$uuid/.system_generated/logs/transcript_full.jsonl")

        assertEquals(1, frame.candidates.size)
        assertEquals(wanted.absolutePath, File(brain, frame.candidates.single().relPath).absolutePath)
        assertTrue(frame.candidates.single().hinted)
        assertTrue(readFrame.filePresent)
        assertTrue(readFrame.data.isNotEmpty())
    }

    @Test
    fun thePidOpenPresenceLockIsDiscoveredBeforeTheMetadataFallback() {
        transcript(body = toolCallLine())
        val lock = File(home, ".gemini/antigravity-cli/presence/$uuid.lock")
        lock.parentFile?.mkdirs()
        lock.writeText("")
        val pidFile = File(temp.newFolder("holder"), "pid")
        val holder = ProcessBuilder(
            "sh",
            "-c",
            "echo \$\$ > \"\$1\"; exec 3<\"\$2\"; sleep 30",
            "sh",
            pidFile.absolutePath,
            lock.absolutePath,
        ).start()
        try {
            val pid = waitForPid(pidFile)
            assumeTrue("/proc is needed for the descriptor hint", pid != null)
            val holderPid = pid ?: return
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/$holderPid/fd").isDirectory)
            assertTrue("the holder did not open the presence lock", waitForOpen(holderPid, lock))

            val frame = locate(pid = holderPid.toString())

            assertEquals(1, frame.candidates.size)
            assertTrue(frame.candidates.single().openByPid)
            assertEquals(uuid, frame.candidates.single().sessionId)
        } finally {
            holder.destroyForcibly()
        }
    }

    @Test
    fun theCurrentTranscriptIsReturnedEvenWhenNoCwdMatchesAnyMore() {
        val wanted = transcript(body = """{"type":"USER_INPUT","content":"hello"}""" + "\n")
        val rel = wanted.absolutePath.substring(brain.absolutePath.length + 1)

        val frame = locate(cwd = "/nowhere/else", current = rel)

        assertEquals(1, frame.candidates.size)
        assertEquals(rel, frame.candidates.single().relPath)
        assertFalse(frame.candidates.single().cwdProven)
    }

    @Test
    fun aLiveDescriptorOutranksAResumeHintFromTheProcessStart() {
        val wanted = transcript(body = userLine("hint"))
        val opened = transcript(other, body = userLine("opened"))
        val lock = File(home, ".gemini/antigravity-cli/presence/$other.lock")
        lock.parentFile?.mkdirs()
        lock.writeText("")
        val holder = holdOpen(lock) ?: return

        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the presence lock", waitForOpen(holder.pid, lock))

            val byInitial = locate(hint = uuid, hintInitial = true, pid = holder.pid.toString())
            val byForeground = locate(hint = uuid, hintInitial = false, pid = holder.pid.toString())
            val withoutDescriptor = locate(hint = uuid)

            assertEquals(opened.absolutePath, File(brain, byInitial.candidates.single().relPath).absolutePath)
            assertTrue(byInitial.candidates.single().openByPid)
            assertEquals(opened.absolutePath, File(brain, byForeground.candidates.single().relPath).absolutePath)
            assertTrue(byForeground.candidates.single().openByPid)
            assertEquals(wanted.absolutePath, File(brain, withoutDescriptor.candidates.single().relPath).absolutePath)
            assertTrue(withoutDescriptor.candidates.single().hinted)
        } finally {
            holder.close()
        }
    }

    @Test
    fun aStrongHintWithoutATranscriptWaitsForThatSessionInsteadOfTheMetadataProof() {
        transcript(body = userLine("cwd candidate"))
        metadata(AntigravityStore.Row(uuid, listOf(uri())))

        val frame = locate(hint = other)

        assertEquals(1, frame.candidates.size)
        assertEquals(other, frame.candidates.single().sessionId)
        assertTrue(frame.candidates.single().hinted)
        assertEquals(0L, frame.candidates.single().size)
    }

    @Test
    fun aWeakHintWithoutATranscriptStillReachesTheMetadataProof() {
        transcript(body = userLine("cwd candidate"))
        metadata(AntigravityStore.Row(uuid, listOf(uri())))

        val frame = locate(hint = other, hintInitial = true)

        assertEquals(1, frame.candidates.size)
        assertEquals(uuid, frame.candidates.single().sessionId)
        assertTrue(frame.candidates.single().cwdProven)
    }

    @Test
    fun anUnrelatedPresenceLockOutsideTheStoreIsIgnored() {
        transcript(body = userLine("cwd candidate"))
        metadata(AntigravityStore.Row(uuid, listOf(uri())))
        val foreign = File(home, "foreign/presence/$other.lock")
        foreign.parentFile?.mkdirs()
        foreign.writeText("")
        val holder = holdOpen(foreign) ?: return

        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the foreign lock", waitForOpen(holder.pid, foreign))

            val frame = locate(pid = holder.pid.toString())

            assertEquals(1, frame.candidates.size)
            assertEquals(uuid, frame.candidates.single().sessionId)
            assertTrue(frame.candidates.single().cwdProven)
        } finally {
            holder.close()
        }
    }

    @Test
    fun aPresenceLockOutranksAConversationDatabaseDescriptor() {
        transcript(body = userLine("presence"))
        transcript(other, body = userLine("database"))
        val presence = File(home, ".gemini/antigravity-cli/presence/$uuid.lock")
        presence.parentFile?.mkdirs()
        presence.writeText("")
        val database = File(home, ".gemini/antigravity-cli/conversations/$other.db")
        database.parentFile?.mkdirs()
        database.writeText("")
        val holder = holdOpen(database, presence) ?: return

        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the descriptors", waitForOpen(holder.pid, database) && waitForOpen(holder.pid, presence))

            val frame = locate(pid = holder.pid.toString())

            assertEquals(1, frame.candidates.size)
            assertEquals(uuid, frame.candidates.single().sessionId)
            assertTrue(frame.candidates.single().openByPid)
        } finally {
            holder.close()
        }
    }

    @Test
    fun twoConcurrentPresenceLocksAreAmbiguousInsteadOfPickingTheFirstGlob() {
        transcript(body = userLine("one"))
        transcript(other, body = userLine("two"))
        val first = File(home, ".gemini/antigravity-cli/presence/$uuid.lock")
        val second = File(home, ".gemini/antigravity-cli/presence/$other.lock")
        first.parentFile?.mkdirs()
        first.writeText("")
        second.writeText("")
        val holder = holdOpen(first, second) ?: return

        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the locks", waitForOpen(holder.pid, first) && waitForOpen(holder.pid, second))

            val frame = locate(pid = holder.pid.toString())
            val choice = AntigravitySessionLocator.choose(
                candidates = frame.candidates,
                createdMs = 0L,
                current = null,
                sessionHint = null,
            )

            assertEquals(2, frame.candidates.count { it.openByPid })
            assertEquals(AntigravityLocation.Ambiguous, choice)
        } finally {
            holder.close()
        }
    }

    @Test
    fun anEmptyCwdStillLocatesByHintAndByThePidDescriptor() {
        val wanted = transcript()
        val byHint = locate(cwd = "", hint = uuid)

        assertEquals(wanted.absolutePath, File(brain, byHint.candidates.single().relPath).absolutePath)
        assertTrue(byHint.candidates.single().hinted)

        val database = File(home, ".gemini/antigravity-cli/conversations/$uuid.db")
        database.parentFile?.mkdirs()
        database.writeText("")
        val holder = holdOpen(database) ?: return
        try {
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/${holder.pid}/fd").isDirectory)
            assertTrue("the holder did not open the database", waitForOpen(holder.pid, database))
            val byPid = locate(cwd = "", pid = holder.pid.toString())

            assertEquals(1, byPid.candidates.size)
            assertTrue(byPid.candidates.single().openByPid)
            assertEquals(uuid, byPid.candidates.single().sessionId)
        } finally {
            holder.close()
        }
    }

    @Test
    fun theCurrentPathUpgradesACompressedTranscriptToFullWithoutHintDescriptorOrCwd() {
        val compressed = transcript(name = "transcript.jsonl")
        val compressedRel = compressed.absolutePath.substring(brain.absolutePath.length + 1)
        val full = transcript()

        val frame = locate(cwd = "", current = compressedRel)

        assertEquals(1, frame.candidates.size)
        assertEquals(full.absolutePath, File(brain, frame.candidates.single().relPath).absolutePath)
        assertTrue(frame.candidates.single().relPath.endsWith("/transcript_full.jsonl"))
    }

    @Test
    fun aTailReadReturnsTheSizeTheFileIdAndABoundedWindow() {
        val body = buildString {
            repeat(100) { append("""{"type":"USER_INPUT","content":"line-$it"}""").append('\n') }
        }
        val file = transcript(body = body)

        val frame = read("$uuid/.system_generated/logs/transcript_full.jsonl", maxBytes = 100)

        assertEquals(file.length(), frame.size)
        assertTrue(frame.filePresent)
        assertNotNull(frame.fileId)
        assertTrue(frame.start > 0L)
        assertTrue(frame.data.size in 99..102)
    }

    @Test
    fun aBackwardPageStopsAtTheRequestedEndOffsetAndAPartialLineStaysPending() {
        transcript(body = "one\ntwo")
        val rel = "$uuid/.system_generated/logs/transcript_full.jsonl"

        val page = read(rel, offset = 0L, maxBytes = 100, endOffset = 4L)
        assertEquals(0L, page.start)
        assertEquals("one\n", page.data.toString(Charsets.UTF_8))

        val tail = read(rel)
        val chunk = splitTranscriptLines(tail.start, tail.data, dropLeadingPartial = tail.start > 0L)
        assertEquals(listOf("one"), chunk.lines.map { it.text })
        assertEquals(tail.size - 3L, chunk.cursor)
    }

    @Test
    fun aMissingFileIsReportedWithoutFailing() {
        val frame = read("$uuid/.system_generated/logs/transcript.jsonl")
        assertFalse(frame.filePresent)
        assertEquals(0L, frame.size)
    }

    @Test
    fun theCommandWritesNothingOnTheMachine() {
        transcript(body = toolCallLine())
        val root = File(home, ".gemini/antigravity-cli")
        val before = root.walkTopDown().map { it.absolutePath }.toSet()

        locate()

        assertEquals(before, root.walkTopDown().map { it.absolutePath }.toSet())
    }

    @Test
    fun noHomeAndNoBase64AreFixedErrors() {
        val builder = ProcessBuilder(
            AntigravityTranscriptCommand.locateArgv(script(), AntigravityLocateRequest(cwd = cwd, createdMs = 0L)),
        )
        builder.environment().remove("HOME")
        val process = builder.start()
        val stdout = process.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        process.waitFor(20, TimeUnit.SECONDS)
        assertEquals(
            AntigravityTranscriptError.NoHome,
            (AntigravityTranscriptCommand.parseLocate(stdout).exceptionOrNull() as AntigravityTranscriptErrorException).error,
        )

        val emptyPath = temp.newFolder("empty-path")
        java.nio.file.Files.createSymbolicLink(File(emptyPath, "sh").toPath(), hostExecutable("sh").toPath())
        val code = execute(
            AntigravityTranscriptCommand.locateArgv(script(), AntigravityLocateRequest(cwd = cwd, createdMs = 0L)),
            mapOf("PATH" to emptyPath.absolutePath),
            expectedCode = null,
        )
        assertEquals(3, code)
        assertEquals(
            AntigravityTranscriptError.NoBase64,
            (AntigravityTranscriptCommand.parseLocate(lastStdout).exceptionOrNull()
                as AntigravityTranscriptErrorException).error,
        )
    }

    /** A shell that keeps [files] open on descriptors 3..n, so `/proc/<pid>/fd` can name them. */
    private class Holder(val process: Process, val pid: Long) : AutoCloseable {
        override fun close() {
            process.destroyForcibly()
        }
    }

    /** Starts a holder for [files] and waits for its PID, or returns `null` when the fixture cannot start. */
    private fun holdOpen(vararg files: File): Holder? {
        if (files.isEmpty()) return null
        val pidFile = File(temp.newFolder("holder"), "pid")
        val command = buildString {
            append("echo \$\$ > \"\$1\"; ")
            files.indices.forEach { index ->
                append("exec ${index + 3}<\"\$${index + 2}\"; ")
            }
            append("sleep 30")
        }
        val argv = mutableListOf("sh", "-c", command, "sh", pidFile.absolutePath)
        files.forEach { argv += it.absolutePath }
        val process = ProcessBuilder(argv).start()
        val pid = waitForPid(pidFile)
        if (pid == null) {
            process.destroyForcibly()
            return null
        }
        return Holder(process, pid)
    }

    /** Waits for the holder shell to write its own PID, so the test needs no JVM-only `Process.pid()` API. */
    private fun waitForPid(file: File): Long? {
        repeat(200) {
            val pid = try {
                file.readText().trim().toLongOrNull()
            } catch (e: Exception) {
                null
            }
            if (pid != null && pid > 0L) return pid
            Thread.sleep(10L)
        }
        return null
    }

    /** Waits for the holder shell to open [file] on a descriptor so `/proc/<pid>/fd` can name it. */
    private fun waitForOpen(pid: Long, file: File): Boolean {
        val directory = File("/proc/$pid/fd")
        repeat(200) {
            val open = directory.listFiles()?.any { descriptor ->
                try {
                    descriptor.canonicalFile == file.canonicalFile
                } catch (e: Exception) {
                    false
                }
            } == true
            if (open) return true
            Thread.sleep(10L)
        }
        return false
    }

    private companion object {
        fun available(): Boolean = try {
            val process = ProcessBuilder(
                "sh",
                "-c",
                "command -v base64 >/dev/null && command -v tail >/dev/null && command -v head >/dev/null && " +
                    "command -v grep >/dev/null && command -v sed >/dev/null && command -v stat >/dev/null && " +
                    "command -v wc >/dev/null && command -v ls >/dev/null",
            ).redirectErrorStream(true).start()
            process.inputStream.readBytes()
            process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
        } catch (e: Exception) {
            false
        }
    }
}
