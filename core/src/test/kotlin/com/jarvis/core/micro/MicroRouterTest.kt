package com.jarvis.core.micro

import com.jarvis.core.routing.RouteDecision
import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolDomain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MicroRouterTest {
    private val catalog = JarvisToolCatalog.v1()

    private fun gen(text: String, mean: Double = 0.99, min: Double = 0.9, status: MicroGeneration.Status = MicroGeneration.Status.COMPLETE) =
        MicroGeneration(text, status, mean, min, text.length)

    private fun specialist(name: String, domain: ToolDomain, seen: MutableList<String> = mutableListOf(), output: () -> MicroGeneration) =
        MicroSpecialist(name, domain) { seen += it; output() }

    @Test
    fun `confident in-domain call becomes a direct tool call with its source`() {
        val seen = mutableListOf<String>()
        val events = mutableListOf<MicroRouteEvent>()
        val router = MicroRouter(listOf(specialist("phone-info", ToolDomain.PHONE_INFO, seen) { gen("""{"tool":"get_battery","args":{}}""") }), catalog, onEvent = { events += it })
        val decision = assertIs<RouteDecision.DirectToolCall>(router.route("Phone ka JUICE kitna bacha?"))
        assertEquals("get_battery", decision.call.spec.modelName)
        assertEquals("micro:phone-info", decision.source)
        assertEquals(listOf("phone ka juice kitna bacha"), seen, "specialists receive normalised text")
        assertEquals(listOf("tool"), events.map { it.outcome })
    }

    @Test
    fun `clarify is passed on for the specialist's own tool`() {
        val router = MicroRouter(listOf(specialist("phone-control", ToolDomain.PHONE_CONTROL) { gen("""{"tool":"set_alarm","clarify":"time"}""") }), catalog)
        assertEquals("time", assertIs<RouteDecision.Clarify>(router.route("ek alarm chahiye")).call.missingArgument)
    }

    @Test
    fun `unusable proposals fall through to the next specialist then to nobody`() {
        val events = mutableListOf<MicroRouteEvent>()
        val cases = listOf(
            gen("""{"tool":"get_battery","args":{}}""", mean = 0.5) to "low_confidence",
            gen("""{"tool":"get_battery","args":{}}""", min = 0.1) to "low_confidence",
            gen("""{"tool":"get_battery""", status = MicroGeneration.Status.MAX_LENGTH) to "low_confidence",
            gen("""{"tool":"get_battery","args":{"x":1}}""") to "rejected_unknown_argument",
            gen("""{"route":"qwen"}""") to "not_mine",
            gen("""{"tool":"open_app","args":{"app":"youtube"}}""") to "wrong_domain",
        )
        for ((generation, outcome) in cases) {
            events.clear()
            val router = MicroRouter(listOf(specialist("phone-info", ToolDomain.PHONE_INFO) { generation }), catalog, onEvent = { events += it })
            assertNull(router.route("anything"), outcome)
            assertEquals(listOf(outcome), events.map { it.outcome })
        }
        val second = MicroRouter(
            listOf(
                specialist("phone-info", ToolDomain.PHONE_INFO) { gen("""{"route":"qwen"}""") },
                specialist("phone-control", ToolDomain.PHONE_CONTROL) { gen("""{"tool":"torch","args":{"on":true}}""") },
            ),
            catalog,
        )
        assertEquals("micro:phone-control", assertIs<RouteDecision.DirectToolCall>(second.route("light jalao")).source)
    }

    @Test
    fun `tools without an executor on this device are not routable`() {
        val router = MicroRouter(listOf(specialist("phone-info", ToolDomain.PHONE_INFO) { gen("""{"tool":"get_battery","args":{}}""") }), catalog.only(setOf("get_time")))
        assertNull(router.route("battery"))
    }

    @Test
    fun `empty or over-long input never reaches a model`() {
        var calls = 0
        val router = MicroRouter(listOf(specialist("phone-info", ToolDomain.PHONE_INFO) { calls++; gen("""{"route":"qwen"}""") }), catalog)
        assertNull(router.route("?!"))
        assertNull(router.route("a".repeat(161)))
        assertEquals(0, calls)
        assertTrue(MicroRouter(emptyList(), catalog).isEmpty)
    }

    // --- adoption record ------------------------------------------------------------------------------------------

    private val passing = JmmAdoption(
        adopted = true, date = "2026-12-11", evaluatedSha256 = "a".repeat(64), heldOutCases = 320, notMineCases = 110,
        casesPerLanguage = mapOf("en" to 120, "hi" to 80, "hinglish" to 120),
        metrics = mapOf("exact_match" to 0.97, "malformed_rate" to 0.0, "not_mine_accuracy" to 0.99, "wrong_execution_rate" to 0.003, "coverage" to 0.9),
        beatsRules = true,
    )

    private fun adopted(record: JmmAdoption?): JmmFile {
        val arch = JmmArch(layers = 1, heads = 1, embedding = 4, blockSize = 8, vocabSize = 5)
        val vocab = listOf("<bos>", "<sep>", "<eos>", "<unk>", "a")
        val tensors = LinkedHashMap<String, FloatArray>()
        for ((name, slot) in arch.tensorSlots()) if (slot.second) tensors[name] = FloatArray(slot.first.fold(1) { a, b -> a * b }) { 0.1f }
        return JmmReader.read(JmmWriter.write("phone-info", "1", "0".repeat(64), arch, vocab, tensors, adoption = record))
    }

    @Test
    fun `adoption record round-trips and a passing record is accepted`() {
        val file = adopted(passing)
        assertEquals(passing, file.adoption)
        assertNull(MicroModelSettings().adoptionProblem(file))
    }

    @Test
    fun `the app re-checks every adoption threshold`() {
        val settings = MicroModelSettings()
        assertTrue(settings.adoptionProblem(adopted(null))!!.startsWith("not adopted"))
        val failing = listOf(
            passing.copy(adopted = false),
            passing.copy(heldOutCases = 299),
            passing.copy(notMineCases = 99),
            passing.copy(casesPerLanguage = mapOf("en" to 200, "hinglish" to 120)),
            passing.copy(metrics = passing.metrics + ("exact_match" to 0.94)),
            passing.copy(metrics = passing.metrics + ("malformed_rate" to 0.01)),
            passing.copy(metrics = passing.metrics - "malformed_rate"),
            passing.copy(metrics = passing.metrics + ("not_mine_accuracy" to 0.96)),
            passing.copy(metrics = passing.metrics + ("wrong_execution_rate" to 0.006)),
            passing.copy(metrics = passing.metrics + ("clarify_accuracy" to 0.8)),
            passing.copy(beatsRules = false),
        )
        failing.forEach { record -> assertTrue(settings.adoptionProblem(adopted(record)) != null, record.toString()) }
    }
}
