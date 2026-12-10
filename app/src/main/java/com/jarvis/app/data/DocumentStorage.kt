package com.jarvis.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.jarvis.core.documents.DocumentRepository
import com.jarvis.core.documents.DocumentEvidenceRepository
import com.jarvis.core.documents.StoredPassageEvidence
import com.jarvis.core.documents.PassageSearchCandidate
import com.jarvis.core.documents.PassageSearchRepository
import com.jarvis.core.documents.DocumentSource
import com.jarvis.core.documents.IndexedDocument
import com.jarvis.core.documents.PassageChunk
import com.jarvis.core.documents.SourceLocator
import com.jarvis.core.documents.SupportedDocumentType
import com.jarvis.core.domain.SourceId
import org.json.JSONArray

@Entity(
    tableName = "document_sources",
    indices = [Index(value = ["contentSha256"], unique = true)]
)
data class DocumentSourceEntity(
    @PrimaryKey val sourceId: String,
    val displayName: String,
    val mediaType: String,
    val byteSize: Long,
    val contentSha256: String,
    val importedAtEpochMillis: Long
)

@Entity(
    tableName = "document_passages",
    foreignKeys = [ForeignKey(
        entity = DocumentSourceEntity::class,
        parentColumns = ["sourceId"],
        childColumns = ["sourceId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("sourceId"), Index(value = ["sourceId", "ordinal"], unique = true)]
)
data class DocumentPassageEntity(
    @PrimaryKey val passageId: String,
    val sourceId: String,
    val pageNumber: Int?,
    val headingPathJson: String,
    val blockIndex: Int,
    val ordinal: Int,
    val text: String,
    val startOffset: Int,
    val endOffsetExclusive: Int,
    val textSha256: String
)

/** Local SQLite FTS4 index. It contains only passage IDs and extracted text. */
@Fts4(notIndexed = ["passageId"])
@Entity(tableName = "document_passages_fts")
data class DocumentPassageFtsEntity(
    val passageId: String,
    val text: String
)

data class DocumentPassageSearchRow(
    val passageId: String,
    val sourceId: String,
    val displayName: String,
    val pageNumber: Int?,
    val headingPathJson: String,
    val blockIndex: Int,
    val ordinal: Int,
    val text: String
)

data class DocumentPassageEvidenceRow(
    val passageId: String,
    val sourceId: String,
    val displayName: String,
    val mediaType: String,
    val sourceContentSha256: String,
    val pageNumber: Int?,
    val headingPathJson: String,
    val blockIndex: Int,
    val ordinal: Int,
    val text: String,
    val textSha256: String
)

@Dao
abstract class DocumentDao {
    @Query("SELECT * FROM document_sources WHERE sourceId = :sourceId LIMIT 1")
    abstract suspend fun findSource(sourceId: String): DocumentSourceEntity?

    @Query("SELECT * FROM document_sources WHERE contentSha256 = :contentSha256 LIMIT 1")
    abstract suspend fun findSourceByHash(contentSha256: String): DocumentSourceEntity?

    @Query("SELECT COUNT(*) FROM document_passages WHERE sourceId = :sourceId")
    abstract suspend fun countPassages(sourceId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSourceIfAbsent(source: DocumentSourceEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertPassages(passages: List<DocumentPassageEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertFtsPassages(passages: List<DocumentPassageFtsEntity>)

    @Query("""
        SELECT p.passageId, p.sourceId, s.displayName, p.pageNumber, p.headingPathJson,
               p.blockIndex, p.ordinal, p.text
        FROM document_passages_fts
        JOIN document_passages p ON p.passageId = document_passages_fts.passageId
        JOIN document_sources s ON s.sourceId = p.sourceId
        WHERE document_passages_fts MATCH :ftsQuery
        LIMIT :limit
    """)
    abstract suspend fun searchPassages(ftsQuery: String, limit: Int): List<DocumentPassageSearchRow>

    @Query("""
        SELECT p.passageId, p.sourceId, s.displayName, s.mediaType, s.contentSha256 AS sourceContentSha256,
               p.pageNumber, p.headingPathJson, p.blockIndex, p.ordinal, p.text, p.textSha256
        FROM document_passages p
        JOIN document_sources s ON s.sourceId = p.sourceId
        WHERE p.passageId = :passageId
        LIMIT 1
    """)
    abstract suspend fun findPassageEvidence(passageId: String): DocumentPassageEvidenceRow?

    @Transaction
    open suspend fun insertDocumentIfAbsent(source: DocumentSourceEntity, passages: List<DocumentPassageEntity>): Boolean {
        require(passages.isNotEmpty()) { "Cannot index a document without passages" }
        val insertedRowId = insertSourceIfAbsent(source)
        if (insertedRowId == -1L) return false
        insertPassages(passages)
        insertFtsPassages(passages.map { DocumentPassageFtsEntity(it.passageId, it.text) })
        return true
    }
}

/** Stores only extracted text and provenance for explicitly selected documents. */
class RoomDocumentRepository(private val dao: DocumentDao) :
    DocumentRepository, PassageSearchRepository, DocumentEvidenceRepository {

    override suspend fun findEvidence(passageId: String): StoredPassageEvidence? =
        dao.findPassageEvidence(passageId)?.let { row ->
            StoredPassageEvidence(
                passageId = row.passageId,
                sourceId = SourceId(row.sourceId),
                sourceDisplayName = row.displayName,
                sourceMediaType = row.mediaType,
                sourceContentSha256 = row.sourceContentSha256,
                locator = SourceLocator(
                    pageNumber = row.pageNumber,
                    headingPath = JSONArray(row.headingPathJson).let { json ->
                        (0 until json.length()).map { index -> json.getString(index) }
                    },
                    blockIndex = row.blockIndex
                ),
                ordinal = row.ordinal,
                text = row.text,
                textSha256 = row.textSha256
            )
        }
    override suspend fun searchCandidates(ftsQuery: String, limit: Int): List<PassageSearchCandidate> =
        dao.searchPassages(ftsQuery, limit).map { row ->
            PassageSearchCandidate(
                passageId = row.passageId,
                sourceId = SourceId(row.sourceId),
                sourceDisplayName = row.displayName,
                locator = SourceLocator(
                    pageNumber = row.pageNumber,
                    headingPath = JSONArray(row.headingPathJson).let { json ->
                        (0 until json.length()).map { index -> json.getString(index) }
                    },
                    blockIndex = row.blockIndex
                ),
                ordinal = row.ordinal,
                text = row.text
            )
        }

    override suspend fun findById(sourceId: SourceId): IndexedDocument? =
        dao.findSource(sourceId.value)?.toIndexedDocument(dao.countPassages(sourceId.value))

    override suspend fun findByContentSha256(contentSha256: String): IndexedDocument? {
        val source = dao.findSourceByHash(contentSha256.lowercase()) ?: return null
        return source.toIndexedDocument(dao.countPassages(source.sourceId))
    }

    override suspend fun saveIfAbsent(source: DocumentSource, passages: List<PassageChunk>): Boolean =
        dao.insertDocumentIfAbsent(source.toEntity(), passages.map { it.toEntity() })

    private fun DocumentSourceEntity.toIndexedDocument(passageCount: Int): IndexedDocument =
        IndexedDocument(
            source = DocumentSource(
                id = SourceId(sourceId),
                displayName = displayName,
                mediaType = SupportedDocumentType.valueOf(mediaType),
                byteSize = byteSize,
                contentSha256 = contentSha256,
                importedAt = java.time.Instant.ofEpochMilli(importedAtEpochMillis)
            ),
            passageCount = passageCount
        )

    private fun DocumentSource.toEntity() = DocumentSourceEntity(
        sourceId = id.value,
        displayName = displayName,
        mediaType = mediaType.name,
        byteSize = byteSize,
        contentSha256 = contentSha256.lowercase(),
        importedAtEpochMillis = importedAt.toEpochMilli()
    )

    private fun PassageChunk.toEntity() = DocumentPassageEntity(
        passageId = id,
        sourceId = sourceId.value,
        pageNumber = locator.pageNumber,
        headingPathJson = JSONArray(locator.headingPath).toString(),
        blockIndex = locator.blockIndex,
        ordinal = ordinal,
        text = text,
        startOffset = startOffset,
        endOffsetExclusive = endOffsetExclusive,
        textSha256 = textSha256.lowercase()
    )
}
