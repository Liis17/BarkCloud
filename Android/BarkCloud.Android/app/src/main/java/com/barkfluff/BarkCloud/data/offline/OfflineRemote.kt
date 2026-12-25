package com.barkfluff.BarkCloud.data.offline

import barkcloud.files.FilesApiOuterClass.SearchHitKind
import barkcloud.files.FilesApiOuterClass.SearchHitReference
import com.barkfluff.BarkCloud.data.cloud.AlbumItemsPage
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.data.cloud.CloudDirectoryPage
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.TrashPage
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.barkfluff.BarkCloud.grpc.errorCode
import com.barkfluff.BarkCloud.grpc.grpcFailureOrNull
import com.barkfluff.BarkCloud.net.FileTransferService
import com.google.protobuf.Timestamp
import io.grpc.Status

/** Сервер подтвердил, что папки или альбома больше нет. */
class OfflineSourceMissingException(cause: Throwable) : Exception(cause)

/** Что обновлению нужно от облака. Только чтение: облачные файлы оно не меняет. */
interface OfflineRemote {
    /** @throws OfflineSourceMissingException если папки больше нет */
    suspend fun directoryPage(directoryId: String, cursorName: String?, cursorEntryId: String): CloudDirectoryPage

    /** @throws OfflineSourceMissingException если альбома больше нет */
    suspend fun albumPage(albumId: String, cursorAddedAt: Timestamp?, cursorFileId: String): AlbumItemsPage

    suspend fun trashPage(cursorDeletedAt: Timestamp?, cursorEntryId: String): TrashPage

    /** false — сервер прямо ответил, что файла нет или доступа к нему нет. Любая другая ошибка пробрасывается. */
    suspend fun isFileAvailable(fileId: String): Boolean

    /** Есть ли у файла живая запись вне корзины. */
    suspend fun hasLiveEntry(fileId: String, kind: CloudMediaKind): Boolean
}

/** Репозитории созданы без кеша списков: обход видит только ответы сервера. */
class CloudOfflineRemote(private val grpc: GrpcManager, transfer: FileTransferService) : OfflineRemote {
    private val cloud = CloudRepository(grpc, transfer)
    private val albums = AlbumRepository(grpc)

    override suspend fun directoryPage(directoryId: String, cursorName: String?, cursorEntryId: String) =
        orMissing(DIRECTORY_NOT_FOUND) { cloud.listDirectoryPage(directoryId, PAGE_SIZE, cursorName, cursorEntryId) }

    override suspend fun albumPage(albumId: String, cursorAddedAt: Timestamp?, cursorFileId: String) =
        orMissing(ALBUM_NOT_FOUND) {
            albums.listItems(albumId, limit = PAGE_SIZE, cursorAddedAt = cursorAddedAt, cursorFileId = cursorFileId)
        }

    override suspend fun trashPage(cursorDeletedAt: Timestamp?, cursorEntryId: String) =
        cloud.listTrash(PAGE_SIZE, cursorDeletedAt, cursorEntryId)

    override suspend fun isFileAvailable(fileId: String): Boolean = try {
        cloud.fileMetadata(fileId)
        true
    } catch (error: Exception) {
        if (error.hasErrorCode(FILE_NOT_FOUND) || error.hasErrorCode(ACCESS_DENIED)) false else throw error
    }

    override suspend fun hasLiveEntry(fileId: String, kind: CloudMediaKind): Boolean = try {
        val hitKind = when (kind) {
            CloudMediaKind.PHOTO -> SearchHitKind.SEARCH_HIT_KIND_PHOTO
            CloudMediaKind.VIDEO -> SearchHitKind.SEARCH_HIT_KIND_VIDEO
            CloudMediaKind.AUDIO -> SearchHitKind.SEARCH_HIT_KIND_TRACK
            else -> SearchHitKind.SEARCH_HIT_KIND_FILE
        }
        grpc.searchStub().resolveHit(SearchHitReference.newBuilder().setId(fileId).setKind(hitKind).build())
        true
    } catch (error: Exception) {
        if (error.grpcFailureOrNull()?.status?.code == Status.Code.NOT_FOUND) false else throw error
    }

    private companion object {
        const val PAGE_SIZE = 200
    }
}

internal const val FILE_NOT_FOUND = "91E25C73-FC80-43C1-893D-F26F39726F03"
internal const val DIRECTORY_NOT_FOUND = "B86C8B6E-2A12-44E1-9B6B-1AE0F1C0E1AE"
internal const val ALBUM_NOT_FOUND = "C2D4E6F8-1A3B-45C7-89D0-2E4F6A8B0C1D"
internal const val ACCESS_DENIED = "D4F1E2A8-9C5B-4A77-83BB-5E6F7A8B9C01"

// Только доменный код: общий статус gRPC может прийти и от прокси перед сервером.
internal fun Throwable.hasErrorCode(code: String): Boolean =
    grpcFailureOrNull()?.errorCode()?.equals(code, ignoreCase = true) == true

internal suspend fun <T> orMissing(missingCode: String, call: suspend () -> T): T = try {
    call()
} catch (error: Exception) {
    if (error.hasErrorCode(missingCode)) throw OfflineSourceMissingException(error)
    throw error
}
