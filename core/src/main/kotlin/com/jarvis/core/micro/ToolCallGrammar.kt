package com.jarvis.core.micro

import com.jarvis.core.tools.ArgSpec
import com.jarvis.core.tools.ArgType
import com.jarvis.core.tools.ToolCallParser
import com.jarvis.core.tools.ToolDomain
import com.jarvis.core.tools.ToolRegistry

/**
 * Prefix automaton over every canonical tool-call text a specialist may emit (docs/SPECIALIST_MODELS_SPEC.md §6.2, P7).
 *
 * The language is exactly the [ToolCallJson.canonical] output for the given tools: `{"route":"qwen"}`, a clarify for a
 * required argument, or an invocation with every required argument and any subset of optional ones in schema order,
 * each value typed (free text without quotes/backslashes/control characters within `maxLength`, enum values, `HH:mm`
 * times, integers within bounds without leading zeros, `true`/`false`). Masking the model's next character with
 * [Cursor.allows] makes malformed or schema-invalid output impossible; the parser and the action pipeline still check
 * everything afterwards.
 */
class ToolCallGrammar private constructor(private val templates: List<List<Segment>>) {

    /** Decoding position: the set of template positions consistent with the text emitted so far. Immutable. */
    inner class Cursor internal constructor(private val states: List<State>) {
        val isDead: Boolean get() = states.isEmpty()

        /** True when the text so far is a complete, valid tool call. */
        val canFinish: Boolean get() = states.any { it.segment == templates[it.template].size }

        fun allows(codePoint: Int): Boolean = states.any { advanceOne(it, codePoint) != null }

        fun advance(codePoint: Int): Cursor = Cursor(closure(states.mapNotNull { advanceOne(it, codePoint) }))
    }

    internal data class State(val template: Int, val segment: Int, val inner: Any?)

    fun start(): Cursor = Cursor(closure(templates.indices.map { State(it, 0, templates[it][0].start()) }))

    /** True when [text] is exactly one complete string of the language. */
    fun accepts(text: String): Boolean {
        var cursor = start()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!cursor.allows(cp)) return false
            cursor = cursor.advance(cp)
            i += Character.charCount(cp)
        }
        return cursor.canFinish
    }

    private fun advanceOne(state: State, cp: Int): State? {
        val segments = templates[state.template]
        if (state.segment >= segments.size) return null
        val next = segments[state.segment].step(state.inner, cp) ?: return null
        return State(state.template, state.segment, next)
    }

    /** Adds positions reachable by finishing a segment without consuming a character. */
    private fun closure(states: List<State>): List<State> {
        val out = LinkedHashSet<State>()
        val queue = ArrayDeque(states)
        while (queue.isNotEmpty()) {
            val s = queue.removeFirst()
            if (!out.add(s)) continue
            val segments = templates[s.template]
            if (s.segment < segments.size && segments[s.segment].canEnd(s.inner)) {
                val following = s.segment + 1
                queue += State(s.template, following, if (following < segments.size) segments[following].start() else null)
            }
        }
        return out.toList()
    }

    // --- segments ---------------------------------------------------------------------------------------------------

    internal interface Segment {
        fun start(): Any?
        fun step(state: Any?, cp: Int): Any?
        fun canEnd(state: Any?): Boolean
    }

    private class Literal(text: String) : Segment {
        private val codePoints = text.codePoints().toArray()
        override fun start(): Any = 0
        override fun step(state: Any?, cp: Int): Any? {
            val i = state as Int
            return if (i < codePoints.size && codePoints[i] == cp) i + 1 else null
        }
        override fun canEnd(state: Any?) = state as Int == codePoints.size
    }

    /**
     * Free text inside quotes: no quote, backslash or control character; no leading or trailing whitespace (the parser
     * trims, so the emitted text stays canonical); 1..maxLength UTF-16 units. State is the length, negated after a
     * whitespace character.
     */
    private class FreeText(private val maxLength: Int) : Segment {
        override fun start(): Any = 0
        override fun step(state: Any?, cp: Int): Any? {
            val n = kotlin.math.abs(state as Int)
            val next = n + Character.charCount(cp)
            if (next > maxLength || cp == '"'.code || cp == '\\'.code || Character.isISOControl(cp)) return null
            if (!Character.isWhitespace(cp)) return next
            // Whitespace needs a following non-space character, so it cannot be first or fill the last position.
            return if (n == 0 || next >= maxLength) null else -next
        }
        override fun canEnd(state: Any?) = state as Int >= 1
    }

    private class Choice(private val values: List<String>) : Segment {
        override fun start(): Any = ""
        override fun step(state: Any?, cp: Int): Any? {
            val candidate = (state as String) + String(Character.toChars(cp))
            return candidate.takeIf { c -> values.any { it.startsWith(c) } }
        }
        override fun canEnd(state: Any?) = state in values
    }

    /** Decimal integer in [min, max] without leading zeros (non-negative bounds only). */
    private class IntegerValue(private val min: Long, private val max: Long) : Segment {
        override fun start(): Any? = null
        override fun step(state: Any?, cp: Int): Any? {
            if (cp !in '0'.code..'9'.code) return null
            val digit = (cp - '0'.code).toLong()
            val value = state as Long?
            if (value == 0L) return null // no leading zeros
            val next = if (value == null) digit else value * 10 + digit
            return next.takeIf { viable(it) }
        }

        /** True when [prefix] is in range or some longer number starting with it is (so decoding never dead-ends). */
        private fun viable(prefix: Long): Boolean {
            if (prefix in min..max) return true
            if (prefix == 0L) return false
            var low = prefix
            var high = prefix
            while (low <= max) {
                if (high >= min) return true
                low *= 10
                high = high * 10 + 9
            }
            return false
        }
        override fun canEnd(state: Any?) = state is Long && state >= min
    }

    /** `HH:mm`, 00:00..23:59, as [ToolCallJson] writes times. */
    private object Time : Segment {
        override fun start(): Any = ""
        override fun step(state: Any?, cp: Int): Any? {
            val candidate = (state as String) + String(Character.toChars(cp))
            return candidate.takeIf { isPrefix(it) }
        }
        override fun canEnd(state: Any?) = (state as String).length == 5

        private fun isPrefix(t: String): Boolean {
            if (t.length > 5) return false
            for ((i, c) in t.withIndex()) {
                val ok = when (i) {
                    0 -> c in '0'..'2'
                    1 -> c in '0'..'9' && (t[0] != '2' || c in '0'..'3')
                    2 -> c == ':'
                    3 -> c in '0'..'5'
                    else -> c in '0'..'9'
                }
                if (!ok) return false
            }
            return true
        }
    }

    companion object {
        private const val MAX_OPTIONAL_ARGS = 4
        private const val MAX_INT = 999_999_999

        /** Grammar for tools of [domains] in [registry], plus `{"route":"qwen"}`. */
        fun forTools(registry: ToolRegistry, domains: Set<ToolDomain>): ToolCallGrammar {
            val q = ToolCallJson::quote
            val templates = ArrayList<List<Segment>>()
            templates += listOf(Literal("""{"${ToolCallParser.ROUTE}":"${ToolCallParser.CONVERSATION_ROUTE}"}"""))
            for (spec in registry.specs.filter { it.domain in domains }) {
                val tool = q(spec.modelName)
                spec.args.filter { it.required }.forEach { arg ->
                    templates += listOf(Literal("""{"tool":$tool,"clarify":${q(arg.name)}}"""))
                }
                val optional = spec.args.filter { !it.required }
                require(optional.size <= MAX_OPTIONAL_ARGS) { "${spec.modelName} has too many optional arguments for the grammar" }
                for (mask in 0 until (1 shl optional.size)) {
                    val included = spec.args.filter { it.required || (mask shr optional.indexOf(it)) and 1 == 1 }
                    val segments = ArrayList<Segment>()
                    segments += Literal("""{"tool":$tool,"args":{""")
                    included.forEachIndexed { index, arg ->
                        segments += Literal((if (index > 0) "," else "") + q(arg.name) + ":")
                        segments += value(arg)
                    }
                    segments += Literal("}}")
                    templates += segments
                }
            }
            return ToolCallGrammar(templates)
        }

        private fun value(arg: ArgSpec): List<Segment> = when (arg.type) {
            ArgType.STRING, ArgType.APP_NAME -> listOf(Literal("\""), FreeText(arg.maxLength), Literal("\""))
            ArgType.ENUM -> listOf(Literal("\""), Choice(arg.enumValues), Literal("\""))
            ArgType.TIME_OF_DAY -> listOf(Literal("\""), Time, Literal("\""))
            ArgType.BOOLEAN -> listOf(Choice(listOf("true", "false")))
            ArgType.DURATION_SECONDS -> listOf(IntegerValue(maxOf(1, arg.minInt ?: 1).toLong(), (arg.maxInt ?: 86_400).toLong()))
            // The parser reads at most 9 digits; negative integers are not emitted.
            ArgType.INT -> listOf(IntegerValue(maxOf(0, arg.minInt ?: 0).toLong(), minOf(arg.maxInt ?: MAX_INT, MAX_INT).toLong()))
        }
    }
}
