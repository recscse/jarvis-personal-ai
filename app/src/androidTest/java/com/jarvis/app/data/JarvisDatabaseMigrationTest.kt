package com.jarvis.app.data

import android.content.Context
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JarvisDatabaseMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "jarvis-migration-contract-test.db"
    private var helper: androidx.sqlite.db.SupportSQLiteOpenHelper? = null

    @Before
    fun cleanBefore() {
        context.deleteDatabase(databaseName)
    }

    @After
    fun cleanAfter() {
        helper?.close()
        helper = null
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrateVersion1Through3_preservesLegacyDataAndIndexesExistingPassages() {
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onConfigure(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("PRAGMA foreign_keys = ON")
            }

            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE legacy_marker (markerId TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)"
                )
                db.execSQL("INSERT INTO legacy_marker(markerId, value) VALUES ('kept', 'legacy-data')")
            }

            override fun onUpgrade(
                db: androidx.sqlite.db.SupportSQLiteDatabase,
                oldVersion: Int,
                newVersion: Int
            ) {
                error("The fixture must start at schema version 1.")
            }
        }
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(databaseName)
            .callback(callback)
            .build()
        val database = FrameworkSQLiteOpenHelperFactory().create(configuration).writableDatabase
        helper = FrameworkSQLiteOpenHelperFactory().create(configuration)

        // Open the configured helper first so the v1 fixture exists.
        val migratedDatabase = helper!!.writableDatabase
        assertEquals(1, migratedDatabase.query("PRAGMA user_version").use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        })

        JarvisDatabase.MIGRATION_1_2.migrate(migratedDatabase)
        migratedDatabase.execSQL(
            """
            INSERT INTO document_sources(
                sourceId, displayName, mediaType, byteSize, contentSha256, importedAtEpochMillis
            ) VALUES ('source-1', 'notes.txt', 'TEXT', 42, 'source-hash', 1000)
            """.trimIndent()
        )
        migratedDatabase.execSQL(
            """
            INSERT INTO document_passages(
                passageId, sourceId, pageNumber, headingPathJson, blockIndex, ordinal,
                text, startOffset, endOffsetExclusive, textSha256
            ) VALUES ('passage-1', 'source-1', NULL, '[]', 0, 0,
                      'local-first assistant notes', 0, 30, 'passage-hash')
            """.trimIndent()
        )

        JarvisDatabase.MIGRATION_2_3.migrate(migratedDatabase)

        assertEquals("legacy-data", migratedDatabase.query(
            "SELECT value FROM legacy_marker WHERE markerId = 'kept'"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getString(0)
        })
        assertEquals(1, migratedDatabase.query(
            "SELECT COUNT(*) FROM document_sources WHERE sourceId = 'source-1'"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        })
        assertEquals(1, migratedDatabase.query(
            "SELECT COUNT(*) FROM document_passages_fts"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        })

        val search = migratedDatabase.query(
            SimpleSQLiteQuery(
                "SELECT passageId FROM document_passages_fts WHERE document_passages_fts MATCH ?",
                arrayOf("local")
            )
        )
        search.use { cursor ->
            assertTrue("Migrated passage must be searchable through FTS4.", cursor.moveToFirst())
            assertEquals("passage-1", cursor.getString(0))
        }

        assertIndexExists(migratedDatabase, "document_sources", "index_document_sources_contentSha256")
        assertIndexExists(migratedDatabase, "document_passages", "index_document_passages_sourceId")
        assertIndexExists(
            migratedDatabase,
            "document_passages",
            "index_document_passages_sourceId_ordinal"
        )
    }

    private fun assertIndexExists(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        expectedIndex: String
    ) {
        val cursor = database.query("PRAGMA index_list('$table')")
        cursor.use {
            var found = false
            while (it.moveToNext()) {
                if (it.getString(it.getColumnIndexOrThrow("name")) == expectedIndex) {
                    found = true
                    break
                }
            }
            assertTrue("Expected index $expectedIndex on $table.", found)
        }
    }
}
