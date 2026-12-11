package com.jarvis.core.micro

import com.jarvis.core.routing.normalizeUtterance
import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolCallParseResult
import com.jarvis.core.tools.ToolCallParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The Python training code (training/) and the app must agree on the alphabet, the input normalisation and the exact
 * tool-call text. Both sides test against the same fixtures in training/fixtures, so drift fails a test on either side.
 */
class TrainingParityTest {
    private fun fixture(name: String) = MiniJson.parse(File("../training/fixtures/$name").readText(Charsets.UTF_8)) as Map<*, *>
    private val catalog = JarvisToolCatalog.v1()

    @Test
    fun `alphabet fixture equals MicroAlphabet V1`() {
        assertEquals(MicroAlphabet.V1, fixture("alphabet-v1.json")["alphabet"])
    }

    @Test
    fun `normalisation fixture matches normalizeUtterance`() {
        val cases = fixture("normalize-cases.json")["cases"] as List<*>
        assertTrue(cases.size >= 8)
        for (case in cases) {
            case as Map<*, *>
            assertEquals(case["normalized"], normalizeUtterance(case["input"] as String), "input: ${case["input"]}")
        }
    }

    @Test
    fun `canonical tool-call text matches the fixture and round-trips through the parser`() {
        val parser = ToolCallParser(catalog)
        val calls = fixture("canonical-calls.json")["calls"] as List<*>
        for (entry in calls) {
            entry as Map<*, *>
            val structured = entry["call"] as Map<*, *>
            val expected = entry["text"] as String
            val call: ToolCall = when {
                "route" in structured -> ToolCall.RouteToConversation
                "clarify" in structured -> ToolCall.Clarify(catalog.find(structured["tool"] as String)!!, structured["clarify"] as String)
                else -> ToolCall.Invoke(
                    catalog.find(structured["tool"] as String)!!,
                    (structured["args"] as Map<*, *>).entries.associate { (k, v) -> k as String to v as String },
                )
            }
            assertEquals(expected, ToolCallJson.canonical(call))
            val parsed = assertIs<ToolCallParseResult.Accepted>(parser.parse(expected), expected)
            assertEquals(expected, ToolCallJson.canonical(parsed.call))
        }
    }

    @Test
    fun `rule predictions are written in canonical form`() {
        val dir = kotlin.io.path.createTempDirectory("micro-predict").toFile()
        try {
            val cases = File(dir, "cases.jsonl")
            cases.writeText(
                """{"id":"1","input":"battery kitni hai"}
                  |{"id":2,"input":"set an alarm for 6 am"}
                  |{"id":"3","input":"alarm lagao"}
                  |{"id":"4","input":"who wrote the ramayana"}
                  |""".trimMargin(),
                Charsets.UTF_8,
            )
            val out = File(dir, "rules.jsonl")
            MicroPredictMain.main(arrayOf("rules", cases.path, out.path, "now=12:00"))
            val outputs = out.readLines().filter { it.isNotBlank() }.map { (MiniJson.parse(it) as Map<*, *>)["output"] }
            assertEquals(
                listOf(
                    """{"tool":"get_battery","args":{}}""",
                    """{"tool":"set_alarm","args":{"time":"06:00"}}""",
                    """{"tool":"set_alarm","clarify":"time"}""",
                    """{"route":"qwen"}""",
                ),
                outputs,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `verify detects a model that does not reproduce its fixture`() {
        val hash = com.jarvis.core.tools.ToolSchemaExporter().toolsHash(catalog)
        val model = BenchmarkMicroModel.build(hash, quantize = false)
        val runtime = MicroGptRuntime(JmmReader.read(model, hash))
        val tokens = listOf(0, 40, 41, 1)
        val session = runtime.newSession()
        val rows = tokens.map { session.step(it).joinToString(",", "[", "]") }
        val good = """{"cases":[{"tokens":${tokens.joinToString(",", "[", "]")},"logits":${rows.joinToString(",", "[", "]")}}]}"""
        assertTrue(VerifyMicroModelMain.verify(model, good) <= 1e-6f)
        // Same logits, different last token: the final row no longer matches.
        val bad = good.replaceFirst("[0,40,41,1]", "[0,40,41,2]")
        assertTrue(VerifyMicroModelMain.verify(model, bad) > VerifyMicroModelMain.TOLERANCE)
    }
}
