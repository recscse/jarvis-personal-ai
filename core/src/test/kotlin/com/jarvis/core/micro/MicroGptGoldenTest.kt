package com.jarvis.core.micro

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.math.abs

/**
 * Golden test (docs/SPECIALIST_MODELS_SPEC.md §6.4): the Kotlin runtime, decoding incrementally with its KV cache, must
 * reproduce full-sequence PyTorch logits to 1e-4. Weights come from the integer hash shared with golden_reference.py,
 * are written to a `.jmm` file in memory and read back, so the format and the maths are checked together.
 */
class MicroGptGoldenTest {
    private val fixture = MiniJson.parse(
        requireNotNull(javaClass.getResource("/micro/golden_logits.json")).readText(Charsets.UTF_8)
    ) as Map<*, *>
    private val cases = (fixture["cases"] as List<*>).map { it as Map<*, *> }

    @Test
    fun `kotlin logits match pytorch for every position and greedy continuation`() {
        assertEquals(2, cases.size)
        for (case in cases) {
            val runtime = MicroGptRuntime(JmmReader.read(goldenBytes(case, quantize = false), TOOLS_HASH))
            val expected = (case["logits"] as List<*>).map { row -> (row as List<*>).map { (it as Number).toFloat() } }
            val session = runtime.newSession()
            var worst = 0f
            var last = FloatArray(0)
            for ((position, token) in ints(case["tokens"]).withIndex()) {
                last = session.step(token)
                expected[position].forEachIndexed { i, value -> worst = maxOf(worst, abs(last[i] - value)) }
            }
            println("golden ${name(case)} f32 max_abs_logit_diff=$worst")
            assertTrue(worst <= 1e-4f, "${name(case)}: max logit difference $worst exceeds 1e-4")
            for (token in ints(case["greedy"])) {
                assertEquals(token, last.indices.maxBy { last[it] }, "${name(case)}: greedy token")
                last = session.step(token)
            }
        }
    }

    @Test
    fun `kotlin encoding matches the reference tokens`() {
        for (case in cases) {
            val model = JmmReader.read(goldenBytes(case, quantize = false), TOOLS_HASH)
            val input = (case["case"] as Map<*, *>)["input"] as String
            val tokens = ints(case["tokens"])
            assertContentEquals(tokens.subList(1, tokens.size - 1).toIntArray(), model.vocab.encode(input))
        }
    }

    @Test
    fun `int8 per-row quantisation stays close to float logits`() {
        for (case in cases) {
            val model = JmmReader.read(goldenBytes(case, quantize = true), TOOLS_HASH)
            assertTrue(model.quantized)
            val runtime = MicroGptRuntime(model)
            val expected = (case["logits"] as List<*>).map { row -> (row as List<*>).map { (it as Number).toFloat() } }
            val session = runtime.newSession()
            var worst = 0f
            for ((position, token) in ints(case["tokens"]).withIndex()) {
                val logits = session.step(token)
                expected[position].forEachIndexed { i, value -> worst = maxOf(worst, abs(logits[i] - value)) }
            }
            println("golden ${name(case)} int8 max_abs_logit_diff=$worst")
            assertTrue(worst < 0.05f, "${name(case)}: int8 max logit difference $worst")
        }
    }

    @Test
    fun `erf approximation is accurate`() {
        val known = mapOf(0.0 to 0.0, 0.5 to 0.5204998778130465, 1.0 to 0.8427007929497149, 2.0 to 0.9953222650189527, -1.5 to -0.9661051464753108)
        known.forEach { (x, expected) -> assertEquals(expected, MicroGptRuntime.erf(x), 2e-7) }
    }

    private fun goldenBytes(case: Map<*, *>, quantize: Boolean): ByteArray {
        val c = case["case"] as Map<*, *>
        val vocab = (case["vocab"] as List<*>).map { it as String }
        val arch = JmmArch(
            layers = (c["n_layer"] as Long).toInt(),
            heads = (c["n_head"] as Long).toInt(),
            embedding = (c["n_embd"] as Long).toInt(),
            blockSize = (c["block_size"] as Long).toInt(),
            vocabSize = vocab.size,
            gelu = GeluKind.entries.first { it.wireName == c["gelu"] },
            layerNormEpsilon = (fixture["ln_eps"] as Number).toDouble(),
        )
        val withBias = c["bias"] as Boolean
        val tied = c["tied"] as Boolean
        val tensors = LinkedHashMap<String, FloatArray>()
        for ((tensorName, slot) in arch.tensorSlots()) {
            if (tensorName.endsWith(".bias") && !withBias) continue
            if (tensorName == "lm_head.weight" && tied) continue
            val count = slot.first.fold(1) { a, b -> a * b }
            tensors[tensorName] = FloatArray(count) { goldenValue(tensorName, it) }
        }
        return JmmWriter.write("golden", "test", TOOLS_HASH, arch, vocab, tensors, quantizeMatrices = quantize)
    }

    private fun ints(value: Any?): List<Int> = (value as List<*>).map { (it as Long).toInt() }
    private fun name(case: Map<*, *>) = (case["case"] as Map<*, *>)["name"]

    companion object {
        private val TOOLS_HASH = "0".repeat(64)

        private fun fnv1a32(text: String): Int {
            var h = 0x811C9DC5.toInt()
            for (b in text.toByteArray(Charsets.UTF_8)) h = (h xor (b.toInt() and 0xFF)) * 0x01000193
            return h
        }

        private fun fmix32(input: Int): Int {
            var h = input
            h = h xor (h ushr 16)
            h *= 0x85EBCA6B.toInt()
            h = h xor (h ushr 13)
            h *= 0xC2B2AE35.toInt()
            h = h xor (h ushr 16)
            return h
        }

        /** Same formula as `golden_value` in golden_reference.py (32-bit wrap-around arithmetic). */
        fun goldenValue(name: String, index: Int): Float {
            val h = fmix32(fnv1a32(name) + index * 0x9E3779B9.toInt())
            val u = (h.toLong() and 0xFFFFFFFFL) / 4294967296.0 - 0.5
            val isNorm = ".ln_" in name || name.startsWith("ln_f")
            val value = when {
                isNorm && name.endsWith(".weight") -> 1.0 + 0.2 * u
                isNorm -> 0.2 * u
                else -> 0.5 * u
            }
            return value.toFloat()
        }
    }
}
