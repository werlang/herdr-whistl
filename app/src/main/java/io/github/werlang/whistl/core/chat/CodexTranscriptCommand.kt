package io.github.werlang.whistl.core.chat

import java.util.Base64

/** One locate request for the fixed Codex transcript command. */
internal data class CodexLocateRequest(
    val cwd: String,
    val createdMs: Long,
    val resumeId: String? = null,
    val pid: String? = null,
    val maxCandidates: Int = CodexTranscriptCommand.DEFAULT_MAX_CANDIDATES,
    val metaMaxBytes: Int = CodexTranscriptCommand.MAX_META_BYTES,
)

/** One read request for the fixed Codex transcript command. With [indexBlock] it scans that many bytes for prompts. */
internal data class CodexReadRequest(
    val relPath: String,
    val offset: Long = -1L,
    val maxBytes: Int = CodexTranscriptCommand.MAX_BYTES,
    val endOffset: Long? = null,
    val indexBlock: Long? = null,
)

/** Why a read produced no frame. These are fixed values, never the machine's message. */
internal enum class CodexTranscriptError {
    /** The machine has no `base64` program. */
    NoBase64,

    /** The machine reported no `HOME` and no `CODEX_HOME`. */
    NoHome,

    /** The output was not the command's frame, or a section was truncated or invalid. */
    Malformed,
}

/** One parsed locate result.
 *
 * @property candidates every rollout the bounded locate window returned.
 * @property windowTruncated whether the command stopped at its candidate limit while exact-cwd rollouts remained, so a
 *   single candidate may not be the only plausible one.
 */
internal data class CodexLocateFrame(
    val candidates: List<CodexCandidate>,
    val windowTruncated: Boolean = false,
)

/**
 * One parsed read result.
 *
 * @property filePresent whether the rollout still exists.
 * @property size the file size before the data was read.
 * @property start the file offset [data] starts at.
 * @property data the returned bytes, already decoded from base64.
 * @property session the first line parsed from every read that touched the file, or `null` when it was absent or not a
 *   valid session line.
 */
internal data class CodexTranscriptFrame(
    val filePresent: Boolean,
    val size: Long,
    val start: Long,
    val data: ByteArray,
    val session: CodexSessionMeta?,
)

/**
 * The fixed `machine.exec` command that locates and reads a Codex CLI JSONL rollout (SPEC §2.5, §5).
 *
 * The script body is an asset and is constant; [locateArgv] and [readArgv] only append positional parameters, quoted by
 * the shell. The command is read-only and writes nothing on the machine. [parseLocate] and [parseRead] never throw:
 * unexpected output is [CodexTranscriptError.Malformed].
 */
internal object CodexTranscriptCommand {
    /** The most bytes one transcript read may return (256 KiB). */
    const val MAX_BYTES: Int = 256 * 1024

    /** The most candidates one locate call may return. */
    const val DEFAULT_MAX_CANDIDATES: Int = 16

    /** The most bytes of a rollout's first line the locate/read commands return. */
    const val MAX_META_BYTES: Int = 64 * 1024

    /** The asset path of the fixed shell body. */
    const val ASSET_PATH: String = "chat/codex-transcript.sh"

    private const val HEADER: String = "@whistl-codex 1"
    private const val END: String = "@end"
    private const val CANDIDATE_PREFIX: String = "@candidate "
    private const val MTIME_PREFIX: String = "@mtime "
    private const val SIZE_PREFIX: String = "@size "
    private const val META: String = "@meta"
    private const val MORE_PREFIX: String = "@more "
    private const val FILE_PREFIX: String = "@file "
    private const val START_PREFIX: String = "@start "
    private const val SESSION: String = "@session"
    private const val DATA: String = "@data"
    private const val ERROR_PREFIX: String = "@error "
    private const val OPEN_PREFIX: String = "@open "
    private const val POSITIONAL_NAME: String = "whistl-codex"

    private val PID: Regex = Regex("^[1-9][0-9]{0,9}$")

    /**
     * Builds the argv for one locate call.
     *
     * @throws IllegalArgumentException when the cwd is empty/contains a control character, the creation time is negative,
     *   the resume id is not a UUID, or the PID is not a positive decimal.
     */
    fun locateArgv(script: String, request: CodexLocateRequest): List<String> {
        require(
            request.cwd.isNotEmpty() && request.cwd.none { it == '\n' || it == '\r' || it == '\u0000' || it.code < 0x20 },
        ) { "cwd must be a non-empty single-line path" }
        require(request.createdMs >= 0L) { "createdMs must be non-negative" }
        val resume = request.resumeId.orEmpty()
        if (resume.isNotEmpty()) {
            require(CodexResumeId.matches(resume)) { "resume id must be a UUID" }
        }
        val pid = request.pid.orEmpty()
        if (pid.isNotEmpty()) {
            require(PID.matches(pid)) { "pid must be a positive decimal of at most ten digits" }
        }
        val maxCandidates = request.maxCandidates.coerceIn(1, DEFAULT_MAX_CANDIDATES)
        val metaMax = request.metaMaxBytes.coerceIn(1, MAX_META_BYTES)
        return listOf(
            "sh",
            "-c",
            script,
            POSITIONAL_NAME,
            "locate",
            request.cwd,
            request.createdMs.toString(),
            resume,
            pid,
            maxCandidates.toString(),
            metaMax.toString(),
        )
    }

    /**
     * Builds the argv for one rollout read.
     *
     * @throws IllegalArgumentException when the relative path is not a rollout under the sessions directory, the offset is
     *   below `-1`, or the end offset precedes a non-negative start.
     */
    fun readArgv(script: String, request: CodexReadRequest): List<String> {
        require(CodexRolloutPath.matches(request.relPath)) { "relPath must be a Codex rollout path" }
        require(!request.relPath.contains("..")) { "relPath must not contain .." }
        require(request.offset >= -1L) { "offset must be -1 or non-negative" }
        val end = request.endOffset
        require(end == null || end >= 0L) { "end offset must be non-negative" }
        require(end == null || request.offset < 0L || end >= request.offset) { "end offset must not precede the start" }
        val block = request.indexBlock
        require(block == null || (request.offset >= 0L && block > 0L)) { "an index scan needs a position and a block" }
        val maxBytes = request.maxBytes.coerceIn(1, MAX_BYTES)
        return listOf(
            "sh",
            "-c",
            script,
            POSITIONAL_NAME,
            if (block != null) "index" else "read",
            request.relPath,
            request.offset.toString(),
            maxBytes.toString(),
            (block ?: end)?.toString().orEmpty(),
            MAX_META_BYTES.toString(),
        )
    }

    /**
     * Parses one locate result.
     *
     * @param stdout the command's standard output.
     * @return the candidates, or a fixed error.
     */
    fun parseLocate(stdout: String): Result<CodexLocateFrame> {
        val lines = stdout.split('\n').map { it.trimEnd('\r') }
        var index = skipBlank(lines, 0)
        if (index >= lines.size) return failure(CodexTranscriptError.Malformed)
        if (lines[index].trim() != HEADER) return headerError(lines[index].trim())
        index++

        val candidates = ArrayList<CodexCandidate>()
        var relPath: String? = null
        var mtime = 0L
        var size = 0L
        var open = false
        var meta: CodexSessionMeta? = null
        var candidateSeen = false
        var more = false
        var moreSeen = false
        var ended = false

        fun flush() {
            val path = relPath ?: return
            candidates += CodexCandidate(relPath = path, mtimeMs = mtime, size = size, openByPid = open, meta = meta)
        }

        while (index < lines.size) {
            val line = lines[index].trim()
            if (line.isEmpty()) {
                index++
                continue
            }
            when {
                line == END -> {
                    flush()
                    ended = true
                    index++
                    break
                }

                line.startsWith(CANDIDATE_PREFIX) -> {
                    flush()
                    val path = line.removePrefix(CANDIDATE_PREFIX).trim()
                    if (!CodexRolloutPath.matches(path) || path.contains("..")) return failure(CodexTranscriptError.Malformed)
                    relPath = path
                    mtime = 0L
                    size = 0L
                    open = false
                    meta = null
                    candidateSeen = true
                    index++
                }

                line.startsWith(OPEN_PREFIX) -> {
                    if (!candidateSeen) return failure(CodexTranscriptError.Malformed)
                    open = when (line.removePrefix(OPEN_PREFIX).trim()) {
                        "1" -> true
                        "0" -> false
                        else -> return failure(CodexTranscriptError.Malformed)
                    }
                    index++
                }

                line.startsWith(MTIME_PREFIX) -> {
                    if (!candidateSeen) return failure(CodexTranscriptError.Malformed)
                    mtime = line.removePrefix(MTIME_PREFIX).trim().toLongOrNull()
                        ?.takeIf { it >= 0L } ?: return failure(CodexTranscriptError.Malformed)
                    index++
                }

                line.startsWith(SIZE_PREFIX) -> {
                    if (!candidateSeen) return failure(CodexTranscriptError.Malformed)
                    size = line.removePrefix(SIZE_PREFIX).trim().toLongOrNull()
                        ?.takeIf { it >= 0L } ?: return failure(CodexTranscriptError.Malformed)
                    index++
                }

                line == META -> {
                    if (!candidateSeen) return failure(CodexTranscriptError.Malformed)
                    val payload = payload(lines, index + 1)
                    meta = CodexSessionMeta.parse(payload.bytes)
                    index = payload.next
                }

                line.startsWith(MORE_PREFIX) -> {
                    if (moreSeen) return failure(CodexTranscriptError.Malformed)
                    moreSeen = true
                    more = when (line.removePrefix(MORE_PREFIX).trim()) {
                        "1" -> true
                        "0" -> false
                        else -> return failure(CodexTranscriptError.Malformed)
                    }
                    index++
                }

                line.startsWith(ERROR_PREFIX) -> return failure(errorOf(line))
                line.startsWith("@") -> return failure(CodexTranscriptError.Malformed)
                else -> return failure(CodexTranscriptError.Malformed)
            }
        }
        if (!ended) return failure(CodexTranscriptError.Malformed)
        if (index < lines.size && lines.drop(index).any { it.isNotBlank() }) {
            return failure(CodexTranscriptError.Malformed)
        }
        return Result.success(CodexLocateFrame(candidates = candidates, windowTruncated = more))
    }

    /**
     * Parses one read result.
     *
     * @param stdout the command's standard output.
     * @return the read frame, or a fixed error.
     */
    fun parseRead(stdout: String): Result<CodexTranscriptFrame> {
        val lines = stdout.split('\n').map { it.trimEnd('\r') }
        var index = skipBlank(lines, 0)
        if (index >= lines.size) return failure(CodexTranscriptError.Malformed)
        if (lines[index].trim() != HEADER) return headerError(lines[index].trim())
        index++

        var filePresent = false
        var fileSeen = false
        var size = 0L
        var start = 0L
        var sizeSeen = false
        var startSeen = false
        var data = ByteArray(0)
        var dataSeen = false
        var session: CodexSessionMeta? = null
        var ended = false

        while (index < lines.size) {
            val line = lines[index].trim()
            if (line.isEmpty()) {
                index++
                continue
            }
            when {
                line == END -> {
                    ended = true
                    index++
                    break
                }

                line.startsWith(FILE_PREFIX) -> {
                    if (fileSeen) return failure(CodexTranscriptError.Malformed)
                    fileSeen = true
                    when (line.removePrefix(FILE_PREFIX).trim()) {
                        "missing" -> filePresent = false
                        "direct" -> filePresent = true
                        else -> return failure(CodexTranscriptError.Malformed)
                    }
                    index++
                }

                line.startsWith(SIZE_PREFIX) -> {
                    val value = line.removePrefix(SIZE_PREFIX).trim().toLongOrNull()
                    if (value == null || value < 0L) return failure(CodexTranscriptError.Malformed)
                    size = value
                    sizeSeen = true
                    index++
                }

                line.startsWith(START_PREFIX) -> {
                    val value = line.removePrefix(START_PREFIX).trim().toLongOrNull()
                    if (value == null || value < 0L) return failure(CodexTranscriptError.Malformed)
                    start = value
                    startSeen = true
                    index++
                }

                line == SESSION -> {
                    val payload = payload(lines, index + 1)
                    session = CodexSessionMeta.parse(payload.bytes)
                    index = payload.next
                }

                line == DATA -> {
                    if (dataSeen) return failure(CodexTranscriptError.Malformed)
                    dataSeen = true
                    val payload = payload(lines, index + 1)
                    data = payload.bytes ?: return failure(CodexTranscriptError.Malformed)
                    index = payload.next
                }

                line.startsWith(ERROR_PREFIX) -> return failure(errorOf(line))
                line.startsWith("@") -> return failure(CodexTranscriptError.Malformed)
                else -> return failure(CodexTranscriptError.Malformed)
            }
        }

        if (!ended || !fileSeen) return failure(CodexTranscriptError.Malformed)
        if (index < lines.size && lines.drop(index).any { it.isNotBlank() }) {
            return failure(CodexTranscriptError.Malformed)
        }
        if (!filePresent) {
            size = 0L
            start = 0L
            data = ByteArray(0)
        } else if (!sizeSeen || !startSeen || !dataSeen) {
            return failure(CodexTranscriptError.Malformed)
        }
        return Result.success(
            CodexTranscriptFrame(
                filePresent = filePresent,
                size = size,
                start = start,
                data = data,
                session = session,
            ),
        )
    }

    private fun failure(error: CodexTranscriptError): Result<Nothing> = Result.failure(CodexTranscriptErrorException(error))

    private fun headerError(line: String): Result<Nothing> =
        if (line.startsWith(ERROR_PREFIX)) failure(errorOf(line)) else failure(CodexTranscriptError.Malformed)

    private fun errorOf(line: String): CodexTranscriptError =
        when (line.removePrefix(ERROR_PREFIX).trim()) {
            "nobase64" -> CodexTranscriptError.NoBase64
            "nohome" -> CodexTranscriptError.NoHome
            else -> CodexTranscriptError.Malformed
        }

    private fun skipBlank(lines: List<String>, from: Int): Int {
        var index = from
        while (index < lines.size && lines[index].isBlank()) index++
        return index
    }

    /** A base64 payload and the index of the section line after it. */
    private data class Payload(val next: Int, val bytes: ByteArray?)

    /** Collects base64 lines until the next section header, stripping the whitespace GNU base64 wraps with. */
    private fun payload(lines: List<String>, from: Int): Payload {
        val encoded = StringBuilder()
        var index = from
        while (index < lines.size && !lines[index].trim().startsWith("@")) {
            encoded.append(lines[index])
            index++
        }
        val clean = encoded.toString().filterNot { it.isWhitespace() }
        return try {
            Payload(index, Base64.getDecoder().decode(clean))
        } catch (e: IllegalArgumentException) {
            Payload(index, null)
        }
    }
}

/** Carries the fixed parse error through [Result]; the message is the enum name, never machine output. */
internal class CodexTranscriptErrorException(val error: CodexTranscriptError) : Exception(error.name)
