package com.barkfluff.BarkCloud.ui.smartfolders

import com.barkfluff.BarkCloud.ui.components.addItemsToAlbums

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import android.content.Context
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderRepository
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.ui.components.oldestSavedAt
import com.barkfluff.BarkCloud.ui.selection.runCloudBatch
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

data class SmartFolderDetailUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    /** Время самой старой показанной страницы из сохранённых; `null` — всё получено от сервера. */
    val savedAtMillis: Long? = null,
    val pagesCompleted: Int = 0,
    val items: List<MediaAsset> = emptyList(),
    val listErrorRes: Int? = null,
    val appendFailed: Boolean = false,
    val snackbar: String? = null,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
) {
    val isEmpty: Boolean get() = !isLoading && listErrorRes == null && items.isEmpty()
}

class SmartFolderDetailViewModel(
    private val appContext: Context,
    private val albumRepository: AlbumRepository,
    private val repository: DynamicFolderRepository,
    private val cloudRepository: CloudRepository,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(SmartFolderDetailUiState())
    val state: StateFlow<SmartFolderDetailUiState> = _state.asStateFlow()

    private var folderId = ""
    private var started = false
    private var cursorCreatedAt: Long? = null
    private var cursorFileId = ""
    private var reloadJob: Job? = null

    fun start(folderId: String) {
        if (started) return
        started = true
        this.folderId = folderId
        reload()
    }

    fun reload() {
        reloadJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = it.items.isEmpty(), isRefreshing = it.items.isNotEmpty(), listErrorRes = null, appendFailed = false) }
            try {
                val page = repository.listItems(folderId)
                cursorCreatedAt = page.nextCursorCreatedAtMillis
                cursorFileId = page.nextCursorFileId
                _state.update {
                    it.copy(isLoading = false, isRefreshing = false, items = page.items,
                        pagesCompleted = it.pagesCompleted + 1, canLoadMore = page.hasMore, savedAtMillis = page.savedAtMillis, listErrorRes = null)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val denied = error.isAccessDeniedOrMissing()
                if (denied) { cursorCreatedAt = null; cursorFileId = "" }
                _state.update {
                    it.copy(isLoading = false, isRefreshing = false, listErrorRes = cloudErrorMessageRes(error, hasNetwork()),
                        items = if (denied) emptyList() else it.items, canLoadMore = if (denied) false else it.canLoadMore,
                        savedAtMillis = if (denied) null else it.savedAtMillis)
                }
            }
        }
    }

    suspend fun reloadAndWait() {
        if (reloadJob?.isActive != true) reload()
        reloadJob?.join()
    }

    suspend fun deleteFile(fileId: String) {
        cloudRepository.deleteUserMedia(fileId)
        _state.update { it.copy(items = it.items.filterNot { asset -> asset.id == fileId }) }
    }

    /** Выбор элементов умной папки (переживает пересоздание экрана). Во время операции не меняется. */
    fun setSelection(keys: Set<String>) = _state.update { if (it.busy) it else it.copy(selected = keys) }

    fun clearSelection() = _state.update { if (it.busy) it else it.copy(selected = emptySet()) }

    /** Файлы уходят в корзину по одному; неудачные остаются выбранными для повтора. */
    fun deleteSelected() = runBatch {
        val outcome = runCloudBatch(_state.value.selected) { cloudRepository.deleteUserMedia(it) }
        _state.update {
            it.copy(
                items = it.items.filterNot { asset -> asset.id in outcome.succeeded },
                selected = it.selected - outcome.succeeded,
                snackbar = if (outcome.failed > 0) appContext.getString(R.string.batch_failed_count, outcome.failed) else it.snackbar,
            )
        }
    }

    /** Добавляет выбранные в альбом одним запросом. */
    fun addSelectedToAlbums(albumIds: List<String>) = runBatch {
        albumRepository.addItemsToAlbums(albumIds, _state.value.selected.toList())
        _state.update { it.copy(selected = emptySet()) }
    }

    private fun runBatch(block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.isLoading || s.isLoadingMore || s.listErrorRes != null) return
        _state.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch {
            try {
                repository.listItems(
                    folderId = folderId,
                    cursorCreatedAtMillis = cursorCreatedAt,
                    cursorFileId = cursorFileId,
                ).also { page ->
                    cursorCreatedAt = page.nextCursorCreatedAtMillis
                    cursorFileId = page.nextCursorFileId
                    _state.update {
                        it.copy(
                            isLoadingMore = false,
                            items = it.items + page.items,
                            pagesCompleted = it.pagesCompleted + 1,
                            canLoadMore = page.hasMore,
                            savedAtMillis = oldestSavedAt(it.savedAtMillis, page.savedAtMillis),
                            appendFailed = false,
                            listErrorRes = null,
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val denied = error.isAccessDeniedOrMissing()
                if (denied) { cursorCreatedAt = null; cursorFileId = "" }
                _state.update {
                    it.copy(isLoadingMore = false, appendFailed = !denied, listErrorRes = cloudErrorMessageRes(error, hasNetwork()),
                        items = if (denied) emptyList() else it.items, canLoadMore = if (denied) false else it.canLoadMore,
                        savedAtMillis = if (denied) null else it.savedAtMillis)
                }
            }
        }
    }

    fun retry() {
        if (_state.value.appendFailed) {
            _state.update { it.copy(listErrorRes = null) }
            loadMore()
        } else reload()
    }

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return SmartFolderDetailViewModel(app, app.albumRepository, app.dynamicFolderRepository, app.cloudRepository) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
