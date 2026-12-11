package com.jarvis.core.routing

import com.jarvis.core.tools.ArgumentNormalizer
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolRegistry
import java.util.Locale

/** Where a user turn goes (SPECIALIST_MODELS_SPEC §5). */
sealed interface RouteDecision {
    /** A complete tool call; still an untrusted proposal that the action pipeline authorises and verifies. */
    data class DirectToolCall(val call: ToolCall.Invoke, val source: String) : RouteDecision
    /** The tool is clear but a required argument is missing. */
    data class Clarify(val call: ToolCall.Clarify, val source: String) : RouteDecision
    /** Conversation, knowledge or anything no stage claimed: handled by the conversation model. */
    data object Conversation : RouteDecision
}

/** One routing stage; returns null when it has no opinion. */
fun interface TurnRouterStage {
    fun route(text: String): RouteDecision?
}

/** Runs stages in order; the first non-null decision wins, otherwise the turn is conversation. */
class TurnRouter(private val stages: List<TurnRouterStage>) {
    fun route(text: String): RouteDecision = stages.firstNotNullOfOrNull { it.route(text) } ?: RouteDecision.Conversation
}

/** Routing configuration with validated defaults (decision D-005). */
data class RoutingSettings(
    /** Longer inputs are never claimed by rules or micro-models; they go to the conversation model. */
    val maxRuleInputChars: Int = 160,
    /** Words stripped from the start of an utterance before matching ("hey jarvis, what's the time"). */
    val leadingFillers: List<String> = listOf(
        "hey jarvis", "ok jarvis", "okay jarvis", "hi jarvis", "jarvis", "hey", "ok", "okay", "please",
        "can you tell me", "could you tell me", "can you please tell me", "tell me", "do you know", "i want to know",
        "suno", "zara", "jara", "सुनो", "ज़रा", "जरा"
    ),
    /** Words stripped from the end of an utterance before matching ("battery kitni hai batao"). */
    val trailingFillers: List<String> = listOf(
        "please", "jarvis", "yaar", "bata do", "batao", "bataiye", "bataye", "bata", "batana", "bolo",
        "बताओ", "बताइए", "बता दो", "बताना"
    )
) {
    init {
        require(maxRuleInputChars in 20..1_000) { "maxRuleInputChars must be between 20 and 1000" }
        require((leadingFillers + trailingFillers).none { it.isBlank() || it != normalizeUtterance(it) }) {
            "fillers must be non-blank and already normalised (lowercase, no punctuation, single spaces)"
        }
    }
}

/**
 * A phrasing rule for one tool: whole-utterance patterns over normalised text plus argument extraction.
 * Patterns must match the entire (filler-stripped) utterance so that "how does a battery work" is not "get_battery".
 * [arguments] receives the successful match (named group `slot` carries the spoken value). It returns raw argument
 * values (normalised and validated by the router), omits an argument it could not understand (→ JARVIS asks for it),
 * or returns null when the utterance is not really for this tool (→ the next rule or the conversation model).
 */
data class ToolRule(
    val modelName: String,
    val patterns: List<Regex>,
    val arguments: (match: MatchResult) -> Map<String, String>? = { emptyMap() }
)

/**
 * High-precision, rule-based first routing stage (the baseline every trained model must beat).
 * Only tools present in [registry] are routed, so pass the registry of tools that have executors on this device.
 */
class RuleRouter(
    private val registry: ToolRegistry,
    private val rules: List<ToolRule> = DefaultToolRules.v1(),
    private val settings: RoutingSettings = RoutingSettings()
) : TurnRouterStage {
    private val leading = settings.leadingFillers.sortedByDescending { it.length }
    private val trailing = settings.trailingFillers.sortedByDescending { it.length }

    override fun route(text: String): RouteDecision? {
        if (text.length > settings.maxRuleInputChars) return null
        val normalized = stripFillers(normalizeUtterance(text))
        if (normalized.isEmpty()) return null
        for (rule in rules) {
            val spec = registry.find(rule.modelName) ?: continue
            val match = rule.patterns.firstNotNullOfOrNull { it.matchEntire(normalized) } ?: continue
            val extracted = rule.arguments(match) ?: continue
            val normalizedArgs = LinkedHashMap<String, String>()
            for ((name, raw) in extracted) {
                val arg = spec.arg(name) ?: return null
                normalizedArgs[name] = ArgumentNormalizer.normalize(arg, raw) ?: return null
            }
            val missing = spec.args.firstOrNull { it.required && it.name !in normalizedArgs }
            return if (missing != null) RouteDecision.Clarify(ToolCall.Clarify(spec, missing.name), SOURCE)
            else RouteDecision.DirectToolCall(ToolCall.Invoke(spec, normalizedArgs), SOURCE)
        }
        return null
    }

    private fun stripFillers(text: String): String {
        var current = text
        var changed = true
        while (changed) {
            changed = false
            leading.firstOrNull { current == it || current.startsWith("$it ") }?.let {
                current = current.removePrefix(it).trim(); changed = true
            }
            trailing.firstOrNull { current == it || current.endsWith(" $it") }?.let {
                current = current.removeSuffix(it).trim(); changed = true
            }
        }
        return current
    }

    companion object { const val SOURCE = "rules" }
}

/** Lowercases, removes apostrophes, replaces punctuation/symbols with spaces and collapses whitespace. */
fun normalizeUtterance(text: String): String = text
    .lowercase(Locale.ROOT)
    .replace(APOSTROPHES, "")
    .replace(PUNCTUATION, " ")
    .replace(WHITESPACE, " ")
    .trim()

private val APOSTROPHES = Regex("['’`]")
private val PUNCTUATION = Regex("[\\p{P}\\p{S}]")
private val WHITESPACE = Regex("\\s+")
