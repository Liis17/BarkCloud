package com.barkfluff.BarkCloud.ui.search

import androidx.compose.foundation.background
import com.barkfluff.BarkCloud.ui.components.rememberNoticeHostState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import com.barkfluff.BarkCloud.ui.components.RootTopBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import barkcloud.files.FilesApiOuterClass.SearchHit
import barkcloud.files.FilesApiOuterClass.SearchHitKind
import barkcloud.files.FilesApiOuterClass.SearchSection
import barkcloud.files.FilesApiOuterClass.SearchSectionResult
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.cloud.MediaPreview
import com.barkfluff.BarkCloud.data.cloud.toEpochMillis
import com.barkfluff.BarkCloud.ui.common.CloudRetryMessage
import com.barkfluff.BarkCloud.ui.components.CloudMediaViewer
import com.barkfluff.BarkCloud.ui.components.RemoteImage
import com.barkfluff.BarkCloud.ui.components.ViewerPagination
import com.barkfluff.BarkCloud.ui.components.rememberRemoteOpener
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onOpenAlbum: (String, String) -> Unit,
    onOpenFolder: (String, String) -> Unit,
    onOpenSmartFolder: (String, String) -> Unit,
    menu: @Composable () -> Unit = {},
    viewModel: SearchViewModel = viewModel(factory = SearchViewModel.factory()),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val initialErrorRes = state.initialErrorRes
    val openRemote = rememberRemoteOpener()
    val snackbar = rememberNoticeHostState()
    val scope = rememberCoroutineScope()
    var viewerSection by remember { mutableStateOf<SearchSection?>(null) }
    var viewerAsset by remember { mutableStateOf<MediaAsset?>(null) }
    val viewerSectionResult = state.sections.firstOrNull { it.section == viewerSection }
    val viewerAssets = remember(state.sections, viewerSection) {
        state.sections.firstOrNull { it.section == viewerSection }?.hitsList.orEmpty()
            .filter(SearchHit::isViewerMediaHit)
            .map(SearchHit::toViewerAsset)
    }
    CloudMediaViewer(
        assets = viewerAssets,
        selectedAsset = viewerAsset,
        onDismiss = { viewerAsset = null },
        pagination = ViewerPagination(
            hasMore = viewerSectionResult?.hasMore == true,
            isLoading = state.isInitialLoading || viewerSection in state.loadingMore,
            pagesCompleted = viewerSection?.let { state.pagesCompleted[it] } ?: 0,
        ),
        onPageNearEnd = {
            viewerSectionResult?.let(viewModel::loadMore)
        },
    )
    Scaffold(
        topBar = {
            RootTopBar(stringResource(R.string.tab_search), menu)
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val focusManager = LocalFocusManager.current
            SearchBarDefaults.InputField(
                query = state.query,
                onQueryChange = viewModel::setQuery,
                onSearch = {
                    viewModel.submitSearch()
                    focusManager.clearFocus()
                },
                expanded = false,
                onExpandedChange = {},
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (state.query.isNotEmpty()) {
                    {
                        IconButton(onClick = { viewModel.setQuery("") }) {
                            Icon(Icons.Outlined.Clear, contentDescription = stringResource(R.string.search_clear_query))
                        }
                    }
                } else null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyRow(
                modifier = Modifier.fillMaxWidth().testTag("search-filters"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(SearchType.choices, key = { it.name }) { type ->
                    FilterChip(
                        selected = state.type == type,
                        onClick = { viewModel.setType(type) },
                        label = { Text(stringResource(type.labelRes)) },
                        modifier = Modifier.testTag("search-filter-${type.name}"),
                    )
                }
            }
            if (state.isInitialLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyVerticalGrid(columns = GridCells.Adaptive(112.dp), modifier = Modifier.fillMaxSize()) {
                if (state.query.isBlank()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(stringResource(R.string.search_history_title), style = MaterialTheme.typography.titleMedium)
                            if (state.history.isNotEmpty()) {
                                TextButton(
                                    onClick = viewModel::clearHistory,
                                    modifier = Modifier.testTag("search-history-clear"),
                                ) { Text(stringResource(R.string.search_history_clear)) }
                            }
                        }
                    }
                    if (state.history.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.search_history_empty), Modifier.padding(24.dp)) }
                    } else {
                        items(state.history, span = { GridItemSpan(maxLineSpan) }, key = { it }) { query ->
                            ListItem(
                                headlineContent = { Text(query) },
                                leadingContent = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                trailingContent = {
                                    IconButton(
                                        onClick = { viewModel.removeHistory(query) },
                                        modifier = Modifier.testTag("search-history-remove-${query.hashCode()}"),
                                    ) {
                                        Icon(
                                            Icons.Outlined.Clear,
                                            contentDescription = stringResource(R.string.search_history_remove, query),
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .clickable { viewModel.selectHistory(query) }
                                    .testTag("search-history-item-${query.hashCode()}"),
                            )
                        }
                    }
                } else if (state.query.trim().length < MIN_QUERY_LENGTH) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.search_prompt), Modifier.padding(24.dp)) }
                } else if (initialErrorRes != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        CloudRetryMessage(
                            messageRes = initialErrorRes,
                            onRetry = viewModel::retryInitial,
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                        )
                    }
                } else if (!state.isInitialLoading && state.sections.all { it.hitsCount == 0 }) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.search_empty), Modifier.padding(24.dp)) }
                }

                state.sections.sortedBy { section ->
                    when (section.section) {
                        SearchSection.SEARCH_SECTION_PHOTOS -> 0
                        SearchSection.SEARCH_SECTION_VIDEOS -> 1
                        else -> 2
                    }
                }.forEach { section ->
                    if (section.hitsCount > 0) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "heading-${section.section}") {
                            Text(
                                stringResource(sectionLabel(section.section)),
                                Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        items(
                            section.hitsList,
                            key = { "${section.section}:${it.kind}:${it.id}" },
                            span = { GridItemSpan(if (it.isViewerMediaHit) 1 else maxLineSpan) },
                        ) { hit ->
                            SearchResultRow(
                                hit = hit,
                                onClick = {
                                    when (hit.kind) {
                                        SearchHitKind.SEARCH_HIT_KIND_ALBUM -> {
                                            viewModel.recordCurrentQuery()
                                            onOpenAlbum(hit.id, hit.title)
                                        }
                                        SearchHitKind.SEARCH_HIT_KIND_DYNAMIC_FOLDER -> {
                                            viewModel.recordCurrentQuery()
                                            onOpenSmartFolder(hit.id, hit.title)
                                        }
                                        SearchHitKind.SEARCH_HIT_KIND_FOLDER -> {
                                            viewModel.recordCurrentQuery()
                                            onOpenFolder(hit.id, hit.title)
                                        }
                                        else -> if (hit.isViewerMediaHit) {
                                            viewModel.recordCurrentQuery()
                                            viewerSection = section.section
                                            viewerAsset = hit.toViewerAsset()
                                        } else if (hit.fileId.isNotBlank()) {
                                            viewModel.recordCurrentQuery()
                                            openRemote(hit.fileId, hit.title) {
                                                scope.launch { snackbar.showSnackbar(it) }
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                    val appendError = state.appendErrors[section.section]
                    if (appendError != null) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "retry-${section.section}") {
                            CloudRetryMessage(
                                messageRes = appendError,
                                onRetry = { viewModel.retryMore(section.section) },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (section.hasMore) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "load-more-${section.section}") {
                            if (section.section in state.loadingMore) {
                                CircularProgressIndicator(
                                    Modifier.padding(16.dp).size(24.dp).testTag("search-loading-${section.section}"),
                                )
                            } else {
                                TextButton(
                                    onClick = { viewModel.loadMore(section) },
                                    modifier = Modifier.testTag("search-load-more-${section.section}"),
                                ) { Text(stringResource(R.string.common_load_more)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(hit: SearchHit, onClick: () -> Unit) {
    if (hit.isViewerMediaHit) {
        SearchThumbnail(
            hit,
            Modifier.padding(2.dp).fillMaxWidth().clickable(onClick = onClick)
                .semantics { contentDescription = hit.title },
        )
        return
    }
    ListItem(
        headlineContent = { Text(hit.title) },
        supportingContent = {
            Text(listOf(hit.subtitle, hit.matchValue).filter(String::isNotBlank).distinct().joinToString(" · "))
        },
        leadingContent = {
            SearchThumbnail(hit, Modifier.width(56.dp))
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SearchThumbnail(hit: SearchHit, modifier: Modifier) {
    val hasPreview = hit.previewUrl.isNotBlank()
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            hit.placeholderIcon(),
            contentDescription = null,
            modifier = if (hasPreview) Modifier else Modifier.testTag("search-placeholder-${hit.id}"),
        )
        if (hasPreview) {
            RemoteImage(
                url = hit.previewUrl,
                fileId = hit.fileId.takeIf(String::isNotBlank),
                contentDescription = null,
                modifier = Modifier.fillMaxSize().testTag("search-thumbnail-${hit.id}"),
            )
        }
        if (hit.kind == SearchHitKind.SEARCH_HIT_KIND_VIDEO) {
            Icon(
                Icons.Outlined.PlayArrow,
                contentDescription = null,
                modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), RoundedCornerShape(50)),
            )
        }
    }
}

@Composable
private fun SearchHit.placeholderIcon() = when (kind) {
    SearchHitKind.SEARCH_HIT_KIND_PHOTO -> Icons.Outlined.Image
    SearchHitKind.SEARCH_HIT_KIND_VIDEO -> Icons.Outlined.VideoLibrary
    SearchHitKind.SEARCH_HIT_KIND_ALBUM -> Icons.Outlined.Album
    SearchHitKind.SEARCH_HIT_KIND_FOLDER, SearchHitKind.SEARCH_HIT_KIND_DYNAMIC_FOLDER -> Icons.Outlined.Folder
    else -> Icons.Outlined.Description
}

private fun sectionLabel(section: SearchSection): Int = when (section) {
    SearchSection.SEARCH_SECTION_PHOTOS -> R.string.media_segment_photos
    SearchSection.SEARCH_SECTION_VIDEOS -> R.string.search_type_videos
    SearchSection.SEARCH_SECTION_ALBUMS -> R.string.search_albums
    SearchSection.SEARCH_SECTION_FOLDERS -> R.string.search_folders
    else -> R.string.tab_files
}

private val SearchHit.isViewerMediaHit: Boolean
    get() = kind == SearchHitKind.SEARCH_HIT_KIND_PHOTO || kind == SearchHitKind.SEARCH_HIT_KIND_VIDEO

private fun SearchHit.toViewerAsset(): MediaAsset = MediaAsset(
    id = fileId,
    fileName = title,
    fileSize = size,
    kind = if (kind == SearchHitKind.SEARCH_HIT_KIND_VIDEO) CloudMediaKind.VIDEO else CloudMediaKind.PHOTO,
    previews = previewUrl.takeIf(String::isNotEmpty)
        ?.let { listOf(MediaPreview(it, width = SEARCH_PREVIEW_WIDTH_PX)) }
        .orEmpty(),
    createdAtMillis = if (hasCreatedAt()) createdAt.toEpochMillis() else 0L,
    jpegViewUrl = jpegViewUrl.ifEmpty { null },
)

private const val MIN_QUERY_LENGTH = 2
private const val SEARCH_PREVIEW_WIDTH_PX = 512
