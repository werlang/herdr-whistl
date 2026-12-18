package io.github.werlang.whistl.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model switcher's pure rules (SPEC §2.5): live-discovered catalogs (no invented curated lists), harness
 * precedence, command sanitization, Codex inline reasoning commands, terminal footer parsing and the phase machine.
 */
class ModelSwitcherTest {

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

    private fun discoveredClaude(): ModelCatalog = ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!
        .withDiscovered(
            ModelCatalogDiscovery.parseClaudeModelsResponse(
                """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[""" +
                    """{"value":"default","displayName":"Default (recommended)","resolvedModel":"claude-sonnet-4-6","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                    """{"value":"sonnet","displayName":"Claude Sonnet","resolvedModel":"claude-sonnet-4-6","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                    """{"value":"opus","displayName":"Claude Opus","resolvedModel":"claude-opus-4-6","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                    """{"value":"haiku","displayName":"Claude Haiku","resolvedModel":"claude-haiku-4-5","supportsEffort":false,"supportedEffortLevels":[]}""" +
                    """]}}}""",
            ),
        )

    private fun discoveredCodex(): ModelCatalog = ModelSwitcher.catalogFor(terminal(argv = listOf("codex")))!!
        .withDiscovered(
            ModelCatalogDiscovery.parseCodexModelsResponse(
                """{"jsonrpc":"2.0","id":2,"result":{"data":[""" +
                    """{"id":"gpt-5.4","model":"gpt-5.4","displayName":"GPT-5.4","defaultReasoningEffort":"medium","supportedReasoningEfforts":[{"reasoningEffort":"low"},{"reasoningEffort":"medium"},{"reasoningEffort":"high"},{"reasoningEffort":"xhigh"}]},""" +
                    """{"id":"gpt-5.3-codex","model":"gpt-5.3-codex","displayName":"GPT-5.3 Codex","defaultReasoningEffort":"medium","supportedReasoningEfforts":[{"reasoningEffort":"low"},{"reasoningEffort":"medium"},{"reasoningEffort":"high"}]}""" +
                    """]}}""",
            ),
        )

    private fun discoveredAntigravity(): ModelCatalog = ModelSwitcher.catalogFor(terminal(argv = listOf("agy")))!!
        .withDiscovered(
            ModelCatalogDiscovery.parseAntigravityModelsOutput(
                "ID\tNAME\n" +
                    "gemini-4-neon-low\tGemini 4 Neon (Low)\n" +
                    "gemini-4-neon-medium\tGemini 4 Neon (Medium)\n" +
                    "gemini-4-neon-high\tGemini 4 Neon (High)\n" +
                    "claude-opus-4-6-thinking\tClaude Opus 4.6 Thinking\n",
            ),
        )

    private fun discoveredOpenCode(): ModelCatalog = ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!
        .withDiscovered(
            ModelCatalogDiscovery.parseOpenCodeModelsResponse(
                """{"data":[""" +
                    """{"modelID":"deepseek/deepseek-v4.1-flash","providerID":"opencode-go","name":"DeepSeek V4.1 Flash","type":"chat","variants":[{"id":"low"},{"id":"high"},{"id":"max"}]},""" +
                    """{"modelID":"deepseek/deepseek-v4.1-flash","providerID":"opencode","name":"DeepSeek V4.1 Flash","type":"chat","variants":[{"id":"low"},{"id":"high"}]},""" +
                    """{"modelID":"deepseek/deepseek-v4.1-flash","providerID":"deepseek","name":"DeepSeek V4.1 Flash","type":"chat","variants":[{"id":"low"},{"id":"high"}]}""" +
                    """]}""",
                """{"data":[{"id":"opencode-go","name":"OpenCode Go"},{"id":"opencode","name":"OpenCode"},{"id":"deepseek","name":"DeepSeek"}]}""",
            ),
        )

    @Test
    fun noHarnessStartsWithInventedCuratedModels() {
        ModelSwitcher.catalogs.forEach { catalog ->
            assertTrue("${catalog.id} must not ship curated models", catalog.models.isEmpty())
            assertTrue("${catalog.id} must not ship curated families", catalog.families.isEmpty())
            assertTrue("${catalog.id} must not ship curated efforts", catalog.efforts.isEmpty())
        }
        assertTrue(ModelSwitcher.catalogFor(terminal(argv = listOf("claude")))!!.supportsDiscovery)
        assertTrue(ModelSwitcher.catalogFor(terminal(argv = listOf("codex")))!!.supportsDiscovery)
        assertTrue(ModelSwitcher.catalogFor(terminal(argv = listOf("agy")))!!.supportsDiscovery)
        assertTrue(ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!.supportsDiscovery)
        assertFalse(ModelSwitcher.catalogFor(terminal(argv = listOf("gemini")))!!.supportsDiscovery)
        assertFalse(ModelSwitcher.catalogFor(terminal(argv = listOf("copilot")))!!.supportsDiscovery)
    }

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
    fun claudeDiscoveredCatalogBuildsModelAndPerModelEffortCommands() {
        val catalog = discoveredClaude()
        assertEquals("Claude Code", catalog.harnessName)
        assertEquals(4, catalog.models.size)
        assertTrue(catalog.supportsCustomId)
        assertEquals(listOf("low", "medium", "high", "max"), catalog.effortsFor("sonnet"))
        assertTrue(catalog.effortsFor("haiku").isEmpty())
        assertEquals(listOf("low", "medium", "high", "max"), catalog.effortsFor(null))
        assertEquals("sonnet", catalog.optionFor("claude-sonnet-4-6")?.id)
        assertEquals("/model sonnet", ModelSwitchCommand.model(catalog, "sonnet"))
        assertEquals("/effort high", ModelSwitchCommand.effort(catalog, "high", catalog.effortsFor("sonnet")))
        assertNull(ModelSwitchCommand.effort(catalog, "extreme", catalog.effortsFor("sonnet")))
        assertEquals("/model", catalog.nativePickerCommand)
    }

    @Test
    fun codexDiscoveredCatalogSupportsInlineReasoningCommands() {
        val catalog = discoveredCodex()
        assertEquals("Codex", catalog.harnessName)
        assertEquals(listOf("gpt-5.4", "gpt-5.3-codex"), catalog.models.map { it.id })
        assertEquals(listOf("low", "medium", "high", "xhigh"), catalog.effortsFor("gpt-5.4"))
        assertTrue(catalog.effortsFor(null).isEmpty())
        assertEquals("/model gpt-5.4 --reasoning=xhigh", ModelSwitchCommand.codexModel("gpt-5.4", "xhigh"))
        assertEquals("/model --reasoning=high", ModelSwitchCommand.codexModel(null, "high"))
        assertEquals("/model gpt-5.3-codex", ModelSwitchCommand.codexModel("gpt-5.3-codex", null))
        assertNull(ModelSwitchCommand.codexModel("bad id", "high"))
        assertNull(ModelSwitchCommand.codexModel("gpt-5.4", "bad effort"))
    }

    @Test
    fun antigravityDiscoveredFamiliesCarryEffortInTheVariantId() {
        val catalog = discoveredAntigravity()
        assertEquals("Antigravity", catalog.harnessName)
        assertEquals(listOf("low", "medium", "high"), catalog.effortsFor("gemini-4-neon"))
        assertTrue(catalog.effortsFor("claude-opus-4-6-thinking").isEmpty())
        assertEquals("gemini-4-neon-high", catalog.variantFor("gemini-4-neon", "high"))
        assertEquals("gemini-4-neon-medium", catalog.variantFor("gemini-4-neon", null))
        assertEquals("claude-opus-4-6-thinking", catalog.variantFor("claude-opus-4-6-thinking", "high"))
        assertEquals("/model gemini-4-neon-low", ModelSwitchCommand.model(catalog, catalog.variantFor("gemini-4-neon", "low")))
        assertTrue(catalog.supportsCustomId)
    }

    @Test
    fun otherKnownAgentsKeepPickerAndCustomIdSupportWithoutCuratedLists() {
        val gemini = ModelSwitcher.catalogFor(terminal(argv = listOf("gemini")))!!
        assertEquals("Gemini CLI", gemini.harnessName)
        assertTrue(gemini.models.isEmpty())
        assertTrue(gemini.supportsCustomId)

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
        val claude = discoveredClaude()
        val sonnet = TerminalModelParser.detect(frame("Set model to sonnet"), claude)!!
        assertEquals("sonnet", sonnet.id)
        assertEquals("Claude Sonnet", sonnet.label)

        val codex = discoveredCodex()
        assertEquals("gpt-5.4", TerminalModelParser.detect(frame("Model set to gpt-5.4"), codex)?.id)

        val antigravity = discoveredAntigravity()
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
    fun parserReadsCodexExtraHighAsXhigh() {
        val codex = discoveredCodex()
        val detected = TerminalModelParser.detect(frame("GPT-5.4 · extra high"), codex)!!
        assertEquals("gpt-5.4", detected.id)
        assertEquals("xhigh", detected.effort)
    }

    @Test
    fun parserReadsFootersAndKeepsTheLastTwelveNonEmptyLines() {
        val claude = discoveredClaude()
        val footer = frame(
            """
            > a question about Sonnet pricing
            Claude Sonnet · 12% context left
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
        val claude = discoveredClaude()
        assertNull(TerminalModelParser.detect(frame("Build finished in 4.2 seconds"), claude))
        assertNull(TerminalModelParser.detect(frame("No model selected"), claude))
        assertNull(TerminalModelParser.detect(frame(""), claude))
    }

    @Test
    fun openCodeFooterResolvesSharedLabelsByProviderLabelLongestFirst() {
        val catalog = discoveredOpenCode()
        val withLongest = TerminalModelParser.detect(
            frame("Build · DeepSeek V4.1 Flash OpenCode Go · max"),
            catalog,
        )!!
        assertEquals("opencode-go/deepseek/deepseek-v4.1-flash", withLongest.id)
        assertEquals("max", withLongest.effort)
        assertFalse(withLongest.ambiguous)

        val withPlain = TerminalModelParser.detect(
            frame("Build · DeepSeek V4.1 Flash OpenCode · high"),
            catalog,
        )!!
        assertEquals("opencode/deepseek/deepseek-v4.1-flash", withPlain.id)
        assertEquals("high", withPlain.effort)
        assertFalse(withPlain.ambiguous)

        val withoutEffort = TerminalModelParser.detect(
            frame("Build · DeepSeek V4.1 Flash OpenCode Go"),
            catalog,
        )!!
        assertEquals("opencode-go/deepseek/deepseek-v4.1-flash", withoutEffort.id)
        assertEquals("default", withoutEffort.effort)

        val ambiguous = TerminalModelParser.detect(
            frame("Build · DeepSeek V4.1 Flash · high"),
            catalog,
        )!!
        assertTrue(ambiguous.ambiguous)
        assertFalse(
            TerminalModelParser.matchesTarget(
                ambiguous,
                "opencode-go/deepseek/deepseek-v4.1-flash",
                catalog,
            ),
        )
    }

    @Test
    fun aCustomConfirmationIsAcceptedOnlyWhenTheHarnessSupportsIds() {
        val claude = discoveredClaude()
        val custom = TerminalModelParser.detect(frame("Set model to my-company/model-v2"), claude)!!
        assertEquals("my-company/model-v2", custom.id)

        val opencode = ModelSwitcher.catalogFor(terminal(argv = listOf("opencode")))!!
        assertNull(TerminalModelParser.detect(frame("Set model to my-company/model-v2"), opencode))
    }

    @Test
    fun matchesTargetAcceptsAFamilyAndItsVariant() {
        val antigravity = discoveredAntigravity()
        val variant = DetectedModel("gemini-4-neon-high", "Gemini 4 Neon", "high")
        assertTrue(TerminalModelParser.matchesTarget(variant, "gemini-4-neon-high", antigravity))
        assertTrue(TerminalModelParser.matchesTarget(variant, "gemini-4-neon", antigravity))
        assertFalse(TerminalModelParser.matchesTarget(variant, "gemini-3.1-pro-high", antigravity))

        val claude = discoveredClaude()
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
