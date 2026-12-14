package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.DefaultSettingsRepository
import io.github.werlang.whistl.data.MachineModelCatalogRepository
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.ModelCatalogDiscovery
import io.github.werlang.whistl.domain.ModelControl
import io.github.werlang.whistl.domain.ModelSwitchFailure
import io.github.werlang.whistl.domain.ModelSwitchKind
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.support.FakeCoreDoc
import io.github.werlang.whistl.support.FakePins
import io.github.werlang.whistl.support.InMemorySettingsStore
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.dataOf
import io.github.werlang.whistl.support.eventLine
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.foregroundJson
import io.github.werlang.whistl.support.snapshotPipe
import io.github.werlang.whistl.support.terminalJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Agent screen's rebuilt model control over the real repositories and the fake core (SPEC §2.5):
 * effort-first popover, drag previews without sending and release applies once and closes, model staging,
 * close-on-apply for single-model / current-model confirmations, no-effort harnesses opening directly on the
 * list, faithful live discovery and honest unavailable state, plus all switch guards.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentModelViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val log = RecordingLog()

    private fun JsonObject.method(): String = getValue("method").jsonPrimitive.content

    private fun JsonObject.params(): JsonObject = getValue("params").jsonObject

    private fun RepoStack.sent(method: String): List<JsonObject> = core.requests.filter { it.method() == method }

    private fun RepoStack.sentTexts(): List<String> =
        sent("terminal.send").map { it.params().getValue("text").jsonPrimitive.content }

    private val claudeDiscoveryPayload: String =
        """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[""" +
            """{"value":"default","displayName":"Default (recommended)","resolvedModel":"claude-sonnet-4-6","description":"Default model","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
            """{"value":"sonnet","displayName":"Claude Sonnet","resolvedModel":"claude-sonnet-4-6","description":"Everyday model","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
            """{"value":"opus","displayName":"Claude Opus","resolvedModel":"claude-opus-4-6","description":"Complex reasoning","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
            """{"value":"haiku","displayName":"Claude Haiku","resolvedModel":"claude-haiku-4-5","description":"Fast replies","supportsEffort":false,"supportedEffortLevels":[]}""" +
            """]}}}"""

    private val fixedClock = Clock { 100_000L }

    /** A live Claude Code terminal with live discovery wired through `machine.exec`. */
    private suspend fun TestScope.openClaude(
        state: String = "live",
        status: String? = null,
        screen: String = "Claude Sonnet · high · 12% context left",
        discoveryReply: FakeCoreDoc.ExecReply = FakeCoreDoc.ExecReply(stdout = claudeDiscoveryPayload),
    ): Triple<RepoStack, AgentViewModel, DefaultSettingsRepository> {
        val terminal = terminalJson(
            "t1",
            state = state,
            status = status,
            foreground = foregroundJson(pid = 42, name = "claude", argv = listOf("claude")),
        )
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = screen
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.CLAUDE_ARGV) discoveryReply else null
        }
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
        h.addMachine()
        runCurrent()
        val settings = DefaultSettingsRepository(InMemorySettingsStore())
        val catalogs = MachineModelCatalogRepository(h.machines, fixedClock)
        val vm = AgentViewModel(
            h.terminals,
            h.agents,
            h.machines,
            settings,
            "m1",
            "t1",
            FakePins(),
            modelCatalogs = catalogs,
        )
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        return Triple(h, vm, settings)
    }

    @Test
    fun openingPickerShowsEffortSliderFirstPositionedAtCurrentEffort() = runTest {
        val (_, vm, _) = openClaude()
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)
        assertEquals("high", vm.state.value.model.detected?.effort)
        assertEquals(ModelCatalogState.Ready, vm.state.value.model.catalogState)

        vm.onOpenModelPicker()
        runCurrent()

        val model = vm.state.value.model
        assertTrue(model.pickerOpen)
        assertFalse("must open on effort slider, not model list", model.listOpen)
        assertEquals(listOf("low", "medium", "high", "max"), model.effortStops())
        assertEquals("high", model.previewEffort())
        assertEquals(ModelControl.sliderValueForEffort(2, 4), model.effortSliderValue, 0.1f)
    }

    @Test
    fun draggingEffortSliderSendsNothingAndReleasingSendsOnceAndCloses() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        runCurrent()

        // Drag through every stop: zero terminal.send calls, popover remains open.
        vm.onEffortSliderDrag(0f)
        vm.onEffortSliderDrag(33f)
        vm.onEffortSliderDrag(67f)
        vm.onEffortSliderDrag(100f)
        runCurrent()

        assertTrue(vm.state.value.model.pickerOpen)
        assertTrue(vm.state.value.model.effortDragging)
        assertEquals("max", vm.state.value.model.previewEffort())
        assertTrue("dragging must never send commands", h.sentTexts().isEmpty())

        // Releasing commits once and closes the popover.
        vm.onEffortSliderRelease()
        runCurrent()

        assertEquals(listOf("/effort max"), h.sentTexts())
        assertFalse(vm.state.value.model.pickerOpen)
        assertFalse(vm.state.value.model.effortDragging)
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)
    }

    @Test
    fun releasingOnTheCurrentEffortStopClosesWithoutSendingAnything() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        runCurrent()

        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()

        assertFalse(vm.state.value.model.pickerOpen)
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun stagingModelFromListReturnsToSliderAndReleaseAppliesBothAndCloses() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        runCurrent()
        assertTrue(vm.state.value.model.listOpen)

        // Pick Opus (which has effort stops): stages it and returns to slider without sending.
        vm.onSelectModel("opus")
        runCurrent()
        assertTrue(vm.state.value.model.pickerOpen)
        assertFalse(vm.state.value.model.listOpen)
        assertEquals("opus", vm.state.value.model.stagedModel?.id)
        assertTrue(h.sentTexts().isEmpty())

        // Opening the list again and pressing Back preserves the staged model.
        vm.onOpenModelList()
        vm.onBackToEffort()
        runCurrent()
        assertFalse(vm.state.value.model.listOpen)
        assertEquals("opus", vm.state.value.model.stagedModel?.id)

        // Drag to Max (nothing sent yet), then release -> applies model + effort and closes.
        vm.onEffortSliderDrag(100f)
        runCurrent()
        assertTrue(h.sentTexts().isEmpty())

        vm.onEffortSliderRelease()
        runCurrent()
        assertFalse(vm.state.value.model.pickerOpen)
        assertNull(vm.state.value.model.stagedModel)
        assertEquals(listOf("/model opus"), h.sentTexts())

        advanceTimeBy(400)
        runCurrent()
        assertEquals(listOf("/model opus", "/effort max"), h.sentTexts())
    }

    @Test
    fun pickingAModelWithoutEffortsOrTheCurrentModelAppliesOrClosesImmediately() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        runCurrent()

        // Picking the already-active model closes without sending a redundant command.
        vm.onSelectModel("sonnet")
        runCurrent()
        assertFalse(vm.state.value.model.pickerOpen)
        assertTrue(h.sentTexts().isEmpty())

        // Picking Haiku (no effort stops) applies immediately and closes.
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("haiku")
        runCurrent()

        assertFalse(vm.state.value.model.pickerOpen)
        assertEquals(listOf("/model haiku"), h.sentTexts())
        val pending = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertEquals("haiku", pending.targetId)
        assertEquals("Claude Haiku", pending.targetLabel)
        assertEquals(ModelSwitchKind.Model, pending.kind)
    }

    @Test
    fun antigravityStagesFamilyAndReleaseSendsSingleVariantCommandAndCloses() = runTest {
        val terminal = terminalJson(
            "t1",
            foreground = foregroundJson(pid = 50, name = "agy", argv = listOf("agy")),
        )
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = "claude-opus-4-6-thinking · ready"
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.ANTIGRAVITY_ARGV) {
                FakeCoreDoc.ExecReply(
                    stdout = "ID\tNAME\n" +
                        "gemini-4-neon-low\tGemini 4 Neon (Low)\n" +
                        "gemini-4-neon-medium\tGemini 4 Neon (Medium)\n" +
                        "gemini-4-neon-high\tGemini 4 Neon (High)\n" +
                        "claude-opus-4-6-thinking\tClaude Opus 4.6 Thinking\n",
                )
            } else {
                null
            }
        }
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
        h.addMachine()
        runCurrent()
        val vm = AgentViewModel(
            h.terminals,
            h.agents,
            h.machines,
            DefaultSettingsRepository(InMemorySettingsStore()),
            "m1",
            "t1",
            FakePins(),
            modelCatalogs = MachineModelCatalogRepository(h.machines, fixedClock),
        )
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()

        // Current model has no effort stops → opens directly on model list, no empty slider!
        vm.onOpenModelPicker()
        runCurrent()
        assertTrue(vm.state.value.model.pickerOpen)
        assertTrue(vm.state.value.model.listOpen)

        // Pick Gemini 4 Neon family → stages and moves to effort slider.
        vm.onSelectModel("gemini-4-neon")
        runCurrent()
        assertFalse(vm.state.value.model.listOpen)
        assertEquals(listOf("low", "medium", "high"), vm.state.value.model.effortStops())

        vm.onEffortSliderDrag(100f)
        runCurrent()
        assertTrue(h.sentTexts().isEmpty())

        vm.onEffortSliderRelease()
        runCurrent()
        assertFalse(vm.state.value.model.pickerOpen)
        assertEquals(listOf("/model gemini-4-neon-high"), h.sentTexts())
    }

    @Test
    fun discoveryFailureShowsHonestUnavailableStateAndOpensListDirectly() = runTest {
        val (_, vm, _) = openClaude(
            screen = "",
            discoveryReply = FakeCoreDoc.ExecReply(code = 127, stdout = "", stderr = "claude: not found"),
        )
        assertEquals(ModelCatalogState.Unavailable, vm.state.value.model.catalogState)
        assertTrue(vm.state.value.model.catalog!!.models.isEmpty())

        vm.onOpenModelPicker()
        runCurrent()

        assertTrue(vm.state.value.model.pickerOpen)
        assertTrue("must open directly on list with no empty slider", vm.state.value.model.listOpen)
        assertEquals(ModelCatalogState.Unavailable, vm.state.value.model.catalogState)
        assertTrue(vm.state.value.model.effortStops().isEmpty())
    }

    @Test
    fun choosingTheHeaderMenuModelEntryPublishesPickerState() = runTest {
        val (_, vm, _) = openClaude()
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)

        vm.onOpenMenu()
        assertTrue(vm.state.value.menuOpen)
        vm.onOpenModelPicker()
        runCurrent()

        assertTrue(vm.state.value.model.pickerOpen)
        assertFalse(vm.state.value.menuOpen)
    }

    @Test
    fun aSecondSelectionWhilePendingSendsNothingElse() = runTest {
        val (h, vm, _) = openClaude()
        vm.onSelectModel("haiku")
        vm.onSelectModel("opus")
        vm.onSelectModel("sonnet")
        runCurrent()

        assertEquals(listOf("/model haiku"), h.sentTexts())
    }

    @Test
    fun aMatchingFooterConfirmsThePendingSwitchAndFlashesTheLabel() = runTest {
        val (h, vm, _) = openClaude()
        vm.onSelectModel("haiku")
        runCurrent()
        assertEquals(1, h.sent("terminal.send").size)
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        h.connector.streams.last().send("\r\nModel set to haiku\r\n".toByteArray(Charsets.UTF_8))
        advanceTimeBy(100)
        runCurrent()

        assertTrue(
            "the confirmation did not reach the terminal frame",
            vm.state.value.frame.plainText().contains("Model set to haiku"),
        )
        val phase = vm.state.value.model.phase
        assertTrue("phase type ${phase::class.simpleName}", phase is ModelSwitchPhase.Confirmed)
        val confirmed = phase as ModelSwitchPhase.Confirmed
        assertEquals("haiku", confirmed.detected.id)
        assertEquals("haiku", vm.state.value.model.detected?.id)
        assertEquals("Claude Haiku", (vm.state.value.model.flash as ModelFlash.ModelSet).label)
    }

    @Test
    fun aFooterTheDialogCoveredKeepsTheLastDetectedModel() = runTest {
        val (h, vm, _) = openClaude()
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)

        h.connector.streams.last().send("\u001b[2J\u001b[HA dialog\r\nwith some text\r\n".toByteArray())
        advanceTimeBy(100)
        runCurrent()
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)
    }

    @Test
    fun aNewForegroundPidClearsTheRememberedModel() = runTest {
        val (h, vm, _) = openClaude()
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)

        h.pushEvent(
            eventLine(
                "foreground",
                "t1",
                2,
                dataOf("foreground" to foregroundJson(pid = 99, name = "claude", argv = listOf("claude"))),
            ),
        )
        runCurrent()

        assertEquals(null, vm.state.value.model.detected)
    }

    @Test
    fun anUnconfirmedSwitchSettlesAfterTheSixSecondWindow() = runTest {
        val (_, vm, _) = openClaude(screen = "")
        vm.onSelectModel("haiku")
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        advanceTimeBy(ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS + 1)
        runCurrent()

        assertEquals(ModelSwitchPhase.SentUnverified, vm.state.value.model.phase)
        assertEquals("Claude Haiku", vm.state.value.model.chosen?.label)
    }

    @Test
    fun aRefusedSendFailsCleanlyWithTheExistingNotice() = runTest {
        val (h, vm, _) = openClaude()

        h.core.terminals[0] = terminalJson(
            "t1",
            status = "blocked",
            foreground = foregroundJson(pid = 42, name = "claude", argv = listOf("claude")),
        )
        vm.onSelectModel("haiku")
        advanceTimeBy(1_000)
        runCurrent()

        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals("Claude Haiku", failed.targetLabel)
        assertEquals(ModelSwitchFailure.Blocked, failed.failure)
        assertEquals(AgentNotice.Blocked, vm.state.value.notice)
        assertEquals(1, h.sent("terminal.send").size)
    }

    @Test
    fun anEffortStopTapSendsItsOwnCommandAndConfirmsOnAFooter() = runTest {
        val (h, vm, _) = openClaude(screen = "Claude Sonnet · medium · 12% context left")
        vm.onOpenModelPicker()
        vm.onSelectEffortStop(2) // high
        runCurrent()

        assertEquals(listOf("/effort high"), h.sentTexts())
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        h.connector.streams.last().send("\r\nModel set to sonnet\r\n".toByteArray(Charsets.UTF_8))
        advanceTimeBy(100)
        runCurrent()

        val flash = vm.state.value.model.flash
        assertEquals("high", (flash as ModelFlash.EffortSet).label)
    }

    @Test
    fun anEffortSwitchWithoutAKnownModelLeavesTheStateReadable() = runTest {
        val (h, vm, _) = openClaude(screen = "")
        assertEquals(null, vm.state.value.model.detected)

        vm.onOpenModelPicker()
        vm.onSelectEffortStop(2) // high
        advanceTimeBy(100)
        runCurrent()

        assertEquals(listOf("/effort high"), h.sentTexts())
        val afterSend = vm.state.value.model.chosen
        assertTrue(afterSend == null || afterSend.label.isNotBlank())

        advanceTimeBy(ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS + 1)
        runCurrent()
        assertEquals(ModelSwitchPhase.SentUnverified, vm.state.value.model.phase)
    }

    @Test
    fun theModelPickerAndActionSheetAreMutuallyExclusive() = runTest {
        val (_, vm, _) = openClaude()
        vm.onOpenMenu()
        runCurrent()
        assertTrue(vm.state.value.menuOpen)

        vm.onOpenModelPicker()
        runCurrent()

        assertFalse(vm.state.value.menuOpen)
        assertTrue(vm.state.value.model.pickerOpen)
        vm.onOpenModelList()
        vm.onModelSearchChange("sonnet")
        vm.onToggleCustomModel()

        vm.onOpenMenu()
        runCurrent()

        assertTrue(vm.state.value.menuOpen)
        assertFalse(vm.state.value.model.pickerOpen)
        assertFalse(vm.state.value.model.customOpen)

        vm.onOpenModelPicker()
        runCurrent()
        assertEquals("", vm.state.value.model.search)
        vm.onCloseModelPicker()
        runCurrent()
        assertFalse(vm.state.value.model.pickerOpen)
        assertFalse(vm.state.value.menuOpen)
    }

    @Test
    fun theNativePickerReturnsChatToTerminalAndFlashesTheOpenedCommand() = runTest {
        val (_, vm, _) = openClaude()
        vm.onMode(AgentViewMode.Chat)
        runCurrent()
        assertEquals(AgentViewMode.Chat, vm.state.value.mode)

        vm.onOpenNativeModelPicker()
        runCurrent()

        assertEquals(AgentViewMode.Terminal, vm.state.value.mode)
        assertEquals(ModelSwitchPhase.Idle, vm.state.value.model.phase)
        val flash = vm.state.value.model.flash as ModelFlash.PickerOpened
        assertEquals("/model", flash.command)
    }

    @Test
    fun anOfflineMachineDisablesSwitching() = runTest {
        val (h, vm, _) = openClaude()
        assertTrue(vm.state.value.model.canSwitch)

        h.connector.lastSession?.kill()
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(ConnectionState.Offline, h.machines.observe("m1").value)
        assertNotNull(vm.state.value.model.catalog)
        assertFalse(vm.state.value.model.canSwitch)
        vm.onSelectModel("haiku")
        runCurrent()
        assertTrue(h.sent("terminal.send").isEmpty())
    }

    @Test
    fun aFinishedAgentCannotSwitch() = runTest {
        val (h, vm, _) = openClaude(state = "finished")
        assertFalse(vm.state.value.model.canSwitch)
        vm.onSelectModel("haiku")
        runCurrent()
        assertTrue(h.sent("terminal.send").isEmpty())
    }

    @Test
    fun aBlockedAgentCannotSwitch() = runTest {
        val (h, vm, _) = openClaude(status = "blocked")
        assertTrue(vm.state.value.blockedAgent)
        assertFalse(vm.state.value.model.canSwitch)
        vm.onSelectModel("haiku")
        runCurrent()
        assertTrue(h.sent("terminal.send").isEmpty())
    }

    @Test
    fun aCustomIdIsSanitizedBeforeTheSingleCommand() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onToggleCustomModel()
        vm.onCustomModelChange("  company/model-v2  ")
        runCurrent()
        vm.onSubmitCustomModel()
        runCurrent()

        assertEquals(listOf("/model company/model-v2"), h.sentTexts())
        assertFalse(vm.state.value.model.pickerOpen)
    }

    @Test
    fun aPlainShellHasNoCatalogAndNothingToOpen() = runTest {
        val terminal = terminalJson("t1", foreground = foregroundJson(pid = 7, name = "bash", argv = listOf("bash")))
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = "user@host:~$ "
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
        h.addMachine()
        runCurrent()
        val vm = AgentViewModel(
            h.terminals,
            h.agents,
            h.machines,
            DefaultSettingsRepository(InMemorySettingsStore()),
            "m1",
            "t1",
            FakePins(),
        )
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(null, vm.state.value.model.catalog)
        assertFalse(vm.state.value.model.canSwitch)
        vm.onOpenModelPicker()
        runCurrent()
        assertFalse(vm.state.value.model.pickerOpen)
        assertTrue(h.sent("terminal.send").isEmpty())
    }
}
