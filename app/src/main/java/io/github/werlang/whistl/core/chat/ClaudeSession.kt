package io.github.werlang.whistl.core.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The session id grammar Claude Code uses and the app accepts. */
internal val ClaudeSessionId: Regex = Regex("^[A-Za-z0-9-]{1,128}$")

/** The maximum project-directory length Claude Code produces. */
internal const val CLAUDE_PROJECT_DIR_MAX: Int = 255

/** The JSON of `~/.claude/sessions/<pid>.json`, decoded leniently: unknown keys are ignored. */
@Serializable
private data class ClaudeSessionWire(
    val sessionId: String? = null,
    val cwd: String? = null,
)

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private val SessionJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
}

/**
 * The part of a Claude Code session metadata file the chat needs (SPEC §2.5).
 *
 * The project directory is Claude Code's own encoding of the cwd: every UTF-16 unit outside ASCII `[A-Za-z0-9]` becomes
 * `-`. That is exactly `cwd.replace(/[^a-zA-Z0-9]/g, "-")`, so an ideograph becomes one dash and an emoji (a surrogate
 * pair) becomes two.
 *
 * @property sessionId the validated session id.
 * @property cwd the working directory as recorded, when present.
 * @property projectDir the sanitised project directory, or `null` when the cwd is missing, sanitises to empty, or is
 *   longer than 255 characters. A missing direct directory leaves the scan fallback to find the file.
 */
internal data class ClaudeSession(
    val sessionId: String,
    val cwd: String?,
    val projectDir: String?,
) {
    /** The path relative to `$HOME/.claude/projects`, or `null` when there is no usable project directory. */
    val relPath: String?
        get() = projectDir?.let { "$it/$sessionId.jsonl" }

    companion object {
        /**
         * Parses the metadata file's bytes.
         *
         * @param metadata the file's bytes, or `null` when the file is missing.
         * @return the session, or `null` when the bytes are not a session object with a valid `sessionId`.
         */
        fun parse(metadata: ByteArray?): ClaudeSession? {
            if (metadata == null || metadata.isEmpty()) return null
            val wire = try {
                SessionJson.decodeFromString<ClaudeSessionWire>(metadata.toString(Charsets.UTF_8))
            } catch (e: SerializationException) {
                return null
            } catch (e: IllegalArgumentException) {
                return null
            }
            val sessionId = wire.sessionId?.takeIf { ClaudeSessionId.matches(it) } ?: return null
            return ClaudeSession(sessionId = sessionId, cwd = wire.cwd, projectDir = projectDir(wire.cwd))
        }

        /**
         * The project directory Claude Code uses for [cwd].
         *
         * @param cwd the session working directory, or `null`.
         * @return the sanitised directory, or `null` when it is empty or longer than 255 characters.
         */
        fun projectDir(cwd: String?): String? {
            if (cwd.isNullOrEmpty()) return null
            val directory = buildString(cwd.length) {
                for (char in cwd) {
                    append(
                        when (char) {
                            in 'a'..'z', in 'A'..'Z', in '0'..'9' -> char
                            else -> '-'
                        },
                    )
                }
            }
            return directory.takeIf { it.length in 1..CLAUDE_PROJECT_DIR_MAX }
        }
    }
}
