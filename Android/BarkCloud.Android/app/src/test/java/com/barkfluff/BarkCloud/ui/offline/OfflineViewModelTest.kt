package com.barkfluff.BarkCloud.ui.offline

import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.offline.ACCOUNT_B
import com.barkfluff.BarkCloud.data.offline.FakeRemote
import com.barkfluff.BarkCloud.data.offline.OfflineProgress
import com.barkfluff.BarkCloud.data.offline.asset
import com.barkfluff.BarkCloud.data.offline.harness
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test
    fun `roots show state, size and progress`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "bb"))
        h.library.saveAlbum("album", "Альбом")
        val vm = OfflineViewModel(h.library)
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        assertEquals(R.string.offline_status_pending, vm.state.value.items.single().statusRes)

        h.sync()
        advanceUntilIdle()
        with(vm.state.value) {
            assertEquals(R.string.offline_status_ready, items.single().statusRes)
            assertEquals(2, items.single().savedFiles)
            assertEquals(2, items.single().totalFiles)
            assertEquals(3L, sizeBytes)
        }

        h.library.setProgress(h.root("album").id, OfflineProgress(1, 2))
        advanceUntilIdle()
        assertEquals(R.string.offline_status_updating, vm.state.value.items.single().statusRes)
    }

    @Test
    fun `refresh asks for manual work and remove deletes the copy`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.library.saveFile(asset("b"))
        h.sync()
        val vm = OfflineViewModel(h.library)
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        val requests = h.syncRequests

        vm.refresh()
        advanceUntilIdle()
        assertTrue(h.roots().all { it.manual })
        assertEquals(requests + 1, h.syncRequests)
        assertEquals("a", vm.file(h.root("a").id)?.fileId)

        vm.remove(h.root("a").id)
        advanceUntilIdle()
        assertEquals(setOf("b"), h.savedFileIds())

        vm.removeAll()
        advanceUntilIdle()
        assertTrue(vm.state.value.items.isEmpty())
        assertTrue(h.diskFiles().isEmpty())
    }

    @Test
    fun `saved folder opens level by level without the server`() = runTest {
        val h = harness()
        h.remote.directories["root"] = listOf(FakeRemote.Page(listOf("a"), listOf("sub")))
        h.remote.directories["sub"] = listOf(FakeRemote.Page(listOf("b")))
        h.library.saveDirectories(listOf("root" to "Папка"))
        h.sync()
        h.remote.calls.clear()
        val vm = OfflineContentViewModel(h.library)
        val rootId = h.root("root").id

        vm.start(rootId, "")
        val top = vm.state.first { !it.isLoading }
        assertEquals(listOf("sub"), top.directories.map { it.id })
        assertEquals(listOf("a"), top.files.map { it.fileId })

        vm.start(rootId, "sub")
        val nested = vm.state.first { state -> state.files.any { it.fileId == "b" } }
        assertTrue(nested.directories.isEmpty())
        assertTrue(h.remote.calls.isEmpty())
    }

    @Test
    fun `another account does not see the content`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a"))
        h.library.saveAlbum("album", "Альбом")
        h.sync()
        val vm = OfflineContentViewModel(h.library)
        backgroundScope.launch { vm.state.collect {} }
        vm.start(h.root("album").id, "")
        advanceUntilIdle()
        assertEquals(1, vm.state.value.files.size)

        h.scope = ACCOUNT_B
        h.library.scopeChanged()
        runCurrent()
        advanceUntilIdle()

        assertTrue(vm.state.value.files.isEmpty())
    }
}
