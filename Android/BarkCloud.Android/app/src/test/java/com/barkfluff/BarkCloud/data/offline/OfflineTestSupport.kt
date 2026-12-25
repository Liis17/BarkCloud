package com.barkfluff.BarkCloud.data.offline

import com.barkfluff.BarkCloud.data.cache.CacheCategory
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.FileCacheEntry
import com.barkfluff.BarkCloud.data.cache.FileCacheIndex
import com.barkfluff.BarkCloud.data.cache.FileCacheLoadRequest
import com.barkfluff.BarkCloud.data.cache.FileCacheLoader
import com.barkfluff.BarkCloud.data.cache.FileCachePolicy
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cache.FileCacheSettings
import com.barkfluff.BarkCloud.data.cloud.AlbumItemsPage
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudDirectoryPage
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChange
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.cloud.MediaPreview
import com.barkfluff.BarkCloud.data.cloud.TrashItem
import com.barkfluff.BarkCloud.data.cloud.TrashPage
import com.google.protobuf.Timestamp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.File
import java.nio.file.Files

internal val ACCOUNT_A = CacheScope("server", "a")
internal val ACCOUNT_B = CacheScope("server", "b")

/** Офлайн-слой целиком на JVM: настоящее файловое хранилище, база и сервер — в памяти. */
internal class OfflineHarness(
    val directory: File,
    dispatcher: CoroutineDispatcher,
    sharingScope: CoroutineScope,
    val dao: FakeOfflineDao = FakeOfflineDao(),
) {
    var scope: CacheScope? = ACCOUNT_A
    var now = 1_000_000_000_000L
    var usableSpace = Long.MAX_VALUE
    var syncRequests = 0
    val remote = FakeRemote()
    val loader = FakeLoader()
    val files = store(directory, dao.files, loader, dispatcher, now = { now }) { scope ?: CacheScope("server", CacheScope.UNKNOWN_ACCOUNT) }
    val library = OfflineLibrary(dao, files, { scope }, { syncRequests++ }, sharingScope, { now }, dispatcher)
    val synchronizer = OfflineSynchronizer(library, remote, { scope }, { usableSpace }, { now })

    suspend fun sync(manualOnly: Boolean = false, lastAttempt: Boolean = false, onDownload: suspend () -> Unit = {}) =
        synchronizer.sync(manualOnly, lastAttempt, onDownload)

    /** Как в приложении: сначала доказанное удаление, затем сверка остального. */
    suspend fun cloudDeleted(change: CloudLibraryChange) {
        library.cloudDeleted(change)
        synchronizer.checkDeleted()
    }

    fun roots() = dao.state.value.roots
    fun root(targetId: String) = roots().single { it.targetId == targetId }
    fun savedFileIds() = dao.files.entries.value.values
        .filter { it.key.category == CacheCategory.ORIGINAL }.map { it.key.fileId }.toSet()
    fun content(targetId: String) = dao.state.value.files.filter { it.rootId == root(targetId).id }.map { it.fileId }.toSet()
    fun diskFiles() = directory.walkTopDown().filter { it.isFile }.toList()
}

internal fun TestScope.harness(directory: File = Files.createTempDirectory("offline-").toFile(), dao: FakeOfflineDao = FakeOfflineDao()) =
    OfflineHarness(directory, StandardTestDispatcher(testScheduler), backgroundScope, dao)

internal fun store(
    directory: File,
    index: FileCacheIndex,
    loader: FileCacheLoader,
    dispatcher: CoroutineDispatcher,
    offline: FileCacheService? = null,
    now: () -> Long = System::currentTimeMillis,
    scope: () -> CacheScope,
) = FileCacheService(
    baseDirectory = directory,
    index = OfflineFileIndex(index),
    loader = loader,
    settings = object : FileCachePolicy {
        override val maxCacheBytes = Long.MAX_VALUE
        override val staleMaxAgeMillis = FileCacheSettings.NEVER
        override var lastSweepAtMillis = 0L
    },
    currentScope = scope,
    nowMillis = now,
    ioDispatcher = dispatcher,
    offline = offline,
)

internal fun asset(id: String, kind: CloudMediaKind = CloudMediaKind.PHOTO, pictures: Boolean = false, size: Long = 3) = MediaAsset(
    id = id,
    fileName = "$id.jpg",
    fileSize = size,
    kind = kind,
    previews = if (pictures) listOf(MediaPreview("small-$id", 256, "s-$id"), MediaPreview("large-$id", 1024, "l-$id")) else emptyList(),
    createdAtMillis = 0,
    jpegViewFileId = if (pictures) "j-$id" else null,
    jpegViewUrl = if (pictures) "jpeg-$id" else null,
)

internal fun entry(id: String) = CloudFileEntry(id = "entry-$id", fileId = id, name = "$id.jpg", asset = asset(id))

internal class FakeLoader : FileCacheLoader {
    val loaded = mutableListOf<String>()
    var before: suspend (FileCacheLoadRequest) -> Unit = {}

    override suspend fun load(request: FileCacheLoadRequest, destination: File) {
        destination.writeText(request.key.fileId)
        before(request)
        loaded += request.sourceUrl ?: request.key.fileId
    }
}

/** Облако: каждая папка и альбом — список страниц; [beforeCall] позволяет вмешаться между вызовами. */
internal class FakeRemote : OfflineRemote {
    val directories = mutableMapOf<String, List<Page>>()
    val albums = mutableMapOf<String, List<List<String>>>()
    var trash = emptyList<List<TrashItem>>()
    val unavailable = mutableSetOf<String>()
    val live = mutableSetOf<String>()
    var beforeCall: suspend (String) -> Unit = {}
    val calls = mutableListOf<String>()

    class Page(val files: List<String>, val subdirs: List<String> = emptyList())

    private suspend fun called(call: String) {
        calls += call
        beforeCall(call)
    }

    override suspend fun directoryPage(directoryId: String, cursorName: String?, cursorEntryId: String): CloudDirectoryPage {
        val index = cursorName?.toInt() ?: 0
        called("directory:$directoryId:$index")
        val pages = directories[directoryId] ?: throw OfflineSourceMissingException(Exception(directoryId))
        val page = pages[index]
        val hasMore = index + 1 < pages.size
        return CloudDirectoryPage(
            subdirs = page.subdirs.map { CloudDirectory(it, directoryId, it) },
            files = page.files.map(::entry),
            nextCursorName = if (hasMore) "${index + 1}" else null,
            nextCursorEntryId = if (hasMore) "cursor" else "",
        )
    }

    override suspend fun albumPage(albumId: String, cursorAddedAt: Timestamp?, cursorFileId: String): AlbumItemsPage {
        val index = cursorAddedAt?.seconds?.toInt() ?: 0
        called("album:$albumId:$index")
        val pages = albums[albumId] ?: throw OfflineSourceMissingException(Exception(albumId))
        return AlbumItemsPage(
            items = pages[index].map { asset(it) },
            nextCursorAddedAt = timestamp(index + 1L).takeIf { index + 1 < pages.size },
            nextCursorFileId = "",
        )
    }

    override suspend fun trashPage(cursorDeletedAt: Timestamp?, cursorEntryId: String): TrashPage {
        val index = cursorEntryId.ifEmpty { "0" }.toInt()
        called("trash:$index")
        val items = trash.getOrElse(index) { emptyList() }
        val hasMore = index + 1 < trash.size
        return TrashPage(items, if (hasMore) timestamp(index + 1L) else null, if (hasMore) "${index + 1}" else "")
    }

    override suspend fun isFileAvailable(fileId: String): Boolean {
        called("metadata:$fileId")
        return fileId !in unavailable
    }

    override suspend fun hasLiveEntry(fileId: String, kind: CloudMediaKind): Boolean {
        called("live:$fileId")
        return fileId in live
    }
}

private fun timestamp(seconds: Long): Timestamp = Timestamp.newBuilder().setSeconds(seconds).build()

internal fun trashed(fileId: String, deletedAtMillis: Long) =
    TrashItem("trash-$fileId", fileId, fileId, asset(fileId), deletedAtMillis, 0)

internal class MemoryFileIndex : FileCacheIndex {
    val entries = MutableStateFlow<Map<String, FileCacheEntry>>(emptyMap())

    override suspend fun get(storageKey: String) = entries.value[storageKey]
    override suspend fun all() = entries.value.values.toList()
    override suspend fun upsert(entry: FileCacheEntry) = entries.update { it + (entry.key.storageKey to entry) }
    override suspend fun delete(storageKey: String) = entries.update { it - storageKey }
    override suspend fun clear() = entries.update { emptyMap() }
}

/** Таблицы в памяти. Условия запросов повторяют SQL, который проверяет `OfflineDaoRoomTest` на устройстве. */
internal class FakeOfflineDao(val files: MemoryFileIndex = MemoryFileIndex()) : OfflineDao {
    data class State(
        val roots: List<OfflineRoot> = emptyList(),
        val directories: List<OfflineDirectory> = emptyList(),
        val files: List<OfflineFile> = emptyList(),
    )

    val state = MutableStateFlow(State())

    private fun OfflineRoot.of(serverKey: String, accountId: String) = this.serverKey == serverKey && this.accountId == accountId
    private fun entries(entries: Map<String, FileCacheEntry>, serverKey: String, accountId: String) =
        entries.values.filter { it.key.scope == CacheScope(serverKey, accountId) }

    override fun observeRoots(serverKey: String, accountId: String) = state.map { s -> s.roots.filter { it.of(serverKey, accountId) } }
    override suspend fun roots(serverKey: String, accountId: String) = state.value.roots.filter { it.of(serverKey, accountId) }
    override suspend fun root(rootId: String) = state.value.roots.firstOrNull { it.id == rootId }
    override suspend fun directories(rootId: String) = state.value.directories.filter { it.rootId == rootId }
    override suspend fun files(rootId: String) = state.value.files.filter { it.rootId == rootId }.sortedBy { it.position }
    override fun observeDirectories(rootId: String) = state.map { s -> s.directories.filter { it.rootId == rootId } }
    override fun observeFiles(rootId: String) = state.map { s -> s.files.filter { it.rootId == rootId }.sortedBy { it.position } }

    override suspend fun references() = state.value.files.map { file ->
        val root = state.value.roots.single { it.id == file.rootId }
        OfflineFileReference(root.serverKey, root.accountId, file.fileId)
    }.distinct()

    override fun observeSavedFileIds(serverKey: String, accountId: String) = files.entries.map { all ->
        entries(all, serverKey, accountId).filter { it.key.category == CacheCategory.ORIGINAL }.map { it.key.fileId }
    }

    override fun observeSizeBytes(serverKey: String, accountId: String) =
        files.entries.map { all -> entries(all, serverKey, accountId).sumOf { it.sizeBytes } }

    override fun observeUsage(serverKey: String, accountId: String): Flow<List<OfflineRootUsage>> =
        combine(state, files.entries) { s, all ->
            s.roots.filter { it.of(serverKey, accountId) }.map { root ->
                val ids = s.files.filter { it.rootId == root.id }.map { it.fileId }.toSet()
                val saved = entries(all, serverKey, accountId).filter { it.key.fileId in ids }
                OfflineRootUsage(root.id, ids.size, saved.count { it.key.category == CacheCategory.ORIGINAL }, saved.sumOf { it.sizeBytes })
            }
        }

    override suspend fun insertRoot(root: OfflineRoot) = state.update { it.copy(roots = it.roots + root) }
    override suspend fun insertDirectories(directories: List<OfflineDirectory>) =
        state.update { it.copy(directories = it.directories + directories) }
    override suspend fun insertFiles(files: List<OfflineFile>) = state.update { it.copy(files = it.files + files) }

    private fun change(matches: (OfflineRoot) -> Boolean, transform: (OfflineRoot) -> OfflineRoot): Int {
        val count = state.value.roots.count(matches)
        state.update { s -> s.copy(roots = s.roots.map { if (matches(it)) transform(it) else it }) }
        return count
    }

    override suspend fun requestRoot(rootId: String, name: String, revision: String) {
        change({ it.id == rootId }) { it.copy(name = name, revision = revision, manual = true, state = OfflineRootState.PENDING) }
    }

    override suspend fun setState(rootId: String, revision: String, state: OfflineRootState) =
        change({ it.id == rootId && it.revision == revision }) { it.copy(state = state) }

    override suspend fun finishRoot(rootId: String, revision: String, state: OfflineRootState, manual: Boolean, syncedAtMillis: Long?) =
        change({ it.id == rootId && it.revision == revision }) {
            it.copy(state = state, manual = manual, syncedAtMillis = syncedAtMillis ?: it.syncedAtMillis)
        }

    override suspend fun setChecked(rootId: String, revision: String, checkedAtMillis: Long) {
        change({ it.id == rootId && it.revision == revision }) { it.copy(checkedAtMillis = checkedAtMillis) }
    }

    override suspend fun requireFileCheck(fileId: String) {
        change({ it.kind == OfflineRootKind.FILE && it.targetId == fileId }) { it.copy(checkedAtMillis = 0) }
    }

    override suspend fun requireChecks() {
        change({ it.kind != OfflineRootKind.ALBUM }) { it.copy(checkedAtMillis = 0) }
    }

    override suspend fun changeRevisions(revision: String) {
        change({ true }) { it.copy(revision = revision) }
    }

    override suspend fun fileIdsOfEntry(entryId: String) =
        state.value.files.filter { it.entryId == entryId }.map { it.fileId }.distinct()
    override suspend fun copies(fileId: String) = state.value.files.filter { it.fileId == fileId }
    override suspend fun deleteTarget(kind: OfflineRootKind, targetId: String) =
        deleteRoots { it.kind == kind && it.targetId == targetId }
    override suspend fun deleteFileEverywhere(fileId: String) =
        state.update { s -> s.copy(files = s.files.filterNot { it.fileId == fileId }) }
    override suspend fun deleteEntry(entryId: String) =
        state.update { s -> s.copy(files = s.files.filterNot { it.entryId == entryId }) }

    override suspend fun pausePending(serverKey: String, accountId: String) {
        change({ it.of(serverKey, accountId) && it.state == OfflineRootState.PENDING }) { it.copy(state = OfflineRootState.PAUSED) }
    }

    override suspend fun stopPending(serverKey: String, accountId: String) {
        change({ it.of(serverKey, accountId) && (it.state == OfflineRootState.PENDING || it.manual) }) {
            it.copy(state = OfflineRootState.STOPPED, manual = false)
        }
    }

    override suspend fun deleteDirectories(rootId: String) =
        state.update { s -> s.copy(directories = s.directories.filterNot { it.rootId == rootId }) }
    override suspend fun deleteFiles(rootId: String) = state.update { s -> s.copy(files = s.files.filterNot { it.rootId == rootId }) }
    override suspend fun deleteRoot(rootId: String) = deleteRoots { it.id == rootId }
    override suspend fun deleteOtherScopes(serverKey: String, accountId: String) = deleteRoots { !it.of(serverKey, accountId) }
    override suspend fun deleteAllRoots() = deleteRoots { true }

    private fun deleteRoots(matches: (OfflineRoot) -> Boolean) = state.update { s ->
        val ids = s.roots.filter(matches).map { it.id }.toSet()
        State(
            s.roots.filterNot { it.id in ids },
            s.directories.filterNot { it.rootId in ids },
            s.files.filterNot { it.rootId in ids },
        )
    }
}
