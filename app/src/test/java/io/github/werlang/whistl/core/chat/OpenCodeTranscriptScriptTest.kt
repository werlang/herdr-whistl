package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.OpenCodeStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Runs the real `app/src/main/assets/chat/opencode-transcript.py` against a synthetic SQLite store under a temporary
 * `HOME` (SPEC §2.5, §5). The fixture is planted from test resources; no real OpenCode database is opened.
 */
class OpenCodeTranscriptScriptTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var store: OpenCodeStore

    @Before
    fun setUp() {
        assumeTrue("python3 with sqlite3 is needed for the store tests", OpenCodeStore.available())
        home = temp.newFolder("home with space")
        store = OpenCodeStore(home)
        store.create()
    }

    private fun script(): String =
        File(Fixtures.repoRoot(), "app/src/main/assets/${OpenCodeTranscriptCommand.ASSET_PATH}").readText()

    private fun execute(argv: List<String>, expectedCode: Int? = 0): String {
        val process = ProcessBuilder(argv)
            .redirectErrorStream(true)
            .apply { environment()["HOME"] = home.absolutePath }
            .start()
        val output = process.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        val finished = process.waitFor(30, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        val code = if (finished) process.exitValue() else 124
        if (expectedCode != null) assertEquals("stderr/output: $output", expectedCode, code)
        return output
    }

    private fun poll(
        title: String,
        cwd: String,
        since: Long = 0L,
        sinceSeq: Long = 0L,
        limit: Int = OpenCodeTranscriptCommand.DEFAULT_LIMIT,
        known: String = "",
        minCreated: Long = 0L,
        untitled: Boolean = false,
    ): OpenCodeTranscriptFrame {
        val output = execute(
            OpenCodeTranscriptCommand.pollArgv(
                script(),
                OpenCodePollRequest(title, cwd, since, sinceSeq, limit, known.ifEmpty { null }, minCreated, untitled),
            ),
        )
        return OpenCodeTranscriptCommand.parse(output)
    }

    private fun earlier(sessionId: String, beforeSeq: Long, limit: Int = 20): OpenCodeTranscriptFrame {
        val output = execute(
            OpenCodeTranscriptCommand.earlierArgv(
                script(),
                OpenCodeEarlierRequest(sessionId, beforeSeq, limit),
            ),
        )
        return OpenCodeTranscriptCommand.parse(output)
    }

    @Test
    fun placeholderNeverAttributesAnUntitledSiblingOrKnownSession() {
        assertEquals(OpenCodeTranscriptState.NoSession, poll("Build feature", "/home/u/project", known = "ses_main", untitled = true).state)
        assertEquals(OpenCodeTranscriptState.NoSession, poll("Build feature", "", untitled = true).state)
        val insert = """
            import sqlite3, sys
            c = sqlite3.connect(sys.argv[1])
            c.execute("insert into session_v2 values ('ses_blank',null,'/home/u/project',null,null,3000,3000)")
            c.execute("insert into session_v2 values ('ses_childblank','ses_main','/home/u/project',null,null,4000,4000)")
            c.execute("insert into session_v2 values ('ses_otherblank',null,'/home/u/other',null,null,4000,4000)")
            c.commit()
            c.close()
        """.trimIndent()
        assertEquals(0, store.python(insert, store.database.absolutePath).first)
        assertEquals(OpenCodeTranscriptState.NoSession, poll("Build feature", "/home/u/project", untitled = true).state)
        assertEquals(OpenCodeTranscriptState.NoSession, poll("Resumed work", "/home/u/project", known = "ses_blank", untitled = true).state)
        assertEquals(OpenCodeTranscriptState.NoSession, poll("Build feature", "/home/u/project", minCreated = 3_001L, untitled = true).state)
        assertEquals("ses_main", poll("Build feature", "/home/u/project", known = "ses_blank", untitled = false).sessionId)
    }

    @Test
    fun legacyPollWithoutTheFlagStillUsesTitledSelection() {
        val argv = OpenCodeTranscriptCommand.pollArgv(script(), OpenCodePollRequest("Build feature", "/home/u/project"))
        assertEquals("ses_main", OpenCodeTranscriptCommand.parse(execute(argv.dropLast(1))).sessionId)
    }

    @Test
    fun theTitleSessionWinsInTheExactDirectoryAndTheChildIsNeverSelected() {
        val frame = poll("Build feature", "/home/u/project")

        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        assertEquals("ses_main", frame.sessionId)
        assertEquals("/home/u/project", frame.directory)
        assertEquals((1L..7L).toList(), frame.messages.map { it.seq })
        assertTrue(frame.hasEarlier || frame.messages.size < OpenCodeTranscriptCommand.DEFAULT_LIMIT)
    }

    @Test
    fun theFallbackUsesTheExactDirectoryAndTimeAndNeverAnotherWorkspace() {
        val fallback = poll("missing title", "/home/u/project", minCreated = 2_000L)
        assertEquals("ses_new", fallback.sessionId)

        val other = poll("Build feature", "/home/u/other")
        assertEquals("ses_other", other.sessionId)

        val exact = poll("Build feature", "/home/u/project")
        assertEquals("ses_main", exact.sessionId)
        assertNotEquals("ses_other", exact.sessionId)
    }

    @Test
    fun twoIndistinguishableSessionsWithNoTitleWaitInsteadOfSwitching() {
        val ambiguous = poll("missing title", "/home/u/project")

        assertEquals(OpenCodeTranscriptState.NoSession, ambiguous.state)
    }

    @Test
    fun theKnownSessionIsKeptWhenTheTitleCarriesNoEvidenceOfASwitch() {
        store.python(
            "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); "
                + "c.execute('update session_v2 set time_updated=99999 where id=?', ('ses_new',)); c.commit(); c.close()",
            store.database.absolutePath,
        ).also { assertEquals(0, it.first) }

        val kept = poll("", "/home/u/project", known = "ses_main")

        assertEquals("ses_main", kept.sessionId)
    }

    @Test
    fun aUniqueTitleMatchIsTheOnlyEvidenceThatSwitchesTheKnownSession() {
        val switched = poll("Resumed work", "/home/u/project", known = "ses_main")

        assertEquals("ses_new", switched.sessionId)
    }

    @Test
    fun aTitleWithQuotesPercentUnderscoreAndSqlKeywordsIsBoundAsData() {
        val title = "OC | it's 100%_done; DROP TABLE session_v2; --"
        val directory = "/home/u/project's \"quoted\""
        val insert = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            connection.execute(
                "insert into session_v2 values ('ses_inject',null,?,?,null,3000,12000)",
                (sys.argv[2], sys.argv[3]),
            )
            connection.execute(
                "insert into session_message values ('m-inject','ses_inject','user',1,3000,12000,?)",
                ('{"text":"injected"}',),
            )
            connection.commit()
            connection.close()
        """.trimIndent()
        val inserted = store.python(insert, store.database.absolutePath, directory, title.removePrefix("OC | "))
        assertEquals(0, inserted.first)

        val frame = poll(title.removePrefix("OC | "), directory)

        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        assertEquals("ses_inject", frame.sessionId)
        assertEquals("it's 100%_done; DROP TABLE session_v2; --", frame.sessionTitle)

        val count = store.python(
            "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); print(c.execute('select count(*) from session_v2').fetchone()[0]); c.close()",
            store.database.absolutePath,
        )
        assertEquals(0, count.first)
        assertEquals("5", count.second.trim())
    }

    @Test
    fun anEllipsizedTitleEscapesPercentUnderscoreAndBackslashInTheLikePrefix() {
        val title = "100%_done \\ path continued"
        val insert = """
            import sqlite3, sys
            connection = sqlite3.connect(sys.argv[1])
            connection.execute(
                "insert into session_v2 values ('ses_like',null,'/home/u/project',?,null,3000,12000)",
                (sys.argv[2],),
            )
            connection.commit()
            connection.close()
        """.trimIndent()
        assertEquals(0, store.python(insert, store.database.absolutePath, title).first)

        val frame = poll("100%_done \\ path…", "/home/u/project")

        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        assertEquals("ses_like", frame.sessionId)
        assertEquals(title, frame.sessionTitle)
    }

    @Test
    fun aBackwardPageUsesTheLoadedSessionIdAndReportsWhetherOlderRowsRemain() {
        val tail = poll("Build feature", "/home/u/project", limit = 2)
        assertEquals(listOf(6L, 7L), tail.messages.map { it.seq })
        assertTrue(tail.hasEarlier)

        val page = earlier("ses_main", beforeSeq = tail.messages.first().seq, limit = 2)
        assertEquals(listOf(4L, 5L), page.messages.map { it.seq })
        assertTrue(page.hasEarlier)

        val first = earlier("ses_main", beforeSeq = 4L, limit = 2)
        assertEquals(listOf(2L, 3L), first.messages.map { it.seq })
        assertTrue(first.hasEarlier)

        val noMore = earlier("ses_main", beforeSeq = 2L, limit = 20)
        assertEquals(listOf(1L), noMore.messages.map { it.seq })
        assertTrue(!noMore.hasEarlier)
    }

    @Test
    fun aNormalReadLeavesEveryFileByteForByteAndCreatesNoJournal() {
        val before = home.walkTopDown().filter { it.isFile }.associate { it.path to it.length() }

        val frame = poll("Build feature", "/home/u/project")

        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        val after = home.walkTopDown().filter { it.isFile }.associate { it.path to it.length() }
        assertEquals(before, after)
        assertTrue(!File(store.database.path + "-journal").exists())
    }

    @Test
    fun aClosedWalDatabaseIsNotOpenedAndNoSidecarIsCreated() {
        store.setWal()
        File(store.database.path + "-wal").delete()
        File(store.database.path + "-shm").delete()
        val before = home.walkTopDown().map { it.path }.toSet()

        val output = execute(
            OpenCodeTranscriptCommand.pollArgv(script(), OpenCodePollRequest("Build feature", "/home/u/project")),
        )
        val frame = OpenCodeTranscriptCommand.parse(output)

        assertEquals(OpenCodeTranscriptState.Wal, frame.state)
        assertEquals(before, home.walkTopDown().map { it.path }.toSet())
        assertTrue(!File(store.database.path + "-wal").exists())
        assertTrue(!File(store.database.path + "-shm").exists())
    }

    @Test
    fun anOpenWalDatabaseIsReadLiveWithoutNewFiles() {
        store.setWal()
        val writerCode = """
            import sqlite3, sys, time
            connection = sqlite3.connect(sys.argv[1])
            connection.execute("pragma journal_mode=wal")
            connection.execute(
                "insert into session_message values ('m-live','ses_main','user',99,99000,99000,?)",
                ('{"text":"live"}',),
            )
            connection.commit()
            print("ready", flush=True)
            time.sleep(30)
        """.trimIndent()
        val writer = ProcessBuilder("python3", "-I", "-c", writerCode, store.database.absolutePath)
            .apply { environment()["HOME"] = home.absolutePath }
            .start()
        try {
            val ready = writer.inputStream.bufferedReader().readLine()
            assertEquals("ready", ready)
            assertTrue(File(store.database.path + "-wal").exists())
            val before = home.walkTopDown().map { it.path }.toSet()

            val frame = poll("Build feature", "/home/u/project")

            assertEquals(OpenCodeTranscriptState.Ready, frame.state)
            assertTrue(frame.messages.any { it.seq == 99L })
            assertEquals(before, home.walkTopDown().map { it.path }.toSet())
        } finally {
            writer.destroyForcibly()
            writer.waitFor(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun aClippedIncrementalPageKeepsTheCursorBeforeTheFirstOmittedRow() {
        val part = "z".repeat(80)
        val parts = (1..500).joinToString(",") { """{"type":"text","text":"$part"}""" }
        val first = poll("Build feature", "/home/u/project")
        assertEquals(OpenCodeTranscriptState.Ready, first.state)
        for (seq in 100L..139L) {
            store.append(seq, "assistant", """{"content":[$parts]}""", seq * 1_000L)
        }

        val clipped = poll(
            "Build feature",
            "/home/u/project",
            since = first.since,
            sinceSeq = first.sinceSeq,
            known = "ses_main",
        )
        assertTrue(clipped.more)

        var cursor = clipped.since
        var cursorSeq = clipped.sinceSeq
        val seen = LinkedHashSet<Long>()
        seen += clipped.messages.map { it.seq }
        var more = true
        repeat(12) {
            if (!more) return@repeat
            val page = poll(
                "Build feature",
                "/home/u/project",
                since = cursor,
                sinceSeq = cursorSeq,
                known = "ses_main",
            )
            seen += page.messages.map { it.seq }
            cursor = page.since
            cursorSeq = page.sinceSeq
            more = page.more
        }

        assertTrue("the clipped cursor skipped rows: $seen", seen.containsAll((100L..139L).toList()))
    }

    @Test
    fun equalTimestampsAdvanceBySequenceAndTheBoundaryRowStillShowsItsChange() {
        for (seq in 100L..179L) {
            store.append(seq, "user", """{"text":"u-$seq","files":[]}""", 50_000L)
        }
        val first = poll(
            "Build feature",
            "/home/u/project",
            since = 50_000L,
            sinceSeq = 0L,
            known = "ses_main",
        )
        assertEquals(20, first.messages.size)
        assertTrue(first.more)

        var cursor = first.since
        var cursorSeq = first.sinceSeq
        val seen = LinkedHashSet<Long>()
        seen += first.messages.map { it.seq }
        var more = true
        repeat(8) {
            if (!more) return@repeat
            val page = poll(
                "Build feature",
                "/home/u/project",
                since = cursor,
                sinceSeq = cursorSeq,
                known = "ses_main",
            )
            seen += page.messages.map { it.seq }
            cursor = page.since
            cursorSeq = page.sinceSeq
            more = page.more
        }

        assertTrue("equal timestamps stalled: $seen", seen.containsAll((100L..179L).toList()))
        val before = poll(
            "Build feature",
            "/home/u/project",
            since = cursor,
            sinceSeq = cursorSeq,
            known = "ses_main",
        ).messages.single { it.seq == cursorSeq }
        store.update(cursorSeq, """{"text":"changed at the same time","files":[]}""", 50_000L)
        val after = poll(
            "Build feature",
            "/home/u/project",
            since = cursor,
            sinceSeq = cursorSeq,
            known = "ses_main",
        ).messages.single { it.seq == cursorSeq }

        assertNotEquals("the boundary row update was skipped", before.fingerprint, after.fingerprint)
    }

    @Test
    fun anOversizedSessionTitleCannotOwnTheFrame() {
        // Generate the oversized title inside the helper: one argv element
        // above Linux's 128 KiB limit would fail before SQLite sees it.
        store.python(
            "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); "
                + "c.execute('update session_v2 set title=? where id=?', ('𐐀' * 70000, 'ses_new')); "
                + "c.commit(); c.close()",
            store.database.absolutePath,
        ).also { assertEquals(0, it.first) }

        val output = execute(
            OpenCodeTranscriptCommand.pollArgv(
                script(),
                OpenCodePollRequest(title = "", cwd = "/home/u/project", minCreatedMs = 2_000L),
            ),
        )
        val frame = OpenCodeTranscriptCommand.parse(output)

        assertTrue("output was ${output.toByteArray().size} bytes", output.toByteArray().size <= OpenCodeTranscriptCommand.MAX_BYTES)
        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        assertEquals("ses_new", frame.sessionId)
        // The clip bounds Unicode code points; an astral character is two
        // UTF-16 units, so 256 code points are at most 512 units.
        assertTrue(frame.sessionTitle!!.length <= 512)
    }

    @Test
    fun theFixedTrampolineReturns127WhenTheInterpreterIsAbsent() {
        assumeTrue("/bin/sh is needed for the shell proof", File("/bin/sh").exists())
        val argv = OpenCodeTranscriptCommand.pollArgv(
            script(),
            OpenCodePollRequest("Build feature", "/home/u/project"),
        ).toMutableList()
        argv[0] = "/bin/sh"
        val process = ProcessBuilder(argv)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = home.absolutePath
                environment()["PATH"] = "/nonexistent"
            }
            .start()
        val output = process.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        process.waitFor(20, TimeUnit.SECONDS)

        assertEquals(127, process.exitValue())
        assertEquals("", output.trim())
    }

    @Test
    fun aBrokenStoreIsAFixedErrorAndNotAWaitingState() {
        store.database.writeText("this is not a sqlite database")
        val output = execute(
            OpenCodeTranscriptCommand.pollArgv(script(), OpenCodePollRequest("Build feature", "/home/u/project")),
            expectedCode = 1,
        )
        assertEquals(OpenCodeTranscriptState.Error, OpenCodeTranscriptCommand.parse(output).state)
    }

    @Test
    fun aUnicodePayloadIsClippedUnderTheHardByteCapWithValidRows() {
        val huge = ("\"\\\n\t😀漢" + "x".repeat(200)).repeat(1_000)
        // Encode through JsonObject so quotes, backslashes and controls stay valid
        // JSON while the text itself keeps every code point.
        val data = Json.encodeToString(
            JsonObject.serializer(),
            JsonObject(
                mapOf(
                    "content" to JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "type" to JsonPrimitive("text"),
                                    "text" to JsonPrimitive(huge),
                                ),
                            ),
                        ),
                    ),
                    "model" to JsonObject(mapOf("id" to JsonPrimitive("m"))),
                ),
            ),
        )
        for (seq in 20L..60L) {
            store.append(seq, "assistant", data, seq)
        }

        val output = execute(
            OpenCodeTranscriptCommand.pollArgv(
                script(),
                OpenCodePollRequest("Build feature", "/home/u/project", limit = 20),
            ),
        )

        assertTrue("output was ${output.toByteArray().size} bytes", output.toByteArray().size <= OpenCodeTranscriptCommand.MAX_BYTES)
        val frame = OpenCodeTranscriptCommand.parse(output)
        assertEquals(OpenCodeTranscriptState.Ready, frame.state)
        assertTrue(frame.messages.isNotEmpty())
        assertTrue("clipping dropped every payload", frame.messages.any { it.data != null })
        for (message in frame.messages) {
            val data = message.data as? JsonObject ?: continue
            val content = data["content"] as? JsonArray ?: continue
            assertEquals("text", (content.first() as JsonObject)["type"]!!.jsonPrimitive.content)
        }
        assertNotNull(output)
    }

    @Test
    fun noHomeIsAFixedError() {
        val process = ProcessBuilder(
            OpenCodeTranscriptCommand.pollArgv(script(), OpenCodePollRequest("Build feature", "/home/u/project")),
        )
        val environment = process.environment()
        environment.remove("HOME")
        val started = process.start()
        val output = started.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        started.waitFor(20, TimeUnit.SECONDS)
        assertEquals(OpenCodeTranscriptState.NoHome, OpenCodeTranscriptCommand.parse(output).state)
    }

    @Test
    fun hydratesEmptyAssistantContentFromSessionPartInPollAndEarlier() {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session-parts.json"))

        val polled = poll("Parts feature", "/home/u/project")
        assertEquals(OpenCodeTranscriptState.Ready, polled.state)
        assertEquals("ses_parts", polled.sessionId)
        val assistant = polled.messages.single { it.seq == 2L }
        val content = (assistant.data as JsonObject)["content"] as JsonArray
        assertEquals(listOf("reasoning", "tool", "tool", "text"), content.map { (it as JsonObject)["type"]!!.jsonPrimitive.content })
        assertEquals(
            "The config is valid and missing.json was not found.",
            (content[3] as JsonObject)["text"]!!.jsonPrimitive.content,
        )

        val paged = earlier("ses_parts", beforeSeq = 3L, limit = 20)
        assertEquals(OpenCodeTranscriptState.Ready, paged.state)
        val pagedAssistant = paged.messages.single { it.seq == 2L }
        assertEquals(assistant.fingerprint, pagedAssistant.fingerprint)
        assertEquals(assistant.size, pagedAssistant.size)
        val pagedContent = (pagedAssistant.data as JsonObject)["content"] as JsonArray
        assertEquals(4, pagedContent.size)
    }

    @Test
    fun partUpdateChangesFingerprintAndSizeWithoutMessageTimestampBump() {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session-parts.json"))

        val before = poll("Parts feature", "/home/u/project").messages.single { it.seq == 2L }
        store.updatePart(
            messageId = "msg_parts_a1",
            ordinal = 3,
            dataJson = """{"type":"text","text":"The config is valid, missing.json was not found, and all checks finished."}""",
            updatedMs = 1490L,
        )
        val after = poll(
            "Parts feature",
            "/home/u/project",
            since = before.timeUpdated,
            sinceSeq = before.seq,
            known = "ses_parts",
        ).messages.single { it.seq == 2L }

        assertNotEquals("part update did not change fingerprint", before.fingerprint, after.fingerprint)
        assertTrue("part update did not grow hydrated size", after.size > before.size)
    }

    @Test
    fun legacyStoreWithoutSessionPartTableStillReadsPollAndEarlier() {
        store.dropPartsTable()

        val polled = poll("Build feature", "/home/u/project")
        assertEquals(OpenCodeTranscriptState.Ready, polled.state)
        assertEquals("ses_main", polled.sessionId)
        val assistant = polled.messages.single { it.seq == 3L }
        assertEquals(4, ((assistant.data as JsonObject)["content"] as JsonArray).size)

        val paged = earlier("ses_main", beforeSeq = 5L, limit = 20)
        assertEquals(OpenCodeTranscriptState.Ready, paged.state)
        assertEquals(4, ((paged.messages.single { it.seq == 3L }.data as JsonObject)["content"] as JsonArray).size)
    }

    @Test
    fun inlineContentWinsWhenBothInlineContentAndSessionPartsExist() {
        store.insertPart(
            messageId = "m3",
            sessionId = "ses_main",
            ordinal = 0,
            type = "text",
            dataJson = """{"type":"text","text":"duplicate part"}""",
            updatedMs = 1250L,
        )

        val polled = poll("Build feature", "/home/u/project")
        assertEquals(OpenCodeTranscriptState.Ready, polled.state)
        val content = (polled.messages.single { it.seq == 3L }.data as JsonObject)["content"] as JsonArray
        assertEquals(4, content.size)
        assertEquals("reasoning", (content[0] as JsonObject)["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun incrementalPollSelectsAssistantMessageWhenSessionPartUpdatesAfterIdleRow() {
        store.create(File(Fixtures.repoRoot(), "app/src/test/resources/opencode/opencode-session-parts.json"))
        val initial = poll("Parts feature", "/home/u/project")
        assertEquals(OpenCodeTranscriptState.Ready, initial.state)

        // Update session_part for msg_parts_a1 with a timestamp newer than msg_parts_idle (1600) without touching session_message.
        store.updatePart(
            messageId = "msg_parts_a1",
            ordinal = 3,
            dataJson = """{"type":"text","text":"Tail after idle"}""",
            updatedMs = 1700L,
        )

        val incremental = poll(
            title = "Parts feature",
            cwd = "/home/u/project",
            since = initial.since,
            sinceSeq = initial.sinceSeq,
            known = initial.sessionId.orEmpty(),
        )
        assertEquals(OpenCodeTranscriptState.Ready, incremental.state)
        val assistant = incremental.messages.singleOrNull { it.type == "assistant" }
        assertNotNull("assistant row must be re-selected when its session_part updates past idle", assistant)
        assertEquals(1700L, assistant!!.timeUpdated)
        assertEquals(1700L, incremental.since)
    }
}
