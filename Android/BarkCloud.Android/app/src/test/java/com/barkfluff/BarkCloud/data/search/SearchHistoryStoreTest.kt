package com.barkfluff.BarkCloud.data.search

import com.barkfluff.BarkCloud.data.GlobalParam
import com.barkfluff.BarkCloud.data.TokenBundle
import com.barkfluff.BarkCloud.data.TokenStoreAccess
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchHistoryStoreTest {
    @Test
    fun `history trims deduplicates promotes removes and caps at twenty`() = runTest {
        val tokens = MemoryTokenStore()
        val global = activeGlobal(tokens, "user-a")
        val persistence = MemorySearchHistoryPersistence()
        val store = SearchHistoryStore(global, { "server-a" }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))

        store.record("  cat  ")
        store.record("dog")
        store.record("CAT")
        assertEquals(listOf("CAT", "dog"), store.entries())

        repeat(25) { store.record("query-$it") }
        assertEquals((24 downTo 5).map { "query-$it" }, store.entries())
        store.remove("query-24")
        assertFalse(store.entries().contains("query-24"))
        store.clearCurrent()
        assertTrue(store.entries().isEmpty())
    }

    @Test
    fun `clear current invalidates a record queued before its disk write`() = runTest {
        val global = activeGlobal(MemoryTokenStore(), "user-a")
        val persistence = MemorySearchHistoryPersistence()
        val ioDispatcher = QueuedDispatcher()
        val store = SearchHistoryStore(global, { "server-a" }, persistence, backgroundScope, ioDispatcher)

        val oldRecord = launch { store.record("old query") }
        runCurrent()
        val clear = launch { store.clearCurrent() }
        runCurrent()
        assertEquals(2, ioDispatcher.pendingCount)

        ioDispatcher.runAt(1)
        runCurrent()
        clear.join()
        ioDispatcher.runAt(0)
        runCurrent()
        oldRecord.join()

        assertTrue(persistence.values.isEmpty())

        val newRecord = launch { store.record("new query") }
        runCurrent()
        ioDispatcher.runAt(0)
        runCurrent()
        newRecord.join()

        val entries = async { store.entries() }
        runCurrent()
        ioDispatcher.runAt(0)
        runCurrent()
        assertEquals(listOf("new query"), entries.await())
    }

    @Test
    fun `corrupt JSON is discarded and histories stay isolated by server and account`() = runTest {
        val tokens = MemoryTokenStore()
        val global = activeGlobal(tokens, "user-a")
        var server = "server-a"
        val persistence = MemorySearchHistoryPersistence()
        val store = SearchHistoryStore(global, { server }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))

        store.record("cats")
        val scopeA = requireNotNull(store.scopeIdentity())
        global.userId = "user-b"
        assertTrue(store.entries().isEmpty())
        store.record("dogs")
        server = "server-b"
        assertTrue(store.entries().isEmpty())
        store.record("birds")

        global.userId = "user-a"
        server = "server-a"
        assertEquals(listOf("cats"), store.entries())
        persistence.values["scope_${requireNotNull(store.scopeIdentity())}"] = "{bad-json"
        val reopened = SearchHistoryStore(global, { server }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))
        assertTrue(reopened.entries().isEmpty())
        assertFalse(persistence.values.containsKey("scope_$scopeA"))

        store.clearAll()
        assertTrue(persistence.values.isEmpty())
    }

    @Test
    fun `second GlobalParam logout clears disk and blocks a late write`() = runTest {
        val tokens = MemoryTokenStore()
        val first = activeGlobal(tokens, "user-a")
        val second = GlobalParam.withTokenStore(tokens)
        val persistence = MemorySearchHistoryPersistence()
        val store = SearchHistoryStore(first, { "server-a" }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))
        store.record("saved before logout")
        assertTrue(persistence.values.isNotEmpty())

        val started = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        persistence.pauseNextWrite(started, continueWrite)
        val lateWrite = launch { store.record("late query") }
        started.await()

        second.clearSession()
        continueWrite.complete(Unit)
        lateWrite.join()
        advanceUntilIdle()

        assertFalse(first.sessionActive.value)
        assertTrue(persistence.values.isEmpty())
        assertTrue(store.entries().isEmpty())
    }

    @Test
    fun `logout from another GlobalParam clears memory and disk before the next login`() = runTest {
        val tokens = MemoryTokenStore()
        val first = activeGlobal(tokens, "user-a")
        val second = GlobalParam.withTokenStore(tokens)
        val persistence = MemorySearchHistoryPersistence()
        val store = SearchHistoryStore(first, { "server-a" }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))
        store.record("private query")

        second.clearSession()
        runCurrent()
        assertTrue(persistence.values.isEmpty())

        first.saveTokens("new-access", Long.MAX_VALUE, "new-refresh", Long.MAX_VALUE)
        first.userId = "user-a"
        assertTrue(store.entries().isEmpty())
    }

    @Test
    fun `history is not read or written without an active session`() = runTest {
        val tokens = MemoryTokenStore()
        val global = activeGlobal(tokens, "user-a")
        val persistence = MemorySearchHistoryPersistence()
        val activeStore = SearchHistoryStore(global, { "server-a" }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))
        activeStore.record("saved query")
        val readsBeforeLogout = persistence.readCount
        val writesBeforeLogout = persistence.writeCount
        global.clearSession()
        runCurrent()

        val loggedOutStore = SearchHistoryStore(global, { "server-a" }, persistence, backgroundScope, StandardTestDispatcher(testScheduler))
        assertTrue(loggedOutStore.entries().isEmpty())
        loggedOutStore.record("must not persist")

        assertEquals(readsBeforeLogout, persistence.readCount)
        assertEquals(writesBeforeLogout, persistence.writeCount)
        assertTrue(persistence.values.isEmpty())
    }

    private fun activeGlobal(tokens: MemoryTokenStore, userId: String): GlobalParam =
        GlobalParam.withTokenStore(tokens).apply {
            saveTokens("access", Long.MAX_VALUE, "refresh", Long.MAX_VALUE)
            this.userId = userId
        }
}

private class MemoryTokenStore : TokenStoreAccess {
    private var bundle: TokenBundle? = null
    override fun read(): TokenBundle? = bundle
    override fun save(bundle: TokenBundle) { this.bundle = bundle }
    override fun clear() { bundle = null }
}

private class MemorySearchHistoryPersistence : SearchHistoryPersistence {
    val values = mutableMapOf<String, String>()
    var readCount = 0
        private set
    var writeCount = 0
        private set
    private var nextWriteGate: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null

    fun pauseNextWrite(started: CompletableDeferred<Unit>, continueWrite: CompletableDeferred<Unit>) {
        nextWriteGate = started to continueWrite
    }

    override suspend fun read(key: String): String? {
        readCount++
        return values[key]
    }

    override suspend fun write(key: String, value: String) {
        nextWriteGate?.let { (started, continueWrite) ->
            nextWriteGate = null
            started.complete(Unit)
            continueWrite.await()
        }
        writeCount++
        values[key] = value
    }

    override suspend fun remove(key: String) { values.remove(key) }
    override suspend fun clear() { values.clear() }
}

private class QueuedDispatcher : CoroutineDispatcher() {
    private val pending = mutableListOf<Runnable>()
    val pendingCount: Int get() = pending.size

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        pending += block
    }

    fun runAt(index: Int) {
        pending.removeAt(index).run()
    }
}
