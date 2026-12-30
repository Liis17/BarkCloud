package com.barkfluff.BarkCloud.ui.gallery

import com.barkfluff.BarkCloud.ui.components.SavedAtLabel
import com.barkfluff.BarkCloud.ui.components.oldestSavedAt
import com.barkfluff.BarkCloud.ui.components.rememberLocalCopyDeleter
import com.barkfluff.BarkCloud.ui.components.rememberNoticeHostState

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.barkfluff.BarkCloud.ui.components.PullRefreshHaptics
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.isOffline
import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteMode
import com.barkfluff.BarkCloud.data.gallery.DeviceDeletePlan
import com.barkfluff.BarkCloud.data.gallery.DeviceMedia
import com.barkfluff.BarkCloud.data.gallery.MediaCloudStatus
import com.barkfluff.BarkCloud.ui.components.CloudAlbumPickerDialog
import com.barkfluff.BarkCloud.ui.common.CloudRetryMessage
import com.barkfluff.BarkCloud.ui.components.CloudMediaViewer
import com.barkfluff.BarkCloud.ui.components.loadAllAlbumsOrShowError
import com.barkfluff.BarkCloud.ui.components.ViewerPagination
import com.barkfluff.BarkCloud.ui.components.CloudMediaTransitionLayout
import com.barkfluff.BarkCloud.ui.components.RefreshContentSurface
import com.barkfluff.BarkCloud.ui.components.RefreshIndicator
import com.barkfluff.BarkCloud.ui.components.contentSurfaceTopPx
import com.barkfluff.BarkCloud.ui.components.MediaThumb
import com.barkfluff.BarkCloud.ui.components.CloudSortMenu
import com.barkfluff.BarkCloud.ui.components.mediaDateSections
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.CloudSortField
import com.barkfluff.BarkCloud.data.cloud.GallerySortStore
import com.barkfluff.BarkCloud.ui.media.MediaCell
import com.barkfluff.BarkCloud.ui.selection.SelectionAction
import com.barkfluff.BarkCloud.ui.selection.SelectionActionBar
import com.barkfluff.BarkCloud.ui.selection.dragSelection
import com.barkfluff.BarkCloud.ui.selection.rememberSelectionSharer
import com.barkfluff.BarkCloud.ui.selection.rememberDragSelection
import com.barkfluff.BarkCloud.ui.selection.viewportBounds
import com.barkfluff.BarkCloud.ui.selection.visibleCells
import com.barkfluff.BarkCloud.ui.media.MediaGridViewModel
import com.barkfluff.BarkCloud.ui.theme.BarkMotion
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import androidx.compose.foundation.clickable
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.ModalBottomSheet
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.barkfluff.BarkCloud.data.offline.OfflineRootKind
import com.barkfluff.BarkCloud.ui.offline.offlineActionIcon
import com.barkfluff.BarkCloud.ui.offline.offlineActionLabel
import com.barkfluff.BarkCloud.ui.offline.rememberOfflineActions
import kotlinx.coroutines.launch
import kotlin.math.min

private fun requiredMediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

internal val pendingPhotoDeleteSaver = listSaver<PendingPhotoDelete?, Any>(
    save = { pending ->
        if (pending == null) emptyList() else listOf(
            ArrayList(pending.deviceMediaKeys),
            ArrayList(pending.cloudFileIds),
            pending.totalCount,
            pending.accountReclaim,
        )
    },
    restore = { saved ->
        if (saved.isEmpty()) null else PendingPhotoDelete(
            deviceMediaKeys = saved[0] as List<String>,
            cloudFileIds = saved[1] as List<String>,
            totalCount = saved[2] as Int,
            accountReclaim = saved[3] as Boolean,
        )
    },
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GalleryScreen(
    account: @Composable () -> Unit,
    onSelectingChange: (Boolean) -> Unit = {},
    viewModel: GalleryViewModel = viewModel(factory = GalleryViewModel.factory()),
    statusBarInsetConsumed: Boolean = false,
    scrollRequest: Int = 0,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val deletionState by viewModel.deletionState.collectAsStateWithLifecycle()
    val photos: MediaGridViewModel = viewModel(key = "cloud-photos", factory = MediaGridViewModel.factory(CloudMediaKind.PHOTO))
    val videos: MediaGridViewModel = viewModel(key = "cloud-videos", factory = MediaGridViewModel.factory(CloudMediaKind.VIDEO))
    val cloudPhotos by photos.state.collectAsStateWithLifecycle()
    val cloudVideos by videos.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as BarkCloudApplication
    val connection by app.serverConnection.state.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val permissions = remember { requiredMediaPermissions() }
    val snackbarHostState = rememberNoticeHostState()
    val gridState = rememberLazyGridState()
    val pullToRefreshState = rememberPullToRefreshState()
    var viewer by remember { mutableStateOf<DeviceMedia?>(null) }
    var cloudViewer by remember { mutableStateOf<MediaAsset?>(null) }
    var deleteDialogOpen by remember { mutableStateOf(false) }
    var deviceConfirm by remember { mutableStateOf<DeviceDeleteConfirm?>(null) }
    var albumPick by remember { mutableStateOf<List<AlbumCard>?>(null) }
    var loadingAlbums by remember { mutableStateOf(false) }
    var pendingDelete by rememberSaveable(stateSaver = pendingPhotoDeleteSaver) {
        mutableStateOf<PendingPhotoDelete?>(null)
    }
    var datesOpen by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshQueued by remember { mutableStateOf(false) }
    var dragSelecting by remember { mutableStateOf(false) }
    var selectionToolbarHeightPx by remember { mutableStateOf(0) }
    val sharer = rememberSelectionSharer()
    val offline = rememberOfflineActions()

    var chosenSort by remember { mutableStateOf(GallerySortStore.load(context)) }
    val sortSupported = cloudPhotos.sortSupported && cloudVideos.sortSupported
    val sort = if (sortSupported) chosenSort else CloudSort.GALLERY_DEFAULT
    // Дата создания из EXIF — местное время съёмки без пояса, сервер отдаёт его как UTC.
    val dateZone = if (sort.field == CloudSortField.TAKEN) ZoneOffset.UTC else ZoneId.systemDefault()
    val timeline = remember(cloudPhotos.items, cloudVideos.items, sort) {
        (cloudPhotos.items + cloudVideos.items).distinctBy { it.id }.map { PhotoTimelineItem.Cloud(it) }
            .let { items -> if (sort.descending) items.sortedByDescending { it.dateMillis } else items.sortedBy { it.dateMillis } }
    }
    val dateSections = remember(timeline, dateZone) { mediaDateSections(timeline, dateZone, sort.descending) { it.dateMillis } }
    val cloudAssets = remember(timeline) { timeline.mapNotNull { (it as? PhotoTimelineItem.Cloud)?.asset } }
    val selectedDeviceMediaKeys = state.selected
        .filter { it.startsWith(DEVICE_SELECTION_PREFIX) }
        .map { it.removePrefix(DEVICE_SELECTION_PREFIX) }
    val selectedCloudIds = state.selected
        .filter { it.startsWith(CLOUD_SELECTION_PREFIX) }
        .map { it.removePrefix(CLOUD_SELECTION_PREFIX) }

    val selectedAssets = remember(cloudAssets, state.selected) {
        val ids = selectedCloudIds.toSet()
        cloudAssets.filter { it.id in ids }
    }
    var allFavorites by remember(state.selected) { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var editingFavorites by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    LaunchedEffect(selectedAssets, state.selected) {
        allFavorites = false
        // Larger selections still support idempotent Add without hundreds of status lookups.
        if (selectedCloudIds.size in 1..24 && selectedAssets.size == selectedCloudIds.size && selectedDeviceMediaKeys.isEmpty()) {
            allFavorites = kotlinx.coroutines.withTimeoutOrNull(5_000) {
                selectedAssets.chunked(4).all { batch ->
                    coroutineScope { batch.map { asset -> async { app.cloudRepository.mediaFavorite(asset) } }.all { it.await() == true } }
                }
            } == true
        }
    }
    if (showDetails && state.selecting) {
        GallerySelectionDetails(selectedAssets, viewModel.selectedDeviceTargets(selectedDeviceMediaKeys)) { showDetails = false }
    }

    val selectableKeys = remember(dateSections) { dateSections.flatMap { section -> section.items.map { it.key } } }
    val timelineByKey = remember(timeline) { timeline.associateBy { it.key } }
    val dragController = rememberDragSelection(
        orderedKeys = selectableKeys,
        selected = state.selected,
        onSelectionChange = viewModel::setSelection,
        visibleCells = { gridState.visibleCells() },
        viewport = { gridState.viewportBounds(bottomInsetPx = selectionToolbarHeightPx.toFloat()) },
        scrollBy = { gridState.scrollBy(it) },
        onDragActiveChange = { dragSelecting = it },
    )

    fun requestRefresh() {
        if (deletionState.isBusy || dragSelecting) return
        if (refreshing) {
            refreshQueued = true
            return
        }
        refreshing = true
        scope.launch {
            try {
                do {
                    refreshQueued = false
                    coroutineScope {
                        val local = async { if (state.permissionGranted) viewModel.reloadAndWait() }
                        val cloudPhotosReload = async { photos.reloadAndWait() }
                        val cloudVideosReload = async { videos.reloadAndWait() }
                        local.await()
                        cloudPhotosReload.await()
                        cloudVideosReload.await()
                    }
                } while (refreshQueued)
            } finally {
                refreshing = false
            }
        }
    }

    val statusBarHeight = if (statusBarInsetConsumed) 0.dp
        else androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val statusBarHeightPx = with(density) { statusBarHeight.toPx() }
    val headerHeight = statusBarHeight + 64.dp
    val headerHeightPx = with(density) { headerHeight.toPx() }
    val maxHeaderCollapsePx = headerHeightPx
    val pullThresholdPx = with(density) { PullToRefreshDefaults.PositionalThreshold.toPx() }
    var headerCollapsePx by rememberSaveable { mutableStateOf(0f) }
    LaunchedEffect(maxHeaderCollapsePx) { headerCollapsePx = headerCollapsePx.coerceAtMost(maxHeaderCollapsePx) }
    var handledScroll by remember { mutableIntStateOf(scrollRequest) }
    LaunchedEffect(scrollRequest) {
        if (handledScroll != scrollRequest) {
            handledScroll = scrollRequest
            gridState.animateScrollToItem(0)
            headerCollapsePx = 0f
        }
    }
    var columnOverride by rememberSaveable { mutableIntStateOf(0) }
    val paginationSectionSizes by rememberUpdatedState(remember(dateSections) { dateSections.map { it.items.size } })
    var dateHeadingHeightPx by remember { mutableIntStateOf(0) }
    LaunchedEffect(gridState, photos, videos) {
        snapshotFlow {
            val layout = gridState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()
            val columns = columnOverride.takeIf { it > 0 }
                ?: (layout.viewportSize.width / with(density) { 120.dp.toPx() }).toInt().coerceAtLeast(1)
            val cellHeight = layout.visibleItemsInfo.firstOrNull { it.size.height == it.size.width }?.size?.height
                ?: (layout.viewportSize.width / columns)
            val remaining = if (last != null) galleryRemainingPx(
                paginationSectionSizes, columns, last.index,
                last.offset.y + last.size.height - layout.viewportEndOffset + layout.afterContentPadding,
                cellHeight, dateHeadingHeightPx,
            ) else Int.MAX_VALUE
            Triple(
                remaining <= 500 && paginationSectionSizes.isNotEmpty() && !deletionState.isBusy && !refreshing &&
                    !cloudPhotos.isLoading && !cloudVideos.isLoading,
                cloudPhotos.items.size,
                cloudVideos.items.size,
            )
        }.collect { (nearEnd, _, _) ->
            if (nearEnd) {
                if (cloudPhotos.canLoadMore && !cloudPhotos.isLoadingMore) photos.loadMore()
                if (cloudVideos.canLoadMore && !cloudVideos.isLoadingMore) videos.loadMore()
            }
        }
    }

    val headerScrollConnection = remember(gridState, maxHeaderCollapsePx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val delta = available.y
                if (delta < 0f) {
                    val consumed = min(-delta, maxHeaderCollapsePx - headerCollapsePx)
                    if (consumed > 0f) {
                        headerCollapsePx += consumed
                        return Offset(0f, -consumed)
                    }
                } else if (delta > 0f) {
                    val consumed = min(delta, headerCollapsePx)
                    if (consumed > 0f) {
                        headerCollapsePx -= consumed
                        return Offset(0f, consumed)
                    }
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (available.y <= 0f || gridState.canScrollBackward) return Offset.Zero
                val expanded = min(available.y, headerCollapsePx)
                if (expanded <= 0f) return Offset.Zero
                headerCollapsePx -= expanded
                return Offset(0f, expanded)
            }
        }
    }

    LaunchedEffect(connection.isOffline) {
        if (connection.isOffline) {
            photos.loadIfNeeded()
            videos.loadIfNeeded()
        } else {
            photos.reload()
            videos.reload()
        }
    }
    LaunchedEffect(cloudPhotos.snackbar) {
        cloudPhotos.snackbar?.let { snackbarHostState.showSnackbar(it); photos.snackbarShown() }
    }
    LaunchedEffect(cloudVideos.snackbar) {
        cloudVideos.snackbar?.let { snackbarHostState.showSnackbar(it); videos.snackbarShown() }
    }
    LaunchedEffect(state.snackbar) {
        state.snackbar?.let { snackbarHostState.showSnackbar(it); viewModel.snackbarShown() }
    }
    LaunchedEffect(deletionState.deletedCloudIds) {
        val deletedIds = deletionState.deletedCloudIds
        if (deletedIds.isNotEmpty()) {
            photos.removeItems(deletedIds)
            videos.removeItems(deletedIds)
            viewModel.acknowledgeDeletedCloudIds(deletedIds)
        }
    }
    LaunchedEffect(deletionState.results.firstOrNull()?.id) {
        val result = deletionState.results.firstOrNull() ?: return@LaunchedEffect
        val message = if (result.accountReclaim) {
            context.getString(R.string.gallery_device_copies_deleted, result.deletedCount)
        } else {
            context.getString(R.string.gallery_delete_result, result.deletedCount, result.totalCount)
        }
        snackbarHostState.showSnackbar(message)
        viewModel.acknowledgeDeleteResult(result.id)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> viewModel.onPermissionResult(result.values.all { it }) }
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val pending = pendingDelete
        pendingDelete = null
        if (pending != null) {
            viewModel.completeSystemDelete(pending, result.resultCode == Activity.RESULT_OK)
        }
    }

    fun launchSystemDelete(
        pending: PendingPhotoDelete,
        uris: List<android.net.Uri>,
    ) {
        if (uris.isEmpty() || !viewModel.beginSystemDelete(pending)) return
        try {
            val request = MediaStore.createDeleteRequest(context.contentResolver, uris)
            pendingDelete = pending
            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } catch (e: Exception) {
            pendingDelete = null
            viewModel.abortSystemDelete()
            scope.launch { snackbarHostState.showSnackbar(e.message ?: context.getString(R.string.common_error_generic)) }
        }
    }

    /** План проверяется сейчас (хеши и облако), число копий показывается до системного диалога. */
    fun beginDeviceDelete(mode: DeviceDeleteMode, deviceMediaKeys: List<String>, cloudIds: List<String>) {
        scope.launch {
            val prepared = viewModel.prepareDeviceDelete(mode, deviceMediaKeys)
            val plan = prepared.plan
            if (plan.devicePhotos.isEmpty()) {

                snackbarHostState.showSnackbar(context.getString(R.string.device_delete_nothing))
                return@launch
            }
            deviceConfirm = DeviceDeleteConfirm(prepared, cloudIds)
        }
    }

    val localCopies = rememberLocalCopyDeleter()

    LaunchedEffect(Unit) {
        val permissionGranted = permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (permissionGranted) viewModel.onPermissionResult(true) else permissionLauncher.launch(permissions)
    }
    BackHandler(enabled = state.selecting) { viewModel.clearSelection() }
    // Во время выделения нижние вкладки скрываются, их место занимает панель действий.
    LaunchedEffect(state.selecting) { onSelectingChange(state.selecting) }

    val savedAtMillis = oldestSavedAt(cloudPhotos.savedAtMillis, cloudVideos.savedAtMillis)
    CloudMediaTransitionLayout(cloudViewer?.id) {
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Шапка выбора рисуется поверх сетки: подложка не сдвигается при входе в выбор, иначе ряды
        // уезжают из-под пальца и протягивание захватывает лишний ряд.
        val header: @Composable () -> Unit = {
            GalleryHeader(
                height = headerHeight,
                account = account,
                onDates = if (dateSections.size > 1) ({ datesOpen = true }) else null,
                sortMenu = {
                    if (sortSupported) CloudSortMenu(sort, listOf(CloudSortField.UPLOADED, CloudSortField.TAKEN), enabled = !deletionState.isBusy) { next ->
                        chosenSort = next
                        GallerySortStore.save(context, next)
                        photos.setSort(next)
                        videos.setSort(next)
                        scope.launch { gridState.scrollToItem(0) }
                    }
                },
                selecting = state.selecting,
                selectedCount = state.selected.size,
                onClearSelection = viewModel::clearSelection,
                enabled = !deletionState.isBusy,
                modifier = Modifier.align(Alignment.TopCenter).graphicsLayer {
                    translationY = if (state.selecting) 0f else -headerCollapsePx
                },
            )
        }
        if (!state.selecting) header()

        PullRefreshHaptics(pullToRefreshState, refreshing)
        PullToRefreshBox(
            state = pullToRefreshState,
            isRefreshing = refreshing,
            onRefresh = ::requestRefresh,
            modifier = Modifier.fillMaxSize().nestedScroll(headerScrollConnection),
            indicator = {
                RefreshIndicator(
                    pullProgress = { pullToRefreshState.distanceFraction },
                    isRefreshing = refreshing,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = statusBarHeight),
                    gapHeightPx = {
                        headerHeightPx - statusBarHeightPx - headerCollapsePx +
                            pullThresholdPx * pullToRefreshState.distanceFraction
                    },
                )
            },
        ) {
            RefreshContentSurface(
                modifier = Modifier.fillMaxSize(),
                topOffsetPx = {
                    contentSurfaceTopPx(
                        headerHeightPx = headerHeightPx,
                        collapsedHeaderPx = headerCollapsePx,
                    )
                },
                pullOffsetPx = { pullThresholdPx * pullToRefreshState.distanceFraction },
            ) {
                LazyVerticalGrid(
                    columns = if (columnOverride == 0) GridCells.Adaptive(120.dp) else GridCells.Fixed(columnOverride),
                    modifier = Modifier.fillMaxSize().galleryZoom(state.selecting, { columnOverride }) {
                        columnOverride = it
                    }.dragSelection(dragController) { key ->
                        if (!deletionState.isBusy) {
                            if (state.selecting) {
                                viewModel.toggle(key)
                            } else when (val item = timelineByKey[key]) {
                                is PhotoTimelineItem.Device -> viewer = item.media
                                is PhotoTimelineItem.Cloud -> cloudViewer = item.asset
                                null -> Unit
                            }
                        }
                    },
                    state = gridState,
                    userScrollEnabled = !dragSelecting,
                    contentPadding = PaddingValues(
                        bottom = 20.dp + if (state.selecting) with(density) { selectionToolbarHeightPx.toDp() } else 0.dp,
                    ),
                ) {
                    if (!refreshing && timeline.isEmpty() && (cloudPhotos.isLoading || cloudVideos.isLoading)) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                LoadingIndicator()
                            }
                        }
                    }
                    dateSections.forEach { section ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                // Внутри первого заголовка, чтобы не сдвигать индексы сетки.
                                if (section === dateSections.first()) SavedAtLabel(savedAtMillis)
                                Text(
                                    section.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.fillMaxWidth()
                                        .onSizeChanged { dateHeadingHeightPx = it.height }
                                        .clickable(enabled = !deletionState.isBusy) {
                                            val keys = section.items.map { it.key }
                                            viewModel.setSelection(
                                                if (state.selected.containsAll(keys)) state.selected - keys.toSet()
                                                else state.selected + keys,
                                            )
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                        }
                        items(section.items, key = { it.key }) { item ->
                            when (item) {
                                is PhotoTimelineItem.Device -> GalleryCell(
                                    media = item.media,
                                    selecting = state.selecting,
                                    selected = item.key in state.selected,
                                    cloudStatus = state.cloudStates[item.media.mediaKey],
                                    onAppear = { viewModel.observeCloudPresence(item.media) },
                                )
                                is PhotoTimelineItem.Cloud -> MediaCell(
                                    asset = item.asset,
                                    selecting = state.selecting,
                                    selected = item.key in state.selected,
                                )
                            }
                        }
                    }
                    cloudPhotos.listErrorRes?.let { errorRes ->
                        item(key = "cloud-photos-error", span = { GridItemSpan(maxLineSpan) }) {
                            CloudRetryMessage(errorRes, photos::retry, Modifier.fillMaxWidth().padding(8.dp))
                        }
                    }
                    cloudVideos.listErrorRes?.let { errorRes ->
                        item(key = "cloud-videos-error", span = { GridItemSpan(maxLineSpan) }) {
                            CloudRetryMessage(errorRes, videos::retry, Modifier.fillMaxWidth().padding(8.dp))
                        }
                    }
                    if (timeline.isEmpty() && !cloudPhotos.isLoading && !cloudVideos.isLoading &&
                        cloudPhotos.listErrorRes == null && cloudVideos.listErrorRes == null
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                SavedAtLabel(savedAtMillis)
                                Text(stringResource(R.string.photos_empty), modifier = Modifier.padding(24.dp))
                            }
                        }
                    }

                }
            }
        }

        if (state.selecting) header()

        AnimatedVisibility(
            visible = state.selecting,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(BarkMotion.spatial()) { it } + fadeIn(BarkMotion.effect()),
            exit = ExitTransition.None,
        ) {
            GallerySelectionToolbar(
                modifier = Modifier.onSizeChanged { selectionToolbarHeightPx = it.height }
                    .windowInsetsPadding(WindowInsets.navigationBars),
                actions = state.selectionActions,
                isBusy = deletionState.isBusy || state.isQueueing || loadingAlbums || downloading || editingFavorites,
                isQueueing = state.isQueueing,
                isSharing = sharer.isPreparing,
                isLoadingAlbums = loadingAlbums,
                allFavorites = allFavorites,
                hasDownload = selectedCloudIds.isNotEmpty() && selectedDeviceMediaKeys.isEmpty(),
                onInfo = { showDetails = true },
                offlineSaved = offline.isSaved(OfflineRootKind.FILE, selectedCloudIds),
                onOffline = {
                    offline.toggleFiles(selectedAssets.map { it to it.fileName })
                    viewModel.clearSelection()
                },
                onDownload = {
                    if (!downloading) scope.launch {
                        downloading = true
                        val message = try {
                            downloadGallerySelection(context, selectedCloudIds, selectedAssets)
                            R.string.viewer_action_download_complete
                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                        catch (error: Exception) { com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes(error, app.networkStatus.hasNetwork) }
                        finally { downloading = false }
                        snackbarHostState.showSnackbar(context.getString(message))
                    }
                },
                onShare = {
                    sharer.share(
                        cloud = selectedCloudIds.mapNotNull { id -> (timelineByKey["$CLOUD_SELECTION_PREFIX$id"] as? PhotoTimelineItem.Cloud)?.asset },
                        device = viewModel.selectedDeviceTargets(selectedDeviceMediaKeys),
                    )
                },
                onUpload = viewModel::uploadSelected,
                onAlbum = {
                    scope.launch {
                        loadingAlbums = true
                        try { albumPick = loadAllAlbumsOrShowError(app.albumRepository, app, snackbarHostState) }
                        finally { loadingAlbums = false }
                    }
                },
                onFavorite = {
                    scope.launch {
                        editingFavorites = true
                        val remove = allFavorites
                        val added = try { viewModel.addFavorites(selectedCloudIds, remove = remove) } finally { editingFavorites = false }
                        viewModel.removeSelection(added.map { "$CLOUD_SELECTION_PREFIX$it" }.toSet())
                        snackbarHostState.showSnackbar(
                            context.getString(if (remove) R.string.gallery_favorite_removed else R.string.gallery_favorite_result, added.size, selectedCloudIds.size),
                        )
                    }
                },
                onDelete = { deleteDialogOpen = true },
            )
        }

        if (state.isQueueing) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Text(
                        text = stringResource(R.string.share_staging),
                        color = Color.White,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }
    }

    albumPick?.let { choices ->
        CloudAlbumPickerDialog(
            albums = choices,
            fileIds = selectedCloudIds,
            enabled = !deletionState.isBusy,
            onPick = { picked ->
                albumPick = null
                scope.launch {
                    val added = viewModel.addCloudSelectionToAlbums(picked.map { it.id }, selectedCloudIds)
                    if (added > 0) snackbarHostState.showSnackbar(context.getString(R.string.viewer_album_added))
                }
            },
            onDismiss = { albumPick = null },
        )
    }

    deviceConfirm?.let { confirm ->
        val plan = confirm.prepared.plan
        AlertDialog(
            onDismissRequest = { deviceConfirm = null },
            title = { Text(stringResource(R.string.gallery_delete_selected_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (plan.mode == DeviceDeleteMode.KEEP_CLOUD) {
                            stringResource(R.string.device_confirm_keep_cloud, plan.devicePhotos.size)
                        } else {
                            stringResource(R.string.device_confirm_everywhere, plan.devicePhotos.size, plan.cloudCopyCount)
                        },
                    )
                    if (plan.skipped.isNotEmpty()) Text(stringResource(R.string.device_confirm_skipped, plan.skipped.size))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deviceConfirm = null
                    scope.launch {
                        val operationId = viewModel.createDeviceDeleteOperation(confirm.prepared)
                        if (operationId == null) {
                            snackbarHostState.showSnackbar(context.getString(R.string.device_op_login))
                            return@launch
                        }
                        val targets = viewModel.selectedDeviceTargets(plan.devicePhotos)
                        launchSystemDelete(
                            PendingPhotoDelete(
                                deviceMediaKeys = plan.devicePhotos,
                                cloudFileIds = confirm.cloudIds,
                                totalCount = plan.devicePhotos.size + confirm.cloudIds.size,
                                operationId = operationId,
                            ),
                            targets.map { it.uri },
                        )
                    }
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deviceConfirm = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (deleteDialogOpen) {
        val ids = remember { selectedCloudIds.toList() }
        val localKeys = remember { selectedDeviceMediaKeys.toList() }
        var copies by remember { mutableStateOf<List<com.barkfluff.BarkCloud.ui.components.VerifiedLocalCopy>?>(null) }
        var failed by remember { mutableStateOf(false) }
        var checked by remember { mutableStateOf(true) }
        LaunchedEffect(ids) {
            try {
                val scan = localCopies.verifiedCopies(ids)
                copies = scan.copies
                failed = scan.incomplete
            }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { failed = true }
        }
        AlertDialog(
            onDismissRequest = { deleteDialogOpen = false },
            title = { Text(stringResource(if (ids.isEmpty()) R.string.gallery_delete_selected_title else R.string.gallery_trash_action)) },
            text = {
                Column {
                    if (ids.isNotEmpty()) {
                        Text(stringResource(R.string.gallery_trash_count, ids.size))
                        when {
                            !copies.isNullOrEmpty() -> Row(
                                Modifier.fillMaxWidth().then(Modifier.toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Checkbox) { checked = it }),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = null)
                                Text(stringResource(R.string.gallery_trash_device_check, copies.orEmpty().size), Modifier.padding(8.dp))
                            }
                            copies == null && !failed -> Text(stringResource(R.string.gallery_trash_checking))
                        }
                        if (failed) Text(stringResource(R.string.gallery_trash_copies_unknown))
                        if (localKeys.isNotEmpty()) {
                            TextButton(onClick = {
                            deleteDialogOpen = false
                            beginDeviceDelete(DeviceDeleteMode.KEEP_CLOUD, localKeys, emptyList())
                            }) { Text(stringResource(R.string.gallery_trash_local_only, localKeys.size)) }
                            TextButton(onClick = {
                                deleteDialogOpen = false
                                beginDeviceDelete(DeviceDeleteMode.EVERYWHERE, localKeys, ids)
                            }) { Text(stringResource(R.string.gallery_delete_both_count, localKeys.size + ids.size)) }
                        }
                    } else Text(stringResource(R.string.gallery_delete_device_count, localKeys.size))
                }
            },
            confirmButton = {
                TextButton(enabled = !deletionState.isBusy && (ids.isEmpty() || copies != null || failed), onClick = {
                    val verified = if (checked) copies.orEmpty() else emptyList()
                    deleteDialogOpen = false
                    if (ids.isEmpty()) beginDeviceDelete(DeviceDeleteMode.KEEP_CLOUD, localKeys, emptyList())
                    else scope.launch {
                        try {
                            if (verified.isEmpty() || localCopies.deleteVerifiedCopies(verified)) viewModel.deleteCloudOnly(ids)
                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                        catch (error: Exception) { snackbarHostState.showSnackbar(context.getString(com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes(error, app.networkStatus.hasNetwork))) }
                    }
                }) { Text(stringResource(if (ids.isEmpty()) R.string.common_delete else R.string.gallery_trash_action)) }
            },
            dismissButton = { TextButton(onClick = { deleteDialogOpen = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    if (datesOpen) {
        val headings = remember(dateSections) {
            var index = 0
            dateSections.associate { section ->
                // DatePicker кодирует локальный календарный день как полночь UTC.
                val day = Instant.ofEpochMilli(section.items.first().dateMillis).atZone(dateZone).toLocalDate()
                val heading = index
                index += 1 + section.items.size
                day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to heading
            }
        }
        GalleryCalendar(headings, gridState.firstVisibleItemIndex, onDismiss = { datesOpen = false }) { index ->
            datesOpen = false
            scope.launch { gridState.scrollToItem(index) }
        }
    }
    CloudMediaViewer(
        assets = cloudAssets,
        selectedAsset = cloudViewer,
        onDismiss = { cloudViewer = null },
        pagination = ViewerPagination(
            hasMore = cloudPhotos.canLoadMore || cloudVideos.canLoadMore,
            pagesCompleted = cloudPhotos.pagesCompleted + cloudVideos.pagesCompleted,
            isLoading = cloudPhotos.isLoadingMore || cloudVideos.isLoadingMore,
        ),
        onDelete = { item ->
            if (!viewModel.deleteCloudFromViewer(item.id)) throw IllegalStateException()
        },
        onPageNearEnd = {
            if (cloudPhotos.canLoadMore && !cloudPhotos.isLoadingMore) photos.loadMore()
            if (cloudVideos.canLoadMore && !cloudVideos.isLoadingMore) videos.loadMore()
        },
    )
    }
    DeviceMediaViewer(
        items = listOfNotNull(viewer),
        selected = viewer,
        onDismiss = { viewer = null },
    )
}

@Composable
internal fun GalleryHeader(
    height: androidx.compose.ui.unit.Dp,
    account: @Composable () -> Unit,
    onDates: (() -> Unit)? = null,
    sortMenu: @Composable () -> Unit = {},
    selecting: Boolean = false,
    selectedCount: Int = 0,
    onClearSelection: () -> Unit = {},
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.fillMaxWidth().height(height).background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!selecting) sortMenu()
            if (!selecting && onDates != null) {
                IconButton(onClick = onDates) {
                    Icon(Icons.Outlined.DateRange, contentDescription = stringResource(R.string.gallery_dates))
                }
            }
            if (selecting) {
                Text(
                    stringResource(R.string.gallery_selection_count, selectedCount),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClearSelection, enabled = enabled) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.common_cancel))
                }
            } else account()
        }
    }
}

@Composable
internal fun GallerySelectionToolbar(
    modifier: Modifier = Modifier,
    actions: PhotoSelectionActions,
    isBusy: Boolean,
    isQueueing: Boolean,
    isSharing: Boolean,
    isLoadingAlbums: Boolean = false,
    onShare: () -> Unit,
    onUpload: () -> Unit,
    onFavorite: () -> Unit,
    onAlbum: () -> Unit,
    onDelete: () -> Unit,
    allFavorites: Boolean = false,
    hasDownload: Boolean = false,
    onInfo: () -> Unit = {},
    onDownload: () -> Unit = {},
    offlineSaved: Boolean = false,
    onOffline: () -> Unit = {},
) {
    SelectionActionBar(
        modifier = modifier,
        itemSpacing = 9.6.dp,
        actions = buildList {
            add(SelectionAction(Icons.Outlined.Share, stringResource(R.string.viewer_action_share), enabled = !isBusy, loading = isSharing, onClick = onShare))
            add(SelectionAction(Icons.Outlined.Info, stringResource(R.string.viewer_action_info), enabled = !isBusy, onClick = onInfo))
            if (hasDownload) add(SelectionAction(Icons.Outlined.FileDownload, stringResource(R.string.viewer_action_download), enabled = !isBusy, onClick = onDownload))
            if (hasDownload) add(SelectionAction(offlineActionIcon(offlineSaved), offlineActionLabel(offlineSaved), enabled = !isBusy, onClick = onOffline))
            if (actions.uploadCount > 0) {
                add(SelectionAction(Icons.Outlined.CloudUpload, stringResource(R.string.gallery_upload_selected, actions.uploadCount), enabled = !isBusy && !isQueueing, onClick = onUpload))
            }
            if (actions.cloudCount > 0) {
                add(SelectionAction(Icons.Outlined.LibraryAdd, stringResource(R.string.album_add_selected, actions.cloudCount), enabled = !isBusy, loading = isLoadingAlbums, onClick = onAlbum))
            }
            if (actions.favoriteCount > 0) {
                add(SelectionAction(if (allFavorites) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, stringResource(if (allFavorites) R.string.favorites_remove_selected else R.string.gallery_favorite_selected, actions.favoriteCount), enabled = !isBusy, onClick = onFavorite))
            }
            if (actions.deleteCount > 0) {
                add(SelectionAction(Icons.Outlined.Delete, stringResource(R.string.gallery_delete_selected, actions.deleteCount), enabled = !isBusy, onClick = onDelete))
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryCell(
    media: DeviceMedia,
    selecting: Boolean,
    selected: Boolean,
    cloudStatus: MediaCloudStatus?,
    onAppear: () -> Unit,
) {
    LaunchedEffect(media.id) { onAppear() }
    val badgeScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = BarkMotion.spatial(),
        label = "selectBadgeScale",
    )
    val overlayAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (selected) 0.25f else 0f,
        animationSpec = BarkMotion.effect(),
        label = "selectOverlayAlpha",
    )
    Box(
        modifier = Modifier.aspectRatio(1f).padding(1.dp).clip(MaterialTheme.shapes.small),
    ) {
        MediaThumb(
            model = media.uri,
            isVideo = media.isVideo,
            contentDescription = media.name,
            modifier = Modifier.fillMaxSize(),
        )
        if (cloudStatus == MediaCloudStatus.IN_CLOUD) {
            Icon(
                Icons.Filled.CloudDone,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp).size(18.dp),
            )
        }
        if (cloudStatus in setOf(MediaCloudStatus.CHECKING, MediaCloudStatus.QUEUED, MediaCloudStatus.UPLOADING)) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.TopStart).padding(5.dp).size(16.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
        if (selecting) {
            if (!selected) {
                Icon(
                    Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp),
                )
            }
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                },
            )
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = overlayAlpha)))
        }
    }
}

/** Подтверждаемый план удаления фото устройства и выбранные облачные элементы. */
private data class DeviceDeleteConfirm(val prepared: PreparedDeviceDelete, val cloudIds: List<String>)


internal fun Modifier.galleryZoom(
    selecting: Boolean,
    columns: () -> Int,
    onColumns: (Int) -> Unit,
): Modifier = this.pointerInput(selecting) {
    if (selecting) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var zoom = 1f
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                pinching = true
                zoom *= event.calculateZoom()
                if (zoom > 1.25f || zoom < 0.8f) {
                    val current = columns().takeIf { it > 0 } ?: (size.width / 120.dp.roundToPx())
                    onColumns((current + if (zoom > 1f) -1 else 1).coerceIn(2, 5))
                    zoom = 1f
                }
            }
            if (pinching) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryCalendar(
    headings: Map<Long, Int>,
    visibleIndex: Int,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit,
) {
    val available = remember(headings) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis in headings
        }
    }
    val picker = rememberDatePickerState(
        initialDisplayedMonthMillis = headings.entries.lastOrNull { it.value <= visibleIndex }?.key,
        selectableDates = available,
    )
    val index = picker.selectedDateMillis?.let(headings::get)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = index != null, onClick = { index?.let(onJump) }) {
                Text(stringResource(R.string.common_done))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    ) {
        DatePicker(state = picker, title = null, headline = null, showModeToggle = false)
    }
}
