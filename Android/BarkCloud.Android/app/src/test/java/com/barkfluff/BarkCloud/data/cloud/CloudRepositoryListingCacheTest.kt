package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.CloudApiGrpcKt
import barkcloud.files.FilesApiOuterClass.CloudEmpty
import barkcloud.files.FilesApiOuterClass.ListTrashResponse
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.barkfluff.BarkCloud.net.FileTransferService
import coil3.disk.DiskCache
import io.grpc.Status
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CloudRepositoryListingCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `restore invalidates the persisted trash listing`() = runTest {
        assertMutationInvalidatesPersistedPages { fixture ->
            coEvery { fixture.stub.restoreFromTrash(any(), any()) } returns CloudEmpty.getDefaultInstance()
            fixture.repository.restoreFromTrash("entry")
        }
    }

    @Test
    fun `delete from trash invalidates the persisted listing`() = runTest {
        assertMutationInvalidatesPersistedPages { fixture ->
            coEvery { fixture.stub.deleteFromTrash(any(), any()) } returns CloudEmpty.getDefaultInstance()
            fixture.repository.deleteFromTrash("entry")
        }
    }

    @Test
    fun `empty trash invalidates the persisted listing`() = runTest {
        assertMutationInvalidatesPersistedPages { fixture ->
            coEvery { fixture.stub.emptyTrash(any(), any()) } returns CloudEmpty.getDefaultInstance()
            fixture.repository.emptyTrash()
        }
    }

    @Test
    fun `late listing response cannot repopulate cache after a successful mutation`() = runTest {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<ListTrashResponse>()
        val fixture = repository()
        try {
            coEvery { fixture.stub.listTrash(any(), any()) } coAnswers {
                started.complete(Unit)
                response.await()
            }
            val listing = async { fixture.repository.listTrash() }
            started.await()

            coEvery { fixture.stub.restoreFromTrash(any(), any()) } returns CloudEmpty.getDefaultInstance()
            fixture.repository.restoreFromTrash("entry")
            response.complete(ListTrashResponse.newBuilder().setNextCursorEntryId("late").build())
            listing.await()
            fixture.setOnline(false)
            val reopened = fixture.reopen()

            val error = runCatching { reopened.listTrash() }.exceptionOrNull()

            assertNotNull(error)
            assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(error).code)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `confirmed restore clears persisted pages when caller is cancelled`() = runTest {
        val fixture = repository()
        try {
            coEvery { fixture.stub.listTrash(any(), any()) } returns
                ListTrashResponse.newBuilder().setNextCursorEntryId("cached").build()
            fixture.repository.listTrash()

            lateinit var mutation: Job
            coEvery { fixture.stub.restoreFromTrash(any(), any()) } coAnswers {
                mutation.cancel()
                CloudEmpty.getDefaultInstance()
            }
            mutation = launch { fixture.repository.restoreFromTrash("entry") }
            mutation.join()

            fixture.setOnline(false)
            val reopened = fixture.reopen()
            val error = runCatching { reopened.listTrash() }.exceptionOrNull()

            assertNotNull(error)
            assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(error).code)
        } finally {
            fixture.close()
        }
    }

    private fun repository(): CacheFixture {
        val directory = temp.newFolder().toOkioPath()
        val journal = File(temp.newFolder(), "journal")
        var online = true
        var disk: DiskCache? = null
        val stub = mockk<CloudApiGrpcKt.CloudApiCoroutineStub>()
        every { stub.withDeadlineAfter(any(), any()) } returns stub
        val grpc = mockk<GrpcManager> { every { cloudStub() } returns stub }
        val transfer = mockk<FileTransferService>(relaxed = true)
        fun openRepository(): CloudRepository {
            val openedDisk = DiskCache.Builder().directory(directory).maxSizeBytes(1024 * 1024L).build()
            disk = openedDisk
            val cache = CloudListingCache(openedDisk, journal, { CacheScope("server", "session") }, { online })
            return CloudRepository(grpc, transfer, cache)
        }
        val repository = openRepository()
        return CacheFixture(
            repository = repository,
            stub = stub,
            setOnline = { online = it },
            reopen = {
                disk?.shutdown()
                openRepository()
            },
            close = { disk?.shutdown() },
        )
    }

    private suspend fun assertMutationInvalidatesPersistedPages(
        mutate: suspend (CacheFixture) -> Unit,
    ) {
        val fixture = repository()
        try {
            coEvery { fixture.stub.listTrash(any(), any()) } returns
                ListTrashResponse.newBuilder().setNextCursorEntryId("cached").build()
            fixture.repository.listTrash()
            mutate(fixture)
            fixture.setOnline(false)
            val reopened = fixture.reopen()

            val error = runCatching { reopened.listTrash() }.exceptionOrNull()

            assertNotNull(error)
            assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(error).code)
        } finally {
            fixture.close()
        }
    }

    private data class CacheFixture(
        val repository: CloudRepository,
        val stub: CloudApiGrpcKt.CloudApiCoroutineStub,
        val setOnline: (Boolean) -> Unit,
        val reopen: () -> CloudRepository,
        val close: () -> Unit,
    )
}
