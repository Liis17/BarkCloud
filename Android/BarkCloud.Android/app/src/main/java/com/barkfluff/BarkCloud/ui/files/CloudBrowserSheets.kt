package com.barkfluff.BarkCloud.ui.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.PlaylistCard
import com.barkfluff.BarkCloud.files.ui.formatSize
import com.barkfluff.BarkCloud.ui.components.CloudMediaInfoContent
import com.barkfluff.BarkCloud.ui.components.CloudMediaInfoViewModel
import com.barkfluff.BarkCloud.ui.components.TextInputDialog

/** Выбор плейлиста назначения: список плейлистов и создание нового. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudPlaylistPickerSheet(
    playlists: List<PlaylistCard>,
    onPick: (PlaylistCard) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.cloud_playlist_pick_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).navigationBarsPadding()) {
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.cloud_playlist_new)) },
                    leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { creating = true },
                )
            }
            if (playlists.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.cloud_playlist_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    )
                }
            }
            items(playlists, key = { it.id }) { playlist ->
                ListItem(
                    headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(stringResource(R.string.cloud_playlist_tracks, playlist.itemsCount)) },
                    leadingContent = { Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = null) },
                    trailingContent = { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { onPick(playlist) },
                )
            }
        }
    }
    if (creating) {
        TextInputDialog(
            title = stringResource(R.string.cloud_playlist_new),
            label = stringResource(R.string.cloud_playlist_name_hint),
            confirmText = stringResource(R.string.files_dialog_create),
            onConfirm = { name -> creating = false; onCreate(name) },
            onDismiss = { creating = false },
        )
    }
}

/**
 * Свойства выбранного. Один файл — полные свойства (как в просмотрщике: размер, дата, поиск и теги,
 * метаданные); одна папка — имя и тип; несколько элементов — количество, общий размер и разбивка по типам.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudPropertiesSheet(
    targets: CloudSelectionTargets,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.cloud_props_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        val single = targets.files.singleOrNull()
        when {
            single != null && targets.directories.isEmpty() -> SingleFileProperties(single)
            else -> SummaryProperties(targets)
        }
    }
}

@Composable
private fun SingleFileProperties(file: com.barkfluff.BarkCloud.data.cloud.CloudFileEntry) {
    val infoViewModel: CloudMediaInfoViewModel = viewModel(key = "cloud-browser-properties", factory = CloudMediaInfoViewModel.factory())
    val infoState by infoViewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(file.fileId) { infoViewModel.load(file.fileId) }
    Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
        // Имя записи в папке может отличаться от имени файла при загрузке.
        CloudMediaInfoContent(
            asset = file.asset.copy(fileName = file.name),
            state = infoState,
            onSave = infoViewModel::save,
        )
    }
}

@Composable
private fun SummaryProperties(targets: CloudSelectionTargets) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 8.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val singleDir = targets.directories.singleOrNull()?.takeIf { targets.files.isEmpty() }
        if (singleDir != null) {
            Text(singleDir.name, style = MaterialTheme.typography.titleMedium)
            PropertyRow(stringResource(R.string.cloud_props_type), stringResource(R.string.cloud_props_type_folder))
            return@Column
        }
        PropertyRow(stringResource(R.string.cloud_props_selected), targets.count.toString())
        if (targets.files.isNotEmpty()) {
            PropertyRow(stringResource(R.string.cloud_props_total_size), formatSize(context, targets.files.sumOf { it.asset.fileSize }))
        }
        val byKind = targets.files.groupingBy { it.asset.kind }.eachCount()
        listOf(
            R.string.cloud_props_folders to targets.directories.size,
            R.string.cloud_props_photos to (byKind[CloudMediaKind.PHOTO] ?: 0),
            R.string.cloud_props_videos to (byKind[CloudMediaKind.VIDEO] ?: 0),
            R.string.cloud_props_audio to (byKind[CloudMediaKind.AUDIO] ?: 0),
            R.string.cloud_props_documents to (byKind[CloudMediaKind.DOCUMENT] ?: 0),
            R.string.cloud_props_other to (byKind[CloudMediaKind.OTHER] ?: 0),
        ).filter { it.second > 0 }.forEach { (label, count) ->
            PropertyRow(stringResource(label), count.toString())
        }
    }
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}
