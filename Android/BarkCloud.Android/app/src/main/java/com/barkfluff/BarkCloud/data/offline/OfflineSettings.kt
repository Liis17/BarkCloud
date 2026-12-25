package com.barkfluff.BarkCloud.data.offline

import android.content.Context
import com.barkfluff.BarkCloud.data.gallery.AutoUploadNetworkPolicy

class OfflineSettings(context: Context) {
    private val prefs = context.getSharedPreferences("barkcloud_offline", Context.MODE_PRIVATE)

    /** Сеть для фонового обновления; ручное скачивание идёт по любой. */
    var policy: AutoUploadNetworkPolicy
        get() = prefs.getString(KEY_POLICY, null)
            ?.let { saved -> AutoUploadNetworkPolicy.entries.firstOrNull { it.name == saved } }
            ?: AutoUploadNetworkPolicy.WIFI_ONLY
        set(value) = prefs.edit().putString(KEY_POLICY, value.name).apply()

    /**
     * Система исчерпала суточный лимит foreground-службы `dataSync`. До открытия приложения новый запуск
     * службы запрещён, поэтому работа продолжается обычными фоновыми проходами.
     */
    var foregroundLimitReached: Boolean
        get() = prefs.getBoolean(KEY_FOREGROUND_LIMIT, false)
        set(value) = prefs.edit().putBoolean(KEY_FOREGROUND_LIMIT, value).apply()

    private companion object {
        const val KEY_POLICY = "network_policy"
        const val KEY_FOREGROUND_LIMIT = "foreground_limit_reached"
    }
}
