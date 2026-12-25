package com.barkfluff.BarkCloud.ui.settings

import coil3.SingletonImageLoader
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cache.FileCacheStats
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CacheSettingsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test fun `clear all removes saved listings and refreshes their size`() = runTest {
        var size = 4_096L
        val listings = mockk<CloudListingCache> {
            coEvery { sizeBytes() } answers { size }
            coEvery { clear() } answers { size = 0 }
        }
        val files = mockk<FileCacheService>(relaxed = true) {
            coEvery { statistics() } returns FileCacheStats(emptyMap(), 0, 0, false, 0, 0)
        }
        mockkObject(SingletonImageLoader)
        try {
            every { SingletonImageLoader.get(any()) } returns mockk(relaxed = true)
            val vm = CacheSettingsViewModel(mockk<BarkCloudApplication>(relaxed = true), files, listings, mockk(relaxed = true))
            vm.load()
            runCurrent()
            assertEquals(4_096L, vm.state.value.listingsSize)

            vm.clearAll()
            runCurrent()
            assertEquals(0L, vm.state.value.listingsSize)
        } finally {
            unmockkObject(SingletonImageLoader)
        }
    }
}
