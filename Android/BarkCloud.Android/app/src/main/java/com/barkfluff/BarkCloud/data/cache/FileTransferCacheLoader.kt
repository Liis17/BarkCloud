package com.barkfluff.BarkCloud.data.cache

import com.barkfluff.BarkCloud.net.FileTransferService
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

class FileTransferCacheLoader(
    private val transfer: FileTransferService,
    private val temporaryDirectory: File,
) : FileCacheLoader {
    override suspend fun load(request: FileCacheLoadRequest, destination: File) {
        val transferTempName = "$TEMP_PREFIX${UUID.randomUUID()}$TEMP_SUFFIX"
        val transferTemp = File(temporaryDirectory, transferTempName)
        var downloaded: File? = null
        try {
            if (request.sourceFile != null) {
                request.sourceFile.copyTo(destination, overwrite = true)
            } else {
                val url = request.sourceUrl ?: run {
                    if (request.key.category != CacheCategory.ORIGINAL) {
                        throw IOException("Для превью требуется URL загрузки")
                    }
                    transfer.tempDownloadUrls(listOf(request.key.fileId))[request.key.fileId]
                        ?: throw IOException("Ссылка загрузки не найдена")
                }
                val completedDownload = transfer.download(url, transferTempName)
                downloaded = completedDownload
                try {
                    Files.move(
                        completedDownload.toPath(),
                        destination.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(completedDownload.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            if (destination.length() <= 0L) throw IOException("Загружен пустой файл")
        } finally {
            downloaded?.delete()
            transferTemp.delete()
        }
    }

    companion object {
        private const val TEMP_PREFIX = "barkcloud-cache-"
        private const val TEMP_SUFFIX = ".tmp"

        /** Удаляет загрузки, которые прошлый процесс не успел ни закончить, ни убрать. */
        fun deleteAbandonedDownloads(temporaryDirectory: File, processStartedAtMillis: Long) {
            temporaryDirectory.listFiles()?.filter { file ->
                file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX) &&
                    file.lastModified() < processStartedAtMillis
            }?.forEach(File::delete)
        }
    }
}
