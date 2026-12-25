package com.barkfluff.BarkCloud.ui.offline

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.offline.OfflineFile
import com.barkfluff.BarkCloud.data.offline.OfflineLibrary
import com.barkfluff.BarkCloud.data.offline.OfflineProgress
import com.barkfluff.BarkCloud.data.offline.OfflineRoot
import com.barkfluff.BarkCloud.data.offline.OfflineRootKind
import com.barkfluff.BarkCloud.data.offline.OfflineRootState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class OfflineRootItem(
    val root: OfflineRoot,
    val savedFiles: Int,
    val totalFiles: Int,
    val savedBytes: Long,
    /** Не null, пока объект обновляется. */
    val progress: OfflineProgress?,
) {
    @get:StringRes
    val statusRes: Int
        get() = when {
            progress != null -> if (savedFiles < totalFiles) R.string.offline_status_saving else R.string.offline_status_updating
            else -> when (root.state) {
                OfflineRootState.PENDING -> R.string.offline_status_pending
                OfflineRootState.READY -> R.string.offline_status_ready
                OfflineRootState.INCOMPLETE -> R.string.offline_status_incomplete
                OfflineRootState.NO_SPACE -> R.string.offline_status_no_space
                OfflineRootState.PAUSED -> R.string.offline_status_paused
                OfflineRootState.STOPPED -> R.string.offline_status_stopped
            }
        }
}

data class OfflineUiState(
    val isLoading: Boolean = true,
    val items: List<OfflineRootItem> = emptyList(),
    val sizeBytes: Long = 0,
)

class OfflineViewModel(private val library: OfflineLibrary) : ViewModel() {
    val state: StateFlow<OfflineUiState> =
        combine(library.roots, library.usage, library.sizeBytes, library.progress) { roots, usage, sizeBytes, progress ->
            OfflineUiState(
                isLoading = false,
                items = roots.map { root ->
                    val used = usage[root.id]
                    OfflineRootItem(root, used?.savedFiles ?: 0, used?.totalFiles ?: 0, used?.savedBytes ?: 0, progress[root.id])
                },
                sizeBytes = sizeBytes,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OfflineUiState())

    fun refresh(rootIds: List<String> = state.value.items.map { it.root.id }) {
        viewModelScope.launch { library.refresh(rootIds) }
    }

    fun remove(rootId: String) {
        viewModelScope.launch { library.remove(listOf(rootId)) }
    }

    fun removeAll() {
        viewModelScope.launch { library.remove(state.value.items.map { it.root.id }) }
    }

    /** Сам файл, если он сохранён отдельно. */
    suspend fun file(rootId: String): CloudFileEntry? = library.observeFiles(rootId).first().firstOrNull()?.toCloudEntry()

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as BarkCloudApplication
                return OfflineViewModel(app.offlineLibrary) as T
            }
        }
    }
}

data class OfflineContentUiState(
    val isLoading: Boolean = true,
    val isAlbum: Boolean = false,
    val directories: List<CloudDirectory> = emptyList(),
    val files: List<CloudFileEntry> = emptyList(),
)

/** Содержимое сохранённого альбома или одной папки: только из офлайн-базы, без обращений к серверу. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineContentViewModel(private val library: OfflineLibrary) : ViewModel() {
    private data class Target(val rootId: String, val directoryId: String)

    private val target = MutableStateFlow<Target?>(null)

    val state: StateFlow<OfflineContentUiState> = target.filterNotNull().flatMapLatest(::content)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OfflineContentUiState())

    /** Пустой [directoryId] — сама сохранённая папка. */
    fun start(rootId: String, directoryId: String) {
        target.value = Target(rootId, directoryId)
    }

    private fun content(target: Target): Flow<OfflineContentUiState> = combine(
        library.roots.map { roots -> roots.firstOrNull { it.id == target.rootId } },
        library.observeDirectories(target.rootId),
        library.observeFiles(target.rootId),
    ) { root, directories, files ->
        if (root == null) return@combine OfflineContentUiState(isLoading = false)
        val isAlbum = root.kind == OfflineRootKind.ALBUM
        val directoryId = if (isAlbum) "" else target.directoryId.ifEmpty { root.targetId }
        OfflineContentUiState(
            isLoading = false,
            isAlbum = isAlbum,
            directories = directories.filter { it.parentId == directoryId }.map { it.toCloudDirectory() },
            files = files.filter { it.directoryId == directoryId }.map { it.toCloudEntry() },
        )
    }

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as BarkCloudApplication
                return OfflineContentViewModel(app.offlineLibrary) as T
            }
        }
    }
}

private fun OfflineFile.toCloudEntry() = CloudFileEntry(id = entryId, fileId = fileId, name = name, asset = toAsset())
