package com.barkfluff.BarkCloud.ui.media

import com.barkfluff.BarkCloud.data.cloud.CloudCopy
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteConfirmationTest {
    @Test
    fun `cloud option is offered only when some selected photo has a cloud copy`() {
        val absent = DeviceDeleteItem("a", CloudCopy.Absent)
        val unknown = DeviceDeleteItem("u", CloudCopy.Unknown)
        val present = DeviceDeleteItem("p", CloudCopy.Present("id", listOf("id")))

        assertFalse(DeleteConfirmation(listOf(absent, unknown), emptyMap()).hasCloudCopies)
        assertTrue(DeleteConfirmation(listOf(absent, present), emptyMap()).hasCloudCopies)
    }
}
