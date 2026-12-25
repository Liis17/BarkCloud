package com.barkfluff.BarkCloud.ui.main

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.DeepLinkEvent
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.isOffline
import com.barkfluff.BarkCloud.data.update.AndroidReleaseMetadata
import com.barkfluff.BarkCloud.files.ui.FilesRootScreen
import com.barkfluff.BarkCloud.files.ui.LocalBrowserScreen
import com.barkfluff.BarkCloud.ui.albums.AlbumDetailScreen
import com.barkfluff.BarkCloud.ui.components.OfflineBadge
import com.barkfluff.BarkCloud.ui.favorites.FavoritesScreen
import com.barkfluff.BarkCloud.ui.files.CloudBrowserScreen
import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.ui.gallery.GalleryScreen
import com.barkfluff.BarkCloud.ui.gallery.GalleryViewModel
import com.barkfluff.BarkCloud.ui.gallery.DeviceCleanupScreen
import com.barkfluff.BarkCloud.ui.media.MediaTabScreen
import com.barkfluff.BarkCloud.ui.navigation.FadeThroughEnter
import com.barkfluff.BarkCloud.ui.navigation.FadeThroughExit
import com.barkfluff.BarkCloud.ui.navigation.drillIn
import com.barkfluff.BarkCloud.ui.offline.OfflineContentScreen
import com.barkfluff.BarkCloud.ui.offline.OfflineScreen
import com.barkfluff.BarkCloud.ui.settings.AppLockSettingsScreen
import com.barkfluff.BarkCloud.ui.settings.DevicesScreen
import com.barkfluff.BarkCloud.ui.shared.SharedFolderBrowserScreen
import com.barkfluff.BarkCloud.ui.shared.SharedHubScreen
import com.barkfluff.BarkCloud.ui.trash.TrashScreen
import com.barkfluff.BarkCloud.ui.settings.CacheSettingsScreen
import com.barkfluff.BarkCloud.ui.settings.EditProfileScreen
import com.barkfluff.BarkCloud.ui.settings.PrivacySettingsScreen
import com.barkfluff.BarkCloud.ui.settings.SettingsScreen
import com.barkfluff.BarkCloud.ui.settings.UploadSettingsScreen
import com.barkfluff.BarkCloud.ui.settings.AndroidUpdatesScreen
import com.barkfluff.BarkCloud.ui.smartfolders.SmartFolderDetailScreen
import com.barkfluff.BarkCloud.ui.upload.UploadQueueScreen
import com.barkfluff.BarkCloud.ui.upload.UploadQueueViewModel
import com.barkfluff.BarkCloud.ui.theme.BarkMotion
import com.barkfluff.BarkCloud.ui.vault.VaultScreen
import kotlinx.coroutines.flow.first

/** Основная навигация с отдельным стеком каждой вкладки. */
@Composable
fun MainScreen(
    deepLink: DeepLinkEvent? = null,
    onSignOut: () -> Unit,
    startupUpdatePrompt: AndroidReleaseMetadata? = null,
    onStartupUpdatePromptShown: (AndroidReleaseMetadata) -> Unit = {},
    onDismissStartupUpdatePrompt: () -> Unit = {},
) {
    val navController = rememberNavController()
    val app = LocalContext.current.applicationContext as BarkCloudApplication
    val connection by app.serverConnection.state.collectAsStateWithLifecycle()
    val rootCloudTitle = stringResource(R.string.cloud_storage_title)
    val uploadViewModel: UploadQueueViewModel = viewModel(factory = UploadQueueViewModel.factory())
    val uploadState by uploadViewModel.state.collectAsStateWithLifecycle()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val isRootScreen = currentRoute in setOf("gallery/root", "files/root", "albums/root", "search/root")
    val isGalleryRoot = currentRoute == "gallery/root"
    var galleryScrollRequest by remember { mutableStateOf(0) }
    var gallerySelecting by remember { mutableStateOf(false) }

    LaunchedEffect(deepLink) {
        val target = deepLink?.uri?.host ?: return@LaunchedEffect
        val route = when (target) {
            "search" -> "search/root"
            "gallery" -> "gallery/root"
            "files" -> "files/root"
            "albums", "media" -> "albums/root"
            "trash" -> "trash/root"
            "settings" -> "settings/root"
            "vault" -> "settings/vault"
            else -> return@LaunchedEffect
        }
        // Scaffold installs its NavHost during subcomposition, after this effect can start.
        navController.currentBackStackEntryFlow.first()
        if (navController.popBackStack(route, inclusive = false)) return@LaunchedEffect
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    var recordedPromptTag by remember { mutableStateOf<String?>(null) }
    val configuration = LocalConfiguration.current
    val useRail = isRootScreen && configuration.screenWidthDp >= 600 && configuration.screenHeightDp >= 480
    var profile by remember { mutableStateOf<User?>(null) }
    LaunchedEffect(isRootScreen) {
        if (isRootScreen) runCatching { app.userRepository.getUser() }.onSuccess { profile = it }
    }
    val account: @Composable () -> Unit = {
        val galleryEntry = remember(navController) { navController.getBackStackEntry("gallery/root") }
        MainMenu(
            profile = profile,
            viewModel = viewModel(galleryEntry, factory = GalleryViewModel.factory()),
            uploadState = uploadState,
            onOpenSettings = { navController.navigate("settings") },
            onOpenUploads = { navController.navigate("uploads/root") },
            onOpenCleanup = { navController.navigate("gallery/cleanup") },
        )
    }
    val content: @Composable (PaddingValues) -> Unit = { padding ->
        val shellInsets = when {
            isGalleryRoot -> WindowInsets(0, 0, 0, 0)
            isRootScreen -> WindowInsets.statusBars
            else -> WindowInsets.systemBars
        }
        NavHost(
            navController = navController,
            startDestination = MainDestination.Default.route,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).windowInsetsPadding(shellInsets),
            enterTransition = FadeThroughEnter,
            exitTransition = FadeThroughExit,
            popEnterTransition = FadeThroughEnter,
            popExitTransition = FadeThroughExit,
        ) {
            navigation(startDestination = "gallery/root", route = MainDestination.Gallery.route) {
                composable("gallery/root") {
                    GalleryScreen(
                        scrollRequest = galleryScrollRequest,
                        account = account,
                        statusBarInsetConsumed = connection.isOffline,
                        onSelectingChange = { gallerySelecting = it },
                    )
                }
                drillIn("gallery/cleanup") { entry ->
                    val galleryEntry = remember(entry) { navController.getBackStackEntry("gallery/root") }
                    val galleryViewModel: GalleryViewModel = viewModel(galleryEntry, factory = GalleryViewModel.factory())
                    DeviceCleanupScreen(
                        onNavigateUp = { navController.popBackStack() },
                        viewModel = galleryViewModel,
                    )
                }
            }

            navigation(startDestination = "files/root", route = MainDestination.Files.route) {
                composable("files/root") {
                    FilesRootScreen(
                        menu = account,
                        onOpenLocal = { path ->
                            navController.navigate("files/local?path=${Uri.encode(path)}")
                        },
                        onOpenOffline = { navController.navigate("files/offline") },
                        onOpenCloud = {
                            val title = Uri.encode(rootCloudTitle)
                            navController.navigate("files/cloud?dir=&title=$title")
                        },
                        onOpenShared = { navController.navigate("files/shared") },
                        onOpenSmartFolder = { id, name ->
                            navController.navigate("files/smart/$id?title=${Uri.encode(name)}")
                        },
                    )
                }
                drillIn(
                    route = "files/local?path={path}",
                    arguments = listOf(navArgument("path") { type = NavType.StringType }),
                ) { entry ->
                    LocalBrowserScreen(
                        initialPath = entry.arguments?.getString("path").orEmpty(),
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
                drillIn("files/offline") {
                    OfflineScreen(
                        onOpenContent = { rootId, directoryId, name ->
                            navController.navigate("files/offline/$rootId?dir=${Uri.encode(directoryId)}&title=${Uri.encode(name)}")
                        },
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
                drillIn(
                    route = "files/offline/{rootId}?dir={dir}&title={title}",
                    arguments = listOf(
                        navArgument("rootId") { type = NavType.StringType },
                        navArgument("dir") { type = NavType.StringType; defaultValue = "" },
                        navArgument("title") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { entry ->
                    val rootId = entry.arguments?.getString("rootId").orEmpty()
                    OfflineContentScreen(
                        rootId = rootId,
                        directoryId = entry.arguments?.getString("dir").orEmpty(),
                        title = entry.arguments?.getString("title").orEmpty(),
                        onOpenDirectory = { id, name ->
                            navController.navigate("files/offline/$rootId?dir=${Uri.encode(id)}&title=${Uri.encode(name)}")
                        },
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
                drillIn(
                    route = "files/cloud?dir={dir}&title={title}",
                    arguments = listOf(
                        navArgument("dir") { type = NavType.StringType; defaultValue = "" },
                        navArgument("title") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { entry ->
                    CloudBrowserScreen(
                        directoryId = entry.arguments?.getString("dir").orEmpty(),
                        title = entry.arguments?.getString("title").orEmpty().ifEmpty { rootCloudTitle },
                        onOpenFolder = { id, name ->
                            navController.navigate("files/cloud?dir=$id&title=${Uri.encode(name)}")
                        },
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
                drillIn("files/shared") {
                    SharedHubScreen(
                        onOpenSharedFolder = { id, name ->
                            navController.navigate("files/shared/folder?dir=$id&title=${Uri.encode(name)}")
                        },
                    )
                }
                drillIn(
                    route = "files/shared/folder?dir={dir}&title={title}",
                    arguments = listOf(
                        navArgument("dir") { type = NavType.StringType },
                        navArgument("title") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { entry ->
                    SharedFolderBrowserScreen(
                        directoryId = entry.arguments?.getString("dir").orEmpty(),
                        title = entry.arguments?.getString("title").orEmpty(),
                        onOpenFolder = { id, name ->
                            navController.navigate("files/shared/folder?dir=$id&title=${Uri.encode(name)}")
                        },
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
                drillIn(
                    route = "files/smart/{folderId}?title={title}",
                    arguments = listOf(
                        navArgument("folderId") { type = NavType.StringType },
                        navArgument("title") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { entry ->
                    SmartFolderDetailScreen(
                        folderId = entry.arguments?.getString("folderId").orEmpty(),
                        title = entry.arguments?.getString("title").orEmpty(),
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
            }

            navigation(startDestination = "albums/root", route = MainDestination.Albums.route) {
                composable("albums/root") {
                    MediaTabScreen(
                        menu = account,
                        onOpenTrash = { navController.navigate("trash") },
                        onOpenDevice = { navController.navigate("albums/device") },
                        onOpenAlbum = { id, name ->
                            navController.navigate("albums/detail/$id?name=${Uri.encode(name)}")
                        },
                        onOpenFavorites = { navController.navigate("albums/favorites") },
                    )
                }
                drillIn(
                    route = "albums/detail/{albumId}?name={name}",
                    arguments = listOf(
                        navArgument("albumId") { type = NavType.StringType },
                        navArgument("name") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { entry ->
                    AlbumDetailScreen(
                        albumId = entry.arguments?.getString("albumId").orEmpty(),
                        albumName = entry.arguments?.getString("name").orEmpty(),
                        onNavigateUp = { navController.popBackStack() },
                    )
                }
                drillIn("albums/device") {
                    com.barkfluff.BarkCloud.ui.media.DeviceFoldersScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("albums/favorites") {
                    FavoritesScreen(onNavigateUp = { navController.popBackStack() })
                }
            }

            navigation(startDestination = "search/root", route = MainDestination.Search.route) {
                composable("search/root") {
                    com.barkfluff.BarkCloud.ui.search.SearchScreen(
                        onOpenAlbum = { id, name -> navController.navigate("albums/detail/$id?name=${Uri.encode(name)}") },
                        onOpenFolder = { id, name -> navController.navigate("files/cloud?dir=$id&title=${Uri.encode(name)}") },
                        onOpenSmartFolder = { id, name -> navController.navigate("files/smart/$id?title=${Uri.encode(name)}") },
                        menu = account,
                    )
                }
            }

            navigation(startDestination = "trash/root", route = "trash") {
                drillIn("trash/root") {
                    TrashScreen(onNavigateUp = { navController.popBackStack() })
                }
            }

            navigation(startDestination = "settings/root", route = "settings") {
                composable("settings/root") {
                    SettingsScreen(
                        onNavigateUp = { navController.popBackStack() },
                        onEditProfile = { navController.navigate("settings/editProfile") },
                        onPrivacy = { navController.navigate("settings/privacy") },
                        onDevices = { navController.navigate("settings/devices") },
                        onUploadSettings = { navController.navigate("settings/uploads") },
                        onCache = { navController.navigate("settings/cache") },
                        onAppLock = { navController.navigate("settings/applock") },
                        onVault = { navController.navigate("settings/vault") },
                        onUpdates = { navController.navigate("settings/updates") },
                    )
                }
                drillIn("settings/editProfile") {
                    EditProfileScreen(onNavigateUp = { navController.popBackStack() }, onSignedOut = onSignOut)
                }
                drillIn("settings/privacy") {
                    PrivacySettingsScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("settings/devices") {
                    DevicesScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("settings/cache") {
                    CacheSettingsScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("settings/uploads") {
                    UploadSettingsScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("settings/applock") {
                    AppLockSettingsScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("settings/vault") {
                    VaultScreen(onNavigateUp = { navController.popBackStack() })
                }
                drillIn("settings/updates") {
                    AndroidUpdatesScreen(onNavigateUp = { navController.popBackStack() })
                }
            }

            drillIn("uploads/root") {
                UploadQueueScreen(onNavigateUp = { navController.popBackStack() })
            }
        }
    }
    Row {
        if (useRail) MainNavigation(navController, rail = true) { galleryScrollRequest++ }
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                if (connection.isOffline) {
                    Box(
                        Modifier.fillMaxWidth().statusBarsPadding().padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) { OfflineBadge(connection) }
                }
            },
            bottomBar = {
                if (isRootScreen && !useRail) {
                    // В «Фото» при выделении вкладки уезжают вниз, их место занимает панель действий галереи.
                    AnimatedVisibility(
                        visible = !(isGalleryRoot && gallerySelecting),
                        enter = expandVertically(BarkMotion.spatial(), expandFrom = Alignment.Top),
                        exit = shrinkVertically(BarkMotion.spatial(), shrinkTowards = Alignment.Top),
                    ) {
                        MainNavigation(navController, rail = false) { galleryScrollRequest++ }
                    }
                }
            },
            content = content,
        )
    }

    startupUpdatePrompt?.let { release ->
        SideEffect {
            if (recordedPromptTag != release.tag) {
                recordedPromptTag = release.tag
                onStartupUpdatePromptShown(release)
            }
        }
        AlertDialog(
            onDismissRequest = onDismissStartupUpdatePrompt,
            title = { Text(stringResource(R.string.android_updates_prompt_title, release.versionName)) },
            text = { Text(stringResource(R.string.android_updates_install_warning)) },
            confirmButton = {
                Button(onClick = {
                    onDismissStartupUpdatePrompt()
                    navController.navigate("settings/updates")
                }) { Text(stringResource(R.string.android_updates_open)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissStartupUpdatePrompt) {
                    Text(stringResource(R.string.android_updates_later))
                }
            },
        )
    }
    LaunchedEffect(startupUpdatePrompt?.tag) {
        if (startupUpdatePrompt == null) recordedPromptTag = null
    }
}
