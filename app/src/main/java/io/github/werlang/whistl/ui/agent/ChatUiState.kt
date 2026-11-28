package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem

/** Which surface of the Agent screen is showing. Terminal is the default (SPEC §2.5). */
enum class AgentViewMode {
    /** The terminal stream, key bar and gestures. */
    Terminal,

    /** The normalized transcript of a supported harness. */
    Chat,
}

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

    /** The terminal's harness has no chat adapter in this build. */
    Unsupported,

    /** The harness was recognised, but the foreground PID or its session file is missing. */
    WaitingMetadata,

    /** The session exists, but its JSONL transcript has not been written yet. */
    WaitingTranscript,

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

/**
 * What the chat surface shows.
 *
 * @property availability how far the reader got.
 * @property items the normalized conversation window.
 * @property hasEarlier whether a backward page can be loaded.
 * @property loadingEarlier whether a backward page is in flight.
 * @property earlierFailed whether the last backward page failed; the pagination row offers Retry.
 * @property detached whether the window is showing history and new bytes are not appended until Jump to latest.
 * @property sessionNotice whether to show the transient "the conversation started over" notice.
 */
data class ChatUiState(
    val availability: ChatAvailability = ChatAvailability.Loading,
    val items: List<ChatItem> = emptyList(),
    val hasEarlier: Boolean = false,
    val loadingEarlier: Boolean = false,
    val earlierFailed: Boolean = false,
    val detached: Boolean = false,
    val sessionNotice: Boolean = false,
)
