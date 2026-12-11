package com.jarvis.core.micro

import com.jarvis.core.routing.DefaultToolRules
import com.jarvis.core.routing.RouteDecision
import com.jarvis.core.routing.RuleRouter
import com.jarvis.core.routing.normalizeUtterance
import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolCallParseResult
import com.jarvis.core.tools.ToolCallParser
import com.jarvis.core.tools.ToolSchemaExporter
import java.io.File
import java.time.LocalTime
import kotlin.system.exitProcess

/**
 * Command-line helpers for the training workflow (training/README.md). They run the app's own code — the Kotlin
 * micro-model runtime, `ToolCallParser` and `RuleRouter` — so evaluation scores what the phone would actually do.
 * They read and write local files only and print counts, never inputs or outputs.
 */
object MicroPredictMain {
    /**
     * `rules|micro <cases.jsonl> <predictions.jsonl> [model.jmm] [now=HH:mm] [constrained=false]`.
     * Micro mode decodes with the grammar of the model's own domain (spec §6.2) unless `constrained=false`.
     * Each case line is `{"id": "...", "input": "..."}` (other fields ignored). Each prediction line is
     * `{"id","output","parse"}` plus `status`, `mean_p`, `min_p`, `model_sha256` for micro-models. `output` is the canonical tool call when
     * the parser accepted it, otherwise the raw text; `parse` is `accepted` or the rejection code.
     */
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size >= 3) { "Usage: MicroPredictMain rules|micro <cases.jsonl> <predictions.jsonl> [model.jmm] [now=HH:mm] [constrained=false]" }
        val mode = args[0]
        val cases = readCases(File(args[1]))
        val output = File(args[2]).apply { parentFile?.mkdirs() }
        val now = args.firstOrNull { it.startsWith("now=") }?.removePrefix("now=")?.let(LocalTime::parse) ?: LocalTime.NOON
        val catalog = JarvisToolCatalog.v1()
        val lines = when (mode) {
            "rules" -> {
                val router = RuleRouter(catalog, DefaultToolRules.v1 { now })
                cases.map { (id, input) ->
                    val call = when (val decision = router.route(input)) {
                        is RouteDecision.DirectToolCall -> decision.call
                        is RouteDecision.Clarify -> decision.call
                        else -> ToolCall.RouteToConversation
                    }
                    """{"id":${ToolCallJson.quote(id)},"output":${ToolCallJson.quote(ToolCallJson.canonical(call))},"parse":"accepted"}"""
                }
            }
            "micro" -> {
                val modelPath = args.getOrNull(3)?.takeUnless { it.contains('=') } ?: error("micro mode needs a model path")
                val settings = MicroModelSettings(constrainedDecoding = args.none { it == "constrained=false" })
                val bytes = File(modelPath).readBytes()
                // Recorded on every line so training/adopt.py can prove which exact file was evaluated.
                val sha256 = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
                val file = JmmReader.read(bytes, ToolSchemaExporter().toolsHash(catalog), settings.maxFileBytes)
                println("App adoption check for ${file.name}: ${settings.adoptionProblem(file) ?: "passes (can be switched on in the app)"}")
                val runtime = MicroGptRuntime(file)
                val parser = ToolCallParser(catalog)
                val domain = MicroSpecialist.DOMAINS[file.name]
                val grammar = if (settings.constrainedDecoding && domain != null) ToolCallGrammar.forTools(catalog, setOf(domain)) else null
                println("Decoding: ${if (grammar != null) "constrained to $domain tools" else "unconstrained"}")
                cases.map { (id, input) ->
                    val generation = runtime.generate(normalizeUtterance(input), settings, grammar = grammar)
                    val (text, parse) = when (val parsed = parser.parse(generation.text)) {
                        is ToolCallParseResult.Accepted -> ToolCallJson.canonical(parsed.call) to "accepted"
                        is ToolCallParseResult.Rejected -> generation.text to parsed.reason.name
                    }
                    """{"id":${ToolCallJson.quote(id)},"output":${ToolCallJson.quote(text)},"parse":"$parse",""" +
                        """"status":"${generation.status}","mean_p":${generation.meanProbability},"min_p":${generation.minProbability},""" +
                        """"model_sha256":"$sha256"}"""
                }
            }
            else -> error("mode must be rules or micro")
        }
        output.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        println("Wrote ${lines.size} predictions ($mode) to ${output.path}")
    }

    internal fun readCases(file: File): List<Pair<String, String>> = file.readLines(Charsets.UTF_8)
        .filter { it.isNotBlank() }
        .mapIndexed { index, line ->
            val case = MiniJson.parse(line) as? Map<*, *> ?: error("line ${index + 1} is not an object")
            val id = when (val raw = case["id"]) {
                is String -> raw
                is Long -> raw.toString()
                else -> error("line ${index + 1} needs an id")
            }
            id to (case["input"] as? String ?: error("line ${index + 1} needs an input"))
        }
}

/**
 * `<model.jmm> <fixture.json>`: checks that the Kotlin runtime reproduces the PyTorch logits the export wrote for this
 * trained model (spec §6.4) to 1e-4, and that the model carries the app's tools_hash. Exit code 1 on any mismatch.
 */
object VerifyMicroModelMain {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "Usage: VerifyMicroModelMain <model.jmm> <fixture.json>" }
        val worst = verify(File(args[0]).readBytes(), File(args[1]).readText(Charsets.UTF_8))
        println("max_abs_logit_diff=$worst")
        if (worst > TOLERANCE) {
            println("FAILED: Kotlin runtime does not match the exported PyTorch logits")
            exitProcess(1)
        }
        println("OK")
    }

    const val TOLERANCE = 1e-4f

    /** Returns the largest absolute logit difference over every fixture case and position. */
    fun verify(model: ByteArray, fixtureJson: String): Float {
        val file = JmmReader.read(model, ToolSchemaExporter().toolsHash(JarvisToolCatalog.v1()))
        val runtime = MicroGptRuntime(file)
        val fixture = MiniJson.parse(fixtureJson) as? Map<*, *> ?: error("fixture must be an object")
        val cases = fixture["cases"] as? List<*> ?: error("fixture needs cases")
        require(cases.isNotEmpty()) { "fixture has no cases" }
        var worst = 0f
        for (case in cases) {
            case as Map<*, *>
            val tokens = (case["tokens"] as List<*>).map { (it as Long).toInt() }
            val logits = (case["logits"] as List<*>).map { row -> (row as List<*>).map { (it as Number).toFloat() } }
            require(tokens.size == logits.size) { "fixture tokens and logits differ in length" }
            val session = runtime.newSession()
            tokens.forEachIndexed { position, token ->
                val actual = session.step(token)
                logits[position].forEachIndexed { i, expected -> worst = maxOf(worst, kotlin.math.abs(actual[i] - expected)) }
            }
        }
        return worst
    }
}
