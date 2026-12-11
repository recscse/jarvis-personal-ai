package com.jarvis.core.micro

/**
 * Configuration for owner-trained micro-models (docs/SPECIALIST_MODELS_SPEC.md §6, §7.4, §10; decision D-005).
 *
 * A model routes commands only when it is adopted — its `.jmm` header carries an adoption record from
 * `training/adopt.py` that meets [adoption] on a large enough blind held-out set — and the owner has switched it on.
 */
data class MicroModelSettings(
    val knownModels: Set<String> = setOf("phone-info", "phone-control"),
    val maxFileBytes: Long = 32L * 1024 * 1024,
    val maxInputChars: Int = 160,
    val maxOutputChars: Int = 128,
    val minMeanProbability: Double = 0.80,
    val minTokenProbability: Double = 0.30,
    val adoption: AdoptionThresholds = AdoptionThresholds(),
    /** Mask each generated character to ones that can continue a valid tool call (spec §6.2, phase P7). */
    val constrainedDecoding: Boolean = true,
    /** Fixed, non-personal text used to time a test generation after import. Never user input. */
    val probeText: String = "battery kitni hai",
) {
    init {
        require(knownModels.isNotEmpty() && knownModels.all { it.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")) }) {
            "knownModels must be non-empty lowercase names"
        }
        require(maxFileBytes in 1024L..(256L * 1024 * 1024)) { "maxFileBytes must be 1 KiB..256 MiB" }
        require(maxInputChars in 1..1024) { "maxInputChars must be 1..1024" }
        require(maxOutputChars in 1..1024) { "maxOutputChars must be 1..1024" }
        require(minMeanProbability in 0.0..1.0 && minTokenProbability in 0.0..1.0) { "probability thresholds must be 0..1" }
        require(probeText.isNotBlank() && probeText.length <= maxInputChars) { "probeText must be non-blank and within maxInputChars" }
    }

    /** Why [file] may not route commands, or null when it may (spec §7.4 re-checked on the device). */
    fun adoptionProblem(file: JmmFile): String? {
        val record = file.adoption ?: return "not adopted: evaluate it on your held-out set and run training/adopt.py"
        val a = adoption
        return when {
            !record.adopted -> "the adoption record says it did not pass"
            record.heldOutCases < a.minHeldOutCases -> "held-out set too small (${record.heldOutCases} < ${a.minHeldOutCases} cases)"
            record.notMineCases < a.minNotMineCases -> "too few not-mine cases (${record.notMineCases} < ${a.minNotMineCases})"
            a.requiredLanguages.any { (record.casesPerLanguage[it] ?: 0) < a.minCasesPerLanguage } ->
                "every language needs at least ${a.minCasesPerLanguage} held-out cases (${a.requiredLanguages.joinToString()})"
            record.metric("exact_match") < a.minExactMatch -> "exact match below ${a.minExactMatch}"
            record.metric("malformed_rate", 1.0) > a.maxMalformedRate -> "malformed rate above ${a.maxMalformedRate}"
            record.metric("not_mine_accuracy") < a.minNotMineAccuracy -> "not-mine accuracy below ${a.minNotMineAccuracy}"
            record.metric("wrong_execution_rate", 1.0) > a.maxWrongExecutionRate -> "wrong-execution rate above ${a.maxWrongExecutionRate}"
            record.metrics.containsKey("clarify_accuracy") && record.metric("clarify_accuracy") < a.minClarifyAccuracy ->
                "clarify accuracy below ${a.minClarifyAccuracy}"
            !record.beatsRules -> "it does not beat the rule router"
            else -> null
        }
    }
}

/** Adoption thresholds of spec §7.2 / §7.4. */
data class AdoptionThresholds(
    val minHeldOutCases: Int = 300,
    val minNotMineCases: Int = 100,
    val minCasesPerLanguage: Int = 30,
    val requiredLanguages: Set<String> = setOf("en", "hi", "hinglish"),
    val minExactMatch: Double = 0.95,
    val maxMalformedRate: Double = 0.005,
    val minNotMineAccuracy: Double = 0.97,
    val maxWrongExecutionRate: Double = 0.005,
    val minClarifyAccuracy: Double = 0.90,
) {
    init {
        require(minHeldOutCases >= 1 && minNotMineCases >= 0 && minCasesPerLanguage >= 0) { "case minimums must be non-negative" }
        require(listOf(minExactMatch, maxMalformedRate, minNotMineAccuracy, maxWrongExecutionRate, minClarifyAccuracy).all { it in 0.0..1.0 }) {
            "rates must be 0..1"
        }
    }
}
