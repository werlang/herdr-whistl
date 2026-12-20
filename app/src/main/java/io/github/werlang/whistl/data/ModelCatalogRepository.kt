package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.chat.OpenCodeTranscriptCommand
import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.core.rpc.HcClient
import io.github.werlang.whistl.domain.Clock
import io.github.werlang.whistl.domain.DiscoveredModelCatalog
import io.github.werlang.whistl.domain.ModelCatalogDiscovery
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The outcome of querying a harness's live model catalog on a remote machine (SPEC §2.5).
 */
sealed interface ModelCatalogResult {
    /** The harness reported at least one model (freshly discovered or retained from the last good answer). */
    data class Ready(val catalog: DiscoveredModelCatalog) : ModelCatalogResult

    /**
     * Discovery failed, timed out, returned no models, or this harness exposes no discovery command, and no previous
     * good catalog is cached.
     */
    data object Unavailable : ModelCatalogResult
}

/**
 * Discovers live model catalogs from harnesses running on remote machines (SPEC §2.5).
 */
interface ModelCatalogRepository {
    /**
     * Queries (or serves from cache) the model catalog for [harnessId] on [machineId].
     *
     * @param machineId the machine hosting the agent.
     * @param harnessId the canonical harness id (`claude-code`, `opencode`, `codex`, `antigravity`, …).
     * @param force bypass the freshness window and run discovery now.
     */
    suspend fun discover(machineId: String, harnessId: String, force: Boolean = false): ModelCatalogResult

    /** The last good catalog already cached for [machineId] and [harnessId], or `null`. */
    fun cached(machineId: String, harnessId: String): DiscoveredModelCatalog? = null

    /**
     * Switches an OpenCode session's model and variant through the server API (SPEC §2.5).
     *
     * The default implementation refuses, so catalog sources without the command stay safe.
     *
     * @param machineId the machine hosting the agent.
     * @param sessionId the validated `ses_…` session id.
     * @param modelId the raw model id exactly as discovery reported it.
     * @param providerId the provider id reported by discovery.
     * @param variant the effort id, or `default` explicitly.
     * @return `true` only when the command exited 0 cleanly.
     */
    suspend fun switchOpenCodeModel(
        machineId: String,
        sessionId: String,
        modelId: String,
        providerId: String,
        variant: String,
    ): Boolean = false
}

/**
 * Runs fixed `machine.exec` discovery commands over the machine's live connection (SPEC §2.5).
 *
 * Results are cached per `(machineId, harnessId)` for [CACHE_TTL_MS] (60 s), or [RETRY_DELAY_MS] (5 s) while no catalog
 * has been discovered yet. A failed or empty refresh retains the last good catalog instead of wiping it or inventing
 * curated entries. OpenCode's cold server answers an empty list and fills in under a second, so an empty OpenCode
 * catalog is retried twice inside the same discover call before it counts as empty.
 *
 * @param machines the machines and their leases.
 * @param clock the time source; tests inject a controllable clock.
 */
class MachineModelCatalogRepository(
    private val machines: MachinesRepository,
    private val clock: Clock,
) : ModelCatalogRepository {
    private val locks = ConcurrentHashMap<CacheKey, Mutex>()
    private val cache = ConcurrentHashMap<CacheKey, CacheEntry>()

    override fun cached(machineId: String, harnessId: String): DiscoveredModelCatalog? =
        cache[CacheKey(machineId, harnessId)]?.lastGood

    override suspend fun discover(machineId: String, harnessId: String, force: Boolean): ModelCatalogResult {
        if (harnessId !in SUPPORTED_HARNESSES) return ModelCatalogResult.Unavailable
        val key = CacheKey(machineId, harnessId)
        val mutex = locks.getOrPut(key) { Mutex() }
        return mutex.withLock {
            val now = clock.nowMillis()
            val previous = cache[key]
            val retryDelay = if (previous?.lastGood == null) RETRY_DELAY_MS else CACHE_TTL_MS
            if (!force && previous != null && now - previous.attemptedAtMs < retryDelay) {
                return@withLock previous.lastGood?.let(ModelCatalogResult::Ready) ?: ModelCatalogResult.Unavailable
            }

            var fresh = queryMachine(machineId, harnessId)
            if (harnessId == "opencode") {
                var retries = 0
                // A cold OpenCode server answers `{"data":[]}` with exit 0 before it has loaded providers.
                while (fresh != null && fresh.isEmpty && retries < OPENCODE_EMPTY_RETRIES) {
                    retries++
                    delay(OPENCODE_EMPTY_RETRY_MS)
                    fresh = queryMachine(machineId, harnessId)
                }
            }
            val attemptedAt = clock.nowMillis()
            val chosen = fresh?.takeUnless { it.isEmpty } ?: previous?.lastGood
            cache[key] = CacheEntry(attemptedAtMs = attemptedAt, lastGood = chosen)
            chosen?.let(ModelCatalogResult::Ready) ?: ModelCatalogResult.Unavailable
        }
    }

    override suspend fun switchOpenCodeModel(
        machineId: String,
        sessionId: String,
        modelId: String,
        providerId: String,
        variant: String,
    ): Boolean {
        if (!OpenCodeTranscriptCommand.isValidSessionId(sessionId)) return false
        if (modelId.isBlank() || providerId.isBlank()) return false
        val payload = buildJsonObject {
            put(
                "model",
                buildJsonObject {
                    put("id", JsonPrimitive(modelId))
                    put("providerID", JsonPrimitive(providerId))
                    put("variant", JsonPrimitive(variant))
                },
            )
        }
        val data = Json.encodeToString(JsonObject.serializer(), payload)
        val argv = listOf("opencode", "api", "--data", data, "POST", "/api/session/$sessionId/model")
        val lease = try {
            machines.acquire(machineId)
        } catch (_: NoSuchElementException) {
            return false
        }
        return try {
            val client = lease.client() ?: return false
            val exec = client.machineExec(argv, timeoutSeconds = ModelCatalogDiscovery.DISCOVERY_TIMEOUT_SECONDS)
            exec.code == 0 && !exec.timedOut && !exec.truncated
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        } finally {
            withContext(NonCancellable) { lease.release() }
        }
    }

    private suspend fun queryMachine(machineId: String, harnessId: String): DiscoveredModelCatalog? {
        val lease = try {
            machines.acquire(machineId)
        } catch (_: NoSuchElementException) {
            return null
        }
        return try {
            val client = lease.client() ?: return null
            queryHarness(client, harnessId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            withContext(NonCancellable) { lease.release() }
        }
    }

    private suspend fun queryHarness(client: HcClient, harnessId: String): DiscoveredModelCatalog? = when (harnessId) {
        "claude-code" -> {
            val exec = client.machineExec(
                ModelCatalogDiscovery.CLAUDE_ARGV,
                timeoutSeconds = ModelCatalogDiscovery.DISCOVERY_TIMEOUT_SECONDS,
            )
            exec.usableStdout()?.let(ModelCatalogDiscovery::parseClaudeModelsResponse)
        }

        "opencode" -> coroutineScope {
            val modelsJob = async {
                runCatchingNonCancel {
                    client.machineExec(
                        ModelCatalogDiscovery.OPENCODE_MODELS_ARGV,
                        timeoutSeconds = ModelCatalogDiscovery.DISCOVERY_TIMEOUT_SECONDS,
                    )
                }
            }
            val providersJob = async {
                runCatchingNonCancel {
                    client.machineExec(
                        ModelCatalogDiscovery.OPENCODE_PROVIDERS_ARGV,
                        timeoutSeconds = ModelCatalogDiscovery.DISCOVERY_TIMEOUT_SECONDS,
                    )
                }
            }
            val modelsStdout = modelsJob.await()?.usableStdout() ?: return@coroutineScope null
            val providersStdout = providersJob.await()?.usableStdout()
            ModelCatalogDiscovery.parseOpenCodeModelsResponse(modelsStdout, providersStdout)
        }

        "codex" -> {
            val exec = client.machineExec(
                ModelCatalogDiscovery.CODEX_ARGV,
                timeoutSeconds = ModelCatalogDiscovery.DISCOVERY_TIMEOUT_SECONDS,
            )
            exec.usableStdout()?.let(ModelCatalogDiscovery::parseCodexModelsResponse)
        }

        "antigravity" -> {
            val exec = client.machineExec(
                ModelCatalogDiscovery.ANTIGRAVITY_ARGV,
                timeoutSeconds = ModelCatalogDiscovery.DISCOVERY_TIMEOUT_SECONDS,
            )
            exec.usableStdout()?.let(ModelCatalogDiscovery::parseAntigravityModelsOutput)
        }

        else -> null
    }

    private suspend inline fun <T> runCatchingNonCancel(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun ExecResult.usableStdout(): String? =
        if (code == 0 && !timedOut && !truncated && stdout.isNotBlank()) stdout else null

    private data class CacheKey(val machineId: String, val harnessId: String)

    private class CacheEntry(
        val attemptedAtMs: Long,
        val lastGood: DiscoveredModelCatalog?,
    )

    companion object {
        /** Standard cache and retry interval: 60 seconds (SPEC §2.5). */
        const val CACHE_TTL_MS: Long = 60_000L

        /** Faster retry while no catalog has been discovered yet, for every harness: 5 seconds (SPEC §2.5). */
        const val RETRY_DELAY_MS: Long = 5_000L

        /** Extra attempts for OpenCode's cold-server empty catalog answer. */
        const val OPENCODE_EMPTY_RETRIES: Int = 2

        /** Delay between those cold OpenCode attempts, in milliseconds. */
        const val OPENCODE_EMPTY_RETRY_MS: Long = 750L

        private val SUPPORTED_HARNESSES: Set<String> = setOf("claude-code", "opencode", "codex", "antigravity")
    }
}
