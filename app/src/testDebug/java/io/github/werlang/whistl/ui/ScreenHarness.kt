package io.github.werlang.whistl.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalCursorBlinkEnabled
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.werlang.whistl.AppContainer
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.ErrorKind
import io.github.werlang.whistl.demo.FakeCore
import io.github.werlang.whistl.demo.DemoConversation
import io.github.werlang.whistl.demo.demoConversation
import io.github.werlang.whistl.demo.demoEarlier
import io.github.werlang.whistl.demo.DEMO_SESSION_PROMPTS
import io.github.werlang.whistl.demo.DEMO_TOOL_RUN_ID
import io.github.werlang.whistl.demo.demoLongSession
import io.github.werlang.whistl.demo.demoToolRuns
import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatReadStatus
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.HelloResult
import io.github.werlang.whistl.domain.Machine
import io.github.werlang.whistl.ui.machines.ADD_AUTH_PASSWORD_TAG
import io.github.werlang.whistl.ui.machines.ADD_CONNECT_TAG
import io.github.werlang.whistl.ui.machines.ADD_HOST_TAG
import io.github.werlang.whistl.ui.machines.ADD_MACHINE_SHEET_TAG
import io.github.werlang.whistl.ui.machines.ADD_NAME_TAG
import io.github.werlang.whistl.ui.machines.ADD_PASSWORD_TAG
import io.github.werlang.whistl.ui.machines.ADD_REMOVE_TAG
import io.github.werlang.whistl.ui.machines.ADD_TRUST_TAG
import io.github.werlang.whistl.ui.machines.ADD_RETRY_TAG
import io.github.werlang.whistl.ui.machines.ADD_USER_TAG
import io.github.werlang.whistl.ui.machines.MACHINE_MENU_SHEET_TAG
import io.github.werlang.whistl.ui.machines.MENU_EDIT_TAG
import io.github.werlang.whistl.ui.machines.MENU_REMOVE_TAG
import io.github.werlang.whistl.ui.machines.REMOVE_MACHINE_SHEET_TAG
import io.github.werlang.whistl.ui.settings.ADD_KEY_SHEET_TAG
import io.github.werlang.whistl.ui.agents.AGENT_ACTIONS_SHEET_TAG
import io.github.werlang.whistl.ui.machines.HOST_KEY_SHEET_TAG
import io.github.werlang.whistl.ui.settings.LICENSES_SHEET_TAG
import io.github.werlang.whistl.ui.space.NEW_AGENT_TAG
import io.github.werlang.whistl.ui.space.PICKER_SHEET_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODE_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_GROUP_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_LIST_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_SHEET_TAG
import io.github.werlang.whistl.ui.agent.AGENT_CHAT_OUTLINE_TAG
import io.github.werlang.whistl.ui.spaces.CLOSE_SPACE_SHEET_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_CLOSE_TAG
import io.github.werlang.whistl.ui.spaces.MENU_SPACE_RENAME_TAG
import io.github.werlang.whistl.ui.spaces.NEW_SPACE_FOLDER_TAG
import io.github.werlang.whistl.ui.spaces.NEW_SPACE_SHEET_TAG
import io.github.werlang.whistl.ui.spaces.RENAME_SPACE_SHEET_TAG
import io.github.werlang.whistl.ui.spaces.SPACE_MENU_SHEET_TAG
import io.github.werlang.whistl.ui.spaces.SPACES_SORT_BUTTON_TAG
import io.github.werlang.whistl.ui.spaces.SPACES_SORT_MENU_TAG
import io.github.werlang.whistl.ui.theme.WhistlTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream

/** The device the screenshots are taken on: 411 × 891 dp at xxhdpi (3 px per dp). */
const val SHOT_DENSITY: Float = 3f

/** The screens the screenshot suite and the guards render (phase 4 r2 and phase 4b r1, SPEC §8). */
enum class ShotScreen(val slug: String) {
    /** The shell on the Agents list, filter All. */
    AgentsAll("agents-all"),

    /** The Agents list filtered to the agents that need the user. */
    AgentsNeedsYou("agents-needs-you"),

    /** The Agent terminal of a working agent. */
    AgentWorking("agent-working"),

    /** The Agent terminal of a blocked agent. */
    AgentBlocked("agent-blocked"),

    /** The Agent terminal with colour: the first paint of a shell, its palette and a 24-bit gradient (phase 8 r3). */
    AgentColour("agent-colour"),

    /** The Agent terminal on the alternate screen, with an htop-like screen (phase 8 r3). */
    AgentAltScreen("agent-altscreen"),

    /** The Settings screen. */
    Settings("settings"),

    /** The Add key sheet, open over Settings. */
    AddKeySheet("add-key-sheet"),

    /** The Machines list with the demo's four machines, one in each state. */
    Machines("machines"),

    /** The Machines list with no machines: the empty state. */
    MachinesEmpty("machines-empty"),

    /** The Machines list with one machine whose name and address are long. */
    MachinesLong("machines-long"),

    /** The Add machine sheet in key mode, with a host and a user typed, showing this device's public key. */
    AddMachineKey("add-machine-key"),

    /** The Add machine sheet in password mode. */
    AddMachinePassword("add-machine-password"),

    /** The Add machine sheet asking to trust a host key nobody has confirmed. */
    HostKeyUnknown("host-key-unknown"),

    /** The Add machine sheet refusing a host key that changed. */
    HostKeyChanged("host-key-changed"),

    /** A machine's card menu. */
    MachineMenu("machine-menu"),

    /** The Edit machine sheet of the demo's first machine, prefilled from it (phase 7 P2). */
    EditMachine("edit-machine"),

    /** The confirmation before a machine is removed. */
    RemoveMachineConfirm("remove-machine-confirm"),

    /** The Spaces list with the demo's spaces: pinned, a waiting badge, an offline group, an unresolved folder. */
    Spaces("spaces"),

    /** The alphabetical sort menu with the pinned-first checkbox on. */
    SpacesSortMenu("spaces-sort-menu"),

    /** The Spaces list with no space on any machine: the empty state. */
    SpacesEmpty("spaces-empty"),

    /** The Spaces list with a long space name and a long folder, at 1.3× font scale. */
    SpacesLong("spaces-long"),

    /** The New space sheet, with a folder typed. */
    NewSpace("new-space"),

    /** The Spaces list with no machine at all: New space is off and the notice says why. */
    SpacesNoMachine("spaces-no-machine"),

    /** A space's row menu. */
    SpaceMenu("space-menu"),

    /** The rename sheet for a space. */
    RenameSpace("rename-space"),

    /** The close confirmation for a space with live agents. */
    CloseSpaceConfirm("close-space-confirm"),

    /** The Space detail of a connected space with a blocked agent. */
    SpaceDetail("space-detail"),

    /** The Space detail of a space on an offline machine: New agent is off. */
    SpaceDetailOffline("space-detail-offline"),

    /** The New agent picker, open over the Space detail. */
    NewAgentPicker("new-agent-picker"),

    /** The Agent screen's action sheet, the same one the Agents list opens, over a working agent. */
    AgentMenu("agent-menu"),

    /** The Agents list's action sheet, with Check limits among the actions (0.7.5). */
    AgentActions("agent-actions"),

    /** The open-source licences sheet, open over Settings. */
    LicencesSheet("licences-sheet"),

    /** A machine's host key nobody has confirmed, shown as the card's sheet on the Machines list. */
    MachineHostKeySheet("host-key-card-unknown"),

    /** The Agents list filtered to the agents that are working. */
    AgentsWorking("agents-working"),

    /** The Agents list filtered to the idle agents. */
    AgentsIdle("agents-idle"),

    /** The Agents list with no agent on any machine: the empty state. */
    AgentsEmpty("agents-empty"),

    /** The Agent screen of a finished terminal: read-only, with the finished notice. */
    AgentFinished("agent-finished"),

    /** The Agent screen of an agent on an offline machine: the offline notice. */
    AgentOffline("agent-offline"),

    /** The Add machine sheet while the connection is being made. */
    AddMachineConnecting("add-machine-connecting"),

    /** The Add machine sheet after the login was refused. */
    AddMachineRefused("add-machine-refused"),

    /** The Add machine sheet when the login works but herdr-core is not installed for it. */
    AddMachineCoreMissing("add-machine-core-missing"),

    /** The Add machine sheet when nothing listens on the SSH port. */
    AddMachineConnectionRefused("add-machine-connection-refused"),

    /** The Machines list with one machine in each problem state: core missing, connection refused, login refused, offline. */
    MachinesIssues("machines-issues"),

    /** The Edit machine sheet of a machine saved with a password: the saved-password hint shows. */
    EditMachinePassword("edit-machine-password"),

    /** The Space detail of a space with no agents. */
    SpaceDetailEmpty("space-detail-empty"),

    /** The Space detail of a space that is no longer on its machine. */
    SpaceDetailMissing("space-detail-missing"),

    /** The Spaces list with a space whose home folder could not be read: its unresolved-home text. */
    SpacesUnresolvedHome("spaces-unresolved-home"),

    /** The Agent screen's chat surface with a prompt, thinking, a reply, a tool result and a notice. */
    AgentChat("agent-chat"),

    /** The chat surface on a terminal with no chat adapter: entering it is allowed and the surface says why. */
    AgentChatUnsupported("agent-chat-unsupported"),

    /** The chat surface on a known harness with no adapter: the reason names it. */
    AgentChatUnsupportedHarness("agent-chat-unsupported-harness"),

    /** The chat surface while the harness session exists but its transcript file does not. */
    AgentChatWaiting("agent-chat-waiting"),

    /** The chat surface after a failed transcript read, with Retry. */
    AgentChatError("agent-chat-error"),

    /** The top of the chat after its earlier page loaded by itself: no row or button stands before the first message. */
    AgentChatEarlier("agent-chat-earlier"),

    /** The chat surface with an earlier page in flight: the notice floats over the list. */
    AgentChatLoading("agent-chat-loading"),

    /** The chat surface with a finished run of tools, one of them failed, and a run still going, both closed. */
    AgentChatTools("agent-chat-tools"),

    /** The same conversation with the finished run open. */
    AgentChatToolsOpen("agent-chat-tools-open"),

    /** The list of every prompt, four of them older than the loaded window, with the one being read marked. */
    AgentChatIndex("agent-chat-index"),

    /** The chat surface with a thought expanded. */
    AgentChatThought("agent-chat-thought"),

    /** The chat surface rendering full Markdown: heading, GFM table, task list, blockquote, rule, code and strikethrough. */
    AgentChatMarkdown("agent-chat-markdown"),

    /** The chat surface with a long last prompt cropped in the fixed strip above the list. */
    AgentChatLong("agent-chat-long"),

    /** The chat surface scrolled up to an earlier turn, showing the scroll-following pin and the to-bottom FAB. */
    AgentChatScrolled("agent-chat-scrolled"),
}

/**
 * One rendering of a screen: the theme and the font scale.
 *
 * @property dark whether the dark theme is on.
 * @property fontScale the font scale (1.3 for the large-text variant).
 */
data class ShotVariant(val dark: Boolean, val fontScale: Float = 1f) {
    /** The theme part of the file name: `dark` or `light`. */
    val theme: String get() = if (dark) "dark" else "light"

    /** Whether this is the 1.3× font-scale variant. */
    val largeFont: Boolean get() = fontScale != 1f
}

/**
 * The app as a screenshot shows it: the container, the theme, and the device density with the variant's font scale. Press
 * ripples are off (`LocalRippleConfiguration` is null) so no ripple tail is captured, and the text cursor is steady; the
 * app's own code is unchanged.
 *
 * @param container the app's object graph, over the debug demo data.
 * @param route the route to show first.
 * @param dark whether the dark theme is on.
 * @param fontScale the font scale.
 */
@Composable
fun ShotContent(container: AppContainer, route: String, dark: Boolean, fontScale: Float) {
    CompositionLocalProvider(
        LocalAppContainer provides container,
        LocalDensity provides Density(density = SHOT_DENSITY, fontScale = fontScale),
    ) {
        WhistlTheme(darkTheme = dark) {
            // Screenshots carry no press ripples: a ripple's exit tail is a timing-dependent 1/255 tint, so a frame
            // would differ from run to run. The app itself keeps its ripples; this is for the captured frames only.
            // The text cursor does not blink either: waiting for a scene advances the clock by an amount that varies.
            CompositionLocalProvider(LocalRippleConfiguration provides null, LocalCursorBlinkEnabled provides false) {
                WhistlApp(startRoute = route, showSplash = false)
            }
        }
    }
}

/**
 * The route each screen starts from, on the demo data: the demo's `mac` holds the agents named here.
 *
 * @return the route.
 */
fun ShotScreen.route(): String = when (this) {
    ShotScreen.AgentsAll, ShotScreen.AgentsNeedsYou -> Routes.AGENTS
    ShotScreen.AgentWorking -> Routes.agent("mac", "t-working")
    ShotScreen.AgentBlocked -> Routes.agent("mac", "t-blocked")
    ShotScreen.AgentColour -> Routes.agent("mac", "t-colour")
    ShotScreen.AgentAltScreen -> Routes.agent("mac", "t-htop")
    ShotScreen.Settings, ShotScreen.AddKeySheet -> Routes.SETTINGS
    ShotScreen.Machines, ShotScreen.MachinesEmpty, ShotScreen.MachinesLong, ShotScreen.AddMachineKey,
    ShotScreen.AddMachinePassword, ShotScreen.HostKeyUnknown, ShotScreen.HostKeyChanged, ShotScreen.MachineMenu,
    ShotScreen.RemoveMachineConfirm, ShotScreen.EditMachine,
    -> Routes.MACHINES
    ShotScreen.SpaceDetail, ShotScreen.NewAgentPicker -> Routes.space("mac", "sp_web")
    ShotScreen.SpaceDetailOffline -> Routes.space("lab", "sp_lab")
    ShotScreen.AgentMenu -> Routes.agent("mac", "t-working")
    ShotScreen.LicencesSheet -> Routes.SETTINGS
    ShotScreen.MachineHostKeySheet -> Routes.MACHINES
    ShotScreen.AgentsWorking, ShotScreen.AgentsIdle, ShotScreen.AgentsEmpty, ShotScreen.AgentActions -> Routes.AGENTS
    ShotScreen.AgentFinished -> Routes.agent("mac", "t-finished")
    ShotScreen.AgentOffline -> Routes.agent("lab", "t-lab")
    ShotScreen.AddMachineConnecting, ShotScreen.AddMachineRefused, ShotScreen.AddMachineCoreMissing,
    ShotScreen.AddMachineConnectionRefused, ShotScreen.MachinesIssues, ShotScreen.EditMachinePassword,
    -> Routes.MACHINES
    ShotScreen.SpaceDetailEmpty -> Routes.space("mac", "sp_empty")
    ShotScreen.SpaceDetailMissing -> Routes.space("mac", "sp_missing")
    ShotScreen.SpacesUnresolvedHome, ShotScreen.SpacesSortMenu -> Routes.SPACES
    ShotScreen.Spaces, ShotScreen.SpacesEmpty, ShotScreen.SpacesLong, ShotScreen.SpacesNoMachine, ShotScreen.NewSpace,
    ShotScreen.SpaceMenu, ShotScreen.RenameSpace, ShotScreen.CloseSpaceConfirm,
    -> Routes.SPACES
    ShotScreen.AgentChat, ShotScreen.AgentChatWaiting, ShotScreen.AgentChatError, ShotScreen.AgentChatEarlier,
    ShotScreen.AgentChatThought, ShotScreen.AgentChatMarkdown, ShotScreen.AgentChatLong, ShotScreen.AgentChatScrolled,
    ShotScreen.AgentChatLoading, ShotScreen.AgentChatTools, ShotScreen.AgentChatToolsOpen, ShotScreen.AgentChatIndex,
    -> Routes.agent("mac", "t-working")
    ShotScreen.AgentChatUnsupported -> Routes.agent("mac", "t-plain")
    ShotScreen.AgentChatUnsupportedHarness -> Routes.agent("mac", "t-gemini")
}

/**
 * The test tag of the sheet or popup a screen shows over its list. Its node belongs to a separate window.
 *
 * @return the tag, or `null`.
 */
fun ShotScreen.sheetTag(): String? = when (this) {
    ShotScreen.AddKeySheet -> ADD_KEY_SHEET_TAG
    ShotScreen.AddMachineKey, ShotScreen.AddMachinePassword, ShotScreen.HostKeyUnknown, ShotScreen.HostKeyChanged,
    ShotScreen.EditMachine, ShotScreen.AddMachineConnecting, ShotScreen.AddMachineRefused,
    ShotScreen.AddMachineCoreMissing, ShotScreen.AddMachineConnectionRefused, ShotScreen.EditMachinePassword,
    -> ADD_MACHINE_SHEET_TAG

    ShotScreen.MachineMenu -> MACHINE_MENU_SHEET_TAG
    ShotScreen.RemoveMachineConfirm -> REMOVE_MACHINE_SHEET_TAG
    ShotScreen.NewSpace -> NEW_SPACE_SHEET_TAG
    ShotScreen.SpaceMenu -> SPACE_MENU_SHEET_TAG
    ShotScreen.SpacesSortMenu -> SPACES_SORT_MENU_TAG
    ShotScreen.RenameSpace -> RENAME_SPACE_SHEET_TAG
    ShotScreen.CloseSpaceConfirm -> CLOSE_SPACE_SHEET_TAG
    ShotScreen.NewAgentPicker -> PICKER_SHEET_TAG
    ShotScreen.AgentMenu, ShotScreen.AgentActions -> AGENT_ACTIONS_SHEET_TAG
    ShotScreen.LicencesSheet -> LICENSES_SHEET_TAG
    ShotScreen.AgentChatIndex -> AGENT_CHAT_OUTLINE_SHEET_TAG
    ShotScreen.MachineHostKeySheet -> HOST_KEY_SHEET_TAG
    else -> null
}

/**
 * The text a screen must show, read from the resources of the locale under test, or from the demo data for a screen named after
 * one of its items.
 *
 * @return the text.
 */
fun ShotScreen.expectedText(): String {
    val app = RuntimeEnvironment.getApplication()
    return when (this) {
        ShotScreen.AgentsAll, ShotScreen.AgentsNeedsYou -> app.getString(R.string.agents_title)
        ShotScreen.AgentWorking -> "Claude Code"
        ShotScreen.AgentColour -> "shell"
        ShotScreen.AgentAltScreen -> "htop"
        ShotScreen.AgentBlocked -> "codex"
        ShotScreen.Settings -> app.getString(R.string.settings_title)
        ShotScreen.AddKeySheet -> app.getString(R.string.settings_add_key)
        ShotScreen.Machines, ShotScreen.MachinesEmpty, ShotScreen.MachinesLong -> app.getString(R.string.machines_title)
        ShotScreen.EditMachine -> app.getString(R.string.edit_machine_title)
        ShotScreen.AddMachineKey, ShotScreen.AddMachinePassword ->
            app.getString(R.string.add_machine_title)
        // The host-key stages title the sheet after the machine, in place of "Add machine".
        ShotScreen.HostKeyUnknown -> app.getString(R.string.add_host_key_title, "build")
        ShotScreen.HostKeyChanged -> app.getString(R.string.add_host_key_changed_title, "build")

        ShotScreen.MachineMenu -> "mac"
        ShotScreen.AgentActions -> "claude"
        ShotScreen.RemoveMachineConfirm -> app.getString(R.string.machine_confirm_remove_title, "mac")
        ShotScreen.Spaces, ShotScreen.SpacesEmpty, ShotScreen.SpacesLong -> app.getString(R.string.destination_spaces)
        ShotScreen.NewSpace -> app.getString(R.string.space_new_title)
        // With no machine, the list itself carries the reason New space is off.
        ShotScreen.SpacesNoMachine -> app.getString(R.string.spaces_new_requires_connected_machine)
        ShotScreen.SpacesSortMenu -> app.getString(R.string.spaces_sort_pinned_first)
        ShotScreen.SpaceMenu -> "api"
        ShotScreen.RenameSpace -> app.getString(R.string.space_rename_title)
        ShotScreen.CloseSpaceConfirm -> app.getString(R.string.space_close_title, "api")
        ShotScreen.SpaceDetail -> "web"
        ShotScreen.SpaceDetailOffline -> "lab"
        ShotScreen.NewAgentPicker -> app.getString(R.string.new_agent)
        ShotScreen.AgentMenu -> app.getString(R.string.agents_action_interrupt)
        ShotScreen.LicencesSheet -> app.getString(R.string.licenses_title)
        ShotScreen.MachineHostKeySheet -> app.getString(R.string.add_host_key_title, "build")
        ShotScreen.AgentsWorking, ShotScreen.AgentsIdle, ShotScreen.AgentsEmpty -> app.getString(R.string.agents_title)
        ShotScreen.AgentFinished -> app.getString(R.string.agent_notice_finished)
        ShotScreen.AgentOffline -> app.getString(R.string.agent_notice_offline)
        ShotScreen.AddMachineConnecting, ShotScreen.AddMachineRefused, ShotScreen.AddMachineCoreMissing,
        ShotScreen.AddMachineConnectionRefused,
        -> app.getString(R.string.add_machine_title)

        ShotScreen.MachinesIssues -> app.getString(R.string.machines_title)
        ShotScreen.EditMachinePassword -> app.getString(R.string.edit_machine_title)
        ShotScreen.SpaceDetailEmpty -> app.getString(R.string.space_detail_empty_title)
        ShotScreen.SpaceDetailMissing -> app.getString(R.string.space_detail_missing)
        ShotScreen.SpacesUnresolvedHome -> app.getString(R.string.destination_spaces)
        ShotScreen.AgentChat -> "The fix is to accept"
        ShotScreen.AgentChatUnsupported -> app.getString(R.string.agent_chat_unsupported)
        ShotScreen.AgentChatUnsupportedHarness ->
            app.getString(R.string.agent_chat_unsupported_harness, "Gemini CLI")
        ShotScreen.AgentChatWaiting -> app.getString(R.string.agent_chat_waiting_transcript)
        ShotScreen.AgentChatError -> app.getString(R.string.agent_chat_read_error)
        ShotScreen.AgentChatEarlier -> "Start by reading the parser module."
        ShotScreen.AgentChatLoading -> app.getString(R.string.agent_chat_loading_earlier)
        ShotScreen.AgentChatTools -> "cargo test --workspace"
        ShotScreen.AgentChatToolsOpen -> "tests/lexer.rs"
        ShotScreen.AgentChatIndex -> app.getString(R.string.agent_chat_outline_row, 1, DEMO_SESSION_PROMPTS.first())
        ShotScreen.AgentChatThought -> "The failure is in the empty-input branch"
        ShotScreen.AgentChatMarkdown -> "Rollout summary"
        ShotScreen.AgentChatLong -> LONG_CHAT_PROMPT
        ShotScreen.AgentChatScrolled -> "Earlier request pinned while scrolled up"
    }
}

/**
 * Puts the demo into the state a screen needs, before its first frame: the machines it lists.
 *
 * @param core the demo's data.
 * @param container the container the app is built from.
 */
private fun ShotScreen.seed(core: FakeCore, container: AppContainer) {
    when (this) {
        ShotScreen.MachinesEmpty -> clearMachines(container)
        ShotScreen.MachinesLong -> {
            clearMachines(container)
            core.addMachine(LONG_MACHINE, ConnectionState.Connected(SHOT_HELLO))
        }

        ShotScreen.SpacesEmpty -> runBlocking {
            // Only mac stays, with none of its spaces: the list has machines and no space.
            container.machines.machines().value.map { it.id }.filter { it != "mac" }.forEach { container.machines.remove(it) }
            container.spaces.groups().value.flatMap { group -> group.spaces.map { group.machineId to it.id } }
                .forEach { (machineId, spaceId) -> container.spaces.close(machineId, spaceId) }
        }

        ShotScreen.Spaces, ShotScreen.AgentsAll -> {
            // The rpi5 state: the desktop name in `where`, and a space the desktop keeps with no folder at all.
            core.addDemoSpace("mac", "sp_gladcode2", "gladcode2", "")
            core.addAgent(
                "mac",
                "t-glad",
                AgentStatus.Working,
                "/home/workspaces/gladcode2",
                labels = mapOf("herdr.space" to "sp_gladcode2", "where" to "gladcode2 / Claude Code"),
            )
        }

        ShotScreen.AgentWorking -> core.setAgentLabels(
            "mac",
            "t-working",
            mapOf("whistl.space" to "sp_api", "where" to "api / Claude Code"),
        )

        ShotScreen.SpacesLong -> runBlocking {
            container.spaces.create("mac", folder = LONG_FOLDER, name = LONG_SPACE_NAME)
        }

        ShotScreen.SpacesNoMachine -> clearMachines(container)
        ShotScreen.MachineHostKeySheet -> core.setConnection(
            "build",
            ConnectionState.HostKeyUnknown("ssh-ed25519", "SHA256:q8V3mZp1kT0rN7wLx2cY4bH6sJ9dF5gA3eU8iO0pQ1w"),
        )
        ShotScreen.AgentsEmpty -> clearMachines(container)
        ShotScreen.AgentColour -> {
            core.addAgent("mac", "t-colour", AgentStatus.Idle, "/home/demo/web", name = "shell")
            core.setScreen("t-colour", colourScreen())
        }

        ShotScreen.AgentAltScreen -> {
            core.addAgent("mac", "t-htop", AgentStatus.Working, "/home/demo/web", name = "htop")
            core.setScreen("t-htop", htopScreen())
        }

        ShotScreen.AgentOffline -> core.addAgent("lab", "t-lab", AgentStatus.Idle, "/srv/lab")
        ShotScreen.AgentChatWaiting -> core.setChat(
            "t-working",
            DemoConversation(status = ChatReadStatus.WaitingTranscript, items = emptyList(), earlier = emptyList()),
        )
        ShotScreen.AgentChatError -> core.setChat(
            "t-working",
            DemoConversation(status = ChatReadStatus.ReadError, items = emptyList(), earlier = emptyList()),
        )
        ShotScreen.AgentChatEarlier -> core.setChat(
            "t-working",
            DemoConversation(items = demoConversation(), earlier = demoEarlier()),
        )
        ShotScreen.AgentChatLoading -> core.setChat(
            "t-working",
            DemoConversation(older = listOf(listOf(ChatItem.User(8, "List the parser's open issues."))), servedPages = 1),
        )
        ShotScreen.AgentChatTools, ShotScreen.AgentChatToolsOpen -> core.setChat(
            "t-working",
            DemoConversation(items = demoToolRuns(), earlier = emptyList()),
        )
        ShotScreen.AgentChatIndex -> core.setChat("t-working", demoLongSession())
        ShotScreen.AgentChatThought -> core.setChat(
            "t-working",
            DemoConversation(items = demoConversation(), earlier = emptyList()),
        )
        ShotScreen.AgentChatMarkdown -> core.setChat(
            "t-working",
            DemoConversation(
                items = listOf(
                    ChatItem.User(1L, "What is left, and how long will it take?"),
                    ChatItem.Assistant(
                        2L,
                        """
                        ## Rollout summary

                        Here is the remaining plan with ~~legacy~~ `v2` modules:

                        | Item | Estimate |
                        |---|---|
                        | Parser: migrate `run` to `main` | 2-4 h |
                        | Compose table layout & tests | 3-4 h |

                        - [x] GFM tables and alignments
                        - [ ] Final golden capture

                        > Nested quotes and `inline` spans stay readable.

                        ---

                        ```kotlin
                        fun ready(): Boolean = true
                        ```
                        """.trimIndent(),
                    ),
                ),
                earlier = emptyList(),
            ),
        )
        ShotScreen.AgentChatLong -> core.setChat(
            "t-working",
            DemoConversation(
                items = listOf(
                    ChatItem.User(1L, "Why is the parser test failing?"),
                    ChatItem.Assistant(2L, "The parser rejects an empty line before it reaches the tokenizer."),
                    ChatItem.User(3L, LONG_CHAT_PROMPT),
                    ChatItem.Assistant(4L, "I will keep the tokenizer and the snapshot tests untouched."),
                ),
                earlier = emptyList(),
            ),
        )
        ShotScreen.AgentChatScrolled -> core.setChat(
            "t-working",
            DemoConversation(
                items = buildList {
                    add(ChatItem.User(1L, "Earlier request pinned while scrolled up"))
                    repeat(8) { idx ->
                        add(ChatItem.Assistant(2L + idx, "Earlier reply ${idx + 1}: checking the parser branch and its edge cases."))
                    }
                    add(ChatItem.User(20L, "Later request at the tail"))
                    repeat(8) { idx ->
                        add(ChatItem.Assistant(21L + idx, "Tail reply ${idx + 1}: all unit tests are green after the patch."))
                    }
                },
                earlier = emptyList(),
            ),
        )
        ShotScreen.AgentChat -> core.setChat(
            "t-working",
            DemoConversation(items = demoConversation(), earlier = emptyList()),
        )
        ShotScreen.AgentChatUnsupported -> core.setChat(
            "t-plain",
            DemoConversation(items = emptyList(), earlier = emptyList()),
        )
        ShotScreen.AgentChatUnsupportedHarness -> {
            core.addAgent(
                "mac",
                "t-gemini",
                AgentStatus.Idle,
                "/home/demo/notes",
                name = "gemini",
                app = "gemini",
            )
            core.setChat("t-gemini", DemoConversation(items = emptyList(), earlier = emptyList()))
        }
        ShotScreen.SpaceDetailEmpty -> core.addDemoSpace("mac", "sp_empty", "gladcode2", "")
        ShotScreen.SpacesUnresolvedHome -> core.addDemoSpace("mac", "sp_home", "home", "/home/demo/unreadable")
        ShotScreen.MachinesIssues -> {
            clearMachines(container)
            core.addDemoMachine(
                Machine(id = "nocore", name = "nocore", host = "nocore.lan", port = 22, user = "ci"),
                ConnectionState.Error(ErrorKind.CoreMissing),
            )
            core.addDemoMachine(
                Machine(id = "refuse", name = "refuse", host = "refuse.lan", port = 22, user = "ci"),
                ConnectionState.Error(ErrorKind.ConnectionRefused),
            )
            core.addDemoMachine(
                Machine(id = "auth", name = "auth", host = "auth.lan", port = 22, user = "ci"),
                ConnectionState.Error(ErrorKind.AuthFailed),
            )
            core.addDemoMachine(Machine(id = "lab", name = "lab", host = "lab.local", port = 22, user = "demo"), ConnectionState.Offline)
        }

        ShotScreen.EditMachinePassword -> {
            clearMachines(container)
            core.addDemoMachine(
                Machine(id = "pw", name = "pw", host = "pw.lan", port = 22, user = "pi"),
                ConnectionState.Offline,
                password = true,
            )
        }

        else -> Unit
    }
}

/** A folder with a long path, for the layout check of a space row. */
private const val LONG_FOLDER: String = "/home/demo/work/nightly/container-images/platform-team/build-pipeline-for-the-web"

/** A long space name, for the layout check of a space row. */
private const val LONG_SPACE_NAME: String = "nightly-container-image-build-pipeline-platform"

/** A last prompt long enough to need more than the two lines the fixed chat strip shows. */
private const val LONG_CHAT_PROMPT: String =
    "Refactor the parser to keep every failing test intact, explain the empty-input branch, verify the whole suite " +
        "before touching the tokenizer, and leave the snapshot goldens exactly as they are."

/**
 * Removes every machine the demo starts with.
 *
 * @param container the container whose machines are removed.
 */
private fun clearMachines(container: AppContainer) {
    runBlocking {
        container.machines.machines().value.map { it.id }.forEach { container.machines.remove(it) }
    }
}

/** A machine with a long name and address, for the layout check at 1.3× font scale. */
private val LONG_MACHINE = Machine(
    id = "long",
    name = "build-server-for-the-nightly-container-images",
    host = "build-server.internal.example.net",
    port = 2222,
    user = "deploy-user",
)

/** The hello a screenshot's connected machine reports. */
private val SHOT_HELLO = HelloResult(
    coreId = "demo",
    coreName = "demo",
    features = emptyList(),
    generation = 1,
    methods = emptyList(),
    version = "0.1.18",
)

/**
 * Base for the screenshot and guard tests: one activity with the app, rendered on the demo data. Each test sets its locale
 * with a Robolectric qualifier.
 */
@OptIn(ExperimentalTestApi::class)
abstract class ScreenHarness {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /**
     * The app's container over a fresh demo core, with the core it was built from.
     *
     * @return the core and the container.
     */
    private fun demoApp(): Pair<FakeCore, AppContainer> {
        val core = FakeCore()
        return core to AppContainer(RuntimeEnvironment.getApplication(), demoCore = core)
    }

    /**
     * Renders [screen] in each variant, in order, and returns the frame of each as PNG bytes.
     *
     * Each frame is also recorded through Roborazzi as `<screen>_<theme>_<locale>[_fs13].png` (record and verify modes).
     *
     * @param screen the screen.
     * @param variants the renderings, in order.
     * @param locale the locale token of the file names, for example `en` or `pt-BR`.
     * @return the frame of each variant.
     */
    protected fun renderVariants(screen: ShotScreen, variants: List<ShotVariant>, locale: String): Map<ShotVariant, ByteArray> {
        val first = variants.first()
        val dark = mutableStateOf(first.dark)
        val scale = mutableStateOf(first.fontScale)
        val (core, container) = demoApp()
        screen.seed(core, container)
        composeRule.setContent {
            ShotContent(container = container, route = screen.route(), dark = dark.value, fontScale = scale.value)
        }
        composeRule.waitForIdle()
        prepare(screen)
        assertShowsItsText(screen, locale)
        val frames = LinkedHashMap<ShotVariant, ByteArray>()
        variants.forEach { variant ->
            composeRule.runOnIdle {
                dark.value = variant.dark
                scale.value = variant.fontScale
            }
            composeRule.waitForIdle()
            val name = fileName(screen, variant, locale)
            record(screen, name)
            val png = frameBytes()
            assertRealFrame(screen, variant, png)
            frames[variant] = png
        }
        return frames
    }

    /**
     * Shows [screen] in the dark theme with its sheet or filter open, for the guards that read the semantics tree.
     *
     * @param screen the screen.
     */
    protected fun showForGuard(screen: ShotScreen) {
        val (core, container) = demoApp()
        screen.seed(core, container)
        composeRule.setContent {
            ShotContent(container = container, route = screen.route(), dark = true, fontScale = 1f)
        }
        composeRule.waitForIdle()
        prepare(screen)
    }

    /**
     * Brings the screen to the state it is shown in: a filter tapped, a sheet opened, or a form filled as a user would.
     *
     * @param screen the screen.
     */
    private fun prepare(screen: ShotScreen) {
        val app = RuntimeEnvironment.getApplication()
        when (screen) {
            ShotScreen.AgentsNeedsYou -> clickByText(app.getString(R.string.agents_filter_needs_you))
            ShotScreen.AgentsWorking -> clickByText(app.getString(R.string.agents_filter_working))
            ShotScreen.AgentsIdle -> clickByText(app.getString(R.string.agents_filter_idle))
            ShotScreen.AddMachineConnecting -> {
                openAddMachine()
                typeHostAndUser(host = "slow.demo", user = "ci", name = "build")
                composeRule.onNodeWithTag(ADD_CONNECT_TAG, useUnmergedTree = true).performClick()
                composeRule.waitForIdle()
            }

            ShotScreen.AddMachineRefused -> {
                openAddMachine()
                typeHostAndUser(host = "auth.demo", user = "ci", name = "build")
                connectAndWait(ADD_RETRY_TAG)
            }

            ShotScreen.AddMachineCoreMissing -> {
                openAddMachine()
                typeHostAndUser(host = "nocore.demo", user = "ci", name = "build")
                connectAndWait(ADD_RETRY_TAG)
            }

            ShotScreen.AddMachineConnectionRefused -> {
                openAddMachine()
                typeHostAndUser(host = "refuse.demo", user = "ci", name = "build")
                connectAndWait(ADD_RETRY_TAG)
            }

            ShotScreen.EditMachinePassword -> {
                openMachineMenu()
                composeRule.onNodeWithTag(MENU_EDIT_TAG, useUnmergedTree = true).performClick()
            }

            ShotScreen.AddKeySheet -> clickByText(app.getString(R.string.settings_add_key), scroll = true)
            ShotScreen.AgentActions -> openAgentActions()

            ShotScreen.MachineMenu -> openMachineMenu()
            ShotScreen.RemoveMachineConfirm -> {
                openMachineMenu()
                composeRule.onNodeWithTag(MENU_REMOVE_TAG, useUnmergedTree = true).performClick()
            }

            ShotScreen.EditMachine -> {
                openMachineMenu()
                composeRule.onNodeWithTag(MENU_EDIT_TAG, useUnmergedTree = true).performClick()
            }

            ShotScreen.AddMachineKey -> {
                openAddMachine()
                typeHostAndUser(host = "192.168.0.10", user = "pi")
            }

            ShotScreen.AddMachinePassword -> {
                openAddMachine()
                // A host that is not valid, with a password typed: Connect is on, and the form reports the host under its field.
                typeHostAndUser(host = "bad host!", user = "pi")
                composeRule.onNodeWithTag(ADD_AUTH_PASSWORD_TAG, useUnmergedTree = true).performClick()
                composeRule.onNodeWithTag(ADD_PASSWORD_TAG, useUnmergedTree = true).performTextInput("hunter2")
                composeRule.onNodeWithTag(ADD_CONNECT_TAG, useUnmergedTree = true).performClick()
                composeRule.waitForIdle()
            }

            ShotScreen.HostKeyUnknown -> {
                openAddMachine()
                typeHostAndUser(host = "unknown.demo", user = "ci", name = "build")
                connectAndWait(ADD_TRUST_TAG)
            }

            ShotScreen.HostKeyChanged -> {
                openAddMachine()
                typeHostAndUser(host = "changed.demo", user = "ci", name = "build")
                connectAndWait(ADD_REMOVE_TAG)
            }

            ShotScreen.NewSpace -> {
                openNewSpace()
                composeRule.onNodeWithTag(NEW_SPACE_FOLDER_TAG, useUnmergedTree = true).performTextInput("/home/demo/web-app")
            }

            ShotScreen.SpacesSortMenu -> {
                val control = composeRule.onNodeWithTag(SPACES_SORT_BUTTON_TAG)
                val alphabetical = app.getString(R.string.spaces_sort_name)
                val pinnedLabel = app.getString(R.string.spaces_sort_pinned_first)
                control.performClick()
                composeRule.onNodeWithText(app.getString(R.string.spaces_sort_manual)).assertIsSelected()
                composeRule.onNodeWithText(pinnedLabel).assertDoesNotExist()
                clickByText(alphabetical)
                control.performClick()
                composeRule.onNodeWithText(alphabetical).assertIsSelected()
                clickByText(pinnedLabel)
                composeRule.onNodeWithText(pinnedLabel).assertIsOn()
            }

            ShotScreen.SpaceMenu -> openSpaceMenu()
            ShotScreen.RenameSpace -> {
                openSpaceMenu()
                composeRule.onNodeWithTag(MENU_SPACE_RENAME_TAG, useUnmergedTree = true).performClick()
            }

            ShotScreen.CloseSpaceConfirm -> {
                openSpaceMenu()
                composeRule.onNodeWithTag(MENU_SPACE_CLOSE_TAG, useUnmergedTree = true).performClick()
            }

            ShotScreen.NewAgentPicker -> composeRule.onNodeWithTag(NEW_AGENT_TAG, useUnmergedTree = true).performClick()
            ShotScreen.AgentMenu -> {
                val description = RuntimeEnvironment.getApplication().getString(R.string.agent_options)
                composeRule.onNode(hasContentDescription(description) and hasClickAction()).performClick()
            }

            ShotScreen.LicencesSheet -> {
                // The About section is the third item of the Settings list; it is only composed once the list reaches it.
                composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(SETTINGS_ABOUT_INDEX)
                clickByText(RuntimeEnvironment.getApplication().getString(R.string.settings_licenses))
            }

            ShotScreen.AgentChat, ShotScreen.AgentChatWaiting,
            ShotScreen.AgentChatError, ShotScreen.AgentChatEarlier, ShotScreen.AgentChatThought,
            ShotScreen.AgentChatMarkdown, ShotScreen.AgentChatLong, ShotScreen.AgentChatScrolled,
            ShotScreen.AgentChatUnsupported, ShotScreen.AgentChatUnsupportedHarness,
            ShotScreen.AgentChatLoading, ShotScreen.AgentChatTools, ShotScreen.AgentChatToolsOpen, ShotScreen.AgentChatIndex,
            -> {
                // The header icon is the only surface switch; the screenshots enter Chat through it, as a user does.
                composeRule.onNodeWithTag(AGENT_MODE_TAG).performClick()
                composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_CHAT_TAG), timeoutMillis = SHEET_TIMEOUT_MS)
                // The transcript is read off the main thread, which waitForIdle does not wait for. What some
                // scenes are named after shows only after the tap or the scroll below.
                val ready = when (screen) {
                    ShotScreen.AgentChatThought -> app.getString(R.string.agent_chat_thought)
                    ShotScreen.AgentChatScrolled -> "Later request at the tail"
                    ShotScreen.AgentChatToolsOpen -> ShotScreen.AgentChatTools.expectedText()
                    ShotScreen.AgentChatIndex -> DEMO_SESSION_PROMPTS.last()
                    else -> screen.expectedText()
                }
                // The page before the one held in flight shows the same notice while it loads, so wait for its text first.
                if (screen == ShotScreen.AgentChatLoading) {
                    composeRule.waitUntilAtLeastOneExists(
                        hasText(ShotScreen.AgentChatEarlier.expectedText(), substring = true),
                        timeoutMillis = SHEET_TIMEOUT_MS,
                    )
                }
                composeRule.waitUntilAtLeastOneExists(hasText(ready, substring = true), timeoutMillis = SHEET_TIMEOUT_MS)
                if (screen == ShotScreen.AgentChatThought) {
                    clickByText(app.getString(R.string.agent_chat_thought), scroll = true)
                }
                if (screen == ShotScreen.AgentChatEarlier) {
                    composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                }
                if (screen == ShotScreen.AgentChatScrolled) {
                    composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
                }
                if (screen == ShotScreen.AgentChatToolsOpen) {
                    composeRule.onNodeWithTag(AGENT_CHAT_GROUP_TAG + DEMO_TOOL_RUN_ID).performClick()
                }
                if (screen == ShotScreen.AgentChatIndex) openPromptIndex()
            }
            else -> Unit
        }
        screen.sheetTag()?.let { tag ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(tag), timeoutMillis = SHEET_TIMEOUT_MS)
        }
        composeRule.waitForIdle()
    }

    /**
     * Opens the list of prompts while an older loaded prompt is being read. Picking it in the list first gets there without
     * a scroll, which would load the earlier pages this scene keeps out of the window.
     */
    private fun openPromptIndex() {
        // The button names a number of prompts only when the window holds the whole session.
        val all = RuntimeEnvironment.getApplication().getString(R.string.agent_chat_outline_all)
        val button = composeRule.onNode(hasTestTag(AGENT_CHAT_OUTLINE_TAG) and hasContentDescription(all))
        val prompt = DEMO_SESSION_PROMPTS[DEMO_SESSION_PROMPTS.lastIndex - 1]
        button.performClick()
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_CHAT_OUTLINE_SHEET_TAG), timeoutMillis = SHEET_TIMEOUT_MS)
        composeRule.onNode(hasText(prompt, substring = true) and hasAnyAncestor(hasTestTag(AGENT_CHAT_OUTLINE_LIST_TAG))).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(AGENT_CHAT_OUTLINE_SHEET_TAG), timeoutMillis = SHEET_TIMEOUT_MS)
        button.performClick()
        composeRule.waitUntilAtLeastOneExists(
            hasText(ShotScreen.AgentChatIndex.expectedText(), substring = true),
            timeoutMillis = SHEET_TIMEOUT_MS,
        )
        composeRule.onNode(hasText(prompt, substring = true) and hasAnyAncestor(hasTestTag(AGENT_CHAT_OUTLINE_LIST_TAG)))
            .assertIsSelected()
    }

    /** Opens the New space sheet from the Spaces add button. */
    private fun openNewSpace() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.spaces_new_content_description)
        composeRule.onNode(hasContentDescription(description) and hasClickAction()).performClick()
        composeRule.waitUntilAtLeastOneExists(hasTestTag(NEW_SPACE_SHEET_TAG), timeoutMillis = SHEET_TIMEOUT_MS)
    }

    /** Opens the first space's row menu, as a user taps its options button. */
    private fun openSpaceMenu() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.space_options)
        composeRule.onAllNodes(hasContentDescription(description) and hasClickAction()).onFirst().performClick()
        composeRule.waitUntilAtLeastOneExists(hasTestTag(SPACE_MENU_SHEET_TAG), timeoutMillis = SHEET_TIMEOUT_MS)
    }

    /** Opens the first machine's card menu, as a user taps its menu button. */
    /** Opens the Agents list's action sheet on its first row. */
    private fun openAgentActions() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.agents_row_menu)
        composeRule.onAllNodes(hasContentDescription(description) and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
    }

    private fun openMachineMenu() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.machine_options)
        composeRule.onAllNodes(hasContentDescription(description) and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
    }

    /** Opens the Add machine sheet from the add button. */
    private fun openAddMachine() {
        val description = RuntimeEnvironment.getApplication().getString(R.string.machines_add_content_description)
        composeRule.onNode(hasContentDescription(description) and hasClickAction()).performClick()
        composeRule.waitUntilAtLeastOneExists(hasTestTag(ADD_MACHINE_SHEET_TAG), timeoutMillis = SHEET_TIMEOUT_MS)
    }

    /**
     * Types the host, the user and, when given, the display name into the Add machine form.
     *
     * @param host the host text.
     * @param user the user text.
     * @param name the display name, or `null` to leave the default.
     */
    private fun typeHostAndUser(host: String, user: String, name: String? = null) {
        composeRule.onNodeWithTag(ADD_HOST_TAG, useUnmergedTree = true).performTextInput(host)
        composeRule.onNodeWithTag(ADD_USER_TAG, useUnmergedTree = true).performTextInput(user)
        if (name != null) composeRule.onNodeWithTag(ADD_NAME_TAG, useUnmergedTree = true).performTextInput(name)
        composeRule.waitForIdle()
    }

    /**
     * Taps Connect and waits for the stage that shows [tag]: the connection attempt runs in the background.
     *
     * @param tag the test tag of the stage's first button.
     */
    private fun connectAndWait(tag: String) {
        composeRule.onNodeWithTag(ADD_CONNECT_TAG, useUnmergedTree = true).performClick()
        composeRule.waitUntilAtLeastOneExists(hasTestTag(tag), timeoutMillis = SHEET_TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    /**
     * Taps the one clickable node whose text contains [label].
     *
     * @param label the text to find.
     * @param scroll whether the node is inside a scrolling list, which must be scrolled to it first.
     */
    protected fun clickByText(label: String, scroll: Boolean = false) {
        val node = composeRule.onNode(hasText(label, substring = true) and hasClickAction())
        (if (scroll) node.performScrollTo() else node).performClick()
    }

    /**
     * The screen must show its title, read from the resources of the locale under test. A blank screen, or a frame of the
     * wrong screen, has no such text in its tree.
     *
     * @param screen the screen.
     * @param locale the locale token of the test, for the message.
     */
    private fun assertShowsItsText(screen: ShotScreen, locale: String) {
        val text = screen.expectedText()
        val nodes = composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("${screen.slug} ($locale) does not show its text \"$text\"", nodes.isNotEmpty())
    }

    /**
     * A frame is a real screen when it has at least [MIN_DISTINCT_COLOURS] distinct colours and a luminance spread of at least
     * [MIN_LUMINANCE_SPREAD]. A blank frame, or one tinted in a single colour, has one colour and no spread; the smallest golden
     * the suite records has far more.
     *
     * @param screen the screen.
     * @param variant the rendering.
     * @param png the frame.
     */
    private fun assertRealFrame(screen: ShotScreen, variant: ShotVariant, png: ByteArray) {
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val colours = pixels.toHashSet().size
        var sum = 0.0
        var sumSquares = 0.0
        for (pixel in pixels) {
            val luminance = 0.2126 * ((pixel shr 16) and 0xff) + 0.7152 * ((pixel shr 8) and 0xff) + 0.0722 * (pixel and 0xff)
            sum += luminance
            sumSquares += luminance * luminance
        }
        val mean = sum / pixels.size
        val spread = kotlin.math.sqrt((sumSquares / pixels.size - mean * mean).coerceAtLeast(0.0))
        assertTrue(
            "${screen.slug} ${variant.theme}: $colours distinct colours, need $MIN_DISTINCT_COLOURS",
            colours >= MIN_DISTINCT_COLOURS,
        )
        assertTrue(
            "${screen.slug} ${variant.theme}: luminance spread ${"%.1f".format(spread)}, need $MIN_LUMINANCE_SPREAD",
            spread >= MIN_LUMINANCE_SPREAD,
        )
    }

    /**
     * Records the frame from an overlay's own node when shown, or from the root otherwise.
     *
     * @param screen the screen.
     * @param name the golden's file name.
     */
    private fun record(screen: ShotScreen, name: String) {
        val tag = screen.sheetTag()
        if (tag != null) {
            // The sheet is a separate window, attached a frame after it is opened: wait for it before capturing.
            composeRule.waitUntilAtLeastOneExists(hasTestTag(tag), timeoutMillis = SHEET_TIMEOUT_MS)
            composeRule.onNodeWithTag(tag, useUnmergedTree = true).captureRoboImage(name)
        } else {
            composeRule.onRoot().captureRoboImage(name)
        }
    }

    /**
     * The window's frame as PNG bytes, for the test's own assertions. It is drawn from the decor view: a sheet is in its own
     * window and is not part of it, so the assertions on a sheet are about the screen behind it.
     *
     * @return the PNG bytes.
     */
    protected fun frameBytes(): ByteArray {
        val view = composeRule.activity.window.decorView
        var png = ByteArray(0)
        composeRule.runOnUiThread {
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(frame))
            png = ByteArrayOutputStream().use { out ->
                check(frame.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) { "PNG encoding failed" }
                out.toByteArray()
            }
        }
        return png
    }

    companion object {
        /** The index of the About section in the Settings list: General, Shortcut keys, About. */
        const val SETTINGS_ABOUT_INDEX: Int = 2

        /** How long a sheet or a stage may take to appear after it is opened or after a connection attempt. */
        const val SHEET_TIMEOUT_MS: Long = 5_000L


        /**
         * The fewest distinct colours a real frame has. The smallest golden the suite records has 553 (sampled every fourth
         * pixel); a blank or single-tint frame has one. Text anti-aliasing is what makes the difference.
         */
        const val MIN_DISTINCT_COLOURS: Int = 64

        /**
         * The least luminance spread (standard deviation, 0 to 255) a real frame has. The smallest golden has 13.5; a blank frame
         * has 0.
         */
        const val MIN_LUMINANCE_SPREAD: Double = 5.0

        /** PNG is lossless; the quality argument is ignored by the encoder. */
        const val PNG_QUALITY: Int = 100

        /** The size floor of a real frame (phase 4 brief: more than a few KiB). */
        const val MIN_PNG_BYTES: Int = 4 * 1024

        /**
         * The file name of a rendering: `<screen>_<theme>_<locale>[_fs13].png`.
         *
         * @param screen the screen.
         * @param variant the rendering.
         * @param locale the locale token.
         * @return the name.
         */
        fun fileName(screen: ShotScreen, variant: ShotVariant, locale: String): String =
            "${screen.slug}_${variant.theme}_$locale${if (variant.largeFont) "_fs13" else ""}.png"
    }
}
