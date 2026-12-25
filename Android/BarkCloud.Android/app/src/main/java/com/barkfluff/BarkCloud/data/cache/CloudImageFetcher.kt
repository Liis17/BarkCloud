package com.barkfluff.BarkCloud.data.cache

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.fetch.FetchResult
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException

data class CloudImageModel(
    val url: String,
    val fileId: String? = null,
    val previewFileId: String? = null,
    val variant: CloudImageVariant = CloudImageVariant.PREVIEW,
    val cachedAlternatives: List<CloudImageModel> = emptyList(),
)

enum class CloudImageVariant {
    PREVIEW,
    JPEG_VIEW,
}

class CloudImageKeyer(
    private val currentScope: () -> CacheScope,
) : Keyer<CloudImageModel> {
    override fun key(data: CloudImageModel, options: Options): String = data.cacheKey(currentScope()).storageKey
}

class CloudImageFetcherFactory(
    private val fileCache: FileCacheService,
    private val currentScope: () -> CacheScope,
) : Fetcher.Factory<CloudImageModel> {
    override fun create(data: CloudImageModel, options: Options, imageLoader: ImageLoader): Fetcher =
        CloudImageFetcher(
            model = data,
            fileCache = fileCache,
            currentScope = currentScope,
            legacyDiskCache = imageLoader.diskCache,
            fileSystem = options.fileSystem,
        )
}

internal class CloudImageFetcher(
    private val model: CloudImageModel,
    private val fileCache: FileCacheService,
    private val currentScope: () -> CacheScope,
    private val legacyDiskCache: DiskCache?,
    private val fileSystem: okio.FileSystem,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val scope = currentScope()
        val key = model.cacheKey(scope)
        pinnedOffline(key)?.let { return it }
        val cached = fileCache.get(key)
        val (file, dataSource) = when {
            cached != null -> cached to DataSource.DISK
            else -> model.cachedAlternatives.firstNotNullOfOrNull { alternative ->
                val alternativeKey = alternative.cacheKey(scope)
                pinnedOffline(alternativeKey)?.let { return it }
                fileCache.get(alternativeKey)
            }?.let { it to DataSource.DISK } ?: loadFile(key)
        }
        return SourceFetchResult(
            source = ImageSource(file.toOkioPath(), fileSystem),
            mimeType = "image/jpeg",
            dataSource = dataSource,
        )
    }

    /** Превью из офлайн-хранилища закреплено, пока декодер не закроет источник. */
    private suspend fun pinnedOffline(key: FileCacheKey): FetchResult? {
        var acquired: FileCachePin? = null
        try {
            val pinned = fileCache.pinOffline(key) { acquired = it } ?: return null
            val source = ImageSource(
                file = pinned.file.toOkioPath(),
                fileSystem = fileSystem,
                closeable = AutoCloseable { fileCache.unpinAsync(pinned.pin) },
            )
            acquired = null
            return SourceFetchResult(source, "image/jpeg", DataSource.DISK)
        } finally {
            acquired?.let { fileCache.unpin(it) }
        }
    }

    private suspend fun loadFile(key: FileCacheKey): Pair<File, DataSource> {
        val snapshot = legacyDiskCache?.openSnapshot(model.url)
        if (snapshot != null) {
            var migratedFile: File? = null
            try {
                try {
                    migratedFile = fileCache.load(
                        key = key,
                        fileName = model.cacheFileName,
                        sourceFile = File(snapshot.data.toString()),
                    )
                } catch (error: CacheInvalidatedException) {
                    throw error
                } catch (_: IOException) {
                    // A stale legacy entry must not prevent downloading a usable preview.
                }
            } finally {
                snapshot.close()
            }
            migratedFile?.let {
                legacyDiskCache?.remove(model.url)
                return it to DataSource.DISK
            }
        }
        return fileCache.load(key, model.cacheFileName, sourceUrl = model.url) to DataSource.NETWORK
    }
}

private fun CloudImageModel.cacheKey(scope: CacheScope): FileCacheKey {
    val ownerFileId = fileId?.takeIf(String::isNotBlank) ?: "url:$url"
    return when (variant) {
        CloudImageVariant.PREVIEW -> FileCacheKey.preview(scope, ownerFileId, previewFileId, url)
        CloudImageVariant.JPEG_VIEW -> FileCacheKey.jpegView(scope, ownerFileId, previewFileId)
    }
}

private val CloudImageModel.cacheFileName: String
    get() = when (variant) {
        CloudImageVariant.PREVIEW -> "preview.jpg"
        CloudImageVariant.JPEG_VIEW -> "jpeg-view.jpg"
    }
