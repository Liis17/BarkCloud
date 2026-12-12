package com.barkfluff.BarkCloud.ui.media

import androidx.compose.foundation.layout.fillMaxSize
import com.barkfluff.BarkCloud.ui.components.rememberNoticeHostState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import com.barkfluff.BarkCloud.ui.components.RootTopBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.ui.albums.AlbumsGridScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaTabScreen(
    menu: @Composable () -> Unit,
    onOpenAlbum: (id: String, name: String) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenDevice: () -> Unit,
) {
    val snackbarHostState = rememberNoticeHostState()
    val scope = rememberCoroutineScope()
    val onSnackbar: (String) -> Unit = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().padding(padding)) {
            AlbumsGridScreen(
                onOpenAlbum = onOpenAlbum,
                onSnackbar = onSnackbar,
                shortcuts = {
                    val colors = MaterialTheme.colorScheme
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CollectionShortcut(stringResource(R.string.tab_favorites), Icons.Outlined.FavoriteBorder, onOpenFavorites, colors.primary, colors.onPrimary, Modifier.weight(1f))
                            CollectionShortcut(stringResource(R.string.tab_trash), Icons.Outlined.DeleteOutline, onOpenTrash, colors.errorContainer, colors.onErrorContainer, Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CollectionShortcut(stringResource(R.string.collections_people), Icons.Outlined.PeopleOutline, null, colors.surfaceContainerLowest, colors.onSurfaceVariant, Modifier.weight(1f))
                            CollectionShortcut(stringResource(R.string.collections_device), Icons.Outlined.PhoneAndroid, onOpenDevice, colors.tertiaryContainer, colors.onTertiaryContainer, Modifier.weight(1f))
                        }
                    }
                },
                header = {
                    RootTopBar(stringResource(R.string.tab_albums), menu)
                },
            )
        }
    }
}

@Composable
private fun CollectionShortcut(
    label: String,
    icon: ImageVector,
    onClick: (() -> Unit)?,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick ?: {},
        enabled = onClick != null,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container,
            disabledContentColor = content.copy(alpha = 0.7f),
        ),
        shape = MaterialTheme.shapes.large,
        modifier = modifier.heightIn(min = 64.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}
