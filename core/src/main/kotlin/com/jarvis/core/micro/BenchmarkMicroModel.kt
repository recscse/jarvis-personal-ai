package com.jarvis.core.micro

import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.tools.ToolSchemaExporter
import java.io.File
import java.util.Random

/** The v1 character alphabet of spec §6.1: specials, lowercase Latin, digits, punctuation, space and the Devanagari block. */
object MicroAlphabet {
    val V1: List<String> = buildList {
        addAll(listOf(MicroVocab.BOS, MicroVocab.SEP, MicroVocab.EOS, MicroVocab.UNK))
        ('a'..'z').forEach { add(it.toString()) }
        ('0'..'9').forEach { add(it.toString()) }
        " .,?!'\"-:;/{}[]_@#%&+=()".forEach { add(it.toString()) }
        (0x0900..0x097F).filter { Character.isDefined(it) }.forEach { add(String(Character.toChars(it))) }
    }
}

/**
 * Builds a random-weight model at the full v1 size (4 layers, 4 heads, d_model 128, context 256; spec §6.1) for timing
 * load and generation on the phone before any trained model exists. Its output is meaningless; it is never used to route
 * commands (MicroModelSettings.useForRouting stays false).
 */
object BenchmarkMicroModel {
    val ARCH = JmmArch(layers = 4, heads = 4, embedding = 128, blockSize = 256, vocabSize = MicroAlphabet.V1.size)
    const val VERSION = "benchmark-random"

    fun build(toolsHash: String, quantize: Boolean, seed: Long = 20261211L): ByteArray {
        val random = Random(seed)
        val tensors = LinkedHashMap<String, FloatArray>()
        for ((name, slot) in ARCH.tensorSlots()) {
            if (name == "lm_head.weight") continue
            val count = slot.first.fold(1) { a, b -> a * b }
            tensors[name] = when {
                name.endsWith(".bias") -> FloatArray(count)
                (".ln_" in name || name.startsWith("ln_f")) -> FloatArray(count) { 1f }
                else -> FloatArray(count) { (random.nextGaussian() * 0.02).toFloat() }
            }
        }
        return JmmWriter.write("phone-info", VERSION, toolsHash, ARCH, MicroAlphabet.V1, tensors, quantize)
    }

    fun parameterCount(): Long = ARCH.tensorSlots()
        .filterKeys { it != "lm_head.weight" }
        .values.sumOf { slot -> slot.first.fold(1L) { a, b -> a * b } }
}

/** `./gradlew :core:writeBenchmarkMicroModel` — writes f32 and int8 benchmark `.jmm` files carrying the current tools_hash. */
object BenchmarkMicroModelMain {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 1) { "Usage: BenchmarkMicroModelMain <output-directory>" }
        val directory = File(args[0]).apply { mkdirs() }
        val hash = ToolSchemaExporter().toolsHash(JarvisToolCatalog.v1())
        for ((suffix, quantize) in listOf("f32" to false, "int8" to true)) {
            val file = File(directory, "phone-info-benchmark-$suffix.jmm")
            file.writeBytes(BenchmarkMicroModel.build(hash, quantize))
            println("Wrote ${file.path} (${file.length()} bytes, ${BenchmarkMicroModel.parameterCount()} parameters)")
        }
    }
}
