package com.barkfluff.BarkCloud.data.offline

import barkcloud.files.AlbumApiGrpcKt
import barkcloud.files.CloudApiGrpcKt
import barkcloud.files.FilesApiGrpcKt
import barkcloud.files.FilesApiOuterClass.AlbumItemEntry
import barkcloud.files.FilesApiOuterClass.FileEntryInfo
import barkcloud.files.FilesApiOuterClass.GetFileMetadataResponse
import barkcloud.files.FilesApiOuterClass.ListAlbumItemsRequest
import barkcloud.files.FilesApiOuterClass.ListAlbumItemsResponse
import barkcloud.files.FilesApiOuterClass.ListTrashRequest
import barkcloud.files.FilesApiOuterClass.ListTrashResponse
import barkcloud.files.FilesApiOuterClass.TrashEntry
import barkcloud.files.FilesApiOuterClass.UploadFileInfo
import barkcloud.files.SearchApiGrpcKt
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.google.protobuf.Timestamp
import io.grpc.Status
import io.grpc.StatusException
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Пачка с одним временем переходит границу страницы. Постраничная выдача — как в `ListItemsPage` и `ListTrashedPage`. */
class OfflineCursorTest {
    private val time = Timestamp.newBuilder().setSeconds(1_700_000_000).setNanos(123_456_000).build()
    private val ids = (1..450).map { "%03d".format(it) }
    private val albumStub = mockk<AlbumApiGrpcKt.AlbumApiCoroutineStub>()
    private val cloudStub = mockk<CloudApiGrpcKt.CloudApiCoroutineStub>()
    private val filesStub = mockk<FilesApiGrpcKt.FilesApiCoroutineStub>()
    private val searchStub = mockk<SearchApiGrpcKt.SearchApiCoroutineStub>()
    private val grpc = mockk<GrpcManager> {
        every { albumStub() } returns albumStub
        every { cloudStub() } returns cloudStub
        every { filesStub() } returns filesStub
        every { searchStub() } returns searchStub
    }

    init {
        every { albumStub.withDeadlineAfter(any(), any()) } returns albumStub
        every { cloudStub.withDeadlineAfter(any(), any()) } returns cloudStub
        coEvery { albumStub.listAlbumItems(any(), any()) } answers {
            val request = firstArg<ListAlbumItemsRequest>()
            val (page, next) = page(request.limit, request.cursorAddedAt.takeIf { request.hasCursorAddedAt() }, request.cursorFileId)
            ListAlbumItemsResponse.newBuilder()
                .addAllItems(page.map { AlbumItemEntry.newBuilder().setFile(file(it)).build() })
                .apply { if (next != null) setNextCursorAddedAt(time).setNextCursorFileId(next) }
                .build()
        }
        coEvery { cloudStub.listTrash(any(), any()) } answers {
            val request = firstArg<ListTrashRequest>()
            val (page, next) = page(request.limit, request.cursorDeletedAt.takeIf { request.hasCursorDeletedAt() }, request.cursorEntryId)
            ListTrashResponse.newBuilder()
                .addAllItems(
                    page.map {
                        TrashEntry.newBuilder().setEntry(FileEntryInfo.newBuilder().setId(it).setFileId(it))
                            .setFile(file(it)).setDeletedAt(time).build()
                    },
                )
                .apply { if (next != null) setNextCursorDeletedAt(time).setNextCursorEntryId(next) }
                .build()
        }
        coEvery { filesStub.getFileMetadata(any(), any()) } returns GetFileMetadataResponse.getDefaultInstance()
        coEvery { searchStub.resolveHit(any(), any()) } throws StatusException(Status.NOT_FOUND)
    }

    private fun file(id: String) = UploadFileInfo.newBuilder().setId(id).setFileName("$id.jpg").setFileSize(3).build()

    private fun page(limit: Int, cursorAt: Timestamp?, cursorId: String): Pair<List<String>, String?> {
        val rest = ids.sortedDescending().filter { id ->
            cursorAt == null || compareValuesBy(time, cursorAt, { it.seconds }, { it.nanos }) < 0 || (time == cursorAt && id < cursorId)
        }
        return rest.take(limit) to rest.take(limit).lastOrNull()?.takeIf { rest.size > limit }
    }

    private fun TestScope.synchronizer(h: OfflineHarness) =
        OfflineSynchronizer(h.library, CloudOfflineRemote(grpc, mockk()), { h.scope }, { h.usableSpace }, { h.now })

    @Test
    fun `album keeps the whole batch added at once`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(ids)
        h.library.saveAlbum("album", "album")
        h.sync()

        synchronizer(h).sync(manualOnly = false, lastAttempt = false) {}

        assertEquals(ids.toSet(), h.content("album"))
        assertEquals(ids.toSet(), h.savedFileIds())
    }

    @Test
    fun `album screen reads the whole batch page by page`() = runTest {
        val albums = AlbumRepository(grpc)
        val seen = mutableListOf<String>()
        var page = albums.listItems("album", limit = 60)
        seen += page.items.map { it.id }
        while (page.hasMore) {
            page = albums.listItems("album", limit = 60, cursorAddedAt = page.nextCursorAddedAt, cursorFileId = page.nextCursorFileId)
            seen += page.items.map { it.id }
        }

        assertEquals(ids.sortedDescending(), seen)
    }

    @Test
    fun `check sees the whole batch deleted at once`() = runTest {
        val h = harness()
        h.now = time.seconds * 1000 - 60_000
        h.library.saveFiles(ids.map { asset(it) to it })
        h.sync()
        h.now += 24 * 60 * 60 * 1000L

        synchronizer(h).sync(manualOnly = false, lastAttempt = false) {}

        assertTrue("Осталось ${h.roots().size}", h.roots().isEmpty())
    }
}
