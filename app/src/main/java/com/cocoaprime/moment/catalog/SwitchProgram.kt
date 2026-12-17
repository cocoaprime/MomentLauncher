package com.cocoaprime.moment.catalog

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Eden's extracted ExeFS NSP path. Ordinary encrypted NCA sets cannot prove a base game here. */
internal object SwitchProgram {
    private data class Part(val start: Long, val length: Long)

    fun matches(header: ByteArray, size: Long?, read: ReadBlock): Boolean {
        if (size == null || header.size < 16 || header.ascii(0, 4) != "PFS0") return false
        val head = header.little()
        val count = head.getInt(4)
        val strings = head.getInt(8)
        if (count !in 2..64 || strings !in 1..8192) return false
        val length = count * 24 + strings
        val base = 16L + length
        if (base >= size) return false
        val table = read(16, length)
        if (table.size != length) return false
        val entries = table.little()
        val parts = mutableMapOf<String, Part>()
        for (index in 0 until count) {
            val pos = index * 24
            val offset = entries.getLong(pos)
            val bytes = entries.getLong(pos + 8)
            val nameIndex = entries.getInt(pos + 16)
            if (offset < 0 || bytes <= 0 || offset > size - base - bytes || nameIndex !in 0 until strings)
                return false
            val start = count * 24 + nameIndex
            val end = (start until minOf(start + 65, length)).firstOrNull { table[it] == 0.toByte() } ?: return false
            val name = table.ascii(start, end - start)
            if (name !in modules || name in parts) return false
            val absolute = base + offset
            if (parts.values.any { absolute < it.start + it.length && it.start < absolute + bytes }) return false
            parts[name] = Part(absolute, bytes)
        }
        val main = parts["main"] ?: return false
        val meta = parts["main.npdm"] ?: return false
        if (main.length <= 256 || meta.length !in 128..65536) return false
        val program = read(main.start, 256)
        if (program.size != 256 || program.ascii(0, 4) != "NSO0") return false
        val nso = program.little()
        val text = nso.getInt(16)
        val code = if (nso.getInt(12) and 1 == 0) nso.getInt(24) else nso.getInt(96)
        if (text < 256 || code <= 0 || text.toLong() + code > main.length) return false
        val data = read(meta.start, meta.length.toInt())
        if (data.size.toLong() != meta.length || data.ascii(0, 4) != "META") return false
        val npdm = data.little()
        val aci = npdm.getInt(112)
        val aciSize = npdm.getInt(116)
        val acid = npdm.getInt(120)
        val acidSize = npdm.getInt(124)
        if (aciSize < 64 || acidSize < 576 || aci !in 128..data.size - aciSize ||
            acid !in 128..data.size - acidSize || aci < acid + acidSize && acid < aci + aciSize) return false
        val title = npdm.getLong(aci + 16)
        return data.ascii(aci, 4) == "ACI0" && data.ascii(acid + 512, 4) == "ACID" &&
            title ushr 56 == 1L && title and 0xfffL == 0L
    }

    private val modules = setOf("main", "main.npdm", "rtld", "sdk", "romfs", "control.nacp", "icon.jpg") +
        (0..9).map { "subsdk$it" }

    private fun ByteArray.ascii(start: Int, count: Int) = String(this, start, count, Charsets.US_ASCII)
    private fun ByteArray.little() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
}
