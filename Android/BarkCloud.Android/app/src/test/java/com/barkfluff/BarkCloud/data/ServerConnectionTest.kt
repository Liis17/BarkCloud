package com.barkfluff.BarkCloud.data

import io.grpc.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerConnectionTest {
    private var probes = 0
    private var probe: suspend () -> Result<Unit> = { Result.success(Unit) }

    private fun TestScope.connection(hasNetwork: Boolean = true) = ServerConnection(backgroundScope, hasNetwork) {
        probes++
        probe()
    }

    @Test
    fun `network alone does not mean online and only a response or a probe confirms it`() = runTest {
        val connection = connection()
        assertNull(connection.state.value)
        assertFalse(connection.state.value.isOffline)

        connection.responded(connection.connectionId)
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)

        connection.networkChanged(true)
        assertNull(connection.state.value)
        connection.setForeground(true)
        runCurrent()
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)
    }

    @Test
    fun `unavailable or two deadlines in a row mean the server is unavailable`() = runTest {
        val connection = connection()
        val id = connection.connectionId
        connection.failed(id, Status.Code.DEADLINE_EXCEEDED)
        connection.responded(id)
        connection.failed(id, Status.Code.DEADLINE_EXCEEDED)
        connection.failed(id, Status.Code.CANCELLED)
        connection.failed(id, Status.Code.INTERNAL)
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)

        connection.failed(id, Status.Code.DEADLINE_EXCEEDED)
        assertEquals(ServerConnectionState.SERVER_UNAVAILABLE, connection.state.value)
        assertTrue(connection.state.value.isOffline)

        connection.responded(id)
        connection.failed(id, Status.Code.UNAVAILABLE)
        assertEquals(ServerConnectionState.SERVER_UNAVAILABLE, connection.state.value)
    }

    @Test
    fun `signals started before a network or server change are dropped`() = runTest {
        val connection = connection()
        val oldNetwork = connection.connectionId
        connection.networkChanged(false)
        connection.responded(oldNetwork)
        connection.responded(connection.connectionId)
        assertEquals(ServerConnectionState.NO_NETWORK, connection.state.value)

        connection.networkChanged(true)
        val oldServer = connection.connectionId
        connection.serverChanged()
        connection.failed(oldServer, Status.Code.UNAVAILABLE)
        connection.responded(oldServer)
        assertNull(connection.state.value)
    }

    @Test
    fun `probe result obtained through the previous network is ignored`() = runTest {
        val oldResult = CompletableDeferred<Result<Unit>>()
        probe = { oldResult.await() }
        val connection = connection()
        connection.setForeground(true)
        runCurrent()

        probe = { Result.failure(Status.UNAVAILABLE.asException()) }
        connection.networkChanged(true)
        oldResult.complete(Result.success(Unit))
        runCurrent()

        assertEquals(ServerConnectionState.SERVER_UNAVAILABLE, connection.state.value)
    }

    @Test
    fun `unavailable server is probed every 30 seconds only while the app is open`() = runTest {
        probe = { Result.failure(Status.UNAVAILABLE.asException()) }
        val connection = connection()
        advanceTimeBy(120_000)
        assertEquals(0, probes)

        connection.setForeground(true)
        runCurrent()
        assertEquals(1, probes)
        advanceTimeBy(29_999)
        assertEquals(1, probes)
        advanceTimeBy(30_002)
        assertEquals(3, probes)

        connection.setForeground(false)
        advanceTimeBy(120_000)
        assertEquals(3, probes)

        probe = { Result.success(Unit) }
        connection.setForeground(true)
        runCurrent()
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)
        advanceTimeBy(120_000)
        assertEquals(4, probes)

        connection.failed(connection.connectionId, Status.Code.UNAVAILABLE)
        advanceTimeBy(30_001)
        assertEquals(5, probes)
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)
    }
}
