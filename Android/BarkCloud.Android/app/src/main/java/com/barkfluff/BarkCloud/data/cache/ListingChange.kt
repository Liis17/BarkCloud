package com.barkfluff.BarkCloud.data.cache

/** Группы страниц [CloudListingCache]. Папки и альбомы дополнительно различаются по ID. */
internal enum class ListingGroup {
    MEDIA, DIRECTORY, PATHS, TRASH, FAVORITES, ALBUMS, ALBUM, DYNAMIC;

    /** Метка страниц одного объекта группы; метка всей группы — [name]. */
    fun tag(id: String): String = "$name:$id"
}

/**
 * Что изменение в облаке делает с сохранёнными списками: [resets] — метки, страницы которых больше
 * не годятся; [hides] — ID записей и файлов, скрываемых в более старых страницах; [reveals] — ID,
 * которые снова видны.
 */
internal data class ListingChange(
    val resets: Set<String>,
    val hides: Set<String> = emptySet(),
    val reveals: Set<String> = emptySet(),
) {
    companion object {
        fun favorites() = groups(ListingGroup.FAVORITES)

        /** Создание (без [albumId]), правка, удаление альбома и изменение его состава. */
        fun album(albumId: String? = null) =
            ListingChange(setOfNotNull(ListingGroup.ALBUMS.name, albumId?.let(ListingGroup.ALBUM::tag)))

        fun directoryCreated(parentId: String) = ListingChange(setOf(ListingGroup.DIRECTORY.tag(parentId)))

        fun directoryViewChanged(directoryId: String) = ListingChange(setOf(ListingGroup.DIRECTORY.tag(directoryId)))

        /** Переименование и перемещение файла; null среди [directoryIds] — папка неизвестна. */
        fun fileMoved(vararg directoryIds: String?) = ListingChange(
            directories(*directoryIds) +
                setOf(ListingGroup.MEDIA.name, ListingGroup.DYNAMIC.name, ListingGroup.FAVORITES.name),
        )

        fun directoryMoved() = groups(ListingGroup.DIRECTORY, ListingGroup.PATHS, ListingGroup.DYNAMIC)

        /** Без [fileId] файл нельзя скрыть в списках по файлам, поэтому они сбрасываются. */
        fun fileDeleted(entryId: String?, fileId: String?) = ListingChange(
            resets = buildSet {
                add(ListingGroup.TRASH.name)
                add(ListingGroup.ALBUMS.name)
                if (fileId == null) addAll(FILE_GROUPS - ListingGroup.DIRECTORY.name)
            },
            hides = setOfNotNull(entryId, fileId),
        )

        fun directoryDeleted() = groups(*ListingGroup.entries.toTypedArray())

        fun purged() = groups(ListingGroup.TRASH, ListingGroup.ALBUM, ListingGroup.ALBUMS, ListingGroup.FAVORITES)

        fun restored(entryId: String, fileId: String?) = ListingChange(
            resets = ListingGroup.entries.map { it.name }.toSet() - ListingGroup.PATHS.name,
            reveals = setOfNotNull(entryId, fileId),
        )

        /** Архив создаётся сразу в корзине. */
        fun archiveCreated() = groups(ListingGroup.TRASH)

        /** null — папку выбирает сервер. */
        fun fileAttached(directoryId: String?) =
            ListingChange(directories(directoryId) + setOf(ListingGroup.MEDIA.name, ListingGroup.DYNAMIC.name))

        fun dynamicFolders() = groups(ListingGroup.DYNAMIC)

        /** Группы, в страницах которых скрываются удалённые файлы. */
        val FILE_GROUPS = setOf(
            ListingGroup.MEDIA.name,
            ListingGroup.DIRECTORY.name,
            ListingGroup.ALBUM.name,
            ListingGroup.FAVORITES.name,
            ListingGroup.DYNAMIC.name,
        )

        private fun groups(vararg groups: ListingGroup) = ListingChange(groups.map { it.name }.toSet())

        private fun directories(vararg ids: String?): Set<String> =
            if (ids.any { it == null }) setOf(ListingGroup.DIRECTORY.name)
            else ids.filterNotNull().map(ListingGroup.DIRECTORY::tag).toSet()
    }
}
