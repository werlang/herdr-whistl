package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.LocalTranscriptExec
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * History navigation of the three JSONL readers over synthetic files and the production shell commands (SPEC §2.5):
 * paging back past lines larger than a read, paging forward again, opening the window at a prompt and indexing every
 * prompt. Each test runs once per harness, because the readers share one window but not their commands or mappers.
 */
class ChatHistoryNavigationTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** The production command on this host, which can fail one call or stop before it to change the machine meanwhile. */
    private class Wire(home: File) : ChatExec {
        private val local = LocalTranscriptExec(home)
        val calls: MutableList<List<String>> get() = local.calls

        /** Fails the call after this many more, once. */
        var failAfter: Int = -1

        /** Runs once, after the next command answered and before the reader sees it. */
        var meanwhile: (suspend () -> Unit)? = null

        override suspend fun exec(argv: List<String>): ExecResult {
            if (failAfter == 0) local.nextFailure = IllegalStateException("transport lost")
            if (failAfter >= 0) failAfter--
            val result = local.exec(argv)
            meanwhile?.let {
                meanwhile = null
                it()
            }
            return result
        }

        fun clearCalls() = local.clearCalls()
    }

    /** One harness: its transcript file, its entries and the reader over them. */
    private class Harness(
        val name: String,
        val file: File,
        val machine: Wire,
        val reader: ChatTranscriptReader,
        val first: String,
        val user: (String) -> String,
        val reply: (String) -> String,
        val screenshot: (String, Int) -> String,
        val hidden: (String) -> String,
    ) {
        /** Replaces the transcript with [lines], after the harness's own first line when it has one. */
        fun write(vararg lines: String) = file.writeText(first + lines.joinToString("") { it + "\n" })

        fun append(vararg lines: String) = file.appendText(lines.joinToString("") { it + "\n" })
    }

    @Before
    fun setUp() {
        assumeTrue("POSIX base64/head/tail are needed for the filesystem tests", LocalTranscriptExec.available())
    }

    private fun asset(path: String): String = File(Fixtures.repoRoot(), "app/src/main/assets/$path").readText()

    private fun terminal(argv: List<String>): Terminal = Terminal(
        address = "t1",
        name = argv.first(),
        argv = argv,
        cwd = CWD,
        labels = emptyMap(),
        state = TerminalState.Live,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = 900_000L,
        finishedMs = null,
        title = null,
        pid = PID,
        signal = null,
        reason = null,
        keep = false,
        agentApp = argv.first(),
        foreground = Foreground(pid = PID, name = argv.first(), argv = argv, cwd = CWD),
    )

    private fun claude(block: Long = 700L): Harness {
        val home = temp.newFolder()
        File(home, ".claude/sessions").mkdirs()
        File(home, ".claude/sessions/$PID.json").writeText("""{"pid":$PID,"sessionId":"sid1","cwd":"$CWD"}""")
        val file = File(home, ".claude/projects/${ClaudeSession.projectDir(CWD)}/sid1.jsonl")
        file.parentFile?.mkdirs()
        val machine = Wire(home)
        return Harness(
            name = "claude",
            file = file,
            machine = machine,
            reader = ClaudeTranscriptReader(terminal(listOf("claude")), asset(ClaudeTranscriptCommand.ASSET_PATH), machine, block) { 0L },
            first = "",
            user = { """{"type":"user","message":{"content":"$it"}}""" },
            reply = { """{"type":"assistant","message":{"content":[{"type":"text","text":"$it"}]}}""" },
            screenshot = { text, bytes ->
                """{"type":"user","message":{"content":[{"type":"text","text":"$text"},""" +
                    """{"type":"image","source":{"type":"base64","data":"${"A".repeat(bytes)}"}}]}}"""
            },
            hidden = { """{"type":"user","message":{"content":"$it"},"isMeta":true}""" },
        )
    }

    private fun codex(block: Long = 700L): Harness {
        val home = temp.newFolder()
        val file = File(home, ".codex/sessions/2026/11/29/rollout-2026-11-29T10-00-00-$UUID.jsonl")
        file.parentFile?.mkdirs()
        val machine = Wire(home)
        fun item(body: String) = """{"type":"event_msg","payload":{"type":"item_completed","item":{$body}}}"""
        return Harness(
            name = "codex",
            file = file,
            machine = machine,
            reader = CodexTranscriptReader(terminal(listOf("codex")), asset(CodexTranscriptCommand.ASSET_PATH), machine, block) { 1L },
            first = """{"timestamp":"1970-01-01T00:16:40Z","type":"session_meta","payload":{"id":"$UUID","session_id":"$UUID",""" +
                """"timestamp":"1970-01-01T00:16:40Z","cwd":"$CWD","source":"cli"}}""" + "\n",
            user = { item(""""type":"UserMessage","content":[{"type":"text","text":"$it"}]""") },
            reply = { item(""""type":"AgentMessage","content":[{"type":"Text","text":"$it"}]""") },
            screenshot = { text, bytes ->
                item(
                    """"type":"UserMessage","content":[{"type":"text","text":"$text"},""" +
                        """{"type":"image","image_url":"${"A".repeat(bytes)}"}]""",
                )
            },
            hidden = { item(""""type":"UserMessage","content":[{"type":"text","text":"<environment_context>$it"}]""") },
        )
    }

    private fun antigravity(block: Long = 700L): Harness {
        val home = temp.newFolder()
        val file = File(home, ".gemini/antigravity-cli/brain/$UUID/.system_generated/logs/transcript_full.jsonl")
        file.parentFile?.mkdirs()
        val machine = Wire(home)
        val terminal = terminal(listOf("agy", "--conversation", UUID))
        return Harness(
            name = "antigravity",
            file = file,
            machine = machine,
            reader = AntigravityTranscriptReader(terminal, asset(AntigravityTranscriptCommand.ASSET_PATH), machine, block) { 1L },
            first = "",
            user = { """{"type":"USER_INPUT","content":"$it","status":"DONE"}""" },
            reply = { """{"type":"PLANNER_RESPONSE","thinking":"","content":"$it","status":"DONE"}""" },
            screenshot = { text, bytes ->
                """{"type":"USER_INPUT","content":"$text","media":[{"mime_type":"image/png","data":"${"A".repeat(bytes)}"}]}"""
            },
            hidden = { """{"type":"USER_INPUT","content":"/model $it"}""" },
        )
    }

    private fun texts(read: ChatRead): List<String> = read.items.mapNotNull {
        when (it) {
            is ChatItem.User -> it.text
            is ChatItem.Assistant -> it.text
            else -> null
        }
    }

    /** C1: a poll between two pages used to undo the progress a page made inside a line larger than one read. */
    private fun pollsBetweenPagesNeverUndoProgress(h: Harness) = runBlocking {
        h.write(h.user("first"), h.reply("x".repeat(1024 * 1024)), h.user("last"))
        var read = h.reader.refresh()
        assertEquals(h.name, listOf("last"), texts(read))
        h.machine.clearCalls()
        var taps = 0
        while (read.hasEarlier && taps < 12) {
            h.reader.earlier()
            read = h.reader.refresh()
            taps++
        }
        assertFalse("${h.name}: still paging after $taps taps and ${h.machine.calls.size} execs", read.hasEarlier)
        assertEquals(h.name, "first", texts(read).first())
        assertTrue("${h.name}: ${h.machine.calls.size} execs", h.machine.calls.size <= 12)
    }

    @Test
    fun claudePollsBetweenPagesNeverUndoProgress() = pollsBetweenPagesNeverUndoProgress(claude())

    @Test
    fun codexPollsBetweenPagesNeverUndoProgress() = pollsBetweenPagesNeverUndoProgress(codex())

    @Test
    fun antigravityPollsBetweenPagesNeverUndoProgress() = pollsBetweenPagesNeverUndoProgress(antigravity())

    private fun prompts(read: ChatRead): List<ChatItem.User> = read.items.filterIsInstance<ChatItem.User>()

    /** The id of the first item of a line, as every mapper derives it. */
    private fun Harness.idAt(offset: Long): Long = offset * 4096L

    private suspend fun Harness.indexAll(): ChatPromptIndex {
        var index = reader.indexPrompts()
        var calls = 1
        while (!index.complete && !index.failed && calls++ < 5_000) index = reader.indexPrompts()
        return index
    }

    /** Every prompt id the window shows while paging from the tail to the start. */
    private suspend fun Harness.pageAll(): List<ChatPrompt> {
        var read = reader.refresh()
        val found = sortedMapOf<Long, String>()
        prompts(read).forEach { found[it.id] = it.text }
        var pages = 0
        while (read.hasEarlier && pages++ < 200) {
            read = reader.earlier()
            assertEquals(name, ChatReadStatus.Ready, read.status)
            prompts(read).forEach { found[it.id] = it.text }
        }
        assertFalse(name, read.hasEarlier)
        return found.map { ChatPrompt(it.key, it.value) }
    }

    /** C2: hidden entries fill whole pages, and one request still brings something to see. */
    private fun oneRequestCrossesInvisiblePages(h: Harness) = runBlocking {
        val noise = h.hidden("n".repeat(1_000))
        h.write(h.user("first"), *Array(700) { noise }, h.user("last"))
        assertEquals(h.name, listOf("last"), texts(h.reader.refresh()))
        h.machine.clearCalls()

        val read = h.reader.earlier()

        assertEquals(h.name, listOf("first", "last"), texts(read))
        assertTrue("${h.name}: ${h.machine.calls.size} execs", h.machine.calls.size in 2..4)
    }

    @Test
    fun claudeOneRequestCrossesInvisiblePages() = oneRequestCrossesInvisiblePages(claude())

    @Test
    fun codexOneRequestCrossesInvisiblePages() = oneRequestCrossesInvisiblePages(codex())

    @Test
    fun antigravityOneRequestCrossesInvisiblePages() = oneRequestCrossesInvisiblePages(antigravity())

    /** A failure after a page keeps that page and says Ready; the next request goes on from there. */
    private fun aFailureAfterAPageKeepsIt(h: Harness) = runBlocking {
        val noise = h.hidden("n".repeat(1_000))
        h.write(h.user("first"), *Array(700) { noise }, h.user("last"))
        h.reader.refresh()
        h.machine.clearCalls()
        h.machine.failAfter = 1
        val partial = h.reader.earlier()
        assertEquals(h.name, ChatReadStatus.Ready, partial.status)
        assertEquals(h.name, listOf("last"), texts(partial))
        val spent = h.machine.calls.size
        assertEquals(h.name, listOf("first", "last"), texts(h.reader.earlier()))
        assertTrue("${h.name}: the first page is not read again", h.machine.calls.size - spent < 3)

        h.machine.failAfter = 0
        assertEquals(h.name, ChatReadStatus.Ready, h.reader.earlier().status)
    }

    @Test
    fun claudeAFailureAfterAPageKeepsIt() = aFailureAfterAPageKeepsIt(claude())

    @Test
    fun codexAFailureAfterAPageKeepsIt() = aFailureAfterAPageKeepsIt(codex())

    @Test
    fun antigravityAFailureAfterAPageKeepsIt() = aFailureAfterAPageKeepsIt(antigravity())

    /** C4: the whole tail is inside one huge line, and the chat is still not blank. */
    private fun aTailInsideAGiantLineIsNotBlank(h: Harness) = runBlocking {
        h.write(h.user("before"), h.hidden("h".repeat(400 * 1024)))
        val read = h.reader.refresh()
        assertEquals(h.name, ChatReadStatus.Ready, read.status)
        assertEquals(h.name, listOf("before"), texts(read))
        assertFalse(h.name, read.detached)
    }

    @Test
    fun claudeATailInsideAGiantLineIsNotBlank() = aTailInsideAGiantLineIsNotBlank(claude())

    @Test
    fun codexATailInsideAGiantLineIsNotBlank() = aTailInsideAGiantLineIsNotBlank(codex())

    @Test
    fun antigravityATailInsideAGiantLineIsNotBlank() = aTailInsideAGiantLineIsNotBlank(antigravity())

    /** C5: a prompt with a pasted screenshot keeps its text, image and id going back, appended live and jumped to. */
    private fun aScreenshotPromptIsShownFromEverySide(h: Harness) = runBlocking {
        val line = h.screenshot("look at this", 400 * 1024)
        h.write(h.user("first"), h.reply("one"), line, h.reply("two"), h.user("last"))
        val offset = h.first.length + h.user("first").length + h.reply("one").length + 2L
        val expected = ChatItem.User(h.idAt(offset), "look at this", images = 1)

        h.reader.refresh()
        var read = h.reader.earlier()
        while (read.hasEarlier) read = h.reader.earlier()
        assertEquals("${h.name} back", listOf("first", "look at this", "last"), prompts(read).map { it.text })
        assertEquals("${h.name} back", expected, prompts(read)[1])

        h.machine.clearCalls()
        val sought = h.reader.seek(expected.id)
        assertEquals("${h.name} seek", 1, h.machine.calls.size)
        assertEquals("${h.name} seek", expected, sought.items.single())
        assertTrue("${h.name} seek", sought.detached && sought.hasEarlier)
        val on = h.reader.later()
        assertEquals("${h.name} later", listOf("look at this", "two", "last"), texts(on))
        assertEquals("${h.name} later", expected, on.items.first())
        assertFalse("${h.name} later", on.detached)

        val appendedAt = h.file.length()
        h.append(line, h.reply("three"))
        val live = h.reader.refresh()
        assertEquals("${h.name} append", expected.copy(id = h.idAt(appendedAt)), prompts(live).last())
        assertEquals("${h.name} append", "three", texts(live).last())
    }

    @Test
    fun claudeAScreenshotPromptIsShownFromEverySide() = aScreenshotPromptIsShownFromEverySide(claude())

    @Test
    fun codexAScreenshotPromptIsShownFromEverySide() = aScreenshotPromptIsShownFromEverySide(codex())

    @Test
    fun antigravityAScreenshotPromptIsShownFromEverySide() = aScreenshotPromptIsShownFromEverySide(antigravity())

    /** A jump runs one command, starts exactly at the prompt, and reading on reaches the live end without gaps. */
    private fun aJumpOpensAtThePromptAndReadsOnToTheEnd(h: Harness) = runBlocking {
        h.write(*Array(1_500) { index -> if (index % 3 == 0) h.user("p-$index") else h.reply("r-$index-" + "z".repeat(900)) })
        h.reader.refresh()
        val index = h.indexAll()
        val target = index.prompts[7]
        assertEquals(h.name, "p-21", target.text)

        h.machine.clearCalls()
        var read = h.reader.seek(target.id)

        assertEquals(h.name, 1, h.machine.calls.size)
        assertEquals(h.name, target.id, read.items.first().id)
        assertTrue(h.name, read.detached && read.hasEarlier)
        assertEquals("${h.name}: a poll leaves the place alone", read.items, h.reader.refresh().items)

        val seen = LinkedHashSet(texts(read))
        var pages = 0
        while (read.detached && pages++ < 20) {
            read = h.reader.later()
            assertEquals(h.name, ChatReadStatus.Ready, read.status)
            seen += texts(read)
        }
        assertFalse("${h.name} after $pages pages", read.detached)
        assertEquals(h.name, (21 until 1_500).toList(), seen.map { it.split("-")[1].toInt() })
        h.append(h.user("fresh"))
        h.reader.updateReading(atTail = true)
        assertEquals("${h.name}: live again", "fresh", texts(h.reader.refresh()).last())
        h.machine.clearCalls()
        assertEquals(h.name, "fresh", texts(h.reader.later()).last())
        assertEquals("${h.name}: a live window has nothing later", 0, h.machine.calls.size)

        val before = h.reader.refresh()
        for (bad in listOf(target.id + 4096L * 3, -1L)) {
            val refused = h.reader.seek(bad)
            assertEquals(h.name, ChatReadStatus.ReadError, refused.status)
            assertEquals(h.name, before.items, refused.items)
        }
        h.machine.failAfter = 0
        val failed = h.reader.seek(target.id)
        assertEquals(h.name, ChatReadStatus.ReadError, failed.status)
        assertEquals("${h.name}: a failed jump keeps the window", before.items, failed.items)
        assertFalse(h.name, failed.detached)
    }

    @Test
    fun claudeAJumpOpensAtThePromptAndReadsOnToTheEnd() = aJumpOpensAtThePromptAndReadsOnToTheEnd(claude(block = 256L * 1024))

    @Test
    fun codexAJumpOpensAtThePromptAndReadsOnToTheEnd() = aJumpOpensAtThePromptAndReadsOnToTheEnd(codex(block = 256L * 1024))

    @Test
    fun antigravityAJumpOpensAtThePromptAndReadsOnToTheEnd() = aJumpOpensAtThePromptAndReadsOnToTheEnd(antigravity(block = 256L * 1024))

    /** One turn over the caps between small ones: a prompt, 400 calls of 15 KB and the reply (SPEC §2.5). */
    private fun turnOverTheCaps(): Harness = claude().also { h ->
        val command = "x".repeat(15_000)
        val calls = Array(400) {
            """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t$it","name":"Bash","input":{"command":"$command"}}]}}"""
        }
        h.write(h.user("old"), h.reply("old reply"), h.user("big"), *calls, h.reply("done"))
    }

    @Test
    fun askedPagesCrossATurnOverTheCapsAndUnaskedOnesKeepTheTailLive() = runBlocking {
        val h = turnOverTheCaps()
        h.reader.updateReading(atTail = true)
        var read = h.reader.refresh()
        repeat(40) { read = h.reader.earlier() }
        assertFalse("filling the screen leaves the window live", read.detached)
        assertEquals("done", texts(read).last())
        assertTrue(read.hasEarlier && "big" !in texts(read))

        h.reader.updateReading(atTail = false)
        var pages = 0
        while (read.hasEarlier && pages++ < 60) {
            val before = read.items.first().id
            read = h.reader.earlier()
            assertTrue("page $pages did not advance", read.items.first().id < before)
        }
        assertFalse("still paging after $pages pages", read.hasEarlier)
        assertEquals(listOf("old", "old reply", "big"), texts(read))
        assertTrue(read.detached)
    }

    @Test
    fun readingOnFromThePromptOfATurnOverTheCapsReachesItsReplyAndTheLiveEnd() = runBlocking {
        val h = turnOverTheCaps()
        h.reader.refresh()
        var read = h.reader.seek(h.indexAll().prompts.single { it.text == "big" }.id)
        val seen = LinkedHashSet(read.items.map { it.id })
        var pages = 0
        while (read.detached && pages++ < 60) {
            val before = read.items.last().id
            read = h.reader.later()
            assertTrue("page $pages did not advance", read.items.last().id > before)
            seen += read.items.map { it.id }
        }
        assertFalse("still detached after $pages pages", read.detached)
        assertEquals("done", texts(read).last())
        assertEquals("the prompt, every call and the reply", 402, seen.size)
        h.append(h.user("fresh"))
        h.reader.updateReading(atTail = true)
        assertEquals("fresh", texts(h.reader.refresh()).last())
    }

    /** The index lists the prompts paging shows, then only scans what was added, and starts over on a shorter file. */
    private fun theIndexListsThePromptsPagingShows(h: Harness) = runBlocking {
        val long = "é漢😀".repeat(600)
        h.write(
            h.user("first"),
            h.reply("one"),
            h.hidden("plumbing"),
            h.user(long),
            h.reply("x".repeat(300 * 1024)),
            h.screenshot("shot", 300 * 1024),
            h.hidden("x".repeat(300 * 1024)),
            *Array(40) { h.user("p-$it") },
            h.user("""quoted \"isMeta\":true and \"type\":\"tool_result\" text"""),
        )
        h.file.appendText(h.user("unfinished"))
        val paged = h.pageAll()
        val index = h.indexAll()

        assertTrue(h.name, index.complete)
        assertEquals(h.name, paged.map { it.id }, index.prompts.map { it.id })
        assertEquals(h.name, 44, index.prompts.size)
        for ((shown, found) in paged.zip(index.prompts)) {
            assertEquals(h.name, shown.text.take(100), found.text.take(100))
        }

        h.machine.clearCalls()
        assertEquals(h.name, index, h.reader.indexPrompts())
        h.append("", h.user("added"))
        assertEquals(h.name, listOf("unfinished", "added"), h.indexAll().prompts.drop(44).map { it.text })

        h.write(h.user("only"))
        assertEquals("${h.name}: a shorter file", listOf("only"), h.indexAll().prompts.map { it.text })
    }

    @Test
    fun claudeTheIndexListsThePromptsPagingShows() = theIndexListsThePromptsPagingShows(claude())

    @Test
    fun codexTheIndexListsThePromptsPagingShows() = theIndexListsThePromptsPagingShows(codex())

    @Test
    fun antigravityTheIndexListsThePromptsPagingShows() = theIndexListsThePromptsPagingShows(antigravity())

    /** A failed or endless-looking scan is reported, and what was found stays. */
    @Test
    fun aFailedIndexCallKeepsWhatWasFound() = runBlocking {
        val h = claude(block = 1L)
        h.write(h.user("a"), h.user("b"))
        assertTrue("no session is known before the first read", h.reader.indexPrompts().failed)
        h.reader.refresh()
        assertEquals(listOf("a"), h.reader.indexPrompts().prompts.map { it.text })
        h.machine.failAfter = 0
        val failed = h.reader.indexPrompts()
        assertTrue(failed.failed)
        assertEquals(listOf("a"), failed.prompts.map { it.text })
        assertEquals(listOf("a", "b"), h.reader.indexPrompts().prompts.map { it.text })
    }

    /** The answer of a scan that a session change overtook belongs to nobody. */
    @Test
    fun anIndexAnswerOfTheOldSessionIsDropped() = runBlocking {
        val h = claude(block = 1L)
        h.write(h.user("old a"), h.user("old b"))
        h.reader.refresh()
        h.reader.indexPrompts()
        val home = h.file.parentFile!!.parentFile!!.parentFile!!
        h.machine.meanwhile = {
            File(home, "sessions/$PID.json").writeText("""{"pid":$PID,"sessionId":"sid2","cwd":"$CWD"}""")
            File(h.file.parentFile, "sid2.jsonl").writeText(h.user("new") + "\n")
            assertTrue(h.reader.refresh().sessionChanged)
        }
        assertTrue(h.reader.indexPrompts().prompts.isEmpty())
        assertEquals(listOf("new"), h.indexAll().prompts.map { it.text })
    }

    /** What Claude Code hides by fields written after the text, on small and on clipped lines alike. */
    @Test
    fun claudeIndexFiltersExactlyLikeTheWindow() = runBlocking {
        val h = claude(block = 64L * 1024)
        fun entry(content: String, after: String = "") = """{"isSidechain":false,"type":"user","message":{"role":"user","content":$content}$after}"""
        fun queued(text: String, kind: String) =
            """{"isSidechain":false,"attachment":{"type":"queued_command","prompt":"$text","origin":{"kind":"$kind"}},"type":"attachment"}"""
        val big = "B".repeat(300 * 1024)
        val image = """{"type":"image","source":{"type":"base64","data":"$big"}}"""
        val long = "q".repeat(5_000)
        h.write(
            entry("\"typed\"", ""","origin":{"kind":"human"},"promptSource":"typed","turnOrigin":{"kind":"peer"}"""),
            entry("\"peer\"", ""","origin":{"kind":"peer"}"""),
            entry("\"turn\"", ""","turnOrigin":{"kind":"task-notification"}"""),
            entry("\"system\"", ""","promptSource":"system""""),
            entry("\"compact\"", ""","isCompactSummary":true"""),
            """{"isSidechain":true,"type":"user","message":{"content":"side"}}""",
            entry("[$image]", ""","isMeta":true"""),
            entry("""[{"type":"text","text":"meta"},$image]""", ""","isMeta":true"""),
            entry("""[$image,{"type":"text","text":"image first"}]""".replace(big, "C".repeat(5_000))),
            entry("""[{"type":"tool_result","tool_use_id":"t","content":"${"o".repeat(4_000)}"}]""", ""","toolUseResult":{"stdout":""}"""),
            entry("""[{"type":"tool_result","tool_use_id":"t","content":[{"type":"text","text":"nested"}]}]"""),
            entry("""[{"type":"tool_result","tool_use_id":"t","content":"${"o".repeat(4_000)}"},{"type":"text","text":"beside a result"}]"""),
            queued(long, "human"),
            queued("not typed", "task-notification"),
            entry("\"$long\"", ""","origin":{"kind":"human"}"""),
            entry("\"<command-name>/model</command-name>\""),
            entry("\"<command-name>/review</command-name>\""),
            entry("\"[Request interrupted by user]\""),
            entry("\"last\""),
        )
        val paged = h.pageAll()
        assertEquals(
            listOf("typed", "image first", "beside a result", "q".repeat(20), "/review", "last"),
            paged.map { it.text.take(20) },
        )
        assertEquals(paged.map { it.id }, h.indexAll().prompts.map { it.id })
    }

    /** Context blocks before the text are longer than what a candidate keeps. */
    @Test
    fun codexAndAntigravityIndexThePromptBehindALongContextBlock() = runBlocking {
        for (h in listOf(codex(), antigravity())) {
            val block = "<context>" + "c".repeat(5_000) + "</context>"
            h.write(h.user("$block real"), h.user(block), h.user("<USER_REQUEST>" + "u".repeat(4_000) + "</USER_REQUEST>"))
            val paged = h.pageAll()
            val index = h.indexAll()
            assertEquals(h.name, paged.map { it.id }, index.prompts.map { it.id })
            assertEquals(h.name, listOf("real"), index.prompts.take(1).map { it.text })
        }
    }

    private companion object {
        const val CWD: String = "/home/u/project"
        const val PID: Long = 999_999_999L
        const val UUID: String = "01a2b3c4-0000-7000-8000-000000000001"
    }
}
