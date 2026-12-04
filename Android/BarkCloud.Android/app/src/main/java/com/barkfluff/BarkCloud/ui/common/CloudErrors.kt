package com.barkfluff.BarkCloud.ui.common

import android.content.Context
import androidx.annotation.StringRes
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.grpc.errorCode
import com.barkfluff.BarkCloud.grpc.grpcFailureOrNull
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import java.io.IOException

@StringRes
fun cloudErrorMessageRes(error: Throwable, hasNetwork: Boolean? = null): Int {
    val grpc = error.grpcFailureOrNull() ?: return R.string.cloud_error_generic
    when (grpc.errorCode()?.uppercase()) {
        "D4F1E2A8-9C5B-4A77-83BB-5E6F7A8B9C01" -> return R.string.cloud_error_access_denied
        "91E25C73-FC80-43C1-893D-F26F39726F03",
        "8E3A9C12-5F1D-4D32-B7F4-1A2B3C4D5E6F",
        "B86C8B6E-2A12-44E1-9B6B-1AE0F1C0E1AE",
        "C2D4E6F8-1A3B-45C7-89D0-2E4F6A8B0C1D",
        "7A1E9C41-3B2D-4E15-9F86-1C0A7B2D4E61" -> return R.string.cloud_error_not_found
        "64E94D14-CA45-4827-876C-701FE21986B2" -> return R.string.cloud_error_quota
        "C0A4E97C-2E73-4D5D-AB1A-7E3DC8A1D8F1",
        "B1C3D5E7-9F0A-42B4-86C8-1D3E5F7A9B0C",
        "7A1E9C40-3B2D-4E15-9F86-1C0A7B2D4E60" -> return R.string.cloud_error_conflict
        "7A1E9C42-3B2D-4E15-9F86-1C0A7B2D4E62" -> return R.string.cloud_error_invalid
    }
    return when (grpc.status.code) {
        Status.Code.UNAVAILABLE -> if (hasNetwork == false) R.string.cloud_error_no_network else R.string.cloud_error_server_unavailable
        Status.Code.DEADLINE_EXCEEDED -> R.string.cloud_error_timeout
        Status.Code.PERMISSION_DENIED -> R.string.cloud_error_access_denied
        Status.Code.NOT_FOUND -> R.string.cloud_error_not_found
        Status.Code.UNAUTHENTICATED -> R.string.cloud_error_session
        Status.Code.RESOURCE_EXHAUSTED -> R.string.cloud_error_server_limit
        Status.Code.INVALID_ARGUMENT -> R.string.cloud_error_invalid
        Status.Code.ABORTED, Status.Code.ALREADY_EXISTS -> R.string.cloud_error_conflict
        else -> R.string.cloud_error_generic
    }
}

fun cloudErrorMessage(context: Context, error: Throwable, hasNetwork: Boolean? = null): String =
    context.getString(cloudErrorMessageRes(error, hasNetwork))

fun Throwable.isTransientCloudFailure(): Boolean = when (grpcFailureOrNull()?.status?.code) {
    Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED -> true
    else -> this is IOException
}

fun Throwable.isAccessDeniedOrMissing(): Boolean {
    val grpc = grpcFailureOrNull() ?: return false
    return grpc.status.code == Status.Code.PERMISSION_DENIED ||
        grpc.status.code == Status.Code.NOT_FOUND ||
        grpc.errorCode()?.uppercase() in setOf(
            "D4F1E2A8-9C5B-4A77-83BB-5E6F7A8B9C01",
            "91E25C73-FC80-43C1-893D-F26F39726F03",
            "8E3A9C12-5F1D-4D32-B7F4-1A2B3C4D5E6F",
            "B86C8B6E-2A12-44E1-9B6B-1AE0F1C0E1AE",
            "C2D4E6F8-1A3B-45C7-89D0-2E4F6A8B0C1D",
            "7A1E9C41-3B2D-4E15-9F86-1C0A7B2D4E61",
        )
}

suspend fun <T> runCatchingNonCancellation(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Result.failure(error)
}
