package com.barkfluff.BarkCloud.data.cache

import barkcloud.files.FilesApiOuterClass.ListUserMediaRequest
import barkcloud.files.FilesApiOuterClass.ListUserMediaResponse
import coil3.disk.DiskCache
import io.grpc.Status
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudListingCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun storedPageSurvivesRestartAndUsesTheSameServerSessionAndCursor() = runTest {
        val directory = temp.newFolder().toOkioPath()
        fun openDisk() = DiskCache.Builder().directory(directory).maxSizeBytes(1024 * 1024L).build()

        var scope = CacheScope("server", "session")
        val first = ListUserMediaRequest.newBuilder().setLimit(60).build()
        val second = first.toBuilder().setCursorFileId("file-1").build()
        val firstPage = ListUserMediaResponse.newBuilder().setNextCursorFileId("file-1").build()
        val secondPage = ListUserMediaResponse.newBuilder().setNextCursorFileId("file-2").build()
        val parse: (ByteArray) -> ListUserMediaResponse = ListUserMediaResponse::parseFrom
        val disk = openDisk()
        try {
            val online = CloudListingCache(disk, { scope }, { true })
            online.read(first, parse) { firstPage }
            online.read(second, parse) { secondPage }
        } finally {
            disk.shutdown()
        }

        val reopened = openDisk()
        try {
            val offline = CloudListingCache(reopened, { scope }, { false })
            assertEquals(firstPage, offline.read(first, parse) { error("Offline fetch") })
            assertEquals(secondPage, offline.read(second, parse) { error("Offline fetch") })

            val online = CloudListingCache(reopened, { scope }, { true })
            val rejected = runCatching {
                online.read(first, parse) { throw Status.PERMISSION_DENIED.asRuntimeException() }
            }
            assertEquals(Status.Code.PERMISSION_DENIED, Status.fromThrowable(rejected.exceptionOrNull()).code)

            scope = scope.copy(accountId = "another-session")
            val otherSession = runCatching { offline.read(first, parse) { error("Offline fetch") } }
            assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(otherSession.exceptionOrNull()).code)
        } finally {
            reopened.shutdown()
        }
    }
}
