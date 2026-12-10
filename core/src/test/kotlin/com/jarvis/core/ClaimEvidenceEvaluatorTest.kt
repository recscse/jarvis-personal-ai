package com.jarvis.core

import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceId
import com.jarvis.core.orchestration.EvidenceVerdict
import com.jarvis.core.orchestration.RuleBasedClaimEvidenceEvaluator
import com.jarvis.core.orchestration.HybridClaimEvidenceEvaluator
import com.jarvis.core.orchestration.SemanticEvidenceJudgement
import com.jarvis.core.orchestration.SemanticEvidenceRelation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClaimEvidenceEvaluatorTest {
    private val evaluator = RuleBasedClaimEvidenceEvaluator()

    @Test
    fun `evaluates versioned curated challenge corpus`() {
        val rows = javaClass.classLoader.getResourceAsStream("evaluation/evidence-intelligence-v2.tsv")!!
            .bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }

        val confusion = EvidenceVerdict.entries.associateWith { mutableMapOf<EvidenceVerdict, Int>() }
        rows.forEach { row ->
            val fields = row.split('\t')
            require(fields.size == 4) { "Invalid fixture row: $row" }
            val (id, claimText, evidenceField, expectedText) = fields
            val expected = EvidenceVerdict.valueOf(expectedText)
            val evidence = evidenceField.split("||").mapIndexed { index, text ->
                EvidenceId("$id-$index") to text
            }.toMap()
            val claim = Claim(claimText, evidence.keys)
            val actual = evaluator.evaluate(listOf(claim), evidence).assessments.single().verdict
            confusion.getValue(expected)[actual] = confusion.getValue(expected).getOrDefault(actual, 0) + 1
            assertEquals(expected, actual, "Fixture $id")
        }
        assertEquals(rows.size, confusion.values.sumOf { row -> row.values.sum() })
    }

    @Test
    fun `mixed support and contradiction is ambiguous and identifies both sources`() {
        val positive = EvidenceId("positive")
        val negative = EvidenceId("negative")
        val report = evaluator.evaluate(
            listOf(Claim("The service supports offline operation", setOf(positive, negative))),
            mapOf(
                positive to "The service supports offline operation.",
                negative to "The service does not support offline operation."
            )
        )
        val assessment = report.assessments.single()
        assertEquals(EvidenceVerdict.AMBIGUOUS, assessment.verdict)
        assertEquals(setOf(positive), assessment.supportingEvidenceIds)
        assertEquals(setOf(negative), assessment.contradictingEvidenceIds)
        assertFalse(report.allSupported)
    }

    @Test
    fun `unknown citation cannot produce supported verdict`() {
        val report = evaluator.evaluate(
            listOf(Claim("The app stores documents locally", setOf(EvidenceId("missing")))),
            emptyMap()
        )
        assertEquals(EvidenceVerdict.INSUFFICIENT, report.assessments.single().verdict)
        assertFalse(report.allSupported)
    }

    @Test
    fun `all claims must be supported for report to pass`() {
        val supportedId = EvidenceId("supported")
        val unsupportedId = EvidenceId("unsupported")
        val report = evaluator.evaluate(
            listOf(
                Claim("The app stores documents locally", setOf(supportedId)),
                Claim("The app encrypts all documents", setOf(unsupportedId))
            ),
            mapOf(
                supportedId to "The app stores documents locally.",
                unsupportedId to "The app stores documents locally."
            )
        )
        assertTrue(report.assessments.first().verdict == EvidenceVerdict.SUPPORTED)
        assertTrue(report.assessments.last().verdict == EvidenceVerdict.INSUFFICIENT)
        assertFalse(report.allSupported)
    }
    @Test
    fun `detects a contradictory retrieved passage even when the model omits it from citations`() {
        val citedPositive = EvidenceId("cited-positive")
        val omittedNegative = EvidenceId("omitted-negative")
        val assessment = evaluator.evaluate(
            listOf(Claim("The service supports offline operation", setOf(citedPositive))),
            mapOf(
                citedPositive to "The service supports offline operation.",
                omittedNegative to "The service does not support offline operation."
            )
        ).assessments.single()

        assertEquals(EvidenceVerdict.AMBIGUOUS, assessment.verdict)
        assertEquals(setOf(citedPositive), assessment.supportingEvidenceIds)
        assertEquals(setOf(omittedNegative), assessment.contradictingEvidenceIds)
    }

    @Test
    fun `does not accept support found only in an uncited passage`() {
        val citedIrrelevant = EvidenceId("cited-irrelevant")
        val uncitedSupport = EvidenceId("uncited-support")
        val assessment = evaluator.evaluate(
            listOf(Claim("The service supports offline operation", setOf(citedIrrelevant))),
            mapOf(
                citedIrrelevant to "The application stores selected documents locally.",
                uncitedSupport to "The service supports offline operation."
            )
        ).assessments.single()

        assertEquals(EvidenceVerdict.INSUFFICIENT, assessment.verdict)
        assertEquals(setOf(uncitedSupport), assessment.uncitedSupportingEvidenceIds)
    }

    @Test
    fun `semantic judge may resolve a paraphrase only when cited and above threshold`() {
        val cited = EvidenceId("cited")
        val judge = com.jarvis.core.orchestration.SemanticEvidenceJudge { claim, passage ->
            if (claim == "The app keeps documents on the phone." && passage == "Selected files remain stored on the handset.") {
                SemanticEvidenceJudgement(SemanticEvidenceRelation.SUPPORTS, 0.96)
            } else SemanticEvidenceJudgement(SemanticEvidenceRelation.NEUTRAL, 0.99)
        }
        val hybrid = HybridClaimEvidenceEvaluator(judge, minimumAcceptedScore = 0.90)
        val report = hybrid.evaluate(
            listOf(Claim("The app keeps documents on the phone.", setOf(cited))),
            mapOf(cited to "Selected files remain stored on the handset.")
        )
        assertEquals(EvidenceVerdict.SUPPORTED, report.assessments.single().verdict)
        assertEquals(setOf(cited), report.assessments.single().supportingEvidenceIds)
    }

    @Test
    fun `semantic support in an uncited passage cannot validate a claim`() {
        val cited = EvidenceId("cited")
        val uncited = EvidenceId("uncited")
        val judge = com.jarvis.core.orchestration.SemanticEvidenceJudge { _, passage ->
            if (passage.contains("handset")) SemanticEvidenceJudgement(SemanticEvidenceRelation.SUPPORTS, 0.99)
            else SemanticEvidenceJudgement(SemanticEvidenceRelation.NEUTRAL, 0.99)
        }
        val report = HybridClaimEvidenceEvaluator(judge, 0.90).evaluate(
            listOf(Claim("The app keeps documents on the phone.", setOf(cited))),
            mapOf(cited to "The application is available for Android.", uncited to "Selected files remain stored on the handset.")
        )
        assertEquals(EvidenceVerdict.INSUFFICIENT, report.assessments.single().verdict)
        assertEquals(setOf(uncited), report.assessments.single().uncitedSupportingEvidenceIds)
    }

    @Test
    fun `semantic conflict with cited support is ambiguous`() {
        val positive = EvidenceId("positive")
        val negative = EvidenceId("negative")
        val judge = com.jarvis.core.orchestration.SemanticEvidenceJudge { _, passage ->
            when {
                passage.contains("supports offline") -> SemanticEvidenceJudgement(SemanticEvidenceRelation.SUPPORTS, 0.98)
                passage.contains("requires a network") -> SemanticEvidenceJudgement(SemanticEvidenceRelation.CONTRADICTS, 0.97)
                else -> SemanticEvidenceJudgement(SemanticEvidenceRelation.NEUTRAL, 0.99)
            }
        }
        val report = HybridClaimEvidenceEvaluator(judge, 0.90).evaluate(
            listOf(Claim("The service supports offline operation.", setOf(positive))),
            mapOf(positive to "The service supports offline operation.", negative to "The service requires a network connection to operate.")
        )
        assertEquals(EvidenceVerdict.AMBIGUOUS, report.assessments.single().verdict)
        assertEquals(setOf(negative), report.assessments.single().contradictingEvidenceIds)
    }

    @Test
    fun `low semantic score is ignored and deterministic contradiction cannot be overturned`() {
        val id = EvidenceId("evidence")
        val lowScore = com.jarvis.core.orchestration.SemanticEvidenceJudge { _, _ ->
            SemanticEvidenceJudgement(SemanticEvidenceRelation.SUPPORTS, 0.49)
        }
        val lowReport = HybridClaimEvidenceEvaluator(lowScore, 0.90).evaluate(
            listOf(Claim("A completely unrelated claim about astronomy.", setOf(id))),
            mapOf(id to "The selected document is stored locally.")
        )
        assertEquals(EvidenceVerdict.INSUFFICIENT, lowReport.assessments.single().verdict)

        val positiveClaim = Claim("The service supports offline operation.", setOf(id))
        val positiveJudge = com.jarvis.core.orchestration.SemanticEvidenceJudge { _, _ ->
            SemanticEvidenceJudgement(SemanticEvidenceRelation.SUPPORTS, 1.0)
        }
        val contradiction = HybridClaimEvidenceEvaluator(positiveJudge, 0.90).evaluate(
            listOf(positiveClaim), mapOf(id to "The service does not support offline operation.")
        )
        assertEquals(EvidenceVerdict.CONTRADICTED, contradiction.assessments.single().verdict)
    }

}
