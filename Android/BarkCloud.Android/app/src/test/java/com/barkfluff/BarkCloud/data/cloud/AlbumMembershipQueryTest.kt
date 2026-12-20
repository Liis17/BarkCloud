package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.AlbumApiGrpcKt
import barkcloud.files.FilesApiOuterClass.*
import com.barkfluff.BarkCloud.grpc.GrpcManager
import io.grpc.Status
import io.mockk.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AlbumMembershipQueryTest {
    private val grpc = mockk<GrpcManager>()
    private val stub = mockk<AlbumApiGrpcKt.AlbumApiCoroutineStub>()
    private val repo = AlbumRepository(grpc)

    init {
        every { grpc.albumStub() } returns stub
        every { stub.withDeadlineAfter(any(), any()) } returns stub
    }

    @Test fun onlyAllSelectedAreLockedAcrossPages() = runTest {
        fun response(cursor: String, vararg links: Pair<String,String>) =
            ListFileAlbumMembershipsResponse.newBuilder().setNextPageToken(cursor).addAllMemberships(links.map {
                FileAlbumMembership.newBuilder().setFileId(it.first).setAlbumId(it.second).build()
            }).build()
        coEvery { stub.listFileAlbumMemberships(any(), any()) } coAnswers {
            if (firstArg<ListFileAlbumMembershipsRequest>().pageToken == "")
                response("next", "a" to "both", "a" to "one", "unexpected" to "one")
            else response("", "b" to "both", "b" to "not-visible")
        }
        assertEquals(setOf("both"), repo.lockedAlbums(listOf("a","a","b"), listOf("both","one","unknown")))
        coVerify(exactly = 2) { stub.listFileAlbumMemberships(any(), any()) }
    }

    @Test fun transientFailureDoesNotScanEveryAlbumOrLockAny() = runTest {
        coEvery { stub.listFileAlbumMemberships(any(), any()) } throws Status.UNAVAILABLE.asRuntimeException()
        assertTrue(repo.lockedAlbums(listOf("a"), listOf("album")).isEmpty())
        coVerify(exactly = 0) { stub.listAlbumItems(any(), any()) }
    }

    @Test fun unsupportedServerBoundedFallbackUsesOnlyPositiveLiveMatches() = runTest {
        coEvery { stub.listFileAlbumMemberships(any(), any()) } throws Status.UNIMPLEMENTED.asRuntimeException()
        coEvery { stub.listAlbumItems(any(), any()) } answers {
            ListAlbumItemsResponse.newBuilder().apply {
                if (firstArg<ListAlbumItemsRequest>().albumId == "0") {
                    addItems(AlbumItemEntry.newBuilder().setFile(UploadFileInfo.newBuilder().setId("a")))
                }
            }.build()
        }
        assertEquals(setOf("0"), repo.lockedAlbums(listOf("a"), (0..99).map(Int::toString)))
        coVerify(exactly = 8) { stub.listAlbumItems(any(), any()) }
    }
}
