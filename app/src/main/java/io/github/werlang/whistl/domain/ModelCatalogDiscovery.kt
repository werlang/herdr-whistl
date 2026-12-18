package io.github.werlang.whistl.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The models and effort families reported directly by a harness CLI on the remote machine (SPEC §2.5).
 *
 * @property models the selectable model rows, in the harness's order.
 * @property families effort-variant families (Antigravity), empty for harnesses with flat model ids.
 */
data class DiscoveredModelCatalog(
    val models: List<ModelOption>,
    val families: List<ModelFamily> = emptyList(),
) {
    /** Whether the harness reported at least one model. */
    val isEmpty: Boolean get() = models.isEmpty()
}

/**
 * Fixed `machine.exec` commands and pure parsers for live model catalog discovery (SPEC §2.5).
 *
 * Every command is a constant `argv` array — no user input is ever interpolated — and every parser returns an empty
 * [DiscoveredModelCatalog] on malformed or empty output instead of inventing curated entries.
 */
object ModelCatalogDiscovery {
    /** Timeout applied to discovery `machine.exec` calls, matching the desktop mod's 10 s Codex bound. */
    const val DISCOVERY_TIMEOUT_SECONDS: Double = 10.0

    /**
     * Queries Claude Code's `stream-json` initialize handshake without persisting a session.
     * Matches `main.js:refreshModels` (`claude-code`).
     */
    val CLAUDE_ARGV: List<String> = listOf(
        "sh",
        "-lc",
        """printf '%s\n' '{"type":"control_request","request_id":"1","request":{"subtype":"initialize"}}' | claude -p --input-format stream-json --output-format stream-json --verbose --no-session-persistence --bare 2>/dev/null""",
    )

    /** Queries OpenCode's model inventory (`opencode api GET /api/model`). */
    val OPENCODE_MODELS_ARGV: List<String> = listOf("opencode", "api", "GET", "/api/model")

    /** Queries OpenCode's provider display names (`opencode api GET /api/provider`). */
    val OPENCODE_PROVIDERS_ARGV: List<String> = listOf("opencode", "api", "GET", "/api/provider")

    /**
     * Queries the Codex app-server over stdio FIFOs (`initialize` → `initialized` → `model/list`), keeping stdin
     * open until the matching JSON-RPC reply arrives. Matches `codex-model-picker.js:CODEX_MODEL_DISCOVERY`.
     */
    private val CODEX_SCRIPT: String = """
command -v codex >/dev/null || exit 1
pipes=${'$'}(mktemp -d) || exit 1
server=
trap 'if [ -n "${'$'}server" ]; then kill "${'$'}server" 2>/dev/null; wait "${'$'}server" 2>/dev/null; fi; rm -f "${'$'}pipes/in" "${'$'}pipes/out"; rmdir "${'$'}pipes" 2>/dev/null' 0
trap 'exit 1' HUP INT TERM
mkfifo "${'$'}pipes/in" "${'$'}pipes/out" || exit 1
codex app-server <"${'$'}pipes/in" >"${'$'}pipes/out" &
server=${'$'}!
exec 3>"${'$'}pipes/in" 4<"${'$'}pipes/out"
rm -f "${'$'}pipes/in" "${'$'}pipes/out"
rmdir "${'$'}pipes"

read_reply() {
  while IFS= read -r line <&4; do
    printf '%s\n' "${'$'}line"
    if printf '%s\n' "${'$'}line" | grep -Eq "\"id\"[[:space:]]*:[[:space:]]*${'$'}1[[:space:]]*[,}]"; then
      return 0
    fi
  done
  return 1
}

printf '%s\n' '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"herdr","version":"1.0"}}}' >&3
read_reply 1 || exit 1
printf '%s\n' '{"jsonrpc":"2.0","method":"initialized"}' '{"jsonrpc":"2.0","id":2,"method":"model/list","params":{}}' >&3
read_reply 2
""".trimIndent()

    /** Fixed `argv` for Codex app-server `model/list` discovery. */
    val CODEX_ARGV: List<String> = listOf("sh", "-lc", CODEX_SCRIPT)

    /** Fixed `argv` for Antigravity model discovery (`agy models`). */
    val ANTIGRAVITY_ARGV: List<String> = listOf("sh", "-lc", "agy models 2>/dev/null")

    private val ANSI_CSI = Regex("\u001b\\[[0-9;?]*[a-zA-Z]")
    private val AGY_ROW = Regex("^\\s*([a-z0-9][a-z0-9._-]+)(?:\\t+|\\s{2,})(.+?)\\s*$", RegexOption.IGNORE_CASE)
    private val AGY_EFFORT_SUFFIX = Regex("-(low|medium|high|xhigh)$", RegexOption.IGNORE_CASE)
    private val EFFORT_ORDER = listOf("low", "medium", "high", "xhigh", "max")
    private val MODEL_SPLIT = Regex("[-_/]+")
    private val VERSION_TOKEN = Regex("^v?\\d", RegexOption.IGNORE_CASE)

    /**
     * Parses `claude -p --input-format stream-json --output-format stream-json` initialize `control_response` stdout.
     * Matches `transcript-blocks.js:parseClaudeModelsResponse`.
     */
    fun parseClaudeModelsResponse(stdout: String): DiscoveredModelCatalog {
        for (raw in stdout.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("{")) continue
            val root = parseObject(line) ?: continue
            if (root.string("type") != "control_response") continue
            val response = root.obj("response")?.obj("response") ?: continue
            val models = response["models"] as? JsonArray ?: continue
            val parsed = models.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val value = obj.string("value")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val resolved = obj.string("resolvedModel")?.trim()?.takeIf { it.isNotEmpty() } ?: value
                val displayName = obj.string("displayName")?.trim()?.takeIf { it.isNotEmpty() } ?: value
                val description = obj.string("description")?.trim()?.takeIf { it.isNotEmpty() }
                val rawEfforts = (obj["supportedEffortLevels"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }
                    ?.distinct()
                    .orEmpty()
                val supportsEffort = obj.bool("supportsEffort") == true
                val efforts = if (supportsEffort || rawEfforts.isNotEmpty()) rawEfforts else emptyList()
                val aliases = buildList {
                    if (!resolved.equals(value, ignoreCase = true)) add(resolved)
                }
                ModelOption(
                    id = value,
                    label = displayName,
                    description = description,
                    aliases = aliases,
                    efforts = efforts,
                    resolvedId = resolved,
                )
            }
            if (parsed.isNotEmpty()) return DiscoveredModelCatalog(models = parsed)
        }
        return DiscoveredModelCatalog(emptyList())
    }

    /**
     * Parses `opencode api GET /api/model` and optional `opencode api GET /api/provider` JSON payloads.
     * Matches `main.js:refreshModels` (`opencode`).
     */
    fun parseOpenCodeModelsResponse(modelsStdout: String, providersStdout: String? = null): DiscoveredModelCatalog {
        val providers = parseOpenCodeProviders(providersStdout)
        val root = parseObject(modelsStdout.trim()) ?: return DiscoveredModelCatalog(emptyList())
        val data = root["data"] as? JsonArray ?: return DiscoveredModelCatalog(emptyList())
        val parsed = data.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val type = obj.string("type")?.trim()?.lowercase()
            if (type != null && type.isNotEmpty() && type != "chat") return@mapNotNull null
            val rawModelId = (obj.string("modelID") ?: obj.string("id"))?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val providerId = obj.string("providerID")?.trim()?.takeIf { it.isNotEmpty() }
            val providerPrefix = providerId?.let { "$it/" }
            val providerModelId = if (providerPrefix != null && rawModelId.startsWith(providerPrefix)) {
                rawModelId.removePrefix(providerPrefix)
            } else {
                rawModelId
            }
            val fullId = if (providerId != null && !rawModelId.startsWith("$providerId/")) {
                "$providerId/$rawModelId"
            } else {
                rawModelId
            }
            val label = obj.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: prettyModel(rawModelId)
            val provider = providerId?.let { id -> ModelProvider(id, providers[id] ?: id) }
            val variantIds = (obj["variants"] as? JsonArray)
                ?.mapNotNull { entry ->
                    when (entry) {
                        is JsonObject -> entry.string("id")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                        is JsonPrimitive -> entry.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                        else -> null
                    }
                }
                ?.distinct()
                .orEmpty()
            val efforts = if (variantIds.isNotEmpty()) {
                (listOf("default") + variantIds).distinct()
            } else {
                emptyList()
            }
            val aliases = listOfNotNull(rawModelId.takeIf { !it.equals(fullId, ignoreCase = true) })
            ModelOption(
                id = fullId,
                label = label,
                aliases = aliases,
                provider = provider,
                efforts = efforts,
                defaultEffort = if (efforts.isNotEmpty()) "default" else null,
                providerModelId = providerId?.let { providerModelId },
            )
        }
        return DiscoveredModelCatalog(models = parsed)
    }

    /**
     * Parses `codex app-server` `model/list` JSON-RPC stdout (`id == 2`).
     * Matches `transcript-blocks.js:parseCodexModelsResponse`.
     */
    fun parseCodexModelsResponse(stdout: String): DiscoveredModelCatalog {
        for (raw in stdout.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("{")) continue
            val root = parseObject(line) ?: continue
            if (root.int("id") != 2) continue
            val data = root.obj("result")?.get("data") as? JsonArray ?: continue
            val parsed = data.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                if (obj.bool("hidden") == true) return@mapNotNull null
                val slug = (obj.string("model") ?: obj.string("id"))?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val displayName = obj.string("displayName")?.trim()?.takeIf { it.isNotEmpty() } ?: slug
                val description = obj.string("description")?.trim()?.takeIf { it.isNotEmpty() }
                val defaultEffort = obj.string("defaultReasoningEffort")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                val efforts = (obj["supportedReasoningEfforts"] as? JsonArray)
                    ?.mapNotNull { entry ->
                        (entry as? JsonObject)?.string("reasoningEffort")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                    }
                    ?.distinct()
                    .orEmpty()
                ModelOption(
                    id = slug,
                    label = displayName,
                    description = description,
                    efforts = efforts,
                    defaultEffort = defaultEffort,
                )
            }
            if (parsed.isNotEmpty()) return DiscoveredModelCatalog(models = parsed)
        }
        return DiscoveredModelCatalog(emptyList())
    }

    /**
     * Parses `agy models` stdout and groups effort-suffixed entries (`-low`, `-medium`, `-high`, `-xhigh`) into
     * model families. Matches `transcript-blocks.js:parseAntigravityModelsOutput` + `groupAntigravityModels`.
     */
    fun parseAntigravityModelsOutput(stdout: String): DiscoveredModelCatalog {
        val clean = ANSI_CSI.replace(stdout, "")
        val rawEntries = mutableListOf<Pair<String, String>>()
        for (line in clean.lineSequence()) {
            val match = AGY_ROW.matchEntire(line) ?: continue
            val id = match.groupValues[1].trim()
            val label = match.groupValues[2].trim()
            if (id.equals("id", ignoreCase = true)) continue
            rawEntries += id to label
        }
        if (rawEntries.isEmpty()) return DiscoveredModelCatalog(emptyList())

        val familiesById = LinkedHashMap<String, MutableAgyFamily>()
        for ((id, rawLabel) in rawEntries) {
            val suffix = AGY_EFFORT_SUFFIX.find(id)
            val familyId = if (suffix != null) id.dropLast(suffix.value.length) else id
            val effort = suffix?.groupValues?.get(1)?.lowercase()
            val baseLabel = if (effort != null) {
                rawLabel.replace(Regex("\\s*\\(?${Regex.escape(effort)}\\)?\\s*$", RegexOption.IGNORE_CASE), "").trim()
            } else {
                rawLabel
            }.ifEmpty { familyId }
            val entry = familiesById.getOrPut(familyId) { MutableAgyFamily(familyId, baseLabel) }
            if (effort != null) {
                if (effort !in entry.efforts) entry.efforts += effort
                entry.variants[effort] = id
            } else {
                entry.plainId = id
            }
        }

        val models = mutableListOf<ModelOption>()
        val families = mutableListOf<ModelFamily>()
        for (entry in familiesById.values) {
            val sortedEfforts = entry.efforts.sortedWith(
                compareBy<String> { effort ->
                    val order = EFFORT_ORDER.indexOf(effort)
                    if (order >= 0) order else Int.MAX_VALUE
                },
            )
            models += ModelOption(
                id = entry.id,
                label = entry.label,
                efforts = sortedEfforts,
                defaultEffort = if ("medium" in sortedEfforts) "medium" else sortedEfforts.firstOrNull(),
            )
            if (sortedEfforts.isNotEmpty()) {
                families += ModelFamily(
                    id = entry.id,
                    variants = sortedEfforts.mapNotNull { effort ->
                        entry.variants[effort]?.let { variantId -> ModelVariant(effort, variantId) }
                    },
                )
            }
        }
        return DiscoveredModelCatalog(models = models, families = families)
    }

    private fun parseOpenCodeProviders(stdout: String?): Map<String, String> {
        if (stdout.isNullOrBlank()) return emptyMap()
        val root = parseObject(stdout.trim()) ?: return emptyMap()
        val data = root["data"] as? JsonArray ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (element in data) {
            val obj = element as? JsonObject ?: continue
            val id = obj.string("id")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val name = obj.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: id
            out[id] = name
        }
        return out
    }

    private fun prettyModel(id: String): String = id
        .split(MODEL_SPLIT)
        .filter { it.isNotEmpty() }
        .joinToString(" ") { word ->
            if (VERSION_TOKEN.containsMatchIn(word)) {
                word.uppercase()
            } else {
                word.replaceFirstChar { it.uppercaseChar() }
            }
        }

    private fun parseObject(raw: String): JsonObject? = try {
        Json.parseToJsonElement(raw) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private class MutableAgyFamily(
        val id: String,
        val label: String,
        val efforts: MutableList<String> = mutableListOf(),
        val variants: LinkedHashMap<String, String> = LinkedHashMap(),
        var plainId: String? = null,
    )
}
