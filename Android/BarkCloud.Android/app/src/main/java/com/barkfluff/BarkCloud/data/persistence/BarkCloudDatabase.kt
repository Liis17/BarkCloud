package com.barkfluff.BarkCloud.data.persistence

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.barkfluff.BarkCloud.data.gallery.MediaCloudState
import com.barkfluff.BarkCloud.data.upload.UploadJob

@Database(
    entities = [UploadJob::class, MediaCloudState::class, FileCacheEntryEntity::class],
    version = 4,
    exportSchema = true,
)
@TypeConverters(BarkCloudConverters::class)
abstract class BarkCloudDatabase : RoomDatabase() {
    abstract fun uploadDao(): UploadDao
    abstract fun mediaCloudStateDao(): MediaCloudStateDao
    abstract fun fileCacheEntryDao(): FileCacheEntryDao

    companion object {
        @Volatile private var instance: BarkCloudDatabase? = null

        /** Upload 2.0: колонки сессии (uploadUrl/sourceUri из V1 остаются в таблице как неиспользуемые). */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE upload_jobs ADD COLUMN idempotencyKey TEXT")
                db.execSQL("ALTER TABLE upload_jobs ADD COLUMN sessionId TEXT")
                db.execSQL("ALTER TABLE upload_jobs ADD COLUMN partSize INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // V1 -> V2 added columns without removing sourceUri/uploadUrl from existing files.
                val uploadColumns = db.query("PRAGMA table_info(`upload_jobs`)").use { cursor ->
                    val nameColumn = cursor.getColumnIndexOrThrow("name")
                    buildSet {
                        while (cursor.moveToNext()) add(cursor.getString(nameColumn))
                    }
                }
                if ("sourceUri" in uploadColumns || "uploadUrl" in uploadColumns) {
                    db.execSQL(
                        "CREATE TABLE `upload_jobs_v3` (" +
                            "`id` TEXT NOT NULL, " +
                            "`source` TEXT NOT NULL, " +
                            "`stagedFilePath` TEXT, " +
                            "`mediaKey` TEXT, " +
                            "`mediaHash` TEXT, " +
                            "`fileName` TEXT NOT NULL, " +
                            "`mimeType` TEXT, " +
                            "`destination` TEXT NOT NULL, " +
                            "`directoryId` TEXT, " +
                            "`albumId` TEXT, " +
                            "`phase` TEXT NOT NULL, " +
                            "`idempotencyKey` TEXT, " +
                            "`sessionId` TEXT, " +
                            "`partSize` INTEGER NOT NULL, " +
                            "`preparedFileId` TEXT, " +
                            "`bytesTotal` INTEGER NOT NULL, " +
                            "`bytesSent` INTEGER NOT NULL, " +
                            "`errorMessage` TEXT, " +
                            "`createdAtMillis` INTEGER NOT NULL, " +
                            "`completedAtMillis` INTEGER, " +
                            "PRIMARY KEY(`id`))",
                    )
                    db.execSQL(
                        "INSERT INTO `upload_jobs_v3` (" +
                            "`id`, `source`, `stagedFilePath`, `mediaKey`, `mediaHash`, `fileName`, `mimeType`, " +
                            "`destination`, `directoryId`, `albumId`, `phase`, `idempotencyKey`, `sessionId`, " +
                            "`partSize`, `preparedFileId`, `bytesTotal`, `bytesSent`, `errorMessage`, " +
                            "`createdAtMillis`, `completedAtMillis`) " +
                            "SELECT `id`, `source`, `stagedFilePath`, `mediaKey`, `mediaHash`, `fileName`, `mimeType`, " +
                            "`destination`, `directoryId`, `albumId`, `phase`, `idempotencyKey`, `sessionId`, " +
                            "`partSize`, `preparedFileId`, `bytesTotal`, `bytesSent`, `errorMessage`, " +
                            "`createdAtMillis`, `completedAtMillis` FROM `upload_jobs`",
                    )
                    db.execSQL("DROP TABLE `upload_jobs`")
                    db.execSQL("ALTER TABLE `upload_jobs_v3` RENAME TO `upload_jobs`")
                }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `file_cache_entries` (" +
                        "`key` TEXT NOT NULL, " +
                        "`scopeServer` TEXT NOT NULL, " +
                        "`accountId` TEXT NOT NULL, " +
                        "`fileId` TEXT NOT NULL, " +
                        "`variant` TEXT NOT NULL, " +
                        "`category` TEXT NOT NULL, " +
                        "`sizeBytes` INTEGER NOT NULL, " +
                        "`lastUsedAt` INTEGER NOT NULL, " +
                        "`fileName` TEXT NOT NULL, " +
                        "PRIMARY KEY(`key`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_cache_entries_scopeServer_accountId_lastUsedAt` " +
                        "ON `file_cache_entries` (`scopeServer`, `accountId`, `lastUsedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_cache_entries_lastUsedAt_key` " +
                        "ON `file_cache_entries` (`lastUsedAt`, `key`)",
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_upload_jobs_mediaKey` ON `upload_jobs` (`mediaKey`)")
            }
        }

        internal fun builder(context: Context, databaseName: String) = Room.databaseBuilder(
                context.applicationContext,
                BarkCloudDatabase::class.java,
                databaseName,
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        fun get(context: Context): BarkCloudDatabase = instance ?: synchronized(this) {
            instance ?: builder(context, "barkcloud-local.db")
                .build()
                .also { instance = it }
        }
    }
}
