package com.barkfluff.BarkCloud.data.cache

import barkcloud.files.FilesApiOuterClass.ListUserMediaRequest
import barkcloud.files.FilesApiOuterClass.ListUserMediaResponse
import coil3.disk.DiskCache
import io.grpc.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CloudListingCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun storedPageSurvivesRestartAndUsesTheSameServerSessionAndCursor() = runTest {
        val directory = temp.newFolder().toOkioPath()
        val journal = File(temp.newFolder(), "journal")
        suspend fun CloudListingCache.media(
            request: ListUserMediaRequest,
            fetch: suspend () -> ListUserMediaResponse,
        ) = read(ListingGroup.MEDIA, null, request, ListUserMediaResponse::parseFrom, { page, _ -> page }, fetch).value
        fun openDisk() = DiskCache.Builder().directory(directory).maxSizeBytes(1024 * 1024L).build()

        var scope = CacheScope("server", "session")
        val first = ListUserMediaRequest.newBuilder().setLimit(60).build()
        val second = first.toBuilder().setCursorFileId("file-1").build()
        val firstPage = ListUserMediaResponse.newBuilder().setNextCursorFileId("file-1").build()
        val secondPage = ListUserMediaResponse.newBuilder().setNextCursorFileId("file-2").build()
        val disk = openDisk()
        try {
            val online = CloudListingCache(disk, journal, { scope }, { true })
            online.media(first) { firstPage }
            online.media(second) { secondPage }
        } finally {
            disk.shutdown()
        }

        val reopened = openDisk()
        try {
            val offline = CloudListingCache(reopened, journal, { scope }, { false })
            assertEquals(firstPage, offline.media(first) { error("Offline fetch") })
            assertEquals(secondPage, offline.media(second) { error("Offline fetch") })

            val online = CloudListingCache(reopened, journal, { scope }, { true })
            val rejected = runCatching {
                online.media(first) { throw Status.PERMISSION_DENIED.asRuntimeException() }
            }
            assertEquals(Status.Code.PERMISSION_DENIED, Status.fromThrowable(rejected.exceptionOrNull()).code)

            scope = scope.copy(accountId = "another-session")
            val otherSession = runCatching { offline.media(first) { error("Offline fetch") } }
            assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(otherSession.exceptionOrNull()).code)
        } finally {
            reopened.shutdown()
        }
    }

    /** Выход очищает кеш через runBlocking на главном потоке, где ещё идёт другое обращение к кешу. */
    @Test
    fun blockingClearOnTheMainThreadDoesNotWaitForACoroutineOfThatThread() {
        val disk = DiskCache.Builder().directory(temp.newFolder().toOkioPath()).maxSizeBytes(1024 * 1024L).build()
        val cache = CloudListingCache(disk, File(temp.newFolder(), "journal"), { null }, { true })
        val main = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        try {
            main.submit {
                CoroutineScope(main.asCoroutineDispatcher()).launch(start = CoroutineStart.UNDISPATCHED) { cache.sizeBytes() }
                runBlocking { cache.clear() }
            }.get(10, TimeUnit.SECONDS)
        } finally {
            main.shutdownNow()
            disk.shutdown()
        }
    }
}
