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
import com.barkfluff.BarkCloud.data.cloud.PathCrumb
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.data.upload.UploadDestination
import com.barkfluff.BarkCloud.data.upload.UploadPhase
import com.barkfluff.BarkCloud.net.queryFileName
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
    val pagesCompleted: Int = 0,
    val crumbs: List<PathCrumb> = emptyList(),
    val subdirs: List<CloudDirectory> = emptyList(),
    val files: List<CloudFileEntry> = emptyList(),
    val isUploading: Boolean = false,
    val snackbar: String? = null,
) {
    val isEmpty: Boolean get() = !isLoading && !isLoadingMore && !canLoadMore && subdirs.isEmpty() && files.isEmpty()
}

class CloudBrowserViewModel(
    private val appContext: Context,
    private val cloudRepository: CloudRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(CloudBrowserUiState())
    val state: StateFlow<CloudBrowserUiState> = _state.asStateFlow()

    private var directoryId: String = ""
    private var started = false
    private var cursorName: String? = null
    private var cursorEntryId = ""
    private var reloadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var requestGeneration = 0L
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
        val generation = ++requestGeneration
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
            )
        }
        reloadJob = viewModelScope.launch {
            try {
                val listing = cloudRepository.listDirectoryPage(directoryId, limit = DIRECTORY_PAGE_SIZE)
                val crumbs = if (directoryId.isEmpty()) emptyList()
                else runCatching { cloudRepository.path(directoryId) }.getOrDefault(emptyList())
                if (generation != requestGeneration) return@launch
                cursorName = listing.nextCursorName
                cursorEntryId = listing.nextCursorEntryId
                _state.update {
                    if (generation != requestGeneration) it else it.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        pagesCompleted = 1,
                        canLoadMore = listing.hasMore,
                        subdirs = listing.subdirs,
                        files = listing.files,
                        crumbs = crumbs,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    _state.update { it.copy(isLoading = false, isLoadingMore = false, snackbar = e.message) }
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

    fun loadMore() {
        val current = _state.value
        if (!current.canLoadMore || current.isLoading || current.isLoadingMore) return

        val generation = requestGeneration
        val requestedCursorName = cursorName
        val requestedCursorEntryId = cursorEntryId
        _state.update { it.copy(isLoadingMore = true) }
        loadMoreJob = viewModelScope.launch {
            try {
                val page = cloudRepository.listDirectoryPage(
                    directoryId = directoryId,
                    limit = DIRECTORY_PAGE_SIZE,
                    cursorName = requestedCursorName,
                    cursorEntryId = requestedCursorEntryId,
                )
                if (generation != requestGeneration) return@launch
                cursorName = page.nextCursorName
                cursorEntryId = page.nextCursorEntryId
                _state.update {
                    if (generation != requestGeneration) return@update it
                    val existingIds = it.files.mapTo(mutableSetOf()) { file -> file.id }
                    it.copy(
                        isLoadingMore = false,
                        files = it.files + page.files.filter { file -> existingIds.add(file.id) },
                        pagesCompleted = it.pagesCompleted + 1,
                        canLoadMore = page.hasMore,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    _state.update { it.copy(isLoadingMore = false, snackbar = e.message) }
                }
            } finally {
                if (generation == requestGeneration) _state.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    fun createFolder(name: String) = mutate { cloudRepository.createDirectory(directoryId, name.trim()) }
    fun renameDirectory(id: String, newName: String) = mutate { cloudRepository.renameDirectory(id, newName.trim()) }
    fun deleteDirectory(id: String) = mutate { cloudRepository.deleteDirectory(id) }
    fun renameFile(entryId: String, newName: String) = mutate { cloudRepository.renameFileEntry(entryId, newName.trim()) }
    fun deleteFile(entryId: String) = mutate { cloudRepository.deleteFileEntry(entryId) }
    fun moveDirectory(id: String, target: String) = mutate { cloudRepository.moveDirectory(id, target) }
    fun moveFile(entryId: String, target: String) = mutate { cloudRepository.moveFileEntry(entryId, target) }

    fun upload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _state.update { it.copy(isUploading = true) }
        viewModelScope.launch {
            var failures = 0
            uris.forEach { uri ->
                runCatching {
                    (appContext as BarkCloudApplication).uploadQueue.enqueue(
                        uri,
                        queryFileName(appContext, uri),
                        destination = com.barkfluff.BarkCloud.data.upload.UploadDestination.DIRECTORY,
                        directoryId = directoryId,
                    )
                }
                    .onFailure { failures++ }
            }
            if (failures < uris.size) UploadScheduler.enqueue(appContext)
            _state.update { it.copy(isUploading = false, snackbar = if (failures == 0) UPLOAD_QUEUED else UPLOAD_PARTIAL) }
            reload()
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
                _state.update { it.copy(snackbar = e.message) }
            }
        }
    }

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    companion object {
        private const val DIRECTORY_PAGE_SIZE = 50
        private const val UPLOAD_PARTIAL = "Часть файлов не загрузилась"
        private const val UPLOAD_QUEUED = "Загрузка поставлена в очередь"

        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return CloudBrowserViewModel(app, app.cloudRepository) as T
            }
        }
    }
}
