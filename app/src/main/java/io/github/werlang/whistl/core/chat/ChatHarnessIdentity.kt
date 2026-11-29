package io.github.werlang.whistl.core.chat

import io.github.werlang.whistl.domain.KnownAgents
import io.github.werlang.whistl.domain.Terminal

/**
 * What a terminal runs, as far as the chat can tell (SPEC §2.5).
 *
 * A supported harness has an adapter and may be read. An unsupported harness opens Chat with its name and the reason that
 * no session is read; the name is the canonical display name for a known agent, or a defensive program identity for an
 * unknown one. It deliberately never comes from the terminal's Whistl name or dynamic title.
 */
sealed interface ChatHarnessIdentity {
    /** The name the Chat surface shows for an unsupported harness, or the adapter's name for a supported one. */
    val displayName: String?

    /** A stable key for reader caching; changing it must replace the open reader. */
    val key: String

    /**
     * A harness this build reads.
     *
     * @property adapterId the adapter's stable id.
     * @property displayName the canonical harness name.
     */
    data class Supported(
        val adapterId: String,
        override val displayName: String,
    ) : ChatHarnessIdentity {
        override val key: String get() = "supported:$adapterId"
    }

    /**
     * A harness with no adapter in this build.
     *
     * @property displayName the canonical known name or defensive unknown identity, or `null` when the terminal is
     *   only a plain shell and names nothing.
     */
    data class Unsupported(override val displayName: String?) : ChatHarnessIdentity {
        override val key: String get() = "unsupported:${displayName.orEmpty()}"
    }
}

/**
 * The names of the harnesses the chat knows, and the defensive identity for the ones it does not.
 *
 * Canonical names come from [KnownAgents.table], the same table the agent picker and the rest of the app use, so a known
 * agent cannot be called one thing in the picker and another in Chat. An unknown program is named by its own basename,
 * bounded and stripped of control characters; a shell or a generic runtime is not a harness and gets no invented name.
 */
object ChatHarnessNames {
    /** The display name of an adapter id. */
    private val ADAPTER_NAMES: Map<String, String> = mapOf(
        "claude-code" to "Claude Code",
        "codex" to "Codex",
        "opencode" to "OpenCode",
        "antigravity" to "Antigravity",
    )

    /**
     * The canonical name of a supported adapter.
     *
     * @param adapterId the adapter's id.
     * @return the name shown to people.
     */
    fun supported(adapterId: String): String =
        ADAPTER_NAMES[adapterId] ?: KnownAgents.table.firstOrNull { it.id == adapterId }?.displayName ?: adapterId

    /**
     * The name of an unsupported harness, or `null` when the terminal is a plain shell with no harness identity.
     *
     * A foreground process with a name or argv is the only identity source: the terminal's original argv and app id
     * belong to the process that started it, not to a different foreground PID. A partial foreground with only a PID
     * leaves a positive `status.app` in charge; without any foreground identity, the core's `status.app` is used before
     * the terminal's argv.
     *
     * @param terminal the terminal as the core lists it.
     * @return the canonical or defensive name, or `null`.
     */
    fun unsupported(terminal: Terminal): String? {
        val report = TerminalHarness.reportName(terminal)
        val raw = if (!report.isNullOrBlank()) {
            report
        } else {
            TerminalHarness.programNames(terminal).firstOrNull { it !in TerminalHarness.GENERIC_PROGRAMS }
        }
        return raw?.let(::nameOf)
    }

    private fun nameOf(raw: String): String? {
        val id = raw.substringAfterLast('/').trim()
        if (id.isEmpty()) return null
        val known = KnownAgents.table.firstOrNull { it.id.equals(id, ignoreCase = true) }?.displayName
            ?: ADAPTER_NAMES[id.lowercase()]
        if (known != null) return known
        if (id.lowercase() in TerminalHarness.GENERIC_PROGRAMS) return null
        return id.filterNot { it.isISOControl() }.trim().take(MAX_UNKNOWN_NAME).takeIf { it.isNotEmpty() }
    }

    private const val MAX_UNKNOWN_NAME: Int = 40
}

/** One resolved command line: the real program basename and the arguments that follow it. */
internal data class HarnessCommand(
    /** The real program basename. */
    val program: String,
    /** The arguments that follow the real program, with wrappers removed. */
    val args: List<String>,
)

/**
 * The identity a terminal's own process reports, shared by the adapters and the unsupported-name rule.
 *
 * A foreground process, when the core reports one, owns the harness identity. Its program name and arguments are
 * inspected only at the program position (unwrapping a shell, `env`, a runtime or another launcher), so prompt text
 * cannot select another adapter. The terminal's original argv and `status.app` are not used while the foreground has a
 * positive identity, so an agent that exited to a shell cannot keep its old transcript binding under another PID. A
 * partial foreground with only a PID leaves a positive `status.app` in charge; without a foreground process the core's
 * `status.app` and the terminal's argv stand in, which is the only identity a freshly started agent has before its first
 * status arrives.
 */
internal object TerminalHarness {
    /** Shells whose `-c` argument is a command line. */
    private val SHELLS: Set<String> = setOf("sh", "bash", "zsh", "dash", "fish", "ash")

    /** Launchers whose first non-option argument is the real program. */
    private val LAUNCHERS: Set<String> = setOf("env", "exec", "command", "nohup", "nice", "time", "sudo")

    /** Interpreters that commonly launch a CLI from a script or module. */
    private val RUNTIMES: Set<String> = setOf(
        "node", "nodejs", "bun", "deno", "python", "python3", "ruby", "perl", "php", "java",
    )

    /** Names that describe a shell or launcher, not a harness. */
    val GENERIC_PROGRAMS: Set<String> = SHELLS + LAUNCHERS + RUNTIMES

    /** How many wrapper layers one command may unwrap before giving up. */
    private const val MAX_UNWRAP: Int = 8

    /**
     * Whether the core reported fields that name the foreground program.
     *
     * A foreground object with only a PID is partial: it belongs to the current process but carries no program
     * identity, so the positive `status.app` may still name the harness. A name or argv is positive foreground
     * evidence and then always owns the identity.
     */
    fun hasForeground(terminal: Terminal): Boolean {
        val foreground = terminal.foreground ?: return false
        return !foreground.name.isNullOrBlank() || foreground.argv.isNotEmpty()
    }

    /**
     * Program basenames that may name the current process, in a stable order.
     *
     * Only the program position is inspected: the first word and, when it is a shell, launcher or runtime, the
     * command word or script that follows. Prompt text, later arguments and the terminal's display name are never
     * candidates, so a wrapper whose prompt mentions another agent cannot select that adapter.
     *
     * @param terminal the terminal as the core lists it.
     */
    fun programNames(terminal: Terminal): List<String> {
        val foreground = terminal.foreground
        val argv = if (foreground != null) foreground.argv else terminal.argv
        val names = LinkedHashSet<String>()
        argv.firstOrNull()?.let { names += basename(it).lowercase() }
        command(argv)?.let { names += it.program }
        if (foreground != null) {
            foreground.name?.let { names += basename(it).lowercase() }
        }
        return names.filter { it.isNotEmpty() }
    }

    /**
     * Whether [terminal] currently runs one of [apps] or [programs].
     *
     * @param terminal the terminal as the core lists it.
     * @param apps the `status.app` identifiers the adapter recognises.
     * @param programs the program basenames the adapter recognises.
     */
    fun matches(terminal: Terminal, apps: Set<String>, programs: Set<String>): Boolean {
        if (!hasForeground(terminal)) {
            val app = terminal.agentApp?.lowercase()
            if (app != null && app in apps) return true
        }
        return programNames(terminal).any { it in programs }
    }

    /** The core's `status.app` when the foreground has no positive identity of its own, otherwise `null`. */
    fun reportName(terminal: Terminal): String? =
        if (hasForeground(terminal)) null else terminal.agentApp

    /**
     * Resolves the real program and its arguments from one argv, unwrapping shells, `env`, launchers and runtimes.
     *
     * The unwrap only moves through known program positions. It never scans text after the real program, so an
     * argument or prompt that names another agent stays data.
     *
     * @param argv the program and its arguments.
     * @return the real program and its arguments, or `null` when the argv names no program.
     */
    fun command(argv: List<String>): HarnessCommand? {
        var words = argv
        var depth = 0
        while (depth < MAX_UNWRAP) {
            depth++
            val first = words.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val name = basename(first).lowercase()
            when {
                name in SHELLS -> {
                    val arguments = words.drop(1)
                    val script = shellScript(arguments)
                    if (script != null) {
                        words = shellWords(script)
                        continue
                    }
                    val entry = firstNonOption(arguments) ?: return HarnessCommand(name, arguments)
                    return HarnessCommand(basename(entry).lowercase(), afterEntry(arguments, entry))
                }

                name == "env" -> {
                    words = afterEnv(words.drop(1))
                    continue
                }

                name in LAUNCHERS -> {
                    val rest = afterOptions(name, words.drop(1))
                    if (rest.isEmpty()) return HarnessCommand(name, rest)
                    words = rest
                    continue
                }

                name in RUNTIMES -> {
                    val arguments = words.drop(1)
                    val entry = runtimeEntry(name, arguments) ?: return HarnessCommand(name, arguments)
                    return HarnessCommand(basename(entry).lowercase(), afterEntry(arguments, entry))
                }

                else -> return HarnessCommand(name, words.drop(1))
            }
        }
        return null
    }

    /** The word after shell flags such as `-c`, `-lc` or `-ic`, when present. */
    private fun shellScript(arguments: List<String>): String? {
        arguments.forEachIndexed { index, argument ->
            if (argument.length > 1 && argument.startsWith("-") && !argument.startsWith("--") &&
                argument.drop(1).contains('c')
            ) {
                return arguments.getOrNull(index + 1)
            }
        }
        return null
    }

    /** The first argument that is neither an option nor an option's value. */
    private fun firstNonOption(arguments: List<String>): String? =
        arguments.firstOrNull { !it.startsWith("-") || it == "-" }

    /** The arguments after [entry] first appears. */
    private fun afterEntry(arguments: List<String>, entry: String): List<String> {
        val index = arguments.indexOf(entry)
        return if (index < 0) emptyList() else arguments.drop(index + 1)
    }

    /** Skips `env` options and `KEY=VALUE` assignments, then returns the program and its arguments. */
    private fun afterEnv(arguments: List<String>): List<String> {
        var index = 0
        while (index < arguments.size) {
            val argument = arguments[index]
            when {
                argument == "--" -> return arguments.drop(index + 1)
                argument.startsWith("-") -> index += if (optionTakesValue("env", argument) && !argument.contains('=')) {
                    2
                } else {
                    1
                }

                argument.contains('=') && !argument.startsWith("=") -> index++
                else -> return arguments.drop(index)
            }
        }
        return emptyList()
    }

    /** Skips a launcher's options and their values, then returns the program and its arguments. */
    private fun afterOptions(name: String, arguments: List<String>): List<String> {
        var index = 0
        while (index < arguments.size) {
            val argument = arguments[index]
            if (argument == "--") return arguments.drop(index + 1)
            if (!argument.startsWith("-") || argument == "-") return arguments.drop(index)
            if (name == "command" && (argument == "-v" || argument == "-V")) return emptyList()
            index += if (optionTakesValue(name, argument) && !argument.contains('=')) 2 else 1
        }
        return emptyList()
    }

    /** The script or module after a runtime's options, or `null` when the invocation evaluates inline code. */
    private fun runtimeEntry(name: String, arguments: List<String>): String? {
        var index = 0
        while (index < arguments.size) {
            val argument = arguments[index]
            if (argument == "--") return arguments.getOrNull(index + 1)
            if (!argument.startsWith("-") || argument == "-") return argument
            if (argument in INLINE_CODE_OPTIONS) return null
            index += if (runtimeOptionTakesValue(name, argument) && !argument.contains('=')) 2 else 1
        }
        return null
    }

    private fun optionTakesValue(name: String, option: String): Boolean = when (name) {
        "nice" -> option in setOf("-n", "--adjustment")
        "sudo" -> option in setOf(
            "-u", "--user", "-g", "--group", "-p", "--prompt", "-C", "--close-from", "-h", "--host",
            "-r", "--role", "-t", "--type", "-U", "--other-user",
        )

        "time" -> option in setOf("-f", "--format", "-o", "--output")
        "env" -> option in setOf("-u", "--unset", "-C", "--chdir", "-S", "--split-string")
        else -> false
    }

    private fun runtimeOptionTakesValue(name: String, option: String): Boolean = when (name) {
        "node", "nodejs", "bun", "deno" -> option in setOf("-r", "--require", "--loader", "--import", "--inspect-port")
        "python", "python3" -> option in setOf("-m", "-W", "-X", "-Q")
        "ruby" -> option in setOf("-r", "-I", "-C", "-E")
        "perl" -> option in setOf("-I", "-M", "-m")
        "php" -> option in setOf("-c", "-d", "-f", "-z")
        "java" -> option in setOf("-cp", "-classpath", "--class-path", "--module-path", "-p")
        else -> false
    }

    /**
     * Splits one shell `-c` command line into words, stopping at the first command separator. Quotes are honoured,
     * so `echo "agy --conversation …"` is one argument and never a resume flag.
     */
    private fun shellWords(command: String): List<String> {
        val words = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var token = false
        fun flush() {
            if (token) {
                words += current.toString()
                current.setLength(0)
                token = false
            }
        }
        for (character in command) {
            when {
                escaped -> {
                    current.append(character)
                    escaped = false
                    token = true
                }

                character == '\\' && quote != '\'' -> {
                    escaped = true
                    token = true
                }

                quote != null -> {
                    if (character == quote) quote = null else current.append(character)
                    token = true
                }

                character == '\'' || character == '"' -> {
                    quote = character
                    token = true
                }

                character.isWhitespace() -> flush()
                character == ';' || character == '|' || character == '&' -> {
                    flush()
                    return words
                }

                else -> {
                    current.append(character)
                    token = true
                }
            }
        }
        flush()
        return words
    }

    private fun basename(value: String): String =
        value.substringAfterLast('/').trim().removeSurrounding("\"")

    private val INLINE_CODE_OPTIONS: Set<String> = setOf(
        "-e", "--eval", "-p", "--print", "-c", "--command",
    )
}
