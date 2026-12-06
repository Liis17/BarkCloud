package com.barkfluff.BarkCloud

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch
import com.barkfluff.BarkCloud.data.NotificationPermissionRequests
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.barkfluff.BarkCloud.ui.navigation.RootNavGraph
import com.barkfluff.BarkCloud.ui.components.NoticeHost
import com.barkfluff.BarkCloud.ui.theme.BarkCloudTheme

data class DeepLinkEvent(val uri: Uri, val sequence: Int)

internal fun initialDeepLinkEvent(uri: Uri?, restored: Boolean, sequence: Int = 0): DeepLinkEvent? =
    if (restored || uri == null) null else DeepLinkEvent(uri, sequence)

internal fun nextDeepLinkEvent(uri: Uri?, sequence: Int): DeepLinkEvent? =
    uri?.let { DeepLinkEvent(it, sequence + 1) }

class MainActivity : ComponentActivity() {
    private var deepLink by mutableStateOf<DeepLinkEvent?>(null)
    private var deepLinkSequence = 0
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                (application as BarkCloudApplication).androidUpdateRepository.reconcile()
                NotificationPermissionRequests.events.collect { requestNotificationPermissionIfNeeded() }
            }
        }
        deepLink = initialDeepLinkEvent(intent?.data, restored = savedInstanceState != null, sequence = deepLinkSequence)
        setContent {
            BarkCloudTheme {
                NoticeHost { RootNavGraph(deepLink = deepLink) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        nextDeepLinkEvent(intent.data, deepLinkSequence)?.let { event ->
            deepLinkSequence = event.sequence
            deepLink = event
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
