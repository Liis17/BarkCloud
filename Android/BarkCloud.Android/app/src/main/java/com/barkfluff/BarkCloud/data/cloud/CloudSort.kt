package com.barkfluff.BarkCloud.data.cloud

import android.content.Context
import barkcloud.files.FilesApiOuterClass.DirectoryView
import barkcloud.files.FilesApiOuterClass.DirectoryViewMode
import barkcloud.files.FilesApiOuterClass.FileSort

/** Поле сортировки облачных списков; считает порядок сервер. */
enum class CloudSortField(val proto: FileSort) {
    NAME(FileSort.FILE_SORT_NAME),
    UPLOADED(FileSort.FILE_SORT_UPLOADED_AT),
    TAKEN(FileSort.FILE_SORT_TAKEN_AT),
    TYPE(FileSort.FILE_SORT_TYPE);

    /** Даты — от новых к старым, имя и тип — от А до Я. */
    val defaultDescending: Boolean get() = this == UPLOADED || this == TAKEN
}

data class CloudSort(val field: CloudSortField, val descending: Boolean = field.defaultDescending) {
    companion object {
        /** Порядок папки, пока её сортировка не настроена. */
        val FOLDER_DEFAULT = CloudSort(CloudSortField.NAME)

        /** Порядок галереи, который сервер применяет сам. */
        val GALLERY_DEFAULT = CloudSort(CloudSortField.UPLOADED)
    }
}

/** Сохранённые на сервере вид и сортировка папки; `null` в поле — не настроено. */
data class FolderView(val grid: Boolean? = null, val sort: CloudSort? = null) {
    fun toProto(): DirectoryView = DirectoryView.newBuilder()
        .setMode(
            when (grid) {
                true -> DirectoryViewMode.DIRECTORY_VIEW_GRID
                false -> DirectoryViewMode.DIRECTORY_VIEW_LIST
                null -> DirectoryViewMode.DIRECTORY_VIEW_DEFAULT
            },
        )
        .setSort(sort?.field?.proto ?: FileSort.FILE_SORT_DEFAULT)
        .setSortDescending(sort?.descending == true)
        .build()

    companion object {
        fun from(view: DirectoryView) = FolderView(
            grid = when (view.mode) {
                DirectoryViewMode.DIRECTORY_VIEW_GRID -> true
                DirectoryViewMode.DIRECTORY_VIEW_LIST -> false
                else -> null
            },
            sort = CloudSortField.entries.firstOrNull { it.proto == view.sort }?.let { CloudSort(it, view.sortDescending) },
        )
    }
}

/** Сортировка ленты «Фото» на этом устройстве. */
object GallerySortStore {
    private const val PREFS = "gallery"
    private const val KEY_FIELD = "sort_field"
    private const val KEY_DESCENDING = "sort_descending"

    fun load(context: Context): CloudSort {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val field = if (prefs.getString(KEY_FIELD, null) == CloudSortField.TAKEN.name) CloudSortField.TAKEN else CloudSortField.UPLOADED
        return CloudSort(field, prefs.getBoolean(KEY_DESCENDING, true))
    }

    fun save(context: Context, sort: CloudSort) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_FIELD, sort.field.name)
            .putBoolean(KEY_DESCENDING, sort.descending)
            .apply()
}
