package com.jarvis.app

import android.net.Uri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jarvis.app.data.DocumentImportOutcome
import com.jarvis.app.data.DocumentImportUseCase
import com.jarvis.app.data.PdfDocumentExtractor
import com.jarvis.app.data.JarvisDatabase
import com.jarvis.app.data.RoomDocumentRepository
import com.jarvis.app.data.SelectedDocument

class MainActivity : ComponentActivity() {
    private lateinit var documentImport: DocumentImportUseCase
    private var selectedDocument by mutableStateOf<SelectedDocument?>(null)
    private var selectionMessage by mutableStateOf("No document selected")

    private val documentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) {
            selectionMessage = "Document selection cancelled"
            return@registerForActivityResult
        }
        selectionMessage = "Reading selected document…"
        lifecycleScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) { documentImport.import(uri) }
                when (outcome) {
                    is DocumentImportOutcome.Indexed -> {
                        selectedDocument = outcome.selected
                        selectionMessage = when (val result = outcome.result) {
                            is com.jarvis.core.documents.DocumentIngestionResult.Imported ->
                                "Indexed ${result.passageCount} passages locally."
                            is com.jarvis.core.documents.DocumentIngestionResult.AlreadyIndexed ->
                                "This document's content is already indexed locally."
                            is com.jarvis.core.documents.DocumentIngestionResult.SourceChanged ->
                                "This selected file changed since it was indexed. A re-index is required."
                        }
                    }
                }
            } catch (error: Exception) {
                selectedDocument = null
                selectionMessage = error.message ?: "Could not access the selected document"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = JarvisDatabase.getInstance(this)
        documentImport = DocumentImportUseCase(
            contentResolver = contentResolver,
            documentRepository = RoomDocumentRepository(database.documentDao()),
            pdfExtractor = PdfDocumentExtractor(applicationContext)
        )
        setContent { JarvisHome() }
    }

    @Composable
    private fun JarvisHome() {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text("JARVIS", style = MaterialTheme.typography.headlineLarge)
                Text("Your local-first personal AI")
                Text("Select a document to grant JARVIS read-only access. Text in PDF, TXT and Markdown files is indexed locally. Scanned PDFs need OCR, which is not enabled. JARVIS does not scan your storage.")
                Button(onClick = {
                    documentPicker.launch(arrayOf("application/pdf", "text/plain", "text/markdown", "text/x-markdown"))
                }) {
                    Text("Select a document")
                }
                Text(selectionMessage)
                selectedDocument?.let { document ->
                    Text("Selected: ${document.displayName}")
                    Text("Type: ${document.mediaType.name} · Size: ${document.byteSize} bytes")
                    Text("SHA-256: ${document.contentSha256}", style = MaterialTheme.typography.bodySmall)
                }
                Text("Question answering will be enabled after local retrieval and evidence-backed answer generation are complete.")
            }
        }
    }
}
