package com.barkfluff.BarkCloud.ui.media

import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChange
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChanges
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.CloudSortField
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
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
import org.junit.Assert.assertEquals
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

    @Test fun `new sort replaces the list and pages by its cursor`() = runTest {
        val taken = CloudSort(CloudSortField.TAKEN, descending = false)
        val cloud = mockk<CloudRepository> {
            coEvery { listUserMedia(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
                MediaPage(listOf(asset("uploaded")), 1L, "uploaded"),
                MediaPage(listOf(asset("oldest")), null, "", nextCursor = "next"),
                MediaPage(listOf(asset("newest")), null, ""),
            )
        }
        val app = mockk<BarkCloudApplication>(relaxed = true) {
            every { uploadQueue.recentJobs } returns MutableStateFlow(emptyList())
        }
        val viewModel = MediaGridViewModel(app, cloud, CloudMediaKind.PHOTO)
        viewModel.reload()
        runCurrent()

        viewModel.setSort(taken)
        runCurrent()
        assertEquals(listOf("oldest"), viewModel.state.value.items.map { it.id })
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf("oldest", "newest"), viewModel.state.value.items.map { it.id })
        coVerify { cloud.listUserMedia(any(), any(), null, "", taken, "next") }
    }

    @Test fun `server without sorting is recognised by its cursor`() = runTest {
        val cloud = mockk<CloudRepository> {
            coEvery { listUserMedia(any(), any(), any(), any(), any(), any()) } returns MediaPage(listOf(asset("a")), 1L, "a")
        }
        val app = mockk<BarkCloudApplication>(relaxed = true) {
            every { uploadQueue.recentJobs } returns MutableStateFlow(emptyList())
        }
        val viewModel = MediaGridViewModel(app, cloud, CloudMediaKind.PHOTO)
        viewModel.reload()
        runCurrent()
        assertEquals(true, viewModel.state.value.sortSupported)

        viewModel.setSort(CloudSort(CloudSortField.TAKEN))
        runCurrent()
        assertEquals(false, viewModel.state.value.sortSupported)
    }

    private fun asset(id: String) = MediaAsset(id, "$id.jpg", 1, CloudMediaKind.PHOTO, emptyList(), 0)
}
