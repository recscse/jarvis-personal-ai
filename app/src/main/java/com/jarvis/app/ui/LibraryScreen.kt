package com.jarvis.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.components.ActionButton
import com.jarvis.app.ui.components.Body
import com.jarvis.app.ui.components.GlassCard
import com.jarvis.app.ui.components.Hint
import com.jarvis.app.ui.components.SectionTitle
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.core.documents.SourceLocator

private fun locationOf(locator: SourceLocator, ordinal: Int): String = when {
    locator.pageNumber != null -> "Page ${locator.pageNumber}"
    locator.headingPath.isNotEmpty() -> locator.headingPath.joinToString(" › ")
    else -> "Passage ${ordinal + 1}"
}

@Composable
fun LibraryScreen(state: LibraryUiState, actions: JarvisActions, onBack: () -> Unit) {
    ScreenScaffold("Documents", onBack) {
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body("Give JARVIS read-only access to a document. Text in PDF, TXT and Markdown files is indexed on this phone. Scanned PDFs need OCR, which is not enabled. JARVIS never scans your storage.")
                ActionButton("Select a document", actions.onPickDocument, primary = true)
                Hint(state.selectionMessage)
                state.selectedDocument?.let { document ->
                    Body(document.displayName)
                    Hint("${document.mediaType.name} · ${document.byteSize} bytes")
                    Hint("SHA-256 ${document.contentSha256}")
                }
            }
        }

        SectionTitle("Search")
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicTextField(
                    value = state.query,
                    onValueChange = actions.onLibraryQueryChange,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = JarvisColors.TextHigh),
                    cursorBrush = SolidColor(JarvisColors.Cyan),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { actions.onSearchDocuments() }),
                    decorationBox = { inner ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(JarvisColors.Void.copy(alpha = 0.5f))
                                .border(1.dp, JarvisColors.Stroke, RoundedCornerShape(14.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (state.query.isEmpty()) Text("Search your imported documents", style = MaterialTheme.typography.bodyLarge, color = JarvisColors.TextLow)
                            inner()
                        }
                    }
                )
                ActionButton("Search documents", actions.onSearchDocuments, enabled = state.query.isNotBlank(), primary = true)
                Hint(state.searchMessage)
            }
        }

        state.searchResult?.let { retrieved ->
            ActionButton("Review retrieved evidence", actions.onReviewEvidence, enabled = retrieved.passages.isNotEmpty())
            Hint(state.reviewMessage)
        }

        state.evidenceReview?.let { review ->
            SectionTitle("Evidence review")
            GlassCard(Modifier.fillMaxWidth(), accent = JarvisColors.Mint) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Hint("Exact stored passages, not an AI-generated answer. Status: ${review.status}")
                    review.claims.forEachIndexed { index, claim ->
                        val assessment = review.claimEvidenceReport?.assessments?.getOrNull(index)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Excerpt ${index + 1}", style = MaterialTheme.typography.titleSmall, color = JarvisColors.Mint)
                            Body(claim.text)
                            Text("Verdict: ${assessment?.verdict?.name ?: "NOT ASSESSED"}", style = MaterialTheme.typography.labelMedium, color = JarvisColors.TextMid)
                            claim.evidenceIds.forEach { evidenceId ->
                                val reference = review.evidence[evidenceId]
                                val source = state.searchResult?.passages?.firstOrNull { it.passageId == evidenceId.value }
                                if (reference != null) {
                                    val location = source?.let { locationOf(it.locator, it.ordinal) } ?: reference.locator
                                    Hint("Source: ${source?.sourceDisplayName ?: reference.sourceId.value} · $location")
                                    Hint("Evidence ID ${evidenceId.value}")
                                }
                            }
                            assessment?.reasons?.forEach { Hint(it) }
                        }
                    }
                    review.rejectionReason?.let { Hint(it) }
                }
            }
        }

        state.searchResult?.passages?.forEach { passage ->
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(passage.sourceDisplayName, style = MaterialTheme.typography.titleSmall, color = JarvisColors.Ice)
                    Text(locationOf(passage.locator, passage.ordinal), style = MaterialTheme.typography.labelSmall, color = JarvisColors.Cyan)
                    Body(passage.text)
                    Hint("Matched: ${passage.matchedTerms.joinToString()}")
                    Row { ActionButton("Inspect source", { actions.onInspectPassage(passage.passageId) }) }
                }
            }
        }

        if (state.searchResult != null || state.inspectedEvidence != null) Hint(state.evidenceMessage)

        state.inspectedEvidence?.let { evidence ->
            SectionTitle("Verified passage")
            GlassCard(Modifier.fillMaxWidth(), accent = JarvisColors.Mint) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${evidence.sourceDisplayName} · ${evidence.sourceMediaType}", style = MaterialTheme.typography.titleSmall, color = JarvisColors.Ice)
                    Text(locationOf(evidence.locator, evidence.ordinal), style = MaterialTheme.typography.labelSmall, color = JarvisColors.Cyan)
                    Body(evidence.text)
                    Hint("Evidence ID ${evidence.evidenceId}")
                    Hint("Passage SHA-256 ${evidence.passageTextSha256}")
                    Hint("Source file SHA-256 ${evidence.sourceContentSha256}")
                }
            }
        }

        Hint("Search and evidence lookup run on-device. Passage text is checked against its stored SHA-256. The source-file hash is the fingerprint recorded at import; original file bytes are not retained for re-hashing.", Modifier.padding(top = 4.dp))
    }
}
