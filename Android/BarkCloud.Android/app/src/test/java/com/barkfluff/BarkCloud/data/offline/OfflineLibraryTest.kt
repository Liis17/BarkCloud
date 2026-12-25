package com.barkfluff.BarkCloud.data.offline

import coil3.fetch.SourceFetchResult
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.CloudImageFetcher
import com.barkfluff.BarkCloud.data.cache.FileCacheLoader
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.PlaybackSource
import com.barkfluff.BarkCloud.data.cloud.VideoPlaybackResolver
import com.barkfluff.BarkCloud.data.cache.withCloudJpegView
import com.barkfluff.BarkCloud.data.cache.withCloudOriginal
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineLibraryTest {
    private val offlineNetwork = FileCacheLoader { _, _ -> throw IOException("нет сети") }

    /** Обычный кеш приложения поверх офлайн-хранилища; сети нет. */
    private fun TestScope.cacheOver(h: OfflineHarness) = store(
        Files.createTempDirectory("cache-").toFile(),
        MemoryFileIndex(),
        offlineNetwork,
        StandardTestDispatcher(testScheduler),
        offline = h.files,
    ) { h.scope ?: CacheScope("server", CacheScope.UNKNOWN_ACCOUNT) }

    @Test
    fun `saved file opens without network after the cache is cleared`() = runTest {
        val h = harness()
        val photo = asset("photo", pictures = true)
        val video = asset("video", CloudMediaKind.VIDEO)
        h.library.saveFiles(listOf(photo to "photo.jpg", video to "video.mp4"))
        h.sync()
        val cache = cacheOver(h)
        cache.clearAll()
        val noShared: suspend (String) -> String = { error("общий доступ не нужен") }

        assertEquals("photo", withCloudOriginal(photo, cache, noShared) { it.readText() })
        assertEquals("photo", withCloudJpegView(photo, cache, noShared, photo.jpegViewModel()!!) { it.readText() })
        val playback = VideoPlaybackResolver(cache, mockk(), noShared).resolve(video)
        val file = File(java.net.URI((playback.source as PlaybackSource.Local).uri))

        h.library.remove(h.roots().map { it.id })
        assertEquals("Воспроизведение держит файл", "video", file.readText())
        playback.release()
        assertFalse(file.exists())
    }

    @Test
    fun `preview of any size comes from the saved one and stays while it is decoded`() = runTest {
        val h = harness()
        val photo = asset("photo", pictures = true)
        h.library.saveFile(photo)
        h.sync()
        val fetcher = CloudImageFetcher(photo.previewModel(128)!!, cacheOver(h), { ACCOUNT_A }, null, FileSystem.SYSTEM)

        val source = (fetcher.fetch() as SourceFetchResult).source
        val file = source.file().toFile()
        h.library.remove(h.roots().map { it.id })

        assertTrue(file.isFile)
        source.close()
        runCurrent()
        assertFalse(file.exists())
    }

    @Test
    fun `revoked session closes the data and the same account gets it back`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.sync()
        val cache = cacheOver(h)

        h.scope = null
        h.library.scopeChanged()
        assertTrue(h.library.roots.first().isEmpty())
        assertTrue(h.library.observeFiles(h.root("a").id).first().isEmpty())
        assertTrue(runCatching { cache.withLoadedPinnedOriginal("a", "a.jpg") { it.readText() } }.isFailure)
        h.library.discardOtherScopes()

        h.scope = ACCOUNT_A
        h.library.scopeChanged()
        h.library.discardOtherScopes()
        assertEquals(1, h.library.roots.first().size)
        assertEquals("a", cache.withLoadedPinnedOriginal("a", "a.jpg") { it.readText() })
    }

    @Test
    fun `reading a saved file does not write to the database`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.sync()
        val saved = h.dao.files.entries.value

        // Дольше любого порога, после которого обычный кеш отмечает использование.
        h.now += 24 * 60 * 60 * 1000L
        assertEquals("a", cacheOver(h).withLoadedPinnedOriginal("a", "a.jpg") { it.readText() })

        assertTrue("Лишняя запись перезапустила бы потоки Room", saved === h.dao.files.entries.value)
    }

    @Test
    fun `another account or server removes the data`() = runTest {
        for (next in listOf(ACCOUNT_B, CacheScope("other", "a"))) {
            val h = harness()
            h.library.saveFile(asset("a"))
            h.sync()

            h.scope = next
            h.library.discardOtherScopes()

            assertTrue(h.roots().isEmpty())
            assertTrue(h.diskFiles().isEmpty())
        }
    }

    @Test
    fun `sign-out removes everything`() = runTest {
        val h = harness()
        h.remote.albums["album"] = listOf(listOf("a", "b"))
        h.library.saveAlbum("album", "album")
        h.sync()

        h.scope = null
        h.library.clear()

        assertEquals(FakeOfflineDao.State(), h.dao.state.value)
        assertTrue(h.diskFiles().isEmpty())
    }

    @Test
    fun `nothing is saved until the account is known`() = runTest {
        val h = harness()
        h.scope = null

        assertFalse(h.library.saveFile(asset("a")))

        assertTrue(h.roots().isEmpty())
        assertEquals(0, h.syncRequests)
    }

    @Test
    fun `manual request survives a restart and leftovers are removed`() = runTest {
        val h = harness()
        h.library.saveFile(asset("a"))
        h.library.saveFile(asset("b"))
        h.sync()
        h.library.refresh(listOf(h.root("a").id))
        val leftover = File(h.diskFiles().first().parentFile, "entry-forgotten.jpg").apply { writeText("x") }

        // Удалённый корень, чьи файлы прошлый процесс не успел убрать.
        h.dao.deleteRoot(h.root("b").id)
        val restarted = harness(h.directory, h.dao)
        restarted.library.collectGarbage()

        assertTrue(restarted.root("a").manual)
        assertEquals(setOf("a"), restarted.savedFileIds())
        assertFalse(leftover.exists())
        assertEquals(1, restarted.diskFiles().size)
    }

    @Test
    fun `saving again refreshes the same root`() = runTest {
        val h = harness()
        h.library.saveAlbum("album", "Старое имя")
        val revision = h.root("album").revision
        h.library.saveAlbum("album", "Новое имя")

        assertEquals("Новое имя", h.root("album").name)
        assertFalse(h.root("album").revision == revision)
        assertEquals(2, h.syncRequests)
        assertNull(h.root("album").syncedAtMillis)
    }

    @Test
    fun `opening the app continues the unfinished and refreshes the outdated, but not the stopped`() = runTest {
        val h = harness()
        suspend fun due() = h.library.dueWork()
        assertNull("Ничего не сохранено", due())

        h.library.saveFile(asset("a"))
        assertEquals(OfflineDueWork(manual = true, background = true, refreshable = true), due())

        h.library.interrupted(ACCOUNT_A, byUser = true)
        assertEquals(OfflineDueWork(manual = false, background = false, refreshable = false), due())

        h.library.refresh(listOf(h.root("a").id))
        h.sync()
        assertEquals(OfflineDueWork(manual = false, background = false, refreshable = true), due())
        h.now += 15 * 60 * 1000L
        assertEquals(OfflineDueWork(manual = false, background = true, refreshable = true), due())

        h.scope = null
        assertNull("Сессия закрыта", due())
    }
}
