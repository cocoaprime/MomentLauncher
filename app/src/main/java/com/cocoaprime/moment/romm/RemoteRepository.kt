package com.cocoaprime.moment.romm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.cocoaprime.moment.catalog.Artwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Per-account data path. Never use credentials from another view or from a server response. */
internal class RemoteRepository(
    val account: ServerAccount,
    private val cache: RemoteCache,
    private val client: CatalogueClient = CatalogueClient(),
    private val images: RommHttp = RommHttp(),
    private val storedCover: (RemoteGame) -> ByteArray? = { null },
    private val onCover: (RemoteGame, ByteArray) -> Unit = { _, _ -> },
) {
    private val owner = account.key
    private val previews = object : LruCache<CoverRef, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: CoverRef, value: Bitmap) = value.allocationByteCount
    }
    // Bound simultaneous image reads and coalesce the two windows' requests for the same image.
    private val readers = Array(3) { Mutex() }

    fun restore(): RemoteSnapshot = storage {
        cache.activate(owner)
        cache.read(account)
    }

    suspend fun refresh(report: suspend (PageProgress) -> Unit): RemoteSnapshot {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        storage { cache.mark(owner, Problem.INTERRUPTED) }
        try {
            val next = client.fetch(account, report)
            caller.ensureActive()
            storage { cache.replace(next) { caller.ensureActive() } }
            return next
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            caller.ensureActive()
            val problem = error.asProblem()
            storage { cache.mark(owner, problem) }
            throw ConnectionIssue(problem)
        }
    }

    suspend fun manifest(game: RemoteGame) = client.folderManifest(account, game)

    suspend fun changed(snapshot: RemoteSnapshot) = client.changed(account, snapshot)

    suspend fun details(current: RemoteGame): RemoteGame = client.details(account, current)

    fun cachedImage(game: RemoteGame): Bitmap? =
        if (game.identity.owner == owner) game.cover?.let { previews.get(it.variant(false)) } else null

    // Large companions and small covers share the disk entry, never the decoded size.
    private fun decode(bytes: ByteArray, large: Boolean): Bitmap? {
        if (large) return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        options.inJustDecodeBounds = false
        if (maxOf(options.outWidth, options.outHeight) > 512) options.inSampleSize = 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    suspend fun image(game: RemoteGame, allowNetwork: Boolean, large: Boolean = false): Bitmap? {
        if (game.identity.owner != owner) return null
        val ref = game.cover ?: return null
        val key = ref.variant(large)
        previews.get(key)?.let { return it }
        return readers[Math.floorMod(ref.hashCode(), readers.size)].withLock {
            currentCoroutineContext().ensureActive()
            previews.get(key)?.let { return@withLock it }
            val stored = storage { cache.image(owner, ref) } ?: runCatching { storedCover(game) }.getOrNull()
            val saved = stored?.let { decode(it, large) }
            if (saved != null && (!large || !allowNetwork)) {
                if (!large) previews.put(key, saved)
                return@withLock saved
            }
            if (!allowNetwork) return@withLock null
            val bytes = try {
                val raw = images.artwork(account.login, ref, large)
                currentCoroutineContext().ensureActive()
                Artwork.encode(raw.inputStream())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock saved ?: throw e
            }
            currentCoroutineContext().ensureActive()
            storage { cache.saveImage(owner, ref, bytes) }
            onCover(game, bytes)
            decode(bytes, large)?.also { previews.put(key, it) }
        }
    }

    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (issue: ConnectionIssue) {
        throw issue
    } catch (_: Exception) {
        throw ConnectionIssue(Problem.CACHE)
    }
}
