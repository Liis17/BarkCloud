package com.barkfluff.BarkCloud.data.offline

import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChange
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

data class OfflineProgress(val done: Int, val total: Int)

/**
 * Какие работы нужны сохранённому: [manual] — незавершённый запрос пользователя, [background] — есть что
 * докачать или давно не обновлялось, [refreshable] — есть что обновлять в фоне вообще.
 */
data class OfflineDueWork(val manual: Boolean, val background: Boolean, val refreshable: Boolean)

/**
 * «Доступно офлайн»: что пользователь сохранил на устройстве и какие файлы для этого нужны.
 * Данные принадлежат паре «сервер + аккаунт»; пока [currentScope] её не знает, они закрыты.
 * Состав и файлы меняются только под [commitMutex]: сверка пары, запись и уборка лишних файлов неделимы.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineLibrary(
    private val dao: OfflineDao,
    internal val files: FileCacheService,
    private val currentScope: () -> CacheScope?,
    private val requestSync: () -> Unit,
    sharingScope: CoroutineScope,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val commitMutex = Mutex()

    /** Файлы, у которых удалили запись, а есть ли другие — ещё не известно. Меняется под [commitMutex]. */
    private val uncheckedFileIds = mutableSetOf<String>()

    private val scopeVersion = MutableStateFlow(0L)
    private val scopes = scopeVersion.map { currentScope() }.distinctUntilChanged()

    val roots: Flow<List<OfflineRoot>> = scopes.flatMapLatest { scope ->
        scope?.let { dao.observeRoots(it.serverKey, it.accountId) } ?: flowOf(emptyList())
    }

    val usage: Flow<Map<String, OfflineRootUsage>> = scopes.flatMapLatest { scope ->
        scope?.let { dao.observeUsage(it.serverKey, it.accountId) } ?: flowOf(emptyList())
    }.map { rows -> rows.associateBy { it.rootId } }.distinctUntilChanged()

    val sizeBytes: Flow<Long> = scopes.flatMapLatest { scope ->
        scope?.let { dao.observeSizeBytes(it.serverKey, it.accountId) } ?: flowOf(0L)
    }.distinctUntilChanged()

    /** Файлы, оригинал которых лежит на устройстве. */
    val savedFileIds: StateFlow<Set<String>> = scopes.flatMapLatest { scope ->
        scope?.let { dao.observeSavedFileIds(it.serverKey, it.accountId) } ?: flowOf(emptyList())
    }.map { it.toSet() }.stateIn(sharingScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _progress = MutableStateFlow<Map<String, OfflineProgress>>(emptyMap())

    /** Сохранённые объекты, которые обновляются прямо сейчас. */
    val progress: StateFlow<Map<String, OfflineProgress>> = _progress.asStateFlow()

    private val _cancelRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal val cancelRequests: SharedFlow<Unit> = _cancelRequests.asSharedFlow()

    /** Пользователь отменил текущее скачивание. */
    fun cancelCurrentSync() {
        _cancelRequests.tryEmit(Unit)
    }

    /** Сервер, аккаунт или сессия могли измениться. */
    fun scopeChanged() = scopeVersion.update { it + 1 }

    fun observeDirectories(rootId: String): Flow<List<OfflineDirectory>> =
        inScope(rootId, emptyList()) { dao.observeDirectories(rootId) }

    fun observeFiles(rootId: String): Flow<List<OfflineFile>> =
        inScope(rootId, emptyList()) { dao.observeFiles(rootId) }

    private fun <T> inScope(rootId: String, closed: T, content: () -> Flow<T>): Flow<T> = scopes.flatMapLatest { scope ->
        if (scope != null && dao.root(rootId)?.scope == scope) content() else flowOf(closed)
    }

    /** Сохраняет на устройстве или запрашивает обновление уже сохранённого; false, если аккаунт ещё не известен. */
    suspend fun saveFile(asset: MediaAsset, name: String = asset.fileName): Boolean =
        saveFiles(listOf(asset to name))

    suspend fun saveFiles(assets: List<Pair<MediaAsset, String>>): Boolean =
        save(assets.map { (asset, name) -> Request(OfflineRootKind.FILE, asset.id, name, asset) })

    suspend fun saveAlbum(albumId: String, name: String): Boolean =
        save(listOf(Request(OfflineRootKind.ALBUM, albumId, name)))

    suspend fun saveDirectories(directories: List<Pair<String, String>>): Boolean =
        save(directories.map { (id, name) -> Request(OfflineRootKind.DIRECTORY, id, name) })

    private class Request(val kind: OfflineRootKind, val targetId: String, val name: String, val asset: MediaAsset? = null)

    private suspend fun save(requests: List<Request>): Boolean {
        val scope = currentScope() ?: return false
        val saved = commit {
            if (currentScope() != scope) return@commit false
            val existing = dao.roots(scope.serverKey, scope.accountId).associateBy { it.kind to it.targetId }
            requests.distinctBy { it.kind to it.targetId }.forEach { request ->
                val root = existing[request.kind to request.targetId]
                if (root != null) {
                    dao.requestRoot(root.id, request.name, newId())
                } else {
                    val rootId = newId()
                    dao.insert(
                        OfflineRoot(
                            id = rootId,
                            serverKey = scope.serverKey,
                            accountId = scope.accountId,
                            kind = request.kind,
                            targetId = request.targetId,
                            name = request.name,
                            revision = newId(),
                            manual = true,
                            state = OfflineRootState.PENDING,
                            savedAtMillis = nowMillis(),
                        ),
                        OfflineContent(emptyList(), listOfNotNull(request.asset?.let { OfflineFile.from(rootId, it, request.name) })),
                    )
                }
            }
            true
        }
        if (saved) requestSync()
        return saved
    }

    /** Обновление по кнопке: качает по любой сети. */
    suspend fun refresh(rootIds: Collection<String>) {
        commit {
            rootIds.forEach { id -> dao.root(id)?.let { dao.requestRoot(id, it.name, newId()) } }
        }
        requestSync()
    }

    suspend fun remove(rootIds: Collection<String>) = commit {
        rootIds.forEach { dao.deleteRoot(it) }
        collectGarbageLocked()
    }

    suspend fun removeTargets(kind: OfflineRootKind, targetIds: Collection<String>) {
        val scope = currentScope() ?: return
        val ids = targetIds.toSet()
        remove(roots(scope).filter { it.kind == kind && it.targetId in ids }.map { it.id })
    }

    /**
     * Сервер подтвердил удаление в этом приложении: удалённое исчезает с устройства сразу. Остальное, что могло уйти
     * вместе с ним, сверяет [OfflineSynchronizer.checkDeleted].
     */
    internal suspend fun cloudDeleted(change: CloudLibraryChange) = commit {
        when (change) {
            CloudLibraryChange.Changed -> return@commit
            is CloudLibraryChange.FileDeleted -> dao.removeDeletedFile(change.fileId, newId())
            is CloudLibraryChange.EntryDeleted -> {
                val fileId = change.fileId ?: dao.fileIdsOfEntry(change.entryId).firstOrNull()
                dao.removeDeletedEntry(change.entryId, fileId, newId())
                fileId?.let(uncheckedFileIds::add)
            }
            is CloudLibraryChange.DirectoryDeleted -> dao.removeDeletedDirectory(change.directoryId, newId())
        }
        collectGarbageLocked()
    }

    /** Файлы, которые нужно сверить после удаления в приложении. */
    internal suspend fun uncheckedFiles(scope: CacheScope): Set<String> = commit {
        uncheckedFileIds + roots(scope).filter { it.kind == OfflineRootKind.FILE && it.checkRequired }.map { it.targetId }
    }

    internal suspend fun copies(fileId: String): List<OfflineFile> = dao.copies(fileId)

    /**
     * Записывает ответ сервера о файле из [holders]; false, если за время запроса их изменил пользователь
     * или новое удаление: ответ мог устареть.
     */
    internal suspend fun fileChecked(fileId: String, holders: List<OfflineRoot>, live: Boolean): Boolean = commit {
        if (!holders.all { isCurrent(it) }) return@commit false
        uncheckedFileIds -= fileId
        if (live) {
            holders.filter { it.kind == OfflineRootKind.FILE }.forEach { dao.setChecked(it.id, it.revision, nowMillis()) }
        } else if (holders.isNotEmpty()) {
            dao.removeDeletedFile(fileId, newId())
            collectGarbageLocked()
        }
        true
    }

    /** Выход из аккаунта: удаляет всё. Начатая работа не найдёт своей записи и ничего не запишет. */
    suspend fun clear() = commit {
        dao.deleteAllRoots()
        files.clearAll()
    }

    /** Вошли в другой аккаунт или на другой сервер: чужие данные удаляются, свои возвращаются. */
    suspend fun discardOtherScopes() {
        val scope = currentScope() ?: return
        commit {
            if (currentScope() != scope) return@commit
            dao.deleteOtherScopes(scope.serverKey, scope.accountId)
            collectGarbageLocked()
        }
    }

    /** null — ничего не сохранено. Остановленное пользователем запускает работу только ради сверки. */
    internal suspend fun dueWork(): OfflineDueWork? {
        val roots = roots(currentScope() ?: return null).ifEmpty { return null }
        val refreshable = roots.filter { it.state != OfflineRootState.STOPPED || it.checkRequired }
        val now = nowMillis()
        return OfflineDueWork(
            manual = roots.any { it.manual },
            background = refreshable.any {
                it.state != OfflineRootState.READY || now - (it.syncedAtMillis ?: 0L) >= REFRESH_INTERVAL_MILLIS
            },
            refreshable = refreshable.isNotEmpty(),
        )
    }

    /** Убирает файлы, которые не нужны ни одному сохранённому объекту. */
    internal suspend fun collectGarbage() = commit { collectGarbageLocked() }

    internal suspend fun roots(scope: CacheScope): List<OfflineRoot> = dao.roots(scope.serverKey, scope.accountId)

    internal suspend fun root(rootId: String): OfflineRoot? = dao.root(rootId)

    internal suspend fun filesOf(rootId: String): List<OfflineFile> = dao.files(rootId)

    internal suspend fun isCurrent(root: OfflineRoot): Boolean =
        currentScope() == root.scope && dao.root(root.id)?.revision == root.revision

    /** Публикует состав; false, если с начала обхода сменились сам объект, его ревизия, сервер или аккаунт. */
    internal suspend fun publish(root: OfflineRoot, content: OfflineContent): Boolean = commit {
        if (currentScope() != root.scope || !dao.publish(root.id, root.revision, content)) return@commit false
        collectGarbageLocked()
        true
    }

    internal suspend fun setState(root: OfflineRoot, state: OfflineRootState) = commit {
        if (currentScope() == root.scope) dao.setState(root.id, root.revision, state)
    }

    internal suspend fun finish(root: OfflineRoot, state: OfflineRootState, manual: Boolean, synced: Boolean): Boolean = commit {
        currentScope() == root.scope &&
            dao.finishRoot(root.id, root.revision, state, manual, if (synced) nowMillis() else null) > 0
    }

    internal suspend fun markChecked(root: OfflineRoot) = commit {
        if (currentScope() == root.scope) dao.setChecked(root.id, root.revision, nowMillis())
    }

    /** Источник удалён из облака. */
    internal suspend fun removeMissing(root: OfflineRoot) = commit {
        if (!isCurrent(root)) return@commit
        dao.deleteRoot(root.id)
        collectGarbageLocked()
    }

    /** Работа прервана: [byUser] — отменена пользователем, иначе остановлена системой и продолжится сама. */
    internal suspend fun interrupted(scope: CacheScope, byUser: Boolean) = commit {
        if (byUser) dao.stopPending(scope.serverKey, scope.accountId)
        else dao.pausePending(scope.serverKey, scope.accountId)
    }

    internal fun setProgress(rootId: String, progress: OfflineProgress?) = _progress.update {
        if (progress == null) it - rootId else it + (rootId to progress)
    }

    // Мьютекс берётся и отпускается только на IO: выход ждёт его с заблокированным главным потоком.
    // Отмена вызывающего (закрыт экран, остановлен воркер) не разрывает запись базы и файлов.
    private suspend fun <T> commit(block: suspend () -> T): T = withContext(NonCancellable + ioDispatcher) {
        commitMutex.withLock { block() }
    }

    private suspend fun collectGarbageLocked() {
        val needed = dao.references().toSet()
        files.removeEntries { entry ->
            OfflineFileReference(entry.key.scope.serverKey, entry.key.scope.accountId, entry.key.fileId) !in needed
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    private companion object {
        const val REFRESH_INTERVAL_MILLIS = 15L * 60 * 1000
    }
}
