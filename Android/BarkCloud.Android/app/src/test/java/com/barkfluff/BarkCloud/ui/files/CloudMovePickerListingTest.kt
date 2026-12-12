package com.barkfluff.BarkCloud.ui.files

import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import io.grpc.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudMovePickerListingTest {
    @Test
    fun `directory change hides previous children and denied retry lists the selected directory`() = runTest {
        val childA = CloudDirectory("a-child", "a", "A child")
        val childB = CloudDirectory("b-child", "b", "B child")
        val directoryBResult = CompletableDeferred<List<CloudDirectory>>()
        var directoryBCalls = 0
        val listing = CloudMovePickerListing(
            listSubdirectories = { directoryId ->
                when (directoryId) {
                    "a" -> listOf(childA)
                    "b" -> when (directoryBCalls++) {
                        0 -> directoryBResult.await()
                        2 -> throw Status.UNAVAILABLE.asRuntimeException()
                        else -> listOf(childB)
                    }
                    else -> error("Unexpected directory: $directoryId")
                }
            },
            hasNetwork = { true },
        )

        listing.load("a")
        assertEquals(listOf(childA), listing.state.value.subdirs)

        val loadingDirectoryB = async { listing.load("b") }
        runCurrent()
        assertEquals("b", listing.state.value.directoryId)
        assertEquals(emptyList<CloudDirectory>(), listing.state.value.subdirs)

        directoryBResult.completeExceptionally(Status.PERMISSION_DENIED.asRuntimeException())
        loadingDirectoryB.await()
        assertEquals(emptyList<CloudDirectory>(), listing.state.value.subdirs)
        assertEquals(R.string.cloud_error_access_denied, listing.state.value.errorRes)

        listing.load("b")
        assertEquals("b", listing.state.value.directoryId)
        assertEquals(listOf(childB), listing.state.value.subdirs)
        assertEquals(null, listing.state.value.errorRes)

        listing.load("b")
        assertEquals(listOf(childB), listing.state.value.subdirs)
        assertEquals(R.string.cloud_error_server_unavailable, listing.state.value.errorRes)
    }
}
