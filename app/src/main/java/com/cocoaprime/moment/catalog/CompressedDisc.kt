package com.cocoaprime.moment.catalog

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Inspect only the blocks needed for disc identification. No extraction or writes. */
internal object CompressedDisc {
    private fun inflate(bytes: ByteArray, length: Int, raw: Boolean): ByteArray? {
        val inflater = Inflater(raw)
        return try {
            inflater.setInput(bytes)
            val data = ByteArray(length)
            data.takeIf { inflater.inflate(it) == length && inflater.finished() }
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }

    /** PPSSPP v2.0 CISO v1, one 2048-byte sector per frame. Verify the embedded
     * ISO instead of trusting CISO (also used for other, incompatible layouts). */
    fun portable(bytes: ByteArray, size: Long?, read: ReadBlock, isPsp: (Long, ReadBlock) -> Boolean): Boolean {
        val b = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        val length = b.getLong(8)
        val shift = bytes[21].toInt()
        if (b.getInt(0) != 0x4f534943 || bytes[20].toInt() != 1 || b.getInt(16) != 2048 ||
            length !in 34816L..2_147_483_648L || length % 2048 != 0L || shift !in 0..11) return false
        val dataStart = 24 + (length / 2048 + 1) * 4
        return isPsp(length, block@{ offset, count ->
            if (offset < 0 || offset % 2048 != 0L || count !in 1..65536 || offset + count > length)
                return@block byteArrayOf()
            val result = ByteArray(count)
            val frames = (count + 2047) / 2048
            val indices = read(24 + offset / 2048 * 4, (frames + 1) * 4)
            if (indices.size != (frames + 1) * 4) return@block byteArrayOf()
            val index = ByteBuffer.wrap(indices).order(LITTLE_ENDIAN)
            fun position(i: Int) = (index.getInt(i * 4).toLong() and 0x7fffffff) shl shift
            for (i in 0 until frames) {
                val start = position(i)
                val end = position(i + 1)
                if (start < dataStart || end - start !in 1L..4096L || size != null && end > size)
                    return@block byteArrayOf()
                val frame = read(start, (end - start).toInt())
                val data = if (index.getInt(i * 4) < 0) frame else inflate(frame, 2048, true)
                if (data == null || data.size < 2048) return@block byteArrayOf()
                data.copyInto(result, i * 2048, 0, minOf(2048, count - i * 2048))
            }
            result
        })
    }

    fun gameCube(bytes: ByteArray, size: Long?, read: ReadBlock): Boolean {
        val b = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        if (bytes.size < 48 || b.getInt(0) != 0xB10BC001.toInt()) return false
        val block = b.getInt(24)
        val count = b.getInt(28)
        val total = b.getLong(8)
        val start = 32L + count * 12L
        if (block !in 2048..1048576 || count !in 2..2000000 ||
            b.getLong(16) !in ((count - 1L) * block + 1)..(count.toLong() * block) ||
            total !in 1..8_589_934_592L || size != null && start + total != size) return false
        val first = b.getLong(32)
        val length = b.getLong(40) and Long.MAX_VALUE
        if ((first and Long.MAX_VALUE) != 0L || length !in 1L..block.toLong() || length >= total) return false
        val data = read(start, length.toInt())
        val header = if (first < 0) data.takeIf { it.size == block } else inflate(data, block, false)
        val disc = ByteBuffer.wrap(header ?: return false)
        return disc.getInt(24) != 0x5D1C9EA3 && disc.getInt(28) == 0xC2339F3D.toInt()
    }
}
