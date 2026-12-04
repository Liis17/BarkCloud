package com.barkfluff.BarkCloud.data.cache

import coil3.disk.DiskCache
import com.google.protobuf.MessageLite
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Last successful pages of personal cloud listings, isolated by server and sign-in session. */
class CloudListingCache(
    private val disk: DiskCache,
    private val currentScope: () -> CacheScope?,
    private val hasNetwork: () -> Boolean,
) {
    private val cacheLock = Mutex()
    private val generation = AtomicLong()

    internal suspend fun <T : MessageLite> read(
        request: MessageLite,
        parse: (ByteArray) -> T,
        fetch: suspend () -> T,
    ): T {
        val operationGeneration = generation.get()
        val scope = withContext(Dispatchers.IO) { currentScope() }
            ?: return withContext(Dispatchers.IO) { fetch() }
        val key = FileCacheKey(
            scope, request.javaClass.simpleName, request.toByteArray().toByteString().sha256().hex(),
            CacheCategory.PREVIEW,
        ).storageKey
        try {
            if (!hasNetwork()) throw Status.UNAVAILABLE.asRuntimeException()
            val response = withContext(Dispatchers.IO) { fetch() }
            cacheLock.withLock {
                withContext(Dispatchers.IO) {
                    if (generation.get() == operationGeneration && currentScope() == scope) {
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
            }
            return response
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (Status.fromThrowable(error).code !in transientStatuses) throw error
            val cached = cacheLock.withLock {
                withContext(Dispatchers.IO) {
                    if (generation.get() != operationGeneration || currentScope() != scope) {
                        null
                    } else {
                        try {
                            disk.openSnapshot(key)?.use { snapshot ->
                                disk.fileSystem.read(snapshot.data) { parse(readByteArray()) }
                            }?.takeIf {
                                generation.get() == operationGeneration && currentScope() == scope
                            }
                        } catch (_: IOException) {
                            null
                        }
                    }
                }
            }
            return cached ?: throw error
        }
    }

    /** Removes listing pages after a confirmed cloud mutation and fences in-flight reads. */
    suspend fun invalidate() {
        generation.incrementAndGet()
        withContext(NonCancellable) {
            cacheLock.withLock {
                withContext(Dispatchers.IO) { disk.clear() }
            }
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
