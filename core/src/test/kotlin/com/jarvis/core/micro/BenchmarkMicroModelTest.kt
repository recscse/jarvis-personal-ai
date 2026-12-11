package com.jarvis.core.micro

import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolSchemaExporter
import kotlin.test.Test
import kotlin.test.assertTrue

class BenchmarkMicroModelTest {
    private val hash = ToolSchemaExporter().toolsHash(JarvisToolCatalog.v1())

    @Test
    fun `v1 alphabet covers the spec symbols`() {
        val vocab = MicroVocab(MicroAlphabet.V1)
        assertTrue(MicroAlphabet.V1.size in 150..260, "alphabet size ${MicroAlphabet.V1.size}")
        assertTrue(vocab.encode("battery kitni hai? {\"tool\":\"get_battery\"} बैटरी कितनी है").none { it == vocab.unk })
    }

    @Test
    fun `benchmark model has the spec size, loads with the app hash and generates`() {
        assertTrue(BenchmarkMicroModel.parameterCount() in 800_000L..950_000L, "parameters ${BenchmarkMicroModel.parameterCount()}")
        for (quantize in listOf(false, true)) {
            val bytes = BenchmarkMicroModel.build(hash, quantize)
            val loadStart = System.nanoTime()
            val runtime = MicroGptRuntime(JmmReader.read(bytes, expectedToolsHash = hash))
            val loadMs = (System.nanoTime() - loadStart) / 1_000_000
            val generateStart = System.nanoTime()
            val result = runtime.generate("battery kitni hai", MicroModelSettings(maxOutputChars = 40))
            val generateMs = (System.nanoTime() - generateStart) / 1_000_000
            println("benchmark int8=$quantize bytes=${bytes.size} load_ms=$loadMs gen_ms=$generateMs tokens=${result.tokens} status=${result.status}")
            assertTrue(result.tokens in 1..40)
            assertTrue(BenchmarkMicroModel.build(hash, quantize).contentEquals(bytes), "build must be deterministic")
        }
    }
}
