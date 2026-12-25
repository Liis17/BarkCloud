package com.barkfluff.BarkCloud.data.offline

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.barkfluff.BarkCloud.data.persistence.FileCacheEntryDao
import com.barkfluff.BarkCloud.data.persistence.FileCacheEntryEntity

/**
 * Состав «Доступно офлайн» и индекс его файлов. База отдельная от `barkcloud-local.db`:
 * та содержит восстановимые данные, а эта исключена из облачной копии и переноса вместе с файлами.
 */
@Database(
    entities = [OfflineRoot::class, OfflineDirectory::class, OfflineFile::class, FileCacheEntryEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class OfflineDatabase : RoomDatabase() {
    abstract fun offlineDao(): OfflineDao
    abstract fun fileCacheEntryDao(): FileCacheEntryDao

    companion object {
        const val FILE_NAME = "barkcloud-offline.db"

        fun create(context: Context): OfflineDatabase =
            Room.databaseBuilder(context.applicationContext, OfflineDatabase::class.java, FILE_NAME).build()
    }
}
