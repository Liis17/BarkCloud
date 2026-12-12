package com.barkfluff.BarkCloud.ui.shared

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cloud.PublicDir
import com.barkfluff.BarkCloud.data.cloud.PublicFile
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class SharedFolderUiState(
    val isLoading: Boolean = true,
    val found: Boolean = true,
    val name: String = "",
    val subdirs: List<PublicDir> = emptyList(),
    val files: List<PublicFile> = emptyList(),
    val listErrorRes: Int? = null,
    val downloadingFileId: String? = null,
    val snackbar: String? = null,
)

/**
 * Read-only навигация по доступной мне чужой папке (`ListSharedDirectory`) — без
 * rename/move/delete/create, зеркалит iOS SharedFolderBrowserScreen. `download_url` из листинга
 * может устареть, поэтому перед скачиванием запрашивается свежий URL через `GetSharedFileDownloadUrl`.
 */
class SharedFolderBrowserViewModel(
    private val repo: SharedRepository,
    private val fileCache: FileCacheService,
    private val context: Context? = null,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(SharedFolderUiState())
    val state: StateFlow<SharedFolderUiState> = _state.asStateFlow()

    private var directoryId = ""
    private var reloadJob: Job? = null

    fun start(directoryId: String) {
        this.directoryId = directoryId
        reload()
    }

    suspend fun reloadAndWait() {
        if (reloadJob?.isActive != true) reload()
        reloadJob?.join()
    }

    fun reload() {
        reloadJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = it.subdirs.isEmpty() && it.files.isEmpty(), listErrorRes = null) }
            try {
                val listing = repo.listSharedDirectory(directoryId)
                _state.update {
                    it.copy(
                        isLoading = false,
                        found = listing.found,
                        name = listing.name,
                        subdirs = listing.subdirs,
                        files = listing.files,
                        listErrorRes = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val denied = e.isAccessDeniedOrMissing()
                _state.update {
                    it.copy(
                        isLoading = false,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        found = if (denied) false else it.found,
                        subdirs = if (denied) emptyList() else it.subdirs,
                        files = if (denied) emptyList() else it.files,
                    )
                }
            }
        }
    }

    fun retry() = reload()

    fun download(file: PublicFile, onDownloaded: suspend (File) -> Unit) {
        _state.update { it.copy(downloadingFileId = file.id) }
        viewModelScope.launch {
            try {
                val url = repo.getSharedFileDownloadUrl(file.id)
                val downloaded = fileCache.loadSharedOriginal(file.id, file.name, url)
                _state.update { it.copy(downloadingFileId = null) }
                onDownloaded(downloaded)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(downloadingFileId = null, snackbar = context?.let { ctx -> cloudErrorMessage(ctx, e, hasNetwork()) } ?: "Не удалось выполнить операцию") }
            }
        }
    }

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return SharedFolderBrowserViewModel(app.sharedRepository, app.fileCache, app) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
