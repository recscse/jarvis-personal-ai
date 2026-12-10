package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Persisted passage and source metadata loaded by stable passage ID. */
data class StoredPassageEvidence(
    val passageId: String,
    val sourceId: SourceId,
    val sourceDisplayName: String,
    val sourceMediaType: String,
    val sourceContentSha256: String,
    val locator: SourceLocator,
    val ordinal: Int,
    val text: String,
    val textSha256: String
)

interface DocumentEvidenceRepository {
    suspend fun findEvidence(passageId: String): StoredPassageEvidence?
}

/** Evidence record whose stored passage text has passed an integrity check. */
data class VerifiedPassageEvidence(
    val evidenceId: String,
    val sourceId: SourceId,
    val sourceDisplayName: String,
    val sourceMediaType: String,
    val sourceContentSha256: String,
    val locator: SourceLocator,
    val ordinal: Int,
    val text: String,
    val passageTextSha256: String
)

data class PassageEvidenceLookupResult(
    val verified: List<VerifiedPassageEvidence>,
    val missingIds: List<String>,
    val invalidIds: List<String>
) {
    val complete: Boolean get() = missingIds.isEmpty() && invalidIds.isEmpty()
}

/** Resolves model/caller-supplied evidence IDs only against persisted passages and verifies text hashes. */
class PassageEvidenceLookupService(private val repository: DocumentEvidenceRepository) {
    suspend fun lookup(passageIds: List<String>): PassageEvidenceLookupResult {
        require(passageIds.size <= MAX_EVIDENCE_IDS) { "At most $MAX_EVIDENCE_IDS evidence IDs may be resolved at once" }
        require(passageIds.none { it.isBlank() }) { "Evidence IDs cannot be blank" }

        val verified = mutableListOf<VerifiedPassageEvidence>()
        val missing = mutableListOf<String>()
        val invalid = mutableListOf<String>()

        passageIds.distinct().forEach { passageId ->
            val stored = repository.findEvidence(passageId)
            when {
                stored == null -> missing += passageId
                !isValid(stored, passageId) -> invalid += passageId
                else -> verified += stored.toVerifiedEvidence()
            }
        }
        return PassageEvidenceLookupResult(verified, missing, invalid)
    }

    private fun isValid(evidence: StoredPassageEvidence, expectedId: String): Boolean {
        if (evidence.passageId != expectedId || evidence.sourceId.value.isBlank()) return false
        if (evidence.sourceDisplayName.isBlank() || evidence.sourceMediaType.isBlank() || evidence.text.isBlank()) return false
        if (evidence.ordinal < 0) return false
        if (!evidence.sourceContentSha256.matches(SHA256_PATTERN)) return false
        if (!evidence.textSha256.matches(SHA256_PATTERN)) return false
        return sha256(evidence.text).equals(evidence.textSha256, ignoreCase = true)
    }

    private fun StoredPassageEvidence.toVerifiedEvidence() = VerifiedPassageEvidence(
        evidenceId = passageId,
        sourceId = sourceId,
        sourceDisplayName = sourceDisplayName,
        sourceMediaType = sourceMediaType,
        sourceContentSha256 = sourceContentSha256.lowercase(),
        locator = locator,
        ordinal = ordinal,
        text = text,
        passageTextSha256 = textSha256.lowercase()
    )

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_EVIDENCE_IDS = 50
        private val SHA256_PATTERN = Regex("[a-fA-F0-9]{64}")
    }
}
