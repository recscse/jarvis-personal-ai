package com.jarvis.core.tools

/** Why a model's tool call was rejected. Only these codes are logged, never the model text. */
enum class ToolCallRejection {
    EMPTY, TOO_LONG, MALFORMED_JSON, NOT_AN_OBJECT, UNEXPECTED_FIELD, UNKNOWN_ROUTE, UNKNOWN_TOOL,
    UNKNOWN_ARGUMENT, MISSING_ARGUMENT, INVALID_ARGUMENT_VALUE, INVALID_CLARIFY
}

sealed interface ToolCallParseResult {
    data class Accepted(val call: ToolCall) : ToolCallParseResult
    data class Rejected(val reason: ToolCallRejection) : ToolCallParseResult
}

/**
 * Strict parser for the tool-call wire format (SPECIALIST_MODELS_SPEC §3.2):
 *
 * - `{"tool":"set_alarm","args":{"time":"06:00"}}`  (args may be omitted when empty)
 * - `{"route":"qwen"}`
 * - `{"tool":"set_alarm","clarify":"time"}`
 *
 * Anything else is rejected. Argument values are type-checked against the [ToolSpec] and normalised.
 * Accepted output is still an untrusted proposal; the action pipeline authorises and verifies it.
 */
class ToolCallParser(
    private val registry: ToolRegistry,
    private val maxChars: Int = 256
) {
    init { require(maxChars in 16..4_096) { "maxChars must be between 16 and 4096" } }

    fun parse(text: String): ToolCallParseResult {
        val input = text.trim()
        if (input.isEmpty()) return reject(ToolCallRejection.EMPTY)
        if (input.length > maxChars) return reject(ToolCallRejection.TOO_LONG)
        val root = try {
            StrictJsonReader(input).readDocument()
        } catch (_: StrictJsonReader.MalformedJson) {
            return reject(ToolCallRejection.MALFORMED_JSON)
        }
        if (root !is JsonValue.Obj) return reject(ToolCallRejection.NOT_AN_OBJECT)
        val fields = root.fields
        return when {
            ROUTE in fields -> parseRoute(fields)
            CLARIFY in fields -> parseClarify(fields)
            TOOL in fields -> parseInvoke(fields)
            else -> reject(ToolCallRejection.UNEXPECTED_FIELD)
        }
    }

    private fun parseRoute(fields: Map<String, JsonValue>): ToolCallParseResult {
        if (fields.keys != setOf(ROUTE)) return reject(ToolCallRejection.UNEXPECTED_FIELD)
        val route = (fields[ROUTE] as? JsonValue.Str)?.value
        return if (route == CONVERSATION_ROUTE) ToolCallParseResult.Accepted(ToolCall.RouteToConversation)
        else reject(ToolCallRejection.UNKNOWN_ROUTE)
    }

    private fun parseClarify(fields: Map<String, JsonValue>): ToolCallParseResult {
        if (fields.keys != setOf(TOOL, CLARIFY)) return reject(ToolCallRejection.UNEXPECTED_FIELD)
        val spec = toolOf(fields) ?: return reject(ToolCallRejection.UNKNOWN_TOOL)
        val argName = (fields[CLARIFY] as? JsonValue.Str)?.value ?: return reject(ToolCallRejection.INVALID_CLARIFY)
        val arg = spec.arg(argName) ?: return reject(ToolCallRejection.INVALID_CLARIFY)
        if (!arg.required) return reject(ToolCallRejection.INVALID_CLARIFY)
        return ToolCallParseResult.Accepted(ToolCall.Clarify(spec, argName))
    }

    private fun parseInvoke(fields: Map<String, JsonValue>): ToolCallParseResult {
        if (!setOf(TOOL, ARGS).containsAll(fields.keys)) return reject(ToolCallRejection.UNEXPECTED_FIELD)
        val spec = toolOf(fields) ?: return reject(ToolCallRejection.UNKNOWN_TOOL)
        val rawArgs = when (val args = fields[ARGS]) {
            null -> emptyMap()
            is JsonValue.Obj -> args.fields
            else -> return reject(ToolCallRejection.INVALID_ARGUMENT_VALUE)
        }
        if (rawArgs.keys.any { spec.arg(it) == null }) return reject(ToolCallRejection.UNKNOWN_ARGUMENT)
        if (spec.args.any { it.required && it.name !in rawArgs }) return reject(ToolCallRejection.MISSING_ARGUMENT)
        val normalized = LinkedHashMap<String, String>()
        for ((name, value) in rawArgs) {
            val raw = when (value) {
                is JsonValue.Str -> value.value
                is JsonValue.Int -> value.value.toString()
                is JsonValue.Bool -> value.value.toString()
                is JsonValue.Obj -> return reject(ToolCallRejection.INVALID_ARGUMENT_VALUE)
            }
            normalized[name] = ArgumentNormalizer.normalize(spec.arg(name)!!, raw)
                ?: return reject(ToolCallRejection.INVALID_ARGUMENT_VALUE)
        }
        return ToolCallParseResult.Accepted(ToolCall.Invoke(spec, normalized))
    }

    private fun toolOf(fields: Map<String, JsonValue>): ToolSpec? =
        (fields[TOOL] as? JsonValue.Str)?.value?.let(registry::find)

    private fun reject(reason: ToolCallRejection) = ToolCallParseResult.Rejected(reason)

    companion object {
        const val TOOL = "tool"
        const val ARGS = "args"
        const val ROUTE = "route"
        const val CLARIFY = "clarify"
        const val CONVERSATION_ROUTE = "qwen"
    }
}

/** Validates and normalises one argument value; returns null when the value is not acceptable. */
object ArgumentNormalizer {
    private val INT = Regex("-?\\d{1,9}")
    private val TIME = Regex("(\\d{1,2}):(\\d{2})")
    private const val MAX_DURATION_SECONDS = 86_400

    fun normalize(spec: ArgSpec, raw: String): String? = when (spec.type) {
        ArgType.STRING, ArgType.APP_NAME -> raw.trim().takeIf {
            it.isNotEmpty() && it.length <= spec.maxLength && it.none { c -> Character.isISOControl(c) }
        }
        ArgType.INT -> raw.takeIf { INT.matches(it) }?.toInt()?.takeIf { inBounds(spec, it) }?.toString()
        ArgType.DURATION_SECONDS -> raw.takeIf { INT.matches(it) }?.toInt()
            ?.takeIf { it >= 1 && it <= (spec.maxInt ?: MAX_DURATION_SECONDS) && it >= (spec.minInt ?: 1) }
            ?.toString()
        ArgType.TIME_OF_DAY -> TIME.matchEntire(raw)?.let { match ->
            val hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toInt()
            if (hour in 0..23 && minute in 0..59) "%02d:%02d".format(hour, minute) else null
        }
        ArgType.BOOLEAN -> raw.takeIf { it == "true" || it == "false" }
        ArgType.ENUM -> raw.takeIf { it in spec.enumValues }
    }

    private fun inBounds(spec: ArgSpec, value: Int): Boolean =
        (spec.minInt == null || value >= spec.minInt) && (spec.maxInt == null || value <= spec.maxInt)
}

internal sealed interface JsonValue {
    data class Str(val value: String) : JsonValue
    data class Int(val value: Long) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue
}

/**
 * Minimal, strict JSON reader for tool calls: objects, strings, integers and booleans only.
 * Rejects arrays, null, fractions, exponents, duplicate keys, nesting deeper than 2 and trailing content.
 */
internal class StrictJsonReader(private val text: String) {
    class MalformedJson : Exception()

    private var pos = 0

    fun readDocument(): JsonValue {
        val value = readValue(depth = 0)
        skipWhitespace()
        if (pos != text.length) throw MalformedJson()
        return value
    }

    private fun readValue(depth: kotlin.Int): JsonValue {
        skipWhitespace()
        if (pos >= text.length) throw MalformedJson()
        return when (val c = text[pos]) {
            '{' -> readObject(depth)
            '"' -> JsonValue.Str(readString())
            't' -> { expectLiteral("true"); JsonValue.Bool(true) }
            'f' -> { expectLiteral("false"); JsonValue.Bool(false) }
            else -> if (c == '-' || c in '0'..'9') readInteger() else throw MalformedJson()
        }
    }

    private fun readObject(depth: kotlin.Int): JsonValue.Obj {
        if (depth >= MAX_DEPTH) throw MalformedJson()
        pos++ // '{'
        val fields = LinkedHashMap<String, JsonValue>()
        skipWhitespace()
        if (peek() == '}') { pos++; return JsonValue.Obj(fields) }
        while (true) {
            skipWhitespace()
            if (peek() != '"') throw MalformedJson()
            val key = readString()
            skipWhitespace()
            if (peek() != ':') throw MalformedJson()
            pos++
            val value = readValue(depth + 1)
            if (fields.put(key, value) != null) throw MalformedJson()
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                '}' -> { pos++; return JsonValue.Obj(fields) }
                else -> throw MalformedJson()
            }
        }
    }

    private fun readString(): String {
        pos++ // opening quote
        val out = StringBuilder()
        while (true) {
            if (pos >= text.length) throw MalformedJson()
            val c = text[pos++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> {
                    if (pos >= text.length) throw MalformedJson()
                    when (val e = text[pos++]) {
                        '"', '\\', '/' -> out.append(e)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) throw MalformedJson()
                            val code = text.substring(pos, pos + 4).toIntOrNull(16) ?: throw MalformedJson()
                            out.append(code.toChar())
                            pos += 4
                        }
                        else -> throw MalformedJson()
                    }
                }
                c < ' ' -> throw MalformedJson()
                else -> out.append(c)
            }
        }
    }

    private fun readInteger(): JsonValue.Int {
        val start = pos
        if (peek() == '-') pos++
        val digitsStart = pos
        while (pos < text.length && text[pos] in '0'..'9') pos++
        val digits = text.substring(digitsStart, pos)
        if (digits.isEmpty() || digits.length > 15 || (digits.length > 1 && digits[0] == '0')) throw MalformedJson()
        if (pos < text.length && (text[pos] == '.' || text[pos] == 'e' || text[pos] == 'E')) throw MalformedJson()
        return JsonValue.Int(text.substring(start, pos).toLong())
    }

    private fun expectLiteral(literal: String) {
        if (!text.startsWith(literal, pos)) throw MalformedJson()
        pos += literal.length
    }

    private fun peek(): Char? = if (pos < text.length) text[pos] else null

    private fun skipWhitespace() {
        while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')) pos++
    }

    private companion object { const val MAX_DEPTH = 2 }
}
