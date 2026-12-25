package com.barkfluff.BarkCloud.data.offline

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.barkfluff.BarkCloud.data.gallery.AutoUploadNetworkPolicy
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class OfflineSyncSchedulerTest {
    private val context = mockk<Context>(relaxed = true)
    private val workManager = mockk<WorkManager>(relaxed = true)
    private val policies = mutableListOf<ExistingWorkPolicy>()

    @Before
    fun setUp() {
        mockkObject(WorkManager.Companion)
        every { WorkManager.getInstance(any()) } returns workManager
        every { workManager.enqueueUniqueWork(any<String>(), capture(policies), any<OneTimeWorkRequest>()) } returns mockk()
    }

    @After
    fun tearDown() = unmockkAll()

    private fun existing(vararg states: WorkInfo.State) {
        every { workManager.getWorkInfosForUniqueWork(any()) } returns mockk {
            every { addListener(any(), any()) } answers { firstArg<Runnable>().run() }
            every { get() } returns states.map { state -> mockk<WorkInfo> { every { this@mockk.state } returns state } }
        }
    }

    @Test
    fun `manual request replaces a waiting work and never interrupts a running one`() {
        existing(WorkInfo.State.ENQUEUED)
        OfflineSyncScheduler.runManual(context)
        existing(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)
        OfflineSyncScheduler.runManual(context)
        existing(WorkInfo.State.RUNNING)
        OfflineSyncScheduler.runManual(context)
        existing(WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)
        OfflineSyncScheduler.runManual(context)

        assertEquals(
            listOf(
                ExistingWorkPolicy.REPLACE,
                ExistingWorkPolicy.REPLACE,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
            ),
            policies,
        )
    }

    @Test
    fun `background refresh keeps the waiting work`() {
        existing(WorkInfo.State.ENQUEUED)
        OfflineSyncScheduler.runBackground(context, AutoUploadNetworkPolicy.WIFI_ONLY)

        assertEquals(emptyList<ExistingWorkPolicy>(), policies)
    }
}
