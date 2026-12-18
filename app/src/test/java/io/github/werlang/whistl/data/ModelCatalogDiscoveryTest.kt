package io.github.werlang.whistl.data

import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.ModelCatalogDiscovery
import io.github.werlang.whistl.support.FakeCoreDoc
import io.github.werlang.whistl.support.MainDispatcherRule
import io.github.werlang.whistl.support.RecordingLog
import io.github.werlang.whistl.support.RepoStack
import io.github.werlang.whistl.support.eventsSnapshot
import io.github.werlang.whistl.support.snapshotPipe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Live model catalog discovery for all four harnesses (Claude stream-json, OpenCode `/api/model` + `/api/provider`,
 * Codex app-server `model/list`, Antigravity `agy models`), OpenCode's cold-server empty retry, cache TTLs with a 5 s
 * retry while no catalog exists, last-good retention, and honest unavailable degradation (SPEC §2.5).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelCatalogDiscoveryTest {

    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val log = RecordingLog()

    private class FakeClock(var now: Long = 100_000L) : Clock {
        override fun nowMillis(): Long = now
    }

    @Test
    fun discoversClaudeCatalogFromStreamJsonInitializeResponse() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        val seenArgvs = mutableListOf<List<String>>()
        h.core.execHandler = { argv ->
            seenArgvs += argv
            if (argv == ModelCatalogDiscovery.CLAUDE_ARGV) {
                FakeCoreDoc.ExecReply(
                    stdout = listOf(
                        """{"type":"system","subtype":"init"}""",
                        """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[""" +
                            """{"value":"default","displayName":"Default (recommended)","resolvedModel":"claude-sonnet-4-6","description":"Sonnet 4.6 for everyday work","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                            """{"value":"opus","displayName":"Opus","resolvedModel":"claude-opus-4-6","description":"Opus 4.6 for complex reasoning","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                            """{"value":"haiku","displayName":"Haiku","resolvedModel":"claude-haiku-4-5","description":"Fast answers","supportsEffort":false,"supportedEffortLevels":[]}""" +
                            """]}}}""",
                    ).joinToString("\n"),
                )
            } else {
                null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        val result = repo.discover("m1", "claude-code") as ModelCatalogResult.Ready

        assertTrue(ModelCatalogDiscovery.CLAUDE_ARGV in seenArgvs)
        assertEquals(listOf("default", "opus", "haiku"), result.catalog.models.map { it.id })
        assertEquals("Default (recommended)", result.catalog.models[0].label)
        assertEquals("Sonnet 4.6 for everyday work", result.catalog.models[0].description)
        assertEquals("claude-sonnet-4-6", result.catalog.models[0].resolvedId)
        assertEquals(listOf("low", "medium", "high", "max"), result.catalog.models[0].efforts)
        assertTrue(result.catalog.models[2].efforts.isEmpty())
    }

    @Test
    fun discoversOpenCodeCatalogWithProviderGroupsAndVariants() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        val seenArgvs = mutableListOf<List<String>>()
        h.core.execHandler = { argv ->
            seenArgvs += argv
            when (argv) {
                ModelCatalogDiscovery.OPENCODE_MODELS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """
                        {"data":[
                            {"modelID":"claude-sonnet-4-6","providerID":"anthropic","name":"Claude Sonnet 4.6","type":"chat","variants":[{"id":"low"},{"id":"high"}]},
                            {"modelID":"text-embedding-3","providerID":"openai","name":"Embedding","type":"embedding"},
                            {"modelID":"gpt-5.4","providerID":"openai","name":"GPT-5.4","variants":[]}
                        ]}
                    """.trimIndent(),
                )

                ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """{"data":[{"id":"anthropic","name":"Anthropic"},{"id":"openai","name":"OpenAI"}]}""",
                )

                else -> null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        val result = repo.discover("m1", "opencode") as ModelCatalogResult.Ready

        assertTrue(ModelCatalogDiscovery.OPENCODE_MODELS_ARGV in seenArgvs)
        assertTrue(ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV in seenArgvs)
        assertEquals(listOf("anthropic/claude-sonnet-4-6", "openai/gpt-5.4"), result.catalog.models.map { it.id })
        assertEquals("Anthropic", result.catalog.models[0].provider?.label)
        assertEquals("OpenAI", result.catalog.models[1].provider?.label)
        assertEquals(listOf("default", "low", "high"), result.catalog.models[0].efforts)
        assertTrue(result.catalog.models[1].efforts.isEmpty())
    }

    @Test
    fun discoversCodexCatalogFromAppServerModelListAndFiltersHidden() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.CODEX_ARGV) {
                FakeCoreDoc.ExecReply(
                    stdout = listOf(
                        """{"jsonrpc":"2.0","id":1,"result":{"userAgent":"herdr/0.165.0"}}""",
                        """{"jsonrpc":"2.0","id":2,"result":{"data":[""" +
                            """{"id":"gpt-5.4","model":"gpt-5.4","displayName":"GPT-5.4","description":"Latest flagship","defaultReasoningEffort":"medium","supportedReasoningEfforts":[{"reasoningEffort":"low"},{"reasoningEffort":"medium"},{"reasoningEffort":"high"},{"reasoningEffort":"xhigh"}]},""" +
                            """{"id":"internal-hidden","model":"internal-hidden","displayName":"Hidden","hidden":true},""" +
                            """{"id":"gpt-5.3-codex","model":"gpt-5.3-codex","displayName":"GPT-5.3 Codex","defaultReasoningEffort":"high","supportedReasoningEfforts":[{"reasoningEffort":"low"},{"reasoningEffort":"high"}]}""" +
                            """]}}""",
                    ).joinToString("\n"),
                )
            } else {
                null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        val result = repo.discover("m1", "codex") as ModelCatalogResult.Ready

        assertEquals(listOf("gpt-5.4", "gpt-5.3-codex"), result.catalog.models.map { it.id })
        assertEquals("Latest flagship", result.catalog.models[0].description)
        assertEquals("medium", result.catalog.models[0].defaultEffort)
        assertEquals(listOf("low", "medium", "high", "xhigh"), result.catalog.models[0].efforts)
        assertEquals("high", result.catalog.models[1].defaultEffort)
    }

    @Test
    fun discoversAntigravityCatalogAndGroupsEffortFamilies() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.ANTIGRAVITY_ARGV) {
                FakeCoreDoc.ExecReply(
                    stdout = "\u001b[1mID\t\tNAME\u001b[0m\n" +
                        "gemini-4-neon-high\tGemini 4 Neon (High)\n" +
                        "gemini-4-neon-low\tGemini 4 Neon (Low)\n" +
                        "gemini-4-neon-medium\tGemini 4 Neon (Medium)\n" +
                        "claude-opus-4-6-thinking\tClaude Opus 4.6 Thinking\n",
                )
            } else {
                null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        val result = repo.discover("m1", "antigravity") as ModelCatalogResult.Ready

        assertEquals(listOf("gemini-4-neon", "claude-opus-4-6-thinking"), result.catalog.models.map { it.id })
        assertEquals("Gemini 4 Neon", result.catalog.models[0].label)
        assertEquals(listOf("low", "medium", "high"), result.catalog.models[0].efforts)
        assertTrue(result.catalog.models[1].efforts.isEmpty())
        assertEquals(1, result.catalog.families.size)
        assertEquals("gemini-4-neon-high", result.catalog.families.single().variants.last().id)
    }

    @Test
    fun failureWithNoPriorCatalogReturnsUnavailableNeverCuratedList() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        h.core.execHandler = { argv ->
            if (argv == ModelCatalogDiscovery.CLAUDE_ARGV) {
                FakeCoreDoc.ExecReply(code = 127, stdout = "", stderr = "claude: not found")
            } else {
                null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", "claude-code"))
        assertNull(repo.cached("m1", "claude-code"))
    }

    @Test
    fun cachesForSixtySecondsRetainsLastGoodOnErrorAndRetriesCodexEveryFiveSecondsUntilReady() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        var claudeCalls = 0
        var claudeFail = false
        var codexCalls = 0
        var codexReady = false
        h.core.execHandler = { argv ->
            when (argv) {
                ModelCatalogDiscovery.CLAUDE_ARGV -> {
                    claudeCalls++
                    if (claudeFail) {
                        FakeCoreDoc.ExecReply(code = 1, stdout = "")
                    } else {
                        FakeCoreDoc.ExecReply(
                            stdout = """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[{"value":"sonnet","displayName":"Claude Sonnet","supportsEffort":true,"supportedEffortLevels":["low","high"]}]}}}""",
                        )
                    }
                }

                ModelCatalogDiscovery.CODEX_ARGV -> {
                    codexCalls++
                    if (!codexReady) {
                        FakeCoreDoc.ExecReply(code = 1, stdout = "")
                    } else {
                        FakeCoreDoc.ExecReply(
                            stdout = """{"jsonrpc":"2.0","id":2,"result":{"data":[{"id":"gpt-5.4","model":"gpt-5.4","displayName":"GPT-5.4"}]}}""",
                        )
                    }
                }

                else -> null
            }
        }
        h.addMachine()
        runCurrent()

        val clock = FakeClock(1_000L)
        val repo = MachineModelCatalogRepository(h.machines, clock)

        // Claude succeeds and caches for 60 s.
        assertTrue(repo.discover("m1", "claude-code") is ModelCatalogResult.Ready)
        assertEquals(1, claudeCalls)
        clock.now += 59_000L
        assertTrue(repo.discover("m1", "claude-code") is ModelCatalogResult.Ready)
        assertEquals(1, claudeCalls)

        // After 60 s, refresh fails → retains last good catalog.
        clock.now += 2_000L
        claudeFail = true
        val retained = repo.discover("m1", "claude-code") as ModelCatalogResult.Ready
        assertEquals(2, claudeCalls)
        assertEquals(listOf("sonnet"), retained.catalog.models.map { it.id })

        // Codex fails → retries after 5 s (not 60 s) until a catalog lands.
        assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", "codex"))
        assertEquals(1, codexCalls)
        clock.now += 4_000L
        assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", "codex"))
        assertEquals(1, codexCalls)
        clock.now += 2_000L
        codexReady = true
        val codexResult = repo.discover("m1", "codex") as ModelCatalogResult.Ready
        assertEquals(2, codexCalls)
        assertEquals(listOf("gpt-5.4"), codexResult.catalog.models.map { it.id })

        // Harness without discovery command makes zero machine.exec calls.
        val execsBefore = h.core.requests.count { it["method"].toString().contains("machine.exec") }
        assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", "gemini"))
        val execsAfter = h.core.requests.count { it["method"].toString().contains("machine.exec") }
        assertEquals(execsBefore, execsAfter)
    }

    @Test
    fun openCodeKeepsRawModelIdAndUniqueCatalogIdsWhenRawStartsWithProviderId() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        h.core.execHandler = { argv ->
            when (argv) {
                ModelCatalogDiscovery.OPENCODE_MODELS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """{"data":[""" +
                        """{"modelID":"openrouter/auto","providerID":"openrouter","name":"Auto Router","type":"chat","variants":[{"id":"high"}]},""" +
                        """{"modelID":"auto","providerID":"openrouter","name":"Auto Plain","type":"chat"}""" +
                        """]}""",
                )

                ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """{"data":[{"id":"openrouter","name":"OpenRouter"}]}""",
                )

                else -> null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        val result = repo.discover("m1", "opencode") as ModelCatalogResult.Ready
        val models = result.catalog.models
        assertEquals(listOf("openrouter/openrouter/auto", "openrouter/auto"), models.map { it.id })
        assertEquals(models.size, models.map { it.id }.distinct().size)
        assertEquals(listOf("openrouter/auto", "auto"), models.map { it.providerModelId })
    }

    @Test
    fun openCodeColdServerEmptyCatalogRetriesTwiceInOneDiscoverCall() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        var modelCalls = 0
        h.core.execHandler = { argv ->
            when (argv) {
                ModelCatalogDiscovery.OPENCODE_MODELS_ARGV -> {
                    modelCalls++
                    if (modelCalls < 3) {
                        FakeCoreDoc.ExecReply(stdout = """{"data":[]}""")
                    } else {
                        FakeCoreDoc.ExecReply(
                            stdout = """{"data":[{"modelID":"deepseek/deepseek-v4.1-flash","providerID":"opencode-go","name":"DeepSeek V4.1 Flash","type":"chat","variants":[{"id":"high"}]}]}""",
                        )
                    }
                }

                ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """{"data":[{"id":"opencode-go","name":"OpenCode Go"}]}""",
                )

                else -> null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        val result = repo.discover("m1", "opencode") as ModelCatalogResult.Ready
        assertEquals(3, modelCalls)
        assertEquals(listOf("opencode-go/deepseek/deepseek-v4.1-flash"), result.catalog.models.map { it.id })
        assertEquals("deepseek/deepseek-v4.1-flash", result.catalog.models.single().providerModelId)
        assertEquals("OpenCode Go", result.catalog.models.single().provider?.label)
    }

    @Test
    fun openCodeAlwaysEmptyCatalogIsUnavailableAfterThreeAttempts() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        var modelCalls = 0
        h.core.execHandler = { argv ->
            when (argv) {
                ModelCatalogDiscovery.OPENCODE_MODELS_ARGV -> {
                    modelCalls++
                    FakeCoreDoc.ExecReply(stdout = """{"data":[]}""")
                }

                ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """{"data":[]}""",
                )

                else -> null
            }
        }
        h.addMachine()
        runCurrent()

        val repo = MachineModelCatalogRepository(h.machines, FakeClock())
        assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", "opencode"))
        assertEquals(3, modelCalls)
        assertNull(repo.cached("m1", "opencode"))
    }

    @Test
    fun everyHarnessRetriesEveryFiveSecondsUntilReadyThenEverySixtySeconds() = runTest {
        val h = RepoStack(this)
        h.connector.eventsPipeFactory = { snapshotPipe(eventsSnapshot(1, emptyList())) }
        val calls = mutableMapOf<String, Int>()
        val ready = mutableSetOf<String>()
        h.core.execHandler = { argv ->
            when (argv) {
                ModelCatalogDiscovery.CLAUDE_ARGV -> {
                    calls["claude-code"] = (calls["claude-code"] ?: 0) + 1
                    if ("claude-code" in ready) {
                        FakeCoreDoc.ExecReply(
                            stdout = """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[{"value":"sonnet","displayName":"Claude Sonnet","supportsEffort":true,"supportedEffortLevels":["low","high"]}]}}}""",
                        )
                    } else {
                        FakeCoreDoc.ExecReply(code = 1)
                    }
                }

                ModelCatalogDiscovery.ANTIGRAVITY_ARGV -> {
                    calls["antigravity"] = (calls["antigravity"] ?: 0) + 1
                    if ("antigravity" in ready) {
                        FakeCoreDoc.ExecReply(stdout = "ID\tNAME\ngemini-4-neon-high\tGemini 4 Neon (High)\n")
                    } else {
                        FakeCoreDoc.ExecReply(code = 1)
                    }
                }

                ModelCatalogDiscovery.OPENCODE_MODELS_ARGV -> {
                    calls["opencode"] = (calls["opencode"] ?: 0) + 1
                    if ("opencode" in ready) {
                        FakeCoreDoc.ExecReply(
                            stdout = """{"data":[{"modelID":"glm/glm-5","providerID":"opencode-go","name":"GLM 5","type":"chat","variants":[{"id":"high"}]}]}""",
                        )
                    } else {
                        FakeCoreDoc.ExecReply(code = 1)
                    }
                }

                ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV -> FakeCoreDoc.ExecReply(
                    stdout = """{"data":[{"id":"opencode-go","name":"OpenCode Go"}]}""",
                )

                else -> null
            }
        }
        h.addMachine()
        runCurrent()

        val clock = FakeClock(1_000L)
        val repo = MachineModelCatalogRepository(h.machines, clock)
        for (harness in listOf("claude-code", "antigravity", "opencode")) {
            assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", harness))
            assertEquals(1, calls[harness])
            clock.now += 4_000L
            assertEquals(ModelCatalogResult.Unavailable, repo.discover("m1", harness))
            assertEquals(1, calls[harness])
            clock.now += 2_000L
            ready += harness
            assertTrue(repo.discover("m1", harness) is ModelCatalogResult.Ready)
            assertEquals(2, calls[harness])
            clock.now += 59_000L
            assertTrue(repo.discover("m1", harness) is ModelCatalogResult.Ready)
            assertEquals(2, calls[harness])
            clock.now += 2_000L
            assertTrue(repo.discover("m1", harness) is ModelCatalogResult.Ready)
            assertEquals(3, calls[harness])
        }
    }
}
