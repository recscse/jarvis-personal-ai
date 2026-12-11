package com.jarvis.core.tools

import com.jarvis.core.domain.CapabilityManifest

/** Argument value types a model may emit. Values travel as normalised strings (SPECIALIST_MODELS_SPEC §3.2). */
enum class ArgType { STRING, INT, TIME_OF_DAY, DURATION_SECONDS, ENUM, BOOLEAN, APP_NAME }

/** Which specialist owns a tool. */
enum class ToolDomain { PHONE_CONTROL, PHONE_INFO, KNOWLEDGE, CONVERSATION }

/** Lock-screen sensitivity tier (ARCHITECTURE §6). */
enum class LockTier { HARMLESS, PERSONAL, SECRET, CONSEQUENTIAL }

data class ArgSpec(
    val name: String,
    val type: ArgType,
    val required: Boolean,
    val description: String,
    val enumValues: List<String> = emptyList(),
    val minInt: Int? = null,
    val maxInt: Int? = null,
    val maxLength: Int = 64
) {
    init {
        require(NAME.matches(name)) { "Argument name must match ${NAME.pattern}: $name" }
        require(description.isNotBlank()) { "Argument $name needs a description" }
        require(maxLength in 1..256) { "Argument $name maxLength must be between 1 and 256" }
        if (type == ArgType.ENUM) {
            require(enumValues.isNotEmpty()) { "ENUM argument $name needs enumValues" }
            require(enumValues.toSet().size == enumValues.size) { "ENUM argument $name has duplicate values" }
            require(enumValues.all { NAME.matches(it) }) { "ENUM values of $name must match ${NAME.pattern}" }
        } else {
            require(enumValues.isEmpty()) { "Only ENUM arguments may declare enumValues ($name)" }
        }
        if (type == ArgType.INT || type == ArgType.DURATION_SECONDS) {
            if (minInt != null && maxInt != null) require(minInt <= maxInt) { "Argument $name has minInt > maxInt" }
        } else {
            require(minInt == null && maxInt == null) { "Only INT/DURATION_SECONDS arguments may declare bounds ($name)" }
        }
    }

    internal companion object {
        val NAME = Regex("[a-z][a-z0-9_]{0,31}")
    }
}

/**
 * Model-facing description of a registered capability. Lives in trusted code only; models never create or change it.
 * [manifest] remains the source of truth for risk, side effects and approval in the existing pipeline.
 */
data class ToolSpec(
    val manifest: CapabilityManifest,
    val domain: ToolDomain,
    /** Stable short name models emit, e.g. "get_battery". */
    val modelName: String,
    /** One line shown to models and in the schema export. */
    val modelDescription: String,
    val args: List<ArgSpec>,
    val lockTier: LockTier,
    /** Postcondition the verifier must establish; becomes [com.jarvis.core.domain.ActionProposal.expectedPostcondition]. */
    val postcondition: String,
    val requiredAndroidPermissions: Set<String> = emptySet(),
    /** Outcome key → spoken reply template with {placeholders} filled from verified executor output. */
    val replyTemplates: Map<String, String>
) {
    init {
        require(MODEL_NAME.matches(modelName)) { "modelName must match ${MODEL_NAME.pattern}: $modelName" }
        require(modelDescription.isNotBlank() && modelDescription.length <= 160) { "$modelName: modelDescription must be 1–160 characters" }
        require(postcondition.isNotBlank()) { "$modelName: postcondition is required" }
        require(args.map { it.name }.toSet().size == args.size) { "$modelName: duplicate argument names" }
        require(manifest.allowedArgumentNames == args.map { it.name }.toSet()) {
            "$modelName: manifest allowedArgumentNames must equal the declared args"
        }
        require(manifest.requiredArgumentNames == args.filter { it.required }.map { it.name }.toSet()) {
            "$modelName: manifest requiredArgumentNames must equal the required args"
        }
        require(lockTier != LockTier.CONSEQUENTIAL || manifest.requiresApproval) {
            "$modelName: consequential tools must require approval"
        }
        require(OK in replyTemplates || REQUESTED in replyTemplates) {
            "$modelName: replyTemplates must contain \"$OK\" or \"$REQUESTED\""
        }
        require(replyTemplates.keys.all { TEMPLATE_KEY.matches(it) } && replyTemplates.values.all { it.isNotBlank() }) {
            "$modelName: reply template keys must match ${TEMPLATE_KEY.pattern} and templates must not be blank"
        }
    }

    fun arg(name: String): ArgSpec? = args.firstOrNull { it.name == name }

    companion object {
        val MODEL_NAME = Regex("[a-z][a-z_]{2,31}")
        private val TEMPLATE_KEY = Regex("[a-z][a-z0-9_]{0,31}")
        /** Template used when the postcondition was VERIFIED. */
        const val OK = "ok"
        /** Template used when Android accepted the request but the outcome could not be independently confirmed. */
        const val REQUESTED = "requested"
        /** Template used for PERSONAL-tier tools while the phone is locked. */
        const val LOCKED = "locked"
    }
}
