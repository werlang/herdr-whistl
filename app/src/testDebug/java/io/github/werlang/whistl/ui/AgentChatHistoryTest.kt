package io.github.werlang.whistl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatPrompt
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatToolAction
import io.github.werlang.whistl.core.chat.ChatToolStatus
import io.github.werlang.whistl.core.chat.ClaudeSession
import io.github.werlang.whistl.core.chat.ClaudeTranscriptCommand
import io.github.werlang.whistl.core.chat.ClaudeTranscriptReader
import io.github.werlang.whistl.domain.Foreground
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.LocalTranscriptExec
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_EARLIER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_GROUP_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_LIST_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_ROW_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_SEARCH_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_SHEET_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_SEEK_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TAG
import io.github.werlang.whistl.ui.agent.ChatAvailability
import io.github.werlang.whistl.ui.agent.ChatItemRow
import io.github.werlang.whistl.ui.agent.ChatTranscript
import io.github.werlang.whistl.ui.agent.ChatUiState
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.WhistlTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * Moving through a long conversation (SPEC §2.5): pages that load by themselves, the reading position they must not move,
 * grouped tool calls, and the list of every prompt. The tests drive the real [ChatTranscript] over a scripted history.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
class AgentChatHistoryTest : ScreenHarness() {
    private val app get() = RuntimeEnvironment.getApplication()

    @get:Rule
    val temp = TemporaryFolder()

    /** A history whose pages arrive a moment after they are asked for, as a machine's do. */
    private class History(initial: ChatUiState, val pages: ArrayDeque<List<ChatItem>> = ArrayDeque()) {
        var state by mutableStateOf(initial)
        var asked by mutableIntStateOf(0)
        var later by mutableIntStateOf(0)
        var overlapped = false
        val tails = mutableListOf<Boolean>()
        val seeks = mutableListOf<Long>()
        val outline = mutableListOf<Boolean>()
        var cancels = 0

        /** For each earlier page, whether the user asked for it. */
        val askedByUser = mutableListOf<Boolean>()

        fun loadEarlier(byUser: Boolean) {
            askedByUser += byUser
            if (state.loadingEarlier) overlapped = true
            state = state.copy(loadingEarlier = true, earlierFailed = false)
            asked++
        }

        fun publish() {
            val page = pages.removeFirstOrNull().orEmpty()
            state = state.copy(items = page + state.items, loadingEarlier = false, hasEarlier = pages.isNotEmpty())
        }
    }

    private fun show(history: History, list: LazyListState = LazyListState()): LazyListState {
        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                LaunchedEffect(history.asked) {
                    if (history.asked > 0) {
                        delay(40)
                        history.publish()
                    }
                }
                ChatTranscript(
                    state = history.state,
                    onLoadEarlier = history::loadEarlier,
                    onRetry = {},
                    onJumpToLatest = {},
                    onReadingTail = { history.tails += it },
                    listState = list,
                    onLoadLater = { history.later++ },
                    onSeekPrompt = {
                        history.seeks += it
                        history.state = history.state.copy(seekingPrompt = it, seekFailed = false)
                    },
                    onCancelSeek = {
                        history.cancels++
                        history.state = history.state.copy(seekingPrompt = null, seekFailed = false)
                    },
                    onOutlineOpen = { history.outline += it },
                )
            }
        }
        composeRule.waitForIdle()
        return list
    }

    private fun ready(items: List<ChatItem>, hasEarlier: Boolean = false) =
        ChatUiState(availability = ChatAvailability.Ready, items = items, hasEarlier = hasEarlier)

    /** Replies of different heights, so an average height cannot pass for the real one. */
    private fun replies(from: Long, count: Int): List<ChatItem> =
        List(count) { ChatItem.Assistant(from + it, "reply ${from + it}" + "\nmore".repeat(it % 4)) }

    private fun tool(id: Long, status: ChatToolStatus = ChatToolStatus.Done, action: ChatToolAction = ChatToolAction.Command) =
        ChatItem.Tool(id, "t$id", "Bash", "command $id", "output $id", status, action)

    private fun swipeToOlder() {
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput { swipeDown() }
        settle()
    }

    /** Lets every page in flight land, and the ones they lead to: the clock does not wait for a delay by itself. */
    private fun settle() {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.waitForIdle()
    }

    /** The top of a row on screen, in pixels. */
    private fun LazyListState.topOf(key: String): Int? = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset

    // Infinite scroll

    @Test
    fun fivePagesLoadBySwipingAloneAndTheStartIsReached() {
        val pages = ArrayDeque((5 downTo 1).map { replies(it * 1000L, 40) })
        val history = History(ready(listOf<ChatItem>(ChatItem.User(1, "prompt")) + replies(9000, 60), hasEarlier = true), pages)
        val list = show(history)
        assertEquals("a tail longer than the screen loads nothing by itself", 0, history.asked)

        var swipes = 0
        while (swipes < 80 && composeRule.runOnIdle { history.state.hasEarlier || list.canScrollBackward }) {
            swipeToOlder()
            swipes++
        }
        println("AgentChatHistory start reached after $swipes swipes, ${history.asked} pages, 0 clicks")
        assertEquals(5, history.asked)
        assertFalse("two pages were in flight at once", history.overlapped)
        composeRule.onNodeWithText("reply 1000", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun pagesChainUpToTheBudgetOfAGestureAndStopWithoutOne() {
        // One short message a page: the top never gets far, so only the budget can stop the chain.
        val pages = ArrayDeque((1..60).map { listOf<ChatItem>(ChatItem.Assistant(5000L - it, "page $it")) })
        val history = History(ready(replies(9000, 3), hasEarlier = true), pages)
        show(history)
        settle()
        assertEquals("opening fills the screen with at most three pages", 3, history.asked)
        composeRule.mainClock.advanceTimeBy(5_000)
        composeRule.waitForIdle()
        assertEquals("it went on with no gesture", 3, history.asked)

        repeat(2) { round ->
            swipeToOlder()
            assertEquals("gesture ${round + 1}", 3 + 8 * (round + 1), history.asked)
        }
        assertEquals("only a gesture may leave the tail", List(3) { false } + List(16) { true }, history.askedByUser)
    }

    /** A detached window that fits the screen: the list cannot move, and the drag still says which way to load. */
    private fun fittingHistoryWindow(): History =
        History(ready(replies(9000, 3), hasEarlier = true).copy(detached = true), ArrayDeque(List(200) { emptyList() }))

    @Test
    fun aGestureLoadsOnlyTheWayItGoesEvenWhenTheListCannotScroll() {
        val history = fittingHistoryWindow()
        val list = show(history)
        settle()
        settle()
        assertEquals("opening", 3 to 0, history.asked to history.later)
        assertFalse(composeRule.runOnIdle { list.canScrollBackward || list.canScrollForward })

        swipeToOlder()
        assertEquals("a drag to older messages", 11 to 0, history.asked to history.later)
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput { swipeUp() }
        settle()
        assertEquals("a drag to newer messages", 11 to 1, history.asked to history.later)
    }

    @Test
    fun aGestureThatTurnsBackLoadsTheNewWay() {
        val history = fittingHistoryWindow()
        show(history)
        settle()
        val chat = composeRule.onNodeWithTag(AGENT_CHAT_TAG)
        chat.performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, 30f)) }
        }
        settle()
        assertEquals("the finger went down", 11 to 0, history.asked to history.later)
        // A finger never rests perfectly still: a slip shorter than the touch slop is not a turn.
        chat.performTouchInput { moveBy(Offset(0f, -4f)) }
        settle()
        assertEquals("the finger slipped", 11 to 0, history.asked to history.later)
        chat.performTouchInput { repeat(10) { moveBy(Offset(0f, -30f)) } }
        settle()
        assertEquals("the finger turned back", 11 to 1, history.asked to history.later)
        chat.performTouchInput { up() }
        settle()
        assertEquals("the finger left", 11 to 1, history.asked to history.later)
    }

    @Test
    fun anAccessibilityScrollLoadsOnlyTheWayItGoes() {
        val history = History(ready(replies(9000, 14), hasEarlier = true).copy(detached = true), ArrayDeque(List(200) { emptyList() }))
        show(history)
        settle()
        val opening = history.asked
        fun scrollBy(y: Float) {
            composeRule.onNodeWithTag(AGENT_CHAT_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, y) }
            settle()
        }
        scrollBy(200f)
        assertEquals("down", opening to 1, history.asked to history.later)
        scrollBy(-200f)
        assertEquals("up", opening + 8 to 1, history.asked to history.later)
    }

    /** A drag too short to hide the last row, so the tail is still followed. */
    private fun dragUpALittle() {
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput {
            down(center)
            repeat(10) {
                moveBy(Offset(0f, 30f))
                advanceEventTime(30)
            }
            advanceEventTime(300)
            up()
        }
        settle()
    }

    @Test
    fun aGestureThatNeededNoPageIsOverAndNothingIsAskedForItLater() {
        val tail = ChatItem.Assistant(9900, "tail" + "\nmore".repeat(60))
        val history = History(ready(replies(9000, 60) + tail, hasEarlier = true), ArrayDeque(List(20) { emptyList() }))
        show(history)
        dragUpALittle()
        assertEquals("the top was far", 0, history.asked)

        // The live window drops its oldest text and what is left fits the screen.
        composeRule.runOnIdle { history.state = history.state.copy(items = replies(9950, 3)) }
        settle()
        assertFalse("a past gesture asked for a page: ${history.askedByUser}", true in history.askedByUser)

        swipeToOlder()
        assertEquals("the next gesture has its pages", List(8) { true }, history.askedByUser)
    }

    /**
     * The production Claude reader over a synthetic transcript, told where the user reads as the view model tells it. The
     * agent works long after a short drag that loaded nothing: the chat stays live, with its last answer.
     */
    @Test
    fun aLongRunOfToolsAfterAShortDragStaysLive() {
        assumeTrue(LocalTranscriptExec.available())
        fun user(text: String) = """{"type":"user","message":{"content":"$text"}}""" + "\n"
        fun reply(text: String) = """{"type":"assistant","message":{"content":[{"type":"text","text":"$text"}]}}""" + "\n"
        val command = "x".repeat(1_000)
        fun call(id: Int) =
            """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t$id","name":"Bash","input":{"command":"$command"}}]}}""" + "\n"

        val home = temp.newFolder()
        File(home, ".claude/sessions").mkdirs()
        File(home, ".claude/sessions/$READER_PID.json").writeText("""{"pid":$READER_PID,"sessionId":"sid1","cwd":"/home/u/project"}""")
        val file = File(home, ".claude/projects/${ClaudeSession.projectDir("/home/u/project")}/sid1.jsonl")
        file.parentFile!!.mkdirs()
        val old = (0 until 400).joinToString("") { user("old prompt $it") + reply("old answer $it " + "y".repeat(600)) }
        file.writeText(old + user("question") + reply("A long answer that wraps over the lines. ".repeat(80)))
        val script = File(Fixtures.repoRoot(), "app/src/main/assets/${ClaudeTranscriptCommand.ASSET_PATH}").readText()
        val reader = ClaudeTranscriptReader(READER_TERMINAL, script, LocalTranscriptExec(home))

        var tail = true
        var state by mutableStateOf(ready(emptyList()))
        var requests by mutableIntStateOf(0)
        val asked = mutableListOf<Boolean>()
        fun read(earlier: Boolean) {
            reader.updateReading(tail && !(earlier && asked.last()))
            val result = runBlocking { if (earlier) reader.earlier() else reader.refresh() }
            state = ready(result.items, result.hasEarlier).copy(detached = result.detached)
        }
        fun poll(lines: String) {
            composeRule.runOnIdle {
                file.appendText(lines)
                read(earlier = false)
            }
            settle()
        }
        read(earlier = false)
        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                LaunchedEffect(requests) {
                    if (requests > 0) {
                        delay(40)
                        read(earlier = true)
                    }
                }
                ChatTranscript(
                    state = state,
                    onLoadEarlier = {
                        asked += it
                        state = state.copy(loadingEarlier = true)
                        requests++
                    },
                    onRetry = {},
                    onJumpToLatest = {},
                    onReadingTail = { tail = it },
                )
            }
        }
        settle()
        dragUpALittle()
        assertTrue("the drag left the tail, or loaded: $tail, $asked", tail && true !in asked)

        poll(user("do the big job"))
        for (batch in 0 until 40) poll((batch * 10 until batch * 10 + 10).joinToString("", transform = ::call))
        poll(reply("FINAL ANSWER"))
        assertFalse("a past gesture asked for a page: $asked", true in asked)
        assertFalse("the live chat was detached", state.detached)
        assertTrue("the last answer is not in the window", state.items.any { (it as? ChatItem.Assistant)?.text == "FINAL ANSWER" })
        composeRule.onNodeWithText("FINAL ANSWER", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aFailedPageWaitsForItsRetryAndNothingLoadsWhileTheWindowIsNotCurrent() {
        val history = History(ready(replies(9000, 3), hasEarlier = true).copy(earlierFailed = true), ArrayDeque(listOf(replies(1000, 40))))
        show(history)
        swipeToOlder()
        assertEquals("a failure was retried by itself", 0, history.asked)
        val retry = composeRule.onNodeWithTag(AGENT_CHAT_EARLIER_TAG)
        retry.assert(hasContentDescription(app.getString(R.string.agent_chat_retry_earlier)))
        assertTrue(retry.fetchSemanticsNode().size.height / composeRule.density.density >= MinTouchTarget.value - 0.5f)
        retry.performClick()
        settle()
        assertEquals("one tap clears the failure and loads", 1, history.asked)
        assertEquals("Retry is asked for", listOf(true), history.askedByUser)
        composeRule.onNodeWithTag(AGENT_CHAT_EARLIER_TAG).assertDoesNotExist()

        for (blocked in listOf(
            ready(replies(9000, 3), hasEarlier = true).copy(availability = ChatAvailability.Offline),
            ready(replies(9000, 3), hasEarlier = true).copy(sessionNotice = true),
            ready(replies(9000, 3), hasEarlier = true).copy(seekingPrompt = 5),
            ready(replies(9000, 3), hasEarlier = false),
        )) {
            composeRule.runOnIdle { history.state = blocked }
            swipeToOlder()
            assertEquals("a page was asked for in $blocked", 1, history.asked)
        }
    }

    @Test
    fun fillingAShortConversationKeepsFollowingItsTail() {
        val history = History(ready(listOf<ChatItem>(ChatItem.User(1, "prompt")) + replies(9000, 22), hasEarlier = true), ArrayDeque(listOf(replies(1000, 40))))
        val list = LazyListState()
        composeRule.mainClock.autoAdvance = false
        show(history, list)
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        val before = composeRule.runOnUiThread { list.topOf("chat-item-9021") }
        repeat(20) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.runOnUiThread { Snapshot.sendApplyNotifications() }
            val now = composeRule.runOnUiThread { list.topOf("chat-item-9021") }
            assertEquals("the tail moved while the page landed", before, now)
        }
        composeRule.runOnUiThread { assertEquals("the page did not land in those frames", 63, list.layoutInfo.totalItemsCount) }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(1, history.asked)
        assertFalse("following was lost", history.tails.contains(false))
        composeRule.runOnIdle { history.state = history.state.copy(items = history.state.items + ChatItem.Assistant(9900, "newest")) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("newest", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aHistoryWindowLoadsNewerPagesOnlyForAScrollAndGoingLiveDoesNotJump() {
        val history = History(ready(replies(1000, 30)).copy(detached = true))
        val list = show(history)
        composeRule.mainClock.advanceTimeBy(2_000)
        assertEquals("a newer page loaded with no gesture", 0, history.later)

        repeat(12) {
            composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        assertTrue("reaching the end asked for nothing", history.later > 0)
        val read = composeRule.runOnIdle { list.layoutInfo.visibleItemsInfo.first() }
        // The page reaches the end of the transcript, so the window is live again.
        composeRule.runOnIdle { history.state = history.state.copy(detached = false, items = history.state.items + replies(2000, 60)) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals("the new page was skipped", read.offset, list.topOf(read.key as String)) }
        assertEquals(false, history.tails.last())
    }

    @Test
    fun anAccessibilityScrollIsAGestureToo() {
        val history = History(ready(replies(9000, 60), hasEarlier = true), ArrayDeque(listOf(replies(1000, 40))))
        show(history)
        composeRule.onNodeWithTag(AGENT_CHAT_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -1500f) }
        composeRule.waitForIdle()
        assertEquals("the scroll did not stop following", false, history.tails.last())
    }

    // Reading position

    @Test
    fun aPageOfAnySizeLeavesTheMessageBeingReadWhereItIs() {
        val history = History(ready(replies(9000, 60)))
        val list = show(history)
        for ((round, size) in listOf(5, 100, 150, 400).withIndex()) {
            for (append in listOf(false, true)) {
                composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput { swipeDown(startY = centerY, endY = centerY + 330f) }
                composeRule.waitForIdle()
                val read = composeRule.runOnIdle { list.layoutInfo.visibleItemsInfo.first() }
                composeRule.mainClock.autoAdvance = false
                composeRule.runOnUiThread {
                    val from = 100_000L * (round + 1) + if (append) 50_000L else 0L
                    val tail = if (append) replies(from + 10_000L, 3) else emptyList()
                    history.state = history.state.copy(items = replies(from, size) + history.state.items + tail)
                    // With the clock stopped nothing else tells the composition about the write.
                    Snapshot.sendApplyNotifications()
                }
                var landed = -1
                // Every frame counts: a jump that is corrected later is still a jump.
                repeat(6) { frame ->
                    composeRule.mainClock.advanceTimeByFrame()
                    val top = composeRule.runOnUiThread { list.topOf(read.key as String) }
                    if (landed < 0 && composeRule.runOnUiThread { list.layoutInfo.totalItemsCount == history.state.items.size }) landed = frame
                    assertTrue(
                        "page of $size (append=$append), frame $frame: ${read.key} went from ${read.offset} to $top",
                        top != null && abs(top - read.offset) <= 1,
                    )
                }
                println("AgentChatHistory page of $size append=$append landed in frame $landed, moved 0..1 px")
                assertTrue("the page of $size never reached the list, so nothing was tested", landed in 0..3)
                composeRule.mainClock.autoAdvance = true
                composeRule.waitForIdle()
                assertTrue(abs(composeRule.runOnIdle { list.topOf(read.key as String)!! } - read.offset) <= 1)
                assertEquals("following came back", false, history.tails.last())
            }
        }
    }

    @Test
    fun aPageThatExtendsTheGroupBeingReadLeavesItWhereItIs() {
        val history = History(ready(listOf(tool(10), tool(11)) + replies(9000, 60)))
        val list = show(history)
        repeat(20) { if (list.canScrollBackward) swipeToOlder() }
        val top = composeRule.runOnIdle { list.topOf("chat-group-10") }
        composeRule.runOnIdle { history.state = history.state.copy(items = replies(1000, 30) + tool(8) + tool(9) + history.state.items) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(top, list.topOf("chat-group-8")) }
    }

    // Tool groups

    @Test
    fun aClosedGroupIsOneLineAndMeasuresAFractionOfItsRows() {
        val members = (0L until 20L).flatMap { listOf(tool(100 + it * 2), ChatItem.Thought(101 + it * 2, "thinking $it")) }
        val grouped = mutableStateOf(false)
        val list = LazyListState()
        composeRule.setContent {
            WhistlTheme(darkTheme = true) {
                if (grouped.value) {
                    ChatTranscript(state = ready(members), onLoadEarlier = {}, onRetry = {}, onJumpToLatest = {}, listState = list)
                } else {
                    // The rows as they were before grouping, one item each, all of them laid out.
                    LazyColumn(
                        state = list,
                        modifier = Modifier.requiredHeight(4_000.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) { items(members.size) { ChatItemRow(members[it]) } }
                }
            }
        }
        composeRule.waitForIdle()
        val density = composeRule.density.density
        val before = composeRule.runOnIdle {
            assertEquals(40, list.layoutInfo.visibleItemsInfo.size)
            list.layoutInfo.visibleItemsInfo.last().let { it.offset + it.size } / density
        }
        composeRule.runOnIdle { grouped.value = true }
        composeRule.waitForIdle()
        val after = composeRule.runOnIdle { list.layoutInfo.visibleItemsInfo.single().size / density }
        println("AgentChatHistory 20 tools + 20 thoughts: before=${before}dp after=${after}dp")
        assertEquals(48f, after, 0.5f)
        assertTrue(before > 40 * 48f)
    }

    @Test
    fun anOpenGroupKeepsItsMembersThroughAPageANewCallAndRecycling() {
        val calls = (100L until 140L).map { tool(it) }
        val history = History(ready(listOf<ChatItem>(ChatItem.User(1, "go")) + calls))
        val list = show(history)
        val header = { first: Long -> composeRule.onNodeWithTag(AGENT_CHAT_GROUP_TAG + first) }
        header(100).assert(hasContentDescription("Ran 40 commands, 40 tools"))
        header(100).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        header(100).performClick()
        composeRule.waitForIdle()
        header(100).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.runOnIdle {
            assertEquals("each member is a row of the list", 42, list.layoutInfo.totalItemsCount)
            assertTrue("every member was composed at once", list.layoutInfo.visibleItemsInfo.size < 20)
        }
        // A member's own output opens under it.
        composeRule.onNodeWithText("command 100").performClick()
        composeRule.onNodeWithText("output 100", useUnmergedTree = true).assertIsDisplayed()

        // Scrolled away and back, extended at both ends: the group and the output are still open.
        repeat(6) {
            composeRule.onNodeWithTag(AGENT_CHAT_TAG).performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        composeRule.runOnIdle { history.state = history.state.copy(items = listOf(tool(98), tool(99)) + calls + tool(140, ChatToolStatus.Running)) }
        composeRule.waitForIdle()
        repeat(12) { swipeToOlder() }
        header(98).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        header(98).assert(hasContentDescription("Running 43 commands · command 140, 43 tools"))
        composeRule.onNodeWithText("output 100", useUnmergedTree = true).assertExists()
        header(98).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, list.layoutInfo.totalItemsCount) }
    }

    @Test
    fun aGroupSaysWhatItDidInEnglish() = assertGroupWords(
        "Read 2 files, ran 1 command and 1 more action, 1 failed, 4 tools",
        "2 thoughts",
    )

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun aGroupSaysWhatItDidInPortuguese() = assertGroupWords(
        "Leu 2 arquivos, executou 1 comando e mais 1 ação, 1 falhou, 4 ferramentas",
        "2 pensamentos",
    )

    private fun assertGroupWords(tools: String, thoughts: String) {
        show(
            History(
                ready(
                    listOf(
                        tool(1, action = ChatToolAction.Read), tool(2, action = ChatToolAction.Read),
                        tool(3, ChatToolStatus.Failed), tool(4, action = ChatToolAction.Plan),
                        ChatItem.Assistant(5, "between"),
                        ChatItem.Thought(6, "a"), ChatItem.Thought(7, "b"),
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag(AGENT_CHAT_GROUP_TAG + 1).assert(hasContentDescription(tools))
        composeRule.onNodeWithTag(AGENT_CHAT_GROUP_TAG + 6).assert(hasContentDescription(thoughts))
    }

    @Test
    fun jumpingToAPromptCountsRowsNotItems() {
        val items = (1L..30L).map { tool(it) } + ChatItem.User(50, "after the group") + replies(100, 40) + ChatItem.User(60, "last") + replies(200, 40)
        val list = show(History(ready(items)))
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_TAG).performClick()
        composeRule.waitForIdle()
        row(50).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(1, list.firstVisibleItemIndex)
            assertEquals(0, list.topOf("chat-item-50"))
        }
    }

    // Prompt list

    private fun row(id: Long) = composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_ROW_TAG + id)

    private fun longSession(): History {
        val index = ChatPromptIndex((1L..300L).map { ChatPrompt(it * 10, "prompt number $it") }, complete = true)
        val window = listOf<ChatItem>(ChatItem.User(3000, "prompt number 300")) + replies(90_000, 40)
        return History(ready(window, hasEarlier = true).copy(promptIndex = index))
    }

    @Test
    fun theOldestOfThreeHundredPromptsOpensWithOneSeekAtTheTop() {
        val history = longSession()
        val list = show(history)
        val pagesBefore = history.asked
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(true), history.outline)
        // The one being read is marked and in view.
        row(3000).assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_LIST_TAG).performScrollToNode(hasTestTag(AGENT_CHAT_OUTLINE_ROW_TAG + 10))
        composeRule.onNodeWithText("1. prompt number 1", useUnmergedTree = true).assertIsDisplayed()
        row(10).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(10L), history.seeks)
        row(10).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(R.string.agent_chat_outline_opening)))

        composeRule.runOnIdle {
            history.state = history.state.copy(
                items = listOf<ChatItem>(ChatItem.User(10, "prompt number 1"), ChatItem.Assistant(11, "short"), ChatItem.User(20, "prompt number 2")),
                seekingPrompt = null,
                detached = true,
                hasEarlier = true,
            )
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(5_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_SHEET_TAG).assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals("the prompt is not at the top", 0, list.topOf("chat-item-10"))
            assertEquals(1, history.seeks.size)
            assertEquals("the jump loaded earlier pages", pagesBefore, history.asked)
            assertEquals("the jump loaded later pages", 0, history.later)
            assertEquals(false, history.tails.last())
        }
        assertEquals(listOf(true, false), history.outline)
    }

    @Test
    fun aJumpCanBeCancelledAndAFailureOffersRetry() {
        val history = longSession()
        show(history)
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_SEARCH_TAG).performTextInput("NUMBER 17")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("11 prompts").assertExists()
        row(3000).assertDoesNotExist()
        row(170).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.agent_chat_outline_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, history.cancels)

        row(170).performClick()
        composeRule.runOnIdle { history.state = history.state.copy(seekingPrompt = null, seekFailed = true) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_CHAT_SEEK_TAG).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.agent_chat_retry)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(170L, 170L, 170L), history.seeks)
    }

    @Test
    fun theListIsOfferedForOneLoadedPromptWithHistoryAndAFailedScanCanBeRetried() {
        val history = History(ready(listOf<ChatItem>(ChatItem.User(1, "only")) + replies(100, 40), hasEarlier = true).copy(indexing = true))
        show(history)
        composeRule.onNodeWithTag(AGENT_CHAT_OUTLINE_TAG).assert(hasContentDescription(app.getString(R.string.agent_chat_outline_all))).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.agent_chat_outline_indexing)).assertIsDisplayed()
        // Its place in the session is not known yet, so it has no number.
        row(1).assert(hasText("only"))
        composeRule.runOnIdle { history.state = history.state.copy(indexing = false, promptIndex = ChatPromptIndex(failed = true)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.agent_chat_retry)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(true, false, true), history.outline)
    }

    private companion object {
        /** A PID no process of this host has. */
        const val READER_PID: Long = 999_999_999L

        val READER_TERMINAL: Terminal = Terminal(
            address = "t1",
            name = "claude",
            argv = listOf("claude"),
            cwd = "/home/u/project",
            labels = emptyMap(),
            state = TerminalState.Live,
            status = null,
            turn = 0,
            exitCode = null,
            createdMs = null,
            finishedMs = null,
            title = null,
            pid = READER_PID,
            signal = null,
            reason = null,
            keep = false,
            agentApp = "claude-code",
            foreground = Foreground(pid = READER_PID, name = "claude", argv = listOf("claude"), cwd = "/home/u/project"),
        )
    }
}
