package io.github.werlang.whistl.core.chat

import java.util.Base64

/**
 * One locate request for the fixed Antigravity transcript command.
 *
 * @property sessionHintFromInitial `true` for a caller that knows the hint is only a weak initial-argv reading; the
 *   command then receives priority `0` and a missing transcript falls through to the metadata proof. The reader sends
 *   `false` for every resume flag: a descriptor or loaded conversation still wins by order, while a valid hint with no
 *   transcript yet must wait for its UUID instead of adopting another conversation.
 */
internal data class AntigravityLocateRequest(
    val cwd: String,
    val createdMs: Long,
    val sessionHint: String? = null,
    val sessionHintFromInitial: Boolean = false,
    val pid: String? = null,
    val currentRelPath: String? = null,
    val maxCandidates: Int = AntigravityTranscriptCommand.DEFAULT_MAX_CANDIDATES,
)

/** One read request for the fixed Antigravity transcript command. With [indexBlock] it scans that many bytes for prompts. */
internal data class AntigravityReadRequest(
    val relPath: String,
    val offset: Long = -1L,
    val maxBytes: Int = AntigravityTranscriptCommand.MAX_BYTES,
    val endOffset: Long? = null,
    val indexBlock: Long? = null,
)

/** Why a locate or read produced no frame. These are fixed values, never the machine's message. */
internal enum class AntigravityTranscriptError {
    /** The machine has no `base64` program. */
    NoBase64,

    /** The machine reported no `HOME`. */
    NoHome,

    /** The output was not the command's frame, or a section was truncated or invalid. */
    Malformed,
}

/** One parsed locate candidate. */
internal data class AntigravityCandidate(
    val relPath: String,
    val sessionId: String,
    val openByPid: Boolean,
    val hinted: Boolean,
    val createdMs: Long,
    val mtimeMs: Long,
    val size: Long,
    /** `true` when a root `conversation_summaries.db` entry names the terminal's exact decoded workspace path. */
    val cwdProven: Boolean,
)

/**
 * One locate result.
 *
 * @property candidates every candidate the bounded locate call returned.
 * @property windowTruncated whether the metadata fallback stopped at its candidate cap before every exact-workspace
 *   conversation.
 */
internal data class AntigravityLocateFrame(
    val candidates: List<AntigravityCandidate>,
    val windowTruncated: Boolean = false,
)

/**
 * One parsed read result.
 *
 * @property filePresent whether the transcript still exists.
 * @property size the file size before the data was read.
 * @property start the file offset [data] starts at.
 * @property data the returned bytes, already decoded from base64.
 * @property fileId the device and inode the file had, or `null` when the host could not report it.
 */
internal data class AntigravityTranscriptFrame(
    val filePresent: Boolean,
    val size: Long,
    val start: Long,
    val data: ByteArray,
    val fileId: String?,
)

/**
 * The fixed `machine.exec` command that locates and reads an Antigravity CLI JSONL transcript (SPEC §2.5, §5).
 *
 * The shell body is an asset and is constant; [locateArgv] and [readArgv] only append separate positional parameters. The
 * command is read-only and writes nothing on the machine; its optional metadata helper opens SQLite read-only. [parseLocate]
 * and [parseRead] never throw: unexpected output is [AntigravityTranscriptError.Malformed].
 */
internal object AntigravityTranscriptCommand {
    /** The most bytes one transcript read may return (256 KiB). */
    const val MAX_BYTES: Int = 256 * 1024

    /** The most candidates one locate call may return. */
    const val DEFAULT_MAX_CANDIDATES: Int = 16

    /** The asset path of the fixed shell body. */
    const val ASSET_PATH: String = "chat/antigravity-transcript.sh"

    private const val HEADER: String = "@whistl-antigravity 1"
    private const val END: String = "@end"
    private const val CANDIDATE_PREFIX: String = "@candidate "
    private const val OPEN_PREFIX: String = "@open "
    private const val HINT_PREFIX: String = "@hint "
    private const val CREATED_PREFIX: String = "@created "
    private const val MTIME_PREFIX: String = "@mtime "
    private const val SIZE_PREFIX: String = "@size "
    private const val CWD_PREFIX: String = "@cwd "
    private const val MORE_PREFIX: String = "@more "
    private const val FILE_PREFIX: String = "@file "
    private const val FILE_ID_PREFIX: String = "@fileid "
    private const val START_PREFIX: String = "@start "
    private const val DATA: String = "@data"
    private const val ERROR_PREFIX: String = "@error "
    private const val POSITIONAL_NAME: String = "whistl-antigravity"

    private val SESSION_ID: Regex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val REL_PATH: Regex = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}" +
            "/\\.system_generated/logs/transcript(_full)?\\.jsonl$",
    )
    private val PID: Regex = Regex("^[1-9][0-9]{0,9}$")
    private val FILE_ID: Regex = Regex("^[0-9A-Fa-f:.-]{1,64}$")

    /**
     * Builds the argv for one locate call.
     *
     * The cwd may be empty: the core's cwd is optional, and hint/PID discovery must still run without it. An empty
     * cwd only disables the metadata fallback inside the command.
     *
     * @throws IllegalArgumentException when the cwd carries a control character, the creation time is negative, the
     *   hint is not a UUID, the PID is not a positive decimal, or the current path is not a transcript.
     */
    fun locateArgv(script: String, request: AntigravityLocateRequest): List<String> {
        require(
            request.cwd.none { it == '\n' || it == '\r' || it == '\u0000' || it.code < 0x20 },
        ) { "cwd must be a single-line path" }
        require(request.createdMs >= 0L) { "createdMs must be non-negative" }
        val hint = request.sessionHint.orEmpty()
        if (hint.isNotEmpty()) require(SESSION_ID.matches(hint)) { "session hint must be a UUID" }
        val pid = request.pid.orEmpty()
        if (pid.isNotEmpty()) require(PID.matches(pid)) { "pid must be a positive decimal of at most ten digits" }
        val current = request.currentRelPath.orEmpty()
        if (current.isNotEmpty()) {
            require(REL_PATH.matches(current) && !current.contains("..")) { "current path must be an Antigravity transcript" }
        }
        val limit = request.maxCandidates.coerceIn(1, DEFAULT_MAX_CANDIDATES)
        return listOf(
            "sh",
            "-c",
            script,
            POSITIONAL_NAME,
            "locate",
            request.cwd,
            request.createdMs.toString(),
            hint,
            pid,
            limit.toString(),
            current,
            // 1 = a strong hint that waits for its UUID, 0 = a weak initial-argv hint that may fall through.
            if (request.sessionHintFromInitial) "0" else "1",
        )
    }

    /**
     * Builds the argv for one transcript read.
     *
     * @throws IllegalArgumentException when the relative path is not an Antigravity transcript, the offset is below
     *   `-1`, or the end offset precedes a non-negative start.
     */
    fun readArgv(script: String, request: AntigravityReadRequest): List<String> {
        require(REL_PATH.matches(request.relPath)) { "relPath must be an Antigravity transcript path" }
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
        )
    }

    /**
     * Parses one locate result.
     *
     * @param stdout the command's standard output.
     * @return the candidates, or a fixed error.
     */
    fun parseLocate(stdout: String): Result<AntigravityLocateFrame> {
        val lines = stdout.split('\n').map { it.trimEnd('\r') }
        var index = skipBlank(lines, 0)
        if (index >= lines.size) return failure(AntigravityTranscriptError.Malformed)
        if (lines[index].trim() != HEADER) return headerError(lines[index].trim())
        index++

        val candidates = ArrayList<AntigravityCandidate>()
        var relPath: String? = null
        var sessionId: String? = null
        var open = false
        var hinted = false
        var createdMs = 0L
        var mtimeMs = 0L
        var size = 0L
        var cwdProven = false
        var candidateSeen = false
        var more = false
        var moreSeen = false
        var ended = false

        fun flush() {
            val path = relPath ?: return
            val id = sessionId ?: return
            candidates += AntigravityCandidate(
                relPath = path,
                sessionId = id,
                openByPid = open,
                hinted = hinted,
                createdMs = createdMs,
                mtimeMs = mtimeMs,
                size = size,
                cwdProven = cwdProven,
            )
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
                    if (!REL_PATH.matches(path) || path.contains("..")) {
                        return failure(AntigravityTranscriptError.Malformed)
                    }
                    relPath = path
                    sessionId = path.substringBefore('/')
                    open = false
                    hinted = false
                    createdMs = 0L
                    mtimeMs = 0L
                    size = 0L
                    cwdProven = false
                    candidateSeen = true
                    index++
                }

                line.startsWith(OPEN_PREFIX) -> {
                    if (!candidateSeen) return failure(AntigravityTranscriptError.Malformed)
                    open = flag(line.removePrefix(OPEN_PREFIX)) ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(HINT_PREFIX) -> {
                    if (!candidateSeen) return failure(AntigravityTranscriptError.Malformed)
                    hinted = flag(line.removePrefix(HINT_PREFIX)) ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(CREATED_PREFIX) -> {
                    if (!candidateSeen) return failure(AntigravityTranscriptError.Malformed)
                    createdMs = number(line, CREATED_PREFIX)
                        ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(MTIME_PREFIX) -> {
                    if (!candidateSeen) return failure(AntigravityTranscriptError.Malformed)
                    mtimeMs = number(line, MTIME_PREFIX)
                        ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(SIZE_PREFIX) -> {
                    if (!candidateSeen) return failure(AntigravityTranscriptError.Malformed)
                    size = number(line, SIZE_PREFIX)
                        ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(CWD_PREFIX) -> {
                    if (!candidateSeen) return failure(AntigravityTranscriptError.Malformed)
                    cwdProven = flag(line.removePrefix(CWD_PREFIX)) ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(MORE_PREFIX) -> {
                    if (moreSeen) return failure(AntigravityTranscriptError.Malformed)
                    moreSeen = true
                    more = flag(line.removePrefix(MORE_PREFIX)) ?: return failure(AntigravityTranscriptError.Malformed)
                    index++
                }

                line.startsWith(ERROR_PREFIX) -> return failure(errorOf(line))
                line.startsWith("@") -> return failure(AntigravityTranscriptError.Malformed)
                else -> return failure(AntigravityTranscriptError.Malformed)
            }
        }
        if (!ended) return failure(AntigravityTranscriptError.Malformed)
        if (index < lines.size && lines.drop(index).any { it.isNotBlank() }) {
            return failure(AntigravityTranscriptError.Malformed)
        }
        return Result.success(AntigravityLocateFrame(candidates = candidates, windowTruncated = more))
    }

    /**
     * Parses one read result.
     *
     * @param stdout the command's standard output.
     * @return the read frame, or a fixed error.
     */
    fun parseRead(stdout: String): Result<AntigravityTranscriptFrame> {
        val lines = stdout.split('\n').map { it.trimEnd('\r') }
        var index = skipBlank(lines, 0)
        if (index >= lines.size) return failure(AntigravityTranscriptError.Malformed)
        if (lines[index].trim() != HEADER) return headerError(lines[index].trim())
        index++

        var filePresent = false
        var fileSeen = false
        var size = 0L
        var start = 0L
        var sizeSeen = false
        var startSeen = false
        var fileId: String? = null
        var data = ByteArray(0)
        var dataSeen = false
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
                    if (fileSeen) return failure(AntigravityTranscriptError.Malformed)
                    fileSeen = true
                    when (line.removePrefix(FILE_PREFIX).trim()) {
                        "missing" -> filePresent = false
                        "direct" -> filePresent = true
                        else -> return failure(AntigravityTranscriptError.Malformed)
                    }
                    index++
                }

                line.startsWith(SIZE_PREFIX) -> {
                    val value = line.removePrefix(SIZE_PREFIX).trim().toLongOrNull()
                    if (value == null || value < 0L) return failure(AntigravityTranscriptError.Malformed)
                    size = value
                    sizeSeen = true
                    index++
                }

                line.startsWith(START_PREFIX) -> {
                    val value = line.removePrefix(START_PREFIX).trim().toLongOrNull()
                    if (value == null || value < 0L) return failure(AntigravityTranscriptError.Malformed)
                    start = value
                    startSeen = true
                    index++
                }

                line.startsWith(FILE_ID_PREFIX) -> {
                    val value = line.removePrefix(FILE_ID_PREFIX).trim()
                    if (!FILE_ID.matches(value)) return failure(AntigravityTranscriptError.Malformed)
                    fileId = value
                    index++
                }

                line == DATA -> {
                    if (dataSeen) return failure(AntigravityTranscriptError.Malformed)
                    dataSeen = true
                    val payload = payload(lines, index + 1)
                    data = payload.bytes ?: return failure(AntigravityTranscriptError.Malformed)
                    index = payload.next
                }

                line.startsWith(ERROR_PREFIX) -> return failure(errorOf(line))
                line.startsWith("@") -> return failure(AntigravityTranscriptError.Malformed)
                else -> return failure(AntigravityTranscriptError.Malformed)
            }
        }

        if (!ended || !fileSeen) return failure(AntigravityTranscriptError.Malformed)
        if (index < lines.size && lines.drop(index).any { it.isNotBlank() }) {
            return failure(AntigravityTranscriptError.Malformed)
        }
        if (!filePresent) {
            size = 0L
            start = 0L
            fileId = null
            data = ByteArray(0)
        } else if (!sizeSeen || !startSeen || !dataSeen) {
            return failure(AntigravityTranscriptError.Malformed)
        }
        return Result.success(
            AntigravityTranscriptFrame(
                filePresent = filePresent,
                size = size,
                start = start,
                data = data,
                fileId = fileId,
            ),
        )
    }

    private fun number(line: String, prefix: String): Long? =
        line.removePrefix(prefix).trim().toLongOrNull()?.takeIf { it >= 0L }

    private fun flag(raw: String): Boolean? = when (raw.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun failure(error: AntigravityTranscriptError): Result<Nothing> =
        Result.failure(AntigravityTranscriptErrorException(error))

    private fun headerError(line: String): Result<Nothing> =
        if (line.startsWith(ERROR_PREFIX)) failure(errorOf(line)) else failure(AntigravityTranscriptError.Malformed)

    private fun errorOf(line: String): AntigravityTranscriptError =
        when (line.removePrefix(ERROR_PREFIX).trim()) {
            "nobase64" -> AntigravityTranscriptError.NoBase64
            "nohome" -> AntigravityTranscriptError.NoHome
            else -> AntigravityTranscriptError.Malformed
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
internal class AntigravityTranscriptErrorException(
    val error: AntigravityTranscriptError,
) : Exception(error.name)
