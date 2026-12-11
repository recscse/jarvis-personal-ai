package com.jarvis.core.micro

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

/**
 * Generation control flow, using a "constant" model whose output ignores the input: every weight is zero except
 * `ln_f.bias[0] = 1` and `lm_head[target, 0] = 10`, so the logits always favour [target].
 */
class MicroGptRuntimeTest {
    private val vocab = listOf("<bos>", "<sep>", "<eos>", "<unk>", "a", "b", " ")

    private fun constantModel(target: String, blockSize: Int = 16): MicroGptRuntime {
        val arch = JmmArch(layers = 1, heads = 1, embedding = 4, blockSize = blockSize, vocabSize = vocab.size)
        val tensors = LinkedHashMap<String, FloatArray>()
        for ((name, slot) in arch.tensorSlots()) tensors[name] = FloatArray(slot.first.fold(1) { a, b -> a * b })
        tensors.getValue("ln_f.bias")[0] = 1f
        tensors.getValue("lm_head.weight")[vocab.indexOf(target) * arch.embedding] = 10f
        return MicroGptRuntime(JmmReader.read(JmmWriter.write("phone-info", "1", "0".repeat(64), arch, vocab, tensors)))
    }

    @Test
    fun `eos ends generation as complete with its probability`() {
        val result = constantModel("<eos>").generate("ab")
        assertEquals(MicroGeneration.Status.COMPLETE, result.status)
        assertEquals("", result.text)
        assertEquals(1, result.tokens)
        val p = Math.exp(10.0) / (Math.exp(10.0) + vocab.size - 1)
        assertEquals(p, result.meanProbability, 1e-6)
        assertTrue(result.isConfident(MicroModelSettings()))
    }

    @Test
    fun `output is capped at maxOutputChars`() {
        val result = constantModel("a", blockSize = 64).generate("ab", MicroModelSettings(maxOutputChars = 5))
        assertEquals(MicroGeneration.Status.MAX_LENGTH, result.status)
        assertEquals("aaaaa", result.text)
        assertFalse(result.isConfident(MicroModelSettings()))
    }

    @Test
    fun `generation stops when the context is full`() {
        val result = constantModel("b", blockSize = 8).generate("ab")
        assertEquals(MicroGeneration.Status.CONTEXT_FULL, result.status)
        assertEquals("bbbbb", result.text)
        assertEquals(MicroGeneration.Status.CONTEXT_FULL, constantModel("b", blockSize = 8).generate("aaaaaa").status)
    }

    @Test
    fun `special tokens other than eos are invalid output`() {
        assertEquals(MicroGeneration.Status.INVALID_TOKEN, constantModel("<bos>").generate("ab").status)
        assertEquals(MicroGeneration.Status.INVALID_TOKEN, constantModel("<unk>").generate("ab").status)
    }

    @Test
    fun `empty or over-long input is rejected before inference`() {
        val model = constantModel("<eos>", blockSize = 512)
        assertEquals(MicroGeneration.Status.INPUT_REJECTED, model.generate("").status)
        assertEquals(MicroGeneration.Status.INPUT_REJECTED, model.generate("a".repeat(161)).status)
        assertEquals(MicroGeneration.Status.COMPLETE, model.generate("a".repeat(160)).status)
    }

    @Test
    fun `cancellation is honoured between tokens`() {
        var calls = 0
        val result = constantModel("a", blockSize = 64).generate("ab") { ++calls > 3 }
        assertEquals(MicroGeneration.Status.CANCELLED, result.status)
        assertEquals("aaa", result.text)
    }

    @Test
    fun `settings are validated`() {
        listOf(
            { MicroModelSettings(knownModels = emptySet()) },
            { MicroModelSettings(maxInputChars = 0) },
            { MicroModelSettings(minMeanProbability = 1.5) },
            { MicroModelSettings(probeText = " ") },
        ).forEach { build ->
            try {
                build()
                throw AssertionError("accepted invalid settings")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }
    @Test
    fun `constrained decoding emits only grammar text and reports the model's own low confidence`() {
        val routeOnly = ToolCallGrammar.forTools(com.jarvis.core.tools.ToolRegistry(emptyList()), emptySet())
        val jsonVocab = listOf("<bos>", "<sep>", "<eos>", "<unk>", "a") + "{\"route:qwn}".map { it.toString() }.distinct()
        val arch = JmmArch(layers = 1, heads = 1, embedding = 4, blockSize = 64, vocabSize = jsonVocab.size)
        val tensors = LinkedHashMap<String, FloatArray>()
        for ((name, slot) in arch.tensorSlots()) tensors[name] = FloatArray(slot.first.fold(1) { a, b -> a * b })
        tensors.getValue("ln_f.bias")[0] = 1f
        tensors.getValue("lm_head.weight")[jsonVocab.indexOf("a") * arch.embedding] = 10f
        val runtime = MicroGptRuntime(JmmReader.read(JmmWriter.write("phone-info", "1", "0".repeat(64), arch, jsonVocab, tensors)))

        val result = runtime.generate("ab", grammar = routeOnly)
        assertEquals(MicroGeneration.Status.COMPLETE, result.status)
        assertEquals("""{"route":"qwen"}""", result.text)
        val p = 1.0 / (Math.exp(10.0) + jsonVocab.size - 1)
        assertEquals(p, result.minProbability, 1e-9)
        assertFalse(result.isConfident(MicroModelSettings()))
    }

    @Test
    fun `constrained decoding stops with INVALID_TOKEN when the vocabulary cannot continue the grammar`() {
        val routeOnly = ToolCallGrammar.forTools(com.jarvis.core.tools.ToolRegistry(emptyList()), emptySet())
        assertEquals(MicroGeneration.Status.INVALID_TOKEN, constantModel("a").generate("ab", grammar = routeOnly).status)
    }
}
