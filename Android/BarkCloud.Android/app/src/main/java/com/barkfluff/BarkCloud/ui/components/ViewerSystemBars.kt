package com.barkfluff.BarkCloud.ui.components

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Скрывает строку состояния, пока открыт полноэкранный просмотрщик (вызывается внутри его Dialog).
 * Свайп от края временно показывает её системным жестом.
 */
@Composable
internal fun HideStatusBarInDialog() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
        onDispose { controller.show(WindowInsetsCompat.Type.statusBars()) }
    }
}

/** Отступ под строку состояния даже когда она скрыта: элементы не заходят под вырез камеры. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.viewerStatusBarPadding(): Modifier =
    windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
