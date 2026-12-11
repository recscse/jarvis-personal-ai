package com.jarvis.core.micro

import com.jarvis.core.tools.ArgType
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolCallParser

/**
 * Canonical text of a tool call in the wire format of docs/SPECIALIST_MODELS_SPEC.md §3.2 — the exact string a
 * micro-model is trained to emit. Keys are ordered `tool`, `args` (in the tool's argument order) / `clarify`; durations and
 * integers are JSON numbers, booleans are JSON booleans, everything else is a string. `training/jarvis_micro/common.py`
 * produces the same text; `TrainingParityTest` and the Python tests check both against shared fixtures.
 */
object ToolCallJson {
    fun canonical(call: ToolCall): String = when (call) {
        is ToolCall.RouteToConversation -> """{"${ToolCallParser.ROUTE}":"${ToolCallParser.CONVERSATION_ROUTE}"}"""
        is ToolCall.Clarify -> """{"tool":${quote(call.spec.modelName)},"clarify":${quote(call.missingArgument)}}"""
        is ToolCall.Invoke -> buildString {
            append("{\"tool\":").append(quote(call.spec.modelName)).append(",\"args\":{")
            var first = true
            for (arg in call.spec.args) {
                val value = call.arguments[arg.name] ?: continue
                if (!first) append(',')
                first = false
                append(quote(arg.name)).append(':')
                when (arg.type) {
                    ArgType.INT, ArgType.DURATION_SECONDS, ArgType.BOOLEAN -> append(value)
                    else -> append(quote(value))
                }
            }
            append("}}")
        }
    }

    internal fun quote(value: String): String = buildString {
        append('"')
        for (c in value) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
