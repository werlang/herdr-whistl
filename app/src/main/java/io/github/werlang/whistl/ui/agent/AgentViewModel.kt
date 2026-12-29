package io.github.werlang.whistl.ui.agent

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatRead
import io.github.werlang.whistl.core.chat.ChatReadReason
import io.github.werlang.whistl.core.chat.ChatReadStatus
import io.github.werlang.whistl.core.chat.ChatHarnessIdentity
import io.github.werlang.whistl.core.chat.ChatTranscriptReader
import io.github.werlang.whistl.core.chat.ChatTranscriptService
import io.github.werlang.whistl.core.chat.OpenCodeTranscriptCommand
import io.github.werlang.whistl.core.chat.withTurnChanges
import io.github.werlang.whistl.data.ActionResult
import io.github.werlang.whistl.data.AgentAction
import io.github.werlang.whistl.data.AgentsRepository
import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.FontSize
import io.github.werlang.whistl.data.LimitsRepository
import io.github.werlang.whistl.data.LimitsResult
import io.github.werlang.whistl.data.MachineAgent
import io.github.werlang.whistl.data.MachinesRepository
import io.github.werlang.whistl.data.ModelCatalogRepository
import io.github.werlang.whistl.data.ModelCatalogResult
import io.github.werlang.whistl.data.PinnedAgents
import io.github.werlang.whistl.data.SettingsRepository
import io.github.werlang.whistl.data.TerminalAction
import io.github.werlang.whistl.data.TerminalHandle
import io.github.werlang.whistl.data.TerminalReach
import io.github.werlang.whistl.data.TerminalRepository
import io.github.werlang.whistl.data.TerminalScreen
import io.github.werlang.whistl.data.canReconnect
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.DetectedModel
import io.github.werlang.whistl.domain.Keystrokes
import io.github.werlang.whistl.domain.KeyAction
import io.github.werlang.whistl.domain.ModelCatalog
import io.github.werlang.whistl.domain.ModelControl
import io.github.werlang.whistl.domain.ModelOption
import io.github.werlang.whistl.domain.ModelSwitchCommand
import io.github.werlang.whistl.domain.ModelSwitchFailure
import io.github.werlang.whistl.domain.ModelSwitchKind
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.domain.ModelSwitcher
import io.github.werlang.whistl.domain.ShortcutKey
import io.github.werlang.whistl.domain.TerminalFrame
import io.github.werlang.whistl.domain.TerminalModelParser
import io.github.werlang.whistl.domain.TerminalMouse
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.domain.action
import io.github.werlang.whistl.domain.ctrlCombination
import io.github.werlang.whistl.domain.letterCombination
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** Why the screen cannot type or send, or why the last action did not go through. */
enum class AgentNotice {
    /** The machine is not connected: nothing can be sent until it connects. */
    Offline,

    /** The terminal is no longer on the machine. */
    Gone,

    /** The program has finished: the screen is read-only. */
    Finished,

    /** The last send was refused because the program is waiting for the user. Shown until the next action. */
    Blocked,

    /** The last action was refused by hc for another reason. Shown until the next action. */
    Refused,

    /** OpenCode has no ready session yet, so its model can only be changed after a first message. */
    OpenCodeNeedsMessage,

    /** A typed character is not a key the core can press. Shown until the next action. */
    NotTypable,

    /** Shown once, after the first line is sent: holding Send presses the text as keys (0.6.2). */
    HoldToSendKeys,
}

/** The status label the screen shows next to the status dot (SPEC §2.5). */
enum class AgentStatusLabel {
    /** Working. */
    Working,

    /** Waiting for the user (blocked). */
    NeedsYou,

    /** Finished its last task. */
    Done,

    /** Waiting for input. */
    Idle,

    /** The status is an error. */
    Error,

    /** A plain program with no status, such as a shell. */
    Plain,

    /** The program has exited. */
    Finished,

    /** The machine is not connected, so the agent is shown as it was last seen (phase 7 r7). */
    Offline,
}

/**
 * The short status-bar flash a model action shows (SPEC §2.5). The screen maps each case to a localized string.
 */
sealed interface ModelFlash {
    /**
     * The harness's own picker was opened.
     *
     * @property command the command that was sent.
     */
    data class PickerOpened(val command: String) : ModelFlash

    /**
     * A model switch was confirmed by the terminal.
     *
     * @property label the model's product name.
     */
    data class ModelSet(val label: String) : ModelFlash

    /**
     * An effort change was confirmed by the terminal.
     *
     * @property label the effort level's name.
     */
    data class EffortSet(val label: String) : ModelFlash
}

/** Live discovery state of the harness's model catalog (SPEC §2.5). */
enum class ModelCatalogState {
    /** Discovery is running and no cached catalog has landed yet. */
    Loading,

    /** At least one model was discovered from the harness (live or last good cache). */
    Ready,

    /** Discovery failed, returned empty, or this harness exposes no discovery command. */
    Unavailable,
}

/**
 * A model picked in the list and staged until the effort slider is released or Apply is tapped (SPEC §2.5).
 *
 * @property id the model id in the catalog.
 * @property label the display name shown in the effort screen header and banner.
 * @property provider optional provider name shown beneath [label].
 */
data class StagedModel(
    val id: String,
    val label: String,
    val provider: String? = null,
)

/**
 * What the model switcher shows on the Agent screen (SPEC §2.5). A null catalog means no menu entry: the terminal is
 * a plain shell or a program the switcher does not know.
 *
 * @property catalog the harness descriptor populated with discovered models, or `null` for a plain shell.
 * @property catalogState whether live catalog discovery is loading, ready, or unavailable.
 * @property detected the model the terminal footer last showed.
 * @property chosen the model selected locally, kept when the footer cannot confirm it.
 * @property phase the switch state machine.
 * @property canSwitch whether a new command may be sent now.
 * @property pickerOpen whether the popover is open.
 * @property listOpen whether the popover is showing the model list screen (instead of the effort slider).
 * @property stagedModel the model picked from the list and waiting for slider release / Apply.
 * @property effortSliderValue the effort slider's current value (`0f..100f`).
 * @property effortDragging whether the user is currently dragging the effort slider.
 * @property search the search field's text.
 * @property customOpen whether "Other model…" is expanded.
 * @property customId the custom model id being typed.
 * @property effort the last selected or confirmed effort level.
 * @property flash the short status-bar message, or `null`.
 */
data class AgentModelUiState(
    val catalog: ModelCatalog? = null,
    val catalogState: ModelCatalogState = ModelCatalogState.Unavailable,
    val detected: DetectedModel? = null,
    val chosen: DetectedModel? = null,
    val phase: ModelSwitchPhase = ModelSwitchPhase.Idle,
    val canSwitch: Boolean = false,
    val pickerOpen: Boolean = false,
    val listOpen: Boolean = false,
    val stagedModel: StagedModel? = null,
    val effortSliderValue: Float = 0f,
    val effortDragging: Boolean = false,
    val search: String = "",
    val customOpen: Boolean = false,
    val customId: String = "",
    val effort: String? = null,
    val flash: ModelFlash? = null,
) {
    /** The active committed model id (pending target, detected footer, or remembered choice), ignoring [stagedModel]. */
    fun committedModelId(): String? = when (val current = phase) {
        is ModelSwitchPhase.Pending -> current.targetId.takeIf {
            current.kind != ModelSwitchKind.NativePicker && it.isNotBlank()
        }
        else -> (detected ?: chosen ?: (current as? ModelSwitchPhase.Confirmed)?.detected)?.id
    }

    /** The model id the effort slider points at: the staged model when one was picked, otherwise the active model. */
    fun sliderModelId(): String? = stagedModel?.id ?: committedModelId()

    /** The discrete effort stops offered for the slider's target model. */
    fun effortStops(): List<String> = catalog?.effortsFor(sliderModelId()).orEmpty()

    /** The currently active effort level, before any drag preview. */
    fun activeEffort(): String? =
        (phase as? ModelSwitchPhase.Pending)?.targetEffort
            ?: effort
            ?: detected?.effort
            ?: chosen?.effort
            ?: (phase as? ModelSwitchPhase.Confirmed)?.detected?.effort

    /** The stop index currently previewed on the slider, or `-1` when there are no stops. */
    fun previewEffortIndex(): Int = ModelControl.effortIndexFromSlider(effortSliderValue, effortStops().size)

    /** The effort level currently previewed on the slider, or `null` when there are no stops. */
    fun previewEffort(): String? = effortStops().getOrNull(previewEffortIndex())
}

/**
 * What the Agent screen shows.
 *
 * @property name the agent's name.
 * @property address the terminal address.
 * @property machineId the machine the agent runs on, for the action sheet's row.
 * @property machineName the machine's name.
 * @property spaceName the space's name, or `null` for "No space".
 * @property statusLabel the label next to the status dot.
 * @property status the raw status, for the dot's colour; `null` for a plain program.
 * @property live whether the terminal is live: a finished agent has nothing to interrupt.
 * @property frame the terminal as the emulator holds it: history and the screen rows, with the cursor.
 * @property reach whether the output is current.
 * @property canReconnect whether the header offers Reconnect for the machine (SPEC §2.5).
 * @property input the text field, with its cursor.
 * @property ctrlArmed whether the sticky Ctrl is armed for the next key.
 * @property keyBar the shortcut keys, in the order the Settings screen holds them.
 * @property lastKey the last key sent, for a short hint: `null` when none.
 * @property notice why input is disabled, or the last refusal.
 * @property canType whether the text field and the key bar take input.
 * @property canSend whether Send is enabled: input allowed and the field not empty.
 * @property blockedAgent whether the agent is blocked, so the screen explains that Send forces the text.
 * @property menuOpen whether the action sheet is open.
 * @property confirmingClose whether the close-and-remove question is open inside the action sheet.
 * @property closed `true` once the agent was closed and removed: the screen navigates back.
 * @property pinned whether the agent is pinned on this device.
 * @property fontSize the terminal font size from Settings.
 */
data class AgentUiState(
    val name: String,
    val address: String,
    val machineId: String,
    val machineName: String,
    /** The user the machine logs in as: what the empty input field says (0.6.0). */
    val user: String,
    val spaceName: String?,
    val statusLabel: AgentStatusLabel,
    val status: AgentStatus?,
    val live: Boolean,
    val frame: TerminalFrame,
    val reach: TerminalReach,
    val canReconnect: Boolean,
    val input: TextFieldValue,
    val ctrlArmed: Boolean,
    val keyBar: List<ShortcutKey>,
    val lastKey: SentKey?,
    val notice: AgentNotice?,
    val canType: Boolean,
    val canSend: Boolean,
    val blockedAgent: Boolean,
    val menuOpen: Boolean,
    val confirmingClose: Boolean,
    val closed: Boolean,
    val pinned: Boolean,
    val fontSize: FontSize,
    /** Whether the menu is asking for a new name, and what has been typed (0.7.6). */
    val renaming: Boolean = false,
    val renameDraft: String = "",
    /** The limits answer, once Check limits was tapped in the menu (0.7.6). */
    val limits: LimitsResult? = null,
    val limitsLoading: Boolean = false,
    /** Terminal is the default surface; Chat shows the normalized transcript of a supported harness. */
    val mode: AgentViewMode = AgentViewMode.Terminal,
    val chat: ChatUiState = ChatUiState(),
    /**
     * Whether this terminal has a chat adapter. An unsupported terminal still opens Chat: the surface then says why
     * instead of disabling the control (SPEC §2.5).
     */
    val chatEnabled: Boolean = true,
    /** The model switcher's chip and sheet (SPEC §2.5). */
    val model: AgentModelUiState = AgentModelUiState(),
)

/**
 * The last key sent, for the hint line. The label is the key's own name; the screen adds "Ctrl+" through a string resource when
 * [ctrl] is set, so no visible text is built here (phase 6 P0-11).
 *
 * @property label the key's name, such as `Esc` or `C`.
 * @property ctrl whether the key was sent with Ctrl.
 */
data class SentKey(val label: String, val ctrl: Boolean = false)

/** The screen's own interaction state, combined with the repositories' state. */
private data class Interaction(
    val input: TextFieldValue = TextFieldValue(""),
    val ctrlArmed: Boolean = false,
    val lastKey: SentKey? = null,
    val refusal: AgentNotice? = null,
    /** Set when the terminal could not be opened: the machine or the terminal is no longer there (phase 6 P0-2). */
    val unavailable: Boolean = false,
    val menuOpen: Boolean = false,
    val confirmingClose: Boolean = false,
    val closed: Boolean = false,
    /** Whether the hold-to-send hint has already been shown for this screen (0.6.2). */
    val taughtHold: Boolean = false,
    /** The name being typed in the menu (0.7.6). */
    val renaming: Boolean = false,
    val renameDraft: String = "",
    /** The limits, asked from the menu on the tap (0.7.6). */
    val limits: LimitsResult? = null,
    val limitsLoading: Boolean = false,
    /** The selected surface. Terminal stays the default; toggling does not close the terminal stream. */
    val mode: AgentViewMode = AgentViewMode.Terminal,
    /** Question item ids that have already sent a tap answer or cancellation, preventing double-send. */
    val answeringQuestions: Set<Long> = emptySet(),
    /** The model switcher's catalog for the terminal's harness, or `null` when the entry is hidden. */
    val modelCatalog: ModelCatalog? = null,
    val modelCatalogState: ModelCatalogState = ModelCatalogState.Unavailable,
    val modelPickerOpen: Boolean = false,
    val modelListOpen: Boolean = false,
    /** Whether the user explicitly opened the model list in this popover session. */
    val modelListExplicit: Boolean = false,
    val stagedModel: StagedModel? = null,
    val effortSliderValue: Float = 0f,
    val effortDragging: Boolean = false,
    val modelSearch: String = "",
    val modelCustomOpen: Boolean = false,
    val modelCustomId: String = "",
    val modelEffort: String? = null,
    val modelPhase: ModelSwitchPhase = ModelSwitchPhase.Idle,
    val detectedModel: DetectedModel? = null,
    val chosenModel: DetectedModel? = null,
    val modelFlash: ModelFlash? = null,
    /** The visible tail when a switch was sent: the same footer is not read again as fresh output. */
    val modelBaseline: String? = null,
)

/**
 * The Agent screen (SPEC §2.5): one terminal, its output, and the input, over a [TerminalHandle] held while the screen is open.
 *
 * Rules, all here:
 * - Send sends the text and presses Enter. A blocked program refuses plain text, so Send forces it only when the agent's
 *   status is `blocked`; for any other status the request has no `force` field.
 * - Ctrl is sticky. Armed, the next bar key goes out as `ctrl+<key>` when the table has that combination, and otherwise
 *   disarms and goes out as it is. Armed on an empty field, one typed letter goes out as `ctrl+<letter>` and is not inserted,
 *   and Ctrl disarms (phase 7 r9, user decision); other typing inserts and keeps Ctrl armed. Send never applies Ctrl: the
 *   text goes out plainly and clears the latch (phase 7 r5 amendment U3).
 * - `/ | ~ -` insert their character at the cursor. Every other bar key is sent at once with `terminal.keys`.
 * - Interrupt sends Ctrl+C. Close & Remove asks first, in the same action sheet the lists use, then kills and removes the
 *   terminal, and the screen closes.
 * - Input is disabled while the machine is offline, the terminal is gone, or the program has finished.
 * - While the machine has no connection (offline or connecting), the agent is shown as it was last seen: its status and its
 *   space stay, and its status bar says offline. Only a program the core reported finished says finished (phase 7 r7).
 * - Reconnect is offered while the machine can be retried (SPEC §2.5), and starts the same immediate attempt as the Machines
 *   card menu without leaving the screen.
 *
 * @param terminals opens the terminal.
 * @param agents the agent's status and state.
 * @param machines the machine's name and connection state.
 * @param settings the font size and the shortcut bar.
 * @param machineId the machine the agent runs on.
 * @param address the terminal address.
 * @param pins the pinned agents of this device, the same set the Agents list uses.
 * @param chatWork runs every call to the transcript reader: decoding and mapping a page is too long for the main thread.
 *   It must run one block at a time, because the prompt index and the window share a reader that is not thread-safe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentViewModel(
    private val terminals: TerminalRepository,
    agents: AgentsRepository,
    private val machines: MachinesRepository,
    private val settings: SettingsRepository,
    private val machineId: String,
    private val address: String,
    private val pins: PinnedAgents,
    private val agentsRepo: AgentsRepository = agents,
    private val limits: LimitsRepository? = null,
    private val chat: ChatTranscriptService? = null,
    private val modelCatalogs: ModelCatalogRepository? = null,
    private val chatWork: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) : ViewModel() {
    private val handle = MutableStateFlow<TerminalHandle?>(null)
    private val interaction = MutableStateFlow(
        Interaction(
            mode = if (chat == null) AgentViewMode.Terminal else settings.settings.value.agentViewMode,
        ),
    )
    private val chatState = MutableStateFlow(ChatUiState())

    /** Whether the user explicitly toggled the mode on this screen (prevents automatic Unsupported fallback). */
    private var userChoseMode: Boolean = false

    /** The open transcript reader, and the foreground PID it was opened for. */
    private var chatReader: ChatTranscriptReader? = null
    private var chatReaderPid: Long? = null

    /** The terminal metadata the reader was built from, to notice a restart or a new foreground process. */
    private var chatSignature: ChatSignature? = null

    /** What this terminal runs now, as the transcript service names it. Its change replaces the open reader. */
    private var chatHarness: ChatHarnessIdentity? = null

    /** The screen's own activity: Chat selected, the Agent destination visible, and the app started. */
    private var screenVisible: Boolean = false
    private var lifecycleStarted: Boolean = false
    private var chatActive: Boolean = false

    /** Bumped whenever Chat stops being active, so a late read never lands in another mode or target. */
    private var chatGeneration: Long = 0L
    private var chatWindowGeneration: Long = 0L
    private var openCodeTitleSignal: String? = null
    private var chatJob: Job? = null
    private val chatWake = Channel<Unit>(Channel.CONFLATED)

    /**
     * Held by every read that moves the reader's window, from the read to its publication. Without it a poll in flight and
     * a jump to another prompt would join bytes of two places of the file, or publish them in the wrong order.
     */
    private val chatReads = Mutex()

    /** The pages, jumps and fresh tails asked for and not finished, in flight or waiting for [chatReads]. */
    private val chatPages = HashSet<Job>()

    /** The jump to a prompt in flight, so a second tap or Cancel can replace it. */
    private var chatSeekJob: Job? = null

    /** The scan for prompts; one at a time, and outside [chatReads] because it does not touch the window. */
    private var chatIndexJob: Job? = null
    private var outlineOpen: Boolean = false

    /** How long the loop waits before its next automatic read: three seconds, or the error backoff (V3). */
    private var chatPollDelayMs: Long = CHAT_POLL_MS

    /** The timer that hides the session-changed notice after [SESSION_NOTICE_MS]. */
    private var sessionNoticeJob: Job? = null

    /** The clock of the paced reveal ([ChatUiState.reveal]); it runs only while a reveal does. */
    private var revealJob: Job? = null

    /**
     * Whether the window on screen came from a live tail read of this Chat session. Only then can the next read's newest
     * reply be new to the reader; a first read, a read after Chat was left or the app went to the background, and a new
     * reader all show their text at once, so a reply already seen never types out again.
     */
    private var revealPrimed: Boolean = false

    /** Whether the reader is at the tail of the Chat, as the screen reports it; reading above, nothing is revealed. */
    private var chatReadingTail: Boolean = true

    /** Whether the single final transcript read after [TerminalState.Finished] has already completed. */
    private var finishedFinalReadDone: Boolean = false

    /** The terminal/PID + harness the remembered model belongs to (SPEC §2.5). */
    private var modelFingerprint: ModelFingerprint? = null

    /** The fingerprint for which [state.value.frame] was actually observed (prevents re-parsing a prior PID's frame). */
    private var modelFrameFingerprint: ModelFingerprint? = null

    /** The timer that settles an unconfirmed model switch after [ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS]. */
    private var modelTimeoutJob: Job? = null

    /** Bumped for every switch a user starts, so a late follow-up from an older switch never edits the state. */
    private var modelSwitchGeneration: Long = 0L

    /** The timer that hides a model status-bar flash. */
    private var modelFlashJob: Job? = null

    /** The active live catalog discovery job, cancelled when the harness changes. */
    private var modelDiscoveryJob: Job? = null

    /** The key the pin is stored under, the same one the Agents list and the Space detail use. */
    private val pinKey: String = PinnedAgents.key(machineId, address)

    /**
     * The machine's connection state. A machine that is no longer added has no state to observe — [MachinesRepository.observe]
     * throws for it — and reads as offline, which the screen already shows as a gone terminal rather than a crash (phase 6 P0-2).
     */
    private val connection = flow { emitAll(machines.observe(machineId)) }.catch { error ->
        if (error is NoSuchElementException) emit(ConnectionState.Offline) else throw error
    }

    /**
     * What the screen owns — its interaction state, whether this agent is pinned, the machine's connection and the chat
     * window — as one flow, so the screen's state stays a five-way combine.
     */
    private data class OwnState(
        val interaction: Interaction,
        val pinned: Boolean,
        val machineState: ConnectionState,
        val chat: ChatUiState,
    )

    private val ownState = combine(interaction, pins.pinned, connection, chatState) { own, keys, state, chat ->
        OwnState(own, pinKey in keys, state, chat)
    }

    private val screen = handle.flatMapLatest { open ->
        open?.screen ?: flowOf(TerminalScreen(frame = TerminalFrame.empty(DEFAULT_COLS, DEFAULT_ROWS), reach = TerminalReach.Offline))
    }

    /** The pane's size in cells, as the screen last measured it. Kept until the terminal opens, then sent to it. */
    private var paneSize: Pair<Int, Int>? = null

    /**
     * The agent the machine lists now ([now]), and the last one it listed ([lastSeen]). The repository drops an offline
     * machine's agents from its list, so the screen keeps the last one while the machine has no connection (phase 7 r7).
     */
    private data class Sighting(val now: MachineAgent? = null, val lastSeen: MachineAgent? = null)

    private val agent = agents.agents
        .map { list -> list.firstOrNull { it.machineId == machineId && it.agent.terminal.address == address } }
        .scan(Sighting()) { seen, now -> Sighting(now = now, lastSeen = now ?: seen.lastSeen) }

    /**
     * The terminal facts that decide the chat target and its support. The shared OpenCode placeholder also invalidates
     * the window immediately; other title changes do not wake polling. A status or turn change is not a target, so
     * the loop is not woken by the many updates a working agent produces (V1). The harness identity is part of the
     * target because a wrapper that `exec`s another agent keeps the same foreground PID while the harness changes.
     *
     * @property state the terminal's lifecycle state.
     * @property pid the foreground process, which names the harness session.
     * @property openCodePlaceholder whether the shared OpenCode title makes session attribution impossible.
     * @property identity what the transcript service says the terminal runs, or `null` when the machine currently lists
     *   no terminal for this address (offline).
     */
    private data class ChatTarget(
        val state: TerminalState?,
        val pid: Long?,
        val identity: ChatHarnessIdentity?,
        val openCodePlaceholder: Boolean = false,
        val listed: Boolean = false,
    )

    private val chatTarget: StateFlow<ChatTarget> = agentsRepo.agents
        .map { list ->
            list.firstOrNull { it.machineId == machineId && it.agent.terminal.address == address }
                ?.agent?.terminal
        }
        // An offline machine drops its agents from the list; the last one seen still decides support (V5, V7), while
        // `listed` tracks whether the terminal is currently in the snapshot so reconnection wakes the poll.
        .scan<io.github.werlang.whistl.domain.Terminal?, Pair<io.github.werlang.whistl.domain.Terminal?, Boolean>>(null to false) { (previous, _), now ->
            (now ?: previous) to (now != null)
        }
        .distinctUntilChanged()
        .map { (terminal, listed) ->
            val identity = terminal?.let { chat?.identify(it) }
            ChatTarget(
                state = terminal?.state,
                pid = terminal?.foreground?.pid,
                identity = identity,
                openCodePlaceholder = (identity as? ChatHarnessIdentity.Supported)?.adapterId == "opencode" &&
                    OpenCodeTranscriptCommand.isPlaceholderTitle(terminal?.title),
                listed = listed,
            )
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatTarget(state = null, pid = null, identity = null))

    /** The screen's state. */
    val state: StateFlow<AgentUiState> = combine(
        screen,
        agent,
        machines.machines(),
        settings.settings,
        ownState,
    ) { output, sighting, machineList, prefs, own ->
        val machine = machineList.firstOrNull { it.id == machineId }
        build(
            output,
            sighting,
            machine?.name ?: machineId,
            machine?.user.orEmpty(),
            prefs.fontSize,
            prefs.shortcutBar,
            own.interaction,
            own.pinned,
            own.machineState,
            own.chat,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, placeholder())

    init {
        viewModelScope.launch {
            // open() throws NoSuchElementException for a machine that is no longer added. The screen shows that, rather than
            // crashing the app (phase 6 P0-2).
            handle.value = try {
                terminals.open(machineId, address)
            } catch (e: NoSuchElementException) {
                interaction.update { it.copy(unavailable = true) }
                null
            }
            paneSize?.let { (cols, rows) -> handle.value?.resize(cols, rows) }
        }
        // A change of the chat target (the terminal's state, foreground process or harness) can repair or invalidate
        // the reader; a status, turn or title change cannot. Wake the loop only for the former (V1), and keep Chat's
        // support and unsupported reason current when a wrapper execs another harness under the same PID (V7).
        viewModelScope.launch {
            chatTarget.collect { target ->
                val identity = target.identity ?: return@collect
                val identityChanged = identity != chatHarness
                chatHarness = identity
                if (identityChanged) {
                    discardChatReader()
                    if (identity is ChatHarnessIdentity.Supported && !(target.openCodePlaceholder && target.state == TerminalState.Live)) {
                        // The previous harness's items belong to another program; never show them under the new one.
                        chatState.update {
                            it.withoutWindow().copy(
                                availability = ChatAvailability.Loading,
                                unsupportedReason = null,
                                unsupportedHarness = null,
                                sessionNotice = false,
                            )
                        }
                    }
                }
                if (!identityChanged && (identity as? ChatHarnessIdentity.Supported)?.adapterId == "opencode" &&
                    target.state == TerminalState.Live && chatReader != null && target.pid != chatReaderPid
                ) {
                    // A replacement process cannot inherit the old reader's visible conversation.
                    clearOpenCodeWindow()
                    discardChatReader()
                }
                if (target.openCodePlaceholder && target.state == TerminalState.Live) {
                    // The shared title cannot distinguish home from any untitled session, even across a switch.
                    chatGeneration++
                    chatWindowGeneration++
                    currentTerminal()?.let { chatReader?.updateTarget(it) }
                    openCodeTitleSignal = "OpenCode"
                    clearSessionNotice()
                    // The window is dropped: a reveal of a reply it held must not outlive it, and the next read is a
                    // first read, which shows its text whole.
                    finishReveal()
                    revealPrimed = false
                    cancelChatPages()
                    chatIndexJob?.cancel()
                    chatState.update {
                        it.withoutWindow().copy(
                            availability = ChatAvailability.WaitingMetadata,
                            unsupportedReason = null,
                            unsupportedHarness = null,
                        )
                    }
                }
                when (identity) {
                    is ChatHarnessIdentity.Supported -> {
                        if (chatState.value.availability == ChatAvailability.Unsupported &&
                            (identityChanged || chatState.value.unsupportedReason != ChatUnsupportedReason.MissingPython)
                        ) {
                            chatState.update {
                                it.copy(
                                    availability = ChatAvailability.Loading,
                                    unsupportedReason = null,
                                    unsupportedHarness = null,
                                )
                            }
                        }
                        if (chatActive) {
                            updateChatForConnection()
                            chatWake.trySend(Unit)
                        } else {
                            // A shell that later runs Claude Code becomes supported without the user leaving the screen.
                            refreshChatActivity()
                        }
                    }

                    is ChatHarnessIdentity.Unsupported -> {
                        if (chatActive) stopChatLoop()
                        showUnsupportedChat(identity.displayName)
                        // When the saved preference is Chat but this terminal has no transcript, open in Terminal so
                        // the terminal is never hidden from the user, while keeping the saved Chat preference for the
                        // next supported agent.
                        if (!userChoseMode && interaction.value.mode == AgentViewMode.Chat) {
                            interaction.update { it.copy(mode = AgentViewMode.Terminal) }
                        }
                    }
                }
            }
        }
        // The model chip follows the terminal's visible footer, and its catalog follows the same foreground
        // precedence as the Chat. A frame that no longer names a model keeps the last one, so a dialog or a
        // sheet covering the footer never empties the chip (SPEC §2.5).
        viewModelScope.launch {
            screen.collect { output -> observeModel(output) }
        }
        viewModelScope.launch {
            agents.agents.collect { observeModel(null) }
        }
        // A connection only needs a read when it comes back: offline and connecting keep the items and stop the reads (V5).
        viewModelScope.launch {
            var wasConnected: Boolean? = null
            connection.collect { state ->
                val connected = state is ConnectionState.Connected
                if (chatState.value.availability != ChatAvailability.Unsupported) updateChatForConnection()
                if (connected && wasConnected != true && chatActive) chatWake.trySend(Unit)
                wasConnected = connected
            }
        }
        // Wake the poll once when this agent finishes a turn (Working -> Done/Idle) and reset any transient error
        // backoff, without waking on repeated turn ticks or other agents' status changes.
        viewModelScope.launch {
            var previousStatus: AgentStatus? = null
            agentsRepo.agents
                .map { list ->
                    list.firstOrNull { it.machineId == machineId && it.agent.terminal.address == address }
                        ?.agent?.terminal?.status
                }
                .distinctUntilChanged()
                .collect { status ->
                    val leftWorking = previousStatus == AgentStatus.Working &&
                        (status == AgentStatus.Done || status == AgentStatus.Idle)
                    previousStatus = status
                    if (leftWorking && chatActive) {
                        chatPollDelayMs = CHAT_POLL_MS
                        chatWake.trySend(Unit)
                    }
                }
        }
    }

    /**
     * The pane that shows the terminal was measured: the terminal follows it, and the core gets the new size (SPEC §5.1).
     *
     * @param cols the pane's width in cells.
     * @param rows the pane's height in cells.
     */
    fun onPaneSize(cols: Int, rows: Int) {
        paneSize = cols to rows
        handle.value?.resize(cols, rows)
    }

    /**
     * Sends a primary mouse click at 1-based ([col], [row]) when the Terminal surface is active, the program enabled
     * mouse tracking, coordinates are inside the active grid, and input is allowed (SPEC §2.5). Writes nothing when
     * [io.github.werlang.whistl.domain.MouseTrackingMode.None] is active or while in Chat mode.
     */
    fun onTerminalClick(col: Int, row: Int) {
        val current = state.value
        if (!current.canType || current.mode != AgentViewMode.Terminal) return
        if (col !in 1..current.frame.cols || row !in 1..current.frame.rows) return
        val bytes = TerminalMouse.encodePrimaryClick(
            col = col,
            row = row,
            mode = current.frame.mouseTrackingMode,
            sgr = current.frame.sgrMouseModeEnabled,
        )
        if (bytes.isEmpty()) return
        clearSessionNotice()
        viewModelScope.launch {
            handle.value?.write(bytes)
        }
    }

    /**
     * Switches the Agent screen between its terminal and its chat. The terminal stream stays attached while Chat is
     * showing, so toggling back keeps the canvas, the cursor, the scrollback and the pane size; polling starts only when
     * Chat is actually visible. Chat is always selectable: a harness with no adapter shows its reason on the Chat
     * surface, and [refreshChatActivity] still opens no reader and starts no poll for it (V7).
     *
     * @param mode the surface to show.
     */
    fun onMode(mode: AgentViewMode) {
        userChoseMode = true
        settings.setAgentViewMode(mode)
        if (interaction.value.mode == mode) return
        clearSessionNotice()
        interaction.update { it.copy(mode = mode) }
        if (mode == AgentViewMode.Chat) {
            refreshChatActivity()
        } else {
            stopChatLoop()
        }
    }

    /**
     * The Agent destination is visible or not, reported by the screen's lifecycle. Polling only runs while it is visible.
     *
     * @param visible whether the Agent screen is composed in front of the user.
     */
    fun onScreenVisible(visible: Boolean) {
        if (screenVisible == visible) return
        screenVisible = visible
        refreshChatActivity()
    }

    /**
     * The app is started or stopped, reported by the screen's lifecycle (ON_START/ON_STOP). A stopped app stops polling
     * immediately; starting again refreshes at once.
     *
     * @param started whether the app is at least started.
     */
    fun onLifecycleStarted(started: Boolean) {
        if (lifecycleStarted == started) return
        lifecycleStarted = started
        refreshChatActivity()
    }

    /** Retry after a chat read error: the next read resumes from the same cursor, and the backoff resets to three seconds. */
    fun onRetryChat() {
        val current = chatState.value
        if (current.availability != ChatAvailability.ReadError &&
            current.availability != ChatAvailability.NoBase64 &&
            !current.earlierFailed && !current.laterFailed
        ) {
            return
        }
        clearSessionNotice()
        chatState.update {
            it.copy(
                availability = if (it.availability == ChatAvailability.ReadError) ChatAvailability.Loading else it.availability,
                earlierFailed = false,
                laterFailed = false,
            )
        }
        chatPollDelayMs = CHAT_POLL_MS
        refreshChatActivity()
    }

    /**
     * Loads what comes before the oldest loaded entry, keeping the visible anchor.
     *
     * @param asked whether the user asked for it, with a gesture or Retry. Such a page always advances: over the caps the
     *   newest messages give way and the window is detached, even while the tail is on screen. A page that only fills the
     *   screen never leaves the tail.
     */
    fun onLoadEarlierChat(asked: Boolean) {
        val current = chatState.value
        if (!canPageChat() || !current.hasEarlier || current.loadingEarlier) return
        clearSessionNotice()
        chatState.update { it.copy(loadingEarlier = true, earlierFailed = false) }
        launchChatRead(
            timeoutMs = CHAT_PAGE_TIMEOUT_MS,
            settle = { it.copy(loadingEarlier = false) },
            fail = { state, _ -> state.copy(earlierFailed = true) },
            leavesTail = asked,
            read = { it.earlier() },
        )
    }

    /** Loads what comes after the newest entry of a detached window; at the end of the transcript it follows live again. */
    fun onLoadLaterChat() {
        val current = chatState.value
        if (!canPageChat() || !current.detached || current.loadingLater) return
        clearSessionNotice()
        chatState.update { it.copy(loadingLater = true, laterFailed = false) }
        launchChatRead(
            timeoutMs = CHAT_PAGE_TIMEOUT_MS,
            settle = { it.copy(loadingLater = false) },
            fail = { state, _ -> state.copy(laterFailed = true) },
            read = { it.later() },
        )
    }

    /**
     * Opens the Chat at one prompt. A prompt already in the window needs no read; any other replaces the window with the
     * conversation from that prompt on. A newer request replaces the one in flight.
     *
     * @param id the prompt's id, from the window or from [ChatUiState.promptIndex].
     */
    fun onSeekPrompt(id: Long) {
        onCancelSeek()
        if (chatState.value.items.any { it.id == id } || !canPageChat()) return
        clearSessionNotice()
        chatState.update { it.copy(seekingPrompt = id) }
        chatSeekJob = launchChatRead(
            timeoutMs = CHAT_PAGE_TIMEOUT_MS,
            settle = { it.copy(seekingPrompt = null) },
            fail = { state, _ -> state.copy(seekFailed = true) },
            // The session or its file can be replaced under the jump, which then lands on the newest messages.
            done = { state -> state.copy(seekFailed = state.items.none { it.id == id }) },
            read = { it.seek(id) },
        )
    }

    /** Gives up the jump in flight, or dismisses its failure. The window stays where it is. */
    fun onCancelSeek() {
        chatSeekJob?.cancel()
        chatSeekJob = null
        chatState.update { it.copy(seekingPrompt = null, seekFailed = false) }
    }

    /**
     * Jump to latest (V10): drops the history window and reads a fresh tail, so new messages append again. The screen calls
     * this from the button shown while [ChatUiState.detached].
     */
    fun onJumpToLatestChat() {
        if (!canPageChat()) return
        clearSessionNotice()
        launchChatRead(
            timeoutMs = CHAT_READ_TIMEOUT_MS,
            settle = { it },
            fail = { state, read ->
                val noBase64 = read?.reason == ChatReadReason.NoBase64
                state.copy(
                    availability = if (noBase64) ChatAvailability.NoBase64 else ChatAvailability.ReadError,
                    detached = false,
                )
            },
            read = { it.latest() },
        )
    }

    /**
     * The list of every prompt was opened or closed. While it is open the session is scanned block by block, and
     * [ChatUiState.promptIndex] grows; closing it stops the scan and keeps what was found for the next time.
     *
     * @param open whether the list is showing.
     */
    fun onOutlineOpen(open: Boolean) {
        if (outlineOpen == open) return
        outlineOpen = open
        if (open) startIndexing() else stopIndexing()
    }

    /** Scans until the index is complete or fails. Neither needs a retry of its own: each poll calls [resumeIndexing]. */
    private fun startIndexing() {
        if (!outlineOpen || !chatActive || chatIndexJob?.isActive == true || !canPageChat()) return
        val reader = chatReader ?: return
        chatState.update { it.copy(indexing = true) }
        chatIndexJob = viewModelScope.launch {
            var scanning = true
            while (scanning) {
                val index = withTimeoutOrNull(CHAT_PAGE_TIMEOUT_MS) { withContext(chatWork) { reader.indexPrompts() } }
                    ?: (chatState.value.promptIndex ?: ChatPromptIndex()).copy(complete = false, failed = true)
                ensureActive()
                scanning = !index.complete && !index.failed
                chatState.update { it.copy(promptIndex = index, indexing = scanning) }
                yield()
            }
        }
    }

    private fun stopIndexing() {
        chatIndexJob?.cancel()
        chatState.update { it.copy(indexing = false) }
    }

    /** Goes on with an unfinished index after a poll, which also covers a failed scan and a session that just changed. */
    private fun resumeIndexing(sessionChanged: Boolean) {
        if (sessionChanged) {
            stopIndexing()
            chatState.update { it.copy(promptIndex = null) }
        }
        if (chatState.value.promptIndex?.complete != true) startIndexing()
    }

    /** Whether the open reader still belongs to the terminal's current conversation. OpenCode's follows the title. */
    private fun canPageChat(): Boolean = chatReader != null &&
        ((chatHarness as? ChatHarnessIdentity.Supported)?.adapterId != "opencode" || currentSignature() == chatSignature)

    /**
     * Runs one read the person asked for and publishes its window. It waits for the read in flight, and its result lands
     * nowhere when the Chat, the reader or the conversation changed meanwhile.
     *
     * @param settle clears the request's own in-flight mark.
     * @param fail what a failed read shows, after [settle]; the read is `null` when it timed out.
     * @param done what a published window shows besides its own content.
     * @param leavesTail whether the read may drop the newest messages although the user is at the tail.
     */
    private fun launchChatRead(
        timeoutMs: Long,
        settle: (ChatUiState) -> ChatUiState,
        fail: (ChatUiState, ChatRead?) -> ChatUiState,
        done: (ChatUiState) -> ChatUiState = { it },
        leavesTail: Boolean = false,
        read: suspend (ChatTranscriptReader) -> ChatRead,
    ): Job? {
        val reader = chatReader ?: return null
        val generation = chatGeneration
        val windowGeneration = chatWindowGeneration
        val signature = currentSignature()
        // Whoever invalidated the request also cleared its mark, which by now may belong to a newer request.
        fun stale(): Boolean = generation != chatGeneration || windowGeneration != chatWindowGeneration ||
            reader !== chatReader || !chatActive
        // The harness may change under the same PID while the page is in flight; its items belong to the old reader.
        fun retargeted(): Boolean = signature == null || currentSignature() != signature
        val job = viewModelScope.launch {
            chatReads.withLock {
                if (stale()) return@withLock
                if (retargeted()) {
                    chatState.update(settle)
                    return@withLock
                }
                val window = readWindow(reader, timeoutMs, leavesTail = leavesTail, read = read)
                val result = window?.read
                if (stale()) return@withLock
                if (retargeted()) {
                    chatState.update(settle)
                    return@withLock
                }
                if (result?.reason == ChatReadReason.MissingPython) {
                    chatState.value = unsupportedChat(ChatUnsupportedReason.MissingPython)
                    return@withLock
                }
                if (window == null || result == null || result.status == ChatReadStatus.ReadError) {
                    chatState.update { fail(settle(it), result) }
                    return@withLock
                }
                if (result.sessionChanged) {
                    clearAnsweringQuestions()
                    showSessionNotice()
                }
                chatPollDelayMs = CHAT_POLL_MS
                // A page shows everything at once, the reply being revealed included.
                finishReveal()
                chatState.update {
                    val next = settle(it).copy(
                        // A page of a finished agent's history does not bring the agent back.
                        availability = availabilityOf(result).let { read ->
                            if (finishedFinalReadDone && read == ChatAvailability.Ready) ChatAvailability.Finished else read
                        },
                        items = window.blocks.items,
                        blocks = window.blocks,
                        hasEarlier = result.hasEarlier,
                        earlierFailed = false,
                        laterFailed = false,
                        detached = result.detached,
                    )
                    done(next)
                }
                if (result.sessionChanged) resumeIndexing(sessionChanged = true)
            }
        }
        chatPages += job
        job.invokeOnCompletion { chatPages -= job }
        return job
    }

    /** Drops every page asked for: its conversation is gone, and it must not hold back the read of the new one. */
    private fun cancelChatPages() {
        chatPages.toList().forEach { it.cancel() }
        chatState.update { it.withoutPaging() }
    }

    /**
     * The screen reports whether the reader is at the tail of the Chat. Scrolling up freezes what is being read, so a
     * reply being revealed is shown in full at once and the next ones are not paced until the reader is back at the tail.
     *
     * @param atTail whether the list follows its newest message.
     */
    fun onChatReadingTail(atTail: Boolean) {
        if (chatReadingTail == atTail) return
        chatReadingTail = atTail
        if (!atTail) finishReveal()
    }

    /**
     * The text field changed. Ctrl armed on an empty field sends one typed letter as its Ctrl combination (phase 7 r9, user
     * decision): `s` goes out as `ctrl+s`, the field stays empty, and Ctrl disarms. So `sleep` typed with Ctrl armed on an
     * empty field begins with Ctrl+S; that is the intended result, not a fault. Every other change only inserts and keeps Ctrl
     * armed: a digit or punctuation on an empty field, typing into a field that has text, and a paste or IME commit of more than
     * one character. A latched Ctrl stays armed until Send or a bar key. (Phase 7 r5: typing used to send the first letter as
     * Ctrl whatever the field held, so `sleep` began with Ctrl+S and froze the terminal. r5 made typing insert; r9 keeps that
     * for a field with text and for non-letters, and sends one letter as Ctrl only when Ctrl was armed on an empty field.)
     *
     * @param newValue the field after the change.
     */
    fun onInputChange(newValue: TextFieldValue) {
        clearSessionNotice()
        val own = interaction.value
        // Ctrl takes the character that was just typed, whatever is already in the field: with a half-written line, `Ctrl`
        // then `x` used to insert an `x` instead of pressing `ctrl+x` (0.6.2).
        val added = newValue.text.removePrefix(own.input.text)
        val combination = when {
            !own.ctrlArmed || !state.value.canType -> null
            added.length == 1 -> letterCombination(added[0])
            else -> null
        }
        if (combination == null) {
            interaction.value = own.copy(input = newValue)
        } else {
            val letter = added[0].uppercaseChar().toString()
            interaction.value = own.copy(ctrlArmed = false, lastKey = SentKey(letter, ctrl = true))
            sendKeys(listOf(combination))
        }
    }

    /**
     * A bar key was tapped (or the Ctrl key). Ignored while input is disabled.
     *
     * @param key the key tapped.
     */
    fun onKey(key: ShortcutKey) {
        clearSessionNotice()
        val current = state.value
        if (!current.canType) return
        val own = interaction.value
        when (val action = key.action()) {
            KeyAction.Modifier -> interaction.value = own.copy(ctrlArmed = !own.ctrlArmed)

            is KeyAction.Insert -> interaction.value = own.copy(
                input = own.input.insertAtCursor(action.char.toString()),
                ctrlArmed = false,
            )
            is KeyAction.Send -> {
                if (own.ctrlArmed) {
                    val combination = key.ctrlCombination()
                    val hint = if (combination != null) {
                        SentKey(key.label.trimStart('^'), ctrl = true)
                    } else {
                        SentKey(key.label)
                    }
                    interaction.value = own.copy(ctrlArmed = false, lastKey = hint)
                    sendKeys(listOf(combination ?: action.hcName))
                } else {
                    interaction.value = own.copy(lastKey = SentKey(key.label))
                    sendKeys(listOf(action.hcName))
                }
            }
        }
    }

    /**
     * Send: the field's text goes out unmodified, with Enter, and a blocked agent receives it forced. Send never applies a
     * latched Ctrl (phase 7 r5 amendment U3): Ctrl disarms, and only a bar key takes it. Empty text or no connection does nothing.
     */
    fun onSend() {
        clearSessionNotice()
        val current = state.value
        if (!current.canSend) return
        val own = interaction.value
        val text = own.input.text
        val force = current.status == AgentStatus.Blocked
        interaction.value = own.copy(ctrlArmed = false)
        viewModelScope.launch {
            val outcome = handle.value?.send(text, force) ?: TerminalAction.Offline
            when (outcome) {
                TerminalAction.Done -> {
                    val now = interaction.value
                    // The first line a user sends teaches the gesture nobody would guess: sending is the visible half of
                    // the button (0.6.2).
                    val hint = if (own.taughtHold) null else AgentNotice.HoldToSendKeys
                    interaction.value = now.copy(input = TextFieldValue(""), refusal = hint, taughtHold = true)
                }
                else -> interaction.value = interaction.value.copy(refusal = outcome.notice())
            }
        }
    }

    /**
     * Presses what the user typed, key by key (phase 10, SPEC §2.5). There is no text field and no Send button: a
     * keystroke is a key name for `terminal.keys`, because text sent with `terminal.send` arrives with Enter and submits
     * the line (Pablo: "eu aperto, ele envia, como se eu apertasse + enter").
     *
     * @param text the characters the keyboard produced.
     */
    fun onType(text: String) {
        if (text.isEmpty()) return
        press(Keystrokes.of(text))
    }

    /**
     * Presses DELETE, as many times as the user erased.
     *
     * @param count how many characters back.
     */
    fun onBackspace(count: Int) {
        if (count <= 0) return
        press(Keystrokes.backspaces(count))
    }

    /**
     * Presses each character of the clipboard, so a paste lands at the cursor without submitting the line.
     *
     * @param text the clipboard's text.
     */
    fun onPaste(text: String) {
        if (text.isEmpty()) return
        press(Keystrokes.of(text))
    }

    /**
     * Presses [keystrokes] on the terminal. A blocked agent takes them forced, as Send did; what the core cannot press as
     * a key (an accent, an emoji) is reported instead of being sent as text, which would submit the line.
     *
     * @param keystrokes the keys to press.
     */
    private fun press(keystrokes: Keystrokes) {
        val current = state.value
        if (!current.canType) return
        if (keystrokes.dropped.isNotEmpty()) {
            interaction.value = interaction.value.copy(refusal = AgentNotice.NotTypable)
        }
        // Ctrl is latched by the bar and has no effect on the phone's own keyboard: Ctrl then `c` typed here is the
        // interrupt, the same combination the bar's ^C sends (0.5.7).
        val armed = interaction.value.ctrlArmed
        val names = if (armed && keystrokes.names.size == 1) {
            val only = keystrokes.names.single()
            val letter = only.removePrefix("shift+").lowercase()
            if (letter.length == 1 && letter.single() in 'a'..'z') {
                listOf("ctrl+$letter") // i18n-ok: the core's key name, not a word
            } else {
                keystrokes.names
            }
        } else {
            keystrokes.names
        }
        if (armed) interaction.value = interaction.value.copy(ctrlArmed = false)
        if (names.isEmpty()) return
        viewModelScope.launch {
            val outcome = handle.value?.keys(names) ?: TerminalAction.Offline
            if (outcome != TerminalAction.Done) {
                interaction.value = interaction.value.copy(refusal = outcome.notice())
            }
        }
    }

    /** Interrupt: Ctrl+C through `terminal.interrupt`. */
    fun onInterrupt() {
        interaction.value = interaction.value.copy(menuOpen = false, lastKey = SentKey("^C"))
        viewModelScope.launch {
            val outcome = handle.value?.interrupt() ?: TerminalAction.Offline
            interaction.value = interaction.value.copy(refusal = if (outcome == TerminalAction.Done) null else outcome.notice())
        }
    }

    /** Opens the overflow menu. */
    fun onOpenMenu() {
        interaction.update {
            it.copy(
                menuOpen = true,
                modelPickerOpen = false,
                modelListOpen = false,
                modelListExplicit = false,
                stagedModel = null,
                effortDragging = false,
                modelCustomOpen = false,
            )
        }
    }

    /**
     * Closes the overflow menu. A dismissed sheet also drops the close question and the rename field: otherwise opening the
     * sheet again would show it stuck in that step.
     */
    fun onCloseMenu() {
        interaction.value = interaction.value.copy(menuOpen = false, confirmingClose = false, renaming = false)
    }

    /** Turns the menu into the rename field, with the current name in it (0.7.6). */
    fun onStartRename() {
        val current = interaction.value
        val draft = current.renameDraft.ifBlank { state.value.name }
        interaction.value = current.copy(
            renaming = true,
            renameDraft = draft,
            menuOpen = true,
            modelPickerOpen = false,
            modelListOpen = false,
            modelListExplicit = false,
            stagedModel = null,
            effortDragging = false,
            modelCustomOpen = false,
        )
    }

    /** @param text what the user typed as the new name. */
    fun onRenameDraft(text: String) {
        interaction.value = interaction.value.copy(renameDraft = text)
    }

    /**
     * Saves the typed name through the Rename action the Agents list uses (0.7.6): it renames the agent's Herdr desktop tab
     * when the terminal resolves to one, clearing a leftover `whistl.name`, and falls back to the terminal's `whistl.name`
     * label when the terminal is in no tab.
     *
     * An empty name is refused here rather than sent to the core, and the header takes the new name at once because the list
     * and this screen read the same terminal.
     */
    fun onConfirmRename() {
        val name = interaction.value.renameDraft.trim()
        if (name.isEmpty()) return
        interaction.value = interaction.value.copy(renaming = false, menuOpen = false)
        viewModelScope.launch {
            val outcome = agentsRepo.act(machineId, address, AgentAction.Rename(name))
            if (outcome != ActionResult.Done) {
                interaction.value = interaction.value.copy(refusal = AgentNotice.Refused)
            }
        }
    }

    /**
     * Asks this agent's machine for the subscription limits, on the tap (0.7.6). Same call as the Agents list's menu, so the two
     * sheets cannot disagree.
     */
    fun onShowLimits() {
        val current = interaction.value
        if (current.limitsLoading) return
        interaction.value = current.copy(limitsLoading = true, limits = null)
        viewModelScope.launch {
            if (limits == null) {
                interaction.value = interaction.value.copy(limitsLoading = false, limits = LimitsResult.Failed("no limits on this build"))
                return@launch
            }
            limits.refresh(machineId)
            val answer = limits.reports().value[machineId]
            interaction.value = interaction.value.copy(limitsLoading = false, limits = answer)
        }
    }

    /**
     * Turns the action sheet into the close question. The sheet stays open: the question is the same one the Agents list
     * and the Space detail ask, in the same component.
     */
    fun onAskClose() {
        interaction.value = interaction.value.copy(confirmingClose = true)
    }

    /** Goes back from the close question to the actions. */
    fun onCancelClose() {
        interaction.value = interaction.value.copy(confirmingClose = false)
    }

    /** Confirmed: kills the terminal, removes it, and closes the screen. */
    fun onConfirmClose() {
        interaction.value = interaction.value.copy(confirmingClose = false, menuOpen = false)
        viewModelScope.launch {
            val outcome = handle.value?.stopAndRemove() ?: TerminalAction.Offline
            interaction.value = if (outcome == TerminalAction.Done || outcome == TerminalAction.Gone) {
                interaction.value.copy(closed = true)
            } else {
                interaction.value.copy(refusal = outcome.notice())
            }
        }
    }

    /**
     * Pins this agent, or unpins it, through the same shared pins implementation the Agents list and the Space detail
     * write (the core's `herdr.pinned` label in the app), and closes the sheet as it does on the lists.
     */
    fun onTogglePin() {
        pins.toggle(pinKey)
        interaction.value = interaction.value.copy(menuOpen = false)
    }

    /**
     * Opens the model popover for the terminal's harness (SPEC §2.5). Opens on the discrete effort slider when the
     * active model exposes effort levels, or directly on the model list when it does not. A plain shell has no
     * catalog, so there is nothing to open.
     */
    fun onOpenModelPicker() {
        val current = state.value
        val baseCatalog = current.model.catalog ?: return
        if (!current.model.canSwitch || current.model.phase is ModelSwitchPhase.Pending) return
        val cached = if (baseCatalog.supportsDiscovery && baseCatalog.models.isEmpty()) {
            modelCatalogs?.cached(machineId, baseCatalog.id)
        } else {
            null
        }
        val effectiveCatalog = if (cached != null && !cached.isEmpty) {
            baseCatalog.withDiscovered(cached)
        } else {
            baseCatalog
        }
        val own = interaction.value
        val currentModelId = committedModelIdOf(own)
        val stops = effectiveCatalog.effortsFor(currentModelId)
        val currentEffort = currentEffortOf(own, effectiveCatalog, currentModelId)
        val sliderIndex = ModelControl.resolveEffortIndex(stops, currentEffort)
        val sliderValue = ModelControl.sliderValueForEffort(sliderIndex, stops.size)
        val nextCatalogState = when {
            effectiveCatalog.models.isNotEmpty() -> ModelCatalogState.Ready
            effectiveCatalog.supportsDiscovery && modelCatalogs != null -> ModelCatalogState.Loading
            else -> ModelCatalogState.Unavailable
        }
        interaction.update {
            it.copy(
                modelCatalog = effectiveCatalog,
                modelCatalogState = nextCatalogState,
                modelPickerOpen = true,
                modelListOpen = stops.isEmpty(),
                modelListExplicit = false,
                stagedModel = null,
                effortSliderValue = sliderValue,
                effortDragging = false,
                menuOpen = false,
                confirmingClose = false,
                renaming = false,
                modelSearch = "",
                modelCustomOpen = false,
                modelCustomId = "",
                modelEffort = observedEffortOf(own),
            )
        }
        if (effectiveCatalog.supportsDiscovery && modelCatalogs != null) {
            refreshModelCatalog(effectiveCatalog.id, modelFingerprint)
        }
    }

    /** Closes the model popover without changing anything. */
    fun onCloseModelPicker() {
        interaction.update {
            it.copy(
                modelPickerOpen = false,
                modelListOpen = false,
                modelListExplicit = false,
                stagedModel = null,
                effortDragging = false,
                modelCustomOpen = false,
            )
        }
    }

    /** Swaps the popover to the searchable model list screen. */
    fun onOpenModelList() {
        interaction.update {
            it.copy(
                modelListOpen = true,
                modelListExplicit = true,
                modelSearch = "",
                modelCustomOpen = false,
            )
        }
    }

    /** Returns from the model list to the effort slider, preserving any staged model. */
    fun onBackToEffort() {
        interaction.update { own ->
            val catalog = own.modelCatalog ?: return@update own
            val targetId = own.stagedModel?.id ?: committedModelIdOf(own)
            val stops = catalog.effortsFor(targetId)
            if (stops.isEmpty()) return@update own
            val effort = currentEffortOf(own, catalog, targetId)
            val index = ModelControl.resolveEffortIndex(stops, effort)
            own.copy(
                modelListOpen = false,
                effortDragging = false,
                effortSliderValue = ModelControl.sliderValueForEffort(index, stops.size),
                modelCustomOpen = false,
            )
        }
    }

    /** Cancels a staged model and returns to the active model's effort slider (or list when it has no efforts). */
    fun onCancelStagedModel() {
        interaction.update { own ->
            val catalog = own.modelCatalog ?: return@update own.copy(stagedModel = null)
            val currentId = committedModelIdOf(own)
            val stops = catalog.effortsFor(currentId)
            val effort = currentEffortOf(own, catalog, currentId)
            val index = ModelControl.resolveEffortIndex(stops, effort)
            own.copy(
                stagedModel = null,
                modelListOpen = stops.isEmpty(),
                effortDragging = false,
                effortSliderValue = ModelControl.sliderValueForEffort(index, stops.size),
            )
        }
    }

    /** Updates the effort slider preview during a drag; sends nothing to the harness. */
    fun onEffortSliderDrag(value: Float) {
        val clamped = ModelControl.clampFloat(value, 0f, 100f)
        interaction.update { own ->
            if (!own.modelPickerOpen) own else own.copy(effortSliderValue = clamped, effortDragging = true)
        }
    }

    /** Commits the previewed effort stop (and any staged model) once when the slider is released. */
    fun onEffortSliderRelease() {
        val own = interaction.value
        if (!own.modelPickerOpen) return
        val catalog = state.value.model.catalog ?: return
        val targetId = own.stagedModel?.id ?: committedModelIdOf(own)
        val stops = catalog.effortsFor(targetId)
        if (stops.isEmpty()) {
            interaction.update { it.copy(effortDragging = false) }
            return
        }
        val index = ModelControl.effortIndexFromSlider(own.effortSliderValue, stops.size)
        commitEffortStop(index)
    }

    /** Commits one effort stop directly (from tapping a stop label or releasing the slider). */
    fun onSelectEffortStop(index: Int) {
        if (!interaction.value.modelPickerOpen) return
        commitEffortStop(index)
    }

    /** Confirms a staged model with the currently positioned effort stop and closes the popover. */
    fun onApplyStagedModel() {
        val own = interaction.value
        val staged = own.stagedModel ?: return
        val catalog = state.value.model.catalog ?: return
        val stops = catalog.effortsFor(staged.id)
        val index = ModelControl.effortIndexFromSlider(own.effortSliderValue, stops.size)
        val chosenEffort = stops.getOrNull(index)
        interaction.update { it.copy(effortDragging = false) }
        commitStagedModel(staged, chosenEffort)
    }

    /** @param text what the user typed into the model search field. */
    fun onModelSearchChange(text: String) {
        interaction.update { it.copy(modelSearch = text) }
    }

    /** Expands or collapses the custom model id field. */
    fun onToggleCustomModel() {
        interaction.update { it.copy(modelCustomOpen = !it.modelCustomOpen) }
    }

    /** @param text the custom model id being typed. */
    fun onCustomModelChange(text: String) {
        interaction.update { it.copy(modelCustomId = text) }
    }

    /**
     * Picks a model from the list (SPEC §2.5):
     * - Picking the already-active model closes the popover without sending a redundant command.
     * - Picking a model with multiple effort levels stages it and returns to the effort slider.
     * - Picking a model with at most one effort stop applies it immediately and closes the popover.
     *
     * @param modelId the base id of the row.
     */
    fun onSelectModel(modelId: String) {
        val current = state.value
        val catalog = current.model.catalog ?: return
        if (!current.model.canSwitch) return
        val option = catalog.optionFor(modelId) ?: return
        val own = interaction.value
        val ambiguousCurrent = own.detectedModel?.ambiguous == true
        val currentOption = committedModelIdOf(own)?.takeUnless { ambiguousCurrent }?.let(catalog::optionFor)
        if (currentOption != null && currentOption.id.equals(option.id, ignoreCase = true)) {
            onCloseModelPicker()
            return
        }
        val stops = catalog.effortsFor(option.id)
        if (stops.size <= 1) {
            applyModelAndEffort(catalog, option, stops.firstOrNull())
            return
        }
        val preferredEffort = currentEffortOf(own, catalog, option.id)
        val index = ModelControl.resolveEffortIndex(stops, preferredEffort)
        interaction.update {
            it.copy(
                stagedModel = StagedModel(option.id, option.label, option.provider?.label),
                modelListOpen = false,
                modelSearch = "",
                modelCustomOpen = false,
                effortDragging = false,
                effortSliderValue = ModelControl.sliderValueForEffort(index, stops.size),
            )
        }
    }

    private fun commitEffortStop(index: Int) {
        val current = state.value
        val catalog = current.model.catalog ?: return
        if (!current.model.canSwitch) {
            interaction.update { it.copy(effortDragging = false) }
            return
        }
        val own = interaction.value
        val staged = own.stagedModel
        val targetId = staged?.id ?: committedModelIdOf(own)
        val stops = catalog.effortsFor(targetId)
        val choice = stops.getOrNull(index) ?: return
        val snapped = ModelControl.sliderValueForEffort(index, stops.size)
        interaction.update { it.copy(effortSliderValue = snapped, effortDragging = false) }

        if (staged != null) {
            commitStagedModel(staged, choice)
            return
        }

        if (catalog.id == "opencode") {
            val option = resolveOpenCodeOption(own, catalog)
            if (option == null) {
                // Several providers share the label or the model is unknown: never send to a guessed provider.
                interaction.update {
                    it.copy(modelListOpen = true, modelListExplicit = true, stagedModel = null)
                }
                return
            }
            val observed = observedEffortOf(own)
            if (observed != null && choice.equals(observed, ignoreCase = true)) {
                onCloseModelPicker()
                return
            }
            sendOpenCodeModel(
                option = option,
                targetId = option.id,
                targetLabel = option.label,
                targetEffort = choice,
                kind = ModelSwitchKind.Effort,
                replaceEffort = true,
            )
            return
        }

        val currentEffort = observedEffortOf(own)
        if (currentEffort != null && choice.equals(currentEffort, ignoreCase = true)) {
            // Released on the stop already in use: nothing to send, close the popover.
            onCloseModelPicker()
            return
        }

        when {
            catalog.effortCommand != null -> {
                val command = ModelSwitchCommand.effort(catalog, choice, stops) ?: return
                val detected = own.detectedModel ?: own.chosenModel
                sendModelCommand(
                    command = command,
                    targetId = detected?.id.orEmpty(),
                    targetLabel = detected?.label.orEmpty(),
                    targetEffort = choice,
                    kind = ModelSwitchKind.Effort,
                    replaceEffort = true,
                )
            }

            catalog.supportsFamilies -> {
                val baseId = targetId?.let { catalog.optionFor(it)?.id ?: it }
                if (baseId == null) {
                    interaction.update { it.copy(modelEffort = choice) }
                    onCloseModelPicker()
                    return
                }
                val option = catalog.optionFor(baseId)
                val variant = catalog.variantFor(baseId, choice)
                val command = ModelSwitchCommand.model(catalog, variant) ?: return
                sendModelCommand(
                    command = command,
                    targetId = variant,
                    targetLabel = option?.label ?: variant,
                    targetEffort = choice,
                    kind = ModelSwitchKind.Model,
                    replaceEffort = true,
                )
            }

            catalog.id == "codex" -> {
                val command = ModelSwitchCommand.codexModel(rawId = null, rawEffort = choice) ?: return
                val detected = own.detectedModel ?: own.chosenModel
                sendModelCommand(
                    command = command,
                    targetId = detected?.id.orEmpty(),
                    targetLabel = detected?.label.orEmpty(),
                    targetEffort = choice,
                    kind = ModelSwitchKind.Effort,
                    replaceEffort = true,
                )
            }

            else -> {
                interaction.update { it.copy(modelEffort = choice.takeUnless { it == "default" }) }
                onCloseModelPicker()
            }
        }
    }

    private fun commitStagedModel(staged: StagedModel, chosenEffort: String?) {
        val current = state.value
        val catalog = current.model.catalog ?: return
        if (!current.model.canSwitch) return
        val option = catalog.optionFor(staged.id) ?: return
        applyModelAndEffort(catalog, option, chosenEffort)
    }

    private fun applyModelAndEffort(catalog: ModelCatalog, option: ModelOption, chosenEffort: String?) {
        val normalizedEffort = chosenEffort?.takeUnless { it.equals("default", ignoreCase = true) }
        when {
            catalog.id == "opencode" -> {
                val variant = chosenEffort?.takeIf { it.isNotBlank() } ?: "default"
                sendOpenCodeModel(
                    option = option,
                    targetId = option.id,
                    targetLabel = option.label,
                    targetEffort = variant,
                    kind = ModelSwitchKind.Model,
                    replaceEffort = true,
                )
            }

            catalog.familyFor(option.id) != null -> {
                val variant = catalog.variantFor(option.id, normalizedEffort)
                val command = ModelSwitchCommand.model(catalog, variant) ?: return
                sendModelCommand(
                    command = command,
                    targetId = variant,
                    targetLabel = option.label,
                    targetEffort = catalog.effortFor(variant) ?: normalizedEffort,
                    kind = ModelSwitchKind.Model,
                    replaceEffort = true,
                )
            }

            catalog.effortCommand != null -> {
                val modelCmd = ModelSwitchCommand.model(catalog, option.id) ?: return
                val effortCmd = normalizedEffort?.let { ModelSwitchCommand.effort(catalog, it, option.efforts) }
                sendModelCommand(
                    command = modelCmd,
                    followUpCommand = effortCmd,
                    targetId = option.id,
                    targetLabel = option.label,
                    targetEffort = normalizedEffort,
                    kind = ModelSwitchKind.Model,
                    replaceEffort = true,
                )
            }

            catalog.id == "codex" -> {
                val command = ModelSwitchCommand.codexModel(option.id, normalizedEffort) ?: return
                sendModelCommand(
                    command = command,
                    targetId = option.id,
                    targetLabel = option.label,
                    targetEffort = normalizedEffort,
                    kind = ModelSwitchKind.Model,
                    replaceEffort = true,
                )
            }

            else -> {
                val command = ModelSwitchCommand.model(catalog, option.id) ?: return
                sendModelCommand(
                    command = command,
                    targetId = option.id,
                    targetLabel = option.label,
                    targetEffort = normalizedEffort,
                    kind = ModelSwitchKind.Model,
                    replaceEffort = true,
                )
            }
        }
    }

    /**
     * Sends the custom model id from the popover. An id the sanitizer refuses is not sent.
     */
    fun onSubmitCustomModel() {
        val current = state.value
        val catalog = current.model.catalog ?: return
        if (!current.model.canSwitch || !catalog.supportsCustomId) return
        val id = ModelSwitchCommand.sanitizeModelId(interaction.value.modelCustomId) ?: return
        val option = catalog.optionFor(id)
        val effort = interaction.value.modelEffort
            ?: interaction.value.detectedModel?.effort
            ?: defaultEffort(catalog)
        val variant = catalog.variantFor(id, effort)
        val command = ModelSwitchCommand.model(catalog, variant) ?: return
        sendModelCommand(
            command = command,
            targetId = variant,
            targetLabel = option?.label ?: variant,
            targetEffort = catalog.effortFor(variant),
            kind = ModelSwitchKind.Model,
            replaceEffort = true,
        )
    }

    /**
     * Opens the harness's own picker (`/model` or `/models`). In Chat the screen returns to Terminal, where the
     * picker is visible; the command itself is the one the harness knows.
     */
    fun onOpenNativeModelPicker() {
        val current = state.value
        val catalog = current.model.catalog ?: return
        if (!current.model.canSwitch) return
        sendModelCommand(
            command = catalog.nativePickerCommand,
            targetId = catalog.nativePickerCommand,
            targetLabel = catalog.nativePickerCommand,
            targetEffort = null,
            kind = ModelSwitchKind.NativePicker,
        )
    }

    /**
     * The one place a terminal-text model command is sent. The phase is set before the coroutine starts and the
     * switch is refused while another one is [ModelSwitchPhase.Pending], so a double tap sends exactly one command.
     */
    private fun sendModelCommand(
        command: String,
        targetId: String,
        targetLabel: String,
        targetEffort: String?,
        kind: ModelSwitchKind,
        followUpCommand: String? = null,
        replaceEffort: Boolean = false,
    ) {
        val pending = ModelSwitchPhase.Pending(
            targetId = targetId,
            targetLabel = targetLabel,
            targetEffort = targetEffort,
            command = command,
            startedAtMs = System.nanoTime() / 1_000_000,
            kind = kind,
        )
        val baseline = TerminalModelParser.tail(state.value.frame).joinToString("\n") // i18n-ok: a newline separator, not visible
        val previous = interaction.getAndUpdate { own ->
            if (own.modelPhase is ModelSwitchPhase.Pending) {
                own
            } else {
                own.copy(
                    modelPhase = pending,
                    modelBaseline = baseline,
                    modelPickerOpen = false,
                    modelListOpen = false,
                    modelListExplicit = false,
                    stagedModel = null,
                    effortDragging = false,
                    modelCustomOpen = false,
                    modelFlash = null,
                    refusal = null,
                    lastKey = null,
                    modelEffort = if (replaceEffort) targetEffort else targetEffort ?: own.modelEffort,
                )
            }
        }
        if (previous.modelPhase is ModelSwitchPhase.Pending) return
        val generation = ++modelSwitchGeneration
        val fingerprint = modelFingerprint
        modelTimeoutJob?.cancel()
        viewModelScope.launch {
            val outcome = handle.value?.send(command, force = false) ?: TerminalAction.Offline
            when (outcome) {
                TerminalAction.Done -> when (kind) {
                    ModelSwitchKind.NativePicker -> {
                        modelTimeoutJob?.cancel()
                        interaction.update {
                            if (it.modelPhase == pending) {
                                it.copy(modelPhase = ModelSwitchPhase.Idle, chosenModel = null, modelBaseline = null)
                            } else {
                                it
                            }
                        }
                        if (interaction.value.mode == AgentViewMode.Chat) onMode(AgentViewMode.Terminal)
                        showModelFlash(ModelFlash.PickerOpened(command))
                    }

                    else -> {
                        var followUpNotice: AgentNotice? = null
                        if (followUpCommand != null) {
                            delay(CLAUDE_EFFORT_FOLLOWUP_DELAY_MS)
                            // The program or the switch may have changed while the follow-up waited.
                            if (!isCurrentSwitch(generation, fingerprint)) return@launch
                            val followUp = handle.value?.send(followUpCommand, force = false) ?: TerminalAction.Offline
                            if (followUp != TerminalAction.Done) followUpNotice = followUp.notice()
                        }
                        val notice = followUpNotice
                        val settledPending = if (notice != null) pending.copy(targetEffort = null) else pending
                        var handledNotice = false
                        interaction.update { current ->
                            if (generation != modelSwitchGeneration || modelFingerprint != fingerprint) {
                                return@update current
                            }
                            when {
                                current.modelPhase == pending -> {
                                    if (notice != null) handledNotice = true
                                    current.copy(
                                        modelPhase = settledPending,
                                        // An effort switch with no known current model must not replace the remembered
                                        // choice with an empty label. A refused follow-up effort is not remembered.
                                        chosenModel = if (targetId.isBlank()) {
                                            current.chosenModel
                                        } else {
                                            DetectedModel(targetId, targetLabel, if (notice != null) null else targetEffort)
                                        },
                                        detectedModel = null,
                                        modelEffort = if (notice != null) null else current.modelEffort,
                                        modelBaseline = if (notice != null) null else current.modelBaseline,
                                        refusal = notice ?: current.refusal,
                                    )
                                }

                                notice != null && current.modelPhase is ModelSwitchPhase.Confirmed &&
                                    matchesConfirmedTarget(current, current.modelPhase.detected, targetId) -> {
                                    handledNotice = true
                                    current.copy(
                                        // The footer confirmed the model before the refused follow-up: show the notice
                                        // and keep only an effort the footer itself reported.
                                        modelEffort = current.modelPhase.detected.effort ?: current.detectedModel?.effort,
                                        refusal = notice,
                                    )
                                }

                                else -> current
                            }
                        }
                        if (notice != null && handledNotice && isCurrentSwitch(generation, fingerprint)) {
                            // Re-evaluate a footer that already arrived now that the refused effort is no longer
                            // the pending target; the refusal notice stays in state.
                            handle.value?.screen?.value?.let { observeModel(it) }
                        }
                        if (interaction.value.modelPhase == settledPending) scheduleModelTimeout(settledPending)
                    }
                }

                else -> {
                    val failure = outcome.modelFailure()
                    interaction.update {
                        if (it.modelPhase == pending) {
                            it.copy(
                                modelPhase = ModelSwitchPhase.Failed(targetLabel, failure),
                                modelEffort = previous.modelEffort,
                                refusal = outcome.notice(),
                                modelBaseline = null,
                            )
                        } else {
                            it
                        }
                    }
                }
            }
        }
    }

    /**
     * Switches an OpenCode session through its server API (SPEC §2.5). Nothing is ever sent to the terminal as text;
     * the pending phase is set synchronously so a double tap is refused like any other harness.
     */
    private fun sendOpenCodeModel(
        option: ModelOption,
        targetId: String,
        targetLabel: String,
        targetEffort: String?,
        kind: ModelSwitchKind,
        replaceEffort: Boolean,
    ) {
        val pending = ModelSwitchPhase.Pending(
            targetId = targetId,
            targetLabel = targetLabel,
            targetEffort = targetEffort,
            command = "opencode api POST /api/session/model",
            startedAtMs = System.nanoTime() / 1_000_000,
            kind = kind,
            accepted = false,
        )
        val baseline = TerminalModelParser.tail(state.value.frame).joinToString("\n") // i18n-ok: a newline separator, not visible
        val previous = interaction.getAndUpdate { own ->
            if (own.modelPhase is ModelSwitchPhase.Pending) {
                own
            } else {
                own.copy(
                    modelPhase = pending,
                    modelBaseline = baseline,
                    modelPickerOpen = false,
                    modelListOpen = false,
                    modelListExplicit = false,
                    stagedModel = null,
                    effortDragging = false,
                    modelCustomOpen = false,
                    modelFlash = null,
                    refusal = null,
                    lastKey = null,
                    modelEffort = if (replaceEffort) targetEffort else targetEffort ?: own.modelEffort,
                )
            }
        }
        if (previous.modelPhase is ModelSwitchPhase.Pending) return
        val generation = ++modelSwitchGeneration
        val fingerprint = modelFingerprint
        modelTimeoutJob?.cancel()
        viewModelScope.launch {
            val rawId = option.openCodeRawId()
            val providerId = option.provider?.id?.takeIf { it.isNotBlank() }
            if (!isCurrentSwitch(generation, fingerprint)) return@launch
            val session = if (rawId != null && providerId != null) {
                resolveOpenCodeSession(currentTerminal())
            } else {
                OpenCodeSession.Failed
            }
            if (!isCurrentSwitch(generation, fingerprint)) return@launch
            val ready = session as? OpenCodeSession.Ready
            val accepted = if (ready != null && rawId != null && providerId != null) {
                if (!isCurrentSwitch(generation, fingerprint)) return@launch
                val repo = modelCatalogs
                if (repo == null) {
                    false
                } else {
                    try {
                        val variant = targetEffort?.takeIf { it.isNotBlank() } ?: "default"
                        repo.switchOpenCodeModel(machineId, ready.sessionId, rawId, providerId, variant)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
            } else {
                false
            }
            if (!isCurrentSwitch(generation, fingerprint)) return@launch
            if (!accepted) {
                val noSession = session is OpenCodeSession.None
                val failure = if (noSession) ModelSwitchFailure.NoSession else ModelSwitchFailure.Refused
                val notice = if (noSession) AgentNotice.OpenCodeNeedsMessage else AgentNotice.Refused
                interaction.update {
                    if (it.modelPhase == pending) {
                        it.copy(
                            modelPhase = ModelSwitchPhase.Failed(targetLabel, failure),
                            modelEffort = previous.modelEffort,
                            refusal = notice,
                            modelBaseline = null,
                        )
                    } else {
                        it
                    }
                }
                return@launch
            }
            val acceptedPending = pending.copy(accepted = true)
            var acceptedNow = false
            interaction.update {
                if (it.modelPhase == pending) {
                    acceptedNow = true
                    it.copy(
                        modelPhase = acceptedPending,
                        // The screen may already show the new footer from while the API call was in flight.
                        modelBaseline = null,
                        chosenModel = if (targetId.isBlank()) {
                            it.chosenModel
                        } else {
                            DetectedModel(targetId, targetLabel, targetEffort)
                        },
                        detectedModel = null,
                    )
                } else {
                    it
                }
            }
            if (!acceptedNow) return@launch
            // Re-evaluate the latest frame through the same path as a new frame, so an idle TUI confirms immediately.
            handle.value?.screen?.value?.let { observeModel(it) }
            if (interaction.value.modelPhase == acceptedPending) scheduleModelTimeout(acceptedPending)
        }
    }

    /**
     * Resolves the current OpenCode session through the transcript seam (SPEC §2.5). It always opens a fresh reader and
     * refreshes it once, never touching the Chat loop's reader; placeholder titles and waiting-for-session statuses mean
     * OpenCode has no session yet, while every read failure is a refusal.
     */
    private suspend fun resolveOpenCodeSession(terminal: io.github.werlang.whistl.domain.Terminal?): OpenCodeSession {
        if (terminal == null) return OpenCodeSession.Failed
        if (OpenCodeTranscriptCommand.isPlaceholderTitle(terminal.title)) return OpenCodeSession.None
        val service = chat ?: return OpenCodeSession.Failed
        val reader = service.open(machineId, terminal) ?: return OpenCodeSession.Failed
        val read = try {
            withTimeoutOrNull(CHAT_READ_TIMEOUT_MS) { reader.refresh() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return OpenCodeSession.Failed
        } ?: return OpenCodeSession.Failed
        return when (read.status) {
            ChatReadStatus.WaitingMetadata, ChatReadStatus.WaitingTranscript -> OpenCodeSession.None
            ChatReadStatus.WaitingDatabase, ChatReadStatus.ReadError -> OpenCodeSession.Failed
            ChatReadStatus.Ready -> {
                val sessionId = read.sessionId ?: return OpenCodeSession.Failed
                if (OpenCodeTranscriptCommand.isValidSessionId(sessionId)) {
                    OpenCodeSession.Ready(sessionId)
                } else {
                    OpenCodeSession.Failed
                }
            }
        }
    }

    /** Whether a confirmed model is the same target the follow-up was sent for. */
    private fun matchesConfirmedTarget(own: Interaction, detected: DetectedModel, targetId: String): Boolean {
        if (targetId.isBlank()) return false
        val catalog = own.modelCatalog
        return if (catalog != null) {
            TerminalModelParser.matchesTarget(detected, targetId, catalog)
        } else {
            detected.id.equals(targetId, ignoreCase = true)
        }
    }

    /** Whether a confirm/follow-up still belongs to the current switch and foreground program. */
    private fun isCurrentSwitch(generation: Long, fingerprint: ModelFingerprint?): Boolean =
        generation == modelSwitchGeneration && modelFingerprint == fingerprint

    /** The raw provider model id for OpenCode, exactly as the harness reported it. */
    private fun ModelOption.openCodeRawId(): String? {
        provider?.id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val raw = providerModelId?.takeIf { it.isNotBlank() } ?: id
        return raw.takeIf { it.isNotBlank() }
    }

    /** The unique OpenCode catalog row currently shown, or `null` when the footer was ambiguous or unknown. */
    private fun resolveOpenCodeOption(own: Interaction, catalog: ModelCatalog): ModelOption? {
        if (own.detectedModel?.ambiguous == true) return null
        val id = committedModelIdOf(own) ?: return null
        val option = catalog.optionFor(id) ?: return null
        return option.takeIf { it.openCodeRawId() != null && !it.provider?.id.isNullOrBlank() }
    }

    private sealed interface OpenCodeSession {
        data class Ready(val sessionId: String) : OpenCodeSession

        /** No session exists yet: placeholder title, WaitingMetadata or WaitingTranscript. */
        data object None : OpenCodeSession

        /** The session could not be read or resolved (failure, timeout, exception or missing service). */
        data object Failed : OpenCodeSession
    }

    /** Queries the live harness catalog over `machine.exec` (respecting the repository's cache/retry window). */
    private fun refreshModelCatalog(harnessId: String, fingerprint: ModelFingerprint?) {
        val repo = modelCatalogs ?: return
        modelDiscoveryJob?.cancel()
        modelDiscoveryJob = viewModelScope.launch {
            val result = repo.discover(machineId, harnessId)
            if (fingerprint != null && fingerprint != modelFingerprint) return@launch
            interaction.update { own ->
                val base = own.modelCatalog?.takeIf { it.id == harnessId } ?: return@update own
                when (result) {
                    is ModelCatalogResult.Ready -> {
                        val merged = base.withDiscovered(result.catalog)
                        val canInspectCurrentFrame = fingerprint != null && modelFrameFingerprint == fingerprint
                        val detected = own.detectedModel ?: if (canInspectCurrentFrame) {
                            TerminalModelParser.detect(state.value.frame, merged)
                        } else {
                            null
                        }
                        val nextWithCatalog = own.copy(
                            modelCatalog = merged,
                            modelCatalogState = ModelCatalogState.Ready,
                            detectedModel = detected,
                            modelEffort = if (own.modelPhase is ModelSwitchPhase.Pending) {
                                own.modelEffort
                            } else {
                                detected?.effort ?: own.modelEffort
                            },
                        )
                        if (nextWithCatalog.modelPickerOpen && !nextWithCatalog.effortDragging) {
                            val targetId = nextWithCatalog.stagedModel?.id ?: committedModelIdOf(nextWithCatalog)
                            val stops = merged.effortsFor(targetId)
                            val effort = currentEffortOf(nextWithCatalog, merged, targetId)
                            val index = ModelControl.resolveEffortIndex(stops, effort)
                            nextWithCatalog.copy(
                                effortSliderValue = ModelControl.sliderValueForEffort(index, stops.size),
                                modelListOpen = if (nextWithCatalog.modelListExplicit) true else stops.isEmpty(),
                            )
                        } else {
                            nextWithCatalog
                        }
                    }

                    ModelCatalogResult.Unavailable -> {
                        val hasExisting = base.models.isNotEmpty()
                        val nextState = if (hasExisting) ModelCatalogState.Ready else ModelCatalogState.Unavailable
                        val targetId = own.stagedModel?.id ?: committedModelIdOf(own)
                        val hasStops = base.effortsFor(targetId).isNotEmpty()
                        own.copy(
                            modelCatalogState = nextState,
                            modelListOpen = if (own.modelPickerOpen && !hasStops) true else own.modelListOpen,
                        )
                    }
                }
            }
        }
    }

    private fun committedModelIdOf(own: Interaction): String? = when (val phase = own.modelPhase) {
        is ModelSwitchPhase.Pending -> phase.targetId.takeIf {
            phase.kind != ModelSwitchKind.NativePicker && it.isNotBlank()
        }
        else -> (own.detectedModel ?: own.chosenModel ?: (phase as? ModelSwitchPhase.Confirmed)?.detected)?.id
    }

    /** The effort really observed in the footer or successfully sent, without assuming a model default. */
    private fun observedEffortOf(own: Interaction): String? =
        (own.modelPhase as? ModelSwitchPhase.Pending)?.targetEffort
            ?: own.detectedModel?.effort
            ?: own.modelEffort
            ?: own.chosenModel?.effort
            ?: (own.modelPhase as? ModelSwitchPhase.Confirmed)?.detected?.effort

    private fun currentEffortOf(own: Interaction, catalog: ModelCatalog, modelId: String?): String? {
        observedEffortOf(own)?.let { return it }
        val option = modelId?.let(catalog::optionFor)
        return option?.defaultEffort ?: defaultEffort(catalog)
    }

    /** Settles a pending switch as [ModelSwitchPhase.SentUnverified] after the confirmation window. */
    private fun scheduleModelTimeout(pending: ModelSwitchPhase.Pending) {
        modelTimeoutJob?.cancel()
        modelTimeoutJob = viewModelScope.launch {
            delay(ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS)
            var settled = false
            interaction.update {
                if (it.modelPhase == pending) {
                    settled = true
                    it.copy(modelPhase = ModelSwitchPhase.SentUnverified, modelBaseline = null)
                } else {
                    it
                }
            }
            if (settled) {
                handle.value?.screen?.value?.let { observeModel(it) }
            }
        }
    }

    /** Shows [flash] in the status bar for a short moment. */
    private fun showModelFlash(flash: ModelFlash) {
        modelFlashJob?.cancel()
        interaction.update { it.copy(modelFlash = flash) }
        modelFlashJob = viewModelScope.launch {
            delay(MODEL_FLASH_MS)
            interaction.update { if (it.modelFlash == flash) it.copy(modelFlash = null) else it }
        }
    }

    /**
     * Reads the terminal footer for the model switcher, keeps the last model across a covered footer, and
     * confirms a pending switch when the footer matches it. A change of foreground PID or harness clears the
     * remembered model (SPEC §2.5).
     *
     * @param output the newest screen, or `null` to re-read only the terminal metadata.
     */
    private fun observeModel(output: TerminalScreen?) {
        val terminal = currentTerminal()
        val catalog = ModelSwitcher.catalogFor(terminal)
        val frame = output?.frame
        val previousFingerprint = modelFingerprint
        val previous = interaction.getAndUpdate { own -> applyModelState(own, terminal, catalog, frame) }
        val now = interaction.value
        val currentFingerprint = modelFingerprint
        if (currentFingerprint != previousFingerprint) {
            modelDiscoveryJob?.cancel()
            val discoveredCatalog = now.modelCatalog
            if (discoveredCatalog != null && discoveredCatalog.supportsDiscovery && modelCatalogs != null) {
                refreshModelCatalog(discoveredCatalog.id, currentFingerprint)
            }
        }
        if (previous.modelPhase is ModelSwitchPhase.Pending && now.modelPhase !is ModelSwitchPhase.Pending) {
            modelTimeoutJob?.cancel()
            val pending = previous.modelPhase
            val confirmed = now.modelPhase as? ModelSwitchPhase.Confirmed
            if (confirmed != null && pending.kind != ModelSwitchKind.NativePicker) {
                showModelFlash(
                    when (pending.kind) {
                        ModelSwitchKind.Effort -> ModelFlash.EffortSet(pending.targetEffort ?: pending.targetLabel)
                        else -> ModelFlash.ModelSet(confirmed.detected.label)
                    },
                )
            }
        }
    }

    /** The pure part of [observeModel]: the next interaction state for a terminal, catalog and frame. */
    private fun applyModelState(
        own: Interaction,
        terminal: io.github.werlang.whistl.domain.Terminal?,
        catalog: ModelCatalog?,
        frame: TerminalFrame?,
    ): Interaction {
        if (catalog == null) {
            // A terminal that is merely gone/offline keeps the last catalog so its menu stays consistent.
            // A terminal that now runs a plain shell or an unknown harness loses the model entry.
            return if (terminal != null && own.modelCatalog != null) {
                modelFingerprint = null
                own.copy(
                    modelCatalog = null,
                    modelCatalogState = ModelCatalogState.Unavailable,
                    detectedModel = null,
                    chosenModel = null,
                    modelPhase = ModelSwitchPhase.Idle,
                    modelBaseline = null,
                    modelPickerOpen = false,
                    modelListOpen = false,
                    modelListExplicit = false,
                    stagedModel = null,
                    effortDragging = false,
                    modelCustomOpen = false,
                    modelFlash = null,
                )
            } else {
                own
            }
        }
        val fingerprint = ModelFingerprint(terminal?.foreground?.pid, catalog.id)
        var next = own
        if (fingerprint != modelFingerprint) {
            modelFingerprint = fingerprint
            val cached = if (catalog.supportsDiscovery) modelCatalogs?.cached(machineId, catalog.id) else null
            val hydrated = if (cached != null && !cached.isEmpty) catalog.withDiscovered(cached) else catalog
            val initialState = when {
                hydrated.models.isNotEmpty() -> ModelCatalogState.Ready
                hydrated.supportsDiscovery && modelCatalogs != null -> ModelCatalogState.Loading
                else -> ModelCatalogState.Unavailable
            }
            next = own.copy(
                modelCatalog = hydrated,
                modelCatalogState = initialState,
                detectedModel = null,
                chosenModel = null,
                modelPhase = ModelSwitchPhase.Idle,
                modelBaseline = null,
                modelPickerOpen = false,
                modelListOpen = false,
                modelListExplicit = false,
                stagedModel = null,
                effortSliderValue = 0f,
                effortDragging = false,
                modelSearch = "",
                modelCustomOpen = false,
                modelCustomId = "",
                modelEffort = null,
                modelFlash = null,
            )
        } else if (next.modelCatalog?.id != catalog.id) {
            next = next.copy(modelCatalog = catalog)
        }
        val activeCatalog = next.modelCatalog ?: catalog
        if (frame == null) return next
        modelFrameFingerprint = fingerprint
        val tail = TerminalModelParser.tail(frame).joinToString("\n") // i18n-ok: a newline separator, not visible
        if (next.modelBaseline != null) {
            if (tail == next.modelBaseline) return next
            next = next.copy(modelBaseline = null)
        }
        val detected = TerminalModelParser.detect(frame, activeCatalog) ?: return next
        val phase = next.modelPhase
        return when (phase) {
            is ModelSwitchPhase.Pending -> {
                if (TerminalModelParser.matchesTarget(detected, phase, activeCatalog)) {
                    // A family-only footer carries no variant or effort; keep the pending target's variant and
                    // effort rather than letting a missing value replace them.
                    val confirmed = if (phase.targetId.isNotBlank() &&
                        !detected.id.equals(phase.targetId, ignoreCase = true) &&
                        detected.effort == null && phase.targetEffort != null
                    ) {
                        detected.copy(id = phase.targetId, effort = phase.targetEffort)
                    } else {
                        detected
                    }
                    next.copy(
                        modelPhase = ModelSwitchPhase.Confirmed(confirmed),
                        detectedModel = confirmed,
                        chosenModel = confirmed,
                        modelEffort = confirmed.effort ?: next.modelEffort,
                    )
                } else {
                    next
                }
            }

            else -> next.copy(
                detectedModel = detected,
                chosenModel = if (phase is ModelSwitchPhase.SentUnverified) detected else next.chosenModel,
                modelEffort = detected.effort ?: next.modelEffort,
            )
        }
    }

    /** The effort a family row starts at, or `null` for a harness whose effort is separate. */
    private fun defaultEffort(catalog: ModelCatalog): String? = when {
        catalog.supportsFamilies -> ModelCatalog.DEFAULT_EFFORT
        else -> null
    }

    /** The screen closes: the terminal stops being read and the machine's lease is given back. */
    fun onLeave() {
        stopChatLoop()
        handle.value?.close()
    }

    /**
     * Reconnects the agent's machine without leaving the screen: the same immediate attempt the Machines card menu offers
     * (SPEC §2.5). The header offers it only while [canReconnect] holds.
     */
    fun onReconnect() {
        viewModelScope.launch {
            try {
                machines.reconnect(machineId)
            } catch (e: NoSuchElementException) {
                // The machine left the app while the screen was open: the terminal is gone, as when it cannot be opened.
                interaction.update { it.copy(unavailable = true) }
            }
        }
    }

    override fun onCleared() {
        onLeave()
    }

    /**
     * Sends what is in the field as keys, without Return (0.6.1). A TUI that waits for one key — the `m` after a leader
     * like Ctrl+X, a `y` in a prompt — needs the character at the cursor, not a submitted line, and the Send button alone
     * cannot express that.
     */
    fun onSendKeys() {
        clearSessionNotice()
        val current = state.value
        if (!current.canType) return
        val own = interaction.value
        val text = own.input.text
        if (text.isEmpty()) return
        val keystrokes = Keystrokes.of(text)
        interaction.value = own.copy(input = TextFieldValue(""), ctrlArmed = false)
        if (keystrokes.dropped.isNotEmpty()) {
            interaction.value = interaction.value.copy(refusal = AgentNotice.NotTypable)
        }
        if (keystrokes.isEmpty) return
        sendKeys(keystrokes.names)
    }

    /**
     * Answers the active pending question card by pressing `down` × [optionIndex] then `enter` on the live terminal.
     * Enforces an anti-double-send guard per card and requires a live, connected terminal.
     *
     * @param questionId the transcript item id of the question card.
     * @param optionIndex 0-based index of the tapped option.
     */
    fun onAnswerQuestion(questionId: Long, optionIndex: Int) {
        clearSessionNotice()
        val current = state.value
        if (current.mode != AgentViewMode.Chat || !current.canType) return
        if (activeQuestionId(current.chat.items) != questionId) return
        val question = current.chat.items.firstOrNull { it.id == questionId } as? ChatItem.Question ?: return
        if (optionIndex !in question.options.indices) return
        val previous = interaction.getAndUpdate { own ->
            if (questionId in own.answeringQuestions) own
            else own.copy(answeringQuestions = own.answeringQuestions + questionId)
        }
        if (questionId in previous.answeringQuestions) return
        sendKeys(questionOptionKeys(optionIndex))
    }

    /**
     * Cancels the active pending question card by pressing `esc` on the live terminal.
     * Enforces an anti-double-send guard per card and requires a live, connected terminal.
     *
     * @param questionId the transcript item id of the question card.
     */
    fun onCancelQuestion(questionId: Long) {
        clearSessionNotice()
        val current = state.value
        if (current.mode != AgentViewMode.Chat || !current.canType) return
        if (activeQuestionId(current.chat.items) != questionId) return
        val previous = interaction.getAndUpdate { own ->
            if (questionId in own.answeringQuestions) own
            else own.copy(answeringQuestions = own.answeringQuestions + questionId)
        }
        if (questionId in previous.answeringQuestions) return
        sendKeys(QUESTION_CANCEL_KEYS)
    }

    private fun sendKeys(names: List<String>) {
        viewModelScope.launch {
            val outcome = handle.value?.keys(names) ?: TerminalAction.Offline
            if (outcome != TerminalAction.Done) interaction.value = interaction.value.copy(refusal = outcome.notice())
        }
    }

    /** The agent's terminal as the repository lists it now, or `null` when it is gone. */
    private fun currentTerminal(): io.github.werlang.whistl.domain.Terminal? =
        agentsRepo.agents.value
            .firstOrNull { it.machineId == machineId && it.agent.terminal.address == address }
            ?.agent?.terminal

    /** The machine's connection now, without opening a new one. A removed machine reads as offline. */
    private fun connectionNow(): ConnectionState = try {
        machines.observe(machineId).value
    } catch (e: NoSuchElementException) {
        ConnectionState.Offline
    }

    /**
     * A compact identity of the terminal metadata a read must still match when it finishes: its lifecycle state, its
     * foreground process, its dynamic title and its harness. The title is compared only after the read, so a title
     * change never wakes the loop (V1) but a read that resolved the old title is discarded instead of published as the
     * new conversation. The harness is included because a wrapper can `exec` another agent under the same PID; a changed
     * harness replaces the reader instead of reusing a conversation belonging to the previous program. A turn or status
     * change leaves it alone, so a finishing turn does not discard its own read. It contains no text that is ever logged.
     *
     * @property state the terminal's lifecycle state.
     * @property pid the foreground process id.
     * @property title the dynamic title the reader resolved the session from.
     * @property harnessId the transcript service's stable harness key.
     */
    private data class ChatSignature(
        val state: TerminalState?,
        val pid: Long?,
        val title: String?,
        val harnessId: String?,
    )

    /**
     * What the remembered model belongs to: the foreground process and the harness. A change in either means the
     * old footer described another program, so the chip starts unknown again.
     *
     * @property pid the foreground process id, or `null` when the core reports none.
     * @property harnessId the model catalog's stable harness id.
     */
    private data class ModelFingerprint(val pid: Long?, val harnessId: String)

    private fun signatureOf(terminal: io.github.werlang.whistl.domain.Terminal): ChatSignature {
        val identity = chat?.identify(terminal)
        return ChatSignature(
            state = terminal.state,
            pid = terminal.foreground?.pid,
            title = if ((identity as? ChatHarnessIdentity.Supported)?.adapterId == "opencode") terminal.title else null,
            harnessId = identity?.key,
        )
    }

    /** The current terminal's signature, or `null` when the machine no longer lists it. */
    private fun currentSignature(): ChatSignature? = currentTerminal()?.let { signatureOf(it) }

    /** Invalidates OpenCode's visible conversation and any page still in flight. */
    private fun clearOpenCodeWindow() {
        chatWindowGeneration++
        finishReveal()
        revealPrimed = false
        clearSessionNotice()
        clearAnsweringQuestions()
        cancelChatPages()
        chatIndexJob?.cancel()
        chatState.update { it.withoutWindow() }
    }

    /** Drops the open reader so the next read opens one for the current harness. In-flight results land nowhere. */
    private fun discardChatReader() {
        chatReader = null
        finishReveal()
        revealPrimed = false
        finishedFinalReadDone = false
        clearAnsweringQuestions()
        cancelChatPages()
        chatIndexJob?.cancel()
        chatState.update { it.copy(promptIndex = null, indexing = false) }
        chatReaderPid = null
        openCodeTitleSignal = null
        chatSignature = null
    }

    /** Clears per-card tap locks when switching sessions or readers so reused offsets never stay stuck. */
    private fun clearAnsweringQuestions() {
        interaction.update { own ->
            if (own.answeringQuestions.isEmpty()) own else own.copy(answeringQuestions = emptySet())
        }
    }

    /** Whether a chat adapter recognises the terminal as it is now (V7), using the last one seen while offline. */
    private fun chatSupportedNow(): Boolean = when (chatHarness ?: chatTarget.value.identity) {
        is ChatHarnessIdentity.Unsupported -> false
        else -> true
    }

    /** Starts, wakes or stops the chat loop from the current mode, visibility, lifecycle and support. */
    private fun refreshChatActivity() {
        if (!chatSupportedNow()) {
            if (chatActive) stopChatLoop()
            val identity = chatHarness ?: chatTarget.value.identity
            showUnsupportedChat((identity as? ChatHarnessIdentity.Unsupported)?.displayName)
            return
        }
        if (chatState.value.availability == ChatAvailability.Unsupported &&
            chatState.value.unsupportedReason != ChatUnsupportedReason.MissingPython
        ) {
            chatState.update {
                it.copy(availability = ChatAvailability.Loading, unsupportedReason = null, unsupportedHarness = null)
            }
        }
        val shouldRun = interaction.value.mode == AgentViewMode.Chat && screenVisible && lifecycleStarted
        if (!shouldRun) {
            if (chatActive) stopChatLoop()
            return
        }
        if (!chatActive) {
            chatActive = true
            chatGeneration++
            chatPollDelayMs = CHAT_POLL_MS
            updateChatForConnection()
            ensureChatLoop()
        } else {
            chatWake.trySend(Unit)
        }
    }

    /** Stops polling at once and makes every read already in flight land nowhere. */
    private fun stopChatLoop() {
        chatActive = false
        chatGeneration++
        // Leaving Chat (Terminal mode, another screen, the app in the background) shows the reply in full, and the next
        // read after returning is a first read again: what arrived meanwhile appears at once.
        finishReveal()
        revealPrimed = false
        stopIndexing()
        cancelChatPages()
        chatJob?.cancel()
        chatJob = null
    }

    /**
     * The reveal after a read: the newest reply types out only when the read is the live tail of a window this session
     * already showed, and the reader is at its tail. Anything else draws the text at once. A reveal in progress continues
     * from its cut, so a poll that brings the same or a longer reply never restarts it (paced-reveal.js `revealStart`).
     *
     * @param current the state on screen before the read.
     * @param items the window the read produced.
     * @param live whether the read was a live tail refresh of the same session.
     */
    private fun nextReveal(current: ChatUiState, items: List<ChatItem>, live: Boolean): ChatReveal? {
        if (!live || !revealPrimed || !chatReadingTail) return null
        val newest = newestReply(items) ?: return null
        val start = revealStart(newest, current.reveal, current.items) ?: return null
        // The first step is taken now, so the reply never shows an empty frame before the clock ticks.
        val shown = if (current.reveal?.itemId == newest.id) start else nextRevealLength(newest.text, start)
        return if (shown >= newest.text.length) null else ChatReveal(newest.id, newest.text, shown)
    }

    /** Runs the reveal clock while [ChatUiState.reveal] is set: one step every [REVEAL_STEP_MS]. */
    private fun ensureRevealClock() {
        if (chatState.value.reveal == null) {
            revealJob?.cancel()
            revealJob = null
            return
        }
        if (revealJob?.isActive == true) return
        revealJob = viewModelScope.launch {
            while (true) {
                delay(REVEAL_STEP_MS)
                var done = true
                chatState.update { state ->
                    val reveal = state.reveal ?: return@update state
                    val shown = nextRevealLength(reveal.full, reveal.shown)
                    done = shown >= reveal.full.length
                    state.copy(reveal = if (done) null else reveal.copy(shown = shown))
                }
                if (done) break
            }
        }
    }

    /** Shows the reply being revealed in full at once and stops the clock. */
    private fun finishReveal() {
        revealJob?.cancel()
        revealJob = null
        if (chatState.value.reveal != null) chatState.update { it.copy(reveal = null) }
    }

    /** Shows the machine's state while the loop is between reads, without discarding the conversation already loaded. */
    private fun updateChatForConnection() {
        if (chatState.value.availability == ChatAvailability.Unsupported) return
        val next = when (connectionNow()) {
            ConnectionState.Connecting -> ChatAvailability.Connecting
            is ConnectionState.Connected -> if (chatState.value.availability in setOf(
                    ChatAvailability.Connecting,
                    ChatAvailability.Offline,
                )
            ) {
                ChatAvailability.Loading
            } else {
                chatState.value.availability
            }
            else -> ChatAvailability.Offline
        }
        chatState.update { it.copy(availability = next) }
    }

    private fun ensureChatLoop() {
        if (chatJob?.isActive == true) {
            chatWake.trySend(Unit)
            return
        }
        chatJob = viewModelScope.launch {
            while (chatActive) {
                // Consume any coalesced wakes that queued before this read started; a wake that arrives while the read
                // is in flight (e.g. Working -> Done or a target change) stays queued so the next read runs at once.
                while (chatWake.tryReceive().isSuccess) {
                    // Coalesce.
                }
                // A page of a conversation the terminal already left would only delay this read.
                if (currentSignature() != chatSignature) cancelChatPages()
                val outcome = chatReads.withLock { pollAndPublish() }
                if (outcome == PollOutcome.Stale) {
                    if (!chatActive) return@launch
                    continue
                }
                if (outcome != PollOutcome.Discarded) {
                    val failed = outcome == PollOutcome.Failed
                    // A successful read resets the three-second cadence; an error doubles the wait up to thirty seconds (V3).
                    chatPollDelayMs = if (failed) backoffAfter(chatPollDelayMs) else CHAT_POLL_MS
                    withTimeoutOrNull(chatPollDelayMs) { chatWake.receive() }
                } else {
                    // The in-flight read was discarded (e.g. OpenCode title changed in flight): retry promptly instead
                    // of sleeping a full poll interval, and wake at once if a signal arrived meanwhile.
                    withTimeoutOrNull(CHAT_DISCARD_RETRY_MS) { chatWake.receive() }
                }
            }
        }
    }

    /** What became of one poll, which decides how long the loop waits. */
    private enum class PollOutcome {
        /** The state is current. */
        Published,

        /** The read failed; the state says so. */
        Failed,

        /** The conversation changed while the read was in flight, so nothing was published. */
        Discarded,

        /** Chat was left or its target changed: the loop decides again from the start. */
        Stale,
    }

    /** Polls once and publishes the result, all under [chatReads]. */
    private suspend fun pollAndPublish(): PollOutcome {
        val generation = chatGeneration
        var failed = false
        val next = try {
            pollChatOnce()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            if (chatTarget.value.openCodePlaceholder) null
            else chatState.value.copy(availability = ChatAvailability.ReadError)
        }
        if (generation != chatGeneration || !chatActive) return PollOutcome.Stale
        if (next == null) return PollOutcome.Discarded
        chatState.value = next
        revealPrimed = next.availability == ChatAvailability.Ready && !next.detached
        ensureRevealClock()
        if (next.availability == ChatAvailability.Ready) resumeIndexing(sessionChanged = false)
        return if (failed || next.availability in ERROR_AVAILABILITIES) PollOutcome.Failed else PollOutcome.Published
    }

    /**
     * One chat read. It never talks to the machine unless the machine is connected and the terminal is a live harness
     * this build can read. A changed target is reopened; a late result is discarded by the caller's generation check.
     */
    private suspend fun pollChatOnce(): ChatUiState? {
        val service = chat ?: return unsupportedChat(ChatUnsupportedReason.NoAdapter)
        val terminal = currentTerminal() ?: return chatState.value.copy(availability = ChatAvailability.Offline)
        val identity = service.identify(terminal)
        if (identity is ChatHarnessIdentity.Unsupported) {
            return unsupportedChat(ChatUnsupportedReason.NoAdapter, identity.displayName)
        }
        val liveTerminal = terminal.state == io.github.werlang.whistl.domain.TerminalState.Live
        if (liveTerminal) {
            finishedFinalReadDone = false
        } else if (finishedFinalReadDone) {
            return chatState.value.copy(availability = ChatAvailability.Finished)
        }
        when (connectionNow()) {
            ConnectionState.Connecting -> return chatState.value.copy(availability = ChatAvailability.Connecting)
            is ConnectionState.Connected -> Unit
            else -> return chatState.value.copy(availability = ChatAvailability.Offline)
        }
        if ((identity as? ChatHarnessIdentity.Supported)?.adapterId == "opencode" &&
            OpenCodeTranscriptCommand.isPlaceholderTitle(terminal.title)
        ) {
            if (!liveTerminal) {
                finishedFinalReadDone = true
                return chatState.value.copy(availability = ChatAvailability.Finished)
            }
            return chatState.value.copy(availability = ChatAvailability.WaitingMetadata)
        }
        val signature = signatureOf(terminal)
        if (signature != chatSignature) {
            val previous = chatSignature
            val harnessChanged = previous == null || previous.harnessId != signature.harnessId
            val processChanged = previous == null || signature.pid != chatReaderPid ||
                (signature.pid == null && (identity as? ChatHarnessIdentity.Supported)?.adapterId != "opencode")
            if (chatReader != null && (harnessChanged || (liveTerminal && processChanged))) {
                if (processChanged && (identity as? ChatHarnessIdentity.Supported)?.adapterId == "opencode") {
                    clearOpenCodeWindow()
                }
                val previousSignal = openCodeTitleSignal
                discardChatReader()
                if (!harnessChanged) openCodeTitleSignal = previousSignal
            }
            chatSignature = signature
        }
        var reader = chatReader
        if (reader == null) {
            reader = service.open(machineId, terminal) ?: return unsupportedChat(ChatUnsupportedReason.NoAdapter)
            chatReader = reader
            chatReaderPid = terminal.foreground?.pid
        }
        if ((identity as? ChatHarnessIdentity.Supported)?.adapterId == "opencode") {
            val signal = OpenCodeTranscriptCommand.titleSignal(terminal.title)
            if (signal != null && openCodeTitleSignal != null && signal != openCodeTitleSignal) {
                clearOpenCodeWindow()
            }
            if (signal != null) openCodeTitleSignal = signal
        }
        val window = readWindow(reader, CHAT_READ_TIMEOUT_MS, target = terminal) { it.refresh() }
        val read = window?.read ?: ChatRead(status = ChatReadStatus.ReadError, hasEarlier = chatState.value.hasEarlier)
        if (reader !== chatReader || !chatActive) return null
        val after = currentTerminal()
        if (after == null || signatureOf(after) != signature) return null
        if (read.reason == ChatReadReason.MissingPython) {
            return unsupportedChat(ChatUnsupportedReason.MissingPython)
        }
        if (!liveTerminal) {
            finishedFinalReadDone = true
            val current = chatState.value
            return current.copy(
                availability = ChatAvailability.Finished,
                unsupportedReason = null,
                unsupportedHarness = null,
                items = window?.blocks?.items ?: current.items,
                blocks = if (window == null) current.blocks else window.blocks,
                hasEarlier = read.hasEarlier,
                detached = if (window == null) current.detached else read.detached,
                reveal = null,
            )
        }
        if (read.sessionChanged) {
            clearAnsweringQuestions()
            showSessionNotice()
            resumeIndexing(sessionChanged = true)
        }
        val current = chatState.value
        val items = window?.blocks?.items ?: current.items
        val live = read.status == ChatReadStatus.Ready && !read.detached && !read.sessionChanged
        return current.copy(
            availability = availabilityOf(read),
            unsupportedReason = null,
            unsupportedHarness = null,
            items = items,
            blocks = if (window == null) current.blocks else window.blocks,
            hasEarlier = read.hasEarlier,
            detached = if (window == null) current.detached else read.detached,
            reveal = nextReveal(current, items, live),
        )
    }

    /** One read with the window it produced, grouped for the screen. */
    private class ChatWindow(val read: ChatRead, val blocks: ChatBlocks)

    /**
     * Runs one read of the window on [chatWork], from the reader's own work to the grouping of its items, so the main
     * thread only publishes. An unchanged window keeps the lists already on screen, which spares the screen a comparison
     * of the whole conversation at every poll.
     *
     * @param target the terminal as listed now, for a read that follows it.
     * @param leavesTail whether a window over its caps drops its newest entries wherever the user reads.
     * @return the read, or `null` when it timed out.
     */
    private suspend fun readWindow(
        reader: ChatTranscriptReader,
        timeoutMs: Long,
        target: io.github.werlang.whistl.domain.Terminal? = null,
        leavesTail: Boolean = false,
        read: suspend (ChatTranscriptReader) -> ChatRead,
    ): ChatWindow? {
        val atTail = chatReadingTail && !leavesTail
        val shown = chatState.value.blocks
        return withTimeoutOrNull(timeoutMs) {
            withContext(chatWork) {
                if (target != null) reader.updateTarget(target)
                reader.updateReading(atTail)
                val result = read(reader)
                val items = withTurnChanges(result.items)
                ChatWindow(result, if (shown != null && shown.items == items) shown else chatBlocks(items))
            }
        }
    }

    /** Shows the "the conversation started over" notice until the next interaction or [SESSION_NOTICE_MS] (V6). */
    private fun showSessionNotice() {
        sessionNoticeJob?.cancel()
        chatState.update { it.copy(sessionNotice = true) }
        sessionNoticeJob = viewModelScope.launch {
            delay(SESSION_NOTICE_MS)
            chatState.update { it.copy(sessionNotice = false) }
        }
    }

    /** Hides the session-changed notice at once, because the user just did something. */
    private fun clearSessionNotice() {
        sessionNoticeJob?.cancel()
        sessionNoticeJob = null
        chatState.update { it.copy(sessionNotice = false) }
    }

    /**
     * Shows the unsupported reason without opening a reader or starting a poll.
     *
     * @param reason why the surface is unsupported.
     * @param harness the canonical or defensive harness name, when the reason is a missing adapter.
     */
    private fun unsupportedChat(
        reason: ChatUnsupportedReason,
        harness: String? = null,
    ): ChatUiState = chatState.value.withoutWindow().copy(
        availability = ChatAvailability.Unsupported,
        unsupportedReason = reason,
        unsupportedHarness = harness,
        sessionNotice = false,
        reveal = null,
    )

    /** Updates the unsupported surface only when its identity actually changed, so a poll loop's state stays quiet. */
    private fun showUnsupportedChat(harness: String?) {
        val current = chatState.value
        if (current.availability == ChatAvailability.Unsupported &&
            current.unsupportedReason == ChatUnsupportedReason.NoAdapter &&
            current.unsupportedHarness == harness
        ) {
            return
        }
        chatState.value = unsupportedChat(ChatUnsupportedReason.NoAdapter, harness)
    }

    private fun availabilityOf(read: ChatRead): ChatAvailability = when (read.status) {
        ChatReadStatus.Ready -> ChatAvailability.Ready
        ChatReadStatus.WaitingMetadata -> ChatAvailability.WaitingMetadata
        ChatReadStatus.WaitingTranscript -> ChatAvailability.WaitingTranscript
        ChatReadStatus.WaitingDatabase -> ChatAvailability.WaitingDatabase
        ChatReadStatus.ReadError -> when (read.reason) {
            ChatReadReason.NoBase64 -> ChatAvailability.NoBase64
            ChatReadReason.MissingPython -> ChatAvailability.Unsupported
            else -> ChatAvailability.ReadError
        }
    }

    /** The wait after an error: 6 s, 12 s, 24 s, then every 30 s until a read succeeds or Retry is tapped (V3). */
    private fun backoffAfter(current: Long): Long = when {
        current < 6_000L -> 6_000L
        current < 12_000L -> 12_000L
        current < 24_000L -> 24_000L
        else -> RETRY_MAX_MS
    }

    private fun build(
        output: TerminalScreen,
        sighting: Sighting,
        machineName: String,
        machineUser: String,
        fontSize: FontSize,
        keyBar: List<ShortcutKey>,
        own: Interaction,
        pinned: Boolean,
        machineState: ConnectionState,
        chatWindow: ChatUiState,
    ): AgentUiState {
        // No connection (offline, or still connecting): the agent is shown as last seen, so its status and space stay (phase 7 r7).
        val offline = output.reach == TerminalReach.Offline && !own.unavailable
        val current = if (offline) sighting.now ?: sighting.lastSeen else sighting.now
        val terminal = current?.agent?.terminal
        val live = terminal?.state == TerminalState.Live
        // The label says offline unless the core reported the program finished: a missing or unlisted agent is never "finished".
        val reportedFinished = terminal?.state == TerminalState.Finished
        val derived = when {
            own.unavailable -> AgentNotice.Gone
            output.reach == TerminalReach.Offline -> AgentNotice.Offline
            output.reach == TerminalReach.Gone || terminal == null -> AgentNotice.Gone
            !live -> AgentNotice.Finished
            else -> null
        }
        val notice = derived ?: own.refusal
        val canType = derived == null && output.reach == TerminalReach.Connected
        val status = terminal?.status
        val input = own.input
        val catalog = own.modelCatalog ?: ModelSwitcher.catalogFor(current?.agent?.terminal)
        val blockedSwitch = status == AgentStatus.Blocked && live
        return AgentUiState(
            name = current?.displayName ?: address,
            address = address,
            machineId = machineId,
            machineName = machineName,
            user = machineUser,
            spaceName = current?.space?.name,
            statusLabel = if (offline && !reportedFinished) {
                AgentStatusLabel.Offline
            } else {
                statusLabel(status, live, terminal != null)
            },
            status = status,
            live = live,
            frame = output.frame,
            reach = output.reach,
            canReconnect = !own.unavailable && machineState.canReconnect(),
            input = input,
            ctrlArmed = own.ctrlArmed,
            keyBar = keyBar,
            lastKey = own.lastKey,
            notice = notice,
            canType = canType,
            canSend = canType && input.text.isNotBlank(),
            blockedAgent = status == AgentStatus.Blocked && live,
            menuOpen = own.menuOpen,
            confirmingClose = own.confirmingClose,
            closed = own.closed,
            pinned = pinned,
            fontSize = fontSize,
            renaming = own.renaming,
            renameDraft = own.renameDraft,
            limits = own.limits,
            limitsLoading = own.limitsLoading,
            mode = own.mode,
            chat = chatWindow.copy(answeringQuestionIds = own.answeringQuestions),
            chatEnabled = terminal != null && chat?.identify(terminal) is ChatHarnessIdentity.Supported,
            model = AgentModelUiState(
                catalog = catalog,
                catalogState = own.modelCatalogState,
                detected = own.detectedModel,
                chosen = own.chosenModel,
                phase = own.modelPhase,
                canSwitch = catalog != null && derived == null && output.reach == TerminalReach.Connected &&
                    live && !blockedSwitch,
                pickerOpen = own.modelPickerOpen,
                listOpen = own.modelListOpen,
                stagedModel = own.stagedModel,
                effortSliderValue = own.effortSliderValue,
                effortDragging = own.effortDragging,
                search = own.modelSearch,
                customOpen = own.modelCustomOpen,
                customId = own.modelCustomId,
                effort = own.modelEffort,
                flash = own.modelFlash,
            ),
        )
    }

    private fun statusLabel(status: AgentStatus?, live: Boolean, present: Boolean): AgentStatusLabel = when {
        !present || !live -> AgentStatusLabel.Finished
        status == AgentStatus.Working -> AgentStatusLabel.Working
        status == AgentStatus.Blocked -> AgentStatusLabel.NeedsYou
        status == AgentStatus.Done -> AgentStatusLabel.Done
        status == AgentStatus.Idle -> AgentStatusLabel.Idle
        status == AgentStatus.Error -> AgentStatusLabel.Error
        else -> AgentStatusLabel.Plain
    }

    private fun placeholder(): AgentUiState = AgentUiState(
        name = address,
        address = address,
        machineId = machineId,
        machineName = "",
        user = "",
        spaceName = null,
        statusLabel = AgentStatusLabel.Offline,
        status = null,
        live = false,
        frame = TerminalFrame.empty(DEFAULT_COLS, DEFAULT_ROWS),
        reach = TerminalReach.Offline,
        canReconnect = false,
        input = TextFieldValue(""),
        ctrlArmed = false,
        keyBar = emptyList(),
        lastKey = null,
        notice = AgentNotice.Offline,
        canType = false,
        canSend = false,
        blockedAgent = false,
        menuOpen = false,
        confirmingClose = false,
        closed = false,
        pinned = false,
        fontSize = FontSize.Medium,
    )

    private companion object {
        /** Chat is polled immediately and then about every three seconds while it is the selected surface. */
        const val CHAT_POLL_MS: Long = 3_000L

        /** Short retry delay after an in-flight read is discarded by a signature change. */
        const val CHAT_DISCARD_RETRY_MS: Long = 250L

        /** The longest wait between automatic reads after failures: the loop never gives up. */
        const val RETRY_MAX_MS: Long = 30_000L

        /** How long the "new session" notice stays unless the user interacts first. */
        const val SESSION_NOTICE_MS: Long = 10_000L

        /** How long a model status-bar flash stays, matching the screen's short notices. */
        const val MODEL_FLASH_MS: Long = 2_000L

        /** Delay between Claude's `/model` and `/effort` when applying both together (matching `main.js:5801`). */
        const val CLAUDE_EFFORT_FOLLOWUP_DELAY_MS: Long = 350L

        /** One transcript read is bounded; a slow machine never holds the loop forever. */
        const val CHAT_READ_TIMEOUT_MS: Long = 8_000L

        /** One page, one jump or one block of the prompt index: up to four reads, or a scan of tens of megabytes. */
        const val CHAT_PAGE_TIMEOUT_MS: Long = 20_000L

        /** The availability values that make the loop back off. A machine without base64 cannot be fixed by polling. */
        val ERROR_AVAILABILITIES: Set<ChatAvailability> = setOf(
            ChatAvailability.ReadError,
            ChatAvailability.NoBase64,
        )
    }
}

/** The size a screen starts at, before its pane has been measured. */
private const val DEFAULT_COLS: Int = 80
private const val DEFAULT_ROWS: Int = 24

/** The notice a refused action shows. Done has none. */
private fun TerminalAction.notice(): AgentNotice? = when (this) {
    TerminalAction.Done -> null
    TerminalAction.Offline -> AgentNotice.Offline
    TerminalAction.Gone -> AgentNotice.Gone
    TerminalAction.Blocked -> AgentNotice.Blocked
    TerminalAction.Refused -> AgentNotice.Refused
}

/** The state-machine failure a refused model command reports. */
private fun TerminalAction.modelFailure(): ModelSwitchFailure = when (this) {
    TerminalAction.Done -> ModelSwitchFailure.Refused
    TerminalAction.Offline -> ModelSwitchFailure.Offline
    TerminalAction.Gone -> ModelSwitchFailure.Gone
    TerminalAction.Blocked -> ModelSwitchFailure.Blocked
    TerminalAction.Refused -> ModelSwitchFailure.Refused
}

/**
 * The field with [text] inserted at the cursor, which moves after it. A selection is replaced.
 *
 * @param text the text to insert.
 * @return the new field value.
 */
internal fun TextFieldValue.insertAtCursor(text: String): TextFieldValue {
    val start = selection.min.coerceIn(0, this.text.length)
    val end = selection.max.coerceIn(start, this.text.length)
    val inserted = this.text.substring(0, start) + text + this.text.substring(end)
    return copy(text = inserted, selection = TextRange(start + text.length))
}
