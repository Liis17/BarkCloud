package com.barkfluff.BarkCloud.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.ui.gallery.GalleryAccountDialog
import com.barkfluff.BarkCloud.ui.gallery.GalleryViewModel
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Person
import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.net.FileTransferService
import com.barkfluff.BarkCloud.ui.components.RemoteImage
import com.barkfluff.BarkCloud.ui.upload.UploadQueueUiState

private enum class AccountMenuDestination {
    SETTINGS,
    UPLOADS,
    CLEANUP,
}

@Composable
internal fun MainMenu(
    profile: User?,
    viewModel: GalleryViewModel,
    uploadState: UploadQueueUiState,
    onOpenSettings: () -> Unit,
    onOpenUploads: () -> Unit,
    onOpenCleanup: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as BarkCloudApplication
    var accountDialogOpen by remember { mutableStateOf(false) }
    var pendingNavigation by remember { mutableStateOf<AccountMenuDestination?>(null) }
    var storageInfo by remember { mutableStateOf<FileTransferService.StorageInfo?>(null) }
    var storageLoading by remember { mutableStateOf(false) }
    LaunchedEffect(accountDialogOpen) {
        if (accountDialogOpen) {
            viewModel.refreshAutoUploadPolicy()
            storageLoading = true
            storageInfo = null
            runCatching { app.fileTransfer.storageInfo() }.onSuccess {
                storageInfo = it
            }
            storageLoading = false
        }
    }
    LaunchedEffect(accountDialogOpen, pendingNavigation) {
        if (!accountDialogOpen && pendingNavigation != null) {
            val destination = pendingNavigation
            pendingNavigation = null
            when (destination) {
                AccountMenuDestination.SETTINGS -> onOpenSettings()
                AccountMenuDestination.UPLOADS -> onOpenUploads()
                AccountMenuDestination.CLEANUP -> onOpenCleanup()
                null -> Unit
            }
        }
    }
    val profileName = profile?.let { listOf(it.firstName, it.lastName).filter(String::isNotBlank).joinToString(" ") }
        ?.takeIf { it.isNotBlank() }
        ?: profile?.username
    val avatarUrl = profile?.let { it.profilePicture.ifEmpty { it.profilePicturePreview }.ifEmpty { null } }

    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable { accountDialogOpen = true },
        contentAlignment = Alignment.Center,
    ) {
        if (uploadState.isActive) {
            CircularProgressIndicator(
                progress = { uploadState.progress },
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 3.dp,
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
            )
        }
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val label = stringResource(R.string.gallery_account_menu)
            if (avatarUrl != null) {
                RemoteImage(url = avatarUrl, contentDescription = label, normalize = true, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Outlined.Person, contentDescription = label)
            }
        }
    }
    if (accountDialogOpen) {
        val state by viewModel.state.collectAsStateWithLifecycle()
        GalleryAccountDialog(
            displayName = profileName,
            username = profile?.username,
            avatarUrl = avatarUrl,
            storageInfo = storageInfo,
            storageLoading = storageLoading,
            uploadState = uploadState,
            reclaimableBytes = state.reclaimableBytes,
            onOpenUploads = { accountDialogOpen = false; pendingNavigation = AccountMenuDestination.UPLOADS },
            onFreeDeviceSpace = { accountDialogOpen = false; pendingNavigation = AccountMenuDestination.CLEANUP },
            onOpenSettings = { accountDialogOpen = false; pendingNavigation = AccountMenuDestination.SETTINGS },
            onDismiss = { accountDialogOpen = false },
        )
    }
}
