package io.github.werlang.whistl.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.ui.theme.AppMark
import kotlinx.coroutines.delay
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.pointer.pointerInput
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.werlang.whistl.BuildConfig
import io.github.werlang.whistl.R
import io.github.werlang.whistl.platform.AndroidDemoControl
import io.github.werlang.whistl.platform.AndroidClipboardWriter
import io.github.werlang.whistl.platform.AndroidClock
import io.github.werlang.whistl.platform.AppCompatLanguageApplier
import io.github.werlang.whistl.ui.agent.AgentScreen
import io.github.werlang.whistl.ui.agent.AgentViewModel
import io.github.werlang.whistl.ui.agents.AgentRow
import io.github.werlang.whistl.ui.agents.AgentsScreen
import io.github.werlang.whistl.ui.agents.AgentMenuSheet
import io.github.werlang.whistl.ui.agents.SpaceFilter
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.werlang.whistl.ui.agents.AgentsViewModel
import io.github.werlang.whistl.ui.machines.MachinesRoute
import io.github.werlang.whistl.ui.space.SpaceDetailRoute
import io.github.werlang.whistl.ui.space.SpaceDetailViewModel
import io.github.werlang.whistl.ui.spaces.SpacesRoute
import io.github.werlang.whistl.ui.spaces.SpacesViewModel
import io.github.werlang.whistl.ui.machines.MachinesViewModel
import io.github.werlang.whistl.ui.settings.SettingsScreen
import io.github.werlang.whistl.ui.settings.SettingsViewModel
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens

/** The navigation routes of the app. */
object Routes {
    /** Machines (a placeholder this round). */
    const val MACHINES = "machines"

    /** Spaces (a placeholder this round). */
    const val SPACES = "spaces"

    /** The Agents list. */
    const val AGENTS = "agents"

    /** Settings. */
    const val SETTINGS = "settings"

    // Each argument is encoded with Uri.encode when a route is built (phase 6 P0-8), so a `/`, `%` or `#` in an address stays one
    // path segment. Navigation decodes path arguments itself: a second decode would turn an address holding `%41` into `A`
    // (NavigationEncodingTest).
    /** The Agent screen's route pattern: the machine and the terminal address. */
    const val AGENT_PATTERN = "agent/{machineId}/{address}"

    /** The Space detail's route pattern: the machine and the space (phase 4b r2). */
    const val SPACE_PATTERN = "space/{machineId}/{spaceId}"

    /**
     * The route to one agent's screen.
     *
     * @param machineId the machine the agent runs on.
     * @param address the terminal address.
     * @return the route.
     */
    fun agent(machineId: String, address: String): String =
        "agent/${Uri.encode(machineId)}/${Uri.encode(address)}" // i18n-ok: navigation route, never shown

    /**
     * The route to one space's detail.
     *
     * @param machineId the machine the space lives on.
     * @param spaceId the space.
     * @return the route.
     */
    fun space(machineId: String, spaceId: String): String =
        "space/${Uri.encode(machineId)}/${Uri.encode(spaceId)}" // i18n-ok: navigation route, never shown
}

/**
 * The four bottom-navigation destinations (SPEC §2), in bar order.
 *
 * @property labelRes the label string.
 * @property icon the Material icon in the bar.
 * @property route the route the destination opens.
 */
enum class Destination(
    @StringRes val labelRes: Int,
    val icon: ImageVector,
    val route: String,
) {
    /** Connected machines. */
    Machines(R.string.destination_machines, Icons.Default.Home, Routes.MACHINES),

    /** Spaces grouped by machine. */
    Spaces(R.string.destination_spaces, Icons.AutoMirrored.Filled.List, Routes.SPACES),

    /** Every agent on connected machines; badged with the count waiting for the user. */
    Agents(R.string.destination_agents, Icons.Default.PlayArrow, Routes.AGENTS),

    /** General, shortcut keys and About. */
    Settings(R.string.destination_settings, Icons.Default.Settings, Routes.SETTINGS),
}

/**
 * The app's root: the navigation host over the four destinations and the Agent screen. The bottom bar shows on the four list
 * screens only; the Agents badge is the blocked count (SPEC §2).
 *
 * @param startRoute the route shown first. The screenshot tests start on other screens; the app starts on Machines.
 */
@Composable
fun WhistlApp(startRoute: String = Routes.MACHINES, showSplash: Boolean = true) {
    val navController = rememberNavController()
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    // A space's detail is part of Spaces: the bar stays so the footer never disappears under the user (0.5.0).
    val showBar = Destination.entries.any { it.route == route } || route == Routes.SPACE_PATTERN
    val container = LocalAppContainer.current
    val machinesModel: MachinesViewModel = viewModel(
        factory = viewModelFactory {
            initializer { MachinesViewModel(container.machines, container.agents, container.installed, container.limits) }
        },
    )
    val spacesModel: SpacesViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SpacesViewModel(
                    container.spaces, container.agents, container.machines, container.spacesFilter,
                    settings = container.settings,
                    clock = AndroidClock,
                )
            }
        },
    )
    val agentsModel: AgentsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                AgentsViewModel(
                    agents = container.agents,
                    machines = container.machines,
                    pins = container.pins,
                    spaces = container.spaces,
                    installed = container.installed,
                    spaceFilter = container.agentsSpaceFilter,
                    limits = container.limits,
                )
            }
        },
    )
    val agentsState by agentsModel.state.collectAsState()
    val spacesState by spacesModel.state.collectAsState()

    // The app opens on its mark while the machines load, and gets out of the way as soon as they are there: it is a
    // cover for the wait, not a curtain (0.6.4).
    val machines by container.machines.machines().collectAsState()
    var splash by remember { mutableStateOf(showSplash) }
    LaunchedEffect(Unit) {
        if (!showSplash) return@LaunchedEffect
        val started = System.currentTimeMillis()
        while (machines.isEmpty() && System.currentTimeMillis() - started < SPLASH_MAX_MS) delay(SPLASH_POLL_MS)
        val elapsed = System.currentTimeMillis() - started
        if (elapsed < SPLASH_MIN_MS) delay(SPLASH_MIN_MS - elapsed)
        splash = false
    }
    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        // The window takes the keyboard as a resize, not as a pan: with adjustResize in the manifest this keeps the
        // whole screen on-screen and shrinks the terminal, so the pane reports fewer rows and the core reflows the TUI
        // to fit (0.3.3, seen on device: the terminal kept its size and slid up).
        modifier = Modifier.imePadding(),
        bottomBar = {
            if (showBar) {
                NavigationBar {
                    Destination.entries.forEach { item ->
                        NavigationBarItem(
                            selected = route == item.route,
                            onClick = { navigateTo(navController, item.route) },
                            icon = { NavIcon(item = item) },
                            label = { Text(stringResource(item.labelRes)) },
                            // material3 1.4.0 colours the selected label with `Secondary`; 1.3.1 (the shipped look) used `OnSurface`.
                            colors =
                                NavigationBarItemDefaults.colors(
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                ),
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (route == Routes.MACHINES) {
                // The theme's accent, with the content colour that belongs to it: the list's one primary action (SPEC §3).
                FloatingActionButton(
                    onClick = machinesModel::openAdd,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.machines_add_content_description),
                    )
                }
            } else if (route == Routes.SPACES) {
                // New space needs a connected machine to create it on: without one the button is off and says why, the
                // same shape as a blocked New agent (SPEC §2.2).
                val canAdd = spacesState.hasConnectedMachine
                val tokens = LocalWhistlTokens.current
                val disabledDescription = stringResource(R.string.spaces_new_disabled_content_description)
                val addSpace: () -> Unit = if (canAdd) spacesModel::openNewSpace else ({})
                FloatingActionButton(
                    onClick = addSpace,
                    containerColor = if (canAdd) MaterialTheme.colorScheme.primary else tokens.field,
                    contentColor = if (canAdd) MaterialTheme.colorScheme.onPrimary else tokens.muted,
                    modifier = Modifier.semantics {
                        if (!canAdd) {
                            contentDescription = disabledDescription
                            disabled()
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = if (canAdd) stringResource(R.string.spaces_new_content_description) else null,
                    )
                }
            } else if (route == Routes.AGENTS && agentsState.newAgent?.enabled == true) {
                // The same button as the other lists: one icon, in the corner, only when there is something to add — here
                // a space to add an agent to (0.6.6).
                FloatingActionButton(
                    onClick = agentsModel::openPicker,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.new_agent),
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.MACHINES,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Routes.MACHINES) {
                val context = LocalContext.current
                val clipboard = remember(context) { AndroidClipboardWriter(context) }
                MachinesRoute(
                    model = machinesModel,
                    machines = container.machines,
                    clientKey = container.clientKey,
                    clipboard = clipboard,
                    onOpenSpaces = { machineId ->
                        // The filter lives in the container because Spaces is a bottom destination without arguments.
                        container.spacesFilter.value = machineId
                        navigateTo(navController, Routes.SPACES)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // Opens the requested start route once the graph exists; the app starts on Machines, so this is a no-op there.
                LaunchedEffect(startRoute) {
                    if (startRoute != Routes.MACHINES) navController.navigate(startRoute)
                }
            }
            composable(Routes.SPACES) {
                SpacesRoute(
                    model = spacesModel,
                    onClearFilter = { container.spacesFilter.value = null },
                    // A space opens the Agents list filtered to it, the way a machine opens Spaces filtered to it (0.6.4).
                    onOpenSpace = { machineId, spaceId ->
                        container.agentsSpaceFilter.value = SpaceFilter(machineId, spaceId)
                        navigateTo(navController, Routes.AGENTS)
                    },
                    // Starting an agent in a space is still the space's own screen, one step from its menu (0.6.4).
                    onOpenSpaceDetail = { machineId, spaceId ->
                        navController.navigate(Routes.space(machineId, spaceId))
                    },
                    onAddMachine = { navigateTo(navController, Routes.MACHINES) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            composable(Routes.AGENTS) {
                AgentsRoute(
                    model = agentsModel,
                    spaceFilter = container.agentsSpaceFilter,
                    onOpen = { row -> navController.navigate(Routes.agent(row.machineId, row.address)) },
                    onOpenStarted = { machineId, address -> navController.navigate(Routes.agent(machineId, address)) },
                )
            }
            composable(
                route = Routes.SPACE_PATTERN,
                arguments = listOf(
                    navArgument("machineId") { type = NavType.StringType },
                    navArgument("spaceId") { type = NavType.StringType },
                ),
            ) { backStack ->
                SpaceDetailRoute(
                    model = spaceDetailModel(
                        machineId = backStack.arguments?.getString("machineId").orEmpty(),
                        spaceId = backStack.arguments?.getString("spaceId").orEmpty(),
                    ),
                    onOpenAgent = { address ->
                        navController.navigate(Routes.agent(backStack.arguments?.getString("machineId").orEmpty(), address))
                    },
                    onBack = { navController.popBackStack() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            composable(Routes.SETTINGS) { SettingsRoute() }
            composable(
                route = Routes.AGENT_PATTERN,
                arguments = listOf(
                    navArgument("machineId") { type = NavType.StringType },
                    navArgument("address") { type = NavType.StringType },
                ),
            ) { backStack ->
                AgentRoute(
                    machineId = backStack.arguments?.getString("machineId").orEmpty(),
                    address = backStack.arguments?.getString("address").orEmpty(),
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
        // The splash sits over everything, and swallows the taps it covers: nothing may be pressed through it.
        AnimatedVisibility(
            visible = splash,
            enter = EnterTransition.None,
            exit = fadeOut(tween(SPLASH_FADE_MS)),
        ) {
            Splash()
        }
    }
}

/** How long the app's mark stays at the very least, so the opening is a breath and not a flash (0.6.4). */
private const val SPLASH_MIN_MS: Long = 450L

/** How long the splash waits for the machines before going anyway (0.6.5: three seconds). */
private const val SPLASH_MAX_MS: Long = 3_000L

/** How often the splash looks at the machines while it waits. */
private const val SPLASH_POLL_MS: Long = 40L

/** How long the splash takes to fade out. */
private const val SPLASH_FADE_MS: Int = 220

/** The app's mark on its own background, while the machines load (0.6.4). */
@Composable
private fun Splash() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // A cover, not a button: taps land here and go nowhere.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent().changes.forEach { it.consume() } } } }
            .testTag(SPLASH_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AppMark(size = 72.dp)
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** The test tag of the splash. */
const val SPLASH_TAG: String = "app-splash"

/** Opens a bottom-bar destination: one copy of it on top, no stacking of the same list. */
private fun navigateTo(navController: NavHostController, route: String) {
    navController.navigate(route) {
        popUpTo(navController.graph.startDestinationId) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The bar icon of a destination. The Agents icon carries the count of agents waiting for the user; it is hidden at zero, and
 * its description says the count.
 *
 * @param item the destination.
 */
@Composable
private fun NavIcon(item: Destination) {
    val container = LocalAppContainer.current
    val blocked by container.agents.blockedCount.collectAsState()
    if (item == Destination.Agents && blocked > 0) {
        val description = pluralStringResource(R.plurals.agents_badge_needs_you, blocked, blocked)
        BadgedBox(badge = { Badge { Text(blocked.toString()) } }) {
            Icon(imageVector = item.icon, contentDescription = description)
        }
    } else {
        Icon(imageVector = item.icon, contentDescription = null)
    }
}

/** The Agents list, with its view model built from the app's container. */
@Composable
private fun AgentsRoute(
    model: AgentsViewModel,
    spaceFilter: MutableStateFlow<SpaceFilter?>,
    onOpen: (AgentRow) -> Unit,
    onOpenStarted: (machineId: String, address: String) -> Unit = { _, _ -> },
) {
    val state by model.state.collectAsState()
    AgentsScreen(
        state = state,
        onSelect = model::select,
        onOpen = onOpen,
        onMenu = model::openMenu,
        onDismissNotice = model::dismissNotice,
        onClearFilter = model::clearSpaceFilter,
        onChooseAgent = model::start,
        onDismissPicker = model::closePicker,
        modifier = Modifier.fillMaxSize(),
    )
    // The agent that just started is opened once, and the screen forgets it (0.6.5).
    LaunchedEffect(state.opened) {
        state.opened?.let { address ->
            val machineId = spaceFilter.value?.machineId.orEmpty()
            model.consumeOpened()
            onOpenStarted(machineId, address)
        }
    }
    state.menu?.let { menu ->
        // One sheet for every state: the actions, the rename field and the close question (SPEC §2.4, §3).
        AgentMenuSheet(
            menu = menu,
            onInterrupt = model::interrupt,
            onAskClose = model::askClose,
            onCancelClose = model::cancelClose,
            onClose = model::close,
            onStartRename = model::startRename,
            onDraft = model::renameDraft,
            onConfirmRename = model::confirmRename,
            onTogglePin = model::togglePin,
            onShowLimits = model::showLimits,
            onDismiss = model::closeMenu,
        )
    }
}

/** One agent's screen. Its view model is keyed by the agent, so each agent opens its own terminal. */
@Composable
private fun AgentRoute(machineId: String, address: String, onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val clipboard = remember(context) { AndroidClipboardWriter(context) }
    val model: AgentViewModel = viewModel(
        key = Routes.agent(machineId, address),
        factory = viewModelFactory {
            initializer {
                AgentViewModel(
                    container.terminals,
                    container.agents,
                    container.machines,
                    container.settings,
                    machineId,
                    address,
                    pins = container.pins,
                    limits = container.limits,
                    chat = container.chat,
                    modelCatalogs = container.modelCatalogs,
                )
            }
        },
    )
    AgentScreen(viewModel = model, onBack = onBack, clipboard = clipboard, modifier = Modifier.fillMaxSize())
}

/**
 * The Space detail's view model for one space, built from the app's container and keyed by the space, so each space keeps its own.
 *
 * @param machineId the machine the space lives on.
 * @param spaceId the space.
 * @return the view model.
 */
@Composable
private fun spaceDetailModel(machineId: String, spaceId: String): SpaceDetailViewModel {
    val container = LocalAppContainer.current
    return viewModel(
        key = Routes.space(machineId, spaceId),
        factory = viewModelFactory {
            initializer {
                SpaceDetailViewModel(
                    machineId = machineId,
                    spaceId = spaceId,
                    spaces = container.spaces,
                    agents = container.agents,
                    machines = container.machines,
                    installed = container.installed,
                    pins = container.pins,
                    limits = container.limits,
                )
            }
        },
    )
}

/** Settings, with its view model built from the app's container and this build's switches. */
@Composable
private fun SettingsRoute() {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val model: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    settings = container.settings,
                    language = AppCompatLanguageApplier,
                    demo = AndroidDemoControl(context),
                    versionName = BuildConfig.VERSION_NAME,
                    updates = container.updates,
                    installer = container.installer,
                )
            }
        },
    )
    SettingsScreen(viewModel = model, modifier = Modifier.fillMaxSize())
}

