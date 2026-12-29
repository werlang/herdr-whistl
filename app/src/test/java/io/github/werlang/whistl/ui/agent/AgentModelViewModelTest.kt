package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatHarnessIdentity
import io.github.werlang.whistl.core.chat.ChatPromptIndex
import io.github.werlang.whistl.core.chat.ChatRead
import io.github.werlang.whistl.core.chat.ChatReadStatus
import io.github.werlang.whistl.core.chat.ChatTranscriptReader
import io.github.werlang.whistl.core.chat.ChatTranscriptService
import io.github.werlang.whistl.data.ConnectionState
import io.github.werlang.whistl.data.DefaultSettingsRepository
import io.github.werlang.whistl.data.MachineModelCatalogRepository
import io.github.werlang.whistl.data.ModelCatalogRepository
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.ModelCatalogDiscovery
import io.github.werlang.whistl.domain.ModelControl
import io.github.werlang.whistl.domain.ModelSwitchFailure
import io.github.werlang.whistl.domain.ModelSwitchKind
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.domain.Terminal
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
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

    private fun RepoStack.execArgvs(): List<List<String>> =
        sent("machine.exec").map { request ->
            request.params().getValue("argv").jsonArray.map { it.jsonPrimitive.content }
        }

    private fun RepoStack.openCodeSwitchCalls(): List<List<String>> =
        execArgvs().filter { argv ->
            argv.getOrNull(0) == "opencode" && argv.getOrNull(1) == "api" && argv.getOrNull(4) == "POST"
        }

    private val claudeDiscoveryPayload: String =
        """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[""" +
            """{"value":"default","displayName":"Default (recommended)","resolvedModel":"claude-sonnet-4-6","description":"Default model","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
            """{"value":"sonnet","displayName":"Claude Sonnet","resolvedModel":"claude-sonnet-4-6","description":"Everyday model","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
            """{"value":"opus","displayName":"Claude Opus","resolvedModel":"claude-opus-4-6","description":"Complex reasoning","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
            """{"value":"haiku","displayName":"Claude Haiku","resolvedModel":"claude-haiku-4-5","description":"Fast replies","supportsEffort":false,"supportedEffortLevels":[]}""" +
            """]}}}"""

    private val openCodeModelsPayload: String =
        """{"data":[""" +
            """{"modelID":"deepseek/deepseek-v4.1-flash","providerID":"opencode-go","name":"DeepSeek V4.1 Flash","type":"chat","variants":[{"id":"low"},{"id":"high"},{"id":"max"}]},""" +
            """{"modelID":"deepseek/deepseek-v4.1-flash","providerID":"opencode","name":"DeepSeek V4.1 Flash","type":"chat","variants":[{"id":"low"},{"id":"high"}]},""" +
            """{"modelID":"glm/glm-5","providerID":"opencode-go","name":"GLM 5","type":"chat","variants":[{"id":"low"},{"id":"high"}]},""" +
            """{"modelID":"openrouter/auto","providerID":"openrouter","name":"Auto Router","type":"chat","variants":[{"id":"high"}]},""" +
            """{"modelID":"auto","providerID":"openrouter","name":"Auto Plain","type":"chat","variants":[]},""" +
            """{"modelID":"plain-model","providerID":"opencode-go","name":"Plain Model","type":"chat","variants":[]}""" +
            """]}"""

    private val openCodeProvidersPayload: String =
        """{"data":[{"id":"opencode-go","name":"OpenCode Go"},{"id":"opencode","name":"OpenCode"},{"id":"openrouter","name":"OpenRouter"}]}"""

    private val codexDiscoveryPayload: String =
        """{"jsonrpc":"2.0","id":2,"result":{"data":[""" +
            """{"id":"gpt-5.4","model":"gpt-5.4","displayName":"GPT-5.4","defaultReasoningEffort":"medium","supportedReasoningEfforts":[{"reasoningEffort":"low"},{"reasoningEffort":"medium"},{"reasoningEffort":"high"},{"reasoningEffort":"xhigh"}]}""" +
            """]}}"""

    private val fixedClock = Clock { 100_000L }

    /** Delegates discovery to the real repository and lets a test hold or refuse an OpenCode API switch. */
    private class GatedCatalogs(
        private val base: ModelCatalogRepository,
        val switchGate: CompletableDeferred<Unit> = CompletableDeferred(),
    ) : ModelCatalogRepository by base {
        var switchAccepted: Boolean = true
        val switches = mutableListOf<List<String>>()

        override suspend fun switchOpenCodeModel(
            machineId: String,
            sessionId: String,
            modelId: String,
            providerId: String,
            variant: String,
        ): Boolean {
            switches += listOf(machineId, sessionId, modelId, providerId, variant)
            switchGate.await()
            return switchAccepted && base.switchOpenCodeModel(machineId, sessionId, modelId, providerId, variant)
        }
    }

    /** A fake OpenCode transcript seam returning a scripted read and counting reader use. */
    private class FakeOpenCodeChat(
        var status: ChatReadStatus = ChatReadStatus.Ready,
        var sessionId: String? = "ses_abc123",
    ) : ChatTranscriptService {
        var opens = 0
        var refreshes = 0
        val refreshesByReader = mutableListOf<Int>()
        var onRefresh: (suspend () -> ChatRead)? = null

        override fun identify(terminal: Terminal): ChatHarnessIdentity =
            ChatHarnessIdentity.Supported(adapterId = "opencode", displayName = "OpenCode")

        override fun supports(terminal: Terminal): Boolean = true

        override fun open(machineId: String, terminal: Terminal): ChatTranscriptReader {
            opens++
            val index = refreshesByReader.size
            refreshesByReader += 0
            return object : ChatTranscriptReader {
                override val hasEarlier: Boolean = false

                override suspend fun refresh(): ChatRead {
                    refreshes++
                    refreshesByReader[index] = refreshesByReader[index] + 1
                    onRefresh?.let { return it() }
                    return ChatRead(status = status, sessionId = sessionId)
                }

                override suspend fun earlier(): ChatRead = refresh()

                override suspend fun later(): ChatRead = refresh()

                override suspend fun seek(promptId: Long): ChatRead = refresh()

                override suspend fun indexPrompts(): ChatPromptIndex = ChatPromptIndex(complete = true)

                override suspend fun latest(): ChatRead = refresh()
            }
        }
    }

    /** A live OpenCode terminal with live discovery and a scripted API switch reply. */
    private suspend fun TestScope.openOpenCode(
        screen: String = "Build · DeepSeek V4.1 Flash OpenCode Go · max",
        title: String = "OC | Build feature",
        switchReply: FakeCoreDoc.ExecReply = FakeCoreDoc.ExecReply(code = 0),
        chat: FakeOpenCodeChat? = FakeOpenCodeChat(),
        modelCatalogsFactory: (MachineModelCatalogRepository) -> ModelCatalogRepository = { it },
    ): Triple<RepoStack, AgentViewModel, FakeOpenCodeChat?> {
        val terminal = terminalJson(
            "t1",
            title = title,
            foreground = foregroundJson(pid = 77, name = "opencode", argv = listOf("opencode")),
        )
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = screen
        h.core.execHandler = { argv ->
            when {
                argv == ModelCatalogDiscovery.OPENCODE_MODELS_ARGV ->
                    FakeCoreDoc.ExecReply(stdout = openCodeModelsPayload)

                argv == ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV ->
                    FakeCoreDoc.ExecReply(stdout = openCodeProvidersPayload)

                argv.firstOrNull() == "opencode" && argv.getOrNull(1) == "api" && argv.getOrNull(4) == "POST" ->
                    switchReply

                else -> null
            }
        }
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
        h.addMachine()
        runCurrent()
        val settings = DefaultSettingsRepository(InMemorySettingsStore())
        val catalogs = modelCatalogsFactory(MachineModelCatalogRepository(h.machines, fixedClock))
        val vm = AgentViewModel(
            h.terminals,
            h.agents,
            h.machines,
            settings,
            "m1",
            "t1",
            FakePins(),
            chat = chat,
            chatWork = main.dispatcher,
            modelCatalogs = catalogs,
        )
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        return Triple(h, vm, chat)
    }

    /** A live Codex terminal with live discovery. */
    private suspend fun TestScope.openCodex(
        screen: String,
    ): Triple<RepoStack, AgentViewModel, DefaultSettingsRepository> {
        val terminal = terminalJson(
            "t1",
            foreground = foregroundJson(pid = 64, name = "codex", argv = listOf("codex")),
        )
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = screen
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.CODEX_ARGV) {
                FakeCoreDoc.ExecReply(stdout = codexDiscoveryPayload)
            } else {
                null
            }
        }
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, listOf(terminal))) }
        h.addMachine()
        runCurrent()
        val settings = DefaultSettingsRepository(InMemorySettingsStore())
        val vm = AgentViewModel(
            h.terminals,
            h.agents,
            h.machines,
            settings,
            "m1",
            "t1",
            FakePins(),
            modelCatalogs = MachineModelCatalogRepository(h.machines, fixedClock),
        )
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        return Triple(h, vm, settings)
    }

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

    @Test
    fun openCodeReleaseAfterStagingSendsOneExactApiRequestAndNoTerminalText() = runTest {
        val (h, vm, _) = openOpenCode()
        assertEquals("opencode-go/deepseek/deepseek-v4.1-flash", vm.state.value.model.detected?.id)
        assertEquals("max", vm.state.value.model.detected?.effort)

        vm.onOpenModelPicker()
        vm.onOpenModelList()
        runCurrent()
        vm.onSelectModel("opencode-go/glm/glm-5")
        runCurrent()
        assertFalse(vm.state.value.model.listOpen)

        vm.onEffortSliderDrag(100f)
        runCurrent()
        assertTrue("dragging must never send", h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())

        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(
            listOf(
                listOf(
                    "opencode",
                    "api",
                    "--data",
                    """{"model":{"id":"glm/glm-5","providerID":"opencode-go","variant":"high"}}""",
                    "POST",
                    "/api/session/ses_abc123/model",
                ),
            ),
            h.openCodeSwitchCalls(),
        )
        assertTrue("OpenCode must never send model text", h.sentTexts().isEmpty())
        val pending = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertEquals("opencode-go/glm/glm-5", pending.targetId)
        assertEquals("high", pending.targetEffort)
        assertEquals(ModelSwitchKind.Model, pending.kind)
        assertFalse(vm.state.value.model.pickerOpen)
    }

    @Test
    fun openCodeEffortOnlyResendsTheCurrentModelRefWithTheNewVariant() = runTest {
        val (h, vm, _) = openOpenCode()
        vm.onOpenModelPicker()
        runCurrent()
        assertFalse(vm.state.value.model.listOpen)
        assertEquals(4, vm.state.value.model.effortStops().size)

        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        runCurrent()
        assertTrue(h.openCodeSwitchCalls().isEmpty())

        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(
            listOf(
                listOf(
                    "opencode",
                    "api",
                    "--data",
                    """{"model":{"id":"deepseek/deepseek-v4.1-flash","providerID":"opencode-go","variant":"high"}}""",
                    "POST",
                    "/api/session/ses_abc123/model",
                ),
            ),
            h.openCodeSwitchCalls(),
        )
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun openCodeDefaultStopSendsDefaultVariantAndForgetsThePreviousEffort() = runTest {
        val (h, vm, _) = openOpenCode()
        assertEquals("max", vm.state.value.model.effort)

        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opencode-go/glm/glm-5")
        runCurrent()
        vm.onEffortSliderDrag(0f)
        vm.onEffortSliderRelease()
        runCurrent()

        val call = h.openCodeSwitchCalls().single()
        assertEquals(
            """{"model":{"id":"glm/glm-5","providerID":"opencode-go","variant":"default"}}""",
            call[3],
        )
        assertEquals("default", vm.state.value.model.effort)
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun openCodeWithoutAReadySessionSendsNothingAndShowsTheHonestNotice() = runTest {
        val chat = FakeOpenCodeChat(status = ChatReadStatus.WaitingMetadata, sessionId = null)
        val (h, vm, _) = openOpenCode(chat = chat)
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opencode-go/plain-model")
        runCurrent()

        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.NoSession, failed.failure)
        assertEquals(AgentNotice.OpenCodeNeedsMessage, vm.state.value.notice)
    }

    @Test
    fun openCodeWaitingTranscriptAlsoAsksForFirstMessage() = runTest {
        val chat = FakeOpenCodeChat(status = ChatReadStatus.WaitingTranscript, sessionId = null)
        val (h, vm, _) = openOpenCode(chat = chat)
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opencode-go/plain-model")
        runCurrent()

        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.NoSession, failed.failure)
        assertEquals(AgentNotice.OpenCodeNeedsMessage, vm.state.value.notice)
    }

    @Test
    fun openCodeReadFailuresAreRefusedWithTheExistingNotice() = runTest {
        for (status in listOf(ChatReadStatus.ReadError, ChatReadStatus.WaitingDatabase)) {
            val chat = FakeOpenCodeChat(status = status, sessionId = "ses_abc123")
            val (h, vm, _) = openOpenCode(chat = chat)
            vm.onOpenModelPicker()
            vm.onOpenModelList()
            vm.onSelectModel("opencode-go/plain-model")
            runCurrent()

            assertTrue(h.openCodeSwitchCalls().isEmpty())
            assertTrue(h.sentTexts().isEmpty())
            val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
            assertEquals(ModelSwitchFailure.Refused, failed.failure)
            assertEquals(AgentNotice.Refused, vm.state.value.notice)
        }
    }

    @Test
    fun openCodeMissingServiceAndReadExceptionAreRefused() = runTest {
        val (missingH, missingVm, _) = openOpenCode(chat = null)
        missingVm.onOpenModelPicker()
        missingVm.onOpenModelList()
        missingVm.onSelectModel("opencode-go/plain-model")
        runCurrent()
        assertTrue(missingH.openCodeSwitchCalls().isEmpty())
        assertTrue(missingH.sentTexts().isEmpty())
        assertEquals(
            ModelSwitchFailure.Refused,
            (missingVm.state.value.model.phase as ModelSwitchPhase.Failed).failure,
        )
        assertEquals(AgentNotice.Refused, missingVm.state.value.notice)

        val failing = FakeOpenCodeChat().apply {
            onRefresh = { throw IllegalStateException("transcript read failed") }
        }
        val (failingH, failingVm, _) = openOpenCode(chat = failing)
        failingVm.onOpenModelPicker()
        failingVm.onOpenModelList()
        failingVm.onSelectModel("opencode-go/plain-model")
        runCurrent()
        assertTrue(failingH.openCodeSwitchCalls().isEmpty())
        assertTrue(failingH.sentTexts().isEmpty())
        assertEquals(
            ModelSwitchFailure.Refused,
            (failingVm.state.value.model.phase as ModelSwitchPhase.Failed).failure,
        )
        assertEquals(AgentNotice.Refused, failingVm.state.value.notice)
    }

    @Test
    fun openCodeSessionReadTimeoutIsRefused() = runTest {
        val hanging = FakeOpenCodeChat().apply {
            onRefresh = {
                kotlinx.coroutines.delay(20_000)
                ChatRead(status = ChatReadStatus.Ready, sessionId = "ses_abc123")
            }
        }
        val (h, vm, _) = openOpenCode(chat = hanging)
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opencode-go/plain-model")
        runCurrent()
        advanceTimeBy(8_001)
        runCurrent()

        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.Refused, failed.failure)
        assertEquals(AgentNotice.Refused, vm.state.value.notice)
    }

    @Test
    fun openCodeSwitchWithChatActiveLeavesTheChatReaderUntouched() = runTest {
        val chat = FakeOpenCodeChat()
        val (_, vm, _) = openOpenCode(chat = chat)
        try {
            vm.onScreenVisible(true)
            vm.onLifecycleStarted(true)
            vm.onMode(AgentViewMode.Chat)
            runCurrent()
            assertEquals(1, chat.opens)
            assertEquals(listOf(1), chat.refreshesByReader)

            vm.onOpenModelPicker()
            vm.onOpenModelList()
            vm.onSelectModel("opencode-go/plain-model")
            runCurrent()

            assertEquals(2, chat.opens)
            assertEquals(listOf(1, 1), chat.refreshesByReader)
        } finally {
            vm.onMode(AgentViewMode.Terminal)
            vm.onScreenVisible(false)
            vm.onLifecycleStarted(false)
            runCurrent()
        }
    }

    @Test
    fun openCodePlaceholderTitleHasNoSessionAndSendsNothing() = runTest {
        val (h, vm, _) = openOpenCode(title = "OpenCode")
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opencode-go/plain-model")
        runCurrent()

        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.NoSession, failed.failure)
        assertEquals(AgentNotice.OpenCodeNeedsMessage, vm.state.value.notice)
    }

    @Test
    fun openCodeApiFailureFailsAndDoesNotRememberTheEffort() = runTest {
        val (h, vm, _) = openOpenCode(
            switchReply = FakeCoreDoc.ExecReply(code = 1, stderr = "not accepted"),
        )
        assertEquals("max", vm.state.value.model.effort)
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(1, 4))
        vm.onEffortSliderRelease()
        runCurrent()

        assertEquals(1, h.openCodeSwitchCalls().size)
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.Refused, failed.failure)
        assertEquals(AgentNotice.Refused, vm.state.value.notice)
        assertEquals("max", vm.state.value.model.effort)
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun openCodeDoubleTapSendsOneApiRequest() = runTest {
        val (h, vm, _) = openOpenCode()
        vm.onSelectModel("opencode-go/plain-model")
        vm.onSelectModel("opencode-go/plain-model")
        runCurrent()

        assertEquals(1, h.openCodeSwitchCalls().size)
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun openCodeAmbiguousFooterEffortReleaseOpensTheModelListWithoutSending() = runTest {
        val (h, vm, _) = openOpenCode(screen = "Build · DeepSeek V4.1 Flash · high")
        val detected = vm.state.value.model.detected
        assertNotNull(detected)
        assertTrue(detected!!.ambiguous)

        vm.onOpenModelPicker()
        runCurrent()
        if (!vm.state.value.model.listOpen) {
            vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(1, vm.state.value.model.effortStops().size))
            vm.onEffortSliderRelease()
            runCurrent()
        }

        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
        assertTrue(vm.state.value.model.pickerOpen)
        assertTrue(vm.state.value.model.listOpen)
    }

    @Test
    fun aNewerFooterEffortReplacesTheRememberedOne() = runTest {
        val (h, vm, _) = openClaude(screen = "Claude Sonnet · high · 12% context left")
        vm.onOpenModelPicker()
        runCurrent()
        assertEquals("high", vm.state.value.model.effort)
        vm.onCloseModelPicker()
        runCurrent()

        h.connector.streams.last().send(
            "\u001b[2J\u001b[HClaude Sonnet · low · 12% context left\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()

        vm.onOpenModelPicker()
        runCurrent()
        assertEquals("low", vm.state.value.model.effort)
        assertEquals("low", vm.state.value.model.previewEffort())
        vm.onEffortSliderRelease()
        runCurrent()
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun releasingOnAnUnobservedAssumedDefaultStillSends() = runTest {
        val (h, vm, _) = openCodex("Model set to gpt-5.4")
        val detected = vm.state.value.model.detected
        assertEquals("gpt-5.4", detected?.id)
        assertNull(detected?.effort)

        vm.onOpenModelPicker()
        runCurrent()
        assertNull("opening must not store an assumed default", vm.state.value.model.effort)
        assertEquals("medium", vm.state.value.model.previewEffort())

        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model --reasoning=medium"), h.sentTexts())
    }

    @Test
    fun claudeFollowUpEffortRefusalKeepsTheModelWithoutRememberingTheEffort() = runTest {
        val (h, vm, _) = openClaude()
        h.connector.commandReply = { request ->
            val reply = h.core.handle(request)
            if (request.method() == "terminal.send") {
                val text = request.params().getValue("text").jsonPrimitive.content
                if (text == "/model opus") {
                    h.core.terminals[0] = terminalJson(
                        "t1",
                        status = "blocked",
                        foreground = foregroundJson(pid = 42, name = "claude", argv = listOf("claude")),
                    )
                }
            }
            reply
        }
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opus")
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model opus"), h.sentTexts())

        advanceTimeBy(400)
        runCurrent()
        assertEquals(listOf("/model opus", "/effort max"), h.sentTexts())
        assertEquals(AgentNotice.Blocked, vm.state.value.notice)
        assertEquals("opus", vm.state.value.model.chosen?.id)
        assertNull(vm.state.value.model.chosen?.effort)
        assertNull(vm.state.value.model.effort)
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)
    }

    @Test
    fun claudeFollowUpRefusalAfterFooterConfirmationStillShowsNoticeAndDropsEffort() = runTest {
        val (h, vm, _) = openClaude()
        h.connector.commandReply = { request ->
            val reply = h.core.handle(request)
            if (request.method() == "terminal.send") {
                val text = request.params().getValue("text").jsonPrimitive.content
                if (text == "/model opus") {
                    h.core.terminals[0] = terminalJson(
                        "t1",
                        status = "blocked",
                        foreground = foregroundJson(pid = 42, name = "claude", argv = listOf("claude")),
                    )
                }
            }
            reply
        }
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opus")
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model opus"), h.sentTexts())

        // The footer confirms the model before the 350 ms follow-up delay elapses.
        h.connector.streams.last().send("\r\nModel set to opus\r\n".toByteArray(Charsets.UTF_8))
        advanceTimeBy(100)
        runCurrent()
        val confirmed = vm.state.value.model.phase
        assertTrue("phase was $confirmed", confirmed is ModelSwitchPhase.Confirmed)
        assertEquals("opus", (confirmed as ModelSwitchPhase.Confirmed).detected.id)

        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("/model opus", "/effort max"), h.sentTexts())
        assertEquals(AgentNotice.Blocked, vm.state.value.notice)
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Confirmed)
        assertNull(vm.state.value.model.effort)
        assertEquals("opus", vm.state.value.model.chosen?.id)
    }

    @Test
    fun openCodePendingWaitsForApiAcceptanceBeforeStaleFooterCanConfirm() = runTest {
        lateinit var gated: GatedCatalogs
        val (h, vm, _) = openOpenCode(
            modelCatalogsFactory = { base -> GatedCatalogs(base).also { gated = it } },
        )
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()

        assertEquals(1, gated.switches.size)
        val pending = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertFalse(pending.accepted)

        // A new frame with the old max footer arrives while the API call is still in flight.
        h.connector.streams.last().send(
            "\u001b[2J\u001b[HWorking…\r\nBuild · DeepSeek V4.1 Flash OpenCode Go · max\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        val still = vm.state.value.model.phase
        assertTrue("stale footer must not confirm before acceptance: $still", still is ModelSwitchPhase.Pending)
        assertEquals(0, h.sentTexts().size)
        assertNull(vm.state.value.model.flash)

        // A second switch while the first POST is in flight is refused.
        vm.onSelectModel("opencode-go/plain-model")
        vm.onOpenModelPicker()
        runCurrent()
        assertEquals(1, gated.switches.size)

        gated.switchAccepted = false
        gated.switchGate.complete(Unit)
        runCurrent()
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.Refused, failed.failure)
        assertEquals(AgentNotice.Refused, vm.state.value.notice)
    }

    @Test
    fun openCodePendingWaitsForSessionReadAndNoSessionStillSurfaces() = runTest {
        val sessionGate = CompletableDeferred<Unit>()
        val chat = FakeOpenCodeChat().apply {
            onRefresh = {
                sessionGate.await()
                ChatRead(status = ChatReadStatus.WaitingMetadata, sessionId = null)
            }
        }
        val (h, vm, _) = openOpenCode(chat = chat)
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()
        val pending = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertFalse(pending.accepted)

        h.connector.streams.last().send(
            "\u001b[2J\u001b[HWorking…\r\nBuild · DeepSeek V4.1 Flash OpenCode Go · max\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)
        assertNull(vm.state.value.model.flash)

        vm.onSelectModel("opencode-go/plain-model")
        runCurrent()
        assertTrue(h.openCodeSwitchCalls().isEmpty())

        sessionGate.complete(Unit)
        runCurrent()
        val failed = vm.state.value.model.phase as ModelSwitchPhase.Failed
        assertEquals(ModelSwitchFailure.NoSession, failed.failure)
        assertEquals(AgentNotice.OpenCodeNeedsMessage, vm.state.value.notice)
        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun openCodeAcceptanceRechecksTheNewFooterAlreadyOnScreenWithoutAnotherFrame() = runTest {
        lateinit var gated: GatedCatalogs
        val (h, vm, _) = openOpenCode(
            modelCatalogsFactory = { base -> GatedCatalogs(base).also { gated = it } },
        )
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()

        // The TUI redraws the new footer while the API call is still in flight; it cannot confirm yet.
        h.connector.streams.last().send(
            "\u001b[2J\u001b[HWorking…\r\nBuild · DeepSeek V4.1 Flash OpenCode Go · high\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        val still = vm.state.value.model.phase
        assertTrue("new footer must wait for API acceptance: $still", still is ModelSwitchPhase.Pending)
        assertNull(vm.state.value.model.flash)

        // Acceptance alone re-evaluates that frame: no further screen change is needed.
        gated.switchGate.complete(Unit)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Confirmed)
        assertEquals(ModelFlash.EffortSet("high"), vm.state.value.model.flash)
        assertEquals("high", vm.state.value.model.detected?.effort)
    }

    @Test
    fun openCodeAcceptanceRechecksAnOldFooterOnScreenAndStaysPending() = runTest {
        lateinit var gated: GatedCatalogs
        val (h, vm, _) = openOpenCode(
            modelCatalogsFactory = { base -> GatedCatalogs(base).also { gated = it } },
        )
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()

        h.connector.streams.last().send(
            "\u001b[2J\u001b[HWorking…\r\nBuild · DeepSeek V4.1 Flash OpenCode Go · max\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        gated.switchGate.complete(Unit)
        runCurrent()
        val after = vm.state.value.model.phase
        assertTrue("old footer must still not confirm: $after", after is ModelSwitchPhase.Pending)
        assertNull(vm.state.value.model.flash)
    }

    @Test
    fun openCodeAcceptedSwitchNeedsMatchingEffortFooterToConfirm() = runTest {
        val (h, vm, _) = openOpenCode()
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(1, h.openCodeSwitchCalls().size)
        val accepted = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertTrue(accepted.accepted)

        h.connector.streams.last().send(
            "\u001b[2J\u001b[HWorking…\r\nBuild · DeepSeek V4.1 Flash OpenCode Go · max\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(
            "old effort footer must not confirm high: ${vm.state.value.model.phase}",
            vm.state.value.model.phase is ModelSwitchPhase.Pending,
        )
        assertNull(vm.state.value.model.flash)

        h.connector.streams.last().send(
            "\u001b[2J\u001b[HWorking…\r\nBuild · DeepSeek V4.1 Flash OpenCode Go · high\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Confirmed)
        assertEquals(ModelFlash.EffortSet("high"), vm.state.value.model.flash)
    }

    @Test
    fun antigravityOldVariantFooterDoesNotConfirmHighAndNewVariantDoes() = runTest {
        val terminal = terminalJson(
            "t1",
            foreground = foregroundJson(pid = 50, name = "agy", argv = listOf("agy")),
        )
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = "gemini-4-neon-low · ready"
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.ANTIGRAVITY_ARGV) {
                FakeCoreDoc.ExecReply(
                    stdout = "ID\tNAME\n" +
                        "gemini-4-neon-low\tGemini 4 Neon (Low)\n" +
                        "gemini-4-neon-medium\tGemini 4 Neon (Medium)\n" +
                        "gemini-4-neon-high\tGemini 4 Neon (High)\n",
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
        assertEquals("gemini-4-neon-low", vm.state.value.model.detected?.id)

        vm.onOpenModelPicker()
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model gemini-4-neon-high"), h.sentTexts())

        h.connector.streams.last().send(
            "\u001b[2J\u001b[Hworking\r\ngemini-4-neon-low · ready\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(
            "old low variant must not confirm high: ${vm.state.value.model.phase}",
            vm.state.value.model.phase is ModelSwitchPhase.Pending,
        )

        h.connector.streams.last().send(
            "\u001b[2J\u001b[Hworking\r\ngemini-4-neon-high · ready\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Confirmed)
    }

    @Test
    fun openCodeRawModelIdStartingWithProviderIdGoesOutUnchanged() = runTest {
        val (h, vm, _) = openOpenCode()
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("openrouter/openrouter/auto")
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()

        assertEquals(
            listOf(
                listOf(
                    "opencode",
                    "api",
                    "--data",
                    """{"model":{"id":"openrouter/auto","providerID":"openrouter","variant":"high"}}""",
                    "POST",
                    "/api/session/ses_abc123/model",
                ),
            ),
            h.openCodeSwitchCalls(),
        )
    }

    @Test
    fun codexExtraHighFooterIsXhighAndConfirmsXhigh() = runTest {
        val (h, vm, _) = openCodex("Model set to gpt-5.4")
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model --reasoning=xhigh"), h.sentTexts())

        h.connector.streams.last().send("\r\nGPT-5.4 · extra high\r\n".toByteArray())
        advanceTimeBy(100)
        runCurrent()
        val phase = vm.state.value.model.phase
        assertTrue("phase was $phase", phase is ModelSwitchPhase.Confirmed)
        assertEquals("xhigh", (phase as ModelSwitchPhase.Confirmed).detected.effort)
    }

    @Test
    fun foregroundChangeBeforeClaudeFollowUpSendsNothing() = runTest {
        val (h, vm, _) = openClaude()
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opus")
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model opus"), h.sentTexts())

        h.pushEvent(
            eventLine(
                "foreground",
                "t1",
                2,
                dataOf("foreground" to foregroundJson(pid = 99, name = "claude", argv = listOf("claude"))),
            ),
        )
        runCurrent()
        advanceTimeBy(400)
        runCurrent()

        assertEquals(listOf("/model opus"), h.sentTexts())
    }

    @Test
    fun foregroundChangeBeforeOpenCodePostSendsNothing() = runTest {
        val sessionGate = CompletableDeferred<Unit>()
        val chat = FakeOpenCodeChat().apply {
            onRefresh = {
                sessionGate.await()
                ChatRead(status = ChatReadStatus.Ready, sessionId = "ses_abc123")
            }
        }
        val (h, vm, _) = openOpenCode(chat = chat)
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(ModelControl.sliderValueForEffort(2, 4))
        vm.onEffortSliderRelease()
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        h.pushEvent(
            eventLine(
                "foreground",
                "t1",
                2,
                dataOf("foreground" to foregroundJson(pid = 99, name = "opencode", argv = listOf("opencode"))),
            ),
        )
        runCurrent()
        sessionGate.complete(Unit)
        runCurrent()

        assertTrue(h.openCodeSwitchCalls().isEmpty())
        assertTrue(h.sentTexts().isEmpty())
    }

    @Test
    fun timeoutReReadsTheLatestFrameAndRestoresTheObservedEffort() = runTest {
        val (h, vm, _) = openClaude()
        assertEquals("high", vm.state.value.model.detected?.effort)
        vm.onOpenModelPicker()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/effort max"), h.sentTexts())

        // The harness keeps high; the footer is redrawn while pending, then the screen stays idle.
        h.connector.streams.last().send(
            "\u001b[2J\u001b[HClaude Sonnet · high · 12% context left\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        advanceTimeBy(ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS + 100)
        runCurrent()
        assertEquals(ModelSwitchPhase.SentUnverified, vm.state.value.model.phase)
        assertEquals("high", vm.state.value.model.effort)

        vm.onOpenModelPicker()
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/effort max", "/effort max"), h.sentTexts())
    }

    @Test
    fun antigravityFamilyOnlyFooterKeepsTargetVariantAndDoesNotInventEffort() = runTest {
        val terminal = terminalJson(
            "t1",
            foreground = foregroundJson(pid = 51, name = "agy", argv = listOf("agy")),
        )
        val h = RepoStack(this)
        h.core.terminals += terminal
        h.core.screens["t1"] = "gemini-4-neon-low · ready"
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.ANTIGRAVITY_ARGV) {
                FakeCoreDoc.ExecReply(
                    stdout = "ID\tNAME\n" +
                        "gemini-4-neon-low\tGemini 4 Neon (Low)\n" +
                        "gemini-4-neon-medium\tGemini 4 Neon (Medium)\n" +
                        "gemini-4-neon-high\tGemini 4 Neon (High)\n",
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

        vm.onOpenModelPicker()
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model gemini-4-neon-high"), h.sentTexts())

        h.connector.streams.last().send(
            "\u001b[2J\u001b[Hworking\r\nSwitched to Gemini 4 Neon\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        val phase = vm.state.value.model.phase
        assertTrue("phase was $phase", phase is ModelSwitchPhase.Confirmed)
        val confirmed = phase as ModelSwitchPhase.Confirmed
        assertEquals("gemini-4-neon-high", confirmed.detected.id)
        assertEquals("high", confirmed.detected.effort)
        assertEquals("high", vm.state.value.model.effort)

        // A later family-only line reports no effort and must not replace the remembered one.
        h.connector.streams.last().send(
            "\u001b[2J\u001b[HGemini 4 Neon · ready\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertEquals("high", vm.state.value.model.effort)
    }

    @Test
    fun customIdDoesNotRememberAnEffortThatWasNotSent() = runTest {
        val (h, vm, _) = openClaude()
        assertEquals("high", vm.state.value.model.effort)
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onToggleCustomModel()
        vm.onCustomModelChange(" company/custom-v2 ")
        runCurrent()
        vm.onSubmitCustomModel()
        runCurrent()

        assertEquals(listOf("/model company/custom-v2"), h.sentTexts())
        val pending = vm.state.value.model.phase as ModelSwitchPhase.Pending
        assertEquals("company/custom-v2", pending.targetId)
        assertNull(pending.targetEffort)
        assertNull(vm.state.value.model.effort)
    }

    @Test
    fun refusedClaudeFollowUpRechecksAnArrivedModelFooterAndKeepsItsEffort() = runTest {
        val (h, vm, _) = openClaude()
        h.connector.commandReply = { request ->
            val reply = h.core.handle(request)
            if (request.method() == "terminal.send") {
                val text = request.params().getValue("text").jsonPrimitive.content
                if (text == "/model opus") {
                    h.core.terminals[0] = terminalJson(
                        "t1",
                        status = "blocked",
                        foreground = foregroundJson(pid = 42, name = "claude", argv = listOf("claude")),
                    )
                }
            }
            reply
        }
        vm.onOpenModelPicker()
        vm.onOpenModelList()
        vm.onSelectModel("opus")
        runCurrent()
        vm.onEffortSliderDrag(100f)
        vm.onEffortSliderRelease()
        runCurrent()
        assertEquals(listOf("/model opus"), h.sentTexts())

        h.connector.streams.last().send(
            "\u001b[2J\u001b[HClaude Opus · high\r\n".toByteArray(),
        )
        advanceTimeBy(100)
        runCurrent()
        assertTrue(vm.state.value.model.phase is ModelSwitchPhase.Pending)

        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf("/model opus", "/effort max"), h.sentTexts())
        val phase = vm.state.value.model.phase
        assertTrue("phase was $phase", phase is ModelSwitchPhase.Confirmed)
        val confirmed = phase as ModelSwitchPhase.Confirmed
        assertEquals("opus", confirmed.detected.id)
        assertEquals("high", confirmed.detected.effort)
        assertEquals("high", vm.state.value.model.effort)
        assertEquals(ModelFlash.ModelSet("Claude Opus"), vm.state.value.model.flash)
        assertEquals(AgentNotice.Blocked, vm.state.value.notice)
    }
}
