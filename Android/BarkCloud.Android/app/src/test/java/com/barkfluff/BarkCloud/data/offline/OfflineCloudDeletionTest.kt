package com.barkfluff.BarkCloud.data.offline

import com.barkfluff.BarkCloud.data.cache.FileCacheKey
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Удалённое в этом приложении исчезает с устройства сразу, без обращений к серверу. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineCloudDeletionTest {
    private fun page(vararg files: String, subdirs: List<String> = emptyList()) = listOf(FakeRemote.Page(files.toList(), subdirs))

    /** Папка root (a, sub (b, deep (c))), альбом (a, b, x), отдельные файлы b и x, отдельно сохранённая папка deep. */
    private suspend fun OfflineHarness.saved() {
        remote.directories["root"] = page("a", subdirs = listOf("sub"))
        remote.directories["sub"] = page("b", subdirs = listOf("deep"))
        remote.directories["deep"] = page("c")
        remote.albums["album"] = listOf(listOf("a", "b", "x"))
        library.saveDirectories(listOf("root" to "root", "deep" to "deep"))
        library.saveAlbum("album", "album")
        library.saveFile(asset("b"))
        library.saveFile(asset("x"))
        sync()
        remote.calls.clear()
    }

    private fun OfflineHarness.targets() = roots().map { it.targetId }.toSet()

    @Test
    fun `deleted file leaves every place at once`() = runTest {
        for (change in listOf(
            CloudLibraryChange.FileDeleted("b"),
            CloudLibraryChange.EntryDeleted("entry-b", "b"),
            CloudLibraryChange.EntryDeleted("entry-b", null),
        )) {
            val h = harness()
            h.saved()

            h.library.cloudDeleted(change)

            assertEquals(setOf("root", "deep", "album", "x"), h.targets())
            assertEquals(setOf("a", "c"), h.content("root"))
            assertEquals(setOf("a", "x"), h.content("album"))
            assertEquals(setOf("a", "c", "x"), h.savedFileIds())
            assertTrue(h.remote.calls.isEmpty())
        }
    }

    @Test
    fun `deleted folder goes with its subtree`() = runTest {
        val h = harness()
        h.saved()

        h.library.cloudDeleted(CloudLibraryChange.DirectoryDeleted("sub"))

        assertEquals(setOf("root", "album", "x"), h.targets())
        assertEquals(setOf("a"), h.content("root"))
        assertEquals(setOf("a", "x"), h.content("album"))
        assertTrue(h.dao.state.value.directories.isEmpty())
        assertEquals(setOf("a", "x"), h.savedFileIds())
    }

    @Test
    fun `saved folder itself is removed and unrelated data stays`() = runTest {
        val h = harness()
        h.saved()

        h.library.cloudDeleted(CloudLibraryChange.DirectoryDeleted("deep"))

        assertEquals(setOf("root", "album", "b", "x"), h.targets())
        assertEquals(setOf("a", "b"), h.content("root"))
        assertEquals(setOf("a", "b", "x"), h.savedFileIds())
    }

    @Test
    fun `file saved separately is checked after its unknown folder was deleted`() = runTest {
        val h = harness()
        h.library.saveFile(asset("lonely"))
        h.sync()
        h.remote.trash = listOf(listOf(trashed("lonely", h.now)))

        h.library.cloudDeleted(CloudLibraryChange.DirectoryDeleted("elsewhere"))
        assertEquals(setOf("lonely"), h.savedFileIds())
        h.sync()

        assertTrue(h.savedFileIds().isEmpty())
    }

    @Test
    fun `file with another live entry returns with the next update`() = runTest {
        val h = harness()
        h.saved()

        h.library.cloudDeleted(CloudLibraryChange.EntryDeleted("entry-elsewhere", "a"))
        assertFalse("a" in h.savedFileIds())
        h.sync()

        assertTrue("a" in h.content("root"))
        assertTrue("a" in h.savedFileIds())
    }

    @Test
    fun `pass started before the deletion does not return the file`() = runTest {
        val h = harness()
        h.saved()
        val gate = CompletableDeferred<Unit>()
        val oldAlbum = h.remote.albums.getValue("album")
        h.library.refresh(listOf(h.root("album").id))
        h.remote.beforeCall = { if (h.remote.calls.size == 1) gate.await() }
        val published = mutableListOf<Set<String>>()
        val work = async { h.sync(manualOnly = true) }
        runCurrent()

        h.library.cloudDeleted(CloudLibraryChange.FileDeleted("b"))
        // Первый ответ сервер отдал ещё до удаления, следующие — после.
        val watcher = backgroundScope.async {
            h.dao.state.collect { state -> published += state.files.map { it.fileId }.toSet() }
        }
        runCurrent()
        h.remote.beforeCall = { if (h.remote.calls.size == 2) h.remote.albums["album"] = listOf(oldAlbum.single() - "b") }
        gate.complete(Unit)
        work.await()
        watcher.cancel()

        assertFalse(published.any { "b" in it })
        assertEquals(setOf("a", "x"), h.content("album"))
        assertFalse("b" in h.savedFileIds())
    }

    @Test
    fun `file being downloaded when it was deleted is not left on the device`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "b"))
        h.library.saveAlbum("album", "album")
        h.loader.before = {
            if (it.key.fileId == "b") {
                h.remote.albums["album"] = listOf(listOf("a"))
                h.library.cloudDeleted(CloudLibraryChange.FileDeleted("b"))
            }
        }

        assertFalse(h.sync(manualOnly = true))

        assertEquals(setOf("a"), h.savedFileIds())
        assertEquals(1, h.diskFiles().size)
        assertEquals(OfflineRootState.READY, h.root("album").state)
    }

    @Test
    fun `check started before the deletion does not postpone the next one`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.sync()
        h.now += 24 * 60 * 60 * 1000L
        h.remote.beforeCall = { if (it == "metadata:a") h.library.cloudDeleted(CloudLibraryChange.DirectoryDeleted("elsewhere")) }

        h.sync()

        assertEquals(0L, h.root("a").checkedAtMillis)
    }

    @Test
    fun `opened file lives until its last reader`() = runTest {
        val h = harness()
        h.saved()
        val key = FileCacheKey.original(ACCOUNT_A, "b")
        val reader = checkNotNull(h.files.pin(key))

        h.library.cloudDeleted(CloudLibraryChange.FileDeleted("b"))

        assertNull(h.files.pin(key))
        assertTrue(reader.file.isFile)
        h.files.unpin(reader.pin)
        assertFalse(reader.file.exists())
    }
}
