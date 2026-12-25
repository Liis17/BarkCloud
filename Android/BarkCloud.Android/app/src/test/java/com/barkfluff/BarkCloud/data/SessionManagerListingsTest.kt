package com.barkfluff.BarkCloud.data

import android.content.Context
import coil3.SingletonImageLoader
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.gallery.AutoUploadScheduler
import com.barkfluff.BarkCloud.data.persistence.BarkCloudDatabase
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.widgets.WidgetRefresh
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import org.junit.Test

class SessionManagerListingsTest {
    @Test
    fun `sign-out clears saved listings`() {
        val objects = arrayOf(WidgetRefresh, AutoUploadScheduler, UploadScheduler, BarkCloudDatabase.Companion, SingletonImageLoader)
        mockkObject(*objects)
        try {
            every { WidgetRefresh.clearAll(any()) } just runs
            coEvery { AutoUploadScheduler.disableAndAwait(any()) } just runs
            coEvery { UploadScheduler.cancelAndAwait(any()) } just runs
            every { BarkCloudDatabase.get(any()) } returns mockk(relaxed = true)
            every { SingletonImageLoader.get(any()) } returns mockk(relaxed = true)
            val listings = mockk<CloudListingCache>(relaxed = true)

            SessionManager(
                mockk<Context>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), listings, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            ).resetLocalState()

            coVerify(exactly = 1) { listings.clear() }
        } finally {
            unmockkObject(*objects)
        }
    }
}
