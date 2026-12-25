package com.barkfluff.BarkCloud.grpc

import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException

private val X_ERROR_CODE: Metadata.Key<String> =
    Metadata.Key.of("x-error-code", Metadata.ASCII_STRING_MARSHALLER)

fun StatusRuntimeException.errorCode(): String? = trailers?.get(X_ERROR_CODE)

/** Coroutine stubs throw checked StatusException; preserve the same trailers as Java stubs. */
fun Throwable.grpcFailureOrNull(): StatusRuntimeException? = when (this) {
    is StatusRuntimeException -> this
    is StatusException -> StatusRuntimeException(status, trailers)
    else -> null
}

/**
 * Сервер явно отказал и ничего не изменил: бизнес-ошибка со своим кодом либо отказ до обработчика.
 * Непредвиденная ошибка сервера приходит с [UNEXPECTED_ERROR_CODE] и могла случиться после сохранения.
 */
fun Throwable.isServerRejection(): Boolean {
    val failure = grpcFailureOrNull() ?: return false
    val errorCode = failure.errorCode()
    if (errorCode != null) return !errorCode.equals(UNEXPECTED_ERROR_CODE, ignoreCase = true)
    return failure.status.code in REJECTED_BEFORE_HANDLER
}

/** Код `BaseGrpcException`, которым backend помечает непредвиденные ошибки. */
private const val UNEXPECTED_ERROR_CODE = "BDF4009D-24D0-4E0C-A10C-AEF33E0D0022"
private val REJECTED_BEFORE_HANDLER =
    setOf(Status.Code.UNAUTHENTICATED, Status.Code.PERMISSION_DENIED, Status.Code.UNIMPLEMENTED)
