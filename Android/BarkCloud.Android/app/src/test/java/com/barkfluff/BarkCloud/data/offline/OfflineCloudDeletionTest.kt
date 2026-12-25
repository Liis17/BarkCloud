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
import java.io.IOException

/** Удаление в этом приложении: доказанное ответом сервера исчезает сразу, остальное — после сверки с ним. */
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
        val h = harness()
        h.saved()

        h.cloudDeleted(CloudLibraryChange.FileDeleted("b"))

        assertEquals(setOf("root", "deep", "album", "x"), h.targets())
        assertEquals(setOf("a", "c"), h.content("root"))
        assertEquals(setOf("a", "x"), h.content("album"))
        assertEquals(setOf("a", "c", "x"), h.savedFileIds())
        assertTrue(h.remote.calls.isEmpty())
    }

    @Test
    fun `file leaves every place with its last live entry`() = runTest {
        for (fileId in listOf("b", null)) {
            val h = harness()
            h.saved()

            h.cloudDeleted(CloudLibraryChange.EntryDeleted("entry-b", fileId))

            assertEquals(setOf("root", "deep", "album", "x"), h.targets())
            assertEquals(setOf("a", "c"), h.content("root"))
            assertEquals(setOf("a", "x"), h.content("album"))
            assertEquals(setOf("a", "c", "x"), h.savedFileIds())
            assertEquals(listOf("live:b"), h.remote.calls)
        }
    }

    @Test
    fun `file with another live entry loses only the deleted one`() = runTest {
        val h = harness()
        h.saved()
        h.remote.live += "b"

        h.cloudDeleted(CloudLibraryChange.EntryDeleted("entry-b", "b"))

        assertEquals(setOf("root", "deep", "album", "b", "x"), h.targets())
        assertEquals(setOf("a", "c"), h.content("root"))
        assertEquals(setOf("a", "b", "x"), h.content("album"))
        assertEquals(setOf("a", "b", "c", "x"), h.savedFileIds())
    }

    @Test
    fun `live entry in a stopped folder stays without downloads`() = runTest {
        val h = harness()
        h.remote.directories["p"] = page("f")
        h.library.saveDirectories(listOf("p" to "p"))
        h.sync()
        h.library.refresh(listOf(h.root("p").id))
        h.library.interrupted(ACCOUNT_A, byUser = true)
        h.remote.live += "f"
        val loaded = h.loader.loaded.size

        h.cloudDeleted(CloudLibraryChange.EntryDeleted("entry-other", "f"))
        h.sync()

        assertEquals(setOf("f"), h.content("p"))
        assertEquals(setOf("f"), h.savedFileIds())
        assertEquals(OfflineRootState.STOPPED, h.root("p").state)
        assertEquals(loaded, h.loader.loaded.size)
    }

    @Test
    fun `saved folder is removed at once and its contents after the pass of the parent`() = runTest {
        val h = harness()
        h.saved()
        h.remote.live += listOf("b", "x")
        h.remote.directories["sub"] = page("b")
        h.remote.directories.remove("deep")

        h.cloudDeleted(CloudLibraryChange.DirectoryDeleted("deep"))

        assertEquals(setOf("root", "album", "b", "x"), h.targets())
        assertEquals(setOf("a", "b", "c"), h.content("root"))
        h.sync()
        assertEquals(setOf("a", "b"), h.content("root"))
        assertEquals(setOf("a", "b", "x"), h.savedFileIds())
    }

    @Test
    fun `file and subfolder moved out of the deleted folder stay`() = runTest {
        val h = harness()
        h.remote.directories["p"] = page("f", subdirs = listOf("moved", "nested"))
        h.remote.directories["moved"] = page("m")
        h.remote.directories["nested"] = page("n")
        h.library.saveDirectories(listOf("p" to "p", "moved" to "moved", "nested" to "nested"))
        h.library.saveFile(asset("f"))
        h.library.saveFile(asset("n"))
        h.sync()
        // f и moved перенесли, затем удалили p вместе с оставшейся nested.
        h.remote.live += "f"
        h.remote.directories.remove("p")
        h.remote.directories.remove("nested")

        h.cloudDeleted(CloudLibraryChange.DirectoryDeleted("p"))

        assertEquals(setOf("moved", "f"), h.targets())
        assertEquals(setOf("f", "m"), h.savedFileIds())
        h.sync()
        assertEquals(setOf("moved", "f"), h.targets())
        assertEquals(setOf("f", "m"), h.savedFileIds())
    }

    @Test
    fun `failed check deletes nothing and is repeated by any next update`() = runTest {
        for (stopped in listOf(false, true)) {
            val h = harness()
            h.remote.directories["sub"] = page("s")
            h.library.saveDirectories(listOf("sub" to "sub"))
            h.library.saveFile(asset("f"))
            h.sync()
            if (stopped) {
                h.library.refresh(h.roots().map { it.id })
                h.library.interrupted(ACCOUNT_A, byUser = true)
            }
            h.remote.directories.remove("sub")
            h.remote.beforeCall = { throw IOException("нет сети") }

            h.cloudDeleted(CloudLibraryChange.DirectoryDeleted("p"))

            assertEquals(setOf("sub", "f"), h.targets())
            assertEquals(setOf("s", "f"), h.savedFileIds())
            assertEquals(true, h.library.dueWork()?.refreshable)

            h.remote.beforeCall = {}
            assertFalse(h.sync(manualOnly = true))
            assertTrue(h.roots().isEmpty())
            assertTrue(h.savedFileIds().isEmpty())
        }
    }

    @Test
    fun `late answer does not remove a file saved again`() = runTest {
        val h = harness()
        h.library.saveFile(asset("f"))
        h.sync()
        h.remote.beforeCall = { if (it == "live:f") h.library.saveFile(asset("f")) }

        h.cloudDeleted(CloudLibraryChange.EntryDeleted("entry-f", "f"))

        assertEquals(setOf("f"), h.targets())
        assertEquals(setOf("f"), h.savedFileIds())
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
    fun `check started before the deletion does not replace the next one`() = runTest {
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
