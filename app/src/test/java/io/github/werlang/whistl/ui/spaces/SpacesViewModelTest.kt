package io.github.werlang.whistl.ui.spaces

import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.DefaultSettingsRepository
import io.github.werlang.whistl.data.ErrorKind
import io.github.werlang.whistl.data.FolderResolution
import io.github.werlang.whistl.data.MachineAgent
import io.github.werlang.whistl.data.MachineSpaces
import io.github.werlang.whistl.data.SpaceRecord
import io.github.werlang.whistl.data.SpaceResult
import io.github.werlang.whistl.data.SpaceSortMode
import io.github.werlang.whistl.data.SpacesRepository
import io.github.werlang.whistl.data.UnresolvableReason
import io.github.werlang.whistl.domain.Agent
import io.github.werlang.whistl.domain.AgentStatus
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.Machine
import io.github.werlang.whistl.domain.Terminal
import io.github.werlang.whistl.domain.TerminalState
import io.github.werlang.whistl.support.FakeLinePipe
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.support.InMemorySettingsStore
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.ScriptedMachines
import io.github.werlang.whistl.support.StaticAgents
import io.github.werlang.whistl.support.StaticSpaces
import io.github.werlang.whistl.support.clientWith
import io.github.werlang.whistl.support.eventLine
import io.github.werlang.whistl.support.requestIdOf
import io.github.werlang.whistl.support.terminalJson
import io.github.werlang.whistl.support.testHello
import io.github.werlang.whistl.support.withId
import io.github.werlang.whistl.ui.machines.MachineAddress
import io.github.werlang.whistl.ui.machines.MachineIssue
import io.github.werlang.whistl.ui.machines.MachineStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Base64
import java.util.Locale

/**
 * The Spaces screen (SPEC §2.2, phase 4b r2): grouping, the repository's order, the waiting badge, the offline and unresolved
 * rows, the move and pin rules, rename and close, and New space (off while no machine is connected). The order, create,
 * rename, move and close tests run on the real repositories ([RepoStack]); the state tests use fixed spaces.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpacesViewModelTest {

    private val settings = DefaultSettingsRepository(InMemorySettingsStore())
    private val clock = Clock { 0L }

    @get:Rule
    val main = MainDispatcherRule()

    /**
     * A terminal, with the fields the screens read.
     *
     * @param address its address.
     * @param status its status.
     * @param state live or finished.
     * @param labels its labels.
     * @return the terminal.
     */
    private fun terminal(
        address: String,
        status: AgentStatus?,
        state: TerminalState = TerminalState.Live,
        labels: Map<String, String> = emptyMap(),
    ): Terminal = Terminal(
        address = address,
        name = address,
        argv = listOf("sh"),
        cwd = null,
        labels = labels,
        state = state,
        status = status,
        turn = 0,
        exitCode = null,
        createdMs = null,
        finishedMs = null,
        title = null,
        pid = null,
        signal = null,
        reason = null,
        keep = false,
    )

    /**
     * One machine's group over the given spaces.
     *
     * @param spaces the spaces, in display order.
     * @param offline whether the machine is offline.
     * @param resolutions the folder resolutions by space id.
     * @return the group.
     */
    private fun group(
        spaces: List<SpaceRecord>,
        offline: Boolean = false,
        resolutions: Map<String, FolderResolution> = emptyMap(),
    ): MachineSpaces = MachineSpaces(machineId = MACHINE, offline = offline, spaces = spaces, resolutions = resolutions)

    /** A space record with the given name, pin state and order. */
    private fun space(id: String, name: String, pinned: Boolean = false, order: Int = 0): SpaceRecord =
        SpaceRecord(id = id, name = name, folder = "~/$name", pinned = pinned, order = order)

    /** The machine `m1`. */
    private fun machine(): Machine = Machine(id = MACHINE, name = "build", host = "build.lan", port = 22, user = "ci")

    /** One machine, connected, in a fixed list of machines. */
    private fun machines(): ScriptedMachines {
        val machines = ScriptedMachines()
        machines.put(machine(), ConnectionState.Connected(testHello()))
        return machines
    }

    /** The rows of the first group, by name. */
    private fun rowNames(vm: SpacesViewModel): List<String> = vm.state.value.groups.first().rows.map { it.name }

    /**
     * Pinned spaces come first, then the user's order: a repository-level order, shown as the repository gives it. The names
     * are fixed, so breaking the ordering (in `sortSpaces` or in grouping) fails this test.
     */
    @Test
    fun pinnedSpacesComeFirstThenTheUserOrder() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()
        val ids = listOf("one", "two", "three", "four").map { name ->
            (stack.spaces.create(machine, "~/$name", name) as SpaceResult.Done).spaceId
        }
        stack.spaces.setPinned(machine, ids[0], pinned = true)
        stack.spaces.setPinned(machine, ids[2], pinned = true)
        runCurrent()

        assertEquals(listOf("one", "three", "two", "four"), rowNames(vm))
        assertEquals(listOf(true, true, false, false), vm.state.value.groups.first().rows.map { it.pinned })
    }

    /** Manual mode keeps the repository's order, even when the test supplies rows in an unusual order. */
    @Test
    fun theViewModelDoesNotResortTheRepositoryOrder() {
        val spaces = StaticSpaces(
            listOf(group(listOf(space("b", "beta", pinned = false, order = 1), space("a", "alpha", pinned = true, order = 0)))),
        )
        val vm = SpacesViewModel(spaces, StaticAgents(), machines(), settings = settings, clock = clock)

        assertEquals(listOf("beta", "alpha"), rowNames(vm))
    }

    /** Alphabetical sorting is local to each machine and masks move actions until Manual returns. */
    @Test
    fun sortedRowsAndMenusNeverOfferMoves() {
        val manual = listOf(space("p", "Zulu", pinned = true), space("a", "Ábaco"), space("b", "ábaco"))
        val another = machine().copy(id = "another")
        val repo = machines().apply { put(another, ConnectionState.Connected(testHello())) }
        val source = StaticSpaces(listOf(group(manual), group(manual.reversed()).copy(machineId = another.id)))
        val vm = SpacesViewModel(source, StaticAgents(), repo, settings = settings, clock = clock)
        vm.openMenu(MACHINE, "a")
        assertTrue(vm.state.value.menu!!.canMoveDown)

        vm.setSortLocale(Locale.forLanguageTag("pt-BR"))
        vm.setSortMode(SpaceSortMode.Name)
        assertEquals(listOf("Ábaco", "ábaco", "Zulu"), rowNames(vm))
        assertEquals(listOf("ábaco", "Ábaco", "Zulu"), vm.state.value.groups[1].rows.map { it.name })
        assertTrue(vm.state.value.groups.flatMap { it.rows }.none { it.canMoveUp || it.canMoveDown })
        assertFalse(vm.state.value.menu!!.canMoveDown)
        vm.moveDown()

        vm.setPinnedFirst(true)
        assertEquals(listOf("Zulu", "Ábaco", "ábaco"), rowNames(vm))
        vm.setSortMode(SpaceSortMode.Manual)
        assertEquals(manual.map { it.name }, rowNames(vm))
        assertTrue(vm.state.value.menu!!.canMoveDown)
        assertFalse(vm.state.value.menu!!.canMoveUp)
        assertEquals(manual, source.groups().value[0].spaces)
    }

    /** Priority and recency use the maximum across the visible agents belonging to each machine's space. */
    @Test
    fun priorityAndActivityUseTheMaximumAgentValueWithinEachSpace() {
        val empty = space("empty", "Empty")
        val idle = space("idle", "Idle")
        val done = space("done", "Done")
        val blocked = space("blocked", "Blocked")
        val working = space("working", "Working")
        fun agent(space: SpaceRecord, status: AgentStatus, ms: Long, machineId: String = MACHINE): MachineAgent =
            MachineAgent(machineId, Agent(terminal("t${status.name}$ms", status)), space, updatedMs = ms)
        val agents = listOf(
            agent(idle, AgentStatus.Idle, 1),
            agent(done, AgentStatus.Done, 4),
            agent(blocked, AgentStatus.Working, 0),
            agent(blocked, AgentStatus.Blocked, 2),
            agent(working, AgentStatus.Working, 4),
            agent(working, AgentStatus.Error, 3),
            agent(empty, AgentStatus.Blocked, 42, machineId = "another"),
        )
        val manual = listOf(empty, idle, done, blocked, working)
        val vm = SpacesViewModel(StaticSpaces(listOf(group(manual))), StaticAgents(agents), machines(), settings = settings, clock = clock)

        vm.setSortMode(SpaceSortMode.Priority)
        assertEquals(listOf("Blocked", "Idle", "Done", "Empty", "Working"), rowNames(vm))
        vm.setSortMode(SpaceSortMode.Activity)
        assertEquals(listOf("Done", "Working", "Blocked", "Idle", "Empty"), rowNames(vm))
    }

    /** The production view model only probes visible Git-mode machines and keeps blank spaces out of the RPC. */
    @Test
    fun gitSortProbesOnlyWhenVisibleAndReusesOneBatchAcrossBothGitModes() = runTest {
        val response = Fixtures.load("exec_installed.json").response
        val counts = Base64.getEncoder().encodeToString("clean\t0\t4\ndirty\t3\t0\n".toByteArray())
        val result = JsonObject(response.getValue("result").jsonObject + ("stdout" to JsonPrimitive(counts)))
        val pipe = FakeLinePipe { request -> push(withId(JsonObject(response + ("result" to result)), requestIdOf(request))) }
        val repo = machines().apply {
            put(machine().copy(id = "offline"), ConnectionState.Offline)
            leaseClient = clientWith(command = pipe)
        }
        val clean = space("clean", "Clean")
        val dirty = space("dirty", "Dirty")
        val blank = space("blank", "Blank").copy(folder = "")
        val groups = listOf(group(listOf(blank, clean, dirty)), group(listOf(clean), offline = true).copy(machineId = "offline"))
        val vm = SpacesViewModel(StaticSpaces(groups), StaticAgents(), repo, settings = settings, clock = clock)
        vm.enterScreen()
        runCurrent()
        assertTrue(pipe.written.isEmpty())
        vm.leaveScreen()
        vm.setSortMode(SpaceSortMode.Dirty)
        runCurrent()
        assertTrue(pipe.written.isEmpty())

        vm.enterScreen()
        runCurrent()
        assertEquals(listOf("Dirty", "Blank", "Clean"), rowNames(vm))
        val request = Json.parseToJsonElement(pipe.written.single()).jsonObject
        assertEquals("machine.exec", request.getValue("method").jsonPrimitive.content)
        val params = request.getValue("params").jsonObject
        assertEquals("9.0", params.getValue("timeout").jsonPrimitive.content)
        assertEquals(
            listOf("clean", "~/Clean", "dirty", "~/Dirty"),
            params.getValue("argv").jsonArray.drop(4).map { it.jsonPrimitive.content },
        )

        vm.setSortMode(SpaceSortMode.Unpushed)
        vm.refreshGit()
        runCurrent()
        assertEquals(listOf("Clean", "Blank", "Dirty"), rowNames(vm))
        assertEquals(1, pipe.written.size)
        vm.leaveScreen()
    }

    /** Each machine is one group, in machine order, with the machine's name and address. */
    @Test
    fun eachMachineIsOneGroupWithItsNameAndAddress() {
        val spaces = StaticSpaces(listOf(group(listOf(space("a", "alpha")))))
        val vm = SpacesViewModel(spaces, StaticAgents(), machines(), settings = settings, clock = clock)

        val group = vm.state.value.groups.single()
        assertEquals("build", group.name)
        assertEquals(MachineAddress("ci", "build.lan", 22), group.address)
        assertFalse(group.offline)
    }

    /**
     * A group and a New space choice carry the machine's real connection status and, for an error, its issue: the screens
     * name the same state the Machines list does, not a generic "offline" for every state. A second, connected machine is
     * added for the states that are not connected, because New space only opens while one is.
     */
    @Test
    fun aGroupAndAChoiceCarryTheMachinesRealStatusAndIssue() {
        val cases = listOf(
            ConnectionState.Connected(testHello()) to (MachineStatus.Connected to null),
            ConnectionState.Connecting to (MachineStatus.Connecting to null),
            ConnectionState.Offline to (MachineStatus.Offline to null),
            ConnectionState.Error(ErrorKind.AuthFailed) to (MachineStatus.Error to MachineIssue.LoginRefused),
            ConnectionState.HostKeyUnknown("ssh-ed25519", "SHA256:new") to
                (MachineStatus.Error to MachineIssue.HostKeyToConfirm),
        )
        cases.forEach { (connection, expected) ->
            val machines = ScriptedMachines()
            machines.put(machine(), connection)
            if (connection !is ConnectionState.Connected) {
                machines.put(
                    Machine(id = "m2", name = "keep", host = "keep.lan", port = 22, user = "ci"),
                    ConnectionState.Connected(testHello()),
                )
            }
            val vm = SpacesViewModel(
                StaticSpaces(listOf(group(emptyList(), offline = connection !is ConnectionState.Connected))),
                StaticAgents(),
                machines,
                settings = settings,
            clock = clock,
            )

            vm.openNewSpace()
            val groupUi = vm.state.value.groups.single()
            val choice = vm.state.value.newSpace?.machines?.first { it.id == MACHINE }

            assertEquals("group status for $connection", expected.first, groupUi.machineStatus)
            assertEquals("group issue for $connection", expected.second, groupUi.machineIssue)
            assertEquals("choice status for $connection", expected.first, choice?.status)
            assertEquals("choice issue for $connection", expected.second, choice?.issue)
        }
    }

    /** A space's waiting badge counts the agents of that space that wait for the user, and no other space's. */
    @Test
    fun theWaitingBadgeCountsTheBlockedAgentsOfItsSpace() {
        val web = space("web", "web")
        val docs = space("docs", "docs", order = 1)
        val blocked = MachineAgent(MACHINE, Agent(terminal("t-1", AgentStatus.Blocked, labels = mapOf(Agent.SPACE_LABEL to "web"))), web)
        val working = MachineAgent(MACHINE, Agent(terminal("t-2", AgentStatus.Working, labels = mapOf(Agent.SPACE_LABEL to "docs"))), docs)
        val vm = SpacesViewModel(StaticSpaces(listOf(group(listOf(web, docs)))), StaticAgents(listOf(blocked, working)), machines(), settings = settings, clock = clock)

        val rows = vm.state.value.groups.single().rows.associateBy { it.name }
        assertEquals(1, rows.getValue("web").waitingCount)
        assertEquals(0, rows.getValue("docs").waitingCount)
        assertEquals(listOf(AgentDot(AgentStatus.Blocked, live = true, waiting = true, name = "t-1")), rows.getValue("web").agents)
    }

    /** A finished blocked agent is not waiting for the user: it has no badge. */
    @Test
    fun aFinishedBlockedAgentDoesNotCountAsWaiting() {
        val web = space("web", "web")
        val finished = MachineAgent(
            MACHINE,
            Agent(terminal("t-1", AgentStatus.Blocked, state = TerminalState.Finished, labels = mapOf(Agent.SPACE_LABEL to "web"))),
            web,
        )
        val vm = SpacesViewModel(StaticSpaces(listOf(group(listOf(web)))), StaticAgents(listOf(finished)), machines(), settings = settings, clock = clock)

        assertEquals(0, vm.state.value.groups.single().rows.single().waitingCount)
    }

    /** An offline machine's group is marked offline, and each of its rows is dimmed. */
    @Test
    fun anOfflineGroupIsDimmedAndSaysSo() {
        val vm = SpacesViewModel(
            StaticSpaces(listOf(group(listOf(space("a", "alpha")), offline = true))),
            StaticAgents(),
            machines(),
            settings = settings,
            clock = clock,
        )

        val group = vm.state.value.groups.single()
        assertTrue(group.offline)
        assertTrue(group.rows.single().dimmed)
    }

    /** A row shows its folder's typed reason when the folder is unavailable, and says it is not checked when it is not. */
    @Test
    fun aRowShowsItsFolderStateNeverANameInstead() {
        val resolutions = mapOf("a" to FolderResolution.Unresolvable(UnresolvableReason.NotFound), "b" to FolderResolution.Resolved("/home/ci/b"))
        val vm = SpacesViewModel(
            StaticSpaces(listOf(group(listOf(space("a", "alpha"), space("b", "beta"), space("c", "gamma")), resolutions = resolutions))),
            StaticAgents(),
            machines(),
            settings = settings,
            clock = clock,
        )

        val rows = vm.state.value.groups.single().rows.associateBy { it.name }
        assertEquals(FolderState.Unavailable(UnresolvableReason.NotFound), rows.getValue("alpha").folderState)
        assertEquals(FolderState.Resolved, rows.getValue("beta").folderState)
        assertEquals(FolderState.NotChecked, rows.getValue("gamma").folderState)
    }

    /**
     * A folder with a line break or a NUL is [UnresolvableReason.Invalid]: its row shows that reason, and the reason has its own
     * text (phase 6 P0-9).
     */
    @Test
    fun anInvalidFolderRowShowsItsReason() {
        val resolutions = mapOf("a" to FolderResolution.Unresolvable(UnresolvableReason.Invalid))
        val vm = SpacesViewModel(
            StaticSpaces(listOf(group(listOf(space("a", "alpha")), resolutions = resolutions))),
            StaticAgents(),
            machines(),
            settings = settings,
            clock = clock,
        )

        val row = vm.state.value.groups.single().rows.single()
        assertEquals(FolderState.Unavailable(UnresolvableReason.Invalid), row.folderState)
        assertEquals(R.string.space_unresolved_invalid, unresolvedTextRes(UnresolvableReason.Invalid))
    }

    /**
     * The move rule stops at the edges of the pin section: a neighbour counts only in the same pin section. Pinned rows move
     * among themselves, and unpinned rows among themselves.
     */
    @Test
    fun moveRulesStopAtTheEdgesOfThePinSection() {
        val rows = listOf(
            space("p1", "p1", pinned = true, order = 0),
            space("p2", "p2", pinned = true, order = 1),
            space("u1", "u1", pinned = false, order = 2),
            space("u2", "u2", pinned = false, order = 3),
        )

        assertEquals(
            listOf(false to true, true to false, false to true, true to false),
            moveRules(rows),
        )
    }

    /** Move up and down change the order inside the pin section; at an edge nothing moves. */
    @Test
    fun moveUpAndDownChangeTheOrderAndNothingMovesAtTheEdge() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()
        val ids = listOf("a", "b", "c").map { name -> (stack.spaces.create(machine, "~/$name", name) as SpaceResult.Done).spaceId }
        runCurrent()
        assertEquals(listOf("a", "b", "c"), rowNames(vm))

        vm.openMenu(machine, ids[1])
        vm.moveUp()
        runCurrent()
        assertEquals(listOf("b", "a", "c"), rowNames(vm))

        vm.openMenu(machine, ids[1])
        assertFalse("b is now the first row", vm.state.value.groups.first().rows.first().canMoveUp)
        vm.moveUp()
        runCurrent()
        assertEquals("nothing moves at the edge", listOf("b", "a", "c"), rowNames(vm))

        vm.openMenu(machine, ids[2])
        assertFalse("c is the last row", vm.state.value.menu!!.canMoveDown)
        vm.moveDown()
        runCurrent()
        assertEquals("nothing moves at the edge", listOf("b", "a", "c"), rowNames(vm))
    }

    /** A rename with an empty name shows its problem under the field and writes nothing; a valid name is saved. */
    @Test
    fun renameValidatesTheNameBeforeSaving() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()
        val id = (stack.spaces.create(machine, "~/web", "web") as SpaceResult.Done).spaceId
        runCurrent()

        vm.openMenu(machine, id)
        vm.askRename()
        vm.editRename("")
        vm.confirmRename()
        runCurrent()
        assertEquals(SpaceProblem.NameEmpty, vm.state.value.rename?.problem)
        assertEquals("web", rowNames(vm).single())

        vm.editRename("web-app")
        vm.confirmRename()
        runCurrent()
        assertNull(vm.state.value.rename)
        assertEquals(listOf("web-app"), rowNames(vm))
    }

    /**
     * Close space asks first, and the confirmation counts the live agents of the space; confirming stops them and removes the
     * space.
     */
    @Test
    fun closeCountsTheSpaceAgentsAndConfirmingStopsThemAndRemovesTheSpace() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val id = (stack.spaces.create(machine, "~/web", "web") as SpaceResult.Done).spaceId
        // A live agent in the space: the events channel announces it, and the core lists it when the close looks for it.
        val agent = terminalJson("t-1", status = "working", labels = mapOf("whistl.space" to id))
        stack.pushEvent(eventLine("created", "t-1", 2, agent))
        stack.core.terminals += agent
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()

        vm.openMenu(machine, id)
        vm.askClose()
        runCurrent()
        assertEquals("one live agent is counted", 1, vm.state.value.close?.agentCount)

        vm.confirmClose()
        runCurrent()

        assertEquals("the agent was stopped", listOf("t-1"), stack.core.killed)
        assertNull(vm.state.value.close)
        assertTrue("the space left the list", vm.state.value.groups.single().rows.isEmpty())
    }

    /** New space: the first machine is the default, and the name placeholder is the folder's last segment as it is typed. */
    @Test
    fun newSpaceDefaultsToTheFirstMachineAndTheFolderLastSegment() {
        val vm = SpacesViewModel(StaticSpaces(emptyList()), StaticAgents(), machines(), settings = settings, clock = clock)

        vm.openNewSpace()
        assertEquals(MACHINE, vm.state.value.newSpace?.selectedId)
        assertEquals("~", vm.state.value.newSpace?.defaultName)

        vm.editFolder("~/code/web-app")
        assertEquals("web-app", vm.state.value.newSpace?.defaultName)
    }

    /** A blank folder is `~`, and a blank name takes the folder's last segment, as the repository defines them. */
    @Test
    fun aBlankFolderAndNameUseTheDefaults() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()

        vm.openNewSpace()
        vm.createSpace()
        runCurrent()

        assertNull("the sheet closed on success", vm.state.value.newSpace)
        val created = vm.state.value.groups.single().rows.single()
        assertEquals("~", created.folder)
        assertEquals("the folder's last segment", "~", created.name)
        assertEquals(machine, created.machineId)
    }

    /** A folder with a line break is rejected under the folder field, and nothing is created. */
    @Test
    fun aFolderWithALineBreakIsRejectedUnderTheFolder() = runTest {
        val stack = RepoStack(this)
        stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()

        vm.openNewSpace()
        vm.editFolder("~/a\nb")
        vm.createSpace()
        runCurrent()

        assertEquals(SpaceProblem.FolderBad, vm.state.value.newSpace?.folderProblem)
        assertTrue(vm.state.value.groups.single().rows.isEmpty())
    }

    /** A name longer than the limit is rejected under the name field. */
    @Test
    fun aTooLongNameIsRejectedUnderTheName() = runTest {
        val stack = RepoStack(this)
        stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(stack.spaces, stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()

        vm.openNewSpace()
        vm.editName("n".repeat(65))
        vm.createSpace()
        runCurrent()

        assertEquals(SpaceProblem.NameTooLong, vm.state.value.newSpace?.nameProblem)
    }

    /** A machine that is offline cannot take a new space: the sheet says so. */
    @Test
    fun aNewSpaceOnAnOfflineMachineSaysSo() {
        val vm = SpacesViewModel(StaticSpaces(emptyList()), StaticAgents(), machines(), settings = settings, clock = clock)

        vm.openNewSpace()
        vm.createSpace()

        assertTrue(vm.state.value.newSpace?.machineOffline == true)
    }

    /**
     * With no machine at all, the screen has no rows and New space is off: no sheet opens, because there is nothing to create a
     * space on.
     */
    @Test
    fun withNoMachineThereAreNoRowsAndNewSpaceIsOff() {
        val vm = SpacesViewModel(StaticSpaces(emptyList()), StaticAgents(), ScriptedMachines(), settings = settings, clock = clock)

        vm.openNewSpace()

        assertFalse(vm.state.value.hasMachines)
        assertFalse("no machine is connected", vm.state.value.hasConnectedMachine)
        assertTrue(vm.state.value.isEmpty)
        assertNull("no sheet without a machine", vm.state.value.newSpace)
    }

    /** New space is off when every added machine is offline, and opens no sheet. */
    @Test
    fun newSpaceIsOffWhenEveryMachineIsOffline() {
        val repo = ScriptedMachines()
        repo.put(machine(), ConnectionState.Offline)
        val vm = SpacesViewModel(StaticSpaces(emptyList()), StaticAgents(), repo, settings = settings, clock = clock)

        assertTrue("the machine is still listed", vm.state.value.hasMachines)
        assertFalse(vm.state.value.hasConnectedMachine)

        vm.openNewSpace()

        assertNull("no sheet on an offline machine", vm.state.value.newSpace)
    }

    /** One connected machine among offline ones is enough: New space opens, with a connected machine as its default. */
    @Test
    fun newSpaceIsOnWhenOneMachineIsConnected() {
        val repo = machines()
        repo.put(Machine(id = "m2", name = "off", host = "off.lan", port = 22, user = "ci"), ConnectionState.Offline)
        val vm = SpacesViewModel(StaticSpaces(emptyList()), StaticAgents(), repo, settings = settings, clock = clock)

        assertTrue(vm.state.value.hasConnectedMachine)

        vm.openNewSpace()

        assertEquals(MACHINE, vm.state.value.newSpace?.selectedId)
    }

    /** A machine with no spaces is an empty list on a machine that exists. */
    @Test
    fun aMachineWithNoSpacesIsEmptyButStillListed() {
        val vm = SpacesViewModel(StaticSpaces(listOf(group(emptyList()))), StaticAgents(), machines(), settings = settings, clock = clock)

        assertTrue(vm.state.value.hasMachines)
        assertTrue(vm.state.value.isEmpty)
        assertEquals(1, vm.state.value.groups.size)
    }

    /** The row menu of an offline machine's space has its edits off, so no sheet opens for them. */
    @Test
    fun theMenuOfAnOfflineSpaceHasItsEditsOff() {
        val vm = SpacesViewModel(
            StaticSpaces(listOf(group(listOf(space("a", "alpha")), offline = true))),
            StaticAgents(),
            machines(),
            settings = settings,
            clock = clock,
        )

        vm.openMenu(MACHINE, "a")
        assertTrue(vm.state.value.menu?.offline == true)
        vm.askRename()
        assertNull(vm.state.value.rename)
        vm.askClose()
        assertNull(vm.state.value.close)
    }

    private companion object {
        const val MACHINE = "m1"
    }

    /** A spaces repository that answers every create with [result] and otherwise delegates to [base]. */
    private class CreateAnswers(private val base: SpacesRepository, private val result: SpaceResult) : SpacesRepository by base {
        override suspend fun create(machineId: String, folder: String, name: String): SpaceResult = result
    }

    /** A spaces repository that answers every rename with [result] and otherwise delegates to [base]. */
    private class RenameAnswers(private val base: SpacesRepository, private val result: SpaceResult) : SpacesRepository by base {
        override suspend fun rename(machineId: String, spaceId: String, name: String): SpaceResult = result
    }

    /**
     * A New space sheet whose machine is no longer there says so, and stays open (phase 7 r6, row 14). Before this the create
     * returned without a word.
     */
    @Test
    fun aNewSpaceWhoseMachineIsGoneSaysSoAndStaysOpen() = runTest {
        val stack = RepoStack(this)
        stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(CreateAnswers(stack.spaces, SpaceResult.UnknownSpace("sp_gone")), stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()

        vm.openNewSpace()
        vm.createSpace()
        runCurrent()

        assertTrue(vm.state.value.newSpace?.machineMissing == true)
    }

    /**
     * P7R8 item 5: a machine that was removed while its New space sheet was open is gone, not offline. The sheet says it is no
     * longer added, and it stays open.
     */
    @Test
    fun aNewSpaceOnAMachineRemovedMeanwhileSaysItIsNoLongerAddedNotOffline() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(CreateAnswers(stack.spaces, SpaceResult.MachineOffline), stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()
        vm.openNewSpace()
        vm.pickMachine(machine)
        stack.machines.remove(machine)
        runCurrent()

        vm.createSpace()
        runCurrent()

        val sheet = vm.state.value.newSpace
        assertTrue("the sheet says the machine is no longer added", sheet?.machineMissing == true)
        assertFalse("the sheet does not say the machine is offline", sheet?.machineOffline == true)
    }

    /** P7R8 item 5 guard: a machine that is still added but cannot be reached is still reported as offline. */
    @Test
    fun aNewSpaceOnAStillAddedOfflineMachineStillSaysOffline() = runTest {
        val stack = RepoStack(this)
        stack.addMachine()
        runCurrent()
        val vm = SpacesViewModel(CreateAnswers(stack.spaces, SpaceResult.MachineOffline), stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()
        vm.openNewSpace()
        vm.pickMachine(stack.machines.machines().value.single().id)

        vm.createSpace()
        runCurrent()

        val sheet = vm.state.value.newSpace
        assertTrue("the sheet says the machine is offline", sheet?.machineOffline == true)
        assertFalse("the sheet does not say the machine is gone", sheet?.machineMissing == true)
    }

    /**
     * A rename refused because the machine went offline shows why under the field and keeps the sheet open, so the user can
     * cancel (phase 7 r6, row 14). Before this the refusal closed nothing and said nothing.
     */
    @Test
    fun aRenameOnAnOfflineMachineSaysSoAndStaysOpen() = runTest {
        val stack = RepoStack(this)
        val machine = stack.addMachine()
        runCurrent()
        val id = (stack.spaces.create(machine, "~/web", "web") as SpaceResult.Done).spaceId
        runCurrent()
        val vm = SpacesViewModel(RenameAnswers(stack.spaces, SpaceResult.MachineOffline), stack.agents, stack.machines, settings = settings, clock = clock)
        runCurrent()

        vm.openMenu(machine, id)
        vm.askRename()
        vm.editRename("web-app")
        vm.confirmRename()
        runCurrent()

        assertTrue(vm.state.value.rename?.machineOffline == true)
        assertEquals(listOf("web"), rowNames(vm))
    }
}
