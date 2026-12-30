package com.barkfluff.BarkCloud.ui.files

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.FolderView
import com.barkfluff.BarkCloud.data.cloud.PathCrumb
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.data.upload.UploadDestination
import com.barkfluff.BarkCloud.data.upload.UploadPhase
import com.barkfluff.BarkCloud.net.queryFileName
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.files.data.MimeIcon
import com.barkfluff.BarkCloud.ui.components.addItemsToAlbums
import com.barkfluff.BarkCloud.ui.components.cloudFileStoreTarget
import com.barkfluff.BarkCloud.ui.components.oldestSavedAt
import com.barkfluff.BarkCloud.ui.components.saveToMediaStore
import com.barkfluff.BarkCloud.ui.selection.runCloudBatch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

data class CloudBrowserUiState(
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    /** Время самой старой показанной страницы из сохранённых; `null` — всё получено от сервера. */
    val savedAtMillis: Long? = null,
    val pagesCompleted: Int = 0,
    val crumbs: List<PathCrumb> = emptyList(),
    val subdirs: List<CloudDirectory> = emptyList(),
    val files: List<CloudFileEntry> = emptyList(),
    val isUploading: Boolean = false,
    val snackbar: String? = null,
    val listErrorRes: Int? = null,
    /** Выбранные элементы: ключи [cloudDirKey] и [cloudFileKey]. */
    val selected: Set<String> = emptySet(),
    /** Выполняется пакетное действие над выбором: панель и повторные действия заблокированы. */
    val isProcessing: Boolean = false,
    /** Вид и сортировка папки; `null` — ещё не получены или сервер их не хранит. */
    val view: FolderView? = null,
    val isSavingView: Boolean = false,
) {
    val selecting: Boolean get() = selected.isNotEmpty()

    val isEmpty: Boolean get() = !isLoading && listErrorRes == null && !isLoadingMore && !canLoadMore && subdirs.isEmpty() && files.isEmpty()
}

class CloudBrowserViewModel(
    private val appContext: Context,
    private val cloudRepository: CloudRepository,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(CloudBrowserUiState())
    val state: StateFlow<CloudBrowserUiState> = _state.asStateFlow()

    private var directoryId: String = ""
    private var started = false
    private var cursorName: String? = null
    private var cursorEntryId = ""
    private var cursor = ""
    private var reloadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var requestGeneration = 0L
    /** Меняется вместе с видом: ответ, запрошенный до этого, несёт прежний вид. */
    private var viewVersion = 0
    private var failedAppend = false
    private val observedCompleted = mutableSetOf<String>()

    init {
        val app = appContext as BarkCloudApplication
        viewModelScope.launch {
            app.uploadQueue.recentJobs.collectLatest { jobs ->
                val affectsCurrentFolder = jobs.any { job ->
                    job.phase == UploadPhase.COMPLETED &&
                        observedCompleted.add(job.id) &&
                        (job.destination == UploadDestination.SYSTEM_BY_MEDIA_KIND && directoryId.isEmpty() ||
                            job.destination == UploadDestination.DIRECTORY && job.directoryId == directoryId)
                }
                if (started && affectsCurrentFolder) reload()
            }
        }
    }

    fun start(directoryId: String) {
        if (started) return
        started = true
        this.directoryId = directoryId
        reload()
    }

    fun reload() {
        startReload(force = false)
    }

    private fun startReload(force: Boolean) {
        if (!force && reloadJob?.isActive == true) return
        failedAppend = false
        val generation = ++requestGeneration
        val startedViewVersion = viewVersion
        loadMoreJob?.cancel()
        loadMoreJob = null
        if (force) {
            reloadJob?.cancel()
            reloadJob = null
        }
        _state.update {
            it.copy(
                isLoading = it.subdirs.isEmpty() && it.files.isEmpty(),
                isLoadingMore = false,
                snackbar = null,
                listErrorRes = null,
            )
        }
        reloadJob = viewModelScope.launch {
            try {
                val listing = cloudRepository.listDirectoryPage(directoryId, limit = DIRECTORY_PAGE_SIZE, useSavedView = true)
                val crumbs = if (directoryId.isEmpty()) emptyList() else try {
                    cloudRepository.path(directoryId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (generation != requestGeneration) return@launch
                cursorName = listing.nextCursorName
                cursorEntryId = listing.nextCursorEntryId
                cursor = listing.nextCursor
                _state.update {
                    if (generation != requestGeneration) it else it.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        pagesCompleted = 1,
                        canLoadMore = listing.hasMore,
                        savedAtMillis = listing.savedAtMillis,
                        subdirs = listing.subdirs,
                        files = listing.files,
                        crumbs = crumbs,
                        view = if (it.isSavingView || startedViewVersion != viewVersion) it.view else listing.view,
                        // Выбор сохраняется только для оставшихся элементов (удалённые и перемещённые выпадают).
                        selected = if (it.selected.isEmpty()) it.selected else it.selected intersect
                            (listing.subdirs.map { dir -> cloudDirKey(dir.id) } + listing.files.map { file -> cloudFileKey(file.id) }).toSet(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    val denied = e.isAccessDeniedOrMissing()
                    if (denied) {
                        cursorName = null
                        cursorEntryId = ""
                        cursor = ""
                    }
                    val errorRes = cloudErrorMessageRes(e, hasNetwork())
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            listErrorRes = errorRes,
                            subdirs = if (denied) emptyList() else it.subdirs,
                            files = if (denied) emptyList() else it.files,
                            crumbs = if (denied) emptyList() else it.crumbs,
                            canLoadMore = if (denied) false else it.canLoadMore,
                            savedAtMillis = if (denied) null else it.savedAtMillis,
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration) {
                    _state.update { it.copy(isLoading = false, isLoadingMore = false) }
                }
            }
        }
    }

    suspend fun reloadAndWait() {
        if (reloadJob?.isActive != true) reload()
        reloadJob?.join()
    }

    fun retry() {
        if (failedAppend) {
            _state.update { it.copy(listErrorRes = null) }
            loadMore()
        } else reload()
    }

    fun loadMore() {
        val current = _state.value
        if (!current.canLoadMore || current.isLoading || current.isLoadingMore || current.listErrorRes != null || reloadJob?.isActive == true) return

        val generation = requestGeneration
        val requestedCursorName = cursorName
        val requestedCursorEntryId = cursorEntryId
        val requestedCursor = cursor
        _state.update { it.copy(isLoadingMore = true) }
        failedAppend = false
        loadMoreJob = viewModelScope.launch {
            try {
                val page = cloudRepository.listDirectoryPage(
                    directoryId = directoryId,
                    limit = DIRECTORY_PAGE_SIZE,
                    cursorName = requestedCursorName,
                    cursorEntryId = requestedCursorEntryId,
                    cursor = requestedCursor,
                )
                if (generation != requestGeneration) return@launch
                cursorName = page.nextCursorName
                cursorEntryId = page.nextCursorEntryId
                cursor = page.nextCursor
                _state.update {
                    if (generation != requestGeneration) return@update it
                    val existingIds = it.files.mapTo(mutableSetOf()) { file -> file.id }
                    it.copy(
                        isLoadingMore = false,
                        files = it.files + page.files.filter { file -> existingIds.add(file.id) },
                        pagesCompleted = it.pagesCompleted + 1,
                        canLoadMore = page.hasMore,
                        savedAtMillis = oldestSavedAt(it.savedAtMillis, page.savedAtMillis),
                        listErrorRes = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    val denied = e.isAccessDeniedOrMissing()
                    failedAppend = !denied
                    if (denied) {
                        cursorName = null
                        cursorEntryId = ""
                        cursor = ""
                    }
                    _state.update {
                        it.copy(
                            isLoadingMore = false,
                            listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                            subdirs = if (denied) emptyList() else it.subdirs,
                            files = if (denied) emptyList() else it.files,
                            crumbs = if (denied) emptyList() else it.crumbs,
                            canLoadMore = if (denied) false else it.canLoadMore,
                            savedAtMillis = if (denied) null else it.savedAtMillis,
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration) _state.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    fun setGridView(grid: Boolean) = saveView(reorder = false) { it.copy(grid = grid) }

    fun setSort(sort: CloudSort) = saveView(reorder = true) { it.copy(sort = sort) }

    /** Порядок считает сервер, поэтому после смены сортировки список читается заново с начала. */
    private fun saveView(reorder: Boolean, change: (FolderView) -> FolderView) {
        val previous = _state.value.view ?: return
        if (_state.value.isSavingView) return
        val next = change(previous)
        viewVersion++
        if (!reorder && hasNetwork() == false) {
            // Без сети вид меняется только на экране, до следующего чтения папки.
            _state.update { it.copy(view = next) }
            return
        }
        _state.update { it.copy(view = next, isSavingView = true) }
        viewModelScope.launch {
            try {
                cloudRepository.setDirectoryView(directoryId, next, reordered = reorder)
                viewVersion++
                _state.update {
                    if (reorder) it.copy(isSavingView = false, subdirs = emptyList(), files = emptyList(), canLoadMore = false)
                    else it.copy(isSavingView = false)
                }
                if (reorder) startReload(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(view = previous, isSavingView = false, snackbar = cloudErrorMessage(appContext, e, hasNetwork()))
                }
            }
        }
    }

    fun createFolder(name: String) = mutate { cloudRepository.createDirectory(directoryId, name.trim()) }
    fun renameDirectory(id: String, newName: String) = mutate { cloudRepository.renameDirectory(id, newName.trim()) }
    fun deleteDirectory(id: String) = mutate { cloudRepository.deleteDirectory(id) }
    fun renameFile(entryId: String, newName: String) = mutate { cloudRepository.renameFileEntry(entryId, newName.trim(), directoryId) }
    fun deleteFile(entryId: String) {
        val fileId = _state.value.files.firstOrNull { it.id == entryId }?.fileId
        mutate { cloudRepository.deleteFileEntry(entryId, fileId) }
    }
    fun moveDirectory(id: String, target: String) = mutate { cloudRepository.moveDirectory(id, target) }
    fun moveFile(entryId: String, target: String) = mutate { cloudRepository.moveFileEntry(entryId, target, directoryId) }

    fun upload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _state.update { it.copy(isUploading = true) }
        viewModelScope.launch {
            var failures = 0
            try {
                uris.forEach { uri ->
                    try {
                        (appContext as BarkCloudApplication).uploadQueue.enqueue(
                            uri,
                            queryFileName(appContext, uri),
                            destination = UploadDestination.DIRECTORY,
                            directoryId = directoryId,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failures++
                    }
                }
                if (failures < uris.size) UploadScheduler.enqueue(appContext)
                _state.update { it.copy(snackbar = if (failures == 0) UPLOAD_QUEUED else UPLOAD_PARTIAL) }
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            } finally {
                _state.update { it.copy(isUploading = false) }
            }
        }
    }

    private fun mutate(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
                startReload(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            }
        }
    }

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    fun setSelection(keys: Set<String>) = _state.update { it.copy(selected = keys) }

    fun clearSelection() = setSelection(emptySet())

    /** Удаляет выбранные папки и файлы. Копии на устройстве экран удаляет заранее. */
    fun deleteSelected() {
        val fileIds = _state.value.files.associate { it.id to it.fileId }
        runSelectionBatch { key ->
            when {
                key.startsWith(DIR_PREFIX) -> cloudRepository.deleteDirectory(key.removePrefix(DIR_PREFIX))
                else -> key.removePrefix(FILE_PREFIX).let { cloudRepository.deleteFileEntry(it, fileIds[it]) }
            }
        }
    }

    fun moveSelected(target: String) = runSelectionBatch { key ->
        when {
            key.startsWith(DIR_PREFIX) -> cloudRepository.moveDirectory(key.removePrefix(DIR_PREFIX), target)
            else -> cloudRepository.moveFileEntry(key.removePrefix(FILE_PREFIX), target, directoryId)
        }
    }

    /** Добавляет в избранное фото и видео; выбор сохраняется, чтобы с ним можно было сделать что-то ещё. */
    fun addToFavorites(fileIds: List<String>) = runAction(exclusive = false) {
        val outcome = runCloudBatch(fileIds) { cloudRepository.addFavorite(it) }
        appContext.getString(R.string.gallery_favorite_result, outcome.succeeded.size, fileIds.size)
    }

    fun addToAlbums(albumIds: List<String>, fileIds: List<String>) = runAction(exclusive = false) {
        app.albumRepository.addItemsToAlbums(albumIds, fileIds)
        appContext.getString(R.string.cloud_album_added_count, fileIds.size)
    }

    fun addToPlaylist(playlistId: String, fileIds: List<String>) = runAction(exclusive = false) {
        app.musicRepository.addTracks(playlistId, fileIds)
        appContext.getString(R.string.cloud_playlist_added, fileIds.size)
    }

    fun createPlaylistAndAdd(name: String, fileIds: List<String>) = runAction(exclusive = false) {
        val playlist = app.musicRepository.createPlaylist(name.trim())
        app.musicRepository.addTracks(playlist.id, fileIds)
        appContext.getString(R.string.cloud_playlist_added, fileIds.size)
    }

    /** Скачивает оригинал в общее хранилище: фото и видео — в медиатеку, музыка — в Music, остальное — в Download. */
    fun download(file: CloudFileEntry) = runAction(exclusive = false) {
        val target = cloudFileStoreTarget(file.asset.kind, MimeIcon.mimeFor(file.name))
        app.fileCache.withLoadedPinnedOriginal(file.fileId, file.name) { original ->
            saveToMediaStore(appContext, original, file.name, target)
        }
        appContext.getString(R.string.cloud_download_saved, target.relativePath)
    }

    private val app: BarkCloudApplication get() = appContext as BarkCloudApplication

    /**
     * Действие над выбором. [exclusive] (удаление и перемещение выбора) блокирует панель выбора на время
     * выполнения; добавления и скачивание идут в фоне и ничего не блокируют. Ошибка превращается в сообщение.
     */
    private fun runAction(exclusive: Boolean = true, action: suspend () -> String?) {
        if (exclusive && _state.value.isProcessing) return
        if (exclusive) _state.update { it.copy(isProcessing = true) }
        viewModelScope.launch {
            try {
                val message = action()
                if (message != null) _state.update { it.copy(snackbar = message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            } finally {
                if (exclusive) _state.update { it.copy(isProcessing = false) }
            }
        }
    }

    /** Пакет по выбранным ключам: успешные снимаются с выбора, при частичном успехе — счётчик. */
    private fun runSelectionBatch(action: suspend (key: String) -> Unit) {
        val keys = _state.value.selected.toList()
        if (keys.isEmpty()) return
        runAction {
            val outcome = runCloudBatch(keys, action = action)
            _state.update { it.copy(selected = it.selected - outcome.succeeded) }
            if (outcome.succeeded.isNotEmpty()) startReload(force = true)
            // Полный успех виден по списку; сообщение нужно только о неудачах.
            if (outcome.failed == 0) null
            else appContext.getString(R.string.cloud_batch_partial, outcome.succeeded.size, outcome.total)
        }
    }

    companion object {
        private const val DIRECTORY_PAGE_SIZE = 50
        private const val DIR_PREFIX = "d-"
        private const val FILE_PREFIX = "f-"
        private const val UPLOAD_PARTIAL = "Часть файлов не загрузилась"
        private const val UPLOAD_QUEUED = "Загрузка поставлена в очередь"

        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return CloudBrowserViewModel(app, app.cloudRepository) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
