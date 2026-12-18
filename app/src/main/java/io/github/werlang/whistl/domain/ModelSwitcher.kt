package io.github.werlang.whistl.domain

import io.github.werlang.whistl.core.chat.TerminalHarness

/**
 * One model choice reported by a harness.
 *
 * @property id the value sent after the harness's model command. It is never interpolated into a shell command.
 * @property label the product name shown on the row and in the popover header.
 * @property description optional description text reported by the harness itself, or `null` when none was reported.
 * @property aliases extra names or raw ids a harness footer may print for the same model.
 * @property provider the provider metadata, when the harness supplies it.
 * @property efforts the effort levels this model supports, ordered low to high, as reported by the harness.
 * @property defaultEffort the harness's default effort for this model, when reported.
 * @property resolvedId the concrete model id an alias (such as Claude's `sonnet`) resolves to, when reported.
 * @property providerModelId the raw provider-side model id exactly as the harness reported it, even when it starts
 *   with the provider id, when reported.
 */
data class ModelOption(
    val id: String,
    val label: String,
    val description: String? = null,
    val aliases: List<String> = emptyList(),
    val provider: ModelProvider? = null,
    val efforts: List<String> = emptyList(),
    val defaultEffort: String? = null,
    val resolvedId: String? = null,
    val providerModelId: String? = null,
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
 * unrecognised program) gets no model menu entry at all.
 *
 * Models come from live harness discovery — never invented curated lists.
 *
 * @property id the catalog's stable harness identity.
 * @property harnessName the product name used by the popover header and native picker action.
 * @property models the models discovered from the harness, in display order.
 * @property families the model families whose ids carry an effort level.
 * @property efforts harness-wide fallback effort levels (empty by default; per-model efforts live on [ModelOption]).
 * @property supportsCustomId whether the popover offers "Other model…".
 * @property supportsDiscovery whether this harness exposes a live CLI discovery command.
 * @property modelCommand the command prefix for a model id, without the id.
 * @property effortCommand the command prefix for an effort level, or `null` when effort is part of the model id or inline flag.
 * @property nativePickerCommand the command that opens the harness's own picker.
 */
data class ModelCatalog(
    val id: String,
    val harnessName: String,
    val models: List<ModelOption> = emptyList(),
    val families: List<ModelFamily> = emptyList(),
    val efforts: List<String> = emptyList(),
    val supportsCustomId: Boolean = false,
    val supportsDiscovery: Boolean = false,
    val modelCommand: String = "/model",
    val effortCommand: String? = null,
    val nativePickerCommand: String = "/model",
) {
    /** Whether any model in this catalog or the harness itself exposes effort levels. */
    val supportsEffort: Boolean get() = efforts.isNotEmpty() || models.any { it.efforts.isNotEmpty() }

    /** Whether the model list has effort families. */
    val supportsFamilies: Boolean get() = families.isNotEmpty()

    /** Returns a copy populated with [discovered] models and families. */
    fun withDiscovered(discovered: DiscoveredModelCatalog): ModelCatalog = copy(
        models = discovered.models,
        families = discovered.families,
        efforts = emptyList(),
    )

    /**
     * The effort stops available for [modelId], ordered low to high.
     *
     * When [modelId] resolves to a discovered model, that model's exact effort list is returned (even if empty).
     * When [modelId] is unknown (`null` or not in the catalog), Claude falls back to its first discovered model
     * (matching the desktop mod's `claudeModels[0]` fallback) so `/effort` still works before a footer is read.
     */
    fun effortsFor(modelId: String?): List<String> {
        val resolved = modelId?.let(::optionFor)
        if (resolved != null) return resolved.efforts
        if (id == "claude-code") {
            return models.firstOrNull()?.efforts.orEmpty().ifEmpty { efforts }
        }
        return efforts
    }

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
    fun familyFor(id: String): ModelFamily? = families.firstOrNull { it.id.equals(id, ignoreCase = true) }

    /**
     * The catalog row for [id]. Exact ids match first, then family variants, then non-default resolved ids (matching
     * Claude's `findClaudeModel`), then aliases and the `default` resolved id.
     *
     * @param id a base id, a concrete resolved id, an alias, or a complete variant id.
     */
    fun optionFor(id: String): ModelOption? {
        val direct = models.firstOrNull { it.id.equals(id, ignoreCase = true) }
        if (direct != null) return direct
        val family = families.firstOrNull { f -> f.variants.any { it.id.equals(id, ignoreCase = true) } }
        if (family != null) {
            return models.firstOrNull { it.id.equals(family.id, ignoreCase = true) }
        }
        fun ModelOption.matchesResolved(): Boolean {
            val target = resolvedId ?: return false
            return target.equals(id, ignoreCase = true) || id.startsWith(target, ignoreCase = true)
        }
        val nonDefaultResolved = models.firstOrNull { !it.id.equals("default", ignoreCase = true) && it.matchesResolved() }
        if (nonDefaultResolved != null) return nonDefaultResolved
        val byAlias = models.firstOrNull { opt -> opt.aliases.any { it.equals(id, ignoreCase = true) } }
        if (byAlias != null) return byAlias
        return models.firstOrNull { it.matchesResolved() }
    }

    /**
     * The complete id for [baseId] at [effort], or [baseId] when it is not a family.
     *
     * @param baseId the row the user selected.
     * @param effort the selected effort, or `null` for the family default.
     */
    fun variantFor(baseId: String, effort: String?): String {
        val family = familyFor(baseId) ?: return baseId
        val chosen = family.variants.firstOrNull { it.effort.equals(effort, ignoreCase = true) }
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
        /** Above this many rows the picker shows its search field. */
        const val SEARCH_THRESHOLD: Int = 6

        /** The effort a family uses when the user has not chosen one. */
        const val DEFAULT_EFFORT: String = "medium"
    }
}

/**
 * A model the terminal screen currently shows, as a catalog row and the exact id a switch would target.
 *
 * @property id the complete model id, including an effort variant when the harness uses one.
 * @property label the product name shown in the popover header and flash.
 * @property effort the effort level encoded in [id] or reported in the footer, or `null` when unknown.
 * @property ambiguous whether several catalog rows matched the footer and could not be told apart.
 */
data class DetectedModel(
    val id: String,
    val label: String,
    val effort: String? = null,
    val ambiguous: Boolean = false,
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

    /** OpenCode has no ready session yet, so its model cannot be changed through the API. */
    NoSession,
}

/** What the pending switch is waiting to confirm. */
enum class ModelSwitchKind {
    /** A discovered or custom model id. */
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
     * @property targetId the complete model id, or empty for an effort-only switch with no known model.
     * @property targetLabel the label shown while waiting.
     * @property targetEffort the effort sent with the switch, when any.
     * @property command the exact command that was sent.
     * @property startedAtMs when the command was sent, on the view model's clock.
     * @property kind what the command is expected to change.
     * @property accepted whether the harness accepted the command. OpenCode starts false until its API call exits 0;
     *   a footer cannot confirm the switch before that.
     */
    data class Pending(
        val targetId: String,
        val targetLabel: String,
        val targetEffort: String?,
        val command: String,
        val startedAtMs: Long,
        val kind: ModelSwitchKind = ModelSwitchKind.Model,
        val accepted: Boolean = true,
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
 * Builds the commands a model or effort switch sends. The model id and effort level are data: they are never
 * interpolated into a shell command, and the sanitizer rejects everything a terminal command cannot carry.
 */
object ModelSwitchCommand {
    /** The longest model id the switcher accepts. */
    const val MAX_MODEL_ID_LENGTH: Int = 128

    /** The longest effort token the switcher accepts. */
    const val MAX_EFFORT_LENGTH: Int = 32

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

    /** Trims and accepts an effort token, or returns `null` when it cannot be sent. */
    fun sanitizeEffort(raw: String): String? {
        val effort = raw.trim().lowercase()
        if (effort.isEmpty() || effort.length > MAX_EFFORT_LENGTH) return null
        if (effort.any { it.isWhitespace() || it.isISOControl() }) return null
        return effort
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
     * Builds Codex's inline `/model` command with optional model slug and optional `--reasoning=<effort>` flag,
     * matching `codex-model-picker.js`.
     */
    fun codexModel(rawId: String?, rawEffort: String?): String? {
        val id = rawId?.let(::sanitizeModelId)
        val effort = rawEffort?.let(::sanitizeEffort)
        if (rawId != null && id == null) return null
        if (rawEffort != null && effort == null) return null
        if (id == null && effort == null) return null
        return buildList {
            add("/model")
            if (id != null) add(id)
            if (effort != null) add("--reasoning=$effort")
        }.joinToString(" ")
    }

    /**
     * The effort command for [level], or `null` when the harness has no separate effort command or does not
     * accept the level.
     *
     * @param catalog the harness's catalog.
     * @param level the effort level.
     * @param allowedEfforts the effort levels valid for the active/target model.
     */
    fun effort(
        catalog: ModelCatalog,
        level: String,
        allowedEfforts: List<String> = catalog.efforts,
    ): String? {
        val command = catalog.effortCommand ?: return null
        val sanitized = sanitizeEffort(level) ?: return null
        if (allowedEfforts.none { it.equals(sanitized, ignoreCase = true) }) return null
        return "$command $sanitized"
    }
}

/**
 * The harnesses the model switcher knows, resolved by the same foreground precedence as the Chat (SPEC §2.5).
 * No curated model lists are invented here: models come from live harness discovery.
 */
object ModelSwitcher {
    private val CLAUDE = ModelCatalog(
        id = "claude-code",
        harnessName = "Claude Code",
        supportsCustomId = true,
        supportsDiscovery = true,
        effortCommand = "/effort",
    )

    private val CODEX = ModelCatalog(
        id = "codex",
        harnessName = "Codex",
        supportsCustomId = true,
        supportsDiscovery = true,
    )

    private val ANTIGRAVITY = ModelCatalog(
        id = "antigravity",
        harnessName = "Antigravity",
        supportsCustomId = true,
        supportsDiscovery = true,
    )

    private val GEMINI = ModelCatalog(
        id = "gemini",
        harnessName = "Gemini CLI",
        supportsCustomId = true,
    )

    private val OPENCODE = ModelCatalog(
        id = "opencode",
        harnessName = "OpenCode",
        supportsDiscovery = true,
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

    /** Every harness the switcher recognizes, in a stable order. */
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
     * The harness descriptor for a terminal, or `null` for a plain shell or an unrecognised program.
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
 * ignored, so the control keeps its last known label.
 */
object TerminalModelParser {
    /** How many non-empty lines of the visible frame are inspected. */
    const val TAIL_LINES: Int = 12

    /** Confirmation lines a harness prints after a successful switch. */
    private val CONFIRMATION: Regex = Regex(
        "(?i)\\b(?:set\\s+model\\s+to|model\\s+set\\s+to|model\\s+changed\\s+to|switched\\s+to|active\\s+model)\\s*[:=]?\\s*(.+?)\\s*$",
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
        if (detected.ambiguous) return false
        if (detected.id.equals(targetId, ignoreCase = true)) return true
        val targetOption = catalog.optionFor(targetId)
        val detectedOption = catalog.optionFor(detected.id)
        if (targetOption != null && detectedOption != null && targetOption.id.equals(detectedOption.id, ignoreCase = true)) {
            return true
        }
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
     * Whether [detected] confirms [pending]. An effort-only switch with no model id only requires the underlying model
     * to stay in place. A switch that has a target effort can only be confirmed when the footer reports no effort or
     * reports the same effort; an unaccepted switch (OpenCode before its API accepts) is never confirmed.
     *
     * @param detected what the terminal footer shows.
     * @param pending the switch that is waiting.
     * @param catalog the terminal's harness catalog.
     */
    fun matchesTarget(detected: DetectedModel, pending: ModelSwitchPhase.Pending, catalog: ModelCatalog): Boolean {
        if (!pending.accepted) return false
        val modelMatches = when (pending.kind) {
            ModelSwitchKind.Effort -> pending.targetId.isEmpty() ||
                matchesTarget(detected, pending.targetId, catalog)

            else -> matchesTarget(detected, pending.targetId, catalog)
        }
        if (!modelMatches) return false
        val targetEffort = pending.targetEffort ?: return true
        val observedEffort = detected.effort ?: return true
        return observedEffort.equals(targetEffort, ignoreCase = true)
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
     * discovered token is present, so text that mentions no model cannot become one.
     */
    private fun matchKnown(text: String, catalog: ModelCatalog): DetectedModel? {
        catalog.families.forEach { family ->
            val option = catalog.models.firstOrNull { it.id.equals(family.id, ignoreCase = true) } ?: return@forEach
            family.variants.sortedByDescending { it.id.length }.forEach { variant ->
                if (containsToken(text, variant.id)) {
                    return DetectedModel(variant.id, option.label, variant.effort)
                }
            }
            if (containsToken(text, option.label) || containsToken(text, family.id)) {
                val effort = option.efforts.firstOrNull { containsToken(text, it) }
                if (effort != null) {
                    val variant = family.variants.firstOrNull { it.effort == effort }
                    if (variant != null) return DetectedModel(variant.id, option.label, variant.effort)
                    return DetectedModel(option.id, option.label, effort)
                }
                // A family-only line reports no effort; an effort-less footer can confirm any variant of the family.
                return DetectedModel(option.id, option.label, null)
            }
        }
        val ordered = catalog.models.sortedByDescending { opt ->
            maxOf(opt.id.length, opt.label.length, opt.resolvedId?.length ?: 0)
        }
        if (catalog.id == "opencode") {
            val candidates = ordered.mapNotNull { option ->
                val token = optionTokens(option)
                    .filter { containsToken(text, it) }
                    .maxByOrNull { it.length }
                    ?: return@mapNotNull null
                option to token
            }
            if (candidates.isEmpty()) return null
            val longestMatch = candidates.maxOf { it.second.length }
            val top = candidates.filter { it.second.length == longestMatch }
            if (top.size == 1) return detectedOption(top.single().first, text, catalog)
            // A shared model label must not move the session to another provider: prefer the row whose provider
            // label is on the footer line outside the matched model name, longest provider label first
            // (OpenCode Go before OpenCode).
            val providerMatches = top.mapNotNull { (option, matchedToken) ->
                val label = option.provider?.label?.trim().orEmpty()
                if (label.isEmpty() || !containsToken(maskToken(text, matchedToken), label)) return@mapNotNull null
                option to label.length
            }
            if (providerMatches.isNotEmpty()) {
                val longestProvider = providerMatches.maxOf { it.second }
                val best = providerMatches.filter { it.second == longestProvider }.map { it.first }
                if (best.size == 1) return detectedOption(best.single(), text, catalog)
                return detectedOption(best.first(), text, catalog, ambiguous = true)
            }
            return detectedOption(top.first().first, text, catalog, ambiguous = true)
        }
        ordered.forEach { option ->
            if (optionTokens(option).any { containsToken(text, it) }) {
                return detectedOption(option, text, catalog)
            }
        }
        return null
    }

    /** Every token a catalog row can be named by. */
    private fun optionTokens(option: ModelOption): List<String> = buildList {
        add(option.label)
        add(option.id)
        option.resolvedId?.let(::add)
        addAll(option.aliases)
    }

    /** The detected model for one resolved catalog row, reading the effort from [text] when named there. */
    private fun detectedOption(
        option: ModelOption,
        text: String,
        catalog: ModelCatalog,
        ambiguous: Boolean = false,
    ): DetectedModel {
        val variantEffort = catalog.effortFor(option.id)
        val extraHigh = catalog.id == "codex" && EXTRA_HIGH.containsMatchIn(text)
        val footerEffort = variantEffort ?: if (extraHigh) {
            "xhigh".takeIf { option.efforts.any { level -> level.equals("xhigh", ignoreCase = true) } }
        } else {
            option.efforts.firstOrNull { level ->
                !level.equals("default", ignoreCase = true) && containsToken(text, level)
            }
        }
        val effort = footerEffort ?: if (catalog.id == "opencode") "default" else null
        return DetectedModel(option.id, option.label, effort, ambiguous)
    }

    /** Codex prints `extra high` for its xhigh effort in the footer. */
    private val EXTRA_HIGH: Regex = Regex("(?i)(?<![A-Za-z0-9_.-])extra[\\s-]+high(?![A-Za-z0-9_.-])")

    /** The line with one already-matched model name blanked, so a provider name inside the model label is not counted. */
    private fun maskToken(text: String, token: String): String =
        Regex("(?i)(?<![A-Za-z0-9_.-])${Regex.escape(token)}(?![A-Za-z0-9_.-])")
            .replaceFirst(text, " ")

    /** OpenCode footers may print `provider/model` without a discovered label. */
    private fun genericFooterModel(line: String): DetectedModel? {
        val id = MODEL_FOOTER.find(line)?.let { match ->
            ModelSwitchCommand.sanitizeModelId(match.groupValues[1])
        } ?: line.split(' ', '·', '|', ',', '(', ')', '[', ']')
            .firstOrNull { it.contains('/') && ModelSwitchCommand.sanitizeModelId(it) != null }
            ?.let(ModelSwitchCommand::sanitizeModelId)
            ?: return null
        val effort = OPENCODE_EFFORTS.firstOrNull { containsToken(line, it) } ?: "default"
        return DetectedModel(id, id, effort)
    }

    /** Known OpenCode footer effort words, used only when no catalog row matched. */
    private val OPENCODE_EFFORTS: List<String> = listOf("minimal", "low", "medium", "high", "xhigh", "max", "default", "auto")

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
