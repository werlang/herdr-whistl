package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.DefaultSettingsRepository
import io.github.werlang.whistl.domain.ModelSwitchFailure
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.domain.ModelSwitchKind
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Agent screen's model switcher over the real repositories and the fake core (SPEC §2.5): one send, the
 * anti-double-send phase guard, footer confirmation, timeout, failure notices, the disabled states and the native
 * picker's return to Terminal.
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

    /** A live Claude Code terminal with a visible footer, on the connected machine `m1`. */
    private suspend fun TestScope.openClaude(
        state: String = "live",
        status: String? = null,
        screen: String = "Claude Sonnet · 12% context left",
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
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
        h.addMachine()
        runCurrent()
        val settings = DefaultSettingsRepository(InMemorySettingsStore())
        val vm = AgentViewModel(h.terminals, h.agents, h.machines, settings, "m1", "t1", FakePins())
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        return Triple(h, vm, settings)
    }

    @Test
    fun selectingAModelSendsExactlyOneCommandAndNeverUsesMachineExec() = runTest {
        val (h, vm, _) = openClaude()
        val execBefore = h.sent("machine.exec").size
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)

        vm.onOpenModelPicker()
        runCurrent()
        assertTrue(vm.state.value.model.pickerOpen)

        vm.onSelectModel("opus")
        runCurrent()

        val sends = h.sent("terminal.send")
        assertEquals(1, sends.size)
        assertEquals("/model opus", sends.single().params().getValue("text").jsonPrimitive.content)
        assertEquals(execBefore, h.sent("machine.exec").size)
        val pending = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertEquals("opus", pending.targetId)
        assertEquals("Claude Opus", pending.targetLabel)
        assertEquals(ModelSwitchKind.Model, pending.kind)
        assertFalse(vm.state.value.model.pickerOpen)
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
        vm.onSelectModel("opus")
        vm.onSelectModel("haiku")
        vm.onSelectModel("sonnet")
        runCurrent()

        val sends = h.sent("terminal.send")
        assertEquals(1, sends.size)
        assertEquals("/model opus", sends.single().params().getValue("text").jsonPrimitive.content)
    }

    @Test
    fun aMatchingFooterConfirmsThePendingSwitchAndFlashesTheLabel() = runTest {
        val (h, vm, _) = openClaude()
        vm.onSelectModel("opus")
        runCurrent()
        assertEquals(1, h.sent("terminal.send").size)
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        h.connector.streams.last().send("\r\nModel set to opus\r\n".toByteArray(Charsets.UTF_8))
        advanceTimeBy(100)
        runCurrent()

        assertTrue(
            "the confirmation did not reach the terminal frame",
            vm.state.value.frame.plainText().contains("Model set to opus"),
        )
        val phase = vm.state.value.model.phase
        assertTrue("phase type ${phase::class.simpleName}", phase is ModelSwitchPhase.Confirmed)
        val confirmed = phase as ModelSwitchPhase.Confirmed
        assertEquals("opus", confirmed.detected.id)
        assertEquals("opus", vm.state.value.model.detected?.id)
        assertEquals("Claude Opus", (vm.state.value.model.flash as ModelFlash.ModelSet).label)
    }

    @Test
    fun aFooterTheDialogCoveredKeepsTheLastDetectedModel() = runTest {
        val (h, vm, _) = openClaude()
        assertEquals("Claude Sonnet", vm.state.value.model.detected?.label)

        // No footer in the new frame (an overlay, a dialog, a cleared screen), then the same terminal and PID again.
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
        vm.onSelectModel("opus")
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        advanceTimeBy(ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS + 1)
        runCurrent()

        assertEquals(ModelSwitchPhase.SentUnverified, vm.state.value.model.phase)
        assertEquals("Claude Opus", vm.state.value.model.chosen?.label)
    }

    @Test
    fun aRefusedSendFailsCleanlyWithTheExistingNotice() = runTest {
        val (h, vm, _) = openClaude()

        // The core refuses plain text while the screen's last known status is still the old one, so the tap is
        // allowed and the refusal is the send outcome.
        h.core.terminals[0] = terminalJson(
            "t1",
            status = "blocked",
            foreground = foregroundJson(pid = 42, name = "claude", argv = listOf("claude")),
        )
        vm.onSelectModel("opus")
        advanceTimeBy(1_000)
        runCurrent()

        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals("Claude Opus", failed.targetLabel)
        assertEquals(ModelSwitchFailure.Blocked, failed.failure)
        assertEquals(AgentNotice.Blocked, vm.state.value.notice)
        assertEquals(1, h.sent("terminal.send").size)
    }

    @Test
    fun anEffortSwitchSendsItsOwnCommandAndConfirmsOnAFooter() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        vm.onSelectEffort("high")
        runCurrent()

        val sends = h.sent("terminal.send")
        assertEquals(1, sends.size)
        assertEquals("/effort high", sends.single().params().getValue("text").jsonPrimitive.content)
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        h.connector.streams.last().send("\r\nModel set to sonnet\r\n".toByteArray(Charsets.UTF_8))
        advanceTimeBy(100)
        runCurrent()

        val flash = vm.state.value.model.flash
        assertEquals("high", (flash as ModelFlash.EffortSet).label)
    }

    @Test
    fun anEffortSwitchWithoutAKnownModelLeavesTheChipReadable() = runTest {
        val (h, vm, _) = openClaude(screen = "")
        assertEquals(null, vm.state.value.model.detected)

        vm.onSelectEffort("high")
        advanceTimeBy(100)
        runCurrent()

        val sends = h.sent("terminal.send")
        assertEquals(1, sends.size)
        assertEquals("/effort high", sends.single().params().getValue("text").jsonPrimitive.content)
        val afterSend = vm.state.value.model.chosen
        assertTrue(
            "an effort switch with no known model stored an empty chip label",
            afterSend == null || afterSend.label.isNotBlank(),
        )

        advanceTimeBy(ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS + 1)
        runCurrent()
        assertEquals(ModelSwitchPhase.SentUnverified, vm.state.value.model.phase)
        val settled = vm.state.value.model.chosen
        assertTrue(
            "the settled effort switch stored an empty chip label",
            settled == null || settled.label.isNotBlank(),
        )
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
    fun anOfflineMachineKeepsTheChipVisibleButDisabled() = runTest {
        val (h, vm, _) = openClaude()
        assertTrue(vm.state.value.model.canSwitch)

        h.connector.lastSession?.kill()
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(ConnectionState.Offline, h.machines.observe("m1").value)
        assertNotNull(vm.state.value.model.catalog)
        assertFalse(vm.state.value.model.canSwitch)
        vm.onSelectModel("opus")
        runCurrent()
        assertTrue(h.sent("terminal.send").isEmpty())
    }

    @Test
    fun aFinishedAgentKeepsTheChipVisibleButDisabled() = runTest {
        val (h, vm, _) = openClaude(state = "finished")
        assertFalse(vm.state.value.model.canSwitch)
        vm.onSelectModel("opus")
        runCurrent()
        assertTrue(h.sent("terminal.send").isEmpty())
    }

    @Test
    fun aBlockedAgentCannotSwitch() = runTest {
        val (h, vm, _) = openClaude(status = "blocked")
        assertTrue(vm.state.value.blockedAgent)
        assertFalse(vm.state.value.model.canSwitch)
        vm.onSelectModel("opus")
        runCurrent()
        assertTrue(h.sent("terminal.send").isEmpty())
    }

    @Test
    fun aCustomIdIsSanitizedBeforeTheSingleCommand() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        vm.onToggleCustomModel()
        vm.onCustomModelChange("  company/model-v2  ")
        runCurrent()
        vm.onSubmitCustomModel()
        runCurrent()

        assertEquals(
            "/model company/model-v2",
            h.sent("terminal.send").single().params().getValue("text").jsonPrimitive.content,
        )
    }

    @Test
    fun aPlainShellHasNoChipAndNothingToOpen() = runTest {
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
