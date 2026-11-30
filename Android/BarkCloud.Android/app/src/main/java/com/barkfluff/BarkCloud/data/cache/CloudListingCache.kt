package com.barkfluff.BarkCloud.data.cache

import coil3.disk.DiskCache
import com.google.protobuf.MessageLite
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString
import java.io.IOException

/** Last successful pages of personal cloud listings, isolated by server and sign-in session. */
class CloudListingCache(
    private val disk: DiskCache,
    private val currentScope: () -> CacheScope?,
    private val hasNetwork: () -> Boolean,
) {
    internal suspend fun <T : MessageLite> read(
        request: MessageLite,
        parse: (ByteArray) -> T,
        fetch: suspend () -> T,
    ): T {
        val scope = withContext(Dispatchers.IO) { currentScope() }
            ?: return withContext(Dispatchers.IO) { fetch() }
        val key = FileCacheKey(
            scope, request.javaClass.simpleName, request.toByteArray().toByteString().sha256().hex(),
            CacheCategory.PREVIEW,
        ).storageKey
        try {
            if (!hasNetwork()) throw Status.UNAVAILABLE.asRuntimeException()
            val response = withContext(Dispatchers.IO) { fetch() }
            withContext(Dispatchers.IO) {
                if (currentScope() == scope) {
                    try {
                        disk.openEditor(key)?.let { editor ->
                            try {
                                disk.fileSystem.write(editor.metadata) {}
                                disk.fileSystem.write(editor.data) { write(response.toByteArray()) }
                                editor.commit()
                            } catch (error: IOException) {
                                editor.abort()
                                throw error
                            }
                        }
                    } catch (_: IOException) {
                        // A cache write failure must not drop the live response.
                    }
                }
            }
            return response
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (Status.fromThrowable(error).code !in transientStatuses) throw error
            val cached = withContext(Dispatchers.IO) {
                try {
                    disk.openSnapshot(key)?.use { snapshot ->
                        disk.fileSystem.read(snapshot.data) { parse(readByteArray()) }
                    }
                } catch (_: IOException) {
                    null
                }
            }
            return cached?.takeIf { currentScope() == scope } ?: throw error
        }
    }

    private companion object {
        val transientStatuses = setOf(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED)
    }
}

internal suspend fun <T : MessageLite> CloudListingCache?.readPage(
    request: MessageLite,
    parse: (ByteArray) -> T,
    fetch: suspend () -> T,
): T = if (this == null) fetch() else read(request, parse, fetch)
