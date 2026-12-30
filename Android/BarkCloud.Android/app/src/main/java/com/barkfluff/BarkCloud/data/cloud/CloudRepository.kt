package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.FilesApiOuterClass.ListUserMediaResponse
import barkcloud.files.FilesApiOuterClass.DirectoryListingDetailed
import barkcloud.files.FilesApiOuterClass.PathResponse
import barkcloud.files.FilesApiOuterClass.ListTrashResponse
import barkcloud.files.FilesApiOuterClass.ListFavoritesResponse
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.cache.ListingChange
import com.barkfluff.BarkCloud.data.cache.ListingGroup
import com.barkfluff.BarkCloud.data.cache.applying
import com.barkfluff.BarkCloud.data.cache.readPage
import java.util.concurrent.TimeUnit

import barkcloud.files.FilesApiOuterClass.AddFavoriteRequest
import barkcloud.files.FilesApiOuterClass.FileMetadataInfo
import barkcloud.files.FilesApiOuterClass.FileSearchMetadata
import barkcloud.files.FilesApiOuterClass.GetFileMetadataRequest
import barkcloud.files.FilesApiOuterClass.GetFileSearchMetadataRequest
import barkcloud.files.FilesApiOuterClass.ReplaceFileSearchMetadataRequest
import barkcloud.files.FilesApiOuterClass.UserImageItem
import barkcloud.files.FilesApiOuterClass.UserTagData
import barkcloud.files.FilesApiOuterClass.AttachFileRequest
import barkcloud.files.FilesApiOuterClass.CheckFileHashesRequest
import barkcloud.files.FilesApiOuterClass.CreateDirectoryRequest
import barkcloud.files.FilesApiOuterClass.DeleteDirectoryRequest
import barkcloud.files.FilesApiOuterClass.DeleteFileEntryRequest
import barkcloud.files.FilesApiOuterClass.DeleteFromTrashRequest
import barkcloud.files.FilesApiOuterClass.DeleteUserMediaRequest
import barkcloud.files.FilesApiOuterClass.EmptyTrashRequest
import barkcloud.files.FilesApiOuterClass.GetPathRequest
import barkcloud.files.FilesApiOuterClass.GetTrashSummaryRequest
import barkcloud.files.FilesApiOuterClass.ListDirectoryRequest
import barkcloud.files.FilesApiOuterClass.ListFavoritesRequest
import barkcloud.files.FilesApiOuterClass.ListTrashRequest
import barkcloud.files.FilesApiOuterClass.ListUserMediaRequest
import barkcloud.files.FilesApiOuterClass.MediaKind
import barkcloud.files.FilesApiOuterClass.MoveDirectoryRequest
import barkcloud.files.FilesApiOuterClass.MoveFileEntryRequest
import barkcloud.files.FilesApiOuterClass.RemoveFavoriteRequest
import barkcloud.files.FilesApiOuterClass.RenameDirectoryRequest
import barkcloud.files.FilesApiOuterClass.RenameFileEntryRequest
import barkcloud.files.FilesApiOuterClass.RestoreFromTrashRequest
import barkcloud.files.FilesApiOuterClass.SetDirectoryViewRequest
import com.google.protobuf.Empty
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.google.protobuf.Timestamp
import com.barkfluff.BarkCloud.net.FileTransferService

/**
 * Доступ к сервису Files: галерея (`ListUserMedia`), каталоги (`CloudApi`), корзина,
 * избранное и загрузка файлов (через [FileTransferService]).
 */
class CloudRepository(
    private val grpc: GrpcManager,
    val transfer: FileTransferService,
    private val listings: CloudListingCache? = null,
) {

    suspend fun search(
        query: String,
        pages: List<barkcloud.files.FilesApiOuterClass.SearchSectionPage>,
    ): List<barkcloud.files.FilesApiOuterClass.SearchSectionResult> =
        grpc.searchStub().search(
            barkcloud.files.FilesApiOuterClass.SearchRequest.newBuilder()
                .setQuery(query).addAllPages(pages).build(),
        ).sectionsList

    // MARK: Свойства файла, поиск и теги

    /** Метаданные (EXIF/ffprobe/Office); null, если для файла ничего не извлечено. */
    suspend fun fileMetadata(fileId: String): FileMetadataInfo? {
        val response = grpc.filesStub().getFileMetadata(
            GetFileMetadataRequest.newBuilder().setFileId(fileId).build(),
        )
        return if (response.hasMetadata) response.metadata else null
    }

    suspend fun fileSearchMetadata(fileId: String): FileSearchMetadata =
        grpc.searchStub().getFileSearchMetadata(
            GetFileSearchMetadataRequest.newBuilder().setFileId(fileId).build(),
        )

    /** Пустой [alias] удаляет алиас поиска. */
    suspend fun replaceFileSearchMetadata(fileId: String, alias: String, tags: List<String>): FileSearchMetadata =
        grpc.searchStub().replaceFileSearchMetadata(
            ReplaceFileSearchMetadataRequest.newBuilder()
                .setFileId(fileId)
                .setAlias(alias)
                .addAllTags(tags)
                .build(),
        )

    suspend fun listUserTags(): List<UserTagData> =
        grpc.searchStub().listUserTags(Empty.getDefaultInstance()).itemsList

    // MARK: Галерея

    suspend fun listUserMedia(
        kind: CloudMediaKind,
        limit: Int = 50,
        cursorCreatedAtMillis: Long? = null,
        cursorFileId: String = "",
        sort: CloudSort = CloudSort.GALLERY_DEFAULT,
        cursor: String = "",
    ): MediaPage {
        val req = ListUserMediaRequest.newBuilder()
            .setKind(if (kind == CloudMediaKind.VIDEO) MediaKind.MEDIA_KIND_VIDEO else MediaKind.MEDIA_KIND_PHOTO)
            .setLimit(limit)
            .setCursorFileId(cursorFileId)
            .setCursor(cursor)
        if (sort != CloudSort.GALLERY_DEFAULT) req.setSort(sort.field.proto).setSortDescending(sort.descending)
        if (cursorCreatedAtMillis != null) req.setCursorCreatedAt(cursorCreatedAtMillis.toTimestamp())
        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.MEDIA, null, request, ListUserMediaResponse::parseFrom, ListUserMediaResponse::without) {
            grpc.cloudStub().withDeadlineAfter(10, TimeUnit.SECONDS).listUserMedia(request)
        }
        return MediaPage(
            items = resp.itemsList.map {
                MediaAsset.from(it.file).copy(takenAtMillis = if (it.hasTakenAt()) it.takenAt.toEpochMillis() else null)
            },
            nextCursorCreatedAtMillis = if (resp.hasNextCursorCreatedAt()) resp.nextCursorCreatedAt.toEpochMillis() else null,
            nextCursorFileId = resp.nextCursorFileId,
            savedAtMillis = savedAtMillis,
            nextCursor = resp.nextCursor,
        )
    }

    suspend fun deleteUserMedia(fileId: String) {
        listings.applying(ListingChange.fileDeleted(entryId = null, fileId = fileId)) {
            grpc.cloudStub().deleteUserMedia(
                DeleteUserMediaRequest.newBuilder().setFileId(fileId).build(),
            )
        }
        CloudLibraryChanges.publish(CloudLibraryChange.FileDeleted(fileId))
    }

    /** Пакетная проверка наличия файлов в облаке по SHA256-хешам. хеш → есть ли в облаке. */
    suspend fun checkFileHashes(hashes: List<String>): Map<String, Boolean> =
        checkFileHashesDetailed(hashes).mapValues { it.value.exists }

    /**
     * Проверка с ID пригодных копий. Хеши нормализуются к нижнему регистру, запросы режутся по
     * [CHECK_HASHES_BATCH] (лимит сервера). Хеш, которого нет в ответе, в результате отсутствует
     * (состояние UNKNOWN у вызывающего, а не «нет в облаке»).
     */
    suspend fun checkFileHashesDetailed(hashes: List<String>): Map<String, HashPresence> =
        checkPresenceBatched(hashes) { chunk ->
            val resp = grpc.filesStub().checkFileHashes(
                CheckFileHashesRequest.newBuilder().addAllFileHashes(chunk).build(),
            )
            resp.resultsList.associate { row -> row.fileHash to HashPresence(row.exists, row.fileIdsList.sorted()) }
        }

    // MARK: Каталоги

    /**
     * Одна страница содержимого папки. `""` = корень. [useSavedView] применяет сохранённую сортировку папки;
     * следующие страницы продолжает [cursor] или, при порядке по имени, пара [cursorName] и [cursorEntryId].
     */
    suspend fun listDirectoryPage(
        directoryId: String,
        limit: Int = 50,
        cursorName: String? = null,
        cursorEntryId: String = "",
        cursor: String = "",
        useSavedView: Boolean = false,
    ): CloudDirectoryPage {
        val req = ListDirectoryRequest.newBuilder()
            .setDirectoryId(directoryId)
            .setLimit(limit)
            .setCursorEntryId(cursorEntryId)
            .setCursor(cursor)
            .setUseSavedView(useSavedView)
        if (!cursorName.isNullOrEmpty()) req.setCursorName(cursorName)

        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.DIRECTORY, directoryId, request, DirectoryListingDetailed::parseFrom, DirectoryListingDetailed::without) {
            grpc.cloudStub().withDeadlineAfter(10, TimeUnit.SECONDS).listDirectoryDetailed(request)
        }
        return CloudDirectoryPage(
            subdirs = resp.subdirsList.map { CloudDirectory.from(it) },
            files = resp.filesList.map { CloudFileEntry.from(it) },
            nextCursorName = resp.nextCursorName.takeIf { it.isNotEmpty() },
            nextCursorEntryId = resp.nextCursorEntryId,
            savedAtMillis = savedAtMillis,
            nextCursor = resp.nextCursor,
            view = if (resp.hasView()) FolderView.from(resp.view) else null,
        )
    }

    /**
     * Запоминает вид и сортировку папки на сервере. Сохранённые страницы сбрасывает только новый порядок
     * ([reordered]): при смене сетки и списка их состав остаётся верным.
     */
    suspend fun setDirectoryView(directoryId: String, view: FolderView, reordered: Boolean) {
        val request = SetDirectoryViewRequest.newBuilder().setDirectoryId(directoryId).setView(view.toProto()).build()
        val save = suspend { grpc.cloudStub().withDeadlineAfter(10, TimeUnit.SECONDS).setDirectoryView(request) }
        if (reordered) listings.applying(ListingChange.directoryViewChanged(directoryId)) { save() } else save()
    }

    /** Содержимое папки целиком для системных потребителей, которым нужен полный обход. */
    suspend fun listDirectory(directoryId: String): CloudListing {
        var cursorName: String? = null
        var cursorEntryId = ""
        var subdirs = emptyList<CloudDirectory>()
        val files = mutableListOf<CloudFileEntry>()

        do {
            val page = listDirectoryPage(
                directoryId = directoryId,
                limit = 200,
                cursorName = cursorName,
                cursorEntryId = cursorEntryId,
            )
            if (subdirs.isEmpty()) subdirs = page.subdirs
            files += page.files
            cursorName = page.nextCursorName
            cursorEntryId = page.nextCursorEntryId
        } while (page.hasMore)

        return CloudListing(subdirs = subdirs, files = files)
    }

    /** Хлебные крошки до папки (от корня, не включая саму папку). */
    suspend fun path(directoryId: String): List<PathCrumb> {
        val request = GetPathRequest.newBuilder().setDirectoryId(directoryId).build()
        val resp = listings.readPage(ListingGroup.PATHS, null, request, PathResponse::parseFrom) {
            grpc.cloudStub().withDeadlineAfter(10, TimeUnit.SECONDS).getPath(request)
        }
        return resp.value.segmentsList.map { PathCrumb(it.id, it.name) }
    }

    suspend fun createDirectory(parentId: String, name: String): CloudDirectory {
        val resp = listings.applying(ListingChange.directoryCreated(parentId)) {
            grpc.cloudStub().createDirectory(
                CreateDirectoryRequest.newBuilder().setParentId(parentId).setName(name).build()
            )
        }
        return CloudDirectory.from(resp)
    }

    suspend fun renameDirectory(directoryId: String, newName: String) {
        listings.applying(ListingChange.directoryMoved()) {
            grpc.cloudStub().renameDirectory(
                RenameDirectoryRequest.newBuilder().setDirectoryId(directoryId).setNewName(newName).build()
            )
        }
    }

    suspend fun moveDirectory(directoryId: String, newParentId: String) {
        listings.applying(ListingChange.directoryMoved()) {
            grpc.cloudStub().moveDirectory(
                MoveDirectoryRequest.newBuilder().setDirectoryId(directoryId).setNewParentId(newParentId).build()
            )
        }
    }

    suspend fun deleteDirectory(directoryId: String) {
        listings.applying(ListingChange.directoryDeleted()) {
            grpc.cloudStub().deleteDirectory(
                DeleteDirectoryRequest.newBuilder().setDirectoryId(directoryId).build()
            )
        }
        CloudLibraryChanges.publish(CloudLibraryChange.DirectoryDeleted(directoryId))
    }

    // MARK: Записи о файлах

    suspend fun attachFile(
        fileId: String,
        directoryId: String,
        name: String,
        routeByMediaKind: Boolean = false,
        uploadSessionId: String = "",
        isUploadRetry: Boolean = false,
    ) {
        listings.applying(ListingChange.fileAttached(directoryId.takeUnless { routeByMediaKind })) {
            grpc.cloudStub().attachFile(
                AttachFileRequest.newBuilder()
                    .setFileId(fileId)
                    .setDirectoryId(directoryId)
                    .setName(name)
                    .setRouteByMediaKind(routeByMediaKind)
                    .setUploadSessionId(uploadSessionId)
                    .setIsUploadRetry(isUploadRetry)
                    .build(),
            )
        }
    }

    /** [directoryId] — папка записи, если она известна. */
    suspend fun renameFileEntry(entryId: String, newName: String, directoryId: String? = null) {
        listings.applying(ListingChange.fileMoved(directoryId)) {
            grpc.cloudStub().renameFileEntry(
                RenameFileEntryRequest.newBuilder().setEntryId(entryId).setNewName(newName).build()
            )
        }
    }

    /** [sourceDirectoryId] — папка, из которой перемещается запись, если она известна. */
    suspend fun moveFileEntry(entryId: String, newDirectoryId: String, sourceDirectoryId: String? = null) {
        listings.applying(ListingChange.fileMoved(sourceDirectoryId, newDirectoryId)) {
            grpc.cloudStub().moveFileEntry(
                MoveFileEntryRequest.newBuilder().setEntryId(entryId).setNewDirectoryId(newDirectoryId).build()
            )
        }
    }

    /** [fileId] — файл записи, если он известен: по нему файл скрывается из остальных сохранённых списков. */
    suspend fun deleteFileEntry(entryId: String, fileId: String? = null) {
        listings.applying(ListingChange.fileDeleted(entryId, fileId)) {
            grpc.cloudStub().deleteFileEntry(
                DeleteFileEntryRequest.newBuilder().setEntryId(entryId).build()
            )
        }
        CloudLibraryChanges.publish(CloudLibraryChange.EntryDeleted(entryId, fileId))
    }

    // MARK: Корзина

    suspend fun listTrash(
        limit: Int = 50,
        cursorDeletedAt: Timestamp? = null,
        cursorEntryId: String = "",
    ): TrashPage {
        val req = ListTrashRequest.newBuilder().setLimit(limit).setCursorEntryId(cursorEntryId)
        if (cursorDeletedAt != null) req.setCursorDeletedAt(cursorDeletedAt)
        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.TRASH, null, request, ListTrashResponse::parseFrom) {
            grpc.cloudStub().withDeadlineAfter(10, TimeUnit.SECONDS).listTrash(request)
        }
        return TrashPage(
            items = resp.itemsList.map { TrashItem.from(it) },
            nextCursorDeletedAt = if (resp.hasNextCursorDeletedAt()) resp.nextCursorDeletedAt else null,
            nextCursorEntryId = resp.nextCursorEntryId,
            savedAtMillis = savedAtMillis,
        )
    }

    /** Число записей в корзине и ближайшая дата авто-удаления (для виджета корзины). */
    suspend fun trashSummary(): TrashSummary {
        val resp = grpc.cloudStub().getTrashSummary(GetTrashSummaryRequest.getDefaultInstance())
        return TrashSummary(
            count = resp.totalCount,
            oldestPurgeAtMillis = if (resp.hasOldestPurgeAt()) resp.oldestPurgeAt.toEpochMillis() else null,
        )
    }

    /** [fileId] — файл записи, если он известен. */
    suspend fun restoreFromTrash(entryId: String, fileId: String? = null) {
        listings.applying(ListingChange.restored(entryId, fileId)) {
            grpc.cloudStub().restoreFromTrash(
                RestoreFromTrashRequest.newBuilder().setEntryId(entryId).build()
            )
        }
    }

    suspend fun deleteFromTrash(entryId: String) {
        listings.applying(ListingChange.purged()) {
            grpc.cloudStub().deleteFromTrash(
                DeleteFromTrashRequest.newBuilder().setEntryId(entryId).build()
            )
        }
    }

    suspend fun emptyTrash() {
        listings.applying(ListingChange.purged()) {
            grpc.cloudStub().emptyTrash(EmptyTrashRequest.getDefaultInstance())
        }
    }

    // MARK: Избранное

    suspend fun createPhotoArchive(ids: List<String>): barkcloud.files.FilesApiOuterClass.CreateArchiveResponse {
        require(ids.size > 1)
        return listings.applying(ListingChange.archiveCreated()) {
            grpc.cloudStub().createArchive(barkcloud.files.FilesApiOuterClass.CreateArchiveRequest.newBuilder().addAllFileIds(ids.distinct()).build())
        }
    }

    suspend fun mediaFavorite(asset: MediaAsset): Boolean? {
        if (asset.origin != CloudMediaOrigin.OWN) return null
        val kind = when (asset.kind) {
            CloudMediaKind.PHOTO -> barkcloud.files.FilesApiOuterClass.SearchHitKind.SEARCH_HIT_KIND_PHOTO
            CloudMediaKind.VIDEO -> barkcloud.files.FilesApiOuterClass.SearchHitKind.SEARCH_HIT_KIND_VIDEO
            else -> return null
        }
        return try {
            val hit = grpc.searchStub().withDeadlineAfter(4, TimeUnit.SECONDS).resolveHit(
                barkcloud.files.FilesApiOuterClass.SearchHitReference.newBuilder().setId(asset.id).setKind(kind).build())
            hit.takeIf { it.fileId == asset.id && it.kind == kind }?.favorite
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel } catch (_: Exception) { null }
    }

    suspend fun addFavorite(fileId: String) {
        listings.applying(ListingChange.favorites()) {
            grpc.cloudStub().addFavorite(AddFavoriteRequest.newBuilder().setFileId(fileId).build())
        }
    }

    suspend fun removeFavorite(fileId: String) {
        listings.applying(ListingChange.favorites()) {
            grpc.cloudStub().removeFavorite(RemoveFavoriteRequest.newBuilder().setFileId(fileId).build())
        }
    }

    suspend fun listFavorites(
        limit: Int = 50,
        cursorFavoritedAtMillis: Long? = null,
        cursorFileId: String = "",
    ): FavoritesPage {
        val req = ListFavoritesRequest.newBuilder().setLimit(limit).setCursorFileId(cursorFileId)
        if (cursorFavoritedAtMillis != null) req.setCursorFavoritedAt(cursorFavoritedAtMillis.toTimestamp())
        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.FAVORITES, null, request, ListFavoritesResponse::parseFrom, ListFavoritesResponse::without) {
            grpc.cloudStub().withDeadlineAfter(10, TimeUnit.SECONDS).listFavorites(request)
        }
        return FavoritesPage(
            items = resp.itemsList.map { FavoriteItem.from(it) },
            nextCursorFavoritedAtMillis = if (resp.hasNextCursorFavoritedAt()) resp.nextCursorFavoritedAt.toEpochMillis() else null,
            nextCursorFileId = resp.nextCursorFileId,
            savedAtMillis = savedAtMillis,
        )
    }

    // MARK: Загрузка

    // Загрузка байтов идёт через очередь Upload 2.0 (data/upload), а не напрямую из репозитория.
}

private fun ListUserMediaResponse.without(hidden: Set<String>): ListUserMediaResponse =
    if (hidden.isEmpty()) this
    else toBuilder().clearItems().addAllItems(itemsList.filterNot { it.isHidden(hidden) }).build()

private fun DirectoryListingDetailed.without(hidden: Set<String>): DirectoryListingDetailed =
    if (hidden.isEmpty()) this
    else toBuilder().clearFiles().addAllFiles(filesList.filterNot { it.entry.id in hidden || it.entry.fileId in hidden }).build()

private fun ListFavoritesResponse.without(hidden: Set<String>): ListFavoritesResponse =
    if (hidden.isEmpty()) this
    else toBuilder().clearItems().addAllItems(itemsList.filterNot { it.file.id in hidden }).build()

/** Файл скрыт, если скрыт он сам или все его записи. */
internal fun UserImageItem.isHidden(hidden: Set<String>): Boolean =
    file.id in hidden || entryIdsCount > 0 && hidden.containsAll(entryIdsList)
