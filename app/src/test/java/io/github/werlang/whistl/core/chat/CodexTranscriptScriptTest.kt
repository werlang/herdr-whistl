package io.github.werlang.whistl.core.chat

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
 * Runs the real `app/src/main/assets/chat/codex-transcript.sh` against synthetic `$CODEX_HOME/sessions` trees, with the
 * production argv builders and parsers (SPEC §2.5). No rollout from this machine is read or copied.
 */
class CodexTranscriptScriptTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var codexHome: File
    private val uuid = "01a2b3c4-0000-7000-8000-000000000001"
    private val cwd = "/home/u/project"

    @Before
    fun setUp() {
        assumeTrue("POSIX base64/head/tail are needed for the filesystem tests", available())
        home = temp.newFolder("home")
        codexHome = File(home, ".codex")
        File(codexHome, "sessions").mkdirs()
    }

    private fun script(): String =
        File(Fixtures.repoRoot(), "app/src/main/assets/${CodexTranscriptCommand.ASSET_PATH}").readText()

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun meta(id: String = uuid, directory: String = cwd): String =
        """{"timestamp":"2026-11-29T10:00:00Z","type":"session_meta","payload":{"id":"$id","session_id":"$id","timestamp":"2026-11-29T10:00:00Z","cwd":${jsonString(directory)},"source":"cli","thread_source":"user"}}"""

    /** The same metadata with spaces after the JSON separators, as some writers and tools produce it. */
    private fun spacedMeta(id: String = uuid, directory: String = cwd): String =
        """{"timestamp": "2026-11-29T10:00:00Z", "type": "session_meta", "payload": {"id": "$id", "session_id": "$id", "timestamp": "2026-11-29T10:00:00Z", "cwd": ${jsonString(directory)}, "source": "cli", "thread_source": "user"}}"""

    private fun childMeta(id: String, parent: String = uuid): String =
        """{"type":"session_meta","payload":{"id":"$id","cwd":${jsonString(cwd)},"source":{"subagent":{}},"parent_thread_id":"$parent"}}"""

    /** A non-interactive `codex exec` run: its originator is `codex_exec` and its `source` is the string `"exec"`. */
    private fun execMeta(id: String, directory: String = cwd): String =
        """{"timestamp":"2026-11-29T10:00:00Z","type":"session_meta","payload":{"id":"$id","session_id":"$id","timestamp":"2026-11-29T10:00:00Z","cwd":${jsonString(directory)},"originator":"codex_exec","source":"exec","thread_source":"user"}}"""

    private fun rollout(id: String = uuid, directory: String = cwd, body: String = ""): File {
        val file = File(codexHome, "sessions/2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl")
        file.parentFile?.mkdirs()
        file.writeText(meta(id, directory) + "\n" + body)
        return file
    }

    private fun rolloutWithFirstLine(id: String, firstLine: String, body: String = ""): File {
        val file = File(codexHome, "sessions/2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl")
        file.parentFile?.mkdirs()
        file.writeText(firstLine + "\n" + body)
        return file
    }

    private fun execute(
        argv: List<String>,
        environment: Map<String, String> = emptyMap(),
        expectedCode: Int? = 0,
    ): Int {
        val builder = ProcessBuilder(argv)
        val env = builder.environment()
        env["HOME"] = home.absolutePath
        env["CODEX_HOME"] = codexHome.absolutePath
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
        resume: String? = null,
        pid: String? = null,
        maxCandidates: Int = CodexTranscriptCommand.DEFAULT_MAX_CANDIDATES,
        environment: Map<String, String> = emptyMap(),
    ): CodexLocateFrame {
        execute(
            CodexTranscriptCommand.locateArgv(
                script(),
                CodexLocateRequest(
                    cwd = cwd,
                    createdMs = createdMs,
                    resumeId = resume,
                    pid = pid,
                    maxCandidates = maxCandidates,
                ),
            ),
            environment,
        )
        return CodexTranscriptCommand.parseLocate(lastStdout).getOrThrow()
    }

    private fun read(
        rel: String,
        offset: Long = -1L,
        maxBytes: Int = CodexTranscriptCommand.MAX_BYTES,
        endOffset: Long? = null,
    ): CodexTranscriptFrame {
        execute(CodexTranscriptCommand.readArgv(script(), CodexReadRequest(rel, offset, maxBytes, endOffset)))
        return CodexTranscriptCommand.parseRead(lastStdout).getOrThrow()
    }

    @Test
    fun locatePrefersTheExactCwdOverAnotherWorkspace() {
        val wanted = rollout()
        rollout("01a2b3c4-0000-7000-8000-000000000002", directory = "/home/u/other")

        val frame = locate(maxCandidates = 1)

        assertEquals(1, frame.candidates.size)
        val candidate = frame.candidates.single()
        assertEquals(wanted.length(), candidate.size)
        assertEquals(uuid, candidate.meta?.sessionId)
        assertEquals(cwd, candidate.meta?.cwd)
        assertTrue(candidate.mtimeMs > 0L)
    }

    /** A tab in the root and in JSON whitespace must not split the cached candidate or its metadata. */
    @Test
    fun locateFindsRolloutWhenCodexHomeContainsATab() {
        codexHome = File(home, "codex\thome")
        val firstLine = meta().replace("{\"timestamp\"", "{\t\"timestamp\"")
        val wanted = rolloutWithFirstLine(uuid, firstLine)

        val candidate = locate().candidates.single()

        assertEquals(wanted.absolutePath, File(codexHome, "sessions/${candidate.relPath}").absolutePath)
        assertEquals(uuid, candidate.meta?.sessionId)
        assertEquals(cwd, candidate.meta?.cwd)
    }

    @Test
    fun locateKeepsSpacesAndQuotesInTheCwdAsOneArgument() {
        val directory = "/home/u/project with space's"
        rollout(directory = directory)

        val frame = locate(cwd = directory)

        assertEquals(1, frame.candidates.size)
        assertEquals(directory, frame.candidates.single().meta?.cwd)
    }

    @Test
    fun locateFindsAQuotedCwdInEscapedCompactJson() {
        val directory = "/home/u/project \"quoted\" and \\backslash"
        rollout(directory = directory)

        val frame = locate(cwd = directory)

        assertEquals(1, frame.candidates.size)
        assertEquals(directory, frame.candidates.single().meta?.cwd)
    }

    @Test
    fun locateFindsASessionWhenTheJsonHasSpaceAfterTheCwdKey() {
        val file = File(codexHome, "sessions/2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl")
        file.parentFile?.mkdirs()
        file.writeText(
            """{"timestamp":"2026-11-29T10:00:00Z","type":"session_meta","payload":{"id":"$uuid","cwd": "$cwd","source":"cli"}}""" + "\n",
        )

        val frame = locate()

        assertEquals(1, frame.candidates.size)
        assertEquals(cwd, frame.candidates.single().meta?.cwd)
    }

    @Test
    fun locateReturnsBothCompactAndSpacedRolloutsOfTheSameCwd() {
        val spacedId = "01a2b3c4-0000-7000-8000-000000000002"
        rollout()
        rolloutWithFirstLine(spacedId, spacedMeta(spacedId))
        rollout("01a2b3c4-0000-7000-8000-000000000003", directory = "/home/u/other")

        // Two slots: the exact-cwd formats take both before the fallback workspace entry.
        val frame = locate(maxCandidates = 2)

        assertEquals(2, frame.candidates.size)
        assertEquals(setOf(uuid, spacedId), frame.candidates.mapNotNull { it.meta?.sessionId }.toSet())
        assertFalse(frame.windowTruncated)
    }

    @Test
    fun anExplicitResumeFindsAnOldSpacedRolloutThatTheWindowWouldDrop() {
        val spacedId = "01a2b3c4-0000-7000-8000-000000000002"
        val spaced = rolloutWithFirstLine(spacedId, spacedMeta(spacedId))
        spaced.setLastModified(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
        rollout()

        // A terminal created after both rollouts: only the announced resume may still select the old spaced one.
        val frame = locate(
            createdMs = System.currentTimeMillis() + 60_000L,
            resume = spacedId,
            maxCandidates = 1,
        )

        assertEquals(1, frame.candidates.size)
        assertEquals(spacedId, frame.candidates.single().meta?.sessionId)
        assertEquals(spaced.absolutePath, File(codexHome, "sessions/${frame.candidates.single().relPath}").absolutePath)
    }

    @Test
    fun childRolloutsDoNotConsumeTheCandidateWindowAndHideTheParent() {
        rollout()
        for (index in 1..20) {
            val child = "01a2b3c4-0000-7000-8000-0000000003%02d".format(index)
            rolloutWithFirstLine(child, childMeta(child))
        }

        val frame = locate()

        assertEquals(1, frame.candidates.size)
        assertEquals(uuid, frame.candidates.single().meta?.sessionId)
    }

    @Test
    fun execRolloutsDoNotConsumeTheCandidateWindowAndHideTheTuiSession() {
        rollout()
        for (index in 1..128) {
            val exec = "01a2b3c4-0000-7000-8000-%012d".format(2000 + index)
            rolloutWithFirstLine(exec, execMeta(exec))
        }

        val frame = locate()

        assertEquals(1, frame.candidates.size)
        assertEquals(uuid, frame.candidates.single().meta?.sessionId)
        assertFalse(frame.windowTruncated)
    }

    /** A second TUI behind 128 exec paths must be visible, and exhaustion must signal uncertainty. */
    @Test
    fun boundedScanFindsBothTuisAndReportsUninspectedPaths() {
        rollout()
        val second = "01a2b3c4-0000-7000-8000-000000009999"
        rollout(second)
        for (index in 1..128) {
            val id = "01a2b3c4-0000-7000-8000-%012d".format(20000 + index)
            rolloutWithFirstLine(id, execMeta(id))
        }
        assertEquals(2, locate().candidates.size)
        for (index in 129..256) {
            val id = "01a2b3c4-0000-7000-8000-%012d".format(20000 + index)
            rolloutWithFirstLine(id, execMeta(id))
        }
        assertTrue(locate().windowTruncated)
    }

    /** Clearly old history must not exhaust the scan before a current TUI can be resolved. */
    @Test
    fun oldHistoryDoesNotHideTheCurrentTui() {
        val created = System.currentTimeMillis() - 60_000L
        val currentMeta = meta().replace("2026-11-29T10:00:00Z", java.time.Instant.now().toString())
        rolloutWithFirstLine(uuid, currentMeta)
        for (index in 1..257) {
            val id = "01a2b3c4-0000-7000-8000-%012d".format(30000 + index)
            val old = rollout(id)
            assertTrue(old.setLastModified(created - 30L * 24 * 60 * 60 * 1000))
        }

        val frame = locate(createdMs = created)

        assertEquals(listOf(uuid), frame.candidates.map { it.meta?.sessionId })
        assertFalse(frame.windowTruncated)
        assertTrue(lastStdout.contains("@more 0\n"))
        val chosen = CodexSessionLocator.choose(frame.candidates, cwd, created, null, null, frame.windowTruncated)
        assertEquals(uuid, (chosen as CodexLocation.Found).session.sessionId)
    }

    /**
     * The scan and the Kotlin parser agree on what an exec rollout is: a spaced `"source": "exec"` line is skipped by the
     * scan exactly like a compact one, and Kotlin parses the same line as an exec run.
     */
    @Test
    fun aSpacedExecFirstLineIsSkippedByTheScanAndParsedAsExecByKotlin() {
        rollout()
        val exec = "01a2b3c4-0000-7000-8000-000000000301"
        val spaced = execMeta(exec).replace("\":", "\": ").replace(",\"", ", \"")
        rolloutWithFirstLine(exec, spaced)

        val frame = locate()

        assertEquals(listOf(uuid), frame.candidates.map { it.meta?.sessionId })

        // Had the same line reached Kotlin (through a resume, say), its fallback would also refuse it.
        val tui = frame.candidates.single()
        val parsedExec = CodexCandidate(
            relPath = "2026/11/29/rollout-2026-11-29T10-00-00-$exec.jsonl",
            mtimeMs = tui.mtimeMs,
            size = 1L,
            meta = CodexSessionMeta.parse(spaced.toByteArray()),
        )
        val chosen = CodexSessionLocator.choose(listOf(parsedExec, tui), cwd, 0L, null, null)
        assertEquals(uuid, (chosen as CodexLocation.Found).session.sessionId)
    }

    /** An explicit `codex exec resume <id>`-style announcement still lists the exec rollout; only the scan skips it. */
    @Test
    fun anExecRolloutNamedByAResumeIsStillListed() {
        rollout()
        val exec = "01a2b3c4-0000-7000-8000-000000000302"
        rolloutWithFirstLine(exec, execMeta(exec))

        val frame = locate(resume = exec)

        assertTrue(frame.candidates.any { it.meta?.sessionId == exec })
    }

    @Test
    fun locateReportsWhenTheCandidateWindowCutPossibleSameCwdPairs() {
        rollout()
        rollout("01a2b3c4-0000-7000-8000-000000000002")

        val full = locate(maxCandidates = 2)
        assertEquals(2, full.candidates.size)
        assertFalse(full.windowTruncated)

        val cut = locate(maxCandidates = 1)
        assertEquals(1, cut.candidates.size)
        assertTrue(cut.windowTruncated)
    }

    @Test
    fun everyIncrementAndBackwardPageStillCarriesTheSessionLine() {
        val rel = "2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl"
        rollout(body = (1..20).joinToString("") { """{"n":$it}""" + "\n" })

        val increment = read(rel, offset = 10L, maxBytes = 40)
        assertEquals(uuid, increment.session?.sessionId)
        assertEquals(cwd, increment.session?.cwd)

        val page = read(rel, offset = 0L, maxBytes = 20, endOffset = 40L)
        assertEquals(uuid, page.session?.sessionId)
    }

    @Test
    fun locateUsesThePidOpenDescriptorBeforeTheCwdScan() {
        val file = rollout()
        val pidFile = File(temp.newFolder("holder"), "pid")
        val holder = ProcessBuilder(
            "sh",
            "-c",
            "echo \$\$ > \"\$1\"; exec 3<\"\$2\"; sleep 30",
            "sh",
            pidFile.absolutePath,
            file.absolutePath,
        ).start()
        try {
            val pid = waitForPid(pidFile)
            assumeTrue("/proc is needed for the descriptor hint", pid != null)
            val holderPid = pid ?: return
            assumeTrue("/proc/<pid>/fd is needed for the descriptor hint", File("/proc/$holderPid/fd").isDirectory)
            assertTrue("the holder process did not open the rollout", waitForOpenRollout(holderPid, file))
            val marker = File(temp.root, "lsof-called")
            val frame = locate(pid = holderPid.toString(), environment = fakeLsof(listOf(file), marker))

            assertEquals(1, frame.candidates.size)
            assertTrue(frame.candidates.single().openByPid)
            assertEquals(uuid, frame.candidates.single().meta?.sessionId)
            assertFalse("lsof must not run when /proc/<pid>/fd exists", marker.exists())
        } finally {
            holder.destroyForcibly()
        }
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

    @Test
    fun withoutProcLsofMarksThePidRolloutOpenAndSkipsItsChildAndForeignFiles() {
        val other = "01a2b3c4-0000-7000-8000-000000000002"
        val child = "01a2b3c4-0000-7000-8000-000000000003"
        val wanted = rollout()
        rollout(other)
        val childFile = rolloutWithFirstLine(child, childMeta(child))
        val foreign = File(temp.newFolder("elsewhere"), "rollout-2026-11-29T10-00-00-$other.jsonl")
        foreign.writeText(meta(other) + "\n")
        val marker = File(temp.root, "lsof-called")

        val frame = locate(pid = NO_PROC_PID, environment = fakeLsof(listOf(childFile, foreign, wanted), marker))

        assertTrue("lsof must run when /proc/<pid>/fd is absent", marker.exists())
        val runs = marker.readLines()
        assertEquals("lsof runs once per locate", 1, runs.size)
        val argv = runs.single().split(' ')
        assertTrue("lsof must not resolve socket host names: $argv", "-n" in argv)
        assertTrue("lsof must not resolve socket port names: $argv", "-P" in argv)
        val open = frame.candidates.filter { it.openByPid }
        assertEquals(1, open.size)
        assertEquals(uuid, open.single().meta?.sessionId)
        assertEquals(uuid, frame.candidates.first().meta?.sessionId)
        assertEquals(setOf(uuid, other), frame.candidates.mapNotNull { it.meta?.sessionId }.toSet())
    }

    @Test
    fun withoutProcAndWithoutLsofTwoSameCwdRolloutsStayUnmarked() {
        rollout()
        rollout("01a2b3c4-0000-7000-8000-000000000002")
        val tools = temp.newFolder("no-lsof-path")
        for (tool in listOf("sh", "base64", "head", "tail", "find", "sort", "grep", "sed", "date", "wc", "cat", "tr")) {
            val found = listOf("/bin", "/usr/bin").map { File(it, tool) }.firstOrNull { it.canExecute() } ?: continue
            java.nio.file.Files.createSymbolicLink(File(tools, tool).toPath(), found.toPath())
        }

        val frame = locate(pid = NO_PROC_PID, environment = mapOf("PATH" to tools.absolutePath))

        assertEquals(2, frame.candidates.size)
        assertTrue(frame.candidates.none { it.openByPid })
    }

    /**
     * A `PATH` whose first `lsof` prints [paths] in `-Fn` field form for any PID, as macOS lsof does, and touches
     * [marker] with one line of arguments per run, so a test can tell whether, how often and how the script ran it.
     */
    private fun fakeLsof(paths: List<File>, marker: File): Map<String, String> {
        val bin = temp.newFolder("fake-lsof-${System.nanoTime()}")
        val lines = buildString {
            append("p1\n")
            append("fcwd\nn/\n")
            paths.forEachIndexed { index, file -> append("f${index + 3}\nn${file.absolutePath}\n") }
        }
        val data = File(bin, "lsof.out")
        data.writeText(lines)
        val tool = File(bin, "lsof")
        tool.writeText("#!/bin/sh\nprintf '%s\\n' \"\$*\" >> '${marker.absolutePath}'\ncat '${data.absolutePath}'\n")
        tool.setExecutable(true)
        return mapOf("PATH" to bin.absolutePath + File.pathSeparator + System.getenv("PATH").orEmpty())
    }

    @Test
    fun codexHomeWinsOverTheHomeDefaultAndNothingIsWritten() {
        val wanted = rollout()
        val before = codexHome.walkTopDown().map { it.absolutePath }.toSet()
        val otherHome = temp.newFolder("other-home")
        val fallback = File(otherHome, ".codex/sessions/2026/11/29/rollout-2026-11-29T10-00-00-01a2b3c4-0000-7000-8000-000000000002.jsonl")
        fallback.parentFile?.mkdirs()
        fallback.writeText(meta("01a2b3c4-0000-7000-8000-000000000002") + "\n")

        execute(
            CodexTranscriptCommand.locateArgv(script(), CodexLocateRequest(cwd = cwd, createdMs = 0L)),
            mapOf("HOME" to otherHome.absolutePath),
        )
        val frame = CodexTranscriptCommand.parseLocate(lastStdout).getOrThrow()

        assertEquals(uuid, frame.candidates.single().meta?.sessionId)
        assertEquals(wanted.absolutePath, File(codexHome, "sessions/${frame.candidates.single().relPath}").absolutePath)
        assertEquals(before, codexHome.walkTopDown().map { it.absolutePath }.toSet())
    }

    @Test
    fun aTailReadReturnsASessionLineAndABoundedWindow() {
        val body = buildString { repeat(100) { append("""{"type":"event_msg","payload":{"type":"warning","message":"line-$it"}}""").append('\n') } }
        val file = rollout(body = body)

        val frame = read("2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl", maxBytes = 100)

        assertEquals(file.length(), frame.size)
        assertTrue(frame.filePresent)
        assertTrue(frame.start > 0L)
        assertTrue(frame.data.size in 99..102)
        assertEquals(uuid, frame.session?.sessionId)
        assertEquals(cwd, frame.session?.cwd)
    }

    @Test
    fun aBackwardPageStopsAtTheRequestedEndOffset() {
        val file = rollout(body = (1..20).joinToString("") { """{"n":$it}""" + "\n" })
        val rel = "2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl"
        execute(
            CodexTranscriptCommand.readArgv(
                script(),
                CodexReadRequest(relPath = rel, offset = 0L, maxBytes = 100, endOffset = 100L),
            ),
        )
        val frame = CodexTranscriptCommand.parseRead(lastStdout).getOrThrow()

        assertEquals(file.length(), frame.size)
        assertEquals(0L, frame.start)
        assertEquals(100, frame.data.size)
        assertTrue(file.length() > 100L)
    }

    @Test
    fun aPartialLastLineStaysPendingUntilItIsCompleted() {
        val rel = "2026/11/29/rollout-2026-11-29T10-00-00-$uuid.jsonl"
        rollout(body = "one\ntwo")
        val first = read(rel)
        val firstChunk = splitTranscriptLines(first.start, first.data, dropLeadingPartial = first.start > 0L)
        assertTrue(firstChunk.lines.map { it.text }.contains("one"))
        assertEquals(first.size - 3L, firstChunk.cursor)

        File(codexHome, "sessions/$rel").appendText("\nthree\n")
        val second = read(rel, offset = firstChunk.cursor)
        val secondChunk = splitTranscriptLines(second.start, second.data, dropLeadingPartial = false)

        assertEquals(listOf("two", "three"), secondChunk.lines.map { it.text })
    }

    @Test
    fun aMissingRolloutIsReportedWithoutFailing() {
        val frame = read("2026/11/29/rollout-2026-11-29T10-00-00-01a2b3c4-0000-7000-8000-000000000099.jsonl")
        assertFalse(frame.filePresent)
        assertEquals(0L, frame.size)
        assertNotNull(frame.data)
    }

    @Test
    fun noHomeAndNoCodexHomeIsAFixedError() {
        val builder = ProcessBuilder(
            CodexTranscriptCommand.locateArgv(script(), CodexLocateRequest(cwd = cwd, createdMs = 0L)),
        )
        val env = builder.environment()
        env.remove("HOME")
        env.remove("CODEX_HOME")
        val process = builder.start()
        val stdout = process.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        process.waitFor(20, TimeUnit.SECONDS)
        val error = CodexTranscriptCommand.parseLocate(stdout).exceptionOrNull() as CodexTranscriptErrorException
        assertEquals(CodexTranscriptError.NoHome, error.error)
    }

    @Test
    fun noBase64IsAFixedError() {
        val emptyPath = temp.newFolder("empty-path")
        java.nio.file.Files.createSymbolicLink(File(emptyPath, "sh").toPath(), File("/bin/sh").toPath())
        val code = execute(
            CodexTranscriptCommand.locateArgv(script(), CodexLocateRequest(cwd = cwd, createdMs = 0L)),
            mapOf("PATH" to emptyPath.absolutePath),
            expectedCode = null,
        )
        assertEquals(3, code)
        val error = CodexTranscriptCommand.parseLocate(lastStdout).exceptionOrNull() as CodexTranscriptErrorException
        assertEquals(CodexTranscriptError.NoBase64, error.error)
    }

    /** Waits for the holder shell to open [file] on a descriptor so `/proc/<pid>/fd` can name it. */
    private fun waitForOpenRollout(pid: Long, file: File): Boolean {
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
        /** A PID above Linux's `pid_max`, so `/proc/<pid>/fd` is absent on every host, as on macOS. */
        const val NO_PROC_PID = "999999999"

        fun available(): Boolean = try {
            val process = ProcessBuilder(
                "sh",
                "-c",
                "command -v base64 >/dev/null && command -v tail >/dev/null && command -v head >/dev/null && " +
                    "command -v find >/dev/null && command -v sort >/dev/null && command -v grep >/dev/null && " +
                    "command -v date >/dev/null && command -v wc >/dev/null",
            ).redirectErrorStream(true).start()
            process.inputStream.readBytes()
            process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
        } catch (e: Exception) {
            false
        }
    }
}
