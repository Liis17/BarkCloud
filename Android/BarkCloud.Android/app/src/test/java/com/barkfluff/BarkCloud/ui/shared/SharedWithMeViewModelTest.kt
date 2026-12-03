package com.barkfluff.BarkCloud.ui.shared

import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cloud.SharedFolderEntry
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.data.cloud.SharedWithMePage
import com.barkfluff.BarkCloud.data.users.UserRepository
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.grpc.Status
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedWithMeViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repository = mockk<SharedRepository>()
    private val users = mockk<UserRepository>()
    private val cache = mockk<FileCacheService>()

    @Test
    fun `transient folder failure keeps prior folders and exposes retryable warning`() = runTest {
        val folder = SharedFolderEntry("grant", "dir", "Shared", 5, 1)
        coEvery { repository.listSharedWithMe(any(), any(), any()) } returns SharedWithMePage(emptyList(), null, "")
        coEvery { repository.listSharedFoldersWithMe() } returns listOf(folder) andThenThrows Status.UNAVAILABLE.asRuntimeException()
        coEvery { users.listByIds(any()) } returns emptyList()
        val viewModel = SharedWithMeViewModel(repository, users, cache, { true })

        viewModel.reload()
        runCurrent()
        viewModel.reload()
        runCurrent()

        assertEquals(listOf(folder), viewModel.state.value.folders)
        assertEquals(R.string.cloud_error_server_unavailable, viewModel.state.value.incompleteErrorRes)
        assertFalse(viewModel.state.value.isEmpty)
    }

    @Test
    fun `access denied in folder best effort clears the previous protected folder`() = runTest {
        val folder = SharedFolderEntry("grant", "dir", "Shared", 5, 1)
        coEvery { repository.listSharedWithMe(any(), any(), any()) } returns SharedWithMePage(emptyList(), null, "")
        coEvery { repository.listSharedFoldersWithMe() } returns listOf(folder) andThenThrows Status.PERMISSION_DENIED.asRuntimeException()
        coEvery { users.listByIds(any()) } returns emptyList()
        val viewModel = SharedWithMeViewModel(repository, users, cache, { true })

        viewModel.reload()
        runCurrent()
        viewModel.reload()
        runCurrent()

        assertEquals(emptyList<SharedFolderEntry>(), viewModel.state.value.folders)
        assertEquals(R.string.cloud_error_access_denied, viewModel.state.value.incompleteErrorRes)
        assertFalse(viewModel.state.value.isEmpty)
    }
}
