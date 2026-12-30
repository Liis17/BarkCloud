package com.barkfluff.BarkCloud.ui.media

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChanges
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.GallerySortStore
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.data.vault.VaultItem
import com.barkfluff.BarkCloud.data.upload.UploadPhase
import com.barkfluff.BarkCloud.net.queryFileName
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import com.barkfluff.BarkCloud.ui.components.oldestSavedAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class MediaGridUiState(
    val isLoading: Boolean = true,
    val items: List<MediaAsset> = emptyList(),
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    /** Время самой старой показанной страницы из сохранённых; `null` — всё получено от сервера. */
    val savedAtMillis: Long? = null,
    val pagesCompleted: Int = 0,
    val isRefreshing: Boolean = false,
    val isUploading: Boolean = false,
    val listErrorRes: Int? = null,
    val appendFailed: Boolean = false,
    val snackbar: String? = null,
    /** `false` — сервер не знает о сортировке и отдаёт список от новых загрузок к старым. */
    val sortSupported: Boolean = true,
)

class MediaGridViewModel(
    private val appContext: Context,
    private val cloudRepository: CloudRepository,
    private val kind: CloudMediaKind,
    private var sort: CloudSort = CloudSort.GALLERY_DEFAULT,
) : ViewModel() {

    private val _state = MutableStateFlow(MediaGridUiState())
    val state: StateFlow<MediaGridUiState> = _state.asStateFlow()

    private var cursorCreatedAt: Long? = null
    private var cursorFileId: String = ""
    private var cursor: String = ""
    private val observedCompleted = mutableSetOf<String>()
    private val mediaRequestMutex = Mutex()

    init {
        val app = appContext as BarkCloudApplication
        viewModelScope.launch {
            app.uploadQueue.recentJobs.collectLatest { jobs ->
                if (jobs.any { it.phase == UploadPhase.COMPLETED && observedCompleted.add(it.id) }) reload()
            }
        }
        // Удаления на других экранах (корзина, альбом, устройство) обновляют и эту страницу.
        viewModelScope.launch {
            CloudLibraryChanges.events.collectLatest {
                // Пачка удалений даёт одну перезагрузку.
                delay(CHANGES_DEBOUNCE_MILLIS)
                reload()
            }
        }
    }

    fun loadIfNeeded() {
        if (_state.value.items.isEmpty() && _state.value.isLoading) reload()
    }

    /** Меняет порядок: прежние элементы и курсор к нему не подходят, список читается с начала. */
    fun setSort(next: CloudSort) {
        viewModelScope.launch {
            mediaRequestMutex.withLock {
                if (sort == next) return@launch
                sort = next
                cursorCreatedAt = null
                cursorFileId = ""
                cursor = ""
                _state.update { it.copy(items = emptyList(), isLoading = true, canLoadMore = false, savedAtMillis = null) }
            }
            reloadAndWait()
        }
    }

    fun reload() {
        viewModelScope.launch {
            reloadAndWait()
        }
    }

    suspend fun reloadAndWait() = mediaRequestMutex.withLock {
        _state.update { it.copy(isRefreshing = it.items.isNotEmpty(), isLoading = it.items.isEmpty(), listErrorRes = null, appendFailed = false) }
        try {
            val page = cloudRepository.listUserMedia(kind, limit = 60, sort = sort)
            cursorCreatedAt = page.nextCursorCreatedAtMillis
            cursorFileId = page.nextCursorFileId
            cursor = page.nextCursor
            _state.update {
                it.copy(
                    isLoading = false,
                    isRefreshing = false,
                    items = page.items.distinctBy { asset -> asset.viewerId },
                    pagesCompleted = it.pagesCompleted + 1,
                    canLoadMore = page.hasMore,
                    savedAtMillis = page.savedAtMillis,
                    listErrorRes = null,
                    // Курсор по дате загрузки сервер отдаёт только для порядка по умолчанию.
                    sortSupported = sort == CloudSort.GALLERY_DEFAULT || page.nextCursorCreatedAtMillis == null,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            _state.update { it.copy(isLoading = false, isRefreshing = false) }
            throw e
        } catch (e: Exception) {
            val denied = e.isAccessDeniedOrMissing()
            if (denied) { cursorCreatedAt = null; cursorFileId = ""; cursor = "" }
            _state.update {
                it.copy(isLoading = false, isRefreshing = false, listErrorRes = cloudErrorMessageRes(e, (appContext as BarkCloudApplication).networkStatus.hasNetwork),
                    items = if (denied) emptyList() else it.items, canLoadMore = if (denied) false else it.canLoadMore,
                        savedAtMillis = if (denied) null else it.savedAtMillis)
            }
        }
    }

    fun loadMore() {
        viewModelScope.launch {
            mediaRequestMutex.withLock {
                val s = _state.value
                if (!s.canLoadMore || s.isLoadingMore || s.isLoading || s.listErrorRes != null) return@withLock
                _state.update { it.copy(isLoadingMore = true) }
                try {
                    val page = cloudRepository.listUserMedia(
                        kind,
                        limit = 60,
                        cursorCreatedAtMillis = cursorCreatedAt,
                        cursorFileId = cursorFileId,
                        sort = sort,
                        cursor = cursor,
                    )
                    cursorCreatedAt = page.nextCursorCreatedAtMillis
                    cursorFileId = page.nextCursorFileId
                    cursor = page.nextCursor
                    _state.update {
                        it.copy(
                            isLoadingMore = false,
                            items = (it.items + page.items).distinctBy { asset -> asset.viewerId },
                            pagesCompleted = it.pagesCompleted + 1,
                            canLoadMore = page.hasMore,
                            savedAtMillis = oldestSavedAt(it.savedAtMillis, page.savedAtMillis),
                            appendFailed = false,
                            listErrorRes = null,
                        )
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    _state.update { it.copy(isLoadingMore = false) }
                    throw e
                } catch (e: Exception) {
                    val denied = e.isAccessDeniedOrMissing()
                    if (denied) { cursorCreatedAt = null; cursorFileId = ""; cursor = "" }
                    _state.update {
                        it.copy(isLoadingMore = false, appendFailed = !denied,
                            listErrorRes = cloudErrorMessageRes(e, (appContext as BarkCloudApplication).networkStatus.hasNetwork),
                            items = if (denied) emptyList() else it.items, canLoadMore = if (denied) false else it.canLoadMore,
                        savedAtMillis = if (denied) null else it.savedAtMillis)
                    }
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

    fun upload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _state.update { it.copy(isUploading = true) }
        viewModelScope.launch {
            var failures = 0
            var failure: Throwable? = null
            try {
                uris.forEach { uri ->
                    try {
                    (appContext as BarkCloudApplication).uploadQueue.enqueue(
                        uri,
                        queryFileName(appContext, uri),
                        source = com.barkfluff.BarkCloud.data.upload.UploadSource.MANUAL,
                    )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        failures++
                        failure = error
                    }
                }
                if (failures < uris.size) UploadScheduler.enqueue(appContext)
                _state.update {
                    it.copy(isUploading = false, snackbar = when {
                        failures == 0 -> UPLOAD_QUEUED
                        failures < uris.size -> UPLOAD_PARTIAL
                        else -> failure?.let { e -> cloudErrorMessage(appContext, e, (appContext as BarkCloudApplication).networkStatus.hasNetwork) }
                            ?: (appContext as BarkCloudApplication).getString(com.barkfluff.BarkCloud.R.string.cloud_error_generic)
                    })
                }
                reload()
            } catch (error: CancellationException) {
                throw error
            } finally {
                _state.update { it.copy(isUploading = false) }
            }
        }
    }

    fun addFavorite(fileId: String) {
        viewModelScope.launch {
            try {
                cloudRepository.addFavorite(fileId)
                _state.update { it.copy(snackbar = FAVORITE_ADDED) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(snackbar = cloudErrorMessage(appContext, e, (appContext as BarkCloudApplication).networkStatus.hasNetwork)) }
            }
        }
    }

    fun removeItems(fileIds: Set<String>) = _state.update {
        it.copy(items = it.items.filterNot { asset -> asset.id in fileIds })
    }

    fun addToVault(asset: MediaAsset) {
        (appContext as BarkCloudApplication).vaultStore.add(VaultItem.from(asset))
        _state.update { it.copy(snackbar = VAULT_ADDED) }
    }

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    companion object {
        private const val CHANGES_DEBOUNCE_MILLIS = 1_000L
        private const val UPLOAD_PARTIAL = "Часть файлов не загрузилась"
        private const val UPLOAD_QUEUED = "Загрузка поставлена в очередь"
        private const val FAVORITE_ADDED = "Добавлено в избранное"
        private const val VAULT_ADDED = "Добавлено в vault"

        fun factory(kind: CloudMediaKind): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return MediaGridViewModel(app, app.cloudRepository, kind, GallerySortStore.load(app)) as T
            }
        }
    }
}
