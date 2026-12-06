package com.barkfluff.BarkCloud.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

/**
 * Очередь уведомлений окна. Экраны показывают сообщения через [SnackbarHostState.showSnackbar],
 * а рисует их [NoticeHost] капсулой сверху окна, чтобы не закрывать нижние кнопки и панели.
 */
val LocalNoticeHostState = staticCompositionLocalOf<SnackbarHostState> {
    error("NoticeHost is missing: wrap the window content in NoticeHost")
}

/** Общая очередь уведомлений текущего окна. */
@Composable
fun rememberNoticeHostState(): SnackbarHostState = LocalNoticeHostState.current

/**
 * Корень окна с уведомлениями: даёт [content] свою очередь и рисует капсулы поверх него.
 * Отдельные окна (полноэкранные диалоги) оборачиваются отдельно, иначе капсула окажется под ними.
 */
@Composable
fun NoticeHost(content: @Composable () -> Unit) {
    val state = remember { SnackbarHostState() }
    CompositionLocalProvider(LocalNoticeHostState provides state) {
        Box(Modifier.fillMaxSize()) {
            content()
            // Выше любого содержимого окна, включая слои с zIndex.
            TopNoticeHost(state, Modifier.align(Alignment.TopCenter).zIndex(100f))
        }
    }
}

@Composable
private fun TopNoticeHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val current = state.currentSnackbarData
    var shown by remember { mutableStateOf<SnackbarData?>(null) }
    val visibility = remember { MutableTransitionState(false) }
    LaunchedEffect(current) {
        if (current == null) {
            visibility.targetState = false
            return@LaunchedEffect
        }
        shown = current
        visibility.targetState = true
        val millis = current.visuals.duration.toMillis(hasAction = current.visuals.actionLabel != null) ?: return@LaunchedEffect
        delay(millis)
        current.dismiss()
    }
    AnimatedVisibility(
        visibleState = visibility,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
    ) {
        shown?.let { NoticeCapsule(it) }
    }
}

@Composable
private fun NoticeCapsule(data: SnackbarData) {
    val swipeThresholdPx = with(LocalDensity.current) { 24.dp.toPx() }
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
        onClick = { data.dismiss() },
        modifier = Modifier
            .widthIn(max = 560.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .pointerInput(data) {
                // Смахивание вверх закрывает уведомление.
                var dragged = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragged = 0f },
                    onVerticalDrag = { change, amount -> change.consume(); dragged += amount },
                    onDragEnd = { if (dragged < -swipeThresholdPx) data.dismiss() },
                )
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                start = 20.dp,
                end = if (data.visuals.actionLabel != null || data.visuals.withDismissAction) 6.dp else 20.dp,
                top = 10.dp,
                bottom = 10.dp,
            ),
        ) {
            Text(
                text = data.visuals.message,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            data.visuals.actionLabel?.let { label ->
                TextButton(onClick = { data.performAction() }) { Text(label) }
            }
            if (data.visuals.withDismissAction) {
                IconButton(onClick = { data.dismiss() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Время показа как у стандартного снекбара; с кнопкой действия короткое уведомление показывается дольше. */
private fun SnackbarDuration.toMillis(hasAction: Boolean): Long? = when (this) {
    SnackbarDuration.Short -> if (hasAction) 10_000L else 4_000L
    SnackbarDuration.Long -> 10_000L
    SnackbarDuration.Indefinite -> null
}
