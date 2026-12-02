package com.barkfluff.BarkCloud.ui.components

import com.barkfluff.BarkCloud.data.gallery.MediaCloudState
import com.barkfluff.BarkCloud.data.gallery.MediaCloudStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalCopyKeysTest {
    private fun row(key: String, fileId: String?) = MediaCloudState(key, 1L, false, 0L, 0L, "h", MediaCloudStatus.IN_CLOUD, fileId)

    @Test
    fun onlyRowsLinkedToDeletedCloudFilesAreLocalCopies() {
        val rows = listOf(row("image:1", "a"), row("image:2", "b"), row("image:3", null), row("video:4", "a"))

        assertEquals(listOf("image:1", "video:4"), localCopyKeysFor(rows, listOf("a", "z")))
        assertEquals(emptyList<String>(), localCopyKeysFor(rows, emptyList()))
    }
}
