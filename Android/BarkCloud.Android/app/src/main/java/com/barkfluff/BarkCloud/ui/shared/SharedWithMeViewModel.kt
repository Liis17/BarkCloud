package com.barkfluff.BarkCloud.ui.shared

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cloud.SharedFolderEntry
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.data.cloud.SharedWithMeEntry
import com.barkfluff.BarkCloud.data.users.UserRepository
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import com.barkfluff.BarkCloud.ui.common.runCatchingNonCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class SharedWithMeUiState(
    val isLoading: Boolean = true,
    val items: List<SharedWithMeEntry> = emptyList(),
    val folders: List<SharedFolderEntry> = emptyList(),
    val owners: Map<Long, User> = emptyMap(),
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    val pagesCompleted: Int = 0,
    val isRefreshing: Boolean = false,
    val downloadingFileId: String? = null,
    val listErrorRes: Int? = null,
    val incompleteErrorRes: Int? = null,
    val appendFailed: Boolean = false,
    val snackbar: String? = null,
) {
    val isEmpty: Boolean get() = !isLoading && listErrorRes == null && incompleteErrorRes == null && items.isEmpty() && folders.isEmpty()
}

/**
 * Таб «Мне доступны»: входящие файловые гранты — cursor-paginated
 * ([SharedRepository.listSharedWithMe]), папочные — best-effort без курсора.
 * Нет revoke — отправитель управляет доступом.
 */
class SharedWithMeViewModel(
    private val repo: SharedRepository,
    private val users: UserRepository,
    private val fileCache: FileCacheService,
    private val hasNetwork: () -> Boolean? = { null },
    private val context: Context? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(SharedWithMeUiState())
    val state: StateFlow<SharedWithMeUiState> = _state.asStateFlow()

    private var cursorSharedAt: Long? = null
    private var cursorGrantId: String = ""

    fun loadIfNeeded() {
        if (_state.value.items.isEmpty() && _state.value.folders.isEmpty() && _state.value.isLoading) reload()
    }

    fun reload() {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isRefreshing = it.items.isNotEmpty() || it.folders.isNotEmpty(),
                    isLoading = it.items.isEmpty() && it.folders.isEmpty(),
                    listErrorRes = null,
                    incompleteErrorRes = null,
                    appendFailed = false,
                )
            }
            try {
                val page = repo.listSharedWithMe(limit = 60)
                cursorSharedAt = page.nextCursorSharedAtMillis
                cursorGrantId = page.nextCursorGrantId
                val foldersResult = runCatchingNonCancellation { repo.listSharedFoldersWithMe() }
                val folders = foldersResult.getOrElse { error ->
                    if (error.isAccessDeniedOrMissing()) emptyList()
                    else _state.value.folders
                }
                val ids = (page.items.map { it.ownerUserId } + folders.map { it.ownerUserId }).distinct()
                val ownersResult = runCatchingNonCancellation { users.listByIds(ids) }
                val resolved = ownersResult.getOrNull()?.associateBy { it.id }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        items = page.items,
                        folders = folders,
                        owners = resolved?.let { fresh -> it.owners + fresh }
                            ?: if (ownersResult.exceptionOrNull()?.isAccessDeniedOrMissing() == true) emptyMap() else it.owners,
                        pagesCompleted = it.pagesCompleted + 1,
                        canLoadMore = page.hasMore,
                        listErrorRes = null,
                        incompleteErrorRes = foldersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) }
                            ?: ownersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isAccessDeniedOrMissing()) {
                    cursorSharedAt = null
                    cursorGrantId = ""
                }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        items = if (e.isAccessDeniedOrMissing()) emptyList() else it.items,
                        folders = if (e.isAccessDeniedOrMissing()) emptyList() else it.folders,
                        owners = if (e.isAccessDeniedOrMissing()) emptyMap() else it.owners,
                        canLoadMore = if (e.isAccessDeniedOrMissing()) false else it.canLoadMore,
                    )
                }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.isLoadingMore || s.isLoading || s.listErrorRes != null) return
        _state.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch {
            try {
                val page = repo.listSharedWithMe(
                    limit = 60,
                    cursorSharedAtMillis = cursorSharedAt,
                    cursorGrantId = cursorGrantId,
                )
                cursorSharedAt = page.nextCursorSharedAtMillis
                cursorGrantId = page.nextCursorGrantId
                val newIds = page.items.map { it.ownerUserId }.distinct().filterNot { _state.value.owners.containsKey(it) }
                val ownersResult = runCatchingNonCancellation { users.listByIds(newIds) }
                val resolved = ownersResult.getOrNull()?.associateBy { it.id }
                _state.update {
                    it.copy(
                        isLoadingMore = false,
                        items = it.items + page.items,
                        owners = resolved?.let { fresh -> it.owners + fresh }
                            ?: if (ownersResult.exceptionOrNull()?.isAccessDeniedOrMissing() == true) emptyMap() else it.owners,
                        pagesCompleted = it.pagesCompleted + 1,
                        canLoadMore = page.hasMore,
                        appendFailed = false,
                        listErrorRes = null,
                        incompleteErrorRes = ownersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val denied = e.isAccessDeniedOrMissing()
                if (denied) {
                    cursorSharedAt = null
                    cursorGrantId = ""
                }
                _state.update {
                    it.copy(
                        isLoadingMore = false,
                        appendFailed = !denied,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        items = if (denied) emptyList() else it.items,
                        folders = if (denied) emptyList() else it.folders,
                        owners = if (denied) emptyMap() else it.owners,
                        canLoadMore = if (denied) false else it.canLoadMore,
                        pagesCompleted = if (denied) 0 else it.pagesCompleted,
                        incompleteErrorRes = if (denied) null else it.incompleteErrorRes,
                    )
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

    /** Скачивает файл во временный кэш и возвращает его для открытия/шеринга вызывающей стороной. */
    fun download(entry: SharedWithMeEntry, onDownloaded: suspend (File) -> Unit) {
        _state.update { it.copy(downloadingFileId = entry.asset.id) }
        viewModelScope.launch {
            try {
                val url = repo.getSharedFileDownloadUrl(entry.asset.id)
                val file = fileCache.loadSharedOriginal(entry.asset.id, entry.asset.fileName, url)
                _state.update { it.copy(downloadingFileId = null) }
                onDownloaded(file)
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
                return SharedWithMeViewModel(app.sharedRepository, app.userRepository, app.fileCache, { app.networkStatus.hasNetwork }, app) as T
            }
        }
    }
}
