package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Terminal

/**
 * The harness-neutral shape of one conversation item. The core chat reader produces these; the UI renders them and never
 * parses a terminal screen or a harness-specific JSONL entry (SPEC §2.5).
 *
 * Every item carries an [id] that is stable while the conversation window lives, so a lazy list can keep its scroll anchor
 * when older items are prepended or new messages append.
 */
sealed interface ChatItem {
    /** Stable identity inside the loaded window. */
    val id: Long

    /**
     * A prompt the person typed.
     *
     * @property text the prompt, with harness wrappers removed.
     * @property images how many image parts the prompt carried.
     */
    data class User(
        override val id: Long,
        val text: String,
        val images: Int = 0,
    ) : ChatItem

    /**
     * A reply from the assistant.
     *
     * @property text the reply as text; the screen renders its light markdown subset (bold, inline code, fenced code
     *   and list lines).
     * @property changes what the turn changed, per file in first-seen order, when this is the turn's last reply; empty
     *   otherwise. Mappers leave it empty; [withTurnChanges] fills it from the turn's edit calls, so the summary sits
     *   where the turn's answer ends.
     */
    data class Assistant(
        override val id: Long,
        val text: String,
        val changes: List<ChatFileChange> = emptyList(),
    ) : ChatItem {
        /** The files the turn changed, in first-seen order: the chips under the reply. */
        val changedFiles: List<String> get() = changes.map { it.file }
    }

    /**
     * The assistant's thinking. It is public transcript content but is collapsed by default in the UI.
     *
     * @property text the thinking text.
     */
    data class Thought(
        override val id: Long,
        val text: String,
    ) : ChatItem

    /**
     * One tool call, associated with its result when the transcript has one.
     *
     * @property toolId the harness id of the call, used to match a later result.
     * @property name the tool name as the harness wrote it, for example `Bash`.
     * @property title a short, human-readable subject, for example the command or the file.
     * @property output the result text, bounded.
     * @property status whether the call is still running, finished, or failed.
     * @property action what the call does. A mapper with the call's input passes [toolFacts]; the default classifies by
     *   [name] and [title] alone, which is all a text-only mapper knows.
     * @property changes for an edit, what it changed per file, read from its input when the mapper had one; files it
     *   named without their text count +0 −0. It is recorded whatever the [status]: a failed edit is left out per turn.
     */
    data class Tool(
        override val id: Long,
        val toolId: String?,
        val name: String,
        val title: String?,
        val output: String,
        val status: ChatToolStatus,
        val action: ChatToolAction = classifyTool(name, title = title).action,
        val changes: List<ChatFileChange> = emptyList(),
    ) : ChatItem {
        /** The files this call changed: the chips it adds to its turn's summary unless it failed. */
        val changedFiles: List<String> get() = changes.map { it.file }
    }

    /**
     * A tool asking the person for input. The result updates this item in place, preserving its call-site id.
     *
     * @property selectedLabels the offered choices explicitly identified in the result, if any.
     */
    data class Question(
        override val id: Long,
        val prompt: String,
        val options: List<Option>,
        val status: ChatQuestionStatus,
        val selectedLabels: List<String> = emptyList(),
        internal val answerKey: String? = null,
    ) : ChatItem {
        /** One choice as written by the harness. */
        data class Option(val label: String, val description: String? = null)
    }

    /**
     * A notice the transcript itself carries, such as an interruption, a compaction or a harness error.
     *
     * @property level how much attention it deserves.
     * @property kind the translated message to show.
     * @property detail the harness text or name the message refers to, bounded; `null` when the kind says it all.
     */
    data class Notice(
        override val id: Long,
        val level: ChatNoticeLevel,
        val kind: ChatNoticeKind,
        val detail: String? = null,
    ) : ChatItem
}

/**
 * The window with each turn's change summary on its last reply. A turn runs from one prompt to the next; its edits that
 * did not fail are merged per file and attached to the last [ChatItem.Assistant] of the turn, as the agent-chat mod does,
 * so the summary reads under the answer that closes the work. A turn without a reply yet shows none, and any other reply
 * carries none, so a summary moves to the newest reply as the turn goes on. Item ids are untouched.
 *
 * @param items the window as a reader produced it.
 * @return the same items, with [ChatItem.Assistant.changes] set on each turn's last reply.
 */
fun withTurnChanges(items: List<ChatItem>): List<ChatItem> {
    val out = items.toMutableList()
    var turnTools = mutableListOf<ChatItem.Tool>()
    var lastReply = -1
    fun finishTurn() {
        if (lastReply >= 0) {
            val reply = out[lastReply] as ChatItem.Assistant
            val changes = summarizeChanges(turnTools)
            if (reply.changes != changes) out[lastReply] = reply.copy(changes = changes)
        }
        turnTools = mutableListOf()
        lastReply = -1
    }
    items.forEachIndexed { index, item ->
        when (item) {
            is ChatItem.User -> finishTurn()
            is ChatItem.Tool -> turnTools += item
            is ChatItem.Assistant -> {
                // An earlier reply of the turn loses a summary a previous window gave it.
                if (lastReply >= 0 && (out[lastReply] as ChatItem.Assistant).changes.isNotEmpty()) {
                    out[lastReply] = (out[lastReply] as ChatItem.Assistant).copy(changes = emptyList())
                }
                lastReply = index
            }
            else -> Unit
        }
    }
    finishTurn()
    return out
}

/** Whether the transcript is still waiting for input, has an answer, or ended the request. */
enum class ChatQuestionStatus { Running, Answered, Cancelled }

/** How a tool call ended, as far as the transcript says. */
enum class ChatToolStatus {
    /** The call was written and no result has arrived yet. */
    Running,

    /** The result arrived without an error flag. */
    Done,

    /** The result arrived with an error flag. */
    Failed,
}

/** The tone of a transcript notice. */
enum class ChatNoticeLevel {
    /** Informational: a compaction, an interruption, a command. */
    Info,

    /** Something the harness warned about. */
    Warning,

    /** A harness error. */
    Error,
}

/** The notices the chat understands without knowing the harness's wording. */
enum class ChatNoticeKind {
    /** The conversation was compacted. */
    Compacted,

    /** The user interrupted the turn. */
    Interrupted,

    /** The harness ended the turn with a failure outcome. */
    TurnFailed,

    /** The user ran a slash command; the detail is the command line. */
    Command,

    /** A local command wrote to stderr; the detail is its text. */
    CommandError,

    /** The harness reported a warning or an error; the detail is its text. */
    Harness,
}

/** How much of the transcript the reader could produce on one refresh. */
enum class ChatReadStatus {
    /** The transcript was read, and [ChatRead.items] is current. */
    Ready,

    /** The harness was recognised but its session metadata is missing (a stale PID, for example). */
    WaitingMetadata,

    /** The session exists, but its transcript file does not exist yet. */
    WaitingTranscript,

    /** The database is in WAL mode without its sidecars; opening it would create them, so the read waits. */
    WaitingDatabase,

    /** The machine or the file could not be read. */
    ReadError,
}

/**
 * Why a read failed when [ChatReadStatus.ReadError] alone is not specific enough for the UI.
 */
enum class ChatReadReason {
    /** The machine has no `base64` program, so the fixed command cannot encode its output. */
    NoBase64,

    /** The machine reported no `HOME`, so the session files cannot be located. */
    NoHome,

    /** The harness needs `python3` (OpenCode's SQLite reader), and the machine has no interpreter. */
    MissingPython,
}

/**
 * The result of one transcript refresh.
 *
 * @property status how far the read got.
 * @property items the conversation window after the read. A failed refresh keeps the previous items.
 * @property hasEarlier whether a backward page can still be loaded.
 * @property sessionId the harness session the items belong to, when known.
 * @property detached whether the window is showing history and new bytes are not being appended.
 * @property sessionChanged whether this read replaced a previous session's items.
 * @property reason a fixed reason for [ChatReadStatus.ReadError], when one is known.
 */
data class ChatRead(
    val status: ChatReadStatus,
    val items: List<ChatItem> = emptyList(),
    val hasEarlier: Boolean = false,
    val sessionId: String? = null,
    val detached: Boolean = false,
    val sessionChanged: Boolean = false,
    val reason: ChatReadReason? = null,
)

/**
 * One prompt of the whole session, loaded or not.
 *
 * @property id the id its [ChatItem.User] has in the window, which [ChatTranscriptReader.seek] opens.
 * @property text the prompt, possibly cut short.
 */
data class ChatPrompt(val id: Long, val text: String)

/**
 * The prompts found so far, from the start of the session.
 *
 * @property complete whether the scan reached the end of the transcript.
 * @property failed whether the last call could not read; [prompts] keeps what earlier calls found.
 */
data class ChatPromptIndex(
    val prompts: List<ChatPrompt> = emptyList(),
    val complete: Boolean = false,
    val failed: Boolean = false,
)

/** Runs one command on the agent's machine; [machineExec] in production, a local process in the tests. */
fun interface ChatExec {
    /**
     * @param argv the program and its arguments, always a list.
     * @return the exit code and the captured output.
     */
    suspend fun exec(argv: List<String>): ExecResult
}

/**
 * A harness this app can read a conversation from. Claude Code, Codex, OpenCode and Antigravity implement the same seam
 * without touching the polling, the UI or the normalized [ChatItem] types.
 */
interface ChatHarnessAdapter {
    /** A stable identifier, for logs and tests. Never user-visible. */
    val id: String

    /**
     * Whether this adapter recognises [terminal] as its harness.
     *
     * @param terminal the terminal as the core lists it.
     * @return `true` when this adapter can follow it.
     */
    fun matches(terminal: Terminal): Boolean

    /**
     * Opens a reader for one terminal and session.
     *
     * @param machineId the machine the terminal runs on.
     * @param terminal the terminal, including its optional foreground metadata.
     * @param exec runs a fixed command on that machine.
     * @return the reader, or `null` when the terminal has nothing this adapter can follow.
     */
    fun open(machineId: String, terminal: Terminal, exec: ChatExec): ChatTranscriptReader?
}

/**
 * One open conversation reader. It keeps its own byte window and item window; the caller decides when to refresh it and
 * when to discard it (a new foreground PID or another harness opens a new reader).
 */
interface ChatTranscriptReader {
    /** Whether a backward page can still be loaded at this moment. */
    val hasEarlier: Boolean

    /**
     * Refreshes the terminal metadata this reader resolves its session from. The poll loop calls it before each read
     * with the current terminal, so a `/new` or `/resume` that keeps the same PID and changes only the dynamic title is
     * seen on the next scheduled poll. The default keeps the metadata the adapter opened with, which is enough for a
     * file named by PID.
     *
     * @param terminal the terminal as the core lists it now.
     */
    fun updateTarget(terminal: Terminal) {
        // Readers that resolve from the foreground PID only keep their opening metadata.
    }

    /**
     * Tells the reader which edge of a long window may be dropped. The caller reports it before each read.
     *
     * @param atTail `true` while the person reads the newest messages: a window over its caps drops the oldest lines and
     *   stays live. `false`, the default, keeps the history being read: it drops the newest lines or pauses appends.
     */
    fun updateReading(atTail: Boolean) {
        // Readers without a bounded window have no edge to drop.
    }

    /**
     * Reads the new bytes since the previous refresh.
     *
     * @return the current window and how far the read got.
     */
    suspend fun refresh(): ChatRead

    /**
     * Reads before the oldest loaded entry and prepends it, in a few bounded pages at most, until something new is visible
     * or the conversation starts. Pages read before a failure are kept.
     *
     * @return the window after the pages.
     */
    suspend fun earlier(): ChatRead

    /**
     * Reads after the newest loaded entry of a [ChatRead.detached] window, dropping the oldest entries beyond the caps.
     * Reaching the end of the transcript makes the window live again. A window that is not detached is returned as is.
     *
     * @return the window after the pages.
     */
    suspend fun later(): ChatRead

    /**
     * Replaces the window with one that starts exactly at a prompt, in one command. A failure keeps the window.
     *
     * @param promptId the id of a [ChatItem.User], from the window or from [indexPrompts].
     * @return the new window, detached unless it already reaches the end of the transcript.
     */
    suspend fun seek(promptId: Long): ChatRead

    /**
     * Scans one more block of the transcript for prompts, from its start. Once complete, a call scans only what was added.
     * It neither reads nor changes the window, so it may run beside any other read.
     *
     * @return every prompt found so far.
     */
    suspend fun indexPrompts(): ChatPromptIndex

    /**
     * Drops the loaded history and reads a fresh tail, so new messages append again.
     *
     * @return the fresh tail.
     */
    suspend fun latest(): ChatRead
}

/**
 * The app-side seam for chat transcripts. The production implementation runs `machine.exec`; the debug demo returns a
 * fixed conversation. The polling, lifecycle and UI never know which one they have.
 */
interface ChatTranscriptService {
    /**
     * Names what the terminal runs, without contacting the machine.
     *
     * A supported harness carries its adapter id, which the reader cache uses as identity; an unsupported one carries
     * the canonical or defensive name the Chat surface shows with its reason (SPEC §2.5). This call must stay pure: the
     * polling loop uses it on every terminal change, including for harnesses no adapter can read.
     *
     * @param terminal the terminal as the core lists it.
     * @return the supported adapter or the named unsupported harness.
     */
    fun identify(terminal: Terminal): ChatHarnessIdentity

    /**
     * @param terminal the terminal as the core lists it.
     * @return `true` when a registered harness recognises it.
     */
    fun supports(terminal: Terminal): Boolean = identify(terminal) is ChatHarnessIdentity.Supported

    /**
     * Opens a reader, or returns `null` for an unsupported terminal.
     *
     * @param machineId the machine the terminal runs on.
     * @param terminal the terminal.
     */
    fun open(machineId: String, terminal: Terminal): ChatTranscriptReader?
}
