package com.barkfluff.BarkCloud.ui.common

import com.barkfluff.BarkCloud.R
import io.grpc.Metadata
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudErrorsTest {
    @Test
    fun `grpc status maps to stable localized resources without exposing descriptions`() {
        val privateDescription = Status.PERMISSION_DENIED.withDescription("internal detail").asRuntimeException()
        val offline = Status.UNAVAILABLE.asRuntimeException()
        val generic = IllegalStateException("private detail")

        assertEquals(R.string.cloud_error_access_denied, cloudErrorMessageRes(privateDescription))
        assertEquals(R.string.cloud_error_no_network, cloudErrorMessageRes(offline, hasNetwork = false))
        assertEquals(R.string.cloud_error_server_unavailable, cloudErrorMessageRes(offline, hasNetwork = true))
        assertEquals(R.string.cloud_error_generic, cloudErrorMessageRes(generic))
    }

    @Test
    fun `resource exhausted is a server limit and only explicit quota domain code means storage quota`() {
        val resourceExhausted = Status.RESOURCE_EXHAUSTED.asRuntimeException()
        val quotaTrailers = Metadata().apply {
            put(Metadata.Key.of("x-error-code", Metadata.ASCII_STRING_MARSHALLER), "64E94D14-CA45-4827-876C-701FE21986B2")
        }
        val quota = Status.RESOURCE_EXHAUSTED.asRuntimeException(quotaTrailers)

        assertEquals(R.string.cloud_error_server_limit, cloudErrorMessageRes(resourceExhausted))
        assertEquals(R.string.cloud_error_quota, cloudErrorMessageRes(quota))
    }

    @Test
    fun `only known network failures qualify for retaining best effort data`() {
        assertTrue(Status.UNAVAILABLE.asRuntimeException().isTransientCloudFailure())
        assertTrue(Status.DEADLINE_EXCEEDED.asException().isTransientCloudFailure())
        assertFalse(Status.PERMISSION_DENIED.asRuntimeException().isTransientCloudFailure())
        assertTrue(Status.NOT_FOUND.asRuntimeException().isAccessDeniedOrMissing())
    }

    @Test
    fun `nested helper rethrows coroutine cancellation`() = runTest {
        val cancelled = runCatching {
            runCatchingNonCancellation<Unit> { throw CancellationException("cancel") }
        }.exceptionOrNull()

        assertTrue(cancelled is CancellationException)
    }

}
