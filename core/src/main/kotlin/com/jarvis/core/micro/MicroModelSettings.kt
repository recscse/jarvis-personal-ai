package com.jarvis.core.micro

/**
 * Configuration for owner-trained micro-models (docs/SPECIALIST_MODELS_SPEC.md §6, §10; decision D-005).
 *
 * Models are imported by the owner and are not used to route commands until they pass the held-out evaluation
 * (spec §7.4, phase P6); [useForRouting] stays false until then.
 */
data class MicroModelSettings(
    val knownModels: Set<String> = setOf("phone-info", "phone-control"),
    val maxFileBytes: Long = 32L * 1024 * 1024,
    val maxInputChars: Int = 160,
    val maxOutputChars: Int = 128,
    val minMeanProbability: Double = 0.80,
    val minTokenProbability: Double = 0.30,
    val useForRouting: Boolean = false,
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
}
