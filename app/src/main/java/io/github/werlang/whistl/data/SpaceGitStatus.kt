package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.rpc.ExecResult
import io.github.werlang.whistl.domain.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Includes the folder so a cached count cannot follow a space to a different checkout. */
internal data class SpaceGitFolder(val id: String, val folder: String)

/** The two sortable metrics returned by a Git probe. */
internal data class SpaceGitCounts(val changes: Long, val ahead: Long)

/** Identifies the current checkout for the space's cached Git status. */
internal fun SpaceRecord.gitFolder(): SpaceGitFolder = SpaceGitFolder(id, folder)

/** One refresh event and the eligible machines' currently visible, non-blank folders. */
internal data class SpaceGitRefresh(val generation: Long?, val targets: Map<String, Set<SpaceGitFolder>>)

/** Last successful batch per machine, with a 30-second minimum between attempts even after a failure. */
internal class SpaceGitStatus(
    private val probe: SpaceGitProbe,
    private val clock: Clock,
) {
    private val snapshots = MutableStateFlow<Map<String, Map<SpaceGitFolder, SpaceGitCounts>>>(emptyMap())
    val values = snapshots.asStateFlow()

    /**
     * Refreshes eligible machines independently. A change to one machine's targets only refreshes that machine.
     * Leaving the screen, going offline, or leaving Git sort removes that target and cancels its pending read.
     */
    suspend fun observe(refreshes: Flow<SpaceGitRefresh>): Unit = coroutineScope {
        var previous = SpaceGitRefresh(null, emptyMap())
        val attempts = mutableMapOf<String, Long>()
        val jobs = mutableMapOf<String, Job>()
        refreshes.collect { refresh ->
            (jobs.keys - refresh.targets.keys).forEach { jobs.remove(it)?.cancel() }
            for ((machineId, folders) in refresh.targets) {
                if (refresh.generation == previous.generation && folders == previous.targets[machineId]) continue
                if (jobs[machineId]?.isActive == true) continue
                val now = clock.nowMillis()
                if (attempts[machineId]?.let { now - it < TTL_MS } == true) continue
                attempts[machineId] = now
                jobs[machineId] = launch {
                    val counts = probe.read(machineId, folders) ?: return@launch
                    snapshots.update { it + (machineId to counts) }
                }
            }
            previous = refresh
        }
    }

    private companion object {
        const val TTL_MS = 30_000L
    }
}

/** Uses the machine's existing lease and sends one exec for the whole batch of folders. */
internal class SpaceGitProbe(private val exec: suspend (String, List<String>) -> ExecResult?) {
    constructor(machines: MachinesRepository) : this({ machineId, argv ->
        val lease = machines.acquire(machineId)
        try {
            lease.client()?.machineExec(argv, timeoutSeconds = 9.0)
        } finally {
            withContext(NonCancellable) { lease.release() }
        }
    })

    /** Returns a complete batch, or null when the caller should keep the machine's last known values. */
    suspend fun read(machineId: String, folders: Set<SpaceGitFolder>): Map<SpaceGitFolder, SpaceGitCounts>? {
        if (folders.isEmpty()) return emptyMap()
        val argv = buildList {
            addAll(listOf("sh", "-c", SCRIPT, "whistl-spaces-git"))
            folders.forEach { (id, folder) ->
                add(id)
                add(folder)
            }
        }
        val result = try {
            withTimeoutOrNull(10_000L) { exec(machineId, argv) } ?: return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        if (result.code != 0 || result.timedOut || result.truncated) return null
        val counts = parseSpaceGitCounts(result.stdout, folders.mapTo(mutableSetOf()) { it.id }) ?: return null
        return folders.associateWith { counts.getValue(it.id) }
    }

    private companion object {
        // Keep folder and ID as argv. Count each XY column independently, as spaces-plus does.
        val SCRIPT = $$"""
            export LC_ALL=C
            while [ "$#" -ge 2 ]; do
                id=$1
                folder=$2
                shift 2
                case "$folder" in
                    '~') folder=$HOME ;;
                    '~/'*) folder="$HOME/${folder#\~/}" ;;
                esac
                if status=$(git -C "$folder" --no-optional-locks -c core.fsmonitor=false status --porcelain=v2 --branch --ahead-behind 2>&1); then
                    counts=$(printf '%s\n' "$status" | awk '
                        /^# branch\.ab [+][0-9]+ / { ahead = substr($3, 2) }
                        /^[?u] / { changes++ }
                        /^[12] / {
                            if (substr($2, 1, 1) != ".") changes++
                            if (substr($2, 2, 1) != ".") changes++
                        }
                        END { printf "%.0f\t%.0f", changes, ahead }
                    ') || exit 1
                else
                    case "$status" in
                        'fatal: not a git repository ('*) counts=$(printf '0\t0') ;;
                        *) exit 1 ;;
                    esac
                fi
                printf '%s\t%s\n' "$id" "$counts"
            done
        """.trimIndent()
    }
}

/** Rejects the whole response unless every requested ID occurs exactly once with two nonnegative counts. */
internal fun parseSpaceGitCounts(stdout: String, expected: Set<String>): Map<String, SpaceGitCounts>? {
    if (!stdout.endsWith('\n')) return null
    val parsed = mutableMapOf<String, SpaceGitCounts>()
    for (line in stdout.removeSuffix("\n").lineSequence()) {
        val fields = line.split('\t')
        if (fields.size != 3) return null
        val (id, changesText, aheadText) = fields
        if (id.isBlank() || id !in expected || id in parsed) return null
        val changes = changesText.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val ahead = aheadText.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        parsed[id] = SpaceGitCounts(changes, ahead)
    }
    return parsed.takeIf { it.keys == expected }
}
