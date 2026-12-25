package com.barkfluff.BarkCloud.data.offline

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.FileCacheEntry
import com.barkfluff.BarkCloud.data.cache.FileCacheKey
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.persistence.FileCacheEntryEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Запросы «Доступно офлайн» на настоящей Room (in-memory). Запускается на устройстве или эмуляторе. */
@RunWith(AndroidJUnit4::class)
class OfflineDaoRoomTest {
    private lateinit var database: OfflineDatabase
    private val dao get() = database.offlineDao()

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            OfflineDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = database.close()

    private fun root(id: String, account: String = "a", kind: OfflineRootKind = OfflineRootKind.ALBUM, manual: Boolean = true) =
        OfflineRoot(id, "server", account, kind, "target-$id", id, "revision-$id", manual, OfflineRootState.PENDING, 1L)

    private fun file(rootId: String, fileId: String) = OfflineFile.from(
        rootId,
        MediaAsset(fileId, "$fileId.jpg", 10, CloudMediaKind.PHOTO, emptyList(), 0),
    )

    private fun content(rootId: String, vararg fileIds: String) = OfflineContent(emptyList(), fileIds.map { file(rootId, it) })

    private suspend fun saved(key: FileCacheKey, size: Long) = database.fileCacheEntryDao().upsert(
        FileCacheEntryEntity.from(FileCacheEntry(key, size, 1L, key.storageKey)),
    )

    @Test
    fun publishReplacesContentOnlyForTheSameRevision() = runBlocking {
        dao.insert(root("one"), content("one", "a", "b"))

        assertFalse(dao.publish("one", "stale", content("one", "c")))
        assertEquals(listOf("a", "b"), dao.files("one").map { it.fileId })

        assertTrue(dao.publish("one", "revision-one", content("one", "c", "a")))
        assertEquals(listOf("c", "a"), dao.files("one").map { it.fileId })
        assertFalse(dao.publish("missing", "revision", content("missing", "a")))
    }

    @Test
    fun deletingRootsCascadesAndKeepsOtherScopes() = runBlocking {
        dao.insert(root("one"), content("one", "a", "shared"))
        dao.insert(root("two"), content("two", "shared"))
        dao.insert(root("foreign", account = "b"), content("foreign", "x"))

        dao.deleteRoot("one")
        assertEquals(
            setOf(OfflineFileReference("server", "a", "shared"), OfflineFileReference("server", "b", "x")),
            dao.references().toSet(),
        )

        dao.deleteOtherScopes("server", "a")
        assertEquals(listOf(OfflineFileReference("server", "a", "shared")), dao.references())
    }

    @Test
    fun usageCountsOriginalsAndAllBytesOfTheOwner() = runBlocking {
        val scope = CacheScope("server", "a")
        dao.insert(root("one"), content("one", "a", "b"))
        dao.insert(root("empty"), content("empty"))
        saved(FileCacheKey.original(scope, "a"), 100)
        saved(FileCacheKey.preview(scope, "a", "p", null), 5)
        saved(FileCacheKey.original(CacheScope("server", "b"), "b"), 1000)

        val usage = dao.observeUsage("server", "a").first().associateBy { it.rootId }

        assertEquals(OfflineRootUsage("one", 2, 1, 105), usage["one"])
        assertEquals(OfflineRootUsage("empty", 0, 0, 0), usage["empty"])
        assertEquals(listOf("a"), dao.observeSavedFileIds("server", "a").first())
        assertEquals(105L, dao.observeSizeBytes("server", "a").first())
    }

    @Test
    fun stateChangesRespectRevisionAndInterruption() = runBlocking {
        dao.insert(root("one"), content("one"))
        dao.insert(root("two", manual = false), content("two"))
        dao.insert(root("file", kind = OfflineRootKind.FILE), content("file", "f"))

        assertEquals(0, dao.finishRoot("one", "stale", OfflineRootState.READY, false, 5))
        assertEquals(1, dao.finishRoot("one", "revision-one", OfflineRootState.READY, false, 5))
        dao.pausePending("server", "a")
        assertEquals(OfflineRootState.READY, dao.root("one")?.state)
        assertEquals(OfflineRootState.PAUSED, dao.root("two")?.state)
        assertTrue(dao.root("file")!!.manual)

        dao.stopPending("server", "a")
        assertEquals(OfflineRootState.STOPPED, dao.root("file")?.state)
        assertFalse(dao.root("file")!!.manual)
        assertEquals(OfflineRootState.PAUSED, dao.root("two")?.state)

        dao.requestRoot("one", "Имя", "next")
        assertEquals(0, dao.finishRoot("one", "revision-one", OfflineRootState.READY, false, null))
        assertEquals(5L, dao.root("one")?.syncedAtMillis)

        dao.setChecked("file", "stale", 7)
        assertEquals(1L, dao.root("file")?.checkedAtMillis)
        dao.requireFileCheck("target-file")
        assertEquals(0L, dao.root("file")?.checkedAtMillis)
        assertEquals(1L, dao.root("one")?.checkedAtMillis)
    }

    @Test
    fun deletionRemovesOnlyWhatIsProven() = runBlocking {
        dao.insert(
            root("tree", kind = OfflineRootKind.DIRECTORY),
            content("tree", "a", "b").let { it.copy(files = it.files.map { file -> file.copy(entryId = "entry-${file.fileId}") }) },
        )
        dao.insert(root("sub", kind = OfflineRootKind.DIRECTORY), content("sub"))
        dao.insert(root("album"), content("album", "a", "b"))
        dao.insert(root("a", kind = OfflineRootKind.FILE).copy(targetId = "a"), content("a", "a"))
        assertEquals(listOf("a"), dao.fileIdsOfEntry("entry-a"))

        dao.removeDeletedEntry("entry-a", "a", "entry")
        assertEquals(listOf("b"), dao.files("tree").map { it.fileId })
        assertEquals(setOf("album", "a"), dao.copies("a").map { it.rootId }.toSet())
        assertEquals(listOf("a"), dao.roots("server", "a").filter { it.checkRequired }.map { it.id })

        dao.removeDeletedFile("a", "file")
        assertEquals(setOf("tree", "sub", "album"), dao.roots("server", "a").map { it.id }.toSet())
        assertTrue(dao.copies("a").isEmpty())

        dao.removeDeletedDirectory("target-sub", "directory")
        assertEquals(setOf("tree", "album"), dao.roots("server", "a").map { it.id }.toSet())
        assertEquals(setOf("directory"), dao.roots("server", "a").map { it.revision }.toSet())
        assertEquals(listOf("tree"), dao.roots("server", "a").filter { it.checkRequired }.map { it.id })
        assertEquals(listOf("b"), dao.files("tree").map { it.fileId })
    }
}
