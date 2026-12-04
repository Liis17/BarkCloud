package com.barkfluff.BarkCloud.ui.shared

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.PublicShareItem
import com.barkfluff.BarkCloud.data.cloud.PublicShareKind
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import com.barkfluff.BarkCloud.ui.common.runCatchingNonCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MySharesUiState(
    val isLoading: Boolean = true,
    val items: List<PublicShareItem> = emptyList(),
    val isRefreshing: Boolean = false,
    val listErrorRes: Int? = null,
    val incompleteErrorRes: Int? = null,
    val snackbar: String? = null,
) {
    val isEmpty: Boolean get() = !isLoading && listErrorRes == null && incompleteErrorRes == null && items.isEmpty()
}

/**
 * Таб «Мои публичные»: сводит ссылки на файлы/папки/альбомы в один список.
 * Без пагинации (лимит 200 на каждый тип — потолок бэкенда, хватает для управления).
 * Файлы обязательны, папки/альбомы — best-effort (ошибка одного типа не рушит список).
 */
class MySharesViewModel(
    private val repo: SharedRepository,
    private val context: Context? = null,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(MySharesUiState())
    val state: StateFlow<MySharesUiState> = _state.asStateFlow()

    private var reloadJob: Job? = null

    fun loadIfNeeded() {
        if (_state.value.items.isEmpty() && _state.value.isLoading) reload()
    }

    suspend fun reloadAndWait() {
        if (reloadJob?.isActive != true) reload()
        reloadJob?.join()
    }

    fun reload() {
        reloadJob = viewModelScope.launch {
            _state.update { it.copy(isRefreshing = it.items.isNotEmpty(), isLoading = it.items.isEmpty(), listErrorRes = null, incompleteErrorRes = null) }
            try {
                val (files, foldersResult, albumsResult) = coroutineScope {
                    val files = async { repo.listMyShares() }
                    val folders = async { runCatchingNonCancellation { repo.listMyFolderShares() } }
                    val albums = async { runCatchingNonCancellation { repo.listMyAlbumShares() } }
                    Triple(files.await(), folders.await(), albums.await())
                }
                val previous = _state.value.items
                val folders = foldersResult.getOrElse { error ->
                    if (error.isAccessDeniedOrMissing()) emptyList() else previous.filter { it.kind == PublicShareKind.FOLDER }
                }
                val albums = albumsResult.getOrElse { error ->
                    if (error.isAccessDeniedOrMissing()) emptyList() else previous.filter { it.kind == PublicShareKind.ALBUM }
                }
                val merged = (files + folders + albums).sortedByDescending { it.createdAtMillis }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        items = merged,
                        listErrorRes = null,
                        incompleteErrorRes = foldersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) }
                            ?: albumsResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        items = if (e.isAccessDeniedOrMissing()) emptyList() else it.items,
                    )
                }
            }
        }
    }

    fun retry() = reload()

    /** Оптимистичное удаление из списка, откат при ошибке — revoke идемпотентен на бэкенде. */
    fun revoke(item: PublicShareItem) {
        _state.update { it.copy(items = it.items.filterNot { i -> i.id == item.id }) }
        viewModelScope.launch {
            try {
                when (item.kind) {
                    PublicShareKind.FILE -> repo.revokeShare(item.recordId)
                    PublicShareKind.FOLDER -> repo.revokeFolderShare(item.recordId)
                    PublicShareKind.ALBUM -> repo.revokeAlbumShare(item.recordId)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update {
                    it.copy(
                        items = (it.items + item).sortedByDescending { i -> i.createdAtMillis },
                        snackbar = context?.let { ctx -> cloudErrorMessage(ctx, e, hasNetwork()) } ?: "Не удалось выполнить операцию",
                    )
                }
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
                return MySharesViewModel(app.sharedRepository, app) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
