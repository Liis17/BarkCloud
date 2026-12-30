package com.barkfluff.BarkCloud.ui.common

import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.AlbumItemsPage
import com.barkfluff.BarkCloud.data.cloud.AlbumPage
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.data.cloud.CloudDirectoryPage
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderItemsPage
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderRepository
import com.barkfluff.BarkCloud.data.cloud.DynamicFoldersPage
import com.barkfluff.BarkCloud.data.cloud.FavoritesPage
import com.barkfluff.BarkCloud.data.cloud.MediaPage
import com.barkfluff.BarkCloud.data.cloud.TrashPage
import com.barkfluff.BarkCloud.data.cloud.toTimestamp
import com.barkfluff.BarkCloud.files.ui.FilesRootViewModel
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import com.barkfluff.BarkCloud.ui.albums.AlbumDetailViewModel
import com.barkfluff.BarkCloud.ui.albums.AlbumsViewModel
import com.barkfluff.BarkCloud.ui.favorites.FavoritesViewModel
import com.barkfluff.BarkCloud.ui.files.CloudBrowserViewModel
import com.barkfluff.BarkCloud.ui.media.MediaGridViewModel
import com.barkfluff.BarkCloud.ui.smartfolders.SmartFolderDetailViewModel
import com.barkfluff.BarkCloud.ui.trash.TrashViewModel
import io.grpc.Status
import io.mockk.MockKStubScope
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Подпись «Сохранено …»: самая старая страница, исчезает после ответа сервера. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedListingAgeTest {
    @get:Rule val main = MainDispatcherRule()

    private val cloud = mockk<CloudRepository>()
    private val albums = mockk<AlbumRepository>()
    private val dynamicFolders = mockk<DynamicFolderRepository>()
    private val app = mockk<BarkCloudApplication>(relaxed = true) {
        every { uploadQueue.recentJobs } returns MutableStateFlow(emptyList())
    }

    @Test fun gallery() = runTest {
        coEvery { cloud.listUserMedia(any(), any(), any(), any()) }.answersPages { MediaPage(emptyList(), 1, "next", it) }
        val vm = MediaGridViewModel(app, cloud, CloudMediaKind.PHOTO)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun folder() = runTest {
        coEvery { cloud.listDirectoryPage(any(), any(), any(), any(), any(), any()) }
            .answersPages { CloudDirectoryPage(emptyList(), emptyList(), "next", "next", it) }
        val vm = CloudBrowserViewModel(app, cloud)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun albums() = runTest {
        coEvery { albums.listAlbums(any(), any(), any()) }.answersPages { AlbumPage(emptyList(), 1, "next", it) }
        val vm = AlbumsViewModel(albums)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun album() = runTest {
        coEvery { albums.listItems(any(), any(), any(), any(), any()) }.answersPages { AlbumItemsPage(emptyList(), 1L.toTimestamp(), "next", it) }
        val vm = AlbumDetailViewModel(app, albums, cloud)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun favorites() = runTest {
        coEvery { cloud.listFavorites(any(), any(), any()) }.answersPages { FavoritesPage(emptyList(), 1, "next", it) }
        val vm = FavoritesViewModel(app, albums, cloud)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun trash() = runTest {
        coEvery { cloud.listTrash(any(), any(), any()) }.answersPages { TrashPage(emptyList(), 1L.toTimestamp(), "next", it) }
        val vm = TrashViewModel(app, cloud)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun dynamicFolder() = runTest {
        coEvery { dynamicFolders.listItems(any(), any(), any(), any()) }
            .answersPages { DynamicFolderItemsPage(emptyList(), 1, "next", it) }
        val vm = SmartFolderDetailViewModel(app, albums, dynamicFolders, cloud)
        checkAge(vm::reload, vm::loadMore) { vm.state.value.savedAtMillis }
    }

    @Test fun dynamicFolderList() = runTest {
        coEvery { dynamicFolders.listFolders() } returnsMany
            listOf(DynamicFoldersPage(emptyList(), 2_000), DynamicFoldersPage(emptyList()))
        val vm = FilesRootViewModel(dynamicFolders)
        vm.loadSmartFolders()
        runCurrent()
        assertEquals(2_000L, vm.state.value.smartFoldersSavedAtMillis)
        vm.loadSmartFolders()
        runCurrent()
        assertNull(vm.state.value.smartFoldersSavedAtMillis)
    }

    /** Две сохранённые страницы, сбой, ответ сервера, снова сохранённая страница, отказ в доступе. */
    private fun <T, B> MockKStubScope<T, B>.answersPages(page: (savedAtMillis: Long?) -> T) {
        var call = 0
        coAnswers {
            when (call++) {
                0 -> page(2_000)
                1 -> page(1_000)
                2 -> throw Status.UNAVAILABLE.asRuntimeException()
                3 -> page(null)
                4 -> page(3_000)
                else -> throw Status.PERMISSION_DENIED.asRuntimeException()
            }
        }
    }

    private fun TestScope.checkAge(reload: () -> Unit, loadMore: () -> Unit, savedAt: () -> Long?) {
        reload()
        runCurrent()
        assertEquals(2_000L, savedAt())
        loadMore()
        runCurrent()
        assertEquals("самая старая страница", 1_000L, savedAt())
        reload()
        runCurrent()
        assertEquals("сбой оставляет список и его возраст", 1_000L, savedAt())
        reload()
        runCurrent()
        assertNull("ответ сервера", savedAt())
        loadMore()
        runCurrent()
        assertEquals(3_000L, savedAt())
        reload()
        runCurrent()
        assertNull("нет доступа", savedAt())
    }
}
