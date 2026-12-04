package io.github.werlang.whistl.support

import io.github.werlang.whistl.core.chat.ChatExec
import io.github.werlang.whistl.core.rpc.ExecResult
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs the production transcript argv on the test host with `HOME` pointed at a synthetic folder. It is the real fixed
 * shell command over synthetic `.claude` files: no real agent session is read, and no machine is contacted.
 *
 * Besides running the command it records every argv and can replace one result, so a reader test can inject a transport
 * failure, a timeout, a truncation, an exception or a malformed stdout without touching the script.
 *
 * @param home the fake home holding `.claude/sessions` and `.claude/projects`.
 * @param extraEnvironment extra variables for every command, for example a `PATH` that puts a simulated tool first.
 */
class LocalTranscriptExec(
    private val home: File,
    private val extraEnvironment: Map<String, String> = emptyMap(),
) : ChatExec {

    /** Every argv the reader asked for, in order. */
    val calls: MutableList<List<String>> = mutableListOf()

    /** A result to return once instead of running the command, or `null` to run it. */
    var nextResult: ExecResult? = null

    /** An exception to throw once instead of running the command, or `null` to run it. */
    var nextFailure: Exception? = null

    override suspend fun exec(argv: List<String>): ExecResult {
        calls += argv
        nextFailure?.let { failure ->
            nextFailure = null
            throw failure
        }
        nextResult?.let { result ->
            nextResult = null
            return result
        }
        val process = try {
            ProcessBuilder(argv)
                .redirectErrorStream(true)
                .apply {
                    environment()["HOME"] = home.absolutePath
                    environment().putAll(extraEnvironment)
                }
                .start()
        } catch (e: Exception) {
            return ExecResult(code = 127, stdout = "", stderr = "", timedOut = false, truncated = false)
        }
        val output = process.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        return ExecResult(
            code = if (finished) process.exitValue() else 124,
            stdout = output,
            stderr = "",
            timedOut = !finished,
            truncated = false,
        )
    }

    /** Forgets the recorded calls, keeping the injected result and failure. */
    fun clearCalls() {
        calls.clear()
    }

    companion object {
        private const val TIMEOUT_SECONDS: Long = 20L

        /** Whether this host has the POSIX tools the command needs. */
        fun available(): Boolean = try {
            val process = ProcessBuilder("sh", "-c", "command -v base64 >/dev/null && command -v tail >/dev/null && command -v head >/dev/null && command -v wc >/dev/null")
                .redirectErrorStream(true)
                .start()
            process.inputStream.readBytes()
            process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
        } catch (e: Exception) {
            false
        }
    }
}
