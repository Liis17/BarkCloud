package com.barkfluff.BarkCloud.data.cloud

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Что изменилось в облачной библиотеке: для перечитывания страниц и сброса присутствия. */
sealed interface CloudLibraryChange {
    /** Загрузка завершена или дедуплицирована: страницы облака нужно перечитать. */
    data object Changed : CloudLibraryChange

    /** Файл удалён из облака (в корзину): device-состояния, ссылавшиеся на него, больше не валидны. */
    data class FileDeleted(val fileId: String) : CloudLibraryChange

    /** В корзину ушла одна запись; у файла могут быть другие. [fileId] — null, если файл записи неизвестен. */
    data class EntryDeleted(val entryId: String, val fileId: String?) : CloudLibraryChange

    /** Папка удалена вместе с вложенными, их файлы ушли в корзину. */
    data class DirectoryDeleted(val directoryId: String) : CloudLibraryChange
}

/**
 * Межэкранный сигнал о библиотеке. Состояние присутствия передаётся через Room (media_cloud_states);
 * этот поток лишь говорит экранам облака перечитаться.
 */
object CloudLibraryChanges {
    private val _events = MutableSharedFlow<CloudLibraryChange>(extraBufferCapacity = 64)
    val events: SharedFlow<CloudLibraryChange> = _events.asSharedFlow()

    suspend fun publish(change: CloudLibraryChange) {
        _events.emit(change)
    }
}
