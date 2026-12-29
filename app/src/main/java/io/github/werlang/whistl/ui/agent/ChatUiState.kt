package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatQuestionStatus

/** Which surface of the Agent screen is showing. Terminal is the default (SPEC §2.5). */
typealias AgentViewMode = io.github.werlang.whistl.data.AgentViewMode

/**
 * Why the chat cannot show a conversation, or that it can. The values are deliberately distinct: "waiting for metadata"
 * is not a read failure, "offline" is not "the agent is not Claude Code", and a machine without `base64` has its own
 * answer because retrying cannot fix it.
 */
enum class ChatAvailability {
    /** The first read is in flight. */
    Loading,

    /** The conversation is current. */
    Ready,

    /** The terminal's harness has no adapter here, or the host lacks what the adapter needs (`python3`). */
    Unsupported,

    /** The harness was recognised, but the foreground PID or its session file is missing. */
    WaitingMetadata,

    /** The session exists, but its JSONL transcript has not been written yet. */
    WaitingTranscript,

    /** The database is in WAL mode without its sidecars; the read is retried without creating them. */
    WaitingDatabase,

    /** The machine has no connection. */
    Offline,

    /** The machine is connecting, so the read waits for it. */
    Connecting,

    /** The transcript or the machine could not be read; the screen offers Retry. */
    ReadError,

    /** The machine has no `base64`, so the fixed command cannot read a transcript there. Retry would not help. */
    NoBase64,

    /** The agent's program has finished; its last conversation is kept, but nothing new is read. */
    Finished,
}

/** Why [ChatAvailability.Unsupported] is showing. It never carries harness text. */
enum class ChatUnsupportedReason {
    /** No adapter in this build recognises the terminal's harness. */
    NoAdapter,

    /** The harness is OpenCode, but the machine has no `python3` to read its SQLite store. */
    MissingPython,
}

/**
 * What the chat surface shows.
 *
 * @property availability how far the reader got.
 * @property items the normalized conversation window.
 * @property blocks [items] already grouped, when the view model produced them; the screen groups any other list itself.
 * @property hasEarlier whether a backward page can be loaded.
 * @property loadingEarlier whether a backward page is in flight.
 * @property earlierFailed whether the last backward page failed; the list offers Retry over its top.
 * @property loadingLater whether a forward page of a detached window is in flight.
 * @property laterFailed whether the last forward page failed; it is not retried until asked again.
 * @property seekingPrompt the prompt the window is being opened at, while that read runs.
 * @property seekFailed whether the last attempt to open the window at a prompt failed; the window did not change.
 * @property promptIndex every prompt of the session found so far, or `null` before the outline was opened.
 * @property indexing whether the session is being scanned for prompts.
 * @property detached whether the window is showing history and new bytes are not appended until the reader pages forward to
 *   the end or jumps to latest.
 * @property sessionNotice whether to show the transient "the conversation started over" notice.
 * @property unsupportedReason why [ChatAvailability.Unsupported] is showing, when known.
 * @property unsupportedHarness the canonical or defensive harness name for [ChatUnsupportedReason.NoAdapter], or `null`
 *   when the terminal is only a plain shell.
 * @property reveal the newest reply's paced reveal, while one runs; [items] always keep the whole text.
 */
data class ChatUiState(
    val availability: ChatAvailability = ChatAvailability.Loading,
    val unsupportedReason: ChatUnsupportedReason? = null,
    val unsupportedHarness: String? = null,
    val items: List<ChatItem> = emptyList(),
    val blocks: ChatBlocks? = null,
    val hasEarlier: Boolean = false,
    val loadingEarlier: Boolean = false,
    val earlierFailed: Boolean = false,
    val loadingLater: Boolean = false,
    val laterFailed: Boolean = false,
    val seekingPrompt: Long? = null,
    val seekFailed: Boolean = false,
    val promptIndex: ChatPromptIndex? = null,
    val indexing: Boolean = false,
    val detached: Boolean = false,
    val sessionNotice: Boolean = false,
    val answeringQuestionIds: Set<Long> = emptySet(),
    val reveal: ChatReveal? = null,
) {
    /** The state once no page request is in flight any more, whatever its result was. */
    internal fun withoutPaging(): ChatUiState = copy(loadingEarlier = false, loadingLater = false, seekingPrompt = null)

    /** The state with the conversation dropped, for a window that belongs to another program or session. */
    internal fun withoutWindow(): ChatUiState = withoutPaging().copy(
        items = emptyList(),
        blocks = null,
        hasEarlier = false,
        earlierFailed = false,
        laterFailed = false,
        seekFailed = false,
        promptIndex = null,
        indexing = false,
        detached = false,
    )
}

/**
 * The id of the only question card that may be answered by tap: the last [ChatItem.Question] whose status is
 * [ChatQuestionStatus.Running] and which has no [ChatItem.User] item after it.
 *
 * @param items the normalized transcript items in order.
 * @return the active question's id, or `null` when no question is pending or the user already replied after it.
 */
internal fun activeQuestionId(items: List<ChatItem>): Long? {
    val lastRunningIndex = items.indexOfLast { it is ChatItem.Question && it.status == ChatQuestionStatus.Running }
    if (lastRunningIndex < 0) return null
    val hasUserAfter = items.subList(lastRunningIndex + 1, items.size).any { it is ChatItem.User }
    return if (hasUserAfter) null else items[lastRunningIndex].id
}

/** Key sequence sent via `terminal.keys` to pick option [index] (0-based): `down` × index followed by `enter`. */
internal fun questionOptionKeys(index: Int): List<String> = List(index) { "down" } + "enter" // i18n-ok: core key names, not user-visible

/** Key sequence sent via `terminal.keys` to cancel a running question prompt. */
internal val QUESTION_CANCEL_KEYS: List<String> = listOf("esc") // i18n-ok: core key name, not user-visible
