package io.github.werlang.whistl.core.chat

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rollout choice rules: exact cwd, no subagents, descriptor hints, and no guesses. */
class CodexSessionLocatorTest {

    private val cwd = "/home/u/project"
    private val now = 10_000_000L

    /**
     * A rollout whose first line is parsed from JSON, so its `payload.source` is read the way the locate output carries
     * it.
     */
    private fun parsedCandidate(
        id: String,
        source: String,
        open: Boolean = false,
        created: Long = 1_000_000L,
        mtime: Long = now - 1_000L,
    ): CodexCandidate {
        val timestamp = Instant.ofEpochMilli(created)
        val line = """{"timestamp":"$timestamp","type":"session_meta","payload":{"id":"$id","session_id":"$id","timestamp":"$timestamp","cwd":"$cwd","source":"$source"}}"""
        return CodexCandidate(
            relPath = "2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl",
            mtimeMs = mtime,
            size = 100L,
            meta = CodexSessionMeta.parse(line.toByteArray()),
            openByPid = open,
        )
    }

    private fun candidate(
        id: String,
        directory: String = cwd,
        created: Long = 1_000_000L,
        mtime: Long = now - 1_000L,
        parent: String? = null,
        sourceObject: Boolean = false,
        threadSource: String? = "user",
        open: Boolean = false,
    ): CodexCandidate = CodexCandidate(
        relPath = "2026/11/29/rollout-2026-11-29T10-00-00-$id.jsonl",
        mtimeMs = mtime,
        size = 100L,
        meta = CodexSessionMeta(
            sessionId = id,
            cwd = directory,
            createdMs = created,
            parentThreadId = parent,
            sourceIsObject = sourceObject,
            threadSource = threadSource,
        ),
        openByPid = open,
    )

    private fun choose(
        candidates: List<CodexCandidate>,
        current: CodexSessionRef? = null,
        createdMs: Long = 900_000L,
        resumeId: String? = null,
        windowTruncated: Boolean = false,
    ): CodexLocation = CodexSessionLocator.choose(
        candidates = candidates,
        cwd = cwd,
        createdMs = createdMs,
        resumeId = resumeId,
        current = current,
        windowTruncated = windowTruncated,
    )

    @Test
    fun anotherWorkspaceIsNeverChosen() {
        val wanted = candidate("01a2b3c4-0000-7000-8000-000000000001")
        val other = candidate("01a2b3c4-0000-7000-8000-000000000002", directory = "/home/u/other", mtime = now - 100L)

        val found = choose(listOf(other, wanted))

        assertEquals(wanted.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun aSubagentRolloutIsNeverChosenOverItsParent() {
        val parent = candidate("01a2b3c4-0000-7000-8000-000000000001", mtime = now - 2_000L)
        val child = candidate(
            "01a2b3c4-0000-7000-8000-000000000002",
            mtime = now - 100L,
            parent = parent.meta?.sessionId,
            sourceObject = true,
            threadSource = "subagent",
        )

        val found = choose(listOf(child, parent))

        assertEquals(parent.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun twoEquallyPlausibleRolloutsAreAmbiguousInsteadOfGuessed() {
        val first = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 1_000_000L, mtime = now - 1_000L)
        val second = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 1_000_000L, mtime = now - 1_000L)

        assertEquals(CodexLocation.Ambiguous, choose(listOf(first, second)))
    }

    @Test
    fun twoSessionsInOneCwdWithDifferentTimestampsAreStillAmbiguousWithoutAHint() {
        val first = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 1_000_000L, mtime = now - 9_000L)
        val second = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 1_100_000L, mtime = now - 1_000L)

        assertEquals(CodexLocation.Ambiguous, choose(listOf(first, second)))
    }

    @Test
    fun aNonInteractiveExecRolloutInTheSameCwdDoesNotMakeTheTuiSessionAmbiguous() {
        val tui = parsedCandidate("01a2b3c4-0000-7000-8000-000000000001", source = "vscode")
        val firstExec = parsedCandidate("01a2b3c4-0000-7000-8000-000000000002", source = "exec", mtime = now - 100L)
        val secondExec = parsedCandidate("01a2b3c4-0000-7000-8000-000000000003", source = "exec", mtime = now - 50L)

        val found = choose(listOf(firstExec, secondExec, tui))

        assertTrue(found is CodexLocation.Found)
        assertEquals(tui.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun anExecRolloutHeldOpenByThePidIsStillChosen() {
        val exec = parsedCandidate("01a2b3c4-0000-7000-8000-000000000001", source = "exec", open = true)

        val found = choose(listOf(exec))

        assertTrue(found is CodexLocation.Found)
        assertEquals(exec.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun theOnlyCandidateInTheExactCwdIsFound() {
        val only = candidate("01a2b3c4-0000-7000-8000-000000000001")

        val found = choose(listOf(only))

        assertEquals(only.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun aRolloutCreatedBeforeTheTerminalIsRejectedWithoutAnAnnouncedResume() {
        val old = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 100L)

        assertEquals(CodexLocation.Missing, choose(listOf(old)))
    }

    @Test
    fun theAnnouncedResumeIdFindsAnOldRolloutInTheSameWorkspace() {
        val old = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 100L)

        val found = choose(listOf(old), resumeId = "01A2B3C4-0000-7000-8000-000000000001")

        assertTrue(found is CodexLocation.Found)
        assertEquals(old.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun theOpenDescriptorWinsOverANewerRolloutFromAnotherTerminal() {
        val current = candidate("01a2b3c4-0000-7000-8000-000000000001", open = true)
        val other = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 2_000_000L, mtime = now - 100L)

        val found = choose(listOf(current, other), current = current.toSessionRef())

        assertEquals(current.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun aCurrentOpenDescriptorBeatsAStaleResumeAnnouncement() {
        val announced = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 500_000L)
        val current = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 2_000_000L, open = true)

        val found = choose(listOf(announced, current), resumeId = announced.meta?.sessionId)

        assertEquals(current.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun severalOpenDescriptorsChooseTheNewestRolloutOfThisPid() {
        val old = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 1_000_000L, mtime = now - 9_000L, open = true)
        val next = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 2_000_000L, mtime = now - 100L, open = true)

        val found = choose(listOf(old, next), current = old.toSessionRef())

        assertEquals(next.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun theNewestOpenDescriptorWinsEvenWhenTheResumeAnnouncementIsAlsoOpen() {
        val resumed = candidate(
            "01a2b3c4-0000-7000-8000-000000000001",
            created = 1_000_000L,
            mtime = now - 9_000L,
            open = true,
        )
        val current = candidate(
            "01a2b3c4-0000-7000-8000-000000000002",
            created = 2_000_000L,
            mtime = now - 100L,
            open = true,
        )

        val found = choose(
            listOf(resumed, current),
            current = current.toSessionRef(),
            resumeId = resumed.meta?.sessionId,
        )

        assertEquals(current.meta?.sessionId, (found as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun afterAdoptingTheNewDescriptorALaterLocateWithoutAhintKeepsIt() {
        val old = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 1_000_000L, mtime = now - 9_000L)
        val next = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 2_000_000L, mtime = now - 100L)
        val resumeId = old.meta?.sessionId
        val adopted = choose(
            listOf(old.copy(openByPid = true), next.copy(openByPid = true)),
            resumeId = resumeId,
        )
        assertEquals(next.meta?.sessionId, (adopted as CodexLocation.Found).session.sessionId)

        // The argv is a snapshot: the announcement still names the old rollout after `/clear`.
        val later = choose(listOf(old, next), current = adopted.session, resumeId = resumeId)

        assertEquals(next.meta?.sessionId, (later as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun twoIndistinguishableOpenDescriptorsRemainAmbiguous() {
        val first = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 1_000_000L, mtime = now - 1_000L, open = true)
        val second = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 1_000_000L, mtime = now - 1_000L, open = true)

        assertEquals(CodexLocation.Ambiguous, choose(listOf(first, second)))
    }

    @Test
    fun aWindowCutShortByTheCandidateLimitDoesNotPickItsOnlyEntry() {
        val only = candidate("01a2b3c4-0000-7000-8000-000000000001")

        assertEquals(CodexLocation.Ambiguous, choose(listOf(only), windowTruncated = true))
        val resumed = choose(listOf(only), resumeId = only.meta?.sessionId, windowTruncated = true)
        assertEquals(only.meta?.sessionId, (resumed as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun aCachedRolloutIsKeptWithoutADescriptorOrResumeHint() {
        val current = candidate("01a2b3c4-0000-7000-8000-000000000001", mtime = now - 60_000L)
        val other = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 2_000_000L, mtime = now - 100L)

        val kept = choose(listOf(current, other), current = current.toSessionRef())

        assertEquals(current.meta?.sessionId, (kept as CodexLocation.Found).session.sessionId)
    }

    @Test
    fun withoutTheTerminalCreationTimeTwoRolloutsAreNotGuessed() {
        val first = candidate("01a2b3c4-0000-7000-8000-000000000001", created = 1_000_000L, mtime = now - 1_000L)
        val second = candidate("01a2b3c4-0000-7000-8000-000000000002", created = 2_000_000L, mtime = now - 2_000L)

        assertEquals(CodexLocation.Ambiguous, choose(listOf(first, second), createdMs = 0L))
    }

    @Test
    fun aRolloutWithoutCwdOrIdentityIsIgnored() {
        val anonymous = CodexCandidate(
            relPath = "2026/11/29/rollout-2026-11-29T10-00-00-x.jsonl",
            mtimeMs = now,
            size = 1L,
            meta = CodexSessionMeta("x", null, 1_000_000L, null, false, "user"),
        )

        assertEquals(CodexLocation.Missing, choose(listOf(anonymous), createdMs = 0L))
    }
}
