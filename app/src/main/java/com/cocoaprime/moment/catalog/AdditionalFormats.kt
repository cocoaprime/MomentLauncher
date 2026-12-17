package com.cocoaprime.moment.catalog

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** All probes are bounded. Neither file extensions nor platform folders are sufficient evidence. */
internal object AdditionalFormats {
    fun n64(ext: String, magic: Int, size: Long?): Boolean {
        if (size == null || size < 4096 || size % 4 != 0L) return false
        return when (ext) {
            "z64" -> magic == 0x80371240.toInt()
            "v64" -> magic == 0x37804012
            // Some dump tools use .n64 for a native big-endian image too.
            "n64" -> magic == 0x40123780 || magic == 0x80371240.toInt()
            else -> false
        }
    }

    fun nes(header: ByteArray, size: Long?): Boolean {
        if (size == null || ByteBuffer.wrap(header).int != 0x4e45531a) return false
        val prg = header[4].toInt() and 255
        val chr = header[5].toInt() and 255
        val trainer = if (header[6].toInt() and 4 != 0) 512 else 0
        return prg > 0 && size >= 16L + trainer + 16384L * prg + 8192L * chr
    }

    fun snes(size: Long?, read: ReadBlock): Boolean {
        if (size == null || size % 1024 !in listOf(0L, 512L)) return false
        val prefix = size % 1024
        return listOf(0x7fc0, 0xffc0, 0x40ffc0).any { offset ->
            val start = prefix + offset
            if (size < start + 64) return@any false
            val bytes = read(start, 64)
            if (bytes.size != 64) return@any false
            val h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val mode = h[21].toInt() and 0xef
            val pair = h.getShort(28).toInt() xor h.getShort(30).toInt()
            mode in setOf(0x20, 0x21, 0x22, 0x23, 0x25, 0x2a) &&
                pair == -1 && h.getShort(60) < 0 && h[23].toInt() in 5..16
        }
    }

    fun sega(size: Long?, read: ReadBlock): GamePlatform? {
        if (size == null) return null
        for (end in listOf(32768L, 16384L, 8192L)) {
            if (size < end) continue
            val h = read(end - 16, 16)
            if (h.size != 16 || String(h, 0, 8, Charsets.US_ASCII) != "TMR SEGA") continue
            return when ((h[15].toInt() and 255) ushr 4) {
                3, 4 -> GamePlatform.SMS
                5, 6, 7 -> GamePlatform.GG
                else -> null
            }
        }
        return null
    }

    fun genesis(header: ByteArray, size: Long?): Boolean {
        if (size == null || size < 8192 || header.size < 512) return false
        val console = String(header, 256, 16, Charsets.US_ASCII)
        return console.startsWith("SEGA MEGA") || console.startsWith("SEGA GENESIS")
    }

    /** ZArchive v1 footer, six offset/length pairs, integrity hash, size, version and magic.
     * Require a Wii U base title in the uncompressed names table, not just a ZArchive extension. */
    fun validFooter(footer: ByteArray, size: Long): Boolean {
        if (size <= 144 || footer.size != 144) return false
        val end = size - 144
        val h = ByteBuffer.wrap(footer)
        if (h.getLong(128) != size || h.getInt(136) != 0x61bf3a01 || h.getInt(140) != 0x169f52d6) return false
        for (i in 0..5) {
            val offset = h.getLong(i * 16)
            val length = h.getLong(i * 16 + 8)
            if (offset !in 0..end || length !in 0..end - offset || i < 4 && length == 0L) return false
        }
        return true
    }

    fun wiiU(size: Long?, read: ReadBlock): Boolean {
        if (size == null || size <= 144) return false
        val footer = read(size - 144, 144)
        if (!validFooter(footer, size)) return false
        val h = ByteBuffer.wrap(footer)
        val count = minOf(h.getLong(40), 65536L).toInt()
        val names = read(h.getLong(32), count)
        return names.size == count && Regex("00050000[0-9a-fA-F]{8}_v[0-9]+").containsMatchIn(
            String(names, Charsets.ISO_8859_1))
    }
}
