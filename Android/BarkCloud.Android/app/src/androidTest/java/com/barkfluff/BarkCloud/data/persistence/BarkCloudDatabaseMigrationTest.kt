package com.barkfluff.BarkCloud.data.persistence

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.barkfluff.BarkCloud.data.cache.CacheCategory
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.upload.UploadDestination
import com.barkfluff.BarkCloud.data.upload.UploadJob
import com.barkfluff.BarkCloud.data.upload.UploadPhase
import com.barkfluff.BarkCloud.data.upload.UploadQueueStore
import com.barkfluff.BarkCloud.data.upload.UploadSource
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BarkCloudDatabaseMigrationTest {
    private lateinit var context: Context
    private val databases = mutableListOf<BarkCloudDatabase>()
    private val databaseNames = mutableListOf<String>()
    private var previousV1Marker: Boolean? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("barkcloud_upload2", Context.MODE_PRIVATE)
        previousV1Marker = preferences.getBoolean("migration.v1", false)
    }

    @After
    fun tearDown() {
        databases.forEach { it.close() }
        databaseNames.forEach { context.deleteDatabase(it) }
        val preferences = context.getSharedPreferences("barkcloud_upload2", Context.MODE_PRIVATE)
        if (previousV1Marker == true) preferences.edit().putBoolean("migration.v1", true).commit()
        else preferences.edit().remove("migration.v1").commit()
    }

    @Test
    fun migratesHistoricalV1ThroughV2ToV4AndKeepsDataAndV1CancellationPolicy() = runBlocking {
        val name = databaseName("v1-to-v4")
        createHistoricalDatabase(name, "v1.sql", 1)

        val database = open(name)
        val active = requireNotNull(database.uploadDao().byId("v1-active"))
        assertEquals(UploadPhase.UPLOADING, active.phase)
        assertEquals("media-v1", active.mediaKey)
        assertNull(active.idempotencyKey)
        assertNull(active.sessionId)
        assertEquals(0L, active.partSize)
        assertEquals("cloud-v1", database.mediaCloudStateDao().byKey("media-v1")?.cloudFileId)

        context.getSharedPreferences("barkcloud_upload2", Context.MODE_PRIVATE)
            .edit().remove("migration.v1").commit()
        UploadQueueStore(context, database.uploadDao(), database).initialize()

        assertEquals(UploadPhase.CANCELLED, database.uploadDao().byId("v1-active")?.phase)
        assertEquals(UploadPhase.COMPLETED, database.uploadDao().byId("v1-completed")?.phase)
        assertEquals(0, database.uploadDao().activeCount())
        assertEquals(1, database.uploadDao().runTally(0, true, emptyList()).done)

        assertLatestSchema(database)
        assertFileCacheSurvivesReopen(database, name)
    }

    @Test
    fun migratesHistoricalV2ToV4WithUploadSessionAndHistoryIntact() = runBlocking {
        val name = databaseName("v2-to-v4")
        createHistoricalDatabase(name, "v2.sql", 2)
        val database = open(name)

        val job = requireNotNull(database.uploadDao().byId("v2-session"))
        assertEquals("idempotency-v2", job.idempotencyKey)
        assertEquals("session-v2", job.sessionId)
        assertEquals(4096L, job.partSize)
        assertEquals("prepared-v2", job.preparedFileId)
        assertEquals(UploadPhase.UPLOADED_NOT_ATTACHED, job.phase)
        assertEquals(8L, job.bytesSent)
        assertEquals(UploadPhase.COMPLETED, database.uploadDao().byId("v2-history")?.phase)
        assertEquals("cloud-v2", database.mediaCloudStateDao().byKey("media-v2")?.cloudFileId)

        assertLatestSchema(database)
        assertFileCacheSurvivesReopen(database, name)
    }

    @Test
    fun migratesExistingV2WithRetainedV1ColumnsAndPreservesItsSession() = runBlocking {
        val name = databaseName("v2-legacy-columns-to-v4")
        createHistoricalDatabase(name, "v2-upgraded-from-v1.sql", 2)
        val database = open(name)

        val job = requireNotNull(database.uploadDao().byId("v2-legacy-session"))
        assertEquals("idempotency-v2", job.idempotencyKey)
        assertEquals("session-v2", job.sessionId)
        assertEquals(8192L, job.partSize)
        assertEquals("prepared-v2", job.preparedFileId)
        assertEquals("media-v2", job.mediaKey)
        assertEquals(UploadPhase.UPLOADED_NOT_ATTACHED, job.phase)
        assertEquals("cloud-v2", database.mediaCloudStateDao().byKey("media-v2")?.cloudFileId)

        assertLatestSchema(database)
        assertFileCacheSurvivesReopen(database, name)
    }

    @Test
    fun migratesExportedV3WithoutChangingSessionsHistoryCacheOrLookupSemantics() = runBlocking {
        val name = databaseName("v3-to-v4")
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            // Build the old database from its own Room export, never by downgrading a v4 file.
            val path = "${BarkCloudDatabase::class.java.name}/3.json"
            val schema = InstrumentationRegistry.getInstrumentation().context.assets.open(path)
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                raw.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    raw.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) raw.execSQL(setup.getString(i))
            raw.version = schema.getInt("version")
            assertEquals(3, raw.version)
            raw.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'index_upload_jobs_mediaKey'", null).use {
                assertFalse(it.moveToFirst())
            }
            seedV2(raw) // includes a resumable session, a completed job with NULL key and media state
            raw.execSQL("INSERT INTO file_cache_entries VALUES ('old-cache', 'server', 'user', 'file', 'small', 'PREVIEW', 55, 1234, 'photo.jpg')")
            fun seed(id: String, source: String, key: String?, phase: String, time: Long) {
                raw.execSQL(
                    "INSERT INTO upload_jobs(id, source, mediaKey, phase, createdAtMillis, fileName, " +
                        "destination, partSize, bytesTotal, bytesSent) VALUES (?, ?, ?, ?, ?, 'photo.jpg', " +
                        "'SYSTEM_BY_MEDIA_KIND', 0, 20, 0)", arrayOf(id, source, key, phase, time),
                )
            }
            seed("live-b", "BACKUP", "shared-key", "PAUSED", 10)
            seed("live-a", "GALLERY", "shared-key", "QUEUED", 10)
            seed("last-backup", "BACKUP", "shared-key", "COMPLETED", 20)
            seed("null-key", "MANUAL", null, "FAILED", 30)
        }

        val database = open(name)
        val dao = database.uploadDao()
        val session = requireNotNull(dao.byId("v2-session"))
        assertEquals("session-v2", session.sessionId)
        assertEquals("idempotency-v2", session.idempotencyKey)
        assertEquals("prepared-v2", session.preparedFileId)
        assertEquals(4096L, session.partSize)
        assertEquals(8L, session.bytesSent)
        assertEquals(UploadPhase.UPLOADED_NOT_ATTACHED, session.phase)
        assertEquals("cloud-v2", database.mediaCloudStateDao().byKey("media-v2")?.cloudFileId)
        assertEquals(
            FileCacheEntryEntity("old-cache", "server", "user", "file", "small", "PREVIEW", 55, 1234, "photo.jpg"),
            database.fileCacheEntryDao().byKey("old-cache"),
        )
        assertEquals(listOf("live-a", "live-b"), dao.liveByMediaKey("shared-key").map { it.id })
        val lastBackup = requireNotNull(dao.backupByMediaKey("shared-key"))
        assertEquals("last-backup", lastBackup.id)
        // Same mediaKey is valid even for another BACKUP job; only the existing id is a conflict.
        val duplicateKey = lastBackup.copy(id = "second-backup")
        assertTrue(dao.insertBackupIfAbsent(duplicateKey) != -1L)
        assertEquals(-1L, dao.insertBackupIfAbsent(duplicateKey))
        // The DAO does not define a tie-breaker for newest backups with identical timestamps.
        assertTrue(requireNotNull(dao.backupByMediaKey("shared-key")).id in setOf("last-backup", "second-backup"))
        assertNull(requireNotNull(dao.byId("null-key")).mediaKey)
        assertNull(requireNotNull(dao.byId("v2-history")).mediaKey)
        assertTrue(dao.liveByMediaKey("absent").isEmpty())
        assertNull(dao.backupByMediaKey("absent"))
        assertLatestSchema(database)
        database.close()
        databases.remove(database)
        assertLatestSchema(open(name))
    }

    @Test
    fun freshV4DatabaseCanBeReopenedWithoutLosingRows() = runBlocking {
        val name = databaseName("fresh-v4")
        var database = open(name)
        val now = System.currentTimeMillis()
        database.uploadDao().insert(
            UploadJob(
                id = "fresh-v4",
                source = UploadSource.MANUAL,
                stagedFilePath = null,
                mediaKey = null,
                mediaHash = null,
                fileName = "fresh.txt",
                mimeType = "text/plain",
                destination = UploadDestination.SYSTEM_BY_MEDIA_KIND,
                directoryId = null,
                albumId = null,
                phase = UploadPhase.QUEUED,
                idempotencyKey = "fresh-key",
                sessionId = "fresh-session",
                partSize = 2048L,
                preparedFileId = "fresh-file",
                bytesTotal = 12,
                bytesSent = 4,
                errorMessage = null,
                createdAtMillis = now,
                completedAtMillis = null,
            ),
        )
        database.close()
        databases.remove(database)

        database = open(name)
        val job = requireNotNull(database.uploadDao().byId("fresh-v4"))
        assertEquals("fresh-session", job.sessionId)
        assertEquals(UploadPhase.QUEUED, job.phase)
        assertLatestSchema(database)
    }

    private fun assertLatestSchema(database: BarkCloudDatabase) {
        val supportDatabase = database.openHelper.writableDatabase
        assertEquals(4, supportDatabase.version)
        val index = "index_upload_jobs_mediaKey"
        supportDatabase.query("PRAGMA index_list(`upload_jobs`)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val unique = cursor.getColumnIndexOrThrow("unique")
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(name) == index) {
                    assertEquals(0, cursor.getInt(unique))
                    found = true
                }
            }
            assertTrue("Missing $index", found)
        }
        supportDatabase.query("PRAGMA index_info(`$index`)").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("mediaKey", cursor.getString(cursor.getColumnIndexOrThrow("name")))
            assertFalse(cursor.moveToNext())
        }
        val uploadColumns = mutableSetOf<String>()
        supportDatabase.query("PRAGMA table_info(`upload_jobs`)").use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) uploadColumns += cursor.getString(nameColumn)
        }
        assertTrue(uploadColumns.containsAll(setOf("idempotencyKey", "sessionId", "partSize")))
        assertFalse(uploadColumns.contains("sourceUri"))
        assertFalse(uploadColumns.contains("uploadUrl"))

        val indexes = mutableSetOf<String>()
        supportDatabase.query(
            "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'file_cache_entries'",
        ).use { cursor ->
            while (cursor.moveToNext()) indexes += cursor.getString(0)
        }
        assertTrue(indexes.containsAll(setOf(
            "index_file_cache_entries_scopeServer_accountId_lastUsedAt",
            "index_file_cache_entries_lastUsedAt_key",
        )))
        supportDatabase.query("PRAGMA integrity_check").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("ok", cursor.getString(0))
        }
    }

    private suspend fun assertFileCacheSurvivesReopen(database: BarkCloudDatabase, name: String) {
        val entry = FileCacheEntryEntity(
            key = "preview-key",
            scopeServer = CacheScope("https://cloud.example", "user-1").serverKey,
            accountId = "user-1",
            fileId = "file-1",
            variant = "small",
            category = CacheCategory.PREVIEW.name,
            sizeBytes = 55,
            lastUsedAt = 1234,
            fileName = "photo.jpg",
        )
        database.fileCacheEntryDao().upsert(entry)
        database.close()
        databases.remove(database)

        val reopened = open(name)
        assertEquals(entry, reopened.fileCacheEntryDao().byKey(entry.key))
        assertLatestSchema(reopened)
    }

    private fun createHistoricalDatabase(name: String, fixture: String, version: Int) {
        val databaseFile = context.getDatabasePath(name)
        databaseFile.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            InstrumentationRegistry.getInstrumentation().context.assets
                .open("database/$fixture")
                .bufferedReader()
                .use { reader ->
                    reader.readText()
                        .split(';')
                        .map { statement ->
                            statement.lineSequence()
                                .filterNot { it.trim().startsWith("--") }
                                .joinToString("\n")
                                .trim()
                        }
                        .filter(String::isNotBlank)
                        .forEach(raw::execSQL)
                }
            when (fixture) {
                "v1.sql" -> seedV1(raw)
                "v2.sql" -> seedV2(raw)
                "v2-upgraded-from-v1.sql" -> seedV2Legacy(raw)
                else -> error("Unsupported historical fixture: $fixture")
            }
            raw.version = version
        } finally {
            raw.close()
        }
    }

    private fun seedV1(database: SQLiteDatabase) {
        insert(database,
            "INSERT INTO upload_jobs VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("v1-active", "MANUAL", "content://legacy/v1", null, "media-v1", "hash-v1", "active.bin", "application/octet-stream", "SYSTEM_BY_MEDIA_KIND", null, null, "UPLOADING", null, "https://legacy/upload", 20L, 10L, null, System.currentTimeMillis(), null),
        )
        insert(database,
            "INSERT INTO upload_jobs VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("v1-completed", "MANUAL", null, null, null, null, "old.bin", null, "SYSTEM_BY_MEDIA_KIND", null, null, "COMPLETED", null, null, 9L, 9L, null, System.currentTimeMillis(), System.currentTimeMillis()),
        )
        insert(database,
            "INSERT INTO media_cloud_states VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("media-v1", 101L, 0, 123L, 456L, "hash-v1", "IN_CLOUD", "cloud-v1"),
        )
    }

    private fun seedV2(database: SQLiteDatabase) {
        insert(database,
            "INSERT INTO upload_jobs VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("v2-session", "MANUAL", "/staged/v2", "media-v2", "hash-v2", "retry.bin", "application/octet-stream", "DIRECTORY", "dir-v2", "album-v2", "UPLOADED_NOT_ATTACHED", "idempotency-v2", "session-v2", 4096L, "prepared-v2", 90L, 8L, "retry me", System.currentTimeMillis(), null),
        )
        insert(database,
            "INSERT INTO upload_jobs VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("v2-history", "MANUAL", null, null, null, "done.bin", null, "SYSTEM_BY_MEDIA_KIND", null, null, "COMPLETED", null, null, 0L, null, 1L, 1L, null, System.currentTimeMillis(), System.currentTimeMillis()),
        )
        insert(database,
            "INSERT INTO media_cloud_states VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("media-v2", 202L, 1, 234L, 567L, "hash-v2", "IN_CLOUD", "cloud-v2"),
        )
    }

    private fun seedV2Legacy(database: SQLiteDatabase) {
        insert(database,
            "INSERT INTO upload_jobs (id, source, sourceUri, stagedFilePath, mediaKey, mediaHash, fileName, mimeType, " +
                "destination, directoryId, albumId, phase, preparedFileId, uploadUrl, bytesTotal, bytesSent, " +
                "errorMessage, createdAtMillis, completedAtMillis, idempotencyKey, sessionId, partSize) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(
                "v2-legacy-session", "MANUAL", "content://legacy/v1", "/staged/v2", "media-v2", "hash-v2",
                "retry.bin", "application/octet-stream", "DIRECTORY", "dir-v2", "album-v2", "UPLOADED_NOT_ATTACHED",
                "prepared-v2", "https://legacy/upload", 90L, 8L, "retry me", System.currentTimeMillis(), null,
                "idempotency-v2", "session-v2", 8192L,
            ),
        )
        insert(database,
            "INSERT INTO media_cloud_states VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf("media-v2", 202L, 1, 234L, 567L, "hash-v2", "IN_CLOUD", "cloud-v2"),
        )
    }

    private fun insert(database: SQLiteDatabase, sql: String, values: Array<Any?>) {
        database.execSQL(sql, values)
    }

    private fun open(name: String): BarkCloudDatabase = BarkCloudDatabase.builder(context, name)
        .allowMainThreadQueries()
        .build()
        .also(databases::add)

    private fun databaseName(prefix: String): String = "migration-$prefix-${UUID.randomUUID()}.db".also {
        databaseNames += it
    }
}
