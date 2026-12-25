package com.barkfluff.BarkCloud.ui.trash

import android.content.Context
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.TrashItem
import com.barkfluff.BarkCloud.data.cloud.TrashPage
import com.barkfluff.BarkCloud.data.cloud.toEpochMillis
import com.barkfluff.BarkCloud.data.cloud.toTimestamp
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import com.google.protobuf.Timestamp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrashViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repository = mockk<CloudRepository>()
    private val context = mockk<Context>(relaxed = true)

    @Test
    fun `refresh discards a late page from the previous cursor`() = runTest {
        val initial = page(item("initial"), nextDeletedAt = 1, nextEntryId = "initial-cursor")
        val refreshed = page(item("fresh"))
        val oldAppend = CompletableDeferred<TrashPage>()
        var rootRequests = 0
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers {
            if (arg<Timestamp?>(1) != null) withContext(NonCancellable) { oldAppend.await() }
            else if (rootRequests++ == 0) initial else refreshed
        }

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        viewModel.reload()
        runCurrent()

        oldAppend.complete(page(item("stale")))
        runCurrent()

        assertEquals(listOf("fresh"), viewModel.state.value.items.map { it.id })
        assertFalse(viewModel.state.value.isLoadingMore)
        assertFalse(viewModel.state.value.canLoadMore)
    }

    @Test
    fun `overlapping refreshes share one request`() = runTest {
        val response = CompletableDeferred<TrashPage>()
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers { response.await() }

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.reload()
        runCurrent()

        coVerify(exactly = 1) { repository.listTrash(50, null, "") }
        response.complete(page(item("current")))
        runCurrent()

        assertEquals(listOf("current"), viewModel.state.value.items.map { it.id })
        assertFalse(viewModel.state.value.isLoading)
        assertFalse(viewModel.state.value.isRefreshing)
    }

    @Test
    fun `load more during refresh waits for the refreshed cursor`() = runTest {
        val initial = page(item("old"), nextDeletedAt = 1, nextEntryId = "old-cursor")
        val refreshing = CompletableDeferred<TrashPage>()
        var requests = 0
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers {
            when (requests++) {
                0 -> initial
                1 -> refreshing.await()
                else -> page(item("stale-append"))
            }
        }

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        coVerify(exactly = 2) { repository.listTrash(50, any(), any()) }
        assertFalse(viewModel.state.value.isLoadingMore)

        refreshing.complete(page(item("fresh")))
        runCurrent()
        assertEquals(listOf("fresh"), viewModel.state.value.items.map { it.id })
    }

    @Test
    fun `visible list cannot append the old cursor while refresh is pending`() = runTest {
        val refreshing = CompletableDeferred<TrashPage>()
        val requestedCursors = mutableListOf<Long?>()
        val requestedEntryIds = mutableListOf<String>()
        var rootRequests = 0
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers {
            requestedCursors += arg<Timestamp?>(1)?.toEpochMillis()
            requestedEntryIds += arg<String>(2)
            if (arg<Timestamp?>(1) == null) {
                if (rootRequests++ == 0) page(item("old"), nextDeletedAt = 10, nextEntryId = "old-cursor")
                else refreshing.await()
            } else page(item("new-page"))
        }

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf(null, null), requestedCursors)
        assertEquals(listOf("", ""), requestedEntryIds)
        assertEquals(listOf("old"), viewModel.state.value.items.map { it.id })
        assertFalse(viewModel.state.value.isLoadingMore)

        refreshing.complete(page(item("fresh"), nextDeletedAt = 20, nextEntryId = "fresh-cursor"))
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf(null, null, 20L), requestedCursors)
        assertEquals(listOf("", "", "fresh-cursor"), requestedEntryIds)
        assertEquals(listOf("fresh", "new-page"), viewModel.state.value.items.map { it.id })
    }

    @Test
    fun `empty trash clears pagination and a late refresh cannot restore removed records`() = runTest {
        val initial = page(item("initial"), nextDeletedAt = 1, nextEntryId = "cursor")
        val oldAppend = CompletableDeferred<TrashPage>()
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers {
            if (arg<Timestamp?>(1) != null) withContext(NonCancellable) { oldAppend.await() } else initial
        }
        coEvery { repository.emptyTrash() } returns Unit

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        viewModel.emptyTrash()
        runCurrent()
        oldAppend.complete(page(item("stale"), nextDeletedAt = 2, nextEntryId = "next"))
        runCurrent()

        assertTrue(viewModel.state.value.items.isEmpty())
        assertFalse(viewModel.state.value.canLoadMore)
        assertFalse(viewModel.state.value.isLoadingMore)
    }

    @Test
    fun `restore fences an older append while keeping the current page`() = runTest {
        val restored = item("restored")
        val kept = item("kept")
        val initial = page(restored, kept, nextDeletedAt = 1, nextEntryId = "cursor")
        val oldAppend = CompletableDeferred<TrashPage>()
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers {
            if (arg<Timestamp?>(1) != null) withContext(NonCancellable) { oldAppend.await() } else initial
        }
        coEvery { repository.restoreFromTrash("restored", "file-restored") } returns Unit

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        viewModel.restore("restored")
        runCurrent()
        oldAppend.complete(page(item("stale"), nextDeletedAt = 2, nextEntryId = "next"))
        runCurrent()

        assertEquals(listOf("kept"), viewModel.state.value.items.map { it.id })
        assertTrue(viewModel.state.value.canLoadMore)
        assertFalse(viewModel.state.value.isLoadingMore)
    }

    @Test
    fun `append failure keeps cursor and retry deduplicates trash entry ids`() = runTest {
        val initial = page(item("first"), nextDeletedAt = 1, nextEntryId = "cursor")
        val retryPage = page(item("first"), item("second"))
        val requestedCursors = mutableListOf<String?>()
        coEvery { repository.listTrash(any(), any(), any()) } coAnswers {
            val cursor = arg<Timestamp?>(1)?.toEpochMillis()
            if (cursor == null) initial else {
                requestedCursors += arg<String>(2)
                if (requestedCursors.size == 1) throw IllegalStateException("temporary") else retryPage
            }
        }

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()
        assertTrue(viewModel.state.value.canLoadMore)
        assertFalse(viewModel.state.value.isLoadingMore)

        viewModel.retry()
        runCurrent()

        assertEquals(listOf("cursor", "cursor"), requestedCursors)
        assertEquals(listOf("first", "second"), viewModel.state.value.items.map { it.id })
    }

    @Test
    fun `cancelled initial load clears loading without an error`() = runTest {
        coEvery { repository.listTrash(any(), any(), any()) } throws CancellationException("cancel")

        val viewModel = TrashViewModel(context, repository)
        viewModel.reload()
        runCurrent()

        assertFalse(viewModel.state.value.isLoading)
        assertFalse(viewModel.state.value.isRefreshing)
        assertEquals(null, viewModel.state.value.snackbar)
    }

    private fun page(vararg items: TrashItem, nextDeletedAt: Long? = null, nextEntryId: String = "") =
        TrashPage(items.toList(), nextDeletedAt?.toTimestamp(), nextEntryId)

    private fun item(id: String): TrashItem = mockk {
        every { this@mockk.id } returns id
        every { fileId } returns "file-$id"
    }
}
