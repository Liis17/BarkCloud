package com.barkfluff.BarkCloud.data.offline

import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.FileCacheKey
import com.barkfluff.BarkCloud.net.DownloadHttpException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineSynchronizerTest {
    private fun page(vararg files: String, subdirs: List<String> = emptyList()) = FakeRemote.Page(files.toList(), subdirs)

    @Test
    fun `folder is saved with nested folders and an empty page is not the end`() = runTest {
        val h = harness()
        h.remote.directories["root"] = listOf(page("a", subdirs = listOf("sub")), page(), page("b"))
        h.remote.directories["sub"] = listOf(page("c"))
        h.library.saveDirectories(listOf("root" to "Папка"))

        assertFalse(h.sync(manualOnly = true))

        assertEquals(setOf("a", "b", "c"), h.savedFileIds())
        assertEquals(listOf("sub"), h.dao.state.value.directories.map { it.directoryId })
        assertEquals("sub", h.dao.state.value.files.single { it.fileId == "c" }.directoryId)
        with(h.root("root")) {
            assertEquals(OfflineRootState.READY, state)
            assertFalse(manual)
            assertEquals(h.now, syncedAtMillis)
        }
    }

    @Test
    fun `album continues past an empty page and saves pictures`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a"), emptyList(), listOf("b"))
        h.library.saveAlbum("album", "Альбом")
        h.library.saveFile(asset("p", pictures = true))

        h.sync()

        assertEquals(setOf("a", "b"), h.content("album"))
        assertEquals(setOf("a", "b", "p"), h.savedFileIds())
        assertTrue(h.loader.loaded.containsAll(listOf("large-p", "jpeg-p")))
        assertFalse("small-p" in h.loader.loaded)
    }

    @Test
    fun `new files are added and missing ones go only after two full passes`() = runTest {
        val h = harness()
        h.remote.directories["root"] = listOf(page("a", "b"))
        h.library.saveDirectories(listOf("root" to "root"))
        h.sync()
        h.remote.directories["root"] = listOf(page("a", "c"))
        h.remote.calls.clear()

        h.sync()

        assertEquals(2, h.remote.calls.size)
        assertEquals(setOf("a", "c"), h.savedFileIds())
        assertEquals(2, h.diskFiles().size)
    }

    @Test
    fun `file missed by one pass because it was renamed between pages stays`() = runTest {
        val h = harness()
        h.remote.directories["root"] = listOf(page("a"), page("b"))
        h.library.saveDirectories(listOf("root" to "root"))
        h.sync()
        // Первый обход не видит b: его переименовали на уже прочитанную страницу.
        h.remote.calls.clear()
        h.remote.beforeCall = { call ->
            h.remote.directories["root"] = if (h.remote.calls.count { it == "directory:root:0" } < 2 && call.endsWith(":1")) {
                listOf(page("b", "a"), page())
            } else h.remote.directories.getValue("root")
        }

        h.sync()

        assertEquals(4, h.remote.calls.size)
        assertEquals(setOf("a", "b"), h.savedFileIds())
        assertEquals(setOf("a", "b"), h.content("root"))
        assertEquals("b не скачивается заново", 1, h.loader.loaded.count { it == "b" })
    }

    @Test
    fun `file seen only by the first pass stays too`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "b", "c"))
        h.library.saveAlbum("album", "album")
        h.sync()
        h.remote.calls.clear()
        h.remote.beforeCall = {
            h.remote.albums["album"] = if (h.remote.calls.size == 1) listOf(listOf("a", "b")) else listOf(listOf("a", "c"))
        }

        h.sync()

        assertEquals(setOf("a", "b", "c"), h.savedFileIds())
    }

    @Test
    fun `failure in the middle of a pass publishes nothing`() = runTest {
        val h = harness()
        h.remote.directories["root"] = listOf(page("a"), page("b"))
        h.library.saveDirectories(listOf("root" to "root"))
        h.sync()
        h.remote.directories["root"] = listOf(page("new"), page())
        h.remote.beforeCall = { if (it.endsWith(":1")) throw IOException("обрыв") }

        assertTrue(h.sync())

        assertEquals(setOf("a", "b"), h.content("root"))
        assertEquals(setOf("a", "b"), h.savedFileIds())
        assertEquals(OfflineRootState.READY, h.root("root").state)
    }

    @Test
    fun `failure of the second pass keeps everything`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "b"))
        h.library.saveAlbum("album", "album")
        h.sync()
        h.remote.albums["album"] = listOf(listOf("a"))
        h.remote.calls.clear()
        h.remote.beforeCall = { if (h.remote.calls.size == 2) throw IOException("обрыв") }

        assertTrue(h.sync())

        assertEquals(setOf("a", "b"), h.savedFileIds())
    }

    @Test
    fun `nested folder deleted during the pass does not remove the root`() = runTest {
        val h = harness()
        h.remote.directories["root"] = listOf(page("a", subdirs = listOf("sub")))
        h.remote.directories["sub"] = listOf(page("b"))
        h.library.saveDirectories(listOf("root" to "root"))
        h.sync()
        h.remote.directories.remove("sub")

        assertTrue(h.sync())

        assertEquals(setOf("a", "b"), h.savedFileIds())
    }

    @Test
    fun `deleted source removes its copy but keeps files of other roots`() = runTest {
        val h = harness()
        h.remote.albums["one"] = listOf(listOf("shared", "a"))
        h.remote.albums["two"] = listOf(listOf("shared", "b"))
        h.library.saveAlbum("one", "one")
        h.library.saveAlbum("two", "two")
        h.sync()
        assertEquals("Общий файл скачан один раз", 1, h.loader.loaded.count { it == "shared" })
        assertEquals(3, h.diskFiles().size)
        h.remote.albums.remove("one")

        assertFalse(h.sync())

        assertEquals(listOf("two"), h.roots().map { it.targetId })
        assertEquals(setOf("shared", "b"), h.savedFileIds())
        assertEquals(2, h.diskFiles().size)
    }

    @Test
    fun `pass started before a new request is not published`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("old"))
        h.library.saveAlbum("album", "album")
        val gate = CompletableDeferred<Unit>()
        h.remote.beforeCall = { if (h.remote.calls.size == 1) gate.await() }
        val published = mutableListOf<List<String>>()
        val watcher = backgroundScope.launch { h.dao.state.collect { s -> published += s.files.map { it.fileId } } }
        val work = async { h.sync(manualOnly = true) }
        runCurrent()
        h.library.refresh(listOf(h.root("album").id))
        // Старый обход получит прежний ответ уже после нового запроса.
        val calls = h.remote.calls
        h.remote.beforeCall = { if (calls.size == 2) h.remote.albums["album"] = listOf(listOf("new")) }
        gate.complete(Unit)

        assertFalse(work.await())
        watcher.cancelAndJoin()

        assertFalse(listOf("old") in published)
        assertEquals(setOf("new"), h.savedFileIds())
        assertFalse(h.root("album").manual)
    }

    @Test
    fun `two works on one root run in turn and the older result does not win`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a"))
        h.library.saveAlbum("album", "album")
        val gate = CompletableDeferred<Unit>()
        h.remote.beforeCall = { if (h.remote.calls.size == 1) gate.await() }
        val first = async { h.sync() }
        runCurrent()
        val second = async { h.sync() }
        runCurrent()
        assertEquals("Вторая работа ждёт первую", 1, h.remote.calls.size)
        h.remote.beforeCall = { if (h.remote.calls.size == 2) h.remote.albums["album"] = listOf(listOf("a", "b")) }
        gate.complete(Unit)
        first.await()
        second.await()

        assertEquals(setOf("a", "b"), h.savedFileIds())
    }

    @Test
    fun `account change during the pass publishes nothing`() = runTest {
        for (next in listOf(ACCOUNT_B, CacheScope("other", "a"), null)) {
            val h = harness()
            h.remote.albums["album"] = listOf(listOf("a"))
            h.library.saveAlbum("album", "album")
            h.remote.beforeCall = { h.scope = next }

            assertFalse(h.sync())

            assertTrue(h.content("album").isEmpty())
            assertTrue(h.savedFileIds().isEmpty())
            assertEquals(1, h.remote.calls.size)
        }
    }

    @Test
    fun `file downloaded for the previous account is not published`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        h.loader.before = { started.complete(Unit); gate.await() }
        val work = async { h.sync() }
        started.await()
        h.scope = ACCOUNT_B
        h.library.discardOtherScopes()
        gate.complete(Unit)

        assertFalse(work.await())

        assertTrue(h.roots().isEmpty())
        assertTrue(h.dao.files.entries.value.isEmpty())
        assertTrue(h.diskFiles().isEmpty())
    }

    @Test
    fun `sign-out during a download leaves nothing behind and does not hang`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        val started = CompletableDeferred<Unit>()
        h.loader.before = { started.complete(Unit); awaitCancellation() }
        val work = async { h.sync() }
        started.await()
        h.scope = null
        h.library.clear()

        assertFalse(work.await())

        assertTrue(h.roots().isEmpty())
        assertTrue(h.diskFiles().isEmpty())
    }

    @Test
    fun `root removed during a download does not leave its file`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.loader.before = { h.library.remove(listOf(h.root("a").id)) }

        assertFalse(h.sync())

        assertTrue(h.savedFileIds().isEmpty())
        assertTrue(h.diskFiles().isEmpty())
    }

    @Test
    fun `download stops when less than the reserve would remain`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "b"))
        h.library.saveAlbum("album", "album")
        h.usableSpace = OfflineSynchronizer.RESERVED_BYTES + 3
        h.loader.before = { h.usableSpace -= 3 }

        assertFalse(h.sync())

        assertEquals(setOf("a"), h.savedFileIds())
        assertEquals(OfflineRootState.NO_SPACE, h.root("album").state)
        assertFalse(h.root("album").manual)
    }

    @Test
    fun `system stop keeps ready files, removes the partial one and the next run continues`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "b"))
        h.library.saveAlbum("album", "album")
        val started = CompletableDeferred<Unit>()
        h.loader.before = { if (it.key.fileId == "b") { started.complete(Unit); awaitCancellation() } }
        val work = launch { h.sync(manualOnly = true) }
        started.await()
        assertEquals(2, h.diskFiles().size)

        work.cancelAndJoin()
        h.library.interrupted(ACCOUNT_A, byUser = false)
        runCurrent()

        assertEquals(1, h.diskFiles().size)
        assertEquals(setOf("a"), h.savedFileIds())
        assertEquals(OfflineRootState.PAUSED, h.root("album").state)
        assertTrue(h.root("album").manual)

        h.loader.before = {}
        h.sync(manualOnly = true)
        assertEquals(OfflineRootState.READY, h.root("album").state)
        assertEquals(1, h.loader.loaded.count { it == "a" })
    }

    @Test
    fun `cancel by the user drops the manual request`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        h.loader.before = { requests.tryEmit(Unit); awaitCancellation() }

        assertEquals(OfflineSyncOutcome.CANCELLED_BY_USER, runCancellableSync(requests) { h.sync(manualOnly = true) })
        h.library.interrupted(ACCOUNT_A, byUser = true)

        assertEquals(OfflineRootState.STOPPED, h.root("a").state)
        assertFalse(h.root("a").manual)
    }

    @Test
    fun `background does not download what the user stopped until it is requested again`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a"))
        h.library.saveAlbum("album", "album")
        h.library.saveFile(asset("b"))
        h.library.interrupted(ACCOUNT_A, byUser = true)

        assertFalse(h.sync())

        assertTrue(h.loader.loaded.isEmpty())
        assertEquals(setOf(OfflineRootState.STOPPED), h.roots().map { it.state }.toSet())

        h.library.refresh(h.roots().map { it.id })
        h.sync()
        assertEquals(setOf("a", "b"), h.savedFileIds())
    }

    @Test
    fun `request made during a work is served by the same work`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.loader.before = {
            if (it.key.fileId == "a") {
                h.library.saveFile(asset("b"))
                throw IOException("обрыв")
            }
        }

        assertTrue(h.sync(manualOnly = true))

        assertEquals("Новый запрос не ждёт паузы повтора", setOf("b"), h.savedFileIds())
        assertEquals("Неудача не повторяется в той же работе", OfflineRootState.INCOMPLETE, h.root("a").state)
    }

    @Test
    fun `failed file is retried until the last attempt`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("bad", "good"))
        h.library.saveAlbum("album", "album")
        h.loader.before = { if (it.key.fileId == "bad") throw IOException("HTTP 404") }

        assertTrue(h.sync(manualOnly = true))
        assertEquals(setOf("good"), h.savedFileIds())
        assertTrue(h.root("album").manual)

        assertFalse(h.sync(manualOnly = true, lastAttempt = true))
        assertEquals(OfflineRootState.INCOMPLETE, h.root("album").state)
        assertFalse(h.root("album").manual)
    }

    @Test
    fun `failed picture is retried like the original`() = runTest {
        for (picture in listOf("large-p", "jpeg-p")) {
            val h = harness()
            h.library.saveFile(asset("p", pictures = true))
            h.loader.before = { if (it.sourceUrl == picture) throw IOException("обрыв") }

            assertTrue(picture, h.sync(manualOnly = true))
            assertEquals(picture, OfflineRootState.INCOMPLETE, h.root("p").state)
            assertTrue(picture, h.root("p").manual)

            h.loader.before = {}
            assertFalse(picture, h.sync(manualOnly = true))
            assertEquals(picture, OfflineRootState.READY, h.root("p").state)
            assertEquals(picture, setOf("p", "large-p", "jpeg-p"), h.loader.loaded.toSet())
            assertEquals(picture, 3, h.loader.loaded.size)
        }
    }

    @Test
    fun `picture missing on the server does not keep the file from being ready`() = runTest {
        for (code in listOf(404, 410)) {
            val h = harness()
            h.library.saveFile(asset("p", pictures = true))
            h.loader.before = { if (it.sourceUrl != null) throw DownloadHttpException(code) }

            assertFalse(h.sync(manualOnly = true))

            assertEquals(OfflineRootState.READY, h.root("p").state)
            assertFalse(h.root("p").manual)
        }
    }

    @Test
    fun `picture is not taken from the reserve silently`() = runTest {
        val h = harness()
        h.library.saveFile(asset("p", pictures = true))
        h.usableSpace = OfflineSynchronizer.RESERVED_BYTES + 3
        h.loader.before = { h.usableSpace -= 4 }

        assertFalse(h.sync())

        assertEquals(setOf("p"), h.loader.loaded.toSet())
        assertEquals(OfflineRootState.NO_SPACE, h.root("p").state)
    }

    @Test
    fun `manual work skips what was not requested`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.library.saveFile(asset("b"))
        h.sync(manualOnly = true)
        h.remote.albums["album"] = listOf(listOf("c"))
        h.library.saveAlbum("album", "album")
        h.remote.calls.clear()
        var downloads = 0

        h.sync(manualOnly = true) { downloads++ }

        assertEquals(listOf("album:album:0"), h.remote.calls)
        assertEquals(1, downloads)
    }

    private suspend fun OfflineHarness.savedDayAgo(vararg ids: String) {
        ids.forEach { library.saveFile(asset(it)) }
        sync()
        remote.calls.clear()
        now += 24 * 60 * 60 * 1000L
    }

    @Test
    fun `single files are checked once a day`() = runTest {
        val h = harness()
        h.savedDayAgo("a")

        h.sync()
        assertEquals(listOf("trash:0", "metadata:a"), h.remote.calls)
        h.sync()
        assertEquals(2, h.remote.calls.size)

        h.library.requireFileCheck("a")
        h.sync()
        assertEquals(4, h.remote.calls.size)
    }

    @Test
    fun `single file goes when the server confirms it is gone, whatever the device clock says`() = runTest {
        val h = harness()
        val savedAt = h.now
        h.savedDayAgo("missing", "trashed", "restored", "fast-clock", "untouched")
        h.remote.unavailable += "missing"
        h.remote.live += "restored"
        h.remote.trash = listOf(
            listOf(trashed("trashed", savedAt + 20), trashed("restored", savedAt + 10)),
            listOf(trashed("other", savedAt - 10)),
            // Часы устройства спешили: по ним файл удалён раньше, чем сохранён.
            listOf(trashed("fast-clock", savedAt - 20)),
        )

        assertFalse(h.sync())

        assertEquals(setOf("restored", "untouched"), h.savedFileIds())
        assertFalse("live:untouched" in h.remote.calls)
    }

    @Test
    fun `errors of the check delete nothing`() = runTest {
        for (failing in listOf("trash:0", "metadata:a", "live:a")) {
            val h = harness()
            val savedAt = h.now
            h.savedDayAgo("a", "b")
            h.remote.trash = listOf(listOf(trashed("a", savedAt + 1)))
            h.remote.beforeCall = { if (it == failing) throw IOException("нет сети") }

            assertTrue(failing, h.sync())

            assertEquals(failing, setOf("a", "b"), h.savedFileIds())
            assertTrue(failing, h.root("a").checkedAtMillis < h.now)
        }
    }

    @Test
    fun `deleted file is hidden at once and leaves the disk after the last reader`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.sync()
        val key = FileCacheKey.original(ACCOUNT_A, "a")
        val first = checkNotNull(h.files.pin(key))
        val second = checkNotNull(h.files.pin(key))

        h.library.removeTargets(OfflineRootKind.FILE, listOf("a"))

        assertNull(h.files.pin(key))
        h.files.unpin(first.pin)
        assertTrue(second.file.isFile)
        h.files.unpin(second.pin)
        assertFalse(second.file.exists())
    }

    @Test
    fun `file saved again while it was being read is not deleted with the old reader`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.sync()
        val key = FileCacheKey.original(ACCOUNT_A, "a")
        val reader = checkNotNull(h.files.pin(key))
        h.library.removeTargets(OfflineRootKind.FILE, listOf("a"))
        h.library.saveFile(asset("a"))
        h.sync()

        h.files.unpin(reader.pin)

        assertNotNull(h.files.get(key))
        assertTrue(reader.file.isFile)
    }
}
