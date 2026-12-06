package com.barkfluff.BarkCloud.ui.files

import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind

/** Ключи элементов облачного браузера: совпадают с ключами ленивых списков, по ним работает выбор. */
internal fun cloudDirKey(id: String) = "d-$id"
internal fun cloudFileKey(entryId: String) = "f-$entryId"

internal val CloudFileEntry.isGalleryMedia: Boolean
    get() = asset.kind == CloudMediaKind.PHOTO || asset.kind == CloudMediaKind.VIDEO

internal val CloudFileEntry.isAudio: Boolean
    get() = asset.kind == CloudMediaKind.AUDIO

/**
 * Выбранные папки и файлы в порядке отображения. Действия применяются только к подходящим
 * типам: в альбом и избранное уходят фото и видео, в плейлист — только аудио.
 */
internal data class CloudSelectionTargets(
    val directories: List<CloudDirectory>,
    val files: List<CloudFileEntry>,
) {
    val mediaFileIds: List<String> get() = files.filter { it.isGalleryMedia }.map { it.fileId }.distinct()
    val audioFileIds: List<String> get() = files.filter { it.isAudio }.map { it.fileId }.distinct()
    val count: Int get() = directories.size + files.size
}

internal fun cloudSelectionTargets(
    selected: Set<String>,
    subdirs: List<CloudDirectory>,
    files: List<CloudFileEntry>,
): CloudSelectionTargets = CloudSelectionTargets(
    directories = subdirs.filter { cloudDirKey(it.id) in selected },
    files = files.filter { cloudFileKey(it.id) in selected },
)
