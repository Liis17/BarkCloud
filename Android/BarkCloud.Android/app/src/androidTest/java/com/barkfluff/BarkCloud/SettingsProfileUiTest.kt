package com.barkfluff.BarkCloud

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.barkfluff.BarkCloud.ui.components.NoticeHost
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.barkfluff.BarkCloud.ui.main.MainScreen
import com.barkfluff.BarkCloud.ui.theme.BarkCloudTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsProfileUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun accountIsAvailableOnAllRootsAndOpensSettings() {
        compose.setContent {
            BarkCloudTheme {
                NoticeHost { MainScreen(onSignOut = {}) }
            }
        }
        val account = compose.onNodeWithContentDescription("Меню аккаунта")
        account.assertIsDisplayed()
        listOf("Подборки", "Файлы", "Поиск").forEach { title ->
            compose.onNode(hasText(title) and hasClickAction()).performClick()
            account.assertIsDisplayed()
            if (title == "Подборки") {
                compose.onNodeWithText("Люди").assertIsDisplayed().assertIsNotEnabled()
                compose.onNodeWithText("Устройство").assertIsDisplayed()
            }
        }
        account.performClick()
        compose.onNodeWithText("Настройки").performScrollTo().performClick()
        compose.onNodeWithText("Загрузки").performScrollTo().performClick()
        listOf("Только Wi‑Fi", "Wi‑Fi и мобильная сеть", "Отключено").forEach {
            compose.onNodeWithText(it).assert(isSelectable()).assertHasClickAction()
        }
    }

    @Test fun widgetTrashRouteOpensTrashAndNavigatesBack() {
        compose.setContent {
            BarkCloudTheme {
                NoticeHost {
                    MainScreen(deepLink = DeepLinkEvent(Uri.parse("barkcloud://trash"), sequence = 1), onSignOut = {})
                }
            }
        }
        compose.onNodeWithText(compose.activity.getString(R.string.tab_trash)).assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.files_back)).performClick()
        compose.onNodeWithContentDescription("Меню аккаунта").assertIsDisplayed()
    }

    @Test fun settingsGroupsAreReachableAndAvatarBelongsToProfile() {
        compose.setContent {
            BarkCloudTheme {
                NoticeHost {
                    MainScreen(deepLink = DeepLinkEvent(Uri.parse("barkcloud://settings"), sequence = 1), onSignOut = {})
                }
            }
        }
        compose.onNodeWithText("Настройки").assertIsDisplayed()
        compose.onNodeWithText("Аккаунт").assertIsDisplayed()
        compose.onNodeWithText("Безопасность").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Обновления Android").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Редактировать профиль").assertDoesNotExist()
        compose.onNodeWithContentDescription("Сменить фото").assertDoesNotExist()
        compose.onNodeWithText("Выйти").assertDoesNotExist()
        compose.onNodeWithText("Удалить аккаунт").assertDoesNotExist()
        compose.onNodeWithText("Профиль").performScrollTo().performClick()
        compose.onNodeWithText("Имя").assertIsDisplayed()
        compose.onNodeWithContentDescription("Сменить фото").assertExists()
        compose.onNodeWithText("Удалить аккаунт").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Выйти").assertIsDisplayed()
    }

}
