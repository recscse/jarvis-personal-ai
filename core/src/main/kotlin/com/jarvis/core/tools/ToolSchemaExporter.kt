package com.jarvis.core.tools

import java.security.MessageDigest

/**
 * Produces the single, deterministic tool list (SPECIALIST_MODELS_SPEC §3.1) read by the micro-model data generator,
 * training/evaluation scripts and the Qwen system prompt. No hand-maintained tool list may exist elsewhere.
 *
 * `tools_hash` is the SHA-256 of the canonical compact JSON of the tools array. A trained model records the hash it was
 * trained on, and the app refuses a model whose hash differs from its own.
 */
class ToolSchemaExporter(private val schemaVersion: Int = SCHEMA_VERSION) {
    init { require(schemaVersion >= 1) { "schemaVersion must be at least 1" } }

    /** Exports only tools models may call; conversation and knowledge capabilities are routed, not called. */
    fun exportedTools(registry: ToolRegistry): List<ToolSpec> =
        registry.specs.filter { it.domain == ToolDomain.PHONE_CONTROL || it.domain == ToolDomain.PHONE_INFO }

    fun toolsHash(registry: ToolRegistry): String = sha256(toolsArray(exportedTools(registry), pretty = false, indent = ""))

    /** Pretty, stable JSON document with a trailing newline (suitable for a committed golden file). */
    fun export(registry: ToolRegistry): String {
        val tools = exportedTools(registry)
        return buildString {
            append("{\n")
            append("  \"schema_version\": ").append(schemaVersion).append(",\n")
            append("  \"tools_hash\": ").append(quote(sha256(toolsArray(tools, pretty = false, indent = "")))).append(",\n")
            append("  \"tools\": ").append(toolsArray(tools, pretty = true, indent = "  ")).append("\n")
            append("}\n")
        }
    }

    private fun toolsArray(tools: List<ToolSpec>, pretty: Boolean, indent: String): String {
        val items = tools.sortedBy { it.modelName }.map { tool(it) }
        if (!pretty) return items.joinToString(",", "[", "]")
        if (items.isEmpty()) return "[]"
        return items.joinToString(",\n", "[\n", "\n$indent]") { "$indent  $it" }
    }

    private fun tool(spec: ToolSpec): String = obj(
        "name" to quote(spec.modelName),
        "domain" to quote(spec.domain.name),
        "version" to spec.manifest.version.toString(),
        "description" to quote(spec.modelDescription),
        "requires_approval" to spec.manifest.requiresApproval.toString(),
        "args" to spec.args.joinToString(",", "[", "]") { arg(it) }
    )

    private fun arg(spec: ArgSpec): String {
        val fields = mutableListOf(
            "name" to quote(spec.name),
            "type" to quote(spec.type.name),
            "required" to spec.required.toString(),
            "description" to quote(spec.description)
        )
        if (spec.type == ArgType.ENUM) fields += "values" to spec.enumValues.joinToString(",", "[", "]") { quote(it) }
        if (spec.minInt != null) fields += "min" to spec.minInt.toString()
        if (spec.maxInt != null) fields += "max" to spec.maxInt.toString()
        if (spec.type == ArgType.STRING || spec.type == ArgType.APP_NAME) fields += "max_length" to spec.maxLength.toString()
        return obj(*fields.toTypedArray())
    }

    private fun obj(vararg fields: Pair<String, String>): String =
        fields.joinToString(",", "{", "}") { (key, value) -> "${quote(key)}:$value" }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { c ->
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    companion object { const val SCHEMA_VERSION = 1 }
}
