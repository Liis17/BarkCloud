package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.FilesApiOuterClass.ListAlbumsResponse
import barkcloud.files.FilesApiOuterClass.ListAlbumItemsResponse
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.cache.ListingChange
import com.barkfluff.BarkCloud.data.cache.ListingGroup
import com.barkfluff.BarkCloud.data.cache.applying
import com.barkfluff.BarkCloud.data.cache.readPage
import java.util.concurrent.TimeUnit

import barkcloud.files.FilesApiOuterClass.AddItemsToAlbumRequest
import barkcloud.files.FilesApiOuterClass.CreateAlbumRequest
import barkcloud.files.FilesApiOuterClass.DeleteAlbumRequest
import barkcloud.files.FilesApiOuterClass.ListAlbumItemsRequest
import barkcloud.files.FilesApiOuterClass.ListAlbumsRequest
import barkcloud.files.FilesApiOuterClass.MediaKind
import barkcloud.files.FilesApiOuterClass.RemoveItemsFromAlbumRequest
import barkcloud.files.FilesApiOuterClass.UpdateAlbumRequest
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.google.protobuf.Timestamp

/** Страница содержимого альбома с курсором пагинации. */
data class AlbumItemsPage(
    val items: List<MediaAsset>,
    /** Точное значение сервера: у файлов, добавленных пачкой, время одно, и после округления остаток пачки терялся бы. */
    val nextCursorAddedAt: Timestamp?,
    val nextCursorFileId: String,
    /** Время сохранения, если страница показана из кеша. */
    val savedAtMillis: Long? = null,
) {
    val hasMore: Boolean get() = nextCursorAddedAt != null
}

/** Доступ к сервису альбомов (`AlbumApi`). */
class AlbumRepository(
    private val grpc: GrpcManager,
    private val listings: CloudListingCache? = null,
) {

    /** Only positive server-confirmed matches disable a choice. Never turn an error into membership. */
    internal suspend fun lockedAlbums(fileIds: Collection<String>, albumIds: Collection<String>): Set<String> {
        val wanted = fileIds.distinct()
        if (wanted.isEmpty() || albumIds.isEmpty()) return emptySet()
        val candidates = albumIds.toHashSet()
        val matches = mutableMapOf<String, MutableSet<String>>()
        val stub = grpc.albumStub().withDeadlineAfter(12, TimeUnit.SECONDS)
        try {
            for (chunk in wanted.chunked(200)) {
                val tokens = mutableSetOf<String>()
                var cursor = ""
                do {
                    if (!tokens.add(cursor)) return emptySet()
                    val page = stub.listFileAlbumMemberships(barkcloud.files.FilesApiOuterClass.ListFileAlbumMembershipsRequest
                        .newBuilder().addAllFileIds(chunk).setPageToken(cursor).build())
                    for (row in page.membershipsList) if (row.fileId in chunk && row.albumId in candidates) {
                        matches.getOrPut(row.albumId) { mutableSetOf() }.add(row.fileId)
                    }
                    cursor = page.nextPageToken
                } while (cursor.isNotEmpty())
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (error: Exception) {
            if (io.grpc.Status.fromThrowable(error).code != io.grpc.Status.Code.UNIMPLEMENTED) return emptySet()
            // Older server: bounded, live reads (not a stale listing cache). Unscanned remains selectable.
            matches.clear()
            if (wanted.size > 100) return emptySet()
            val legacy = grpc.albumStub().withDeadlineAfter(3, TimeUnit.SECONDS)
            try {
                for (album in albumIds.take(8)) {
                    val req = ListAlbumItemsRequest.newBuilder().setAlbumId(album).setLimit(50)
                    for (i in 0 until 2) {
                        val page = legacy.listAlbumItems(req.build())
                        val found = matches.getOrPut(album) { mutableSetOf() }
                        page.itemsList.forEach { if (it.file.id in wanted) found.add(it.file.id) }
                        if (found.size == wanted.size || !page.hasNextCursorAddedAt()) break
                        req.setCursorAddedAt(page.nextCursorAddedAt).setCursorFileId(page.nextCursorFileId)
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel } catch (_: Exception) { /* positives only */ }
        }
        return matches.filterValues { it.size == wanted.size }.keys.toSet()
    }

    suspend fun listAlbums(
        limit: Int = 50,
        cursorUpdatedAtMillis: Long? = null,
        cursorAlbumId: String = "",
    ): AlbumPage {
        val req = ListAlbumsRequest.newBuilder().setLimit(limit).setCursorAlbumId(cursorAlbumId)
        if (cursorUpdatedAtMillis != null) req.setCursorUpdatedAt(cursorUpdatedAtMillis.toTimestamp())
        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.ALBUMS, null, request, ListAlbumsResponse::parseFrom) {
            grpc.albumStub().withDeadlineAfter(10, TimeUnit.SECONDS).listAlbums(request)
        }
        return AlbumPage(
            albums = resp.albumsList.map { AlbumCard.from(it) },
            nextCursorUpdatedAtMillis = if (resp.hasNextCursorUpdatedAt()) resp.nextCursorUpdatedAt.toEpochMillis() else null,
            nextCursorAlbumId = resp.nextCursorAlbumId,
            savedAtMillis = savedAtMillis,
        )
    }

    suspend fun listItems(
        albumId: String,
        kindFilter: CloudMediaKind? = null,
        limit: Int = 50,
        cursorAddedAt: Timestamp? = null,
        cursorFileId: String = "",
    ): AlbumItemsPage {
        val req = ListAlbumItemsRequest.newBuilder()
            .setAlbumId(albumId)
            .setLimit(limit)
            .setCursorFileId(cursorFileId)
        if (cursorAddedAt != null) req.setCursorAddedAt(cursorAddedAt)
        when (kindFilter) {
            CloudMediaKind.VIDEO -> req.setKindFilter(MediaKind.MEDIA_KIND_VIDEO)
            CloudMediaKind.PHOTO -> req.setKindFilter(MediaKind.MEDIA_KIND_PHOTO)
            else -> Unit
        }
        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.ALBUM, albumId, request, ListAlbumItemsResponse::parseFrom, ListAlbumItemsResponse::without) {
            grpc.albumStub().withDeadlineAfter(10, TimeUnit.SECONDS).listAlbumItems(request)
        }
        return AlbumItemsPage(
            items = resp.itemsList.map { MediaAsset.from(it.file) },
            nextCursorAddedAt = if (resp.hasNextCursorAddedAt()) resp.nextCursorAddedAt else null,
            nextCursorFileId = resp.nextCursorFileId,
            savedAtMillis = savedAtMillis,
        )
    }

    suspend fun createAlbum(name: String, description: String = ""): AlbumCard {
        val resp = listings.applying(ListingChange.album()) {
            grpc.albumStub().createAlbum(
                CreateAlbumRequest.newBuilder().setName(name).setDescription(description).build()
            )
        }
        return AlbumCard.from(resp)
    }

    suspend fun updateAlbum(
        albumId: String,
        name: String? = null,
        description: String? = null,
        coverFileId: String? = null,
    ): AlbumCard {
        val req = UpdateAlbumRequest.newBuilder().setAlbumId(albumId)
        if (name != null) req.setName(name)
        if (description != null) req.setDescription(description)
        if (coverFileId != null) req.setCoverFileId(coverFileId)
        val album = listings.applying(ListingChange.album(albumId)) {
            grpc.albumStub().updateAlbum(req.build())
        }
        return AlbumCard.from(album)
    }

    suspend fun deleteAlbum(albumId: String) {
        listings.applying(ListingChange.album(albumId)) {
            grpc.albumStub().deleteAlbum(DeleteAlbumRequest.newBuilder().setAlbumId(albumId).build())
        }
    }

    suspend fun addItems(albumId: String, fileIds: List<String>) {
        listings.applying(ListingChange.album(albumId)) {
            grpc.albumStub().addItemsToAlbum(
                AddItemsToAlbumRequest.newBuilder().setAlbumId(albumId).addAllFileIds(fileIds).build()
            )
        }
    }

    suspend fun removeItems(albumId: String, fileIds: List<String>) {
        listings.applying(ListingChange.album(albumId)) {
            grpc.albumStub().removeItemsFromAlbum(
                RemoveItemsFromAlbumRequest.newBuilder().setAlbumId(albumId).addAllFileIds(fileIds).build()
            )
        }
    }
}

private fun ListAlbumItemsResponse.without(hidden: Set<String>): ListAlbumItemsResponse =
    if (hidden.isEmpty()) this
    else toBuilder().clearItems().addAllItems(itemsList.filterNot { it.file.id in hidden }).build()
