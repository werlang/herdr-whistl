package io.github.werlang.whistl.core.chat

import java.util.Base64

/**
 * One read request for the fixed Claude Code transcript command (SPEC §2.5). The values are validated and turned into
 * positional arguments by [ClaudeTranscriptCommand.argv]; nothing is interpolated into the shell body.
 *
 * @property pid the foreground process id as a positive decimal, at most ten digits.
 * @property relPath the JSONL path relative to `$HOME/.claude/projects`, as `<dir>/<sessionId>.jsonl`, or `null`/empty
 *   for a metadata-only read.
 * @property offset the byte offset to read from, or `-1` for a bounded tail read.
 * @property maxBytes the byte cap for this read; clamped to `1..262144`.
 * @property scanSid the session id to look for under `$HOME/.claude/projects/<dir>` when the direct file is missing, or
 *   `null`/empty to skip the scan.
 * @property endOffset the exclusive end of a backward page, or `null` to read to the end of the file.
 * @property indexBlock how many bytes to scan for prompts from [offset] instead of returning a window, or `null`.
 */
internal data class ClaudeTranscriptRequest(
    val pid: String,
    val relPath: String? = null,
    val offset: Long = -1L,
    val maxBytes: Int = ClaudeTranscriptCommand.MAX_BYTES,
    val scanSid: String? = null,
    val endOffset: Long? = null,
    val indexBlock: Long? = null,
)

/** Where the command found the transcript, if it found one. */
internal sealed interface ClaudeTranscriptFile {
    /** No path was requested, or the direct file and the optional scan both missed. */
    data object Missing : ClaudeTranscriptFile

    /** The requested relative path exists. */
    data object Direct : ClaudeTranscriptFile

    /**
     * The scan found the session under another project directory.
     *
     * @property dir the project directory's basename, already re-validated by the parser.
     */
    data class Found(val dir: String) : ClaudeTranscriptFile
}

/** Why a read produced no frame. These are fixed values, never the machine's message. */
internal enum class ClaudeTranscriptError {
    /** The machine has no `base64` program. */
    NoBase64,

    /** The machine reported no `HOME`. */
    NoHome,

    /** The output was not the command's frame, or a section was truncated or invalid. */
    Malformed,
}

/**
 * One parsed command result (SPEC §2.5).
 *
 * [Read] carries the metadata bytes and the bounded transcript bytes; both are raw bytes because the reader decodes
 * lines as UTF-8 itself, and a byte cap may split a multi-byte character. [Error] carries only a fixed reason.
 */
internal sealed interface ClaudeTranscriptFrame {
    /**
     * A complete frame.
     *
     * @property metadata the session metadata file's bytes, or `null` when it is missing.
     * @property file where the transcript was found.
     * @property size the file size the command read before the data.
     * @property start the file offset [data] starts at.
     * @property data the returned bytes, already decoded from base64.
     */
    data class Read(
        val metadata: ByteArray?,
        val file: ClaudeTranscriptFile,
        val size: Long,
        val start: Long,
        val data: ByteArray,
    ) : ClaudeTranscriptFrame

    /**
     * The command could not produce a frame.
     *
     * @property error the fixed reason.
     */
    data class Error(val error: ClaudeTranscriptError) : ClaudeTranscriptFrame
}

/**
 * The fixed `machine.exec` command that resolves and reads a Claude Code JSONL transcript (SPEC §2.5, §5).
 *
 * The script body is an asset and is constant; [argv] only appends positional parameters, quoted by the shell. It is
 * read-only and writes nothing on the machine. The Kotlin side validates every value before it reaches the shell, and
 * [parse] never throws: unexpected output is [ClaudeTranscriptError.Malformed].
 */
internal object ClaudeTranscriptCommand {
    /** The most bytes one round may return (256 KiB). */
    const val MAX_BYTES: Int = 256 * 1024

    /** The asset path of the fixed shell body. */
    const val ASSET_PATH: String = "chat/claude-transcript.sh"

    /** The maximum project-directory length Claude Code itself produces. */
    private const val MAX_DIRECTORY_LENGTH: Int = 255

    /** The maximum session-id length the app accepts. */
    private const val MAX_SESSION_ID_LENGTH: Int = 128

    private const val HEADER: String = "@whistl-chat 1"
    private const val END: String = "@end"
    private const val META: String = "@meta"
    private const val NO_META: String = "@nometa"
    private const val DATA: String = "@data"
    private const val FILE_PREFIX: String = "@file "
    private const val SIZE_PREFIX: String = "@size"
    private const val START_PREFIX: String = "@start"
    private const val ERROR_PREFIX: String = "@error "
    private const val POSITIONAL_NAME: String = "whistl-chat"
    private const val INDEX_MODE: String = "index"

    private val PID: Regex = Regex("^[1-9][0-9]{0,9}$")
    private val SESSION_ID: Regex = Regex("^[A-Za-z0-9-]{1,$MAX_SESSION_ID_LENGTH}$")
    private val DIRECTORY: Regex = Regex("^[A-Za-z0-9-]{1,$MAX_DIRECTORY_LENGTH}$")
    private val REL_PATH: Regex =
        Regex("^([A-Za-z0-9-]{1,$MAX_DIRECTORY_LENGTH})/([A-Za-z0-9-]{1,$MAX_SESSION_ID_LENGTH})\\.jsonl$")

    /**
     * Builds the argv for one read.
     *
     * @param script the fixed script body, read from [ASSET_PATH] by the app.
     * @param request the validated request.
     * @return an argv array for `machine.exec`.
     * @throws IllegalArgumentException when the PID, a session id or a directory is invalid, or the offset is below `-1`.
     */
    fun argv(script: String, request: ClaudeTranscriptRequest): List<String> {
        require(PID.matches(request.pid)) { "pid must be a positive decimal of at most ten digits" }
        require(request.offset >= -1L) { "offset must be -1 or non-negative" }
        val end = request.endOffset
        require(end == null || end >= 0L) { "end offset must be non-negative" }
        require(end == null || request.offset < 0L || end >= request.offset) { "end offset must not precede the start" }

        val relPath = request.relPath.orEmpty()
        if (relPath.isNotEmpty()) {
            val match = REL_PATH.matchEntire(relPath)
                ?: throw IllegalArgumentException("relPath must be <dir>/<sessionId>.jsonl")
            val (directory, sessionId) = match.destructured
            require(DIRECTORY.matches(directory)) { "the project directory is not valid" }
            require(SESSION_ID.matches(sessionId)) { "the session id is not valid" }
        }

        val scanSid = request.scanSid.orEmpty()
        if (scanSid.isNotEmpty()) {
            require(SESSION_ID.matches(scanSid)) { "the scan session id is not valid" }
        }

        val maxBytes = request.maxBytes.coerceIn(1, MAX_BYTES)
        val argv = mutableListOf(
            "sh",
            "-c",
            script,
            POSITIONAL_NAME,
            request.pid,
            relPath,
            request.offset.toString(),
            maxBytes.toString(),
            scanSid,
        )
        val block = request.indexBlock
        if (block != null) {
            require(request.offset >= 0L && block > 0L) { "an index scan needs a position and a block" }
            argv += listOf(block.toString(), INDEX_MODE)
        } else if (end != null) {
            argv += end.toString()
        }
        return argv
    }

    /**
     * Parses one read's standard output.
     *
     * Unknown sections, invalid base64, a truncated frame or a missing `@end` give [ClaudeTranscriptError.Malformed].
     * A fixed `@error` line gives its matching error. This method never throws.
     *
     * @param stdout the command's standard output.
     * @return the frame, always a [ClaudeTranscriptFrame].
     */
    fun parse(stdout: String): ClaudeTranscriptFrame {
        val lines = stdout.split('\n').map { it.trimEnd('\r') }
        var index = 0
        while (index < lines.size && lines[index].isBlank()) index++
        if (index >= lines.size) return ClaudeTranscriptFrame.Error(ClaudeTranscriptError.Malformed)

        val first = lines[index].trim()
        if (first != HEADER) return errorOrMalformed(first)
        index++

        var metadata: ByteArray? = null
        var metadataSeen = false
        var file: ClaudeTranscriptFile? = null
        var size = 0L
        var start = 0L
        var sizeSeen = false
        var startSeen = false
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

                line == META -> {
                    if (metadataSeen) return malformed()
                    metadataSeen = true
                    val payload = payload(lines, index + 1)
                    metadata = payload.bytes ?: return malformed()
                    index = payload.next
                }

                line == NO_META -> {
                    if (metadataSeen) return malformed()
                    metadataSeen = true
                    metadata = null
                    index++
                }

                line == DATA -> {
                    if (dataSeen) return malformed()
                    dataSeen = true
                    val payload = payload(lines, index + 1)
                    data = payload.bytes ?: return malformed()
                    index = payload.next
                }

                line.startsWith(FILE_PREFIX) -> {
                    if (file != null) return malformed()
                    file = when (val status = line.substring(FILE_PREFIX.length).trim()) {
                        "missing" -> ClaudeTranscriptFile.Missing
                        "direct" -> ClaudeTranscriptFile.Direct
                        else -> {
                            if (!status.startsWith("found ")) return malformed()
                            val directory = status.removePrefix("found ").trim()
                            if (!DIRECTORY.matches(directory)) return malformed()
                            ClaudeTranscriptFile.Found(directory)
                        }
                    }
                    index++
                }

                line.startsWith(SIZE_PREFIX) -> {
                    val value = line.removePrefix(SIZE_PREFIX).trim().toLongOrNull()
                    if (value == null || value < 0) return malformed()
                    size = value
                    sizeSeen = true
                    index++
                }

                line.startsWith(START_PREFIX) -> {
                    val value = line.removePrefix(START_PREFIX).trim().toLongOrNull()
                    if (value == null || value < 0) return malformed()
                    start = value
                    startSeen = true
                    index++
                }

                line.startsWith(ERROR_PREFIX) -> return errorOrMalformed(line)

                line.startsWith("@") -> return malformed()

                else -> return malformed()
            }
        }

        if (!ended || !metadataSeen || file == null) return malformed()
        if (file != ClaudeTranscriptFile.Missing && (!sizeSeen || !startSeen)) return malformed()
        if (index < lines.size && lines.drop(index).any { it.isNotBlank() }) return malformed()
        if (file == ClaudeTranscriptFile.Missing) {
            size = 0L
            start = 0L
            data = ByteArray(0)
        }
        return ClaudeTranscriptFrame.Read(
            metadata = metadata,
            file = file,
            size = size,
            start = start,
            data = data,
        )
    }

    private fun malformed(): ClaudeTranscriptFrame = ClaudeTranscriptFrame.Error(ClaudeTranscriptError.Malformed)

    private fun errorOrMalformed(line: String): ClaudeTranscriptFrame {
        if (!line.startsWith(ERROR_PREFIX)) return malformed()
        return ClaudeTranscriptFrame.Error(
            when (line.removePrefix(ERROR_PREFIX).trim()) {
                "nobase64" -> ClaudeTranscriptError.NoBase64
                "nohome" -> ClaudeTranscriptError.NoHome
                else -> ClaudeTranscriptError.Malformed
            },
        )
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
