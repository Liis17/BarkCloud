package com.barkfluff.BarkCloud.ui.shared

import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.cloud.OutgoingFolderShareRaw
import com.barkfluff.BarkCloud.data.cloud.OutgoingShareRaw
import com.barkfluff.BarkCloud.data.cloud.OutgoingSharesAllPage
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.data.users.UserRepository
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.grpc.Status
import io.mockk.coEvery
import io.mockk.coVerify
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
class MyOutgoingSharesViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repository = mockk<SharedRepository>()
    private val users = mockk<UserRepository>()

    @Test
    fun `missing append clears protected shares and retry starts from the first page`() = runTest {
        val original = share("file-grant", "file-1")
        val retry = share("retry-grant", "file-2")
        val folder = OutgoingFolderShareRaw("folder-grant", "dir-1", "Shared folder", 7L, 10L)
        val owner = User.newBuilder().setId(7L).setUsername("owner").build()
        val cursors = mutableListOf<Pair<Long?, String>>()
        var rootRequests = 0
        coEvery { repository.listMyOutgoingSharesAll(any(), any(), any()) } coAnswers {
            val cursor = secondArg<Long?>()
            val grantId = thirdArg<String>()
            cursors += cursor to grantId
            if (cursor == null) {
                rootRequests++
                if (rootRequests == 1) OutgoingSharesAllPage(listOf(original), 100L, "first")
                else OutgoingSharesAllPage(listOf(retry), null, "")
            } else {
                throw Status.NOT_FOUND.asRuntimeException()
            }
        }
        coEvery { repository.listMyOutgoingFolderShares() } returns listOf(folder)
        coEvery { users.listByIds(any()) } returns listOf(owner)
        coEvery { repository.revokeUserShare(any()) } returns Unit
        coEvery { repository.revokeFolderUserShare(any()) } returns Unit
        val viewModel = MyOutgoingSharesViewModel(repository, users, hasNetwork = { true })

        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertTrue(viewModel.state.value.groups.isEmpty())
        assertTrue(viewModel.state.value.folderGroups.isEmpty())
        assertTrue(viewModel.state.value.users.isEmpty())
        assertFalse(viewModel.state.value.canLoadMore)
        assertFalse(viewModel.state.value.appendFailed)
        assertEquals(R.string.cloud_error_not_found, viewModel.state.value.listErrorRes)

        viewModel.revoke("file-grant")
        viewModel.revokeFolder("folder-grant")
        runCurrent()
        coVerify(exactly = 0) { repository.revokeUserShare(any()) }
        coVerify(exactly = 0) { repository.revokeFolderUserShare(any()) }

        viewModel.retry()
        runCurrent()

        assertEquals(listOf(null to "", 100L to "first", null to ""), cursors)
        assertEquals(listOf("retry-grant"), viewModel.state.value.groups.flatMap { it.recipients }.map { it.grantId })
    }

    @Test
    fun `transient append keeps protected shares and retries the same cursor`() = runTest {
        val original = share("file-grant", "file-1")
        val appended = share("second-grant", "file-2")
        val folder = OutgoingFolderShareRaw("folder-grant", "dir-1", "Shared folder", 7L, 10L)
        val owner = User.newBuilder().setId(7L).setUsername("owner").build()
        val cursors = mutableListOf<Pair<Long?, String>>()
        var appendRequests = 0
        coEvery { repository.listMyOutgoingSharesAll(any(), any(), any()) } coAnswers {
            val cursor = secondArg<Long?>()
            val grantId = thirdArg<String>()
            cursors += cursor to grantId
            when (cursor) {
                null -> OutgoingSharesAllPage(listOf(original), 100L, "first")
                else -> {
                    if (appendRequests++ == 0) throw Status.UNAVAILABLE.asRuntimeException()
                    OutgoingSharesAllPage(listOf(appended), null, "")
                }
            }
        }
        coEvery { repository.listMyOutgoingFolderShares() } returns listOf(folder)
        coEvery { users.listByIds(any()) } returns listOf(owner)
        val viewModel = MyOutgoingSharesViewModel(repository, users, hasNetwork = { true })

        viewModel.reload()
        runCurrent()
        viewModel.loadMore()
        runCurrent()

        assertEquals(listOf("file-1"), viewModel.state.value.groups.map { it.file.id })
        assertEquals(listOf(folder.directoryId), viewModel.state.value.folderGroups.map { it.directoryId })
        assertEquals(mapOf(7L to owner), viewModel.state.value.users)
        assertTrue(viewModel.state.value.canLoadMore)
        assertTrue(viewModel.state.value.appendFailed)

        viewModel.retry()
        runCurrent()

        assertEquals(listOf(null to "", 100L to "first", 100L to "first"), cursors)
        assertEquals(listOf("file-1", "file-2"), viewModel.state.value.groups.map { it.file.id })
        assertFalse(viewModel.state.value.appendFailed)
    }

    private fun share(grantId: String, fileId: String) = OutgoingShareRaw(
        grantId = grantId,
        asset = MediaAsset(
            id = fileId,
            fileName = "$fileId.bin",
            fileSize = 1L,
            kind = CloudMediaKind.OTHER,
            previews = emptyList(),
            createdAtMillis = 0L,
        ),
        recipientUserId = 7L,
        sharedAtMillis = 10L,
    )
}
