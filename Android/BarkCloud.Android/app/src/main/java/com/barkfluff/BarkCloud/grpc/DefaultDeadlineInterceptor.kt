package com.barkfluff.BarkCloud.grpc

import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.MethodDescriptor
import java.util.concurrent.TimeUnit

/**
 * Ставит дедлайн вызовам, у которых его нет. Должен быть внешним interceptor: тогда в дедлайн
 * укладывается и получение токена в [AuthInterceptor].
 */
object DefaultDeadlineInterceptor : ClientInterceptor {
    private const val DEFAULT_SECONDS = 30L
    private const val LONG_SECONDS = 120L
    private val LONG_METHODS = setOf(
        "EmptyTrash",
        "DeleteDirectory",
        "CreateArchive",
        "CompleteUploadSession",
        "DeleteAccount",
        "AddItemsToAlbum",
    )

    override fun <ReqT : Any, RespT : Any> interceptCall(
        method: MethodDescriptor<ReqT, RespT>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<ReqT, RespT> {
        if (callOptions.deadline != null) return next.newCall(method, callOptions)
        val seconds = if (method.fullMethodName.substringAfterLast('/') in LONG_METHODS) LONG_SECONDS else DEFAULT_SECONDS
        return next.newCall(method, callOptions.withDeadlineAfter(seconds, TimeUnit.SECONDS))
    }
}
