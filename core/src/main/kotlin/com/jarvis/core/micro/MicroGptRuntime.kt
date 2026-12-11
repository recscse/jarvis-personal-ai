package com.jarvis.core.micro

import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin forward pass for `.jmm` micro-models (docs/SPECIALIST_MODELS_SPEC.md §6.1, §6.4): a nanoGPT-style
 * decoder (pre-LayerNorm, causal multi-head attention with a KV cache, GELU MLP, learned positions).
 *
 * The output is an untrusted proposal: callers must pass the generated text through `ToolCallParser` and the control
 * layer like any other model output. A runtime instance is not thread-safe; use one generation at a time.
 */
class MicroGptRuntime(private val model: JmmFile) {
    private val arch = model.arch
    private val d = arch.embedding
    private val heads = arch.heads
    private val headSize = arch.headSize
    private val vocabSize = arch.vocabSize
    private val eps = arch.layerNormEpsilon.toFloat()

    private val wte = model.tensors.getValue("wte.weight")
    private val wpe = model.tensors.getValue("wpe.weight")
    private val lmHead = model.tensors["lm_head.weight"] ?: wte
    private val lnF = model.tensors.getValue("ln_f.weight") to bias("ln_f.bias", d)
    private val layers = List(arch.layers) { i ->
        val p = "h.$i."
        Layer(
            ln1Weight = model.tensors.getValue("${p}ln_1.weight"), ln1Bias = bias("${p}ln_1.bias", d),
            attnWeight = model.tensors.getValue("${p}attn.c_attn.weight"), attnBias = bias("${p}attn.c_attn.bias", 3 * d),
            projWeight = model.tensors.getValue("${p}attn.c_proj.weight"), projBias = bias("${p}attn.c_proj.bias", d),
            ln2Weight = model.tensors.getValue("${p}ln_2.weight"), ln2Bias = bias("${p}ln_2.bias", d),
            fcWeight = model.tensors.getValue("${p}mlp.c_fc.weight"), fcBias = bias("${p}mlp.c_fc.bias", 4 * d),
            fcProjWeight = model.tensors.getValue("${p}mlp.c_proj.weight"), fcProjBias = bias("${p}mlp.c_proj.bias", d),
        )
    }

    val vocab: MicroVocab get() = model.vocab
    val blockSize: Int get() = arch.blockSize

    private fun bias(name: String, size: Int) = model.tensors[name] ?: FloatArray(size)

    private class Layer(
        val ln1Weight: FloatArray, val ln1Bias: FloatArray,
        val attnWeight: FloatArray, val attnBias: FloatArray,
        val projWeight: FloatArray, val projBias: FloatArray,
        val ln2Weight: FloatArray, val ln2Bias: FloatArray,
        val fcWeight: FloatArray, val fcBias: FloatArray,
        val fcProjWeight: FloatArray, val fcProjBias: FloatArray,
    )

    /** Incremental decoding state: one key/value cache per layer, filled one position at a time. */
    inner class Session {
        private val keys = Array(arch.layers) { FloatArray(arch.blockSize * d) }
        private val values = Array(arch.layers) { FloatArray(arch.blockSize * d) }
        var length = 0
            private set

        // Scratch buffers reused for every token.
        private val x = FloatArray(d)
        private val normed = FloatArray(d)
        private val qkv = FloatArray(3 * d)
        private val attended = FloatArray(d)
        private val projected = FloatArray(d)
        private val hidden = FloatArray(4 * d)
        private val scores = FloatArray(arch.blockSize)

        /** Feeds [token] at the next position and returns the logits for the following token. */
        fun step(token: Int): FloatArray {
            require(token in 0 until vocabSize) { "token $token outside vocabulary" }
            check(length < arch.blockSize) { "context is full" }
            val position = length
            for (i in 0 until d) x[i] = wte[token * d + i] + wpe[position * d + i]
            val scale = 1f / sqrt(headSize.toFloat())
            for ((l, layer) in layers.withIndex()) {
                layerNorm(x, layer.ln1Weight, layer.ln1Bias, normed)
                linear(layer.attnWeight, layer.attnBias, normed, d, 3 * d, qkv)
                val k = keys[l]
                val v = values[l]
                System.arraycopy(qkv, d, k, position * d, d)
                System.arraycopy(qkv, 2 * d, v, position * d, d)
                for (h in 0 until heads) {
                    val offset = h * headSize
                    var max = Float.NEGATIVE_INFINITY
                    for (t in 0..position) {
                        var dot = 0f
                        val kBase = t * d + offset
                        for (j in 0 until headSize) dot += qkv[offset + j] * k[kBase + j]
                        val s = dot * scale
                        scores[t] = s
                        if (s > max) max = s
                    }
                    var sum = 0f
                    for (t in 0..position) { val e = exp(scores[t] - max); scores[t] = e; sum += e }
                    for (j in 0 until headSize) attended[offset + j] = 0f
                    for (t in 0..position) {
                        val w = scores[t] / sum
                        val vBase = t * d + offset
                        for (j in 0 until headSize) attended[offset + j] += w * v[vBase + j]
                    }
                }
                linear(layer.projWeight, layer.projBias, attended, d, d, projected)
                for (i in 0 until d) x[i] += projected[i]
                layerNorm(x, layer.ln2Weight, layer.ln2Bias, normed)
                linear(layer.fcWeight, layer.fcBias, normed, d, 4 * d, hidden)
                for (i in hidden.indices) hidden[i] = gelu(hidden[i])
                linear(layer.fcProjWeight, layer.fcProjBias, hidden, 4 * d, d, projected)
                for (i in 0 until d) x[i] += projected[i]
            }
            layerNorm(x, lnF.first, lnF.second, normed)
            val logits = FloatArray(vocabSize)
            linear(lmHead, null, normed, d, vocabSize, logits)
            length++
            return logits
        }
    }

    fun newSession(): Session = Session()

    /** Code point of each character token, or -1 for special tokens. */
    private val tokenCodePoints = IntArray(vocabSize) { if (model.vocab.isCharacter(it)) model.vocab.entries[it].codePointAt(0) else -1 }

    /**
     * Greedy generation for `<bos>{input}<sep>` until `<eos>` (spec §6.1). [input] should already be normalised by the
     * router. [isCancelled] is checked between tokens.
     *
     * With a [grammar] (constrained decoding, spec §6.2) each step picks the most likely token the grammar allows, so the
     * output is always a complete, schema-valid tool call or the generation stops. Confidence still uses the probability
     * of the chosen token under the model's full distribution: if the model wanted something the grammar forbids, the
     * chosen token's probability is low and the turn falls back to the conversation model.
     */
    fun generate(
        input: String,
        settings: MicroModelSettings = MicroModelSettings(),
        grammar: ToolCallGrammar? = null,
        isCancelled: () -> Boolean = { false },
    ): MicroGeneration {
        val encoded = vocab.encode(input)
        if (encoded.isEmpty() || encoded.size > settings.maxInputChars) return MicroGeneration("", MicroGeneration.Status.INPUT_REJECTED, 0.0, 0.0, 0)
        if (encoded.size + 2 >= arch.blockSize) return MicroGeneration("", MicroGeneration.Status.CONTEXT_FULL, 0.0, 0.0, 0)
        val session = newSession()
        var logits = session.step(vocab.bos)
        for (token in encoded) logits = session.step(token)
        logits = session.step(vocab.sep)

        var cursor = grammar?.start()
        val output = StringBuilder()
        var probabilitySum = 0.0
        var minProbability = 1.0
        var generated = 0
        while (true) {
            if (isCancelled()) return MicroGeneration(output.toString(), MicroGeneration.Status.CANCELLED, mean(probabilitySum, generated), minProbability, generated)
            val (token, probability) = if (cursor == null) argmaxWithProbability(logits)
            else constrainedChoice(logits, cursor)
                ?: return MicroGeneration(output.toString(), MicroGeneration.Status.INVALID_TOKEN, mean(probabilitySum, generated), minProbability, generated)
            generated++
            probabilitySum += probability
            if (probability < minProbability) minProbability = probability
            if (token == vocab.eos) return MicroGeneration(output.toString(), MicroGeneration.Status.COMPLETE, mean(probabilitySum, generated), minProbability, generated)
            if (!vocab.isCharacter(token)) return MicroGeneration(output.toString(), MicroGeneration.Status.INVALID_TOKEN, mean(probabilitySum, generated), minProbability, generated)
            output.append(vocab.entries[token])
            cursor = cursor?.advance(tokenCodePoints[token])
            if (output.codePointCount(0, output.length) >= settings.maxOutputChars) {
                return MicroGeneration(output.toString(), MicroGeneration.Status.MAX_LENGTH, mean(probabilitySum, generated), minProbability, generated)
            }
            if (session.length >= arch.blockSize) return MicroGeneration(output.toString(), MicroGeneration.Status.CONTEXT_FULL, mean(probabilitySum, generated), minProbability, generated)
            logits = session.step(token)
        }
    }

    private fun mean(sum: Double, count: Int) = if (count == 0) 0.0 else sum / count

    /** Most likely token the grammar allows, with its probability under the full softmax; null if nothing is allowed. */
    private fun constrainedChoice(logits: FloatArray, cursor: ToolCallGrammar.Cursor): Pair<Int, Double>? {
        var best = -1
        for (i in logits.indices) {
            val allowed = if (i == vocab.eos) cursor.canFinish else tokenCodePoints[i] >= 0 && cursor.allows(tokenCodePoints[i])
            if (allowed && (best < 0 || logits[i] > logits[best])) best = i
        }
        if (best < 0) return null
        var max = logits[0]
        for (value in logits) if (value > max) max = value
        var sum = 0.0
        for (value in logits) sum += exp((value - max).toDouble())
        return best to exp((logits[best] - max).toDouble()) / sum
    }

    private fun argmaxWithProbability(logits: FloatArray): Pair<Int, Double> {
        var best = 0
        for (i in 1 until logits.size) if (logits[i] > logits[best]) best = i
        val max = logits[best].toDouble()
        var sum = 0.0
        for (value in logits) sum += exp(value - max)
        return best to 1.0 / sum
    }

    private fun layerNorm(input: FloatArray, weight: FloatArray, bias: FloatArray, out: FloatArray) {
        var mean = 0f
        for (value in input) mean += value
        mean /= input.size
        var variance = 0f
        for (value in input) { val c = value - mean; variance += c * c }
        variance /= input.size
        val inv = 1f / sqrt(variance + eps)
        for (i in input.indices) out[i] = (input[i] - mean) * inv * weight[i] + bias[i]
    }

    /** `out = W · input + bias` with `W` in PyTorch `[out, in]` layout. */
    private fun linear(weight: FloatArray, bias: FloatArray?, input: FloatArray, inSize: Int, outSize: Int, out: FloatArray) {
        for (o in 0 until outSize) {
            var acc = bias?.get(o) ?: 0f
            val base = o * inSize
            for (i in 0 until inSize) acc += weight[base + i] * input[i]
            out[o] = acc
        }
    }

    private fun gelu(value: Float): Float = when (arch.gelu) {
        GeluKind.ERF -> (0.5 * value * (1.0 + erf(value / SQRT2))).toFloat()
        GeluKind.TANH -> (0.5 * value * (1.0 + tanh(SQRT_2_OVER_PI * (value + 0.044715 * value * value * value)))).toFloat()
    }

    companion object {
        private const val SQRT2 = 1.4142135623730951
        private const val SQRT_2_OVER_PI = 0.7978845608028654

        /** erf with absolute error below 1.2e-7 (Numerical Recipes `erfc` Chebyshev fit). */
        internal fun erf(x: Double): Double {
            val z = kotlin.math.abs(x)
            val t = 1.0 / (1.0 + 0.5 * z)
            val erfc = t * exp(
                -z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806 +
                    t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277))))))))
            )
            return if (x >= 0) 1.0 - erfc else erfc - 1.0
        }
    }
}

/** Result of one greedy generation. [meanProbability] and [minProbability] are the confidence signals of spec §6.1. */
data class MicroGeneration(
    val text: String,
    val status: Status,
    val meanProbability: Double,
    val minProbability: Double,
    val tokens: Int,
) {
    enum class Status { COMPLETE, MAX_LENGTH, CONTEXT_FULL, INVALID_TOKEN, INPUT_REJECTED, CANCELLED }

    fun isConfident(settings: MicroModelSettings): Boolean =
        status == Status.COMPLETE && meanProbability >= settings.minMeanProbability && minProbability >= settings.minTokenProbability
}
