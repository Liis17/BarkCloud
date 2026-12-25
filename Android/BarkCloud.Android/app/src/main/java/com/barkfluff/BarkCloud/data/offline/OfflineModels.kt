package com.barkfluff.BarkCloud.data.offline

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.cloud.MediaPreview

enum class OfflineRootKind { FILE, ALBUM, DIRECTORY }

enum class OfflineRootState {
    /** Ждёт обновления или обновляется. */
    PENDING,

    /** Весь состав сохранён. */
    READY,

    /** Часть файлов или состав получить не удалось. */
    INCOMPLETE,

    /** Скачивание оставило бы на устройстве меньше резерва. */
    NO_SPACE,

    /** Система остановила работу; она продолжится сама. */
    PAUSED,

    /** Пользователь отменил скачивание. */
    STOPPED,
}

/** Файл, альбом или папка, которые пользователь сохранил на устройстве. */
@Entity(
    tableName = "offline_roots",
    indices = [Index(value = ["serverKey", "accountId", "kind", "targetId"], unique = true)],
)
data class OfflineRoot(
    @PrimaryKey val id: String,
    val serverKey: String,
    val accountId: String,
    val kind: OfflineRootKind,
    /** ID файла, альбома или папки в облаке. */
    val targetId: String,
    val name: String,
    /** Меняется при каждом запросе пользователя: обход, начатый до него, результат не публикует. */
    val revision: String,
    /** Запрошено вручную: качается по любой сети, пока не завершится. */
    val manual: Boolean,
    val state: OfflineRootState,
    val savedAtMillis: Long,
    /** Последнее обновление, при котором сохранён весь состав. */
    val syncedAtMillis: Long? = null,
    /** Последняя сверка с облаком; ноль — нужна сверка после удаления в приложении. */
    val checkedAtMillis: Long = savedAtMillis,
) {
    val scope: CacheScope get() = CacheScope(serverKey, accountId)
    val checkRequired: Boolean get() = checkedAtMillis == 0L
}

@Entity(
    tableName = "offline_directories",
    primaryKeys = ["rootId", "directoryId"],
    foreignKeys = [
        ForeignKey(
            entity = OfflineRoot::class,
            parentColumns = ["id"],
            childColumns = ["rootId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class OfflineDirectory(
    val rootId: String,
    val directoryId: String,
    val parentId: String,
    val name: String,
    val iconKey: String,
    val iconColor: String,
) {
    fun toCloudDirectory() = CloudDirectory(directoryId, parentId, name, iconKey, iconColor)

    companion object {
        fun from(rootId: String, directory: CloudDirectory) = OfflineDirectory(
            rootId, directory.id, directory.parentId, directory.name, directory.iconKey, directory.iconColor,
        )
    }
}

/** Файл в составе сохранённого объекта. У альбома и отдельного файла [entryId] равен [fileId], а [directoryId] пуст. */
@Entity(
    tableName = "offline_files",
    primaryKeys = ["rootId", "entryId"],
    indices = [Index(value = ["fileId"])],
    foreignKeys = [
        ForeignKey(
            entity = OfflineRoot::class,
            parentColumns = ["id"],
            childColumns = ["rootId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class OfflineFile(
    val rootId: String,
    val entryId: String,
    val directoryId: String,
    val position: Int,
    val fileId: String,
    val name: String,
    val fileName: String,
    val fileSize: Long,
    val kind: CloudMediaKind,
    val createdAtMillis: Long,
    /** Самое крупное превью: оно подходит для любого размера. */
    val previewUrl: String?,
    val previewWidth: Int,
    val previewFileId: String?,
    val jpegViewUrl: String?,
    val jpegViewFileId: String?,
) {
    fun toAsset() = MediaAsset(
        id = fileId,
        fileName = fileName,
        fileSize = fileSize,
        kind = kind,
        previews = listOfNotNull(previewUrl?.let { MediaPreview(it, previewWidth, previewFileId) }),
        createdAtMillis = createdAtMillis,
        jpegViewFileId = jpegViewFileId,
        jpegViewUrl = jpegViewUrl,
    )

    companion object {
        fun from(rootId: String, asset: MediaAsset, name: String = asset.fileName) = from(rootId, asset.id, "", name, asset)

        fun from(rootId: String, directoryId: String, entry: CloudFileEntry) =
            from(rootId, entry.id, directoryId, entry.name, entry.asset)

        private fun from(rootId: String, entryId: String, directoryId: String, name: String, asset: MediaAsset): OfflineFile {
            val preview = asset.previews.maxByOrNull { it.width }
            return OfflineFile(
                rootId = rootId,
                entryId = entryId,
                directoryId = directoryId,
                position = 0,
                fileId = asset.id,
                name = name,
                fileName = asset.fileName,
                fileSize = asset.fileSize,
                kind = asset.kind,
                createdAtMillis = asset.createdAtMillis,
                previewUrl = preview?.url,
                previewWidth = preview?.width ?: 0,
                previewFileId = preview?.previewFileId,
                jpegViewUrl = asset.jpegViewUrl,
                jpegViewFileId = asset.jpegViewFileId,
            )
        }
    }
}

/** Состав альбома или папки после полного обхода. */
data class OfflineContent(val directories: List<OfflineDirectory>, val files: List<OfflineFile>)

/** Файл, который нужен хотя бы одному сохранённому объекту. */
data class OfflineFileReference(val serverKey: String, val accountId: String, val fileId: String)

/** Сколько места и файлов сохранённого объекта уже на устройстве. */
data class OfflineRootUsage(val rootId: String, val totalFiles: Int, val savedFiles: Int, val savedBytes: Long)
