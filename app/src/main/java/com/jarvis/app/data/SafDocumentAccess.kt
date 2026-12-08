package com.jarvis.app.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.jarvis.core.documents.SupportedDocumentType
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Metadata and read-only bytes for a URI explicitly returned by Android's document picker. */
data class SelectedDocument(
    val uri: Uri,
    val displayName: String,
    val mediaType: SupportedDocumentType,
    val byteSize: Long,
    val contentSha256: String
)

class SafDocumentAccess(private val contentResolver: ContentResolver) {
    companion object {
        const val MAX_DOCUMENT_BYTES: Long = 25L * 1024L * 1024L
    }

    fun persistReadPermission(uri: Uri) {
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun inspectAndRead(uri: Uri): Pair<SelectedDocument, ByteArray> {
        val displayName = queryDisplayName(uri) ?: "selected-document"
        val mediaType = resolveMediaType(uri, displayName)
            ?: throw UnsupportedOperationException("Only PDF, TXT and Markdown documents are supported")
        val declaredSize = querySize(uri)
        if (declaredSize != null && declaredSize > MAX_DOCUMENT_BYTES) {
            throw IllegalArgumentException("Document exceeds the 25 MiB import limit")
        }

        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_DOCUMENT_BYTES) { "Document exceeds the 25 MiB import limit" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw IllegalStateException("Android could not open the selected document")

        val document = SelectedDocument(
            uri = uri,
            displayName = displayName,
            mediaType = mediaType,
            byteSize = bytes.size.toLong(),
            contentSha256 = sha256(bytes)
        )
        return document to bytes
    }

    private fun resolveMediaType(uri: Uri, displayName: String): SupportedDocumentType? {
        val declared = SupportedDocumentType.fromMediaType(contentResolver.getType(uri).orEmpty())
        val extension = displayName.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "pdf" -> SupportedDocumentType.PDF
            "md", "markdown" -> SupportedDocumentType.MARKDOWN
            "txt" -> SupportedDocumentType.TEXT
            else -> declared
        }
    }

    private fun queryDisplayName(uri: Uri): String? = contentResolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
    )?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
    }

    private fun querySize(uri: Uri): Long? = contentResolver.query(
        uri, arrayOf(OpenableColumns.SIZE), null, null, null
    )?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))) {
            cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))
        } else null
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
