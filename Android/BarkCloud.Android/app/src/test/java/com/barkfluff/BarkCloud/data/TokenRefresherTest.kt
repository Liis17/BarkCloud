package com.barkfluff.BarkCloud.data

import io.grpc.Metadata
import io.grpc.Status
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TokenRefresherTest {

    @Test
    fun `expired access token is refreshed once for concurrent callers`() = runTest {
        val session = mockk<GlobalParam>()
        var access = "expired"
        var expiresAt = 0L
        every { session.accessToken } answers { access }
        every { session.accessTokenExpiresAt } answers { expiresAt }
        every { session.refreshToken } returns "refresh"
        every { session.saveRefreshedAccessToken(any(), any()) } answers {
            access = firstArg()
            expiresAt = secondArg()
            Unit
        }

        val calls = AtomicInteger(0)
        val refresher = TokenRefresher(session) {
            calls.incrementAndGet()
            delay(20)
            TokenRefresher.RefreshedAccessToken("fresh", Long.MAX_VALUE)
        }

        val values = listOf(
            async { refresher.validAccessToken() },
            async { refresher.validAccessToken() },
            async { refresher.validAccessToken() },
        ).awaitAll()

        assertEquals(listOf("fresh", "fresh", "fresh"), values)
        assertEquals(1, calls.get())
    }

    @Test
    fun `server rejection expires the rejected token unless it was just refreshed`() = runTest {
        val session = mockk<GlobalParam>()
        every { session.accessToken } returns "expired"
        every { session.accessTokenExpiresAt } returns 0L
        every { session.refreshToken } returns "refresh"
        every { session.saveRefreshedAccessToken(any(), any()) } just runs
        every { session.expireAccessToken(any()) } just runs
        val refresher = TokenRefresher(session) { TokenRefresher.RefreshedAccessToken("fresh", Long.MAX_VALUE) }

        refresher.invalidate("old", nowMillis = 100_000L)
        verify(exactly = 1) { session.expireAccessToken("old") }

        refresher.validAccessToken()
        val now = System.currentTimeMillis()
        refresher.invalidate("fresh", nowMillis = now)
        verify(exactly = 0) { session.expireAccessToken("fresh") }

        refresher.invalidate("fresh", nowMillis = now + 31_000L)
        verify(exactly = 1) { session.expireAccessToken("fresh") }
    }

    @Test
    fun `invalid refresh clears the local session`() = runTest {
        val session = mockk<GlobalParam>()
        every { session.accessToken } returns "expired"
        every { session.accessTokenExpiresAt } returns 0L
        every { session.refreshToken } returns "refresh"
        every { session.clearSession() } just runs
        val trailers = Metadata().apply {
            put(Metadata.Key.of("x-error-code", Metadata.ASCII_STRING_MARSHALLER), "7E6A31C5-3C4D-412E-87BC-0A387617A5D3")
        }
        val refresher = TokenRefresher(session) {
            throw Status.FAILED_PRECONDITION.asException(trailers)
        }

        val result = runCatching { refresher.validAccessToken() }

        assertTrue(result.isFailure)
        verify { session.clearSession() }
    }

    @Test
    fun `unavailable server preserves the local session`() = runTest {
        val session = mockk<GlobalParam>()
        every { session.accessToken } returns "expired"
        every { session.accessTokenExpiresAt } returns 0L
        every { session.refreshToken } returns "refresh"
        val refresher = TokenRefresher(session) { throw Status.UNAVAILABLE.asException() }

        val result = runCatching { refresher.validAccessToken() }

        assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(result.exceptionOrNull()).code)
        verify(exactly = 0) { session.clearSession() }
    }

    @Test
    fun `cancelled waiter does not cancel the shared refresh`() = runTest {
        val session = mockk<GlobalParam>()
        every { session.accessToken } returns "expired"
        every { session.accessTokenExpiresAt } returns 0L
        every { session.refreshToken } returns "refresh"
        every { session.saveRefreshedAccessToken(any(), any()) } just runs
        val calls = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val refresher = TokenRefresher(session) {
            calls.incrementAndGet()
            started.complete(Unit)
            gate.await()
            TokenRefresher.RefreshedAccessToken("fresh", Long.MAX_VALUE)
        }

        val impatient = async { refresher.validAccessToken() }
        started.await()
        val patient = async { refresher.validAccessToken() }
        testScheduler.runCurrent()
        impatient.cancelAndJoin()
        gate.complete(Unit)

        assertEquals("fresh", patient.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun `refresh finished after sign-in to another session does not touch it`() = runTest {
        val session = mockk<GlobalParam>()
        var refreshToken = "old"
        every { session.accessToken } returns "expired"
        every { session.accessTokenExpiresAt } returns 0L
        every { session.refreshToken } answers { refreshToken }
        val refresher = TokenRefresher(session) {
            refreshToken = "new"
            throw Status.UNAUTHENTICATED.asException()
        }

        assertTrue(runCatching { refresher.validAccessToken() }.isFailure)
        verify(exactly = 0) { session.clearSession() }
    }

    @Test
    fun `token refreshed for a finished session is not saved into the next one`() = runTest {
        val session = mockk<GlobalParam>()
        var refreshToken: String? = "old"
        var access: String? = "expired"
        var expiresAt = 0L
        every { session.accessToken } answers { access }
        every { session.accessTokenExpiresAt } answers { expiresAt }
        every { session.refreshToken } answers { refreshToken }
        every { session.saveRefreshedAccessToken(any(), any()) } just runs
        var duringRefresh = {}
        val refresher = TokenRefresher(session) {
            duringRefresh()
            TokenRefresher.RefreshedAccessToken("of the old session", Long.MAX_VALUE)
        }

        duringRefresh = { refreshToken = null; access = null }
        assertNull(refresher.validAccessToken())

        refreshToken = "old"
        access = "expired"
        duringRefresh = { refreshToken = "new"; access = "of the new session"; expiresAt = Long.MAX_VALUE }
        assertEquals("of the new session", refresher.validAccessToken())

        verify(exactly = 0) { session.saveRefreshedAccessToken(any(), any()) }
    }
}
