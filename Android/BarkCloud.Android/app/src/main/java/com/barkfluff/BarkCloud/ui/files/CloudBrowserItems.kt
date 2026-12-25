package com.barkfluff.BarkCloud.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.ImageRequest
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.files.data.MimeIcon
import com.barkfluff.BarkCloud.ui.components.FolderTile
import com.barkfluff.BarkCloud.ui.components.MediaThumb
import com.barkfluff.BarkCloud.ui.components.fileTypeIconKey
import com.barkfluff.BarkCloud.ui.components.folderTileContentColor
import com.barkfluff.BarkCloud.ui.components.rememberFolderIcon
import com.barkfluff.BarkCloud.ui.offline.SavedOnDeviceIcon
import com.barkfluff.BarkCloud.ui.offline.SavedOnDeviceMark

/** Пункт контекстного меню элемента облака. */
internal data class CloudMenuAction(
    val icon: ImageVector,
    val label: String,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Кнопка «три точки» с меню в стиле Material 3: заголовок с полным именем и группы действий,
 * разделённые линиями; разрушающие действия выделены цветом ошибки.
 */
@Composable
internal fun CloudItemMenuButton(
    title: String,
    groups: List<List<CloudMenuAction>>,
    tint: Color,
    modifier: Modifier = Modifier,
    scrim: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }, modifier = Modifier.size(40.dp)) {
            Box(
                Modifier
                    .size(28.dp)
                    .then(if (scrim) Modifier.background(Color.Black.copy(alpha = 0.4f), CircleShape) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = stringResource(R.string.files_action_more),
                    tint = tint,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp,
            modifier = Modifier.widthIn(min = 220.dp, max = 300.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
            groups.filter { it.isNotEmpty() }.forEach { group ->
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                group.forEach { action ->
                    val color = if (action.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    DropdownMenuItem(
                        text = { Text(action.label, style = MaterialTheme.typography.labelLarge) },
                        leadingIcon = { Icon(action.icon, contentDescription = null) },
                        onClick = { open = false; action.onClick() },
                        colors = MenuDefaults.itemColors(
                            textColor = color,
                            leadingIconColor = if (action.destructive) color else MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        }
    }
}

/** Отметка выбора в углу плитки или в конце строки. */
@Composable
private fun SelectionMark(selected: Boolean, onPreview: Boolean, modifier: Modifier = Modifier) {
    Icon(
        if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
        contentDescription = null,
        tint = when {
            selected -> MaterialTheme.colorScheme.primary
            onPreview -> Color.White
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = modifier.padding(10.dp).size(24.dp),
    )
}

/**
 * Плитка сетки. Жесты (открыть, выбрать, протянуть) принадлежат контейнеру экрана, здесь только
 * отрисовка и кнопка меню. Имя — внутри плитки снизу; полное имя есть в меню и в свойствах.
 */
@Composable
private fun CloudGridTile(
    name: String,
    selecting: Boolean,
    selected: Boolean,
    hasPreview: Boolean,
    contentColor: Color,
    menuTitle: String,
    menu: List<List<CloudMenuAction>>,
    background: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    typeBadge: (@Composable () -> Unit)? = null,
) {
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(shape)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
    ) {
        background()
        if (!hasPreview) {
            Text(
                text = name,
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        typeBadge?.let { badge -> Box(Modifier.align(Alignment.TopStart).padding(8.dp)) { badge() } }
        if (selecting) {
            if (selected) Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)))
            SelectionMark(selected, onPreview = hasPreview, modifier = Modifier.align(Alignment.TopEnd))
        } else {
            CloudItemMenuButton(
                title = menuTitle,
                groups = menu,
                tint = contentColor,
                scrim = hasPreview,
                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp),
            )
        }
    }
}

@Composable
internal fun CloudFolderGridTile(
    name: String,
    iconKey: String,
    iconColor: String,
    selecting: Boolean,
    selected: Boolean,
    menu: List<List<CloudMenuAction>>,
    modifier: Modifier = Modifier,
    savedOnDevice: Boolean = false,
) {
    CloudGridTile(
        name = name,
        typeBadge = if (savedOnDevice) ({ SavedOnDeviceIcon() }) else null,
        modifier = modifier,
        selecting = selecting,
        selected = selected,
        hasPreview = false,
        contentColor = folderTileContentColor(iconColor),
        menuTitle = name,
        menu = menu,
        background = {
            FolderTile(iconKey, iconColor, Modifier.fillMaxSize(), size = androidx.compose.ui.unit.Dp.Unspecified, glyphSize = 44.dp, glyphOffset = (-10).dp)
        },
    )
}

/**
 * Плитка файла. С превью — картинка на всю плитку, имя на размытой полосе снизу и значок типа
 * в левом верхнем углу (иначе фото и видео не отличить). Без превью — крупный значок типа по центру,
 * как у папок.
 */
@Composable
internal fun CloudFileGridTile(
    file: CloudFileEntry,
    selecting: Boolean,
    selected: Boolean,
    menu: List<List<CloudMenuAction>>,
    modifier: Modifier = Modifier,
) {
    val typeKey = fileTypeIconKey(file.name, file.asset.kind)
    val fallbackIcon = MimeIcon.iconFor(MimeIcon.mimeFor(file.name), file.name)
    val hasPreview = file.asset.previews.isNotEmpty()
    if (!hasPreview) {
        CloudGridTile(
            name = file.name,
            modifier = modifier,
            selecting = selecting,
            selected = selected,
            hasPreview = false,
            contentColor = folderTileContentColor(null),
            typeBadge = fileBadges(file),
            menuTitle = file.name,
            menu = menu,
            background = {
                FolderTile(typeKey, null, Modifier.fillMaxSize(), size = androidx.compose.ui.unit.Dp.Unspecified, glyphSize = 44.dp, fallback = fallbackIcon, glyphOffset = (-10).dp)
            },
        )
        return
    }
    val model = file.asset.previewModel(256)

    CloudGridTile(
        name = file.name,
        modifier = modifier,
        selecting = selecting,
        selected = selected,
        hasPreview = true,
        contentColor = Color.White,
        menuTitle = file.name,
        menu = menu,
        background = {
            CloudGridPreview(model, file.name)
        },
        typeBadge = fileBadges(file),

    )
}

/**
 * Полоса с именем поверх превью: под текстом та же картинка, размытая и затемнённая, чтобы имя
 * читалось на любом фоне. На Android 11 размытие недоступно, остаётся затемнение.
 */
internal fun gridDuration(seconds: Double?): String? {
    if (seconds == null || !seconds.isFinite() || seconds <= 0) return null
    val total = seconds.toLong()
    return if (total >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, total/3600, total/60%60, total%60)
        else "%d:%02d".format(java.util.Locale.ROOT, total/60, total%60)
}

private fun fileBadges(file: CloudFileEntry): @Composable () -> Unit {
    val label = gridDuration(file.videoDurationSeconds.takeIf { file.asset.isVideo })
    return {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SavedOnDeviceMark(file.fileId)
            label?.let { DurationBadge(it) }
        }
    }
}

@Composable
private fun DurationBadge(label: String) {
    Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.background(Color.Black.copy(alpha = .68f), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp))
}

@Composable
private fun BoxScope.CloudGridPreview(model: Any?, name: String) {
    val resolver = rememberConstraintsSizeResolver()
    val context = LocalContext.current
    val request = androidx.compose.runtime.remember(context, model, resolver) {
        ImageRequest.Builder(context).data(model).size(resolver).build()
    }
    val painter = rememberAsyncImagePainter(request, contentScale = ContentScale.Crop)
    Image(painter, contentDescription = name, contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().then(resolver))
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(52.dp).clipToBounds()) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            Box(Modifier.matchParentSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val mask = Brush.verticalGradient(listOf(Color.Transparent, Color.Black))
                    onDrawWithContent { drawContent(); drawRect(mask, blendMode = BlendMode.DstIn) }
                }) {
                Image(painter, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().layout { measurable, constraints ->
                        val width = constraints.maxWidth
                        val image = measurable.measure(Constraints.fixed(width, width))
                        layout(width, constraints.maxHeight) { image.place(0, constraints.maxHeight - width) }
                    }.blur(12.dp, BlurredEdgeTreatment.Rectangle))
            }
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .76f)))))
        Text(name, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 8.dp))
    }
}

@Composable
internal fun CloudListRow(
    name: String,
    selecting: Boolean,
    selected: Boolean,
    menu: List<List<CloudMenuAction>>,
    leading: @Composable () -> Unit,
    showFullName: Boolean = false,
    modifier: Modifier = Modifier,
    mark: @Composable () -> Unit = {},
) {
    ListItem(
        modifier = modifier,
        headlineContent = { if (showFullName) Text(name) else Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = leading,
        trailingContent = {
            if (selecting) {
                SelectionMark(selected, onPreview = false, modifier = Modifier.padding(0.dp))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    mark()
                    CloudItemMenuButton(title = name, groups = menu, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
        ),
    )
}

@Composable
internal fun CloudFileListLeading(file: CloudFileEntry) {
    if (file.asset.previews.isNotEmpty()) {
        MediaThumb(
            model = file.asset.previewModel(128),
            isVideo = file.asset.isVideo,
            contentDescription = file.name,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
        )
    } else {
        Icon(MimeIcon.iconFor(MimeIcon.mimeFor(file.name), file.name), contentDescription = null)
    }
}

/**
 * Действия элемента для TalkBack и Switch Access: касания обрабатывает контейнер (`dragSelection`),
 * поэтому открытие и начало выбора объявляются в семантике явно.
 */
internal fun Modifier.cloudItemSemantics(onClick: () -> Unit, onLongClick: () -> Unit): Modifier = semantics {
    onClick { onClick(); true }
    onLongClick { onLongClick(); true }
}
