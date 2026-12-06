package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.support.LocalTranscriptExec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

/** Exercises the production shell loop and the atomic handling of incomplete machine batches. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpaceGitStatusTest {
    @get:Rule
    val temporary = TemporaryFolder()

    /** The fixed script sees four kinds of porcelain, passes quoted paths verbatim, and requests one batch. */
    @Test
    fun oneExecCountsCleanDirtyAheadAndNonRepoFolders() = runTest {
        val bin = temporary.newFolder("bin")
        File(bin, "git").apply {
            writeText(
                $$"""
                #!/bin/sh
                test "$1" = "-C" && test "$3" = "--no-optional-locks" || exit 1
                case "$2" in
                    */non-repo) printf 'fatal: not a git repository (or any parent directory): .git\n' >&2; exit 128 ;;
                    *) cat "$2/porcelain" ;;
                esac
                """.trimIndent(),
            )
            check(setExecutable(true))
        }
        val home = temporary.newFolder("home")
        fun fixture(id: String, path: String, porcelain: String): SpaceGitFolder {
            val folder = File(home, path).apply { check(mkdir()) }
            File(folder, "porcelain").writeText(porcelain)
            return SpaceGitFolder(id, "~/$path")
        }
        val head = "# branch.oid 123456\n# branch.head main\n"
        val clean = fixture("clean", "clean", head)
        val dirty = fixture(
            "dirty", "space [with]'quotes",
            head + "u UU conflict\n1 M. staged\n1 .M unstaged\n1 MM both\n2 R. rename\n? untracked\n",
        )
        val ahead = fixture("ahead", "ahead", head + "# branch.upstream origin/main\n# branch.ab +7 -3\n")
        val nonRepo = SpaceGitFolder("non-repo", "~/non-repo")
        val exec = LocalTranscriptExec(home, mapOf("PATH" to "${bin.absolutePath}:${System.getenv("PATH")}"))
        val probe = SpaceGitProbe { _, argv -> exec.exec(argv) }

        assertEquals(
            mapOf(clean to SpaceGitCounts(0, 0), dirty to SpaceGitCounts(7, 0),
                ahead to SpaceGitCounts(0, 7), nonRepo to SpaceGitCounts(0, 0)),
            probe.read("machine", linkedSetOf(clean, dirty, ahead, nonRepo)),
        )
        assertEquals(listOf(clean, dirty, ahead, nonRepo).flatMap { listOf(it.id, it.folder) }, exec.calls.single().drop(4))
    }

    /** A missing newline, row, or value must never replace any count in the batch. */
    @Test
    fun parserRequiresEveryRequestedIdExactlyOnceAndValidCounts() {
        val ids = setOf("one", "two")
        assertEquals(mapOf("one" to SpaceGitCounts(0, 3), "two" to SpaceGitCounts(4, 0)),
            parseSpaceGitCounts("two\t4\t0\none\t0\t3\n", ids))
        for (malformed in listOf(
            "one\t1\t2\n", "one\t1\t2\ntwo\t0\t0", "one\t1\t2\none\t0\t0\n",
            "one\t1\t2\ntwo\t-1\t0\n", "one\t1\t2\ntwo\tx\t0\n", "one\t1\t2\nother\t0\t0\n",
            "one\t1\t2\n\t0\t0\n", "one\t1\t2\ntwo\t0\n",
        )) {
            assertNull(parseSpaceGitCounts(malformed, ids))
        }
        assertNull(parseSpaceGitCounts("\t0\t0\n", setOf("")))
    }

    /** Every failure keeps the last successful machine snapshot, including the 10 s client deadline. */
    @Test
    fun failuresAndTimeoutKeepTheWholeLastKnownBatch() = runTest {
        var next: suspend () -> ExecResult? = { result("one\t4\t2\ntwo\t1\t0\n") }
        val status = SpaceGitStatus(SpaceGitProbe { _, _ -> next() }) { testScheduler.currentTime }
        val targets = mapOf("machine" to setOf(SpaceGitFolder("one", "/one"), SpaceGitFolder("two", "/two")))
        val refresh = MutableStateFlow(SpaceGitRefresh(1L, targets))
        backgroundScope.launch { status.observe(refresh) }
        runCurrent()
        val known = status.values.value
        assertEquals(2, known.getValue("machine").size)
        val failures: List<suspend () -> ExecResult?> = listOf(
            { result("one\t9\t9\ntwo\t9\t9\n").copy(truncated = true) },
            { result("one\t9\t9\n") },
            { result("one\t9\t9\nmalformed\n") },
            { result("").copy(timedOut = true) },
            { result("").copy(code = 1) },
            { throw IllegalStateException("exec failed") },
            { null },
            { awaitCancellation() },
        )
        for ((index, failure) in failures.withIndex()) {
            advanceTimeBy(30_000L)
            next = failure
            refresh.value = SpaceGitRefresh(index + 2L, targets)
            runCurrent()
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(known, status.values.value)
        }
        next = { result("one\t0\t0\ntwo\t0\t0\n") }
        advanceTimeBy(20_000L)
        refresh.value = SpaceGitRefresh(20L, targets)
        runCurrent()
        assertTrue(status.values.value.getValue("machine").values.all { it == SpaceGitCounts(0, 0) })
    }

    /** Eligibility changes cancel reads, and a refresh within 30 seconds of an attempt does not start another. */
    @Test
    fun cacheThrottlesPerMachineAndCancelsInactiveReads() = runTest {
        val calls = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val probe = SpaceGitProbe { machine, _ ->
            calls += machine
            try {
                awaitCancellation()
            } finally {
                cancelled += machine
            }
        }
        val status = SpaceGitStatus(probe) { testScheduler.currentTime }
        val first = setOf(SpaceGitFolder("one", "/one"))
        val second = setOf(SpaceGitFolder("two", "/two"))
        val both = mapOf("a" to first, "b" to second)
        val refresh = MutableStateFlow(SpaceGitRefresh(1L, mapOf("a" to first)))
        backgroundScope.launch { status.observe(refresh) }
        runCurrent()

        refresh.value = SpaceGitRefresh(1L, both)
        runCurrent()
        assertEquals(listOf("a", "b"), calls)
        refresh.value = SpaceGitRefresh(null, emptyMap())
        runCurrent()
        assertEquals(setOf("a", "b"), cancelled.toSet())
        assertTrue(status.values.value.isEmpty())

        advanceTimeBy(29_999L)
        refresh.value = SpaceGitRefresh(2L, both)
        runCurrent()
        assertEquals(listOf("a", "b"), calls)
        advanceTimeBy(1L)
        refresh.value = SpaceGitRefresh(3L, both)
        runCurrent()
        assertEquals(listOf("a", "b", "a", "b"), calls)
    }

    /** Git modes use separate descending metrics and default unseen folders to zero in manual order. */
    @Test
    fun gitSortsUseTheirOwnKeyAndStableTies() {
        fun space(id: String, pinned: Boolean = false) = SpaceRecord(id, id, "/$id", pinned, 0)
        val pinned = space("pinned", pinned = true)
        val ahead = space("ahead")
        val dirty = space("dirty")
        val tie = space("tie")
        val unknown = space("unknown")
        val manual = listOf(pinned, ahead, dirty, tie, unknown)
        val git = mapOf(
            ahead.gitFolder() to SpaceGitCounts(0, 4),
            dirty.gitFolder() to SpaceGitCounts(5, 0),
            tie.gitFolder() to SpaceGitCounts(5, 1),
            unknown.copy(folder = "/old-checkout").gitFolder() to SpaceGitCounts(9, 9),
        )
        fun order(mode: SpaceSortMode, pins: Boolean = false) =
            orderSpaces(manual, SpaceSort(mode, pins), Locale.US, emptyMap(), git)
        assertEquals(listOf(dirty, tie, pinned, ahead, unknown), order(SpaceSortMode.Dirty))
        assertEquals(listOf(ahead, tie, pinned, dirty, unknown), order(SpaceSortMode.Unpushed))
        assertEquals(listOf(pinned, dirty, tie, ahead, unknown), order(SpaceSortMode.Dirty, pins = true))
    }

    private fun result(stdout: String) = ExecResult(0, stdout, "", timedOut = false, truncated = false)
}
