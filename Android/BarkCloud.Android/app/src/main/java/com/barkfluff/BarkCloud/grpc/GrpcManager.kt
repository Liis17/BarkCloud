package com.barkfluff.BarkCloud.grpc

import barkcloud.files.AlbumApiGrpcKt
import barkcloud.files.CloudApiGrpcKt
import barkcloud.files.DynamicFolderApiGrpcKt
import barkcloud.files.SearchApiGrpcKt
import barkcloud.files.FilesApiGrpcKt
import barkcloud.files.MusicApiGrpcKt
import barkcloud.identity.IdentityApiGrpcKt
import barkcloud.identity.IdentityApiOuterClass.CreateTokenRequest
import barkcloud.users.UsersApiGrpcKt
import com.barkfluff.BarkCloud.data.GlobalParam
import com.barkfluff.BarkCloud.data.TokenRefresher
import com.barkfluff.BarkCloud.net.InsecureTls
import io.grpc.Channel
import io.grpc.ClientInterceptor
import io.grpc.ClientInterceptors
import io.grpc.ManagedChannel
import io.grpc.Status
import io.grpc.okhttp.OkHttpChannelBuilder
import java.util.concurrent.ConcurrentHashMap
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Управляет gRPC-каналами ко всем сервисам. На каждый адрес — один кэшированный
 * канал (OkHttp-транспорт + интерсепторы [AuthInterceptor], [ClientMetadataInterceptor] и [DefaultDeadlineInterceptor]),
 * поверх которого создаются типизированные стабы. FilesApi / CloudApi / AlbumApi
 * живут на одном адресе (:8005) и делят канал.
 */
class GrpcManager(
    private val globalParam: GlobalParam,
    private val metadataInterceptor: ClientMetadataInterceptor,
    private val hasNetwork: () -> Boolean = { true },
    /** Внутренний interceptor каналов Files, см. [FilesConnectionInterceptor]. */
    private val filesInterceptor: ClientInterceptor? = null,
    /** Вызывается до закрытия каналов: их вызовы завершатся с UNAVAILABLE, хотя сервер доступен. */
    private val onShutdown: () -> Unit = {},
) {

    private val interceptedChannels = ConcurrentHashMap<String, Channel>()
    private val publicChannels = ConcurrentHashMap<String, Channel>()
    private val managedChannels = ConcurrentHashMap<String, ManagedChannel>()

    private val tokenRefresher = TokenRefresher(globalParam) { refreshToken ->
        // Refresh общий для всех вызовов: на «мёртвом» соединении его ждали бы все вызовы с авторизацией.
        val response = publicIdentityStub().withDeadlineAfter(REFRESH_DEADLINE_SECONDS, TimeUnit.SECONDS).createToken(
            CreateTokenRequest.newBuilder().setRefreshToken(refreshToken).build(),
        )
        TokenRefresher.RefreshedAccessToken(
            value = response.accessToken.value,
            expiresAtMillis = response.accessToken.expirationDate.seconds * 1000L,
        )
    }

    fun identityStub(): IdentityApiGrpcKt.IdentityApiCoroutineStub =
        IdentityApiGrpcKt.IdentityApiCoroutineStub(channelFor(ServerSettings.identityAddress))

    fun usersStub(): UsersApiGrpcKt.UsersApiCoroutineStub =
        UsersApiGrpcKt.UsersApiCoroutineStub(channelFor(ServerSettings.usersAddress))

    fun usersStub(accessToken: String): UsersApiGrpcKt.UsersApiCoroutineStub =
        UsersApiGrpcKt.UsersApiCoroutineStub(fixedTokenChannelFor(ServerSettings.usersAddress, accessToken))

    fun filesStub(): FilesApiGrpcKt.FilesApiCoroutineStub =
        FilesApiGrpcKt.FilesApiCoroutineStub(channelFor(ServerSettings.filesAddress))

    fun filesStub(accessToken: String): FilesApiGrpcKt.FilesApiCoroutineStub =
        FilesApiGrpcKt.FilesApiCoroutineStub(fixedTokenChannelFor(ServerSettings.filesAddress, accessToken))

    fun cloudStub(): CloudApiGrpcKt.CloudApiCoroutineStub =
        CloudApiGrpcKt.CloudApiCoroutineStub(channelFor(ServerSettings.filesAddress))

    fun albumStub(): AlbumApiGrpcKt.AlbumApiCoroutineStub =
        AlbumApiGrpcKt.AlbumApiCoroutineStub(channelFor(ServerSettings.filesAddress))

    fun musicStub(): MusicApiGrpcKt.MusicApiCoroutineStub =
        MusicApiGrpcKt.MusicApiCoroutineStub(channelFor(ServerSettings.filesAddress))

    fun dynamicFolderStub(): DynamicFolderApiGrpcKt.DynamicFolderApiCoroutineStub =
        DynamicFolderApiGrpcKt.DynamicFolderApiCoroutineStub(channelFor(ServerSettings.filesAddress))

    fun searchStub(): SearchApiGrpcKt.SearchApiCoroutineStub =
        SearchApiGrpcKt.SearchApiCoroutineStub(channelFor(ServerSettings.filesAddress))

    suspend fun validAccessToken(): String? {
        if (!hasNetwork()) throw Status.UNAVAILABLE.asRuntimeException()
        return tokenRefresher.validAccessToken()
    }

    private fun channelFor(address: String): Channel =
        interceptedChannels.computeIfAbsent("${ServerSettings.config.key}|$address") {
            val managed = createChannel(address, ServerSettings.config.allowSelfSigned)
            managedChannels[it] = managed
            ClientInterceptors.intercept(observed(managed, address), AuthInterceptor(onUnauthenticated = tokenRefresher::invalidate) { validAccessToken() }, metadataInterceptor, DefaultDeadlineInterceptor)
        }

    fun publicIdentityStub(): IdentityApiGrpcKt.IdentityApiCoroutineStub =
        IdentityApiGrpcKt.IdentityApiCoroutineStub(publicChannelFor(ServerSettings.identityAddress))

    fun publicUsersStub(): UsersApiGrpcKt.UsersApiCoroutineStub =
        UsersApiGrpcKt.UsersApiCoroutineStub(publicChannelFor(ServerSettings.usersAddress))

    fun registrationIdentityStub(accessToken: String): IdentityApiGrpcKt.IdentityApiCoroutineStub =
        IdentityApiGrpcKt.IdentityApiCoroutineStub(ClientInterceptors.intercept(
            publicChannelFor(ServerSettings.identityAddress), AuthInterceptor { accessToken }, DefaultDeadlineInterceptor,
        ))

    private fun publicChannelFor(address: String): Channel =
        publicChannels.computeIfAbsent("${ServerSettings.config.key}|$address") {
            val managed = createChannel(address, ServerSettings.config.allowSelfSigned)
            managedChannels["public:$it"] = managed
            ClientInterceptors.intercept(observed(managed, address), metadataInterceptor, DefaultDeadlineInterceptor)
        }

    private fun fixedTokenChannelFor(address: String, accessToken: String): Channel =
        ClientInterceptors.intercept(publicChannelFor(address), FixedTokenInterceptor(accessToken), DefaultDeadlineInterceptor)

    private fun observed(managed: Channel, address: String): Channel =
        if (filesInterceptor == null || address != ServerSettings.filesAddress) managed
        else ClientInterceptors.intercept(managed, filesInterceptor)

    /** Сервер снова доступен: каналы переподключаются сразу, не дожидаясь паузы между попытками. */
    fun resetConnectBackoff() = managedChannels.values.forEach { it.resetConnectBackoff() }

    fun shutdown() {
        onShutdown()
        managedChannels.values.forEach { it.shutdownNow() }
        managedChannels.clear()
        interceptedChannels.clear()
        publicChannels.clear()
    }

    private fun createChannel(address: String, allowSelfSigned: Boolean): ManagedChannel {
        val url = ensureScheme(address)
        val useTls = url.startsWith("https://")
        val uri = URI(url)
        val builder = OkHttpChannelBuilder.forAddress(uri.host.removeSurrounding("[", "]"), uri.port.takeIf { it > 0 } ?: if (useTls) 443 else 80)
        if (useTls && allowSelfSigned) {
            builder.sslSocketFactory(InsecureTls.socketFactory())
        } else if (!useTls) {
            builder.usePlaintext()
        }
        return builder.build()
    }

    private fun ensureScheme(url: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"

    private companion object {
        const val REFRESH_DEADLINE_SECONDS = 20L
    }
}
