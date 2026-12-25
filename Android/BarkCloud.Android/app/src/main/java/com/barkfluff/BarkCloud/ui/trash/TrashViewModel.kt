package com.barkfluff.BarkCloud.ui.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import android.content.Context
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.TrashItem
import com.barkfluff.BarkCloud.ui.components.oldestSavedAt
import com.barkfluff.BarkCloud.ui.selection.BatchOutcome
import com.barkfluff.BarkCloud.ui.selection.runCloudBatch
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.google.protobuf.Timestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrashUiState(
    val isLoading: Boolean = true,
    val items: List<TrashItem> = emptyList(),
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    /** Время самой старой показанной страницы из сохранённых; `null` — всё получено от сервера. */
    val savedAtMillis: Long? = null,
    val isRefreshing: Boolean = false,
    val isProcessing: Boolean = false,
    val selected: Set<String> = emptySet(),
    val snackbar: String? = null,
    val listErrorRes: Int? = null,
) {
    val isEmpty: Boolean get() = !isLoading && listErrorRes == null && items.isEmpty()
}

class TrashViewModel(
    private val appContext: Context,
    private val cloudRepository: CloudRepository,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(TrashUiState())
    val state: StateFlow<TrashUiState> = _state.asStateFlow()

    private var cursorDeletedAt: Timestamp? = null
    private var cursorEntryId: String = ""
    private var reloadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var requestGeneration = 0L
    private var failedAppend = false

    fun loadIfNeeded() {
        if (_state.value.items.isEmpty() && _state.value.isLoading) reload()
    }

    suspend fun reloadAndWait() {
        if (reloadJob?.isActive != true) reload()
        reloadJob?.join()
    }

    fun reload() {
        startReload(force = false)
    }

    private fun startReload(force: Boolean) {
        if (!force && reloadJob?.isActive == true) return
        failedAppend = false
        val generation = ++requestGeneration
        loadMoreJob?.cancel()
        loadMoreJob = null
        if (force) {
            reloadJob?.cancel()
            reloadJob = null
        }
        _state.update {
            it.copy(
                isRefreshing = it.items.isNotEmpty(),
                isLoading = it.items.isEmpty(),
                isLoadingMore = false,
                snackbar = null,
                listErrorRes = null,
            )
        }
        reloadJob = viewModelScope.launch {
            try {
                val page = cloudRepository.listTrash(limit = 50)
                if (generation != requestGeneration) return@launch
                cursorDeletedAt = page.nextCursorDeletedAt
                cursorEntryId = page.nextCursorEntryId
                _state.update {
                    if (generation != requestGeneration) it else it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        isLoadingMore = false,
                        items = page.items,
                        canLoadMore = page.hasMore,
                        savedAtMillis = page.savedAtMillis,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) {
                    val denied = e.isAccessDeniedOrMissing()
                    if (denied) {
                        cursorDeletedAt = null
                        cursorEntryId = ""
                    }
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                            items = if (denied) emptyList() else it.items,
                            canLoadMore = if (denied) false else it.canLoadMore,
                            savedAtMillis = if (denied) null else it.savedAtMillis,
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration) {
                    _state.update { it.copy(isLoading = false, isRefreshing = false, isLoadingMore = false) }
                }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.isLoadingMore || s.isLoading || s.isRefreshing || s.listErrorRes != null) return
        val generation = requestGeneration
        val requestedCursorDeletedAt = cursorDeletedAt
        val requestedCursorEntryId = cursorEntryId
        _state.update { it.copy(isLoadingMore = true) }
        failedAppend = false
        loadMoreJob = viewModelScope.launch {
            try {
                val page = cloudRepository.listTrash(
                    limit = 50,
                    cursorDeletedAt = requestedCursorDeletedAt,
                    cursorEntryId = requestedCursorEntryId,
                )
                if (generation != requestGeneration) return@launch
                cursorDeletedAt = page.nextCursorDeletedAt
                cursorEntryId = page.nextCursorEntryId
                _state.update {
                    if (generation != requestGeneration) return@update it
                    val existingIds = it.items.mapTo(mutableSetOf()) { item -> item.id }
                    it.copy(
                        isLoadingMore = false,
                        items = it.items + page.items.filter { item -> existingIds.add(item.id) },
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
                        cursorDeletedAt = null
                        cursorEntryId = ""
                    }
                    _state.update {
                        it.copy(
                            isLoadingMore = false,
                            listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                            items = if (denied) emptyList() else it.items,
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

    fun retry() {
        if (failedAppend) {
            _state.update { it.copy(listErrorRes = null) }
            loadMore()
        } else reload()
    }

    fun restore(entryId: String) {
        val fileId = _state.value.items.firstOrNull { it.id == entryId }?.fileId
        act(entryId) { cloudRepository.restoreFromTrash(entryId, fileId) }
    }
    fun deleteForever(entryId: String) = act(entryId) { cloudRepository.deleteFromTrash(entryId) }

    private fun act(entryId: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
                invalidateListingReads()
                _state.update {
                    it.copy(
                        items = it.items.filterNot { item -> item.id == entryId },
                        selected = it.selected - entryId,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            }
        }
    }

    fun emptyTrash() {
        if (_state.value.isProcessing) return
        _state.update { it.copy(isProcessing = true) }
        viewModelScope.launch {
            try {
                cloudRepository.emptyTrash()
                invalidateListingReads()
                cursorDeletedAt = null
                cursorEntryId = ""
                _state.update {
                    it.copy(
                        isProcessing = false,
                        items = emptyList(),
                        selected = emptySet(),
                        canLoadMore = false,
                        savedAtMillis = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(isProcessing = false, snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            } finally {
                _state.update { it.copy(isProcessing = false) }
            }
        }
    }

    private fun invalidateListingReads() {
        requestGeneration++
        reloadJob?.cancel()
        reloadJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        _state.update {
            it.copy(isLoading = false, isRefreshing = false, isLoadingMore = false)
        }
    }

    /** Выбор записей корзины (переживает пересоздание экрана). Во время операции не меняется. */
    fun setSelection(keys: Set<String>) = _state.update { if (it.isProcessing) it else it.copy(selected = keys) }

    fun clearSelection() = _state.update { if (it.isProcessing) it else it.copy(selected = emptySet()) }

    /** Восстанавливает выбранные; неудачные остаются выбранными. */
    fun restoreSelected() = runBatch {
        val fileIds = _state.value.items.associate { it.id to it.fileId }
        val outcome = runCloudBatch(_state.value.selected) { cloudRepository.restoreFromTrash(it, fileIds[it]) }
        applyOutcome(outcome)
    }

    /** Удаляет выбранные навсегда; вызывающий экран подтверждает действие заранее. */
    fun deleteSelectedForever() = runBatch {
        val outcome = runCloudBatch(_state.value.selected) { cloudRepository.deleteFromTrash(it) }
        applyOutcome(outcome)
    }

    private fun applyOutcome(outcome: BatchOutcome) {
        if (outcome.succeeded.isNotEmpty()) invalidateListingReads()
        _state.update {
            it.copy(
                items = it.items.filterNot { item -> item.id in outcome.succeeded },
                selected = it.selected - outcome.succeeded,
                snackbar = if (outcome.failed > 0) appContext.getString(R.string.batch_failed_count, outcome.failed) else it.snackbar,
            )
        }
    }

    private fun runBatch(block: suspend () -> Unit) {
        if (_state.value.isProcessing) return
        _state.update { it.copy(isProcessing = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, hasNetwork())) }
            } finally {
                _state.update { it.copy(isProcessing = false) }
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
                return TrashViewModel(app, app.cloudRepository) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
