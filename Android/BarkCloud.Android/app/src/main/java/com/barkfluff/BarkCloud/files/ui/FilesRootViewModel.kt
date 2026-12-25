package com.barkfluff.BarkCloud.files.ui

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderCard
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderRepository
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import kotlinx.coroutines.CancellationException
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderRule
import com.barkfluff.BarkCloud.files.data.StoragePermission
import barkcloud.files.FilesApiOuterClass.DfCombinator
import barkcloud.files.FilesApiOuterClass.DfViewMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

data class StorageLocation(val path: String, val name: String)

data class ServerFolder(val id: String, val name: String)

data class FilesRootUiState(
    val removableStorage: List<StorageLocation> = emptyList(),
    val storageGranted: Boolean = false,
    val serverFolders: List<ServerFolder> = emptyList(),
    val smartFolders: List<DynamicFolderCard> = emptyList(),
    val isLoadingSmartFolders: Boolean = false,
    val smartFoldersErrorRes: Int? = null,
    val smartFoldersSavedAtMillis: Long? = null,
    val snackbar: String? = null,
)

class FilesRootViewModel(
    private val dynamicFolderRepository: DynamicFolderRepository,
    private val context: Context? = null,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(FilesRootUiState())
    val state: StateFlow<FilesRootUiState> = _state.asStateFlow()
    private var smartFoldersJob: Job? = null

    fun refreshPermission(context: Context) {
        val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
        _state.update { state ->
            state.copy(
                storageGranted = StoragePermission.isGranted(),
                removableStorage = volumes.filter {
                    !it.isPrimary && it.state in listOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
                }.mapNotNull { volume ->
                    volume.directory?.let { StorageLocation(it.absolutePath, volume.getDescription(context)) }
                },
            )
        }
    }

    fun loadSmartFolders() {
        if (_state.value.isLoadingSmartFolders) return
        _state.update { it.copy(isLoadingSmartFolders = true) }
        smartFoldersJob = viewModelScope.launch {
            try {
                val page = dynamicFolderRepository.listFolders()
                _state.update { it.copy(isLoadingSmartFolders = false, smartFolders = page.folders, smartFoldersErrorRes = null, smartFoldersSavedAtMillis = page.savedAtMillis) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(isLoadingSmartFolders = false, smartFoldersErrorRes = cloudErrorMessageRes(error, hasNetwork())) }
            }
        }
    }

    suspend fun reloadAndWait(context: Context) {
        refreshPermission(context)
        loadSmartFolders()
        smartFoldersJob?.join()
    }

    fun saveSmartFolder(
        existing: DynamicFolderCard?,
        name: String,
        combinator: DfCombinator,
        rules: List<DynamicFolderRule>,
        viewMode: DfViewMode,
    ) {
        val trimmed = name.trim()
        if (trimmed.isBlank() || rules.isEmpty()) return
        viewModelScope.launch {
            try {
                if (existing == null) {
                    dynamicFolderRepository.create(trimmed, combinator, rules, viewMode)
                } else {
                    dynamicFolderRepository.update(existing.id, trimmed, combinator, rules, viewMode)
                }
                loadSmartFolders()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(snackbar = context?.let { ctx -> cloudErrorMessage(ctx, error, hasNetwork()) } ?: "Не удалось выполнить операцию") }
            }
        }
    }

    fun deleteSmartFolder(folder: DynamicFolderCard) {
        if (folder.isSystem) return
        viewModelScope.launch {
            try {
                dynamicFolderRepository.delete(folder.id)
                loadSmartFolders()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(snackbar = context?.let { ctx -> cloudErrorMessage(ctx, error, hasNetwork()) } ?: "Не удалось выполнить операцию") }
            }
        }
    }

    fun snackbarShown() {
        _state.update { it.copy(snackbar = null) }
    }

    val externalRootPath: String get() = StoragePermission.externalRoot.absolutePath

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return FilesRootViewModel(app.dynamicFolderRepository, app) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
