package com.barkfluff.BarkCloud.data.offline

import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRemoteTest {
    private fun failure(status: Status, code: String? = null) = StatusException(
        status,
        Metadata().apply { code?.let { put(Metadata.Key.of("x-error-code", Metadata.ASCII_STRING_MARSHALLER), it) } },
    )

    @Test
    fun `only the server's own code confirms that the source is gone`() = runTest {
        suspend fun isMissing(error: Exception) =
            runCatching { orMissing(ALBUM_NOT_FOUND) { throw error } }.exceptionOrNull() is OfflineSourceMissingException

        assertTrue(isMissing(failure(Status.FAILED_PRECONDITION, ALBUM_NOT_FOUND.lowercase())))
        assertFalse(isMissing(failure(Status.FAILED_PRECONDITION, ACCESS_DENIED)))
        assertFalse(isMissing(failure(Status.PERMISSION_DENIED)))
        assertFalse(isMissing(failure(Status.NOT_FOUND)))
        assertFalse(isMissing(failure(Status.UNAVAILABLE)))
    }
}
