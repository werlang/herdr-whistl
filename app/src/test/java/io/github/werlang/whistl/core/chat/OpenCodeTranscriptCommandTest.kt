package io.github.werlang.whistl.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixed OpenCode command's argv and parser (SPEC §2.5, §5). No database or machine is touched. */
class OpenCodeTranscriptCommandTest {

    @Test
    fun pollArgvKeepsEveryValueInItsOwnPositionAndBindsTheTitleAsData() {
        val title = "Build 'feature' -- 100%_done; DROP TABLE session_v2; --"
        val argv = OpenCodeTranscriptCommand.pollArgv(
            "SCRIPT",
            OpenCodePollRequest(
                title = title,
                cwd = "/home/u/project with space's",
                since = 42L,
                sinceSeq = 7L,
                limit = 20,
                knownSessionId = "ses_main",
                minCreatedMs = 1_000L,
            ),
        )

        assertEquals(
            listOf(
                "sh",
                "-c",
                OpenCodeTranscriptCommand.TRAMPOLINE,
                OpenCodeTranscriptCommand.TRAMPOLINE_LABEL,
                "SCRIPT",
                "~/.local/share/opencode/opencode.db",
                "poll",
                title,
                "/home/u/project with space's",
                "42",
                "7",
                "20",
                "ses_main",
                "1000",
                "0",
                "0",
            ),
            argv,
        )
        // The title is one argv element, never spliced into the Python body or SQL.
        assertEquals(title, argv[7])
        assertEquals("42", argv[9])
        assertEquals("7", argv[10])
        assertEquals(
            listOf("sh", "-c", OpenCodeTranscriptCommand.PROBE_SCRIPT, OpenCodeTranscriptCommand.TRAMPOLINE_LABEL),
            OpenCodeTranscriptCommand.probeArgv(),
        )
    }

    @Test
    fun pollArgvCarriesTheUntitledFlag() {
        assertEquals("0", OpenCodeTranscriptCommand.pollArgv("SCRIPT", OpenCodePollRequest()).last())
        assertEquals("1", OpenCodeTranscriptCommand.pollArgv("SCRIPT", OpenCodePollRequest(untitled = true))[14])
        assertEquals("1", OpenCodeTranscriptCommand.pollArgv("SCRIPT", OpenCodePollRequest(strictTitle = true)).last())
    }

    @Test
    fun placeholderTitleRequiresTheExactTrimmedRawTitle() {
        assertTrue(OpenCodeTranscriptCommand.isPlaceholderTitle("OpenCode"))
        assertTrue(OpenCodeTranscriptCommand.isPlaceholderTitle("  OpenCode  "))
        for (title in listOf("OC | OpenCode", "OC | x", "opencode", null, "")) {
            assertFalse(OpenCodeTranscriptCommand.isPlaceholderTitle(title))
        }
    }

    @Test
    fun earlierArgvBindsTheSessionAndCutoffSeparately() {
        val argv = OpenCodeTranscriptCommand.earlierArgv(
            "SCRIPT",
            OpenCodeEarlierRequest("ses_abc123", 17L, 20),
        )

        assertEquals(
            listOf(
                "sh",
                "-c",
                OpenCodeTranscriptCommand.TRAMPOLINE,
                OpenCodeTranscriptCommand.TRAMPOLINE_LABEL,
                "SCRIPT",
                "~/.local/share/opencode/opencode.db",
                "earlier",
                "ses_abc123",
                "17",
                "20",
            ),
            argv,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun aSessionIdThatIsNotSesIsRejected() {
        OpenCodeTranscriptCommand.earlierArgv("SCRIPT", OpenCodeEarlierRequest("main", 1L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun aNulInTheTitleIsRejectedBeforeArgv() {
        OpenCodeTranscriptCommand.pollArgv("SCRIPT", OpenCodePollRequest(title = "a\u0000b"))
    }

    @Test
    fun theTuiPrefixIsStrippedAndAnEllipsisStaysForThePrefixMatch() {
        assertEquals("Build feature", OpenCodeTranscriptCommand.tuiTitle("OC | Build feature"))
        assertEquals("Build fea…", OpenCodeTranscriptCommand.tuiTitle("OC | Build fea…"))
        assertEquals(null, OpenCodeTranscriptCommand.tuiTitle("OC |  "))
        assertEquals(null, OpenCodeTranscriptCommand.tuiTitle(null))
        assertEquals(null, OpenCodeTranscriptCommand.tuiTitle("Build feature"))
    }

    @Test
    fun parsesAReadyDocumentWithAStableRowShape() {
        val frame = OpenCodeTranscriptCommand.parse(
            """
            {"state":"ok","session":{"id":"ses_main","title":"Build","directory":"/w"},
             "messages":[
               {"seq":2,"type":"assistant","time_updated":20,"data":{"content":[]},"size":12,"h":"abc"},
               {"seq":3,"type":"assistant","time_updated":30,"data":null,"size":10,"h":"def"}
             ],
             "has_earlier":true,"more":false,"since":30,"since_seq":31}
            """.trimIndent(),
        )

        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        assertEquals("ses_main", frame.sessionId)
        assertEquals("/w", frame.directory)
        assertEquals(2, frame.messages.size)
        assertEquals(2L, frame.messages[0].seq)
        assertEquals("abc", frame.messages[0].fingerprint)
        assertEquals(null, frame.messages[1].data)
        assertTrue(frame.hasEarlier)
        assertFalse(frame.more)
        assertEquals(30L, frame.since)
        assertEquals(31L, frame.sinceSeq)
    }

    @Test
    fun parsesTheFixedRecoverableStatesAndNeverThrows() {
        assertEquals(
            OpenCodeTranscriptState.Wal,
            OpenCodeTranscriptCommand.parse("""{"state":"wal"}""").state,
        )
        assertEquals(
            OpenCodeTranscriptState.Missing,
            OpenCodeTranscriptCommand.parse("""{"state":"missing"}""").state,
        )
        assertEquals(
            OpenCodeTranscriptState.NoSession,
            OpenCodeTranscriptCommand.parse("""{"state":"nosession","since":4}""").state,
        )
        assertEquals(
            OpenCodeTranscriptState.NoHome,
            OpenCodeTranscriptCommand.parse("""{"state":"nohome"}""").state,
        )
        assertEquals(
            OpenCodeTranscriptState.Error,
            OpenCodeTranscriptCommand.parse("""{"state":"error","error":"sqlite"}""").state,
        )
        assertEquals(
            OpenCodeTranscriptState.Malformed,
            OpenCodeTranscriptCommand.parse("not json").state,
        )
        assertEquals(
            OpenCodeTranscriptState.Malformed,
            OpenCodeTranscriptCommand.parse("""{"state":"ok","session":{"id":"wrong"}}""").state,
        )
    }
}
