package com.jarvis.core.micro

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.test.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class JmmReaderTest {
    private val hash = "ab".repeat(32)
    private val vocab = listOf("<bos>", "<sep>", "<eos>", "<unk>", "a", "b", "ब")
    private val arch = JmmArch(layers = 1, heads = 2, embedding = 4, blockSize = 8, vocabSize = vocab.size)

    private fun tensors(withBias: Boolean = true): LinkedHashMap<String, FloatArray> {
        val out = LinkedHashMap<String, FloatArray>()
        for ((name, slot) in arch.tensorSlots()) {
            if (!withBias && name.endsWith(".bias")) continue
            if (name == "lm_head.weight") continue
            out[name] = FloatArray(slot.first.fold(1) { a, b -> a * b }) { (it % 7) * 0.1f - 0.3f }
        }
        return out
    }

    private fun valid(quantize: Boolean = false) = JmmWriter.write("phone-info", "2026.12.1", hash, arch, vocab, tensors(), quantize, "td-1")

    /** Builds a file around a hand-written header so each validation rule can be hit directly. */
    private fun raw(header: String, data: ByteArray = ByteArray(0)): ByteArray {
        val headerBytes = header.toByteArray(Charsets.UTF_8)
        return "JMM1".toByteArray() + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(headerBytes.size).array() + headerBytes + data
    }

    private fun headerOf(bytes: ByteArray): String {
        val length = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return String(bytes, 8, length, Charsets.UTF_8)
    }

    private fun dataOf(bytes: ByteArray): ByteArray {
        val length = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return bytes.copyOfRange(8 + length, bytes.size)
    }

    private fun expect(code: JmmException.Code, expectedHash: String? = null, bytes: () -> ByteArray) {
        try {
            JmmReader.read(bytes(), expectedHash)
            fail("expected $code")
        } catch (error: JmmException) {
            assertEquals(code, error.code, error.message)
        }
    }

    @Test
    fun `valid file round-trips header and tensors`() {
        val file = JmmReader.read(valid(), expectedToolsHash = hash)
        assertEquals("phone-info", file.name)
        assertEquals("2026.12.1", file.version)
        assertEquals("td-1", file.trainDataVersion)
        assertEquals(arch, file.arch)
        assertFalse(file.quantized)
        assertEquals(tensors().keys, file.tensors.keys)
        tensors().forEach { (name, values) -> assertTrue(values.contentEquals(file.tensors.getValue(name)), name) }
        assertNull(file.tensors["lm_head.weight"])
        assertEquals(listOf(4, 5, 3, 6), file.vocab.encode("abzब").toList())
    }

    @Test
    fun `int8 file dequantises to q times row scale`() {
        val file = JmmReader.read(valid(quantize = true))
        assertTrue(file.quantized)
        val original = tensors().getValue("h.0.mlp.c_fc.weight")
        val loaded = file.tensors.getValue("h.0.mlp.c_fc.weight")
        val columns = arch.embedding
        for (r in 0 until 4 * arch.embedding) {
            val scale = (0 until columns).maxOf { kotlin.math.abs(original[r * columns + it]) } / 127f
            for (c in 0 until columns) assertEquals(original[r * columns + c], loaded[r * columns + c], scale / 2 + 1e-7f)
        }
        // Vectors stay float32.
        assertTrue(tensors().getValue("h.0.ln_1.weight").contentEquals(file.tensors.getValue("h.0.ln_1.weight")))
    }

    @Test
    fun `biases are optional`() {
        val bytes = JmmWriter.write("phone-info", "1", hash, arch, vocab, tensors(withBias = false))
        assertNull(JmmReader.read(bytes).tensors["h.0.ln_1.bias"])
    }

    @Test
    fun `tools hash mismatch is refused`() {
        expect(JmmException.Code.TOOLS_HASH_MISMATCH, expectedHash = "cd".repeat(32)) { valid() }
    }

    @Test
    fun `framing errors are refused`() {
        expect(JmmException.Code.TRUNCATED) { "JMM1".toByteArray() }
        expect(JmmException.Code.BAD_MAGIC) { valid().also { it[3] = '2'.code.toByte() } }
        expect(JmmException.Code.TRUNCATED) { valid().copyOf(20) }
        expect(JmmException.Code.MALFORMED_HEADER) { raw("") }
        expect(JmmException.Code.MALFORMED_HEADER) { raw("{\"name\":") }
        expect(JmmException.Code.MALFORMED_HEADER) { raw("[]") }
        expect(JmmException.Code.OUT_OF_BOUNDS) { valid().let { it.copyOf(it.size - 4) } }
        try {
            JmmReader.read(valid(), maxFileBytes = 64)
            fail("expected TOO_LARGE")
        } catch (error: JmmException) {
            assertEquals(JmmException.Code.TOO_LARGE, error.code)
        }
    }

    @Test
    fun `header field errors are refused`() {
        val header = headerOf(valid())
        val data = dataOf(valid())
        fun edited(from: String, to: String): ByteArray {
            assertTrue(header.contains(from), "fixture header contains $from")
            return raw(header.replaceFirst(from, to), data)
        }
        expect(JmmException.Code.MALFORMED_HEADER) { edited("\"name\":\"phone-info\"", "\"name\":\"Phone Info\"") }
        expect(JmmException.Code.MALFORMED_HEADER) { edited("\"tools_hash\":\"$hash\"", "\"tools_hash\":\"xyz\"") }
        expect(JmmException.Code.UNSUPPORTED_ARCH) { edited("\"type\":\"gpt\"", "\"type\":\"rnn\"") }
        expect(JmmException.Code.UNSUPPORTED_ARCH) { edited("\"n_head\":2", "\"n_head\":3") }
        expect(JmmException.Code.UNSUPPORTED_ARCH) { edited("\"gelu\":\"erf\"", "\"gelu\":\"relu\"") }
        expect(JmmException.Code.BAD_VOCAB) { edited("\"vocab_size\":7", "\"vocab_size\":8") }
        expect(JmmException.Code.BAD_VOCAB) { edited("\"<unk>\"", "\"<oov>\"") }
        expect(JmmException.Code.BAD_VOCAB) { edited("\"a\",\"b\"", "\"a\",\"a\"") }
        expect(JmmException.Code.BAD_VOCAB) { edited("\"a\",\"b\"", "\"a\",\"bc\"") }
        expect(JmmException.Code.UNKNOWN_TENSOR) { edited("\"name\":\"ln_f.weight\"", "\"name\":\"ln_g.weight\"") }
        expect(JmmException.Code.SHAPE_MISMATCH) { edited("\"name\":\"ln_f.weight\",\"shape\":[4]", "\"name\":\"ln_f.weight\",\"shape\":[5]") }
        expect(JmmException.Code.UNSUPPORTED_DTYPE) { edited("\"name\":\"ln_f.weight\",\"shape\":[4],\"dtype\":\"f32\"", "\"name\":\"ln_f.weight\",\"shape\":[4],\"dtype\":\"f16\"") }
        expect(JmmException.Code.MALFORMED_HEADER) { edited("\"name\":\"ln_f.weight\",\"shape\":[4],\"dtype\":\"f32\",\"offset\":", "\"name\":\"ln_f.weight\",\"shape\":[4],\"dtype\":\"f32\",\"offset\":1.5,\"x\":") }
        expect(JmmException.Code.OUT_OF_BOUNDS) { edited("\"name\":\"ln_f.weight\",\"shape\":[4],\"dtype\":\"f32\",\"offset\":", "\"name\":\"ln_f.weight\",\"shape\":[4],\"dtype\":\"f32\",\"offset\":9999") }
    }

    @Test
    fun `missing required tensor and non-finite values are refused`() {
        expect(JmmException.Code.MISSING_TENSOR) {
            JmmWriter.write("phone-info", "1", hash, arch, vocab, tensors().apply { remove("wpe.weight") })
        }
        expect(JmmException.Code.BAD_VALUE) {
            JmmWriter.write("phone-info", "1", hash, arch, vocab, tensors().apply { getValue("ln_f.weight")[0] = Float.NaN })
        }
    }

    @Test
    fun `mini json rejects malformed input`() {
        listOf("{\"a\":1,\"a\":2}", "{\"a\":01}", "[1,]", "{\"a\":1} x", "\"\\x\"", "nul").forEach { text ->
            try {
                MiniJson.parse(text)
                fail("accepted $text")
            } catch (expected: MiniJson.SyntaxError) {
            }
        }
        assertEquals(mapOf("a" to listOf(1L, 2.5, "x\u00e9", true, null)), MiniJson.parse("{\"a\":[1,2.5,\"x\\u00e9\",true,null]}"))
    }
}
