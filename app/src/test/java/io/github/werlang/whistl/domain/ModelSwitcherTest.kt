package io.github.werlang.whistl.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model switcher's pure rules (SPEC §2.5): the curated catalogs, the harness precedence, the command
 * sanitizer, the terminal footer parser and the phase model.
 */
class ModelSwitcherTest {

    /** A terminal with only the fields the switcher reads. */
    private fun terminal(
        address: String = "t1",
        argv: List<String> = listOf("claude"),
        name: String? = null,
        title: String? = null,
        app: String? = null,
        foreground: Foreground? = null,
        state: TerminalState = TerminalState.Live,
    ): Terminal = Terminal(
        address = address,
        name = name,
        argv = argv,
        cwd = "/work",
        labels = emptyMap(),
        state = state,
        status = null,
        turn = 0,
        exitCode = null,
        createdMs = null,
        finishedMs = null,
        title = title,
        pid = null,
        signal = null,
        reason = null,
        keep = false,
        agentApp = app,
        foreground = foreground,
    )

    private fun frame(text: String): TerminalFrame = TerminalFrame.plain(text)

    @Test
    fun openCodeGroupsByReportedProviderWithTheActiveProviderFirst() {
        val openCode = ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!
        val alpha = ModelProvider("a", "Alpha")
        val middle = ModelProvider("m", "Middle")
        val last = ModelProvider("z", "Zeta")
        val catalog = openCode.copy(
            models = listOf(
                ModelOption("m/model", "Model", provider = middle),
                ModelOption("z/second", "Second", provider = last),
                ModelOption("a/model", "Model", provider = alpha),
                ModelOption("z/first", "First", provider = last),
                ModelOption("unassigned", "Unassigned"),
            ),
        )

        val groups = catalog.modelGroups("z/unlisted")
        assertEquals(listOf(last, alpha, middle, null), groups.map { it.provider })
        assertEquals(listOf("z/first", "z/second"), groups.first().models.map { it.id })
        assertEquals(listOf(alpha, middle, last, null), catalog.modelGroups(null).map { it.provider })
        assertEquals(middle, catalog.modelGroups("m/model").first().provider)

        val flat = catalog.copy(models = catalog.models.map { it.copy(provider = null) })
        assertEquals(listOf(ModelGroup(null, flat.models)), flat.modelGroups("z/first"))
    }

    @Test
    fun claudeCatalogBuildsItsModelAndEffortCommands() {
        val catalog = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        assertEquals("Claude Code", catalog.harnessName)
        assertEquals(5, catalog.models.size)
        assertTrue(catalog.supportsCustomId)
        assertEquals(listOf("low", "medium", "high", "max"), catalog.efforts)
        assertEquals("/model sonnet", ModelSwitchCommand.model(catalog, "sonnet"))
        assertEquals("/effort high", ModelSwitchCommand.effort(catalog, "high"))
        assertNull(ModelSwitchCommand.effort(catalog, "extreme"))
        assertEquals("/model", catalog.nativePickerCommand)
    }

    @Test
    fun codexCatalogUsesItsFlagshipAndCodingIds() {
        val catalog = ModelSwitcher.catalogFor(terminal(argv = listOf("codex")))!!
        assertEquals("Codex", catalog.harnessName)
        assertEquals(
            listOf("gpt-5.4", "gpt-5.3-codex", "gpt-5.2-codex", "o3", "o4-mini"),
            catalog.models.map { it.id },
        )
        assertEquals("/model gpt-5.3-codex", ModelSwitchCommand.model(catalog, "gpt-5.3-codex"))
        assertTrue(catalog.supportsCustomId)
        assertTrue(catalog.efforts.isEmpty())
    }

    @Test
    fun antigravityFamiliesCarryTheirEffortInTheVariantId() {
        val catalog = ModelSwitcher.catalogFor(terminal(argv = listOf("agy")))!!
        assertEquals("Antigravity", catalog.harnessName)
        assertEquals(listOf("low", "medium", "high"), catalog.efforts)
        assertEquals("gemini-4-neon-high", catalog.variantFor("gemini-4-neon", "high"))
        assertEquals("gemini-4-neon-medium", catalog.variantFor("gemini-4-neon", null))
        assertEquals("claude-opus-4-6-thinking", catalog.variantFor("claude-opus-4-6-thinking", "high"))
        assertEquals("/model gemini-3.1-pro-low", ModelSwitchCommand.model(catalog, catalog.variantFor("gemini-3.1-pro", "low")))
        assertTrue(catalog.supportsCustomId)
    }

    @Test
    fun geminiCliKeepsItsThreeCuratedModels() {
        val catalog = ModelSwitcher.catalogFor(terminal(argv = listOf("gemini")))!!
        assertEquals("Gemini CLI", catalog.harnessName)
        assertEquals(
            listOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite"),
            catalog.models.map { it.id },
        )
        assertEquals("/model gemini-2.5-flash", ModelSwitchCommand.model(catalog, "gemini-2.5-flash"))
    }

    @Test
    fun openCodeHasNoCuratedModelsAndOnlyItsNativePicker() {
        val catalog = ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!
        assertEquals("OpenCode", catalog.harnessName)
        assertTrue(catalog.models.isEmpty())
        assertFalse(catalog.supportsCustomId)
        assertEquals("/models", catalog.nativePickerCommand)
    }

    @Test
    fun otherKnownAgentsKeepThePickerAndTheirCustomIdSupport() {
        val copilot = ModelSwitcher.catalogFor(terminal(argv = listOf("copilot")))!!
        assertEquals("GitHub Copilot", copilot.harnessName)
        assertTrue(copilot.supportsCustomId)
        assertEquals("/model", copilot.nativePickerCommand)

        val aider = ModelSwitcher.catalogFor(terminal(argv = listOf("aider")))!!
        assertTrue(aider.supportsCustomId)

        val cline = ModelSwitcher.catalogFor(terminal(argv = listOf("cline")))!!
        assertFalse(cline.supportsCustomId)
        assertTrue(cline.models.isEmpty())
    }

    @Test
    fun aPlainShellOrAnUnknownProgramHasNoCatalog() {
        assertNull(ModelSwitcher.catalogFor(terminal(argv = listOf("bash"))))
        assertNull(ModelSwitcher.catalogFor(terminal(argv = listOf("sh", "-lc", "printf hi"))))
        assertNull(ModelSwitcher.catalogFor(terminal(argv = listOf("my-own-tool"))))
        assertNull(ModelSwitcher.catalogFor(null))
    }

    @Test
    fun theForegroundProcessWinsOverTheOriginalArgvAndTheNamesAreNeverAHarness() {
        val wrapped = terminal(
            argv = listOf("bash"),
            name = "Claude Code",
            title = "Claude Code — work",
            foreground = Foreground(pid = 42, name = "claude", argv = listOf("claude")),
        )
        assertEquals("Claude Code", ModelSwitcher.catalogFor(wrapped)?.harnessName)

        val shellWrapped = terminal(
            argv = listOf("bash"),
            foreground = Foreground(
                pid = 43,
                argv = listOf("sh", "-lc", "exec codex --model gpt-5.4"),
            ),
        )
        assertEquals("Codex", ModelSwitcher.catalogFor(shellWrapped)?.harnessName)

        // The foreground owns the identity: a stale app id does not turn another running program into an agent.
        val other = terminal(
            argv = listOf("claude"),
            app = "claude-code",
            foreground = Foreground(pid = 44, name = "less", argv = listOf("less", "README.md")),
        )
        assertNull(ModelSwitcher.catalogFor(other))
    }

    @Test
    fun withNoForegroundTheCoreAppIdAndThenTheArgvStandIn() {
        assertEquals("Claude Code", ModelSwitcher.catalogFor(terminal(argv = listOf("bash"), app = "claude-code"))?.harnessName)
        assertEquals("Antigravity", ModelSwitcher.catalogFor(terminal(argv = listOf("bash"), app = "antigravity-cli"))?.harnessName)
        assertEquals("Gemini CLI", ModelSwitcher.catalogFor(terminal(argv = listOf("gemini")))?.harnessName)
        // A partial foreground has only a PID, so the positive status.app still names the harness.
        assertEquals(
            "Codex",
            ModelSwitcher.catalogFor(
                terminal(argv = listOf("bash"), app = "codex", foreground = Foreground(pid = 45)),
            )?.harnessName,
        )
    }

    @Test
    fun modelIdsAreTrimmedAndRejectWhitespaceControlsAndOversize() {
        assertEquals("sonnet", ModelSwitchCommand.sanitizeModelId("  sonnet  "))
        assertEquals("anthropic/claude-sonnet-4", ModelSwitchCommand.sanitizeModelId("anthropic/claude-sonnet-4"))
        assertNull(ModelSwitchCommand.sanitizeModelId(""))
        assertNull(ModelSwitchCommand.sanitizeModelId("   "))
        assertNull(ModelSwitchCommand.sanitizeModelId("son net"))
        assertNull(ModelSwitchCommand.sanitizeModelId("son\nnet"))
        assertNull(ModelSwitchCommand.sanitizeModelId("son\tnet"))
        assertNull(ModelSwitchCommand.sanitizeModelId("son\u0000net"))
        assertNull(ModelSwitchCommand.sanitizeModelId("x".repeat(ModelSwitchCommand.MAX_MODEL_ID_LENGTH + 1)))
        assertEquals(
            "x".repeat(ModelSwitchCommand.MAX_MODEL_ID_LENGTH),
            ModelSwitchCommand.sanitizeModelId("x".repeat(ModelSwitchCommand.MAX_MODEL_ID_LENGTH)),
        )
    }

    @Test
    fun searchStartsAboveTheCatalogThreshold() {
        assertEquals(6, ModelCatalog.SEARCH_THRESHOLD)
    }

    @Test
    fun parserReadsEachHarnessConfirmationLine() {
        val claude = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        val sonnet = TerminalModelParser.detect(frame("Set model to sonnet"), claude)!!
        assertEquals("sonnet", sonnet.id)
        assertEquals("Claude Sonnet", sonnet.label)

        val codex = ModelSwitcher.catalogFor(terminal(argv = listOf("codex")))!!
        assertEquals("gpt-5.4", TerminalModelParser.detect(frame("Model set to gpt-5.4"), codex)?.id)

        val antigravity = ModelSwitcher.catalogFor(terminal(argv = listOf("agy")))!!
        val variant = TerminalModelParser.detect(frame("Switched to gemini-4-neon-high"), antigravity)!!
        assertEquals("gemini-4-neon-high", variant.id)
        assertEquals("Gemini 4 Neon", variant.label)
        assertEquals("high", variant.effort)

        val gemini = ModelSwitcher.catalogFor(terminal(argv = listOf("gemini")))!!
        assertEquals("gemini-2.5-pro", TerminalModelParser.detect(frame("Active model: gemini-2.5-pro"), gemini)?.id)

        val opencode = ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!
        assertEquals(
            "anthropic/claude-sonnet-4",
            TerminalModelParser.detect(frame("model: anthropic/claude-sonnet-4"), opencode)?.id,
        )
    }

    @Test
    fun parserReadsFootersAndKeepsTheLastTwelveNonEmptyLines() {
        val claude = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        val footer = frame(
            """
            > a question about Sonnet pricing
            Claude Sonnet 4.5 · 12% context left
            """.trimIndent(),
        )
        val detected = TerminalModelParser.detect(footer, claude)!!
        assertEquals("sonnet", detected.id)

        val buried = frame(
            (1..12).joinToString("\n") { "line $it" } + "\nModel set to opus",
        )
        assertEquals("opus", TerminalModelParser.detect(buried, claude)?.id)

        val tooOld = frame("Model set to opus\n" + (1..12).joinToString("\n") { "line $it" })
        assertNull(TerminalModelParser.detect(tooOld, claude))
    }

    @Test
    fun parserNeverInventsAModel() {
        val claude = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        assertNull(TerminalModelParser.detect(frame("Build finished in 4.2 seconds"), claude))
        assertNull(TerminalModelParser.detect(frame("No model selected"), claude))
        assertNull(TerminalModelParser.detect(frame(""), claude))
    }

    @Test
    fun aCustomConfirmationIsAcceptedOnlyWhenTheHarnessSupportsIds() {
        val claude = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        val custom = TerminalModelParser.detect(frame("Set model to my-company/model-v2"), claude)!!
        assertEquals("my-company/model-v2", custom.id)

        val opencode = ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!
        assertNull(TerminalModelParser.detect(frame("Set model to my-company/model-v2"), opencode))
    }

    @Test
    fun matchesTargetAcceptsAFamilyAndItsVariant() {
        val antigravity = ModelSwitcher.catalogFor(terminal(argv = listOf("agy")))!!
        val variant = DetectedModel("gemini-4-neon-high", "Gemini 4 Neon", "high")
        assertTrue(TerminalModelParser.matchesTarget(variant, "gemini-4-neon-high", antigravity))
        assertTrue(TerminalModelParser.matchesTarget(variant, "gemini-4-neon", antigravity))
        assertFalse(TerminalModelParser.matchesTarget(variant, "gemini-3.1-pro-high", antigravity))

        val claude = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        assertTrue(TerminalModelParser.matchesTarget(DetectedModel("sonnet", "Claude Sonnet"), "sonnet", claude))
        assertFalse(TerminalModelParser.matchesTarget(DetectedModel("sonnet", "Claude Sonnet"), "opus", claude))
    }

    @Test
    fun thePhaseMachineHasOnePendingTargetAndATimeout() {
        val pending = ModelSwitchPhase.Pending(
            targetId = "sonnet",
            targetLabel = "Claude Sonnet",
            targetEffort = null,
            command = "/model sonnet",
            startedAtMs = 10L,
        )
        assertEquals("/model sonnet", pending.command)
        assertEquals(ModelSwitchKind.Model, pending.kind)

        val confirmed = ModelSwitchPhase.Confirmed(DetectedModel("sonnet", "Claude Sonnet"))
        assertNotEquals(pending, confirmed)
        assertEquals(6_000L, ModelSwitchPhase.MODEL_CONFIRM_TIMEOUT_MS)

        val failed = ModelSwitchPhase.Failed("Claude Sonnet", ModelSwitchFailure.Blocked)
        assertEquals("Claude Sonnet", failed.targetLabel)
        assertEquals(ModelSwitchFailure.Blocked, failed.failure)
        assertEquals(ModelSwitchPhase.SentUnverified, ModelSwitchPhase.SentUnverified)
        assertEquals(ModelSwitchPhase.Idle, ModelSwitchPhase.Idle)
    }
}
