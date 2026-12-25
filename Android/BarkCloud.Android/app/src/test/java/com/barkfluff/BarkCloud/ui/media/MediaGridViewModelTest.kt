package com.barkfluff.BarkCloud.ui.media

import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChange
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChanges
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.MediaPage
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaGridViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test fun `batch of changes reloads the grid once`() = runTest {
        val cloud = mockk<CloudRepository> {
            coEvery { listUserMedia(any(), any(), any(), any()) } returns MediaPage(emptyList(), null, "")
        }
        val app = mockk<BarkCloudApplication>(relaxed = true) {
            every { uploadQueue.recentJobs } returns MutableStateFlow(emptyList())
        }
        MediaGridViewModel(app, cloud, CloudMediaKind.PHOTO)
        runCurrent()

        repeat(20) {
            CloudLibraryChanges.publish(CloudLibraryChange.FileDeleted("f$it"))
            delay(200)
        }
        advanceUntilIdle()

        coVerify(exactly = 1) { cloud.listUserMedia(any(), any(), any(), any()) }
    }
}
