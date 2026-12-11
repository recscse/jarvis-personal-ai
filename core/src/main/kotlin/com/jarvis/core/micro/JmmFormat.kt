package com.jarvis.core.micro

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * `.jmm` — JARVIS micro-model weights file (docs/SPECIALIST_MODELS_SPEC.md §6.3).
 *
 * Layout: `"JMM1"` | header length (u32 LE) | header JSON (UTF-8) | data section.
 * Tensor `offset` / `scale_offset` are byte offsets into the data section; values are little-endian.
 * `f32` tensors hold float32 values; `int8` tensors (rank 2 only) hold one signed byte per value plus one float32
 * scale per row, so `w[r, c] = q[r, c] * scale[r]`. Matrices use PyTorch `nn.Linear` layout `[out, in]`.
 *
 * Tensor names (nanoGPT, without the `transformer.` prefix), for `d = n_embd`, `V = vocab_size`:
 * `wte.weight [V, d]`, `wpe.weight [block_size, d]`, per layer `i`:
 * `h.i.ln_1.weight|bias [d]`, `h.i.attn.c_attn.weight [3d, d]` + `.bias [3d]`, `h.i.attn.c_proj.weight [d, d]` + `.bias [d]`,
 * `h.i.ln_2.weight|bias [d]`, `h.i.mlp.c_fc.weight [4d, d]` + `.bias [4d]`, `h.i.mlp.c_proj.weight [d, 4d]` + `.bias [d]`,
 * then `ln_f.weight|bias [d]` and optional `lm_head.weight [V, d]` (absent = tied to `wte.weight`).
 * Every `.bias` is optional (absent = zero). Unknown tensors are refused.
 */
class JmmException(val code: Code, message: String) : Exception(message) {
    enum class Code {
        TOO_LARGE, BAD_MAGIC, TRUNCATED, MALFORMED_HEADER, UNSUPPORTED_ARCH, BAD_VOCAB,
        MISSING_TENSOR, UNKNOWN_TENSOR, SHAPE_MISMATCH, UNSUPPORTED_DTYPE, OUT_OF_BOUNDS, BAD_VALUE, TOOLS_HASH_MISMATCH,
    }
}

enum class GeluKind(val wireName: String) { ERF("erf"), TANH("tanh") }

data class JmmArch(
    val layers: Int,
    val heads: Int,
    val embedding: Int,
    val blockSize: Int,
    val vocabSize: Int,
    val gelu: GeluKind = GeluKind.ERF,
    val layerNormEpsilon: Double = 1e-5,
) {
    init {
        fun check(ok: Boolean, what: String) { if (!ok) throw JmmException(JmmException.Code.UNSUPPORTED_ARCH, what) }
        check(layers in 1..MAX_LAYERS, "n_layer must be 1..$MAX_LAYERS")
        check(heads in 1..MAX_HEADS, "n_head must be 1..$MAX_HEADS")
        check(embedding in 1..MAX_EMBEDDING && embedding % heads == 0, "n_embd must be 1..$MAX_EMBEDDING and divisible by n_head")
        check(blockSize in 2..MAX_BLOCK, "block_size must be 2..$MAX_BLOCK")
        check(vocabSize in 5..MAX_VOCAB, "vocab_size must be 5..$MAX_VOCAB")
        check(layerNormEpsilon > 0.0 && layerNormEpsilon < 1e-1, "ln_eps must be in (0, 0.1)")
    }

    val headSize: Int get() = embedding / heads

    /** Every tensor this architecture may contain, with its shape and whether it is required. */
    fun tensorSlots(): Map<String, Pair<IntArray, Boolean>> {
        val d = embedding
        val slots = LinkedHashMap<String, Pair<IntArray, Boolean>>()
        slots["wte.weight"] = intArrayOf(vocabSize, d) to true
        slots["wpe.weight"] = intArrayOf(blockSize, d) to true
        for (i in 0 until layers) {
            val p = "h.$i."
            slots["${p}ln_1.weight"] = intArrayOf(d) to true
            slots["${p}ln_1.bias"] = intArrayOf(d) to false
            slots["${p}attn.c_attn.weight"] = intArrayOf(3 * d, d) to true
            slots["${p}attn.c_attn.bias"] = intArrayOf(3 * d) to false
            slots["${p}attn.c_proj.weight"] = intArrayOf(d, d) to true
            slots["${p}attn.c_proj.bias"] = intArrayOf(d) to false
            slots["${p}ln_2.weight"] = intArrayOf(d) to true
            slots["${p}ln_2.bias"] = intArrayOf(d) to false
            slots["${p}mlp.c_fc.weight"] = intArrayOf(4 * d, d) to true
            slots["${p}mlp.c_fc.bias"] = intArrayOf(4 * d) to false
            slots["${p}mlp.c_proj.weight"] = intArrayOf(d, 4 * d) to true
            slots["${p}mlp.c_proj.bias"] = intArrayOf(d) to false
        }
        slots["ln_f.weight"] = intArrayOf(d) to true
        slots["ln_f.bias"] = intArrayOf(d) to false
        slots["lm_head.weight"] = intArrayOf(vocabSize, d) to false
        return slots
    }

    companion object {
        const val MAX_LAYERS = 48
        const val MAX_HEADS = 64
        const val MAX_EMBEDDING = 2048
        const val MAX_BLOCK = 4096
        const val MAX_VOCAB = 4096
    }
}

/** Character vocabulary: single code points plus the special tokens `<bos>`, `<sep>`, `<eos>`, `<unk>` (and optional `<pad>`). */
class MicroVocab(val entries: List<String>) {
    val bos: Int
    val sep: Int
    val eos: Int
    val unk: Int
    private val byCodePoint = HashMap<Int, Int>()

    init {
        fun bad(why: String): Nothing = throw JmmException(JmmException.Code.BAD_VOCAB, why)
        val seen = HashSet<String>()
        entries.forEachIndexed { index, entry ->
            if (!seen.add(entry)) bad("duplicate vocab entry at $index")
            if (entry in SPECIALS) return@forEachIndexed
            if (entry.isEmpty() || entry.codePointCount(0, entry.length) != 1) bad("vocab entry $index must be one character or a known special token")
            byCodePoint[entry.codePointAt(0)] = index
        }
        bos = entries.indexOf(BOS).takeIf { it >= 0 } ?: bad("vocab lacks $BOS")
        sep = entries.indexOf(SEP).takeIf { it >= 0 } ?: bad("vocab lacks $SEP")
        eos = entries.indexOf(EOS).takeIf { it >= 0 } ?: bad("vocab lacks $EOS")
        unk = entries.indexOf(UNK).takeIf { it >= 0 } ?: bad("vocab lacks $UNK")
    }

    val size: Int get() = entries.size

    /** Encodes code points; characters outside the vocabulary become `<unk>`. */
    fun encode(text: String): IntArray {
        val out = ArrayList<Int>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            out += byCodePoint[cp] ?: unk
            i += Character.charCount(cp)
        }
        return out.toIntArray()
    }

    fun isCharacter(token: Int): Boolean = token in entries.indices && entries[token] !in SPECIALS

    companion object {
        const val BOS = "<bos>"
        const val SEP = "<sep>"
        const val EOS = "<eos>"
        const val UNK = "<unk>"
        const val PAD = "<pad>"
        val SPECIALS = setOf(BOS, SEP, EOS, UNK, PAD)
    }
}

/**
 * Adoption record written by `training/adopt.py` after the owner's blind held-out evaluation passed (spec §7.4).
 * It is evidence, not authority: [MicroModelSettings.adoptionProblem] re-checks it against the app's thresholds.
 */
data class JmmAdoption(
    val adopted: Boolean,
    val date: String,
    val evaluatedSha256: String,
    val heldOutCases: Int,
    val notMineCases: Int,
    val casesPerLanguage: Map<String, Int>,
    val metrics: Map<String, Double>,
    val beatsRules: Boolean,
) {
    fun metric(name: String, missing: Double = 0.0): Double = metrics[name] ?: missing
}

/** A loaded, validated `.jmm` file. Tensors are dequantized to float32. */
class JmmFile(
    val name: String,
    val version: String,
    val toolsHash: String,
    val arch: JmmArch,
    val vocab: MicroVocab,
    val tensors: Map<String, FloatArray>,
    val trainDataVersion: String?,
    val quantized: Boolean,
    val adoption: JmmAdoption? = null,
)

object JmmReader {
    private val MAGIC = byteArrayOf('J'.code.toByte(), 'M'.code.toByte(), 'M'.code.toByte(), '1'.code.toByte())
    const val MAX_HEADER_BYTES = 1 shl 20
    private val NAME = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private val HASH = Regex("[0-9a-f]{64}")

    /**
     * Parses and validates [bytes]. When [expectedToolsHash] is given, a file trained for a different tool list is refused
     * (TOOLS_HASH_MISMATCH) because its tool calls would not match what this app can execute.
     */
    fun read(bytes: ByteArray, expectedToolsHash: String? = null, maxFileBytes: Long = MicroModelSettings().maxFileBytes): JmmFile {
        if (bytes.size > maxFileBytes) fail(JmmException.Code.TOO_LARGE, "file exceeds $maxFileBytes bytes")
        if (bytes.size < 8) fail(JmmException.Code.TRUNCATED, "file too short")
        if (!bytes.copyOfRange(0, 4).contentEquals(MAGIC)) fail(JmmException.Code.BAD_MAGIC, "not a .jmm file")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val headerLength = buffer.getInt(4).toLong() and 0xFFFFFFFFL
        if (headerLength == 0L || headerLength > MAX_HEADER_BYTES) fail(JmmException.Code.MALFORMED_HEADER, "header length $headerLength out of range")
        if (8 + headerLength > bytes.size) fail(JmmException.Code.TRUNCATED, "header extends past end of file")
        val headerText = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 8, headerLength.toInt())).toString()
        } catch (error: java.nio.charset.CharacterCodingException) {
            fail(JmmException.Code.MALFORMED_HEADER, "header is not UTF-8")
        }
        val header = try {
            MiniJson.parse(headerText) as? Map<*, *> ?: fail(JmmException.Code.MALFORMED_HEADER, "header is not an object")
        } catch (error: MiniJson.SyntaxError) {
            fail(JmmException.Code.MALFORMED_HEADER, "header JSON: ${error.message}")
        }
        val dataStart = 8 + headerLength.toInt()
        val dataLength = bytes.size - dataStart

        val name = header.string("name")
        if (!NAME.matches(name)) fail(JmmException.Code.MALFORMED_HEADER, "name must match ${NAME.pattern}")
        val version = header.string("version")
        if (version.isBlank() || version.length > 64) fail(JmmException.Code.MALFORMED_HEADER, "version must be 1..64 characters")
        val toolsHash = header.string("tools_hash")
        if (!HASH.matches(toolsHash)) fail(JmmException.Code.MALFORMED_HEADER, "tools_hash must be 64 lowercase hex characters")
        if (expectedToolsHash != null && toolsHash != expectedToolsHash) {
            fail(JmmException.Code.TOOLS_HASH_MISMATCH, "model was trained for a different tool list")
        }
        val trainDataVersion = header["train_data_version"]?.let { it as? String ?: fail(JmmException.Code.MALFORMED_HEADER, "train_data_version must be a string") }

        val archObject = header["arch"] as? Map<*, *> ?: fail(JmmException.Code.MALFORMED_HEADER, "arch must be an object")
        val type = archObject.string("type")
        if (type != "gpt") fail(JmmException.Code.UNSUPPORTED_ARCH, "arch.type '$type' is not supported")
        val gelu = archObject["gelu"]?.let { value -> GeluKind.entries.firstOrNull { it.wireName == value } ?: fail(JmmException.Code.UNSUPPORTED_ARCH, "arch.gelu must be erf or tanh") } ?: GeluKind.ERF
        val arch = JmmArch(
            layers = archObject.int("n_layer"),
            heads = archObject.int("n_head"),
            embedding = archObject.int("n_embd"),
            blockSize = archObject.int("block_size"),
            vocabSize = archObject.int("vocab_size"),
            gelu = gelu,
            layerNormEpsilon = (archObject["ln_eps"] ?: 1e-5).let { (it as? Number)?.toDouble() ?: fail(JmmException.Code.MALFORMED_HEADER, "arch.ln_eps must be a number") },
        )

        val vocabList = (header["vocab"] as? List<*> ?: fail(JmmException.Code.MALFORMED_HEADER, "vocab must be an array"))
            .map { it as? String ?: fail(JmmException.Code.BAD_VOCAB, "vocab entries must be strings") }
        if (vocabList.size != arch.vocabSize) fail(JmmException.Code.BAD_VOCAB, "vocab has ${vocabList.size} entries, arch.vocab_size is ${arch.vocabSize}")
        val vocab = MicroVocab(vocabList)

        val slots = arch.tensorSlots()
        val tensorList = header["tensors"] as? List<*> ?: fail(JmmException.Code.MALFORMED_HEADER, "tensors must be an array")
        val tensors = LinkedHashMap<String, FloatArray>()
        var anyQuantized = false
        for (entry in tensorList) {
            val tensor = entry as? Map<*, *> ?: fail(JmmException.Code.MALFORMED_HEADER, "tensor entries must be objects")
            val tensorName = tensor.string("name")
            val (expectedShape, _) = slots[tensorName] ?: fail(JmmException.Code.UNKNOWN_TENSOR, "unknown tensor '$tensorName'")
            if (tensors.containsKey(tensorName)) fail(JmmException.Code.MALFORMED_HEADER, "tensor '$tensorName' listed twice")
            val shape = (tensor["shape"] as? List<*> ?: fail(JmmException.Code.MALFORMED_HEADER, "tensor '$tensorName' shape must be an array"))
                .map { (it as? Long)?.toInt() ?: fail(JmmException.Code.MALFORMED_HEADER, "tensor '$tensorName' shape must be integers") }
            if (shape != expectedShape.toList()) {
                fail(JmmException.Code.SHAPE_MISMATCH, "tensor '$tensorName' has shape $shape, expected ${expectedShape.toList()}")
            }
            val count = shape.fold(1L) { acc, n -> acc * n }
            val offset = tensor.long("offset")
            val values = when (val dtype = tensor["dtype"] ?: "f32") {
                "f32" -> {
                    checkRange(tensorName, offset, count * 4, dataLength)
                    val out = FloatArray(count.toInt())
                    val base = dataStart + offset.toInt()
                    for (i in out.indices) out[i] = buffer.getFloat(base + i * 4)
                    out
                }
                "int8" -> {
                    if (shape.size != 2) fail(JmmException.Code.UNSUPPORTED_DTYPE, "int8 tensor '$tensorName' must be rank 2")
                    anyQuantized = true
                    val rows = shape[0]
                    val columns = shape[1]
                    val scaleOffset = tensor.long("scale_offset")
                    checkRange(tensorName, offset, count, dataLength)
                    checkRange(tensorName, scaleOffset, rows * 4L, dataLength)
                    val out = FloatArray(count.toInt())
                    val base = dataStart + offset.toInt()
                    val scaleBase = dataStart + scaleOffset.toInt()
                    for (r in 0 until rows) {
                        val scale = buffer.getFloat(scaleBase + r * 4)
                        if (!scale.isFinite() || scale < 0f) fail(JmmException.Code.BAD_VALUE, "tensor '$tensorName' has an invalid scale")
                        for (c in 0 until columns) out[r * columns + c] = bytes[base + r * columns + c] * scale
                    }
                    out
                }
                else -> fail(JmmException.Code.UNSUPPORTED_DTYPE, "tensor '$tensorName' dtype '$dtype' is not supported")
            }
            if (values.any { !it.isFinite() }) fail(JmmException.Code.BAD_VALUE, "tensor '$tensorName' contains NaN or infinity")
            tensors[tensorName] = values
        }
        slots.filter { (slot, spec) -> spec.second && slot !in tensors }.keys.firstOrNull()?.let {
            fail(JmmException.Code.MISSING_TENSOR, "required tensor '$it' is missing")
        }
        val adoption = header["adoption"]?.let { parseAdoption(it) }
        return JmmFile(name, version, toolsHash, arch, vocab, tensors, trainDataVersion, anyQuantized, adoption)
    }

    private fun parseAdoption(value: Any): JmmAdoption {
        val a = value as? Map<*, *> ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption must be an object")
        fun counts(key: String): Map<String, Int> = (a[key] as? Map<*, *> ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption.$key must be an object"))
            .entries.associate { (k, v) -> (k as String) to ((v as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption.$key values must be counts")) }
        val metrics = (a["metrics"] as? Map<*, *> ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption.metrics must be an object"))
            .entries.filter { it.value != null }
            .associate { (k, v) -> (k as String) to ((v as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption.metrics values must be numbers")) }
        val sha = a.string("evaluated_sha256")
        if (!HASH.matches(sha)) fail(JmmException.Code.MALFORMED_HEADER, "adoption.evaluated_sha256 must be 64 lowercase hex characters")
        return JmmAdoption(
            adopted = a["adopted"] as? Boolean ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption.adopted must be a boolean"),
            date = a.string("date"),
            evaluatedSha256 = sha,
            heldOutCases = a.int("held_out_cases"),
            notMineCases = a.int("not_mine_cases"),
            casesPerLanguage = counts("cases_per_language"),
            metrics = metrics,
            beatsRules = a["beats_rules"] as? Boolean ?: fail(JmmException.Code.MALFORMED_HEADER, "adoption.beats_rules must be a boolean"),
        )
    }

    private fun checkRange(tensor: String, offset: Long, length: Long, dataLength: Int) {
        if (offset < 0 || length < 0 || offset + length > dataLength) fail(JmmException.Code.OUT_OF_BOUNDS, "tensor '$tensor' lies outside the data section")
    }

    private fun Map<*, *>.string(key: String): String =
        this[key] as? String ?: fail(JmmException.Code.MALFORMED_HEADER, "'$key' must be a string")

    private fun Map<*, *>.long(key: String): Long =
        this[key] as? Long ?: fail(JmmException.Code.MALFORMED_HEADER, "'$key' must be an integer")

    private fun Map<*, *>.int(key: String): Int {
        val value = long(key)
        if (value !in 0..Int.MAX_VALUE.toLong()) fail(JmmException.Code.MALFORMED_HEADER, "'$key' out of range")
        return value.toInt()
    }

    private fun fail(code: JmmException.Code, message: String): Nothing = throw JmmException(code, message)
}

/**
 * Writes `.jmm` files. Used by tests (fixtures are generated, never committed as weights) and kept beside the reader
 * so the format has one definition in Kotlin; the Python training export must produce the same bytes.
 */
object JmmWriter {
    fun write(
        name: String,
        version: String,
        toolsHash: String,
        arch: JmmArch,
        vocab: List<String>,
        tensors: Map<String, FloatArray>,
        quantizeMatrices: Boolean = false,
        trainDataVersion: String? = null,
        adoption: JmmAdoption? = null,
    ): ByteArray {
        val slots = arch.tensorSlots()
        val data = java.io.ByteArrayOutputStream()
        val entries = ArrayList<String>()
        for ((tensorName, values) in tensors) {
            val (shape, _) = requireNotNull(slots[tensorName]) { "unknown tensor $tensorName" }
            require(values.size == shape.fold(1) { a, b -> a * b }) { "tensor $tensorName has ${values.size} values" }
            val shapeJson = shape.joinToString(",", "[", "]")
            if (quantizeMatrices && shape.size == 2) {
                val rows = shape[0]
                val columns = shape[1]
                val scales = FloatArray(rows) { r ->
                    var max = 0f
                    for (c in 0 until columns) max = maxOf(max, kotlin.math.abs(values[r * columns + c]))
                    if (max == 0f) 0f else max / 127f
                }
                val offset = data.size()
                for (r in 0 until rows) for (c in 0 until columns) {
                    val q = if (scales[r] == 0f) 0 else Math.round(values[r * columns + c] / scales[r]).coerceIn(-127, 127)
                    data.write(q)
                }
                val scaleOffset = data.size()
                data.write(littleEndian(scales))
                entries += """{"name":${quote(tensorName)},"shape":$shapeJson,"dtype":"int8","offset":$offset,"scale_offset":$scaleOffset}"""
            } else {
                val offset = data.size()
                data.write(littleEndian(values))
                entries += """{"name":${quote(tensorName)},"shape":$shapeJson,"dtype":"f32","offset":$offset}"""
            }
        }
        val header = buildString {
            append("{\"name\":").append(quote(name))
            append(",\"version\":").append(quote(version))
            append(",\"arch\":{\"type\":\"gpt\",\"n_layer\":").append(arch.layers)
            append(",\"n_head\":").append(arch.heads)
            append(",\"n_embd\":").append(arch.embedding)
            append(",\"block_size\":").append(arch.blockSize)
            append(",\"vocab_size\":").append(arch.vocabSize)
            append(",\"gelu\":").append(quote(arch.gelu.wireName))
            append(",\"ln_eps\":").append(arch.layerNormEpsilon)
            append("},\"vocab\":").append(vocab.joinToString(",", "[", "]") { quote(it) })
            append(",\"tools_hash\":").append(quote(toolsHash))
            append(",\"dtype\":").append(quote(if (quantizeMatrices) "int8" else "f32"))
            trainDataVersion?.let { append(",\"train_data_version\":").append(quote(it)) }
            adoption?.let { a ->
                append(",\"adoption\":{\"adopted\":").append(a.adopted)
                append(",\"date\":").append(quote(a.date))
                append(",\"evaluated_sha256\":").append(quote(a.evaluatedSha256))
                append(",\"held_out_cases\":").append(a.heldOutCases)
                append(",\"not_mine_cases\":").append(a.notMineCases)
                append(",\"cases_per_language\":").append(a.casesPerLanguage.entries.joinToString(",", "{", "}") { "${quote(it.key)}:${it.value}" })
                append(",\"metrics\":").append(a.metrics.entries.joinToString(",", "{", "}") { "${quote(it.key)}:${it.value}" })
                append(",\"beats_rules\":").append(a.beatsRules).append('}')
            }
            append(",\"tensors\":").append(entries.joinToString(",", "[", "]"))
            append("}")
        }.toByteArray(Charsets.UTF_8)
        val out = java.io.ByteArrayOutputStream()
        out.write("JMM1".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(header.size).array())
        out.write(header)
        out.write(data.toByteArray())
        return out.toByteArray()
    }

    private fun littleEndian(values: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putFloat(it) }
        return buffer.array()
    }

    private fun quote(value: String): String = buildString {
        append('"')
        for (c in value) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
