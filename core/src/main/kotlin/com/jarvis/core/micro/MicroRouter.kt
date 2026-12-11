package com.jarvis.core.micro

import com.jarvis.core.routing.RouteDecision
import com.jarvis.core.routing.TurnRouterStage
import com.jarvis.core.routing.normalizeUtterance
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolCallParseResult
import com.jarvis.core.tools.ToolCallParser
import com.jarvis.core.tools.ToolDomain
import com.jarvis.core.tools.ToolRegistry

/** One adopted, switched-on specialist (spec §5, §6). [generate] receives normalised text. */
class MicroSpecialist(
    val name: String,
    val domain: ToolDomain,
    val generate: (String) -> MicroGeneration,
) {
    companion object {
        /**
         * The specialist for a loaded model; the runtime is used by one caller at a time. With constrained decoding on,
         * it can only emit `{"route":"qwen"}` or calls to [callable] tools of its own [domain].
         */
        fun of(file: JmmFile, domain: ToolDomain, settings: MicroModelSettings, callable: ToolRegistry): MicroSpecialist {
            val runtime = MicroGptRuntime(file)
            val grammar = if (settings.constrainedDecoding) ToolCallGrammar.forTools(callable, setOf(domain)) else null
            return MicroSpecialist(file.name, domain) { text -> runtime.generate(text, settings, grammar = grammar) }
        }

        /** Domain served by each known specialist name. */
        val DOMAINS: Map<String, ToolDomain> = mapOf("phone-info" to ToolDomain.PHONE_INFO, "phone-control" to ToolDomain.PHONE_CONTROL)
    }
}

/** Counts-only outcome of one specialist inference, for performance logs (never the text). */
data class MicroRouteEvent(val model: String, val status: MicroGeneration.Status, val outcome: String, val millis: Long)

/**
 * Second routing stage (spec §5): after the rule router declined, each specialist proposes a tool call for the normalised
 * text. A proposal is used only if generation completed with confidence above the thresholds, the app's own
 * [ToolCallParser] accepts it, and the tool belongs to that specialist's domain and is callable on this device.
 * Otherwise the next specialist is tried, then the turn goes to the conversation model.
 *
 * Inference is slow compared with rules, so this stage is never called from the UI thread (see CentralTaskEntry).
 * Calls are serialised because runtimes are single-threaded.
 */
class MicroRouter(
    private val specialists: List<MicroSpecialist>,
    callable: ToolRegistry,
    private val settings: MicroModelSettings = MicroModelSettings(),
    private val clock: () -> Long = System::nanoTime,
    private val onEvent: (MicroRouteEvent) -> Unit = {},
) : TurnRouterStage {
    private val parser = ToolCallParser(callable)
    private val lock = Any()

    val isEmpty: Boolean get() = specialists.isEmpty()

    override fun route(text: String): RouteDecision? {
        if (specialists.isEmpty()) return null
        val normalized = normalizeUtterance(text)
        if (normalized.isEmpty() || normalized.length > settings.maxInputChars) return null
        synchronized(lock) {
            for (specialist in specialists) {
                val start = clock()
                val generation = specialist.generate(normalized)
                val millis = (clock() - start) / 1_000_000
                val decision = decide(specialist, generation)
                onEvent(MicroRouteEvent(specialist.name, generation.status, decision.second, millis))
                decision.first?.let { return it }
            }
        }
        return null
    }

    private fun decide(specialist: MicroSpecialist, generation: MicroGeneration): Pair<RouteDecision?, String> {
        if (!generation.isConfident(settings)) return null to "low_confidence"
        return when (val parsed = parser.parse(generation.text)) {
            is ToolCallParseResult.Rejected -> null to "rejected_${parsed.reason.name.lowercase()}"
            is ToolCallParseResult.Accepted -> when (val call = parsed.call) {
                is ToolCall.RouteToConversation -> null to "not_mine"
                is ToolCall.Invoke ->
                    if (call.spec.domain != specialist.domain) null to "wrong_domain"
                    else RouteDecision.DirectToolCall(call, source(specialist)) to "tool"
                is ToolCall.Clarify ->
                    if (call.spec.domain != specialist.domain) null to "wrong_domain"
                    else RouteDecision.Clarify(call, source(specialist)) to "clarify"
            }
        }
    }

    private fun source(specialist: MicroSpecialist) = "micro:${specialist.name}"
}
