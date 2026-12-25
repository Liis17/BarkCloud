package com.barkfluff.BarkCloud.ui.albums

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import android.content.Context
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.ui.components.oldestSavedAt

data class AlbumsUiState(
    val isLoading: Boolean = true,
    val albums: List<AlbumCard> = emptyList(),
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    /** Время самой старой показанной страницы из сохранённых; `null` — всё получено от сервера. */
    val savedAtMillis: Long? = null,
    val isRefreshing: Boolean = false,
    val listErrorRes: Int? = null,
    val appendFailed: Boolean = false,
    val snackbar: String? = null,
)

class AlbumsViewModel(
    private val albumRepository: AlbumRepository,
    private val context: Context? = null,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(AlbumsUiState())
    val state: StateFlow<AlbumsUiState> = _state.asStateFlow()

    private var cursorUpdatedAt: Long? = null
    private var cursorAlbumId: String = ""
    private var reloadJob: Job? = null
    private var listJob: Job? = null

    fun loadIfNeeded() {
        if (_state.value.albums.isEmpty() && _state.value.isLoading) reload()
    }

    fun reload() {
        listJob?.cancel()
        reloadJob = viewModelScope.launch {
            listJob = coroutineContext[Job]
            _state.update {
                it.copy(
                    isRefreshing = it.albums.isNotEmpty(),
                    isLoading = it.albums.isEmpty(),
                    isLoadingMore = false,
                    listErrorRes = null,
                    appendFailed = false,
                )
            }
            try {
                val page = albumRepository.listAlbums(limit = 50)
                cursorUpdatedAt = page.nextCursorUpdatedAtMillis
                cursorAlbumId = page.nextCursorAlbumId
                _state.update {
                    it.copy(isLoading = false, isRefreshing = false, albums = page.albums, canLoadMore = page.hasMore, savedAtMillis = page.savedAtMillis, listErrorRes = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val denied = e.isAccessDeniedOrMissing()
                if (denied) { cursorUpdatedAt = null; cursorAlbumId = "" }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        albums = if (denied) emptyList() else it.albums,
                        canLoadMore = if (denied) false else it.canLoadMore,
                        savedAtMillis = if (denied) null else it.savedAtMillis,
                    )
                }
            }
        }
    }

    suspend fun reloadAndWait() {
        if (reloadJob?.isActive != true) reload()
        reloadJob?.join()
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.isLoadingMore || s.isLoading || s.isRefreshing || s.listErrorRes != null) return
        if (listJob?.isActive == true) return
        _state.update { it.copy(isLoadingMore = true) }
        listJob = viewModelScope.launch {
            try {
                val page = albumRepository.listAlbums(
                    limit = 50,
                    cursorUpdatedAtMillis = cursorUpdatedAt,
                    cursorAlbumId = cursorAlbumId,
                )
                cursorUpdatedAt = page.nextCursorUpdatedAtMillis
                cursorAlbumId = page.nextCursorAlbumId
                _state.update {
                    it.copy(isLoadingMore = false, albums = it.albums + page.albums, canLoadMore = page.hasMore, savedAtMillis = oldestSavedAt(it.savedAtMillis, page.savedAtMillis), appendFailed = false, listErrorRes = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val denied = e.isAccessDeniedOrMissing()
                if (denied) { cursorUpdatedAt = null; cursorAlbumId = "" }
                _state.update {
                    it.copy(
                        isLoadingMore = false,
                        appendFailed = !denied,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        albums = if (denied) emptyList() else it.albums,
                        canLoadMore = if (denied) false else it.canLoadMore,
                        savedAtMillis = if (denied) null else it.savedAtMillis,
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

    fun create(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            try {
                albumRepository.createAlbum(name.trim())
                reload()
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = context?.let { ctx -> cloudErrorMessage(ctx, e, hasNetwork()) } ?: context?.getString(R.string.cloud_error_generic)) }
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
                return AlbumsViewModel(app.albumRepository, app) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
