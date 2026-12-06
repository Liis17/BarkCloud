package com.barkfluff.BarkCloud.ui.files

import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudSelectionTest {
    private fun file(entryId: String, fileId: String, kind: CloudMediaKind) =
        CloudFileEntry(entryId, fileId, "$entryId.bin", MediaAsset(fileId, "$entryId.bin", 1, kind, emptyList(), 0))

    private val dir = CloudDirectory("dir", "", "Папка")
    private val photo = file("p", "photo-id", CloudMediaKind.PHOTO)
    private val video = file("v", "video-id", CloudMediaKind.VIDEO)
    private val track = file("a", "audio-id", CloudMediaKind.AUDIO)
    private val doc = file("d", "doc-id", CloudMediaKind.DOCUMENT)

    @Test
    fun `mixed selection sends only media to albums and only audio to playlists`() {
        val all = setOf(cloudDirKey("dir"), cloudFileKey("p"), cloudFileKey("v"), cloudFileKey("a"), cloudFileKey("d"))
        val targets = cloudSelectionTargets(all, listOf(dir), listOf(photo, video, track, doc))

        assertEquals(listOf(dir), targets.directories)
        assertEquals(listOf("photo-id", "video-id"), targets.mediaFileIds)
        assertEquals(listOf("audio-id"), targets.audioFileIds)
        assertEquals(5, targets.count)
    }

    @Test
    fun `selection without media or audio offers no album or playlist targets`() {
        val targets = cloudSelectionTargets(setOf(cloudFileKey("d")), listOf(dir), listOf(photo, doc))

        assertEquals(listOf(doc), targets.files)
        assertEquals(emptyList<String>(), targets.mediaFileIds)
        assertEquals(emptyList<String>(), targets.audioFileIds)
    }

    @Test
    fun `directory and file keys do not collide`() {
        val sameId = CloudDirectory("x", "", "X")
        val targets = cloudSelectionTargets(setOf(cloudDirKey("x")), listOf(sameId), listOf(file("x", "f", CloudMediaKind.PHOTO)))

        assertEquals(listOf(sameId), targets.directories)
        assertEquals(emptyList<CloudFileEntry>(), targets.files)
    }
}
