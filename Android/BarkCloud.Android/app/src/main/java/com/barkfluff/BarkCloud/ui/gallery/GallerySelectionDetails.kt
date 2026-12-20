package com.barkfluff.BarkCloud.ui.gallery

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cache.withCloudOriginal
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.gallery.DeviceMedia
import com.barkfluff.BarkCloud.files.data.MimeIcon
import com.barkfluff.BarkCloud.files.ui.formatSize
import com.barkfluff.BarkCloud.ui.components.*

internal suspend fun downloadGallerySelection(context: Context, ids: List<String>, assets: List<MediaAsset>) {
    val app = context.applicationContext as BarkCloudApplication
    val selected = ids.distinct()
    require(selected.isNotEmpty())
    if (selected.size == 1) {
        val asset = assets.single { it.id == selected.single() }
        val target = cloudFileStoreTarget(asset.kind, MimeIcon.mimeFor(asset.fileName))
        withCloudOriginal(asset, app.fileCache, { app.sharedRepository.getSharedFileDownloadUrl(it) }) {
            saveToMediaStore(context, it, asset.fileName, target)
        }
    } else {
        val zip = app.cloudRepository.createPhotoArchive(selected)
        require(zip.url.isNotBlank())
        val name = java.io.File(zip.fileName).name.takeIf { it.endsWith(".zip", ignoreCase = true) } ?: "BarkCloud.zip"
        val tmp = app.fileTransfer.download(zip.url, "selection-${java.util.UUID.randomUUID()}.zip")
        try { saveToMediaStore(context, tmp, name, cloudFileStoreTarget(CloudMediaKind.OTHER, "application/zip")) }
        finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) { tmp.delete() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GallerySelectionDetails(cloud: List<MediaAsset>, device: List<DeviceMedia>, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ModalBottomSheet(onDismissRequest = onClose) {
        if (cloud.size == 1 && device.isEmpty()) {
            val asset = cloud.single()
            val info: CloudMediaInfoViewModel = viewModel(key = "gallery-selection-info", factory = CloudMediaInfoViewModel.factory())
            val state by info.state.collectAsStateWithLifecycle()
            LaunchedEffect(asset.id) { info.load(asset.id) }
            CloudMediaInfoContent(asset, state, info::save)
        } else {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(20.dp)) {
                Text(stringResource(R.string.viewer_action_info), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.gallery_selection_summary, cloud.size + device.size,
                    formatSize(context, cloud.sumOf { it.fileSize } + device.sumOf { it.sizeBytes })))
                if (device.size == 1 && cloud.isEmpty()) Text(device.single().name)
            }
        }
    }
}
