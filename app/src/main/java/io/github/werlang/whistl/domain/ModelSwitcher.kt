package io.github.werlang.whistl.domain

import io.github.werlang.whistl.core.chat.TerminalHarness

/**
 * The short description shown next to a model in the switcher (SPEC §2.5). The UI maps each note to a string
 * resource, so no visible text is built from a literal.
 */
enum class ModelNote {
    /** The harness's own default choice. */
    Default,

    /** A balanced model. */
    Balanced,

    /** A model tuned for deeper reasoning. */
    DeepReasoning,

    /** The fastest model. */
    Fastest,

    /** A planning model that hands work to Opus. */
    PlanWithOpus,

    /** A flagship model. */
    Flagship,

    /** A model tuned for coding. */
    Coding,

    /** A compact model. */
    Compact,
}

/**
 * One model choice.
 *
 * @property id the value sent after the harness's model command. It is never interpolated into a shell command.
 * @property label the product name shown on the row and on the chip.
 * @property note a short description, or `null` when the name says enough.
 * @property aliases extra names a harness footer may print for the same model.
 * @property provider the provider metadata, when the harness supplies it.
 */
data class ModelOption(
    val id: String,
    val label: String,
    val note: ModelNote? = null,
    val aliases: List<String> = emptyList(),
    val provider: ModelProvider? = null,
)

data class ModelProvider(val id: String, val label: String)

data class ModelGroup(val provider: ModelProvider?, val models: List<ModelOption>)

/**
 * One effort variant of a model family (Antigravity: `gemini-4-neon-low`, …).
 *
 * @property effort the harness effort level, such as `low` or `high`.
 * @property id the complete model id sent to the harness.
 */
data class ModelVariant(
    val effort: String,
    val id: String,
)

/**
 * A model family whose complete id carries an effort level. The family is the row in the picker; the variant is
 * what the model command receives.
 *
 * @property id the family's base id.
 * @property variants its effort variants, in the catalog's order.
 */
data class ModelFamily(
    val id: String,
    val variants: List<ModelVariant>,
)

/**
 * What one harness supports in the model switcher (SPEC §2.5). A terminal with no catalog (a plain shell or an
 * unrecognised program) gets no model chip at all.
 *
 * @property id the catalog's stable harness identity.
 * @property harnessName the product name used by the native picker action.
 * @property models the curated choices, in display order.
 * @property families the model families whose ids carry an effort level.
 * @property efforts the effort levels the harness accepts.
 * @property supportsCustomId whether the popover offers "Other model…".
 * @property modelCommand the command prefix for a model id, without the id.
 * @property effortCommand the command prefix for an effort level, or `null` when effort is part of the model id.
 * @property nativePickerCommand the command that opens the harness's own picker.
 */
data class ModelCatalog(
    val id: String,
    val harnessName: String,
    val models: List<ModelOption> = emptyList(),
    val families: List<ModelFamily> = emptyList(),
    val efforts: List<String> = emptyList(),
    val supportsCustomId: Boolean = false,
    val modelCommand: String = "/model",
    val effortCommand: String? = null,
    val nativePickerCommand: String = "/model",
) {
    /** Whether the harness has an effort section. */
    val supportsEffort: Boolean get() = efforts.isNotEmpty()

    /** Whether the model list has effort families. */
    val supportsFamilies: Boolean get() = families.isNotEmpty()

    /** The current provider comes first, even if its active model has fallen out of the catalog. */
    fun modelGroups(currentId: String?): List<ModelGroup> {
        val currentProvider = currentId?.let { optionFor(it)?.provider?.id ?: it.substringBefore('/', "") }
        return models.groupBy { it.provider?.id }.values.map { entries ->
            val provider = entries.first().provider
            ModelGroup(provider, if (provider == null) entries else entries.sortedBy { it.label.lowercase() })
        }.sortedWith(
            compareBy<ModelGroup> { it.provider == null }
                .thenBy { it.provider?.id != currentProvider }
                .thenBy { it.provider?.label?.lowercase() },
        )
    }

    /**
     * The family whose base id is [id], or `null`.
     *
     * @param id the family's base id.
     */
    fun familyFor(id: String): ModelFamily? = families.firstOrNull { it.id == id }

    /**
     * The curated row for [id]. A family variant resolves to its family's row.
     *
     * @param id a base id or a complete variant id.
     */
    fun optionFor(id: String): ModelOption? {
        val direct = models.firstOrNull { it.id.equals(id, ignoreCase = true) }
        if (direct != null) return direct
        val family = families.firstOrNull { family -> family.variants.any { it.id.equals(id, ignoreCase = true) } }
            ?: return null
        return models.firstOrNull { it.id == family.id }
    }

    /**
     * The complete id for [baseId] at [effort], or [baseId] when it is not a family.
     *
     * @param baseId the row the user selected.
     * @param effort the selected effort, or `null` for the family default.
     */
    fun variantFor(baseId: String, effort: String?): String {
        val family = familyFor(baseId) ?: return baseId
        val chosen = family.variants.firstOrNull { it.effort == effort }
            ?: family.variants.firstOrNull { it.effort == DEFAULT_EFFORT }
            ?: family.variants.firstOrNull()
        return chosen?.id ?: baseId
    }

    /**
     * The effort carried by a complete family variant id, or `null` for a plain model.
     *
     * @param id a model id.
     */
    fun effortFor(id: String): String? = families
        .asSequence()
        .flatMap { it.variants.asSequence() }
        .firstOrNull { it.id.equals(id, ignoreCase = true) }
        ?.effort

    companion object {
        /** Above this many curated rows the picker shows its search field. */
        const val SEARCH_THRESHOLD: Int = 6

        /** The effort a family uses when the user has not chosen one. */
        const val DEFAULT_EFFORT: String = "medium"
    }
}

/**
 * A model the terminal screen currently shows, as a catalog row and the exact id a switch would target.
 *
 * @property id the complete model id, including an effort variant when the harness uses one.
 * @property label the product name shown on the chip.
 * @property effort the effort level encoded in [id], or `null` when the harness keeps effort separate.
 */
data class DetectedModel(
    val id: String,
    val label: String,
    val effort: String? = null,
)

/** Why a model switch could not be sent. */
enum class ModelSwitchFailure {
    /** The machine is not connected. */
    Offline,

    /** The terminal is no longer on the machine. */
    Gone,

    /** The program is waiting for the user, so a plain command is refused. */
    Blocked,

    /** The core refused the command for another reason. */
    Refused,
}

/** What the pending switch is waiting to confirm. */
enum class ModelSwitchKind {
    /** A curated or custom model id. */
    Model,

    /** An effort level sent on its own. */
    Effort,

    /** The harness's own picker. It is not confirmed by the terminal footer. */
    NativePicker,
}

/** How long a model switch waits for the terminal footer to confirm it, in milliseconds (SPEC §2.5). */
const val MODEL_CONFIRM_TIMEOUT_MS: Long = 6_000L

/**
 * The model switcher's state machine (SPEC §2.5). One command is in flight at a time; a terminal footer can
 * confirm a model switch, while an effort or a covered footer settles into [SentUnverified].
 */
sealed interface ModelSwitchPhase {
    /** No switch is in flight. */
    data object Idle : ModelSwitchPhase

    /**
     * A command was sent and the screen is waiting for the harness to show the new model.
     *
     * @property targetId the complete model id, or `effort:<level>` for an effort-only switch.
     * @property targetLabel the label the chip shows while it waits.
     * @property targetEffort the effort sent with the switch, when any.
     * @property command the exact command that was sent.
     * @property startedAtMs when the command was sent, on the view model's clock.
     * @property kind what the command is expected to change.
     */
    data class Pending(
        val targetId: String,
        val targetLabel: String,
        val targetEffort: String?,
        val command: String,
        val startedAtMs: Long,
        val kind: ModelSwitchKind = ModelSwitchKind.Model,
    ) : ModelSwitchPhase

    /**
     * The terminal footer confirmed the new model.
     *
     * @property detected what the screen now shows.
     */
    data class Confirmed(val detected: DetectedModel) : ModelSwitchPhase

    /** The command was accepted, but the footer did not confirm it before the timeout. */
    data object SentUnverified : ModelSwitchPhase

    /**
     * The command did not reach the terminal.
     *
     * @property targetLabel what the user tried to switch to.
     * @property failure why it was refused.
     */
    data class Failed(val targetLabel: String, val failure: ModelSwitchFailure) : ModelSwitchPhase

    companion object {
        /** How long a model or effort switch waits for the terminal footer to confirm it. */
        const val MODEL_CONFIRM_TIMEOUT_MS: Long = 6_000L
    }
}

/**
 * Builds the one command a model or effort switch sends. The model id is data: it is never interpolated into a
 * shell command, and the sanitizer rejects everything a terminal command cannot carry.
 */
object ModelSwitchCommand {
    /** The longest model id the switcher accepts. */
    const val MAX_MODEL_ID_LENGTH: Int = 128

    /**
     * Trims and accepts a model id, or returns `null` when it cannot be sent.
     *
     * A blank id, any whitespace or ISO control character (including CR, LF, TAB and NUL), or more than
     * [MAX_MODEL_ID_LENGTH] characters is refused.
     *
     * @param raw what the user typed or the catalog holds.
     */
    fun sanitizeModelId(raw: String): String? {
        val id = raw.trim()
        if (id.isEmpty() || id.length > MAX_MODEL_ID_LENGTH) return null
        if (id.any { it.isWhitespace() || it.isISOControl() }) return null
        return id
    }

    /**
     * The model command for [rawId], or `null` when the id cannot be sent.
     *
     * @param catalog the harness's catalog.
     * @param rawId the id to switch to, before sanitizing.
     */
    fun model(catalog: ModelCatalog, rawId: String): String? =
        sanitizeModelId(rawId)?.let { "${catalog.modelCommand} $it" }

    /**
     * The effort command for [level], or `null` when the harness has no separate effort command or does not
     * accept the level.
     *
     * @param catalog the harness's catalog.
     * @param level the effort level.
     */
    fun effort(catalog: ModelCatalog, level: String): String? {
        val command = catalog.effortCommand ?: return null
        if (level !in catalog.efforts) return null
        return "$command $level"
    }
}

/**
 * The harnesses the model switcher knows, resolved by the same foreground precedence as the Chat (SPEC §2.5).
 * The catalog is a curated list only: a model the screen shows is never guessed, and a harness with no
 * catalog gets no chip.
 */
object ModelSwitcher {
    private val EFFORTS_FOUR: List<String> = listOf("low", "medium", "high", "max")
    private val EFFORTS_THREE: List<String> = listOf("low", "medium", "high")

    private val CLAUDE = ModelCatalog(
        id = "claude-code",
        harnessName = "Claude Code",
        models = listOf(
            ModelOption("default", "Default"),
            ModelOption("sonnet", "Claude Sonnet", ModelNote.Balanced, aliases = listOf("sonnet")),
            ModelOption("opus", "Claude Opus", ModelNote.DeepReasoning, aliases = listOf("opus")),
            ModelOption("haiku", "Claude Haiku", ModelNote.Fastest, aliases = listOf("haiku")),
            ModelOption("opusplan", "Opus Plan", ModelNote.PlanWithOpus, aliases = listOf("opus plan")),
        ),
        efforts = EFFORTS_FOUR,
        supportsCustomId = true,
        effortCommand = "/effort",
    )

    private val CODEX = ModelCatalog(
        id = "codex",
        harnessName = "Codex",
        models = listOf(
            ModelOption("gpt-5.4", "GPT-5.4", ModelNote.Flagship),
            ModelOption("gpt-5.3-codex", "GPT-5.3 Codex", ModelNote.Coding),
            ModelOption("gpt-5.2-codex", "GPT-5.2 Codex", ModelNote.Coding),
            ModelOption("o3", "o3", ModelNote.DeepReasoning),
            ModelOption("o4-mini", "o4-mini", ModelNote.Fastest),
        ),
        supportsCustomId = true,
    )

    private val ANTIGRAVITY = ModelCatalog(
        id = "antigravity",
        harnessName = "Antigravity",
        models = listOf(
            ModelOption("gemini-4-neon", "Gemini 4 Neon", ModelNote.Balanced),
            ModelOption("gemini-3.1-pro", "Gemini 3.1 Pro", ModelNote.DeepReasoning),
            ModelOption("claude-sonnet-4-6", "Claude Sonnet 4.6", ModelNote.Balanced),
            ModelOption("claude-opus-4-6-thinking", "Claude Opus 4.6 Thinking", ModelNote.DeepReasoning),
        ),
        families = listOf(
            ModelFamily(
                id = "gemini-4-neon",
                variants = listOf(
                    ModelVariant("low", "gemini-4-neon-low"),
                    ModelVariant("medium", "gemini-4-neon-medium"),
                    ModelVariant("high", "gemini-4-neon-high"),
                ),
            ),
            ModelFamily(
                id = "gemini-3.1-pro",
                variants = listOf(
                    ModelVariant("low", "gemini-3.1-pro-low"),
                    ModelVariant("medium", "gemini-3.1-pro-medium"),
                    ModelVariant("high", "gemini-3.1-pro-high"),
                ),
            ),
        ),
        efforts = EFFORTS_THREE,
        supportsCustomId = true,
    )

    private val GEMINI = ModelCatalog(
        id = "gemini",
        harnessName = "Gemini CLI",
        models = listOf(
            ModelOption("gemini-2.5-pro", "Gemini 2.5 Pro", ModelNote.DeepReasoning),
            ModelOption("gemini-2.5-flash", "Gemini 2.5 Flash", ModelNote.Fastest),
            ModelOption("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite", ModelNote.Compact),
        ),
        supportsCustomId = true,
    )

    private val OPENCODE = ModelCatalog(
        id = "opencode",
        harnessName = "OpenCode",
        nativePickerCommand = "/models",
    )

    /**
     * Known agents whose model command is the harness's own picker only (SPEC §2.5). Copilot and Aider also
     * accept a custom model id.
     */
    private val OTHER_KNOWN: Map<String, ModelCatalog> = listOf(
        "copilot" to "GitHub Copilot",
        "aider" to "Aider",
        "cursor-agent" to "Cursor Agent",
        "goose" to "Goose",
        "amp" to "Amp",
        "crush" to "Crush",
        "qwen" to "Qwen Code",
        "droid" to "Droid",
        "cline" to "Cline",
    ).associate { (id, name) ->
        id to ModelCatalog(
            id = id,
            harnessName = name,
            supportsCustomId = id == "copilot" || id == "aider",
        )
    }

    /** Every harness with a catalog, in a stable order. */
    val catalogs: List<ModelCatalog> = listOf(CLAUDE, CODEX, ANTIGRAVITY, GEMINI, OPENCODE) + OTHER_KNOWN.values

    private val BY_ID: Map<String, ModelCatalog> =
        (listOf(CODEX, ANTIGRAVITY, GEMINI, OPENCODE) + OTHER_KNOWN.values).associateBy { it.id } +
            mapOf("claude-code" to CLAUDE, "claude" to CLAUDE)

    /**
     * The display names reported by a core's `status.app` or a foreground program, mapped to a catalog id.
     * Organization ids such as `antigravity-cli` are accepted because they name the same program.
     */
    private val ALIASES: Map<String, String> = mapOf(
        "claude" to "claude-code",
        "claude-code" to "claude-code",
        "codex" to "codex",
        "agy" to "antigravity",
        "antigravity" to "antigravity",
        "antigravity-cli" to "antigravity",
        "gemini" to "gemini",
        "gemini-cli" to "gemini",
        "opencode" to "opencode",
        "copilot" to "copilot",
        "aider" to "aider",
        "cursor-agent" to "cursor-agent",
        "goose" to "goose",
        "amp" to "amp",
        "crush" to "crush",
        "qwen" to "qwen",
        "droid" to "droid",
        "cline" to "cline",
    )

    /**
     * The model catalog for a terminal, or `null` for a plain shell or an unrecognised program.
     *
     * The foreground process owns the identity when the core reports a name or argv for it: its program and
     * arguments are unwrapped exactly as the Chat does, so a shell that `exec`s an agent still resolves. A
     * partial foreground with only a PID lets `status.app` stand in; with no foreground identity the core's
     * `status.app` and the terminal's original argv are tried. The terminal's Whistl name and dynamic title are
     * never a harness identity.
     *
     * @param terminal the terminal as the core lists it.
     */
    fun catalogFor(terminal: Terminal?): ModelCatalog? {
        if (terminal == null) return null
        val foreground = TerminalHarness.hasForeground(terminal)
        if (!foreground) {
            val app = terminal.agentApp?.let(::catalogId)
            if (app != null) return BY_ID[app]
        }
        val names = TerminalHarness.programNames(terminal)
        names.forEach { name ->
            if (name in TerminalHarness.GENERIC_PROGRAMS) return@forEach
            val id = catalogId(name) ?: return@forEach
            BY_ID[id]?.let { return it }
        }
        return null
    }

    /** Resolves a raw program name or app id to its catalog id, or `null` when it is not a known harness. */
    private fun catalogId(raw: String): String? {
        val name = raw.substringAfterLast('/').trim().lowercase()
        if (name.isEmpty() || name in TerminalHarness.GENERIC_PROGRAMS) return null
        return ALIASES[name]
    }
}

/**
 * Reads the model a terminal screen currently shows (SPEC §2.5). It looks only at the last
 * [TAIL_LINES] non-empty lines of the visible frame, and it never invents a model: an unrecognised line is
 * ignored, so the chip keeps its last known label.
 */
object TerminalModelParser {
    /** How many non-empty lines of the visible frame are inspected. */
    const val TAIL_LINES: Int = 12

    /** Confirmation lines a harness prints after a successful switch. */
    private val CONFIRMATION: Regex = Regex(
        "(?i)\\b(?:set\\s+model\\s+to|model\\s+set\\s+to|switched\\s+to|active\\s+model)\\s*[:=]?\\s*(.+?)\\s*$",
    )

    /** A footer that names a model without the confirmation wording, such as OpenCode's provider/model line. */
    private val MODEL_FOOTER: Regex = Regex(
        "(?i)\\bmodel\\s*[:=]\\s*([^\\s,·|]+)",
    )

    /**
     * The last non-empty lines of a frame, trimmed, at most [TAIL_LINES].
     *
     * @param frame the frame the screen draws.
     */
    fun tail(frame: TerminalFrame): List<String> = frame.plainText()
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()
        .takeLast(TAIL_LINES)

    /**
     * The model the screen shows, or `null` when the visible lines name none.
     *
     * @param frame the frame the screen draws.
     * @param catalog the terminal's harness catalog.
     */
    fun detect(frame: TerminalFrame, catalog: ModelCatalog): DetectedModel? {
        val lines = tail(frame)
        for (line in lines.asReversed()) {
            val confirmation = CONFIRMATION.find(line)
            if (confirmation != null) {
                matchCandidate(confirmation.groupValues[1], catalog)?.let { return it }
                // A confirmation line that names no readable model is not a footer: never guess from its text.
                continue
            }
            if (!looksLikeFooter(line)) continue
            matchKnown(line, catalog)?.let { return it }
            if (catalog.id == "opencode") {
                genericFooterModel(line)?.let { return it }
            }
        }
        return null
    }

    /**
     * Whether [detected] is the model a pending switch targeted.
     *
     * A family row matches any of its effort variants, and a variant matches a footer that names only the family,
     * so a harness that shortens the id still confirms the switch.
     *
     * @param detected what the terminal footer shows.
     * @param targetId the pending target id.
     * @param catalog the terminal's harness catalog.
     */
    fun matchesTarget(detected: DetectedModel, targetId: String, catalog: ModelCatalog): Boolean {
        if (detected.id.equals(targetId, ignoreCase = true)) return true
        val targetFamily = catalog.familyFor(targetId)
        if (targetFamily != null && targetFamily.variants.any { it.id.equals(detected.id, ignoreCase = true) }) {
            return true
        }
        val detectedFamily = catalog.families.firstOrNull { family ->
            family.variants.any { it.id.equals(detected.id, ignoreCase = true) }
        }
        return detectedFamily != null && detectedFamily.id.equals(targetId, ignoreCase = true)
    }

    /** Whether [detected] is exactly [targetId], for callers without a catalog. */
    fun matchesTarget(detected: DetectedModel, targetId: String): Boolean =
        detected.id.equals(targetId, ignoreCase = true)

    /**
     * Whether [detected] confirms [pending]. An effort-only switch has no model id to compare, so any detected
     * model confirms that the underlying model stayed in place.
     *
     * @param detected what the terminal footer shows.
     * @param pending the switch that is waiting.
     * @param catalog the terminal's harness catalog.
     */
    fun matchesTarget(detected: DetectedModel, pending: ModelSwitchPhase.Pending, catalog: ModelCatalog): Boolean =
        when {
            pending.kind == ModelSwitchKind.Effort -> pending.targetId.isEmpty() ||
                matchesTarget(detected, pending.targetId, catalog)

            else -> matchesTarget(detected, pending.targetId, catalog)
        }

    /**
     * The known model named by a confirmation candidate. A known token is preferred; an unknown candidate is
     * accepted only when it is a single sanitized id and the harness supports custom ids.
     */
    private fun matchCandidate(raw: String, catalog: ModelCatalog): DetectedModel? {
        val candidate = cleanCandidate(raw)
        if (candidate.isEmpty()) return null
        matchKnown(candidate, catalog)?.let { return it }
        if (!catalog.supportsCustomId) return null
        val token = candidate.split(' ', '\t').firstOrNull() ?: return null
        val id = ModelSwitchCommand.sanitizeModelId(token) ?: return null
        return DetectedModel(id = id, label = id)
    }

    /** Removes the box-drawing and punctuation a footer may put around a model name. */
    private fun cleanCandidate(raw: String): String = raw
        .trim()
        .trim('│', '|', '┃', '┆', '║', '╎')
        .trim()
        .trimEnd('.', ',', ';', ':', '·')
        .trim()

    /**
     * The known model named in [text], with effort variants before their family. Returns `null` when no
     * curated token is present, so text that mentions no model cannot become one.
     */
    private fun matchKnown(text: String, catalog: ModelCatalog): DetectedModel? {
        catalog.families.forEach { family ->
            val option = catalog.models.firstOrNull { it.id == family.id } ?: return@forEach
            family.variants.sortedByDescending { it.id.length }.forEach { variant ->
                if (containsToken(text, variant.id)) {
                    return DetectedModel(variant.id, option.label, variant.effort)
                }
            }
            if (containsToken(text, option.label) || containsToken(text, family.id)) {
                val effort = catalog.efforts.firstOrNull { containsToken(text, it) }
                val variant = family.variants.firstOrNull { it.effort == effort }
                    ?: family.variants.firstOrNull { it.effort == ModelCatalog.DEFAULT_EFFORT }
                    ?: family.variants.firstOrNull()
                if (variant != null) {
                    return DetectedModel(variant.id, option.label, variant.effort)
                }
            }
        }
        val ordered = catalog.models.sortedByDescending { maxOf(it.id.length, it.label.length) }
        ordered.forEach { option ->
            val named = (listOf(option.label, option.id) + option.aliases).any { containsToken(text, it) }
            if (named) return DetectedModel(option.id, option.label, catalog.effortFor(option.id))
        }
        return null
    }

    /** OpenCode footers may print `provider/model` without a curated label. */
    private fun genericFooterModel(line: String): DetectedModel? {
        MODEL_FOOTER.find(line)?.let { match ->
            val id = ModelSwitchCommand.sanitizeModelId(match.groupValues[1]) ?: return null
            return DetectedModel(id, id)
        }
        val token = line.split(' ', '·', '|', ',', '(', ')', '[', ']')
            .firstOrNull { it.contains('/') && ModelSwitchCommand.sanitizeModelId(it) != null }
            ?: return null
        val id = ModelSwitchCommand.sanitizeModelId(token) ?: return null
        return DetectedModel(id, id)
    }

    /** A line short and decorated enough to be a footer rather than prose or a command line. */
    private fun looksLikeFooter(line: String): Boolean {
        if (line.length > 200) return false
        val first = line.firstOrNull()
        if (first == '>' || first == '$' || first == '❯' || first == '›') return false
        if (line.startsWith("/model") || line.startsWith("/models") || line.startsWith("/effort")) return false
        if (line.count { it == ' ' } > 12) return false
        return line.any { it in "·|%[](){}" } || line.split(' ').size <= 4
    }

    /** A case-insensitive whole-token match, treating letters, digits and `_.-` as part of a token. */
    private fun containsToken(text: String, token: String): Boolean {
        if (token.isBlank()) return false
        val escaped = Regex.escape(token)
        return Regex("(?i)(?<![A-Za-z0-9_.-])$escaped(?![A-Za-z0-9_.-])").containsMatchIn(text)
    }
}
