package com.cocoaprime.moment.catalog

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.max

/** Store a bounded private preview. No image grant or original image is retained. */
internal object Artwork {
    const val MAX_STORED_BYTES = 512 * 1024
    private const val MAX_INPUT_BYTES = 10 * 1024 * 1024
    private const val EDGE = 768

    fun read(resolver: ContentResolver, uri: Uri): ByteArray {
        require(uri.scheme == "content")
        if (resolver.getType(uri)?.startsWith("image/") != true) throw LibraryProblem("Choose an image file.")
        return try {
            resolver.openInputStream(uri)?.use(::encode) ?: throw LibraryProblem("Couldn’t open this image.")
        } catch (_: java.io.IOException) {
            throw LibraryProblem("Couldn’t read this image. Choose another still image.")
        }
    }

    fun encode(input: InputStream): ByteArray {
        val compressed = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (compressed.size() + read > MAX_INPUT_BYTES) throw LibraryProblem("Choose an image under 10 MB.")
            compressed.write(buffer, 0, read)
        }
        val source = ImageDecoder.createSource(ByteBuffer.wrap(compressed.toByteArray()))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (w, h) = info.size.let { it.width to it.height }
            if (w.toLong() * h > 36_000_000L || max(w, h) > 16_384 || info.isAnimated) {
                throw LibraryProblem("Choose a smaller, still image.")
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val edge = max(w, h)
            if (edge > EDGE) decoder.setTargetSize(max(1, w * EDGE / edge), max(1, h * EDGE / edge))
        }
        return try {
            val result = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 86, result))
            if (result.size() > MAX_STORED_BYTES) throw LibraryProblem("Choose a smaller image.")
            result.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}

internal enum class CoverSize(val sample: Int) { THUMBNAIL(4), PREVIEW(2), FULL(1) }

/** Version is monotonically increasing even when a cover is removed and replaced. */
internal class CoverCache(
    private val database: GameDatabase,
    private val linkedImage: ((GameLink, LocalGame) -> ByteArray?)? = null,
) {
    private data class Key(val id: Long, val version: Long, val size: CoverSize)
    private val budget = minOf(12L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 12).toInt()
    private val cache = object : LruCache<Key, Bitmap>(budget) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }

    // A visible companion may still own an image. Drop references, never recycle it.
    fun trim() = cache.evictAll()

    /** Memory only. Never retain remote images or substitute an old local revision. */
    fun cached(game: LocalGame, size: CoverSize): Bitmap? =
        if (game.artVersion == 0L) null else cache.get(Key(game.id, game.artVersion, size))

    fun load(game: LocalGame, size: CoverSize, link: GameLink? = null): Bitmap? {
        if (game.artVersion == 0L) {
            // No remote pixels in the local LRU. Unlink, eviction and sign-out must take effect.
            val bytes = link?.let { linkedImage?.invoke(it, game) } ?: return null
            return decode(bytes, size)
        }
        val key = Key(game.id, game.artVersion, size)
        cache.get(key)?.let { return it }
        val bytes = database.readableDatabase.rawQuery(
            "SELECT artwork FROM game WHERE id = ? AND art_version = ?",
            arrayOf(game.id.toString(), game.artVersion.toString()),
        ).use { if (it.moveToFirst()) it.getBlob(0) else null } ?: return null
        return decode(bytes, size)?.also { cache.put(key, it) }
    }

    private fun decode(bytes: ByteArray, size: CoverSize): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = size.sample
            // Opaque grid previews need half the pixel storage. Keep full colour for the settled companion.
            if (size == CoverSize.PREVIEW) inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
