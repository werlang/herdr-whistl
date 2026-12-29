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

/** A valid `ses_…` id so demo OpenCode model switches keep the session seam happy. */
private const val DEMO_SESSION_ID: String = "ses_demo"

/** The conversation a demo agent shows, and the state a screenshot can put it in. */
data class DemoConversation(
    val status: ChatReadStatus = ChatReadStatus.Ready,
    val items: List<ChatItem> = demoConversation(),
    val earlier: List<ChatItem> = demoEarlier(),
) {
    /** Whether the demo has a page before [items] that was not loaded yet. */
    val hasEarlier: Boolean get() = earlier.isNotEmpty()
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

    /** A reader that returns the seeded conversation, optionally with one earlier page. */
    private class DemoReader(private var conversation: DemoConversation) : ChatTranscriptReader {
        private var earlierLoaded = false

        override val hasEarlier: Boolean
            get() = !earlierLoaded && conversation.hasEarlier

        override suspend fun refresh(): ChatRead = ChatRead(
            status = conversation.status,
            items = conversation.items,
            hasEarlier = hasEarlier,
            sessionId = DEMO_SESSION_ID,
        )

        override suspend fun earlier(): ChatRead {
            if (earlierLoaded || conversation.earlier.isEmpty()) return refresh()
            earlierLoaded = true
            val combined = conversation.earlier + conversation.items
            conversation = conversation.copy(items = combined, earlier = emptyList())
            return ChatRead(
                status = ChatReadStatus.Ready,
                items = combined,
                hasEarlier = false,
                sessionId = DEMO_SESSION_ID,
            )
        }

        /** The demo's window always reaches its newest message. */
        override suspend fun later(): ChatRead = refresh()

        override suspend fun seek(promptId: Long): ChatRead {
            if (conversation.items.none { it.id == promptId }) earlier()
            val read = refresh()
            return if (read.items.any { it.id == promptId }) read else read.copy(status = ChatReadStatus.ReadError)
        }

        override suspend fun indexPrompts(): ChatPromptIndex = ChatPromptIndex(
            prompts = (conversation.earlier + conversation.items).filterIsInstance<ChatItem.User>().map { ChatPrompt(it.id, it.text) },
            complete = true,
        )

        override suspend fun latest(): ChatRead {
            earlierLoaded = false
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
