package com.barkfluff.BarkCloud.ui.components

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import io.grpc.Status
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Test

class CloudAlbumPickerTest {
    @Test
    fun `album choice without a network reports the missing network`() = runTest {
        val app = mockk<BarkCloudApplication>()
        every { app.applicationContext } returns app
        every { app.networkStatus.hasNetwork } returns false
        every { app.getString(R.string.cloud_error_no_network) } returns "no network"
        every { app.getString(R.string.common_retry) } returns "retry"
        val albums = mockk<AlbumRepository>()
        coEvery { albums.listAlbums(any(), any(), any()) } throws Status.UNAVAILABLE.asRuntimeException()
        val snackbar = mockk<SnackbarHostState>()
        coEvery { snackbar.showSnackbar(any(), any(), any(), any()) } returns SnackbarResult.Dismissed

        assertNull(loadAllAlbumsOrShowError(albums, app, snackbar))
        coVerify { snackbar.showSnackbar("no network", "retry", true, any()) }
    }
}
