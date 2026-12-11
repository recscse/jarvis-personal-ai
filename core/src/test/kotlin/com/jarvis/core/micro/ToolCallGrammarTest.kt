package com.jarvis.core.micro

import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolCallParseResult
import com.jarvis.core.tools.ToolCallParser
import com.jarvis.core.tools.ToolDomain
import com.jarvis.core.tools.ToolSchemaExporter
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Constrained decoding (spec §6.2, P7): the grammar's language is exactly the parser-accepted canonical tool calls. */
class ToolCallGrammarTest {
    private val catalog = JarvisToolCatalog.v1()
    private val parser = ToolCallParser(catalog)
    private val both = ToolCallGrammar.forTools(catalog, setOf(ToolDomain.PHONE_INFO, ToolDomain.PHONE_CONTROL))
    private val info = ToolCallGrammar.forTools(catalog, setOf(ToolDomain.PHONE_INFO))
    private val control = ToolCallGrammar.forTools(catalog, setOf(ToolDomain.PHONE_CONTROL))
    private val alphabet = MicroAlphabet.V1.filter { it.codePointCount(0, it.length) == 1 && !it.startsWith("<") }.map { it.codePointAt(0) }

    @Test
    fun `every canonical fixture call is in the language`() {
        val calls = (MiniJson.parse(File("../training/fixtures/canonical-calls.json").readText(Charsets.UTF_8)) as Map<*, *>)["calls"] as List<*>
        assertTrue(calls.size >= 10)
        for (entry in calls) {
            val text = (entry as Map<*, *>)["text"] as String
            assertTrue(both.accepts(text), text)
        }
    }

    @Test
    fun `hand-picked valid calls are accepted`() {
        listOf(
            """{"route":"qwen"}""",
            """{"tool":"get_battery","args":{}}""",
            """{"tool":"get_today_events","args":{"day":"tomorrow"}}""",
            """{"tool":"set_alarm","args":{"time":"23:59"}}""",
            """{"tool":"set_alarm","args":{"time":"06:30","label":"gym जाना"}}""",
            """{"tool":"set_alarm","clarify":"time"}""",
            """{"tool":"set_timer","args":{"seconds":86400}}""",
            """{"tool":"torch","args":{"on":false}}""",
            """{"tool":"open_settings","args":{"page":"wifi"}}""",
            """{"tool":"open_app","args":{"app":"whats app"}}""",
        ).forEach { assertTrue(both.accepts(it), it) }
    }

    @Test
    fun `invalid calls are rejected`() {
        listOf(
            """{"tool":"set_alarm","args":{"time":"24:00"}}""",
            """{"tool":"set_alarm","args":{"time":"6:30"}}""",
            """{"tool":"set_timer","args":{"seconds":0}}""",
            """{"tool":"set_timer","args":{"seconds":090}}""",
            """{"tool":"set_timer","args":{"seconds":86401}}""",
            """{"tool":"set_timer","args":{"seconds":"90"}}""",
            """{"tool":"torch","args":{"on":"true"}}""",
            """{"tool":"torch","args":{}}""",
            """{"tool":"open_settings","args":{"page":"wif"}}""",
            """{"tool":"open_app","args":{"app":" maps"}}""",
            """{"tool":"open_app","args":{"app":"maps "}}""",
            """{"tool":"open_app","args":{"app":""}}""",
            """{"tool":"open_app","args":{"app":"${"x".repeat(49)}"}}""",
            """{"tool":"set_alarm","args":{"label":"gym","time":"06:30"}}""",
            """{"tool":"get_battery","args":{"x":1}}""",
            """{"tool":"get_battery","clarify":"x"}""",
            """{"tool":"delete_everything","args":{}}""",
            """{"route":"qwen"} """,
            """{"route":"qwen""",
            "",
        ).forEach { assertFalse(both.accepts(it), it) }
    }

    @Test
    fun `each specialist can only name its own domain`() {
        assertTrue(info.accepts("""{"tool":"get_battery","args":{}}"""))
        assertFalse(info.accepts("""{"tool":"torch","args":{"on":true}}"""))
        assertTrue(control.accepts("""{"tool":"torch","args":{"on":true}}"""))
        assertFalse(control.accepts("""{"tool":"get_battery","args":{}}"""))
        assertTrue(info.accepts("""{"route":"qwen"}""") && control.accepts("""{"route":"qwen"}"""))
    }

    @Test
    fun `after an argument-free tool opens its args only the closing brace may follow`() {
        var cursor = info.start()
        """{"tool":"get_battery","args":{""".codePoints().forEach { cursor = cursor.advance(it) }
        assertEquals(listOf('}'.code), alphabet.filter { cursor.allows(it) })
        assertFalse(cursor.canFinish)
    }

    @Test
    fun `random walks through the grammar always produce parser-accepted canonical text`() {
        val random = Random(20261211)
        repeat(3_000) {
            val grammar = if (it % 2 == 0) both else control
            var cursor = grammar.start()
            val text = StringBuilder()
            while (true) {
                val allowed = alphabet.filter { cp -> cursor.allows(cp) }
                if (cursor.canFinish && (allowed.isEmpty() || random.nextInt(4) == 0)) break
                assertTrue(allowed.isNotEmpty(), "dead end after $text")
                val cp = allowed[random.nextInt(allowed.size)]
                text.appendCodePoint(cp)
                cursor = cursor.advance(cp)
            }
            val output = text.toString()
            val parsed = assertIs<ToolCallParseResult.Accepted>(parser.parse(output), output)
            assertEquals(output, ToolCallJson.canonical(parsed.call))
        }
    }

    @Test
    fun `constrained decoding of an untrained model never emits malformed output`() {
        val hash = ToolSchemaExporter().toolsHash(catalog)
        val runtime = MicroGptRuntime(JmmReader.read(BenchmarkMicroModel.build(hash, quantize = true), expectedToolsHash = hash))
        val settings = MicroModelSettings(maxOutputChars = 96)
        var complete = 0
        var unconstrainedMalformed = 0
        val inputs = listOf("battery kitni hai", "torch on karo", "set alarm for 6", "open whatsapp", "timer 5 minute", "wifi settings")
        for (input in inputs) {
            val start = System.nanoTime()
            val result = runtime.generate(input, settings, grammar = control)
            val ms = (System.nanoTime() - start) / 1_000_000
            println("constrained status=${result.status} tokens=${result.tokens} gen_ms=$ms")
            assertNotEquals(MicroGeneration.Status.INVALID_TOKEN, result.status)
            if (result.status == MicroGeneration.Status.COMPLETE) {
                complete++
                val parsed = assertIs<ToolCallParseResult.Accepted>(parser.parse(result.text), result.text)
                assertEquals(result.text, ToolCallJson.canonical(parsed.call))
            } else {
                assertEquals(MicroGeneration.Status.MAX_LENGTH, result.status)
                assertTrue(control.run { var c = start(); result.text.codePoints().forEach { cp -> c = c.advance(cp) }; !c.isDead }, "prefix left the grammar")
            }
            if (parser.parse(runtime.generate(input, settings).text) !is ToolCallParseResult.Accepted) unconstrainedMalformed++
        }
        println("constrained complete=$complete/${inputs.size} unconstrained_malformed=$unconstrainedMalformed/${inputs.size}")
    }
}
