package com.barkfluff.BarkCloud.grpc

import barkcloud.files.CloudApiGrpcKt
import barkcloud.files.FilesApiGrpcKt
import barkcloud.files.FilesApiOuterClass.AddFavoriteRequest
import barkcloud.files.FilesApiOuterClass.CloudEmpty
import barkcloud.files.FilesApiOuterClass.EmptyTrashRequest
import barkcloud.files.FilesApiOuterClass.GetTrashSummaryRequest
import barkcloud.files.FilesApiOuterClass.GetTrashSummaryResponse
import barkcloud.files.FilesApiOuterClass.ListTrashRequest
import barkcloud.files.FilesApiOuterClass.UploadSessionIdRequest
import barkcloud.files.FilesApiOuterClass.UploadSessionResponse
import barkcloud.identity.IdentityApiGrpcKt
import barkcloud.identity.IdentityApiOuterClass.CreateTokenRequest
import barkcloud.identity.IdentityApiOuterClass.CreateTokenResponse
import barkcloud.identity.IdentityApiOuterClass.LogoutRequest
import barkcloud.identity.IdentityApiOuterClass.LogoutResponse
import barkcloud.identity.IdentityApiOuterClass.Token
import com.barkfluff.BarkCloud.data.GlobalParam
import com.barkfluff.BarkCloud.data.ServerConnection
import com.barkfluff.BarkCloud.data.ServerConnectionState
import com.google.protobuf.Timestamp
import io.grpc.Channel
import io.grpc.Context
import io.grpc.InsecureServerCredentials
import io.grpc.Metadata
import io.grpc.Server
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.okhttp.OkHttpServerBuilder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Настоящие серверы Files и Identity на localhost: дедлайны и сигналы связи по каждому виду канала. */
class GrpcManagerTest {
    private val deadlines = ConcurrentHashMap<String, Long>()
    private val refreshGate = CompletableDeferred<Unit>()
    private val hungCall = CompletableDeferred<Unit>()
    private var accessTokenExpiresAt = Long.MAX_VALUE
    private lateinit var server: Server
    private lateinit var identityServer: Server
    private lateinit var grpc: GrpcManager
    private val connection = ServerConnection(CoroutineScope(Dispatchers.Unconfined), hasNetwork = true) { Result.success(Unit) }

    @Before
    fun setUp() {
        val recordDeadline = object : ServerInterceptor {
            override fun <ReqT : Any, RespT : Any> interceptCall(
                call: ServerCall<ReqT, RespT>, headers: Metadata, next: ServerCallHandler<ReqT, RespT>,
            ): ServerCall.Listener<ReqT> {
                deadlines[call.methodDescriptor.fullMethodName.substringAfterLast('/')] =
                    Context.current().deadline?.timeRemaining(TimeUnit.SECONDS) ?: -1
                return next.startCall(call, headers)
            }
        }
        server = OkHttpServerBuilder.forPort(0, InsecureServerCredentials.create())
            .intercept(recordDeadline)
            .addService(object : CloudApiGrpcKt.CloudApiCoroutineImplBase() {
                override suspend fun getTrashSummary(request: GetTrashSummaryRequest) = GetTrashSummaryResponse.getDefaultInstance()
                override suspend fun emptyTrash(request: EmptyTrashRequest) = CloudEmpty.getDefaultInstance()
                override suspend fun addFavorite(request: AddFavoriteRequest): CloudEmpty {
                    hungCall.complete(Unit)
                    awaitCancellation()
                }
            })
            .addService(object : FilesApiGrpcKt.FilesApiCoroutineImplBase() {
                override suspend fun getUploadSession(request: UploadSessionIdRequest) = UploadSessionResponse.getDefaultInstance()
                override suspend fun completeUploadSession(request: UploadSessionIdRequest) = UploadSessionResponse.getDefaultInstance()
            })
            .build().start()
        identityServer = OkHttpServerBuilder.forPort(0, InsecureServerCredentials.create())
            .intercept(recordDeadline)
            .addService(object : IdentityApiGrpcKt.IdentityApiCoroutineImplBase() {
                override suspend fun logout(request: LogoutRequest) = LogoutResponse.getDefaultInstance()
                override suspend fun createToken(request: CreateTokenRequest): CreateTokenResponse {
                    refreshGate.await()
                    val expiration = Timestamp.newBuilder().setSeconds(System.currentTimeMillis() / 1000 + 3_600)
                    return CreateTokenResponse.newBuilder()
                        .setAccessToken(Token.newBuilder().setValue("fresh").setExpirationDate(expiration))
                        .build()
                }
            })
            .build().start()
        mockkObject(ServerSettings)
        every { ServerSettings.config } returns
            ServerConfig("http://127.0.0.1", identityServer.port, identityServer.port, server.port)

        var accessToken = "access"
        val session = mockk<GlobalParam>()
        every { session.accessToken } answers { accessToken }
        every { session.accessTokenExpiresAt } answers { accessTokenExpiresAt }
        every { session.refreshToken } returns "refresh"
        every { session.saveRefreshedAccessToken(any(), any()) } answers {
            accessToken = firstArg()
            accessTokenExpiresAt = secondArg()
        }
        val metadata = mockk<ClientMetadataInterceptor>()
        every { metadata.interceptCall<Any, Any>(any(), any(), any()) } answers {
            thirdArg<Channel>().newCall(firstArg(), secondArg())
        }
        grpc = GrpcManager(
            session, metadata, filesInterceptor = FilesConnectionInterceptor(connection), onShutdown = connection::channelsClosing,
        )
    }

    @After
    fun tearDown() {
        grpc.shutdown()
        server.shutdownNow()
        identityServer.shutdownNow()
        unmockkObject(ServerSettings)
    }

    @Test
    fun `calls without a deadline get the default or the long one on every channel`() = runBlocking {
        grpc.cloudStub().getTrashSummary(GetTrashSummaryRequest.getDefaultInstance())
        assertDefault("GetTrashSummary")
        grpc.cloudStub().emptyTrash(EmptyTrashRequest.getDefaultInstance())
        assertLong("EmptyTrash")
        grpc.filesStub("fixed").getUploadSession(UploadSessionIdRequest.getDefaultInstance())
        assertDefault("GetUploadSession")
        grpc.filesStub("fixed").completeUploadSession(UploadSessionIdRequest.getDefaultInstance())
        assertLong("CompleteUploadSession")
        grpc.publicIdentityStub().logout(LogoutRequest.getDefaultInstance())
        assertDefault("Logout")
        deadlines.clear()
        grpc.registrationIdentityStub("registration").logout(LogoutRequest.getDefaultInstance())
        assertDefault("Logout")
    }

    @Test
    fun `explicit deadline is preserved`() = runBlocking {
        grpc.cloudStub().withDeadlineAfter(7, TimeUnit.SECONDS).emptyTrash(EmptyTrashRequest.getDefaultInstance())
        assertTrue("${deadlines["EmptyTrash"]}", deadlines.getValue("EmptyTrash") in 4..7)
    }

    @Test
    fun `hung refresh is bounded by the call deadline and does not send the call or break other waiters`() = runBlocking {
        accessTokenExpiresAt = 0L
        val patient = async(Dispatchers.IO) { grpc.cloudStub().emptyTrash(EmptyTrashRequest.getDefaultInstance()) }
        while (!deadlines.containsKey("CreateToken")) delay(5)

        val startedAt = System.nanoTime()
        val error = runCatching {
            grpc.cloudStub().withDeadlineAfter(300, TimeUnit.MILLISECONDS)
                .getTrashSummary(GetTrashSummaryRequest.getDefaultInstance())
        }.exceptionOrNull()
        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000

        assertEquals(Status.Code.DEADLINE_EXCEEDED, Status.fromThrowable(error).code)
        assertTrue("$elapsedMillis", elapsedMillis < 3_000)
        refreshGate.complete(Unit)
        patient.await()
        assertTrue(deadlines.containsKey("EmptyTrash"))
        assertFalse(deadlines.containsKey("GetTrashSummary"))
    }

    @Test
    fun `only files calls report the server connection`() = runBlocking {
        grpc.publicIdentityStub().logout(LogoutRequest.getDefaultInstance())
        assertNull(connection.state.value)

        grpc.cloudStub().getTrashSummary(GetTrashSummaryRequest.getDefaultInstance())
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)

        connection.serverChanged()
        // Метод не реализован: сервер отвечает ошибкой без тела.
        runCatching { grpc.cloudStub().listTrash(ListTrashRequest.getDefaultInstance()) }
        assertEquals(ServerConnectionState.ONLINE, connection.state.value)

        server.shutdownNow().awaitTermination()
        connection.serverChanged()
        runCatching { grpc.publicIdentityStub().logout(LogoutRequest.getDefaultInstance()) }
        assertNull(connection.state.value)
        runCatching { grpc.filesStub("fixed").getUploadSession(UploadSessionIdRequest.getDefaultInstance()) }
        assertEquals(ServerConnectionState.SERVER_UNAVAILABLE, connection.state.value)
    }

    @Test
    fun `shutdown does not report its own closed calls as an unavailable server`() = runBlocking {
        val call = async(Dispatchers.IO) {
            runCatching { grpc.cloudStub().addFavorite(AddFavoriteRequest.getDefaultInstance()) }.exceptionOrNull()
        }
        hungCall.await()
        grpc.shutdown()

        assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(call.await()).code)
        assertNull(connection.state.value)
    }

    private fun assertDefault(method: String) =
        assertTrue("$method ${deadlines[method]}", deadlines.getValue(method) in 25..30)

    private fun assertLong(method: String) =
        assertTrue("$method ${deadlines[method]}", deadlines.getValue(method) in 110..120)
}
