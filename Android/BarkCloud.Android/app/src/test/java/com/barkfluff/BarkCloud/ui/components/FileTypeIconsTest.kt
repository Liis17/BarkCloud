package com.barkfluff.BarkCloud.ui.components

import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import org.junit.Assert.assertEquals
import org.junit.Test

class FileTypeIconsTest {
    @Test
    fun `extension wins over media kind and is case insensitive`() {
        assertEquals("file-archive", fileTypeIconKey("Backup.ZIP", CloudMediaKind.OTHER))
        assertEquals("spreadsheet", fileTypeIconKey("report.xlsx", CloudMediaKind.DOCUMENT))
    }

    @Test
    fun `unknown extension falls back to media kind then generic file`() {
        assertEquals("film", fileTypeIconKey("clip.weird", CloudMediaKind.VIDEO))
        assertEquals("music", fileTypeIconKey("noext", CloudMediaKind.AUDIO))
        assertEquals("file", fileTypeIconKey("data.weird", CloudMediaKind.OTHER))
    }

    @Test
    fun `download target keeps media in gallery and puts other files in downloads`() {
        assertEquals(CloudMediaStoreCollection.IMAGES, cloudFileStoreTarget(CloudMediaKind.PHOTO, "image/jpeg").collection)
        assertEquals(CloudMediaStoreCollection.VIDEOS, cloudFileStoreTarget(CloudMediaKind.VIDEO, "video/mp4").collection)
        assertEquals(
            CloudMediaStoreTarget(CloudMediaStoreCollection.AUDIO, "audio/mpeg", "Music/BarkCloud"),
            cloudFileStoreTarget(CloudMediaKind.AUDIO, "audio/mpeg"),
        )
        assertEquals(
            CloudMediaStoreTarget(CloudMediaStoreCollection.DOWNLOADS, "application/pdf", "Download/BarkCloud"),
            cloudFileStoreTarget(CloudMediaKind.DOCUMENT, "application/pdf"),
        )
        // Коллекция медиа отвергает чужой MIME: файл с неизвестным расширением сохраняется в «Download».
        assertEquals(
            CloudMediaStoreCollection.DOWNLOADS,
            cloudFileStoreTarget(CloudMediaKind.AUDIO, "application/octet-stream").collection,
        )
    }
}
