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

/** Mirrors the viewer chrome without changing navigation bars or leaving the dialog window altered. */
@Composable
internal fun ViewerStatusBarInDialog(visible: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    val controller = androidx.compose.runtime.remember(window, view) { WindowCompat.getInsetsController(window, view) }
    val type = WindowInsetsCompat.Type.statusBars()
    DisposableEffect(window, view) {
        val before = androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(type)
        val oldBehavior = controller.systemBarsBehavior
        val oldLight = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = false
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.systemBarsBehavior = oldBehavior
            controller.isAppearanceLightStatusBars = oldLight
            if (before == true) controller.show(type) else if (before == false) controller.hide(type)
        }
    }
    androidx.compose.runtime.LaunchedEffect(controller, visible) {
        if (visible) controller.show(type) else controller.hide(type)
    }
}

/** Отступ под строку состояния даже когда она скрыта: элементы не заходят под вырез камеры. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.viewerStatusBarPadding(): Modifier =
    windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
