package com.barkfluff.BarkCloud.ui.components

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.files.ui.formatChildCount
import com.barkfluff.BarkCloud.ui.selection.toggled
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import kotlinx.coroutines.CancellationException

/** Все альбомы владельца (страницами до конца списка) для выбора назначения. */
internal suspend fun loadAllAlbums(albums: AlbumRepository): List<AlbumCard> {
    val result = mutableListOf<AlbumCard>()
    var page = albums.listAlbums()
    result.addAll(page.albums)
    while (page.hasMore) {
        page = albums.listAlbums(cursorUpdatedAtMillis = page.nextCursorUpdatedAtMillis, cursorAlbumId = page.nextCursorAlbumId)
        result.addAll(page.albums)
    }
    return result
}

internal suspend fun loadAllAlbumsOrShowError(
    albums: AlbumRepository,
    context: Context,
    snackbarHostState: SnackbarHostState,
): List<AlbumCard>? {
    while (true) {
        try {
            return loadAllAlbums(albums)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val hasNetwork = (context.applicationContext as BarkCloudApplication).networkStatus.hasNetwork
            val result = snackbarHostState.showSnackbar(
                message = context.getString(cloudErrorMessageRes(error, hasNetwork)),
                actionLabel = context.getString(R.string.common_retry),
                withDismissAction = true,
            )
            if (result != SnackbarResult.ActionPerformed) return null
        }
    }
}

/** Добавляет файлы в каждый альбом по очереди. */
internal suspend fun AlbumRepository.addItemsToAlbums(albumIds: List<String>, fileIds: List<String>) {
    albumIds.forEach { addItems(it, fileIds) }
}

/**
 * Выбор альбомов назначения сеткой с обложками. Нажатие сразу выбирает один альбом; удержание
 * включает выбор нескольких, и тогда назначение подтверждается кнопкой. [enabled] блокирует выбор,
 * пока выполняется операция.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CloudAlbumPickerDialog(
    albums: List<AlbumCard>,
    enabled: Boolean,
    onPick: (List<AlbumCard>) -> Unit,
    onDismiss: () -> Unit,
    fileIds: List<String> = emptyList(),
) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as BarkCloudApplication
    var locked by remember(albums, fileIds) { mutableStateOf(emptySet<String>()) }
    var selected by remember(albums, fileIds) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(albums, fileIds) {
        locked = app.albumRepository.lockedAlbums(fileIds, albums.map { it.id })
        selected = selected - locked
    }
    val selecting = selected.isNotEmpty()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 720.dp).fillMaxHeight(0.82f),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp)) {
                    Text(
                        if (selecting) stringResource(R.string.album_picker_selected, selected.size)
                        else stringResource(R.string.viewer_action_album),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    if (albums.isNotEmpty()) {
                        Text(
                            stringResource(R.string.album_picker_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (albums.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.viewer_albums_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(132.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(albums, key = { it.id }) { album ->
                            AlbumPickerCell(
                                album = album,
                                selecting = selecting,
                                selected = album.id in selected,
                                locked = album.id in locked,
                                modifier = Modifier.combinedClickable(
                                    enabled = enabled && album.id !in locked,
                                    onClick = {
                                        if (selecting) selected = selected.toggled(album.id)
                                        else onPick(listOf(album))
                                    },
                                    onLongClick = { selected = selected.toggled(album.id) },
                                ),
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selecting) {
                        TextButton(onClick = { selected = emptySet() }, enabled = enabled) {
                            Text(stringResource(R.string.album_picker_clear))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_action_cancel)) }
                    if (selecting) {
                        Button(
                            onClick = { onPick(albums.filter { it.id in selected && it.id !in locked }) },
                            enabled = enabled,
                            modifier = Modifier.padding(start = 8.dp),
                        ) { Text(stringResource(R.string.album_picker_add, selected.size)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumPickerCell(
    album: AlbumCard,
    selecting: Boolean,
    selected: Boolean,
    locked: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val shape = MaterialTheme.shapes.large
    Column(modifier.clip(shape)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            if (album.coverPreviewUrl != null) {
                RemoteImage(
                    url = album.coverPreviewUrl,
                    contentDescription = album.name,
                    modifier = Modifier.fillMaxSize(),
                    fileId = album.coverFileId,
                )
            } else {
                Icon(
                    Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (locked) {
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .60f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White)
                }
            } else if (selecting) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = if (selected) 0.22f else 0f)))
                Icon(
                    if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp),
                )
            }
        }
        Text(
            album.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
        )
        Text(
            if (locked) stringResource(R.string.album_picker_already_member) else formatChildCount(context, album.itemsCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}
