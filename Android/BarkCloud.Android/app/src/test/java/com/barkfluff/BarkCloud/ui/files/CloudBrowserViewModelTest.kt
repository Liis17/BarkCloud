package com.barkfluff.BarkCloud.ui.files

import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.CloudDirectoryPage
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.CloudSortField
import com.barkfluff.BarkCloud.data.cloud.FolderView
import com.barkfluff.BarkCloud.data.upload.UploadQueueStore
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudBrowserViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repository = mockk<CloudRepository>()

    @Test
    fun `refresh discards a late page from the previous listing`() = runTest {
        val initial = page(file("initial"), nextName = "initial-next", nextEntryId = "initial-cursor")
        val refreshed = page(file("fresh"))
        val oldAppend = CompletableDeferred<CloudDirectoryPage>()
        var rootRequests = 0
        coEvery { repository.listDirectoryPage("", any(), any(), any(), any(), any()) } coAnswers {
            if (arg<String?>(2) != null) withContext(NonCancellable) { oldAppend.await() }
            else if (rootRequests++ == 0) initial else refreshed
        }

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        viewModel.reload()
        runCurrent()

        oldAppend.complete(page(file("stale")))
        runCurrent()

        assertEquals(listOf("fresh"), viewModel.state.value.files.map { it.id })
        assertFalse(viewModel.state.value.isLoadingMore)
        assertFalse(viewModel.state.value.canLoadMore)
    }

    @Test
    fun `overlapping refreshes share one request`() = runTest {
        val response = CompletableDeferred<CloudDirectoryPage>()
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } coAnswers { response.await() }

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.reload()
        runCurrent()

        coVerify(exactly = 1) { repository.listDirectoryPage("", any(), null, "", "", true) }
        response.complete(page(file("current")))
        runCurrent()

        assertEquals(listOf("current"), viewModel.state.value.files.map { it.id })
        assertFalse(viewModel.state.value.isLoading)
    }

    @Test
    fun `load more during refresh waits for the refreshed cursor`() = runTest {
        val initial = page(file("old"), nextName = "old-next", nextEntryId = "old-cursor")
        val refreshing = CompletableDeferred<CloudDirectoryPage>()
        var requests = 0
        coEvery { repository.listDirectoryPage("", any(), any(), any(), any(), any()) } coAnswers {
            when (requests++) {
                0 -> initial
                1 -> refreshing.await()
                else -> page(file("stale-append"))
            }
        }

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        coVerify(exactly = 2) { repository.listDirectoryPage("", any(), any(), any(), any(), any()) }
        assertFalse(viewModel.state.value.isLoadingMore)

        refreshing.complete(page(file("fresh")))
        runCurrent()
        assertEquals(listOf("fresh"), viewModel.state.value.files.map { it.id })
    }

    @Test
    fun `visible folder cannot append the old cursor while refresh is pending`() = runTest {
        val refreshing = CompletableDeferred<CloudDirectoryPage>()
        val requestedCursors = mutableListOf<String?>()
        val requestedEntryIds = mutableListOf<String>()
        var rootRequests = 0
        coEvery { repository.listDirectoryPage("", any(), any(), any(), any(), any()) } coAnswers {
            requestedCursors += arg<String?>(2)
            requestedEntryIds += arg<String>(3)
            if (arg<String?>(2) == null) {
                if (rootRequests++ == 0) page(file("old"), nextName = "old-next", nextEntryId = "old-cursor")
                else refreshing.await()
            } else page(file("new-page"))
        }

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf(null, null), requestedCursors)
        assertEquals(listOf("", ""), requestedEntryIds)
        assertEquals(listOf("old"), viewModel.state.value.files.map { it.id })
        assertFalse(viewModel.state.value.isLoadingMore)

        refreshing.complete(page(file("fresh"), nextName = "fresh-next", nextEntryId = "fresh-cursor"))
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf(null, null, "fresh-next"), requestedCursors)
        assertEquals(listOf("", "", "fresh-cursor"), requestedEntryIds)
        assertEquals(listOf("fresh", "new-page"), viewModel.state.value.files.map { it.id })
    }

    @Test
    fun `append failure keeps the cursor and retry deduplicates by entry id`() = runTest {
        val initial = page(file("entry-1", "blob"), nextName = "first", nextEntryId = "cursor-1")
        val retryPage = page(file("entry-1", "blob"), file("entry-2", "blob"))
        val requestedCursors = mutableListOf<Pair<String?, String>>()
        coEvery { repository.listDirectoryPage("", any(), any(), any(), any(), any()) } coAnswers {
            val cursor = arg<String?>(2)
            if (cursor == null) initial else {
                requestedCursors += cursor to arg<String>(3)
                if (requestedCursors.size == 1) throw IllegalStateException("temporary") else retryPage
            }
        }

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        assertTrue(viewModel.state.value.canLoadMore)
        assertFalse(viewModel.state.value.isLoadingMore)

        viewModel.retry()
        runCurrent()

        assertEquals(listOf("first" to "cursor-1", "first" to "cursor-1"), requestedCursors)
        assertEquals(listOf("entry-1", "entry-2"), viewModel.state.value.files.map { it.id })
        assertEquals(listOf("blob", "blob"), viewModel.state.value.files.map { it.fileId })
    }

    @Test
    fun `successful directory mutation refreshes and rejects an older append`() = runTest {
        val initial = page(file("initial"), nextName = "first", nextEntryId = "cursor-1")
        val refreshed = page(file("fresh"))
        val oldAppend = CompletableDeferred<CloudDirectoryPage>()
        var rootRequests = 0
        coEvery { repository.listDirectoryPage("", any(), any(), any(), any(), any()) } coAnswers {
            if (arg<String?>(2) != null) withContext(NonCancellable) { oldAppend.await() }
            else if (rootRequests++ == 0) initial else refreshed
        }
        coEvery { repository.createDirectory(any(), any()) } returns CloudDirectory("new", "", "new")

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        viewModel.createFolder("new")
        runCurrent()
        oldAppend.complete(page(file("stale")))
        runCurrent()

        assertEquals(listOf("fresh"), viewModel.state.value.files.map { it.id })
        assertFalse(viewModel.state.value.isLoadingMore)
    }

    @Test
    fun `cancelled initial request clears loading without a snackbar`() = runTest {
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } throws CancellationException("cancel")

        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()

        assertFalse(viewModel.state.value.isLoading)
        assertEquals(null, viewModel.state.value.snackbar)
    }

    @Test
    fun `file actions pass the known file and folder`() = runTest {
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } returns page(file("entry", "file"))
        coEvery { repository.path(any()) } returns emptyList()
        coEvery { repository.deleteFileEntry(any(), any()) } returns Unit
        coEvery { repository.moveFileEntry(any(), any(), any()) } returns Unit

        val viewModel = viewModel()
        viewModel.start("folder")
        runCurrent()
        viewModel.deleteFile("entry")
        viewModel.moveFile("entry", "target")
        viewModel.setSelection(setOf(cloudFileKey("entry")))
        viewModel.deleteSelected()
        runCurrent()

        coVerify(exactly = 2) { repository.deleteFileEntry("entry", "file") }
        coVerify(exactly = 1) { repository.moveFileEntry("entry", "target", "folder") }
    }

    @Test
    fun `sort is saved for the folder and the next page follows its cursor`() = runTest {
        val sort = CloudSort(CloudSortField.TAKEN)
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
            page(file("by-name")).copy(view = FolderView(grid = true)),
            page(file("newest")).copy(view = FolderView(true, sort), nextCursor = "next"),
            page(file("oldest")),
        )
        coEvery { repository.setDirectoryView(any(), any(), any()) } returns Unit
        val viewModel = viewModel()
        viewModel.start("folder")
        runCurrent()

        viewModel.setSort(sort)
        runCurrent()
        coVerify { repository.setDirectoryView("folder", FolderView(true, sort), true) }
        assertEquals(listOf("newest"), viewModel.state.value.files.map { it.id })
        assertEquals(sort, viewModel.state.value.view?.sort)

        viewModel.loadMore()
        runCurrent()
        coVerify { repository.listDirectoryPage("folder", any(), null, "", "next", false) }
        assertEquals(listOf("newest", "oldest"), viewModel.state.value.files.map { it.id })
        assertFalse(viewModel.state.value.canLoadMore)
    }

    @Test
    fun `failed view change returns the previous view and keeps the list`() = runTest {
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } returns page(file("a")).copy(view = FolderView())
        coEvery { repository.setDirectoryView(any(), any(), any()) } throws IllegalStateException("offline")
        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()

        viewModel.setGridView(true)
        assertEquals(true, viewModel.state.value.view?.grid)
        runCurrent()

        assertEquals(FolderView(), viewModel.state.value.view)
        assertFalse(viewModel.state.value.isSavingView)
        assertEquals(listOf("a"), viewModel.state.value.files.map { it.id })
    }

    @Test
    fun `reload requested before the view change does not bring the old view back`() = runTest {
        val late = CompletableDeferred<CloudDirectoryPage>()
        var requests = 0
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } coAnswers {
            if (requests++ == 0) page(file("a")).copy(view = FolderView()) else late.await()
        }
        coEvery { repository.setDirectoryView(any(), any(), any()) } returns Unit
        val viewModel = viewModel()
        viewModel.start("")
        runCurrent()
        viewModel.reload()
        runCurrent()

        viewModel.setGridView(true)
        runCurrent()
        late.complete(page(file("b")).copy(view = FolderView()))
        runCurrent()

        assertEquals(listOf("b"), viewModel.state.value.files.map { it.id })
        assertEquals(true, viewModel.state.value.view?.grid)
        coVerify { repository.setDirectoryView("", FolderView(grid = true), false) }
    }

    @Test
    fun `without network the view changes only on screen`() = runTest {
        coEvery { repository.listDirectoryPage(any(), any(), any(), any(), any(), any()) } returns page(file("a")).copy(view = FolderView())
        val app = mockk<BarkCloudApplication>(relaxed = true) {
            every { uploadQueue.recentJobs } returns MutableStateFlow(emptyList())
        }
        val viewModel = CloudBrowserViewModel(app, repository) { false }
        viewModel.start("")
        runCurrent()

        viewModel.setGridView(true)
        runCurrent()

        assertEquals(true, viewModel.state.value.view?.grid)
        coVerify(exactly = 0) { repository.setDirectoryView(any(), any(), any()) }
    }

    private fun viewModel(): CloudBrowserViewModel {
        val queue = mockk<UploadQueueStore>()
        every { queue.recentJobs } returns MutableStateFlow(emptyList())
        val app = mockk<BarkCloudApplication>(relaxed = true)
        every { app.uploadQueue } returns queue
        return CloudBrowserViewModel(app, repository)
    }

    private fun page(vararg files: CloudFileEntry, nextName: String? = null, nextEntryId: String = "") =
        CloudDirectoryPage(emptyList(), files.toList(), nextName, nextEntryId)

    private fun file(id: String, fileId: String = id): CloudFileEntry = mockk {
        every { this@mockk.id } returns id
        every { this@mockk.fileId } returns fileId
    }
}
