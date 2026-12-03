package com.barkfluff.BarkCloud.ui.albums

import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import com.barkfluff.BarkCloud.data.cloud.AlbumPage
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import io.grpc.Status

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumsViewModelTest {
    @get:Rule val main = MainDispatcherRule()
    private val repository = mockk<AlbumRepository>()

    @Test fun `refresh waits for the active request without starting another`() = runTest {
        val response = CompletableDeferred<AlbumPage>()
        coEvery { repository.listAlbums(any(), any(), any()) } coAnswers { response.await() }
        val vm = AlbumsViewModel(repository)
        vm.reload()
        runCurrent()
        val refresh = async { vm.reloadAndWait() }
        runCurrent()
        assertFalse(refresh.isCompleted)
        coVerify(exactly = 1) { repository.listAlbums(any(), any(), any()) }

        response.complete(AlbumPage(emptyList(), null, ""))
        runCurrent()
        assertTrue(refresh.isCompleted)
        assertFalse(vm.state.value.isLoading)
    }

    @Test fun `failed refresh preserves existing albums and ends loading`() = runTest {
        val album = mockk<AlbumCard>()
        coEvery { repository.listAlbums(any(), any(), any()) } returns AlbumPage(listOf(album), null, "")
        val vm = AlbumsViewModel(repository)
        vm.reloadAndWait()
        coEvery { repository.listAlbums(any(), any(), any()) } throws IllegalStateException("private detail")

        vm.reloadAndWait()

        assertEquals(listOf(album), vm.state.value.albums)
        assertEquals(R.string.cloud_error_generic, vm.state.value.listErrorRes)
        assertEquals(null, vm.state.value.snackbar)
        assertFalse(vm.state.value.isRefreshing)
        assertFalse(vm.state.value.isLoading)
    }

    @Test fun `initial list error is not empty and retry reloads`() = runTest {
        val album = mockk<AlbumCard>()
        coEvery { repository.listAlbums(any(), any(), any()) } throws Status.UNAVAILABLE.asRuntimeException() andThen
            AlbumPage(listOf(album), null, "")
        val vm = AlbumsViewModel(repository, hasNetwork = { true })

        vm.reloadAndWait()

        assertTrue(vm.state.value.albums.isEmpty())
        assertEquals(R.string.cloud_error_server_unavailable, vm.state.value.listErrorRes)
        assertFalse(vm.state.value.canLoadMore)

        vm.retry()
        runCurrent()

        assertEquals(listOf(album), vm.state.value.albums)
        assertEquals(null, vm.state.value.listErrorRes)
        assertFalse(vm.state.value.isLoading)
    }

    @Test fun `refresh clears cancelled append state and next page uses refreshed cursor`() = runTest {
        val first = mockk<AlbumCard>()
        val refreshed = mockk<AlbumCard>()
        val next = mockk<AlbumCard>()
        val cancelledAppend = CompletableDeferred<AlbumPage>()
        val cursors = mutableListOf<Pair<Long?, String>>()
        var rootPages = 0
        coEvery { repository.listAlbums(any(), any(), any()) } coAnswers {
            val cursorUpdatedAt = secondArg<Long?>()
            val cursorAlbumId = thirdArg<String>()
            cursors += cursorUpdatedAt to cursorAlbumId
            when {
                cursorUpdatedAt == null -> {
                    rootPages++
                    if (rootPages == 1) AlbumPage(listOf(first), 100L, "first")
                    else AlbumPage(listOf(refreshed), 300L, "refreshed")
                }
                cursorUpdatedAt == 100L -> cancelledAppend.await()
                cursorUpdatedAt == 300L -> AlbumPage(listOf(next), null, "")
                else -> error("Unexpected album cursor: $cursorUpdatedAt")
            }
        }
        val vm = AlbumsViewModel(repository)

        vm.reloadAndWait()
        vm.loadMore()
        runCurrent()
        assertTrue(vm.state.value.isLoadingMore)

        vm.reloadAndWait()

        assertFalse(vm.state.value.isLoadingMore)
        assertEquals(listOf(refreshed), vm.state.value.albums)
        assertTrue(vm.state.value.canLoadMore)

        vm.loadMore()
        runCurrent()

        assertEquals(listOf(null to "", 100L to "first", null to "", 300L to "refreshed"), cursors)
        assertEquals(listOf(refreshed, next), vm.state.value.albums)
        assertFalse(vm.state.value.isLoadingMore)
    }
}
