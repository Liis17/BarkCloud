package com.barkfluff.BarkCloud.ui.shared

import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.cloud.SharedFolderEntry
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.data.cloud.SharedWithMeEntry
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
import org.junit.Assert.assertTrue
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

    @Test
    fun `denied append clears protected shares and retry starts from the first page`() = runTest {
        val item = SharedWithMeEntry("grant-1", asset("file-1"), 7L, 10L)
        val folder = SharedFolderEntry("folder-grant", "dir-1", "Shared folder", 7L, 10L)
        val owner = User.newBuilder().setId(7L).setUsername("owner").build()
        val cursors = mutableListOf<Pair<Long?, String>>()
        var rootRequests = 0
        coEvery { repository.listSharedWithMe(any(), any(), any()) } coAnswers {
            val cursor = secondArg<Long?>()
            val grantId = thirdArg<String>()
            cursors += cursor to grantId
            if (cursor == null) {
                rootRequests++
                if (rootRequests == 1) SharedWithMePage(listOf(item), 100L, "first")
                else SharedWithMePage(listOf(item.copy(grantId = "retry")), null, "")
            } else {
                throw Status.PERMISSION_DENIED.asRuntimeException()
            }
        }
        coEvery { repository.listSharedFoldersWithMe() } returns listOf(folder)
        coEvery { users.listByIds(any()) } returns listOf(owner)
        val viewModel = SharedWithMeViewModel(repository, users, cache, { true })

        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertTrue(viewModel.state.value.items.isEmpty())
        assertTrue(viewModel.state.value.folders.isEmpty())
        assertTrue(viewModel.state.value.owners.isEmpty())
        assertFalse(viewModel.state.value.canLoadMore)
        assertFalse(viewModel.state.value.appendFailed)
        assertEquals(R.string.cloud_error_access_denied, viewModel.state.value.listErrorRes)

        viewModel.retry()
        runCurrent()

        assertEquals(listOf(null to "", 100L to "first", null to ""), cursors)
        assertEquals(listOf("retry"), viewModel.state.value.items.map { it.grantId })
    }

    @Test
    fun `transient append keeps protected shares and retries the same cursor`() = runTest {
        val item = SharedWithMeEntry("grant-1", asset("file-1"), 7L, 10L)
        val appended = SharedWithMeEntry("grant-2", asset("file-2"), 7L, 9L)
        val folder = SharedFolderEntry("folder-grant", "dir-1", "Shared folder", 7L, 10L)
        val owner = User.newBuilder().setId(7L).setUsername("owner").build()
        val cursors = mutableListOf<Pair<Long?, String>>()
        var appendRequests = 0
        coEvery { repository.listSharedWithMe(any(), any(), any()) } coAnswers {
            val cursor = secondArg<Long?>()
            val grantId = thirdArg<String>()
            cursors += cursor to grantId
            when (cursor) {
                null -> SharedWithMePage(listOf(item), 100L, "first")
                else -> {
                    if (appendRequests++ == 0) throw Status.UNAVAILABLE.asRuntimeException()
                    SharedWithMePage(listOf(appended), null, "")
                }
            }
        }
        coEvery { repository.listSharedFoldersWithMe() } returns listOf(folder)
        coEvery { users.listByIds(any()) } returns listOf(owner)
        val viewModel = SharedWithMeViewModel(repository, users, cache, { true })

        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf(item), viewModel.state.value.items)
        assertEquals(listOf(folder), viewModel.state.value.folders)
        assertEquals(mapOf(7L to owner), viewModel.state.value.owners)
        assertTrue(viewModel.state.value.canLoadMore)
        assertTrue(viewModel.state.value.appendFailed)

        viewModel.retry()
        runCurrent()

        assertEquals(listOf(null to "", 100L to "first", 100L to "first"), cursors)
        assertEquals(listOf("grant-1", "grant-2"), viewModel.state.value.items.map { it.grantId })
        assertFalse(viewModel.state.value.appendFailed)
    }

    private fun asset(id: String) = MediaAsset(
        id = id,
        fileName = "$id.bin",
        fileSize = 1L,
        kind = CloudMediaKind.OTHER,
        previews = emptyList(),
        createdAtMillis = 0L,
    )
}
