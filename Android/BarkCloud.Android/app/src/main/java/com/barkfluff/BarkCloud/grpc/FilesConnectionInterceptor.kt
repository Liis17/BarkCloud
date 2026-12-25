package com.barkfluff.BarkCloud.grpc

import com.barkfluff.BarkCloud.data.ServerConnection
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.ForwardingClientCall
import io.grpc.ForwardingClientCallListener
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Status

/**
 * Передаёт в [ServerConnection] исход вызовов Files. Должен быть внутренним interceptor: ошибки
 * получения токена до него не доходят, поэтому сбой Identity не считается недоступностью Files.
 */
internal class FilesConnectionInterceptor(private val connection: ServerConnection) : ClientInterceptor {

    override fun <ReqT : Any, RespT : Any> interceptCall(
        method: MethodDescriptor<ReqT, RespT>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<ReqT, RespT> {
        // Номер берётся до ожидания токена: за это время сеть или сервер могли смениться.
        val connectionId = connection.connectionId
        return object : ForwardingClientCall.SimpleForwardingClientCall<ReqT, RespT>(next.newCall(method, callOptions)) {
            override fun start(responseListener: Listener<RespT>, headers: Metadata) {
                super.start(object : ForwardingClientCallListener.SimpleForwardingClientCallListener<RespT>(responseListener) {
                    override fun onHeaders(headers: Metadata) {
                        connection.responded(connectionId)
                        super.onHeaders(headers)
                    }

                    override fun onClose(status: Status, trailers: Metadata) {
                        when {
                            status.code == Status.Code.UNAVAILABLE || status.code == Status.Code.DEADLINE_EXCEEDED ->
                                connection.failed(connectionId, status.code)
                            // Ошибка без тела приходит одним блоком заголовков, onHeaders для него не вызывается.
                            trailers.get(CONTENT_TYPE)?.startsWith("application/grpc") == true ->
                                connection.responded(connectionId)
                        }
                        super.onClose(status, trailers)
                    }
                }, headers)
            }
        }
    }

    private companion object {
        val CONTENT_TYPE: Metadata.Key<String> = Metadata.Key.of("content-type", Metadata.ASCII_STRING_MARSHALLER)
    }
}
