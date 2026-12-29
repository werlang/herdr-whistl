package io.github.werlang.whistl.demo

import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatHarnessIdentity
import io.github.werlang.whistl.core.chat.ChatHarnessNames
import io.github.werlang.whistl.core.chat.ChatNoticeKind
import io.github.werlang.whistl.core.chat.ChatNoticeLevel
import io.github.werlang.whistl.core.chat.ChatPrompt
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatRead
import io.github.werlang.whistl.core.chat.ChatReadStatus
import io.github.werlang.whistl.core.chat.ChatToolStatus
import io.github.werlang.whistl.core.chat.ChatTranscriptReader
import io.github.werlang.whistl.core.chat.ChatTranscriptService
import io.github.werlang.whistl.core.chat.TerminalHarness
import io.github.werlang.whistl.domain.Terminal
import kotlinx.coroutines.awaitCancellation

/** A valid `ses_…` id so demo OpenCode model switches keep the session seam happy. */
private const val DEMO_SESSION_ID: String = "ses_demo"

/**
 * The conversation a demo agent shows, and the state a screenshot can put it in.
 *
 * @property items the window a first read returns.
 * @property earlier the page before [items].
 * @property older the pages before [earlier], the nearest first.
 * @property servedPages how many pages arrive; the next one stays in flight for ever, so a screenshot can hold it.
 */
data class DemoConversation(
    val status: ChatReadStatus = ChatReadStatus.Ready,
    val items: List<ChatItem> = demoConversation(),
    val earlier: List<ChatItem> = demoEarlier(),
    val older: List<List<ChatItem>> = emptyList(),
    val servedPages: Int = Int.MAX_VALUE,
) {
    /** The pages before [items], the nearest first. */
    val pages: List<List<ChatItem>> get() = (listOf(earlier) + older).filter { it.isNotEmpty() }
}

/**
 * The debug-only chat transcript service (SPEC §4, §8). It recognises the demo's Claude Code terminals and returns a
 * synthetic conversation; the screenshots and the demo mode never contact a machine or read a real session file.
 */
class DemoChatTranscriptService : ChatTranscriptService {
    private val conversations = HashMap<String, DemoConversation>()

    /**
     * Replaces the conversation of one demo terminal, for a screenshot state.
     *
     * @param address the terminal address.
     * @param conversation the conversation to show.
     */
    fun set(address: String, conversation: DemoConversation) {
        conversations[address] = conversation
    }

    override fun identify(terminal: Terminal): ChatHarnessIdentity =
        if (supports(terminal)) {
            ChatHarnessIdentity.Supported(adapterId = "demo-claude", displayName = "Claude Code")
        } else {
            ChatHarnessIdentity.Unsupported(ChatHarnessNames.unsupported(terminal))
        }

    override fun supports(terminal: Terminal): Boolean =
        TerminalHarness.matches(terminal, DEMO_CLAUDE_APPS, DEMO_CLAUDE_PROGRAMS)

    override fun open(machineId: String, terminal: Terminal): ChatTranscriptReader =
        DemoReader(conversations[terminal.address] ?: DemoConversation())

    private companion object {
        val DEMO_CLAUDE_APPS: Set<String> = setOf("claude-code")
        val DEMO_CLAUDE_PROGRAMS: Set<String> = setOf("claude", "claude-code")
    }

    /** A reader that returns the seeded conversation and its earlier pages, one per call. */
    private class DemoReader(private val conversation: DemoConversation) : ChatTranscriptReader {
        private val pages = conversation.pages
        private var loaded = 0

        /** The loaded window, oldest first. */
        private val window: List<ChatItem>
            get() = pages.take(loaded).asReversed().flatten() + conversation.items

        override val hasEarlier: Boolean
            get() = loaded < pages.size

        override suspend fun refresh(): ChatRead = ChatRead(
            status = conversation.status,
            items = window,
            hasEarlier = hasEarlier,
            sessionId = DEMO_SESSION_ID,
        )

        override suspend fun earlier(): ChatRead {
            if (!hasEarlier) return refresh()
            if (loaded >= conversation.servedPages) awaitCancellation()
            loaded++
            return refresh().copy(status = ChatReadStatus.Ready)
        }

        /** The demo's window always reaches its newest message. */
        override suspend fun later(): ChatRead = refresh()

        override suspend fun seek(promptId: Long): ChatRead {
            while (hasEarlier && window.none { it.id == promptId }) loaded++
            val read = refresh()
            return if (read.items.any { it.id == promptId }) read else read.copy(status = ChatReadStatus.ReadError)
        }

        override suspend fun indexPrompts(): ChatPromptIndex = ChatPromptIndex(
            prompts = (pages.asReversed().flatten() + conversation.items)
                .filterIsInstance<ChatItem.User>()
                .map { ChatPrompt(it.id, it.text) },
            complete = true,
        )

        override suspend fun latest(): ChatRead {
            loaded = 0
            return refresh()
        }
    }
}

/** The demo's current conversation: a prompt, thinking, a reply, one associated tool result and a closing reply. */
fun demoConversation(): List<ChatItem> = listOf(
    ChatItem.User(0, "Why is the parser test failing?"),
    ChatItem.Thought(1, "The failure is in the empty-input branch. I should read the parser first."),
    ChatItem.Assistant(
        2,
        "The parser rejects an empty line before it reaches the tokenizer. I will look at the branch that returns early.",
    ),
    ChatItem.Tool(
        id = 3,
        toolId = "tool-1",
        name = "Bash",
        title = "cargo test parser",
        output = "test parser::empty_input ... FAILED\nassertion failed: result.is_ok()",
        status = ChatToolStatus.Failed,
    ),
    ChatItem.Notice(4, ChatNoticeLevel.Info, ChatNoticeKind.Command, "/review"),
    ChatItem.Assistant(5, "The fix is to accept an empty line as an empty document and keep the EOF token."),
)

/** The demo's earlier page: what a session shows before the current conversation. */
fun demoEarlier(): List<ChatItem> = listOf(
    ChatItem.User(6, "Start by reading the parser module."),
    ChatItem.Assistant(7, "I will read `src/parser.rs` and its tests, then run the failing case."),
)

/**
 * Two runs of tool calls and thoughts: a finished one with a failure, and one whose last command still runs. The first
 * item of the finished run has the id [DEMO_TOOL_RUN_ID].
 */
fun demoToolRuns(): List<ChatItem> = listOf(
    ChatItem.User(0, "Make the lexer accept an empty line."),
    ChatItem.Thought(DEMO_TOOL_RUN_ID, "The lexer and its tests come first."),
    demoTool(2, "Read", "src/lexer.rs"),
    demoTool(3, "Read", "tests/lexer.rs"),
    demoTool(4, "Bash", "cargo test lexer", ChatToolStatus.Failed),
    ChatItem.Thought(5, "The empty line returns before the EOF token."),
    demoTool(6, "Edit", "src/lexer.rs"),
    ChatItem.Assistant(7, "The empty line now yields the EOF token. I will run the whole suite."),
    ChatItem.Thought(8, "The parser depends on the lexer, so both must pass."),
    demoTool(9, "Bash", "cargo build"),
    demoTool(10, "Bash", "cargo test --workspace", ChatToolStatus.Running),
)

/** The first item of the finished run of [demoToolRuns]. */
const val DEMO_TOOL_RUN_ID: Long = 1

private fun demoTool(id: Long, name: String, title: String, status: ChatToolStatus = ChatToolStatus.Done): ChatItem.Tool =
    ChatItem.Tool(id = id, toolId = "tool-$id", name = name, title = title, output = "", status = status)

/** The prompts of [demoLongSession], oldest first. */
val DEMO_SESSION_PROMPTS: List<String> = listOf(
    "Start by reading the parser module.",
    "List the grammar rules without a test.",
    "Add a test for each of them.",
    "Which rules allocate a new string?",
    "Make the tokenizer borrow its input.",
    "Measure the parser again.",
    "Write the release notes.",
)

/**
 * A session too long for its window: the last three prompts of [DEMO_SESSION_PROMPTS] are loaded, each followed by enough
 * replies that the top of the window stays far from the tail, and the first four are in earlier pages.
 */
fun demoLongSession(): DemoConversation {
    val turns = DEMO_SESSION_PROMPTS.mapIndexed { turn, prompt ->
        val first = turn * 100L
        listOf(ChatItem.User(first, prompt)) + List(12) { step ->
            ChatItem.Assistant(
                first + 1 + step,
                "Step ${step + 1}: I read the next part of the module, compared it with its tests and wrote down what each " +
                    "branch returns, so the following change stays small and easy to review.",
            )
        }
    }
    return DemoConversation(
        items = turns.takeLast(3).flatten(),
        earlier = turns[3],
        older = listOf(turns[2], turns[1], turns[0]),
    )
}
