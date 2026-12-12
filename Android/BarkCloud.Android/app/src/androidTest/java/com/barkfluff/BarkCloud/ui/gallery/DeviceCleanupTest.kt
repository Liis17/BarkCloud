package com.barkfluff.BarkCloud.ui.gallery

import android.net.Uri
import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getBoundsInRoot
import org.junit.Assert.assertTrue
import androidx.test.platform.app.InstrumentationRegistry
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.files.ui.formatSize
import com.barkfluff.BarkCloud.data.gallery.DeviceMedia
import com.barkfluff.BarkCloud.data.gallery.MediaCloudStatus
import com.barkfluff.BarkCloud.ui.theme.BarkCloudTheme
import com.barkfluff.BarkCloud.ui.main.MainScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DeviceCleanupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun allCloudCopiesCanBeScrolledAboveTheCleanupPanel() {
        val items = (1L..100L).map { media(it, 100) }
        val state = GalleryUiState(
            items = items,
            cloudStates = items.associate { it.mediaKey to MediaCloudStatus.IN_CLOUD },
        )
        compose.setContent {
            BarkCloudTheme { DeviceCleanupContent(state, CleanupPhase.Idle, onClean = {}, onClose = {}) }
        }
        val grid = compose.onNodeWithTag("cleanup-grid")
        grid.performScrollToKey(items.last().mediaKey)
        val last = compose.onNodeWithContentDescription("100.jpg").assertIsDisplayed()
        assertTrue(last.getBoundsInRoot().bottom <= compose.onNodeWithTag("cleanup-panel").getBoundsInRoot().top)
        grid.performScrollToKey(items.first().mediaKey)
        compose.onNodeWithContentDescription("1.jpg").assertIsDisplayed()
    }

    @Test fun waveAnimationFinishesWithoutDeletingFiles() {
        var finished = false
        val drawn = mutableSetOf<Int>()
        val previews = object : AbstractList<ImageBitmap>() {
            private val tile = ImageBitmap(32, 32)
            override val size = 100
            override fun get(index: Int): ImageBitmap {
                drawn.add(index)
                return tile
            }
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            BarkCloudTheme {
                val elapsed = remember { Animatable(0f) }
                CleanupWaveGrid(previews, elapsed, { finished = true }, Modifier.fillMaxSize())
            }
        }
        compose.waitForIdle()
        repeat(26) {
            compose.mainClock.advanceTimeBy(96)
            compose.waitForIdle()
        }
        compose.runOnIdle {
            assertTrue(!finished)
            assertEquals(previews.indices.toSet(), drawn)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitUntil(5000) { finished }
    }

    @Test fun accountButtonOpensCleanupScreenAndCloseReturnsToPhotos() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        permissions.forEach {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(compose.activity.packageName, it)
        }
        compose.setContent { BarkCloudTheme { MainScreen(onSignOut = {}) } }
        compose.onNodeWithContentDescription("Меню аккаунта").performClick()
        compose.onNodeWithText("Освободить место").performScrollTo().performClick()
        compose.onNodeWithText("Освобождаем место").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithContentDescription("Меню аккаунта").assertIsDisplayed()
    }

    @Test fun countsOnlyCloudCopiesAndWaitsForExplicitCleanupClick() {
        val uploaded = media(1, 256L * 1024 * 1024)
        val local = media(2, 1024L * 1024 * 1024)
        val state = GalleryUiState(
            items = listOf(uploaded, local),
            cloudStates = mapOf(uploaded.mediaKey to MediaCloudStatus.IN_CLOUD, local.mediaKey to MediaCloudStatus.NOT_IN_CLOUD),
        )
        assertEquals(uploaded.sizeBytes, state.reclaimableBytes)
        var cleanupCalls = 0
        compose.setContent {
            BarkCloudTheme { DeviceCleanupContent(state, CleanupPhase.Idle, onClean = { cleanupCalls++ }, onClose = {}) }
        }
        compose.runOnIdle { assertEquals(0, cleanupCalls) }
        compose.onNodeWithText("Освободить место").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, cleanupCalls) }
    }

    @Test fun noCopiesDisablesDestructiveAction() {
        compose.setContent {
            BarkCloudTheme { DeviceCleanupContent(GalleryUiState(), CleanupPhase.Idle, onClean = {}, onClose = {}) }
        }
        compose.onNodeWithText("Освободить место").assertIsNotEnabled()
    }

    @Test fun checkingCopiesDisablesRepeatedCleanup() {
        val item = media(1, 256L * 1024 * 1024)
        val state = GalleryUiState(items = listOf(item), cloudStates = mapOf(item.mediaKey to MediaCloudStatus.IN_CLOUD))
        compose.setContent {
            BarkCloudTheme { DeviceCleanupContent(state, CleanupPhase.Checking, onClean = {}, onClose = {}) }
        }
        compose.onNodeWithText("Освобождаем…").assertIsNotEnabled()
    }

    @Test fun doneShowsFreedSpaceAndCloseLeavesScreen() {
        var closeCalls = 0
        compose.setContent {
            BarkCloudTheme {
                DeviceCleanupContent(
                    GalleryUiState(), CleanupPhase.Done, onClean = {}, onClose = { closeCalls++ },
                    freedBytes = 256L * 1024 * 1024,
                )
            }
        }
        compose.onNodeWithText("Готово!").assertIsDisplayed()
        val size = formatSize(compose.activity, 256L * 1024 * 1024)
        compose.onNodeWithText(compose.activity.getString(R.string.gallery_cleanup_done_title, size)).assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        compose.runOnIdle { assertEquals(1, closeCalls) }
    }

    private fun media(id: Long, size: Long) = DeviceMedia(id, Uri.EMPTY, false, "$id.jpg", 0, 0, size)
}
