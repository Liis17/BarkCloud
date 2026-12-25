package com.barkfluff.BarkCloud.data.offline

import android.content.Context
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.gallery.AutoUploadNetworkPolicy
import com.barkfluff.BarkCloud.data.upload.UniqueWorkEnqueuer
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineSyncWorkerTest {
    private val updater = mockk<ForegroundUpdater>()
    private val settings = mockk<OfflineSettings>(relaxed = true)
    private val workManager = mockk<WorkManager>(relaxed = true)

    @Before
    fun setUp() {
        mockkObject(OfflineSyncNotification, WorkManager.Companion, UniqueWorkEnqueuer)
        every { OfflineSyncNotification.create(any(), any()) } returns mockk(relaxed = true)
        every { OfflineSyncNotification.isShown(any()) } returns true
        every { WorkManager.getInstance(any()) } returns workManager
        every { UniqueWorkEnqueuer.enqueue(any(), any(), any(), any()) } just runs
        every { settings.foregroundLimitReached } returns false
        // Android 12+: служба не запускается из фона.
        every { updater.setForegroundAsync(any(), any(), any()) } throws IllegalStateException("not allowed")
    }

    @After
    fun tearDown() = unmockkAll()

    private fun worker(h: OfflineHarness, attempt: Int = 0): OfflineSyncWorker {
        val app = mockk<BarkCloudApplication> {
            every { applicationContext } returns this@mockk
            every { offlineLibrary } returns h.library
            every { offlineSynchronizer } returns h.synchronizer
            every { offlineSettings } returns settings
            every { offlineScope() } answers { h.scope }
        }
        val params = mockk<WorkerParameters>(relaxed = true) {
            every { inputData } returns workDataOf(OfflineSyncWorker.KEY_MANUAL to true)
            every { runAttemptCount } returns attempt
            every { foregroundUpdater } returns updater
        }
        return OfflineSyncWorker(app, params)
    }

    @Test
    fun `refused foreground does not stop the work`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))

        assertEquals(Result.success(), worker(h).doWork())

        verify(exactly = 1) { updater.setForegroundAsync(any(), any(), any()) }
        assertEquals(setOf("a"), h.savedFileIds())
    }

    @Test
    fun `exhausted foreground limit leaves ordinary background work`() = runTest {
        every { settings.foregroundLimitReached } returns true
        val h = harness()
        h.library.saveFile(asset("a"))

        assertEquals(Result.success(), worker(h).doWork())

        verify(exactly = 0) { updater.setForegroundAsync(any(), any(), any()) }
        assertEquals(setOf("a"), h.savedFileIds())
    }

    @Test
    fun `failure retries until the attempts run out`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.loader.before = { throw IOException("обрыв") }

        assertEquals(Result.retry(), worker(h).doWork())
        assertEquals(Result.success(), worker(h, attempt = 10).doWork())

        assertFalse(h.root("a").manual)
    }

    @Test
    fun `system stop is continued later, cancel in the notification is not`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        var started = CompletableDeferred<Unit>()
        h.loader.before = { started.complete(Unit); awaitCancellation() }

        val stopped = launch { worker(h).doWork() }
        started.await()
        stopped.cancelAndJoin()
        assertEquals(OfflineRootState.PAUSED, h.root("a").state)
        assertTrue(h.root("a").manual)

        started = CompletableDeferred()
        val cancelled = async { worker(h).doWork() }
        started.await()
        h.library.cancelCurrentSync()
        assertEquals(Result.success(), cancelled.await())
        assertEquals(OfflineRootState.STOPPED, h.root("a").state)
        assertFalse(h.root("a").manual)
        assertTrue(h.diskFiles().isEmpty())
    }

    @Test
    fun `work without a known account does nothing`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.scope = null

        assertEquals(Result.success(), worker(h).doWork())

        assertTrue(h.savedFileIds().isEmpty())
        assertTrue(h.root("a").manual)
    }

    @Test
    fun `network policy limits only background work`() {
        val context = mockk<Context>(relaxed = true)
        val requests = mutableListOf<OneTimeWorkRequest>()
        every { UniqueWorkEnqueuer.enqueue(any(), any(), capture(requests), any()) } just runs
        val periodic = slot<PeriodicWorkRequest>()
        every { workManager.enqueueUniquePeriodicWork(any(), any(), capture(periodic)) } returns mockk()

        OfflineSyncScheduler.runManual(context)
        OfflineSyncScheduler.runBackground(context, AutoUploadNetworkPolicy.WIFI_ONLY)
        OfflineSyncScheduler.runBackground(context, AutoUploadNetworkPolicy.ANY_NETWORK)
        OfflineSyncScheduler.runBackground(context, AutoUploadNetworkPolicy.OFF)
        assertEquals(
            listOf(NetworkType.CONNECTED, NetworkType.UNMETERED, NetworkType.CONNECTED),
            requests.map { it.workSpec.constraints.requiredNetworkType },
        )
        assertEquals(listOf(true, false, false), requests.map { it.workSpec.input.getBoolean(OfflineSyncWorker.KEY_MANUAL, false) })

        OfflineSyncScheduler.apply(context, AutoUploadNetworkPolicy.WIFI_ONLY, changed = true)
        assertEquals(NetworkType.UNMETERED, periodic.captured.workSpec.constraints.requiredNetworkType)
        OfflineSyncScheduler.apply(context, AutoUploadNetworkPolicy.OFF, changed = true)
        verify(exactly = 1) { workManager.cancelUniqueWork("barkcloud_offline_periodic") }
        verify(exactly = 0) { workManager.cancelUniqueWork("barkcloud_offline_manual") }
    }
}
