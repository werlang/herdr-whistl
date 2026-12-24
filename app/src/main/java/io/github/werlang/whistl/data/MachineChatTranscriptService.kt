package io.github.werlang.whistl.data

import io.github.werlang.whistl.core.chat.AntigravityTranscriptAdapter
import io.github.werlang.whistl.core.chat.ChatExec
import io.github.werlang.whistl.core.chat.ChatHarnessAdapter
import io.github.werlang.whistl.core.chat.ChatHarnessIdentity
import io.github.werlang.whistl.core.chat.ChatHarnessNames
import io.github.werlang.whistl.core.chat.ChatTranscriptReader
import io.github.werlang.whistl.core.chat.ChatTranscriptService
import io.github.werlang.whistl.core.chat.ClaudeTranscriptAdapter
import io.github.werlang.whistl.core.chat.CodexTranscriptAdapter
import io.github.werlang.whistl.core.chat.OpenCodeTranscriptAdapter
import io.github.werlang.whistl.core.rpc.HcClient
import io.github.werlang.whistl.core.rpc.TransportLost
import io.github.werlang.whistl.domain.Terminal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * [ChatTranscriptService] over the machine's live connection (SPEC §2.5). Each read takes the machine's lease for the
 * duration of one `machine.exec`, so the chat never opens a second session, installs anything or writes a temporary file
 * on the machine. The adapters are the only harness-specific part; every other harness is named here and never polled.
 *
 * @param machines the machines and their leases.
 * @param claudeScript the fixed Claude Code transcript shell body, read once from the app's assets.
 * @param codexScript the fixed Codex transcript shell body, read once from the app's assets.
 * @param openCodeScript the fixed OpenCode SQLite reader, read once from the app's assets.
 * @param antigravityScript the fixed Antigravity JSONL reader, read once from the app's assets.
 * @param adapters the harnesses this build can read, in match order.
 */
class MachineChatTranscriptService(
    private val machines: MachinesRepository,
    claudeScript: String,
    codexScript: String,
    openCodeScript: String,
    antigravityScript: String,
    private val adapters: List<ChatHarnessAdapter> = listOf(
        ClaudeTranscriptAdapter(claudeScript),
        CodexTranscriptAdapter(codexScript),
        OpenCodeTranscriptAdapter(openCodeScript),
        AntigravityTranscriptAdapter(antigravityScript),
    ),
) : ChatTranscriptService {
    override fun identify(terminal: Terminal): ChatHarnessIdentity {
        val adapter = adapters.firstOrNull { it.matches(terminal) }
        return if (adapter != null) {
            ChatHarnessIdentity.Supported(
                adapterId = adapter.id,
                displayName = ChatHarnessNames.supported(adapter.id),
            )
        } else {
            ChatHarnessIdentity.Unsupported(ChatHarnessNames.unsupported(terminal))
        }
    }

    override fun open(machineId: String, terminal: Terminal): ChatTranscriptReader? =
        adapters.firstOrNull { it.matches(terminal) }?.open(machineId, terminal, execFor(machineId))

    private fun execFor(machineId: String): ChatExec = ChatExec { argv ->
        onClient(machineId) { client -> client.machineExec(argv) }
            ?: throw TransportLost("the machine is not connected")
    }

    /**
     * Runs [block] on the live client under a short lease. Releasing the lease does not close the machine's session while
     * the Agent screen still holds its terminal lease.
     */
    private suspend fun <T> onClient(machineId: String, block: suspend (HcClient) -> T): T? {
        val lease = try {
            machines.acquire(machineId)
        } catch (e: NoSuchElementException) {
            return null
        }
        var client: HcClient? = null
        return try {
            val live = lease.client() ?: return null
            client = live
            block(live)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TransportLost) {
            client?.let { lease.reportLost(it, e) }
            null
        } catch (e: Exception) {
            null
        } finally {
            withContext(NonCancellable) { lease.release() }
        }
    }
}
