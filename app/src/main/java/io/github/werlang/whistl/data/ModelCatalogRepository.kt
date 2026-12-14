package io.github.werlang.whistl.data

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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
}

/**
 * Runs fixed `machine.exec` discovery commands over the machine's live connection (SPEC §2.5).
 *
 * Results are cached per `(machineId, harnessId)` for [CACHE_TTL_MS] (60 s), or [CODEX_RETRY_DELAY_MS] (5 s) for
 * Codex while no catalog has been discovered yet. A failed or empty refresh retains the last good catalog instead of
 * wiping it or inventing curated entries.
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
            val retryDelay = if (harnessId == "codex" && previous?.lastGood == null) {
                CODEX_RETRY_DELAY_MS
            } else {
                CACHE_TTL_MS
            }
            if (!force && previous != null && now - previous.attemptedAtMs < retryDelay) {
                return@withLock previous.lastGood?.let(ModelCatalogResult::Ready) ?: ModelCatalogResult.Unavailable
            }

            val fresh = queryMachine(machineId, harnessId)
            val attemptedAt = clock.nowMillis()
            val chosen = fresh?.takeUnless { it.isEmpty } ?: previous?.lastGood
            cache[key] = CacheEntry(attemptedAtMs = attemptedAt, lastGood = chosen)
            chosen?.let(ModelCatalogResult::Ready) ?: ModelCatalogResult.Unavailable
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

        /** Faster Codex retry while no catalog has been discovered yet: 5 seconds (SPEC §2.5). */
        const val CODEX_RETRY_DELAY_MS: Long = 5_000L

        private val SUPPORTED_HARNESSES: Set<String> = setOf("claude-code", "opencode", "codex", "antigravity")
    }
}
