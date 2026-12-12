package com.barkfluff.BarkCloud.ui.main

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState

@Composable
internal fun MainNavigation(navController: NavController, rail: Boolean, onGalleryReselect: () -> Unit) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val items: @Composable (RowScope?) -> Unit = { row ->
        MainDestination.entries.forEach { destination ->
            // Вкладка активна, если её граф присутствует в иерархии текущего назначения
            // (включая вложенные экраны вроде files/local).
            val selected = currentDestination?.hierarchy?.any { it.route == destination.route } == true
            val onClick: () -> Unit = {
                if (selected && destination == MainDestination.Gallery) {
                    onGalleryReselect()
                } else if (!selected) {
                    navController.navigate(destination.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
            val icon: @Composable () -> Unit = {
                Icon(if (selected) destination.iconFilled else destination.iconOutlined, contentDescription = null)
            }
            val label: @Composable () -> Unit = { Text(stringResource(destination.labelRes)) }
            if (row == null) {
                NavigationRailItem(selected, onClick, icon, label = label)
            } else {
                with(row) { NavigationBarItem(selected, onClick, icon, label = label) }
            }
        }
    }
    if (rail) NavigationRail { items(null) } else NavigationBar { items(this) }
}
