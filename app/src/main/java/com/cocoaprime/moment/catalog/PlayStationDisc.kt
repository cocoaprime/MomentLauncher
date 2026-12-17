package com.cocoaprime.moment.catalog

/** Deliberately small SwanStation subset. Resolve names only in the same
 * directory and prove each raw XA data track contains a PSX boot file. */
internal object PlayStationDisc {
    private val fileLine = Regex("""(?i)FILE\s+"([^"]+)"\s+BINARY""")
    private val trackLine = Regex("""(?i)TRACK\s+01\s+MODE2/2352""")
    private val audioTrack = Regex("""(?i)TRACK\s+([0-9]{2})\s+AUDIO""")
    private val pregap = Regex("""(?i)INDEX\s+00\s+00:00:00""")
    private val audioStart = Regex("""(?i)INDEX\s+01\s+([0-9]{2}):([0-5][0-9]):([0-9]{2})""")
    const val MAX_COMPANIONS = 64
    private val startLine = Regex("""(?i)INDEX\s+01\s+00:00:00""")

    private fun safe(name: String, ext: String) =
        name.length in 5..240 && name.endsWith(".$ext", true) &&
            !name.startsWith('.') && !Discovery.ignore(name, false) &&
            name.all { it.isLetterOrDigit() || it in " ._()-+,!&'[]" }

    fun companions(entry: String, read: (String, Long, Int) -> ByteArray?): List<String>? {
        fun lines(name: String): List<String>? {
            val data = read(name, 0, 65537) ?: return null
            if (data.size > 65536 || data.any { it == 0.toByte() }) return null
            return data.toString(Charsets.UTF_8).removePrefix("\uFEFF").lineSequence()
                .map { it.trim() }.filter { it.isNotBlank() && !it.startsWith('#') }.toList()
        }
        val result = mutableSetOf<String>()
        val cues = if (entry.endsWith(".m3u", true)) {
            val entries = lines(entry) ?: return null
            if (entries.size !in 1..8 || entries.distinct().size != entries.size) return null
            result.addAll(entries)
            entries
        } else listOf(entry)
        for (cue in cues) {
            if (!safe(cue, "cue")) return null
            val spec = lines(cue) ?: return null
            if (spec.size < 3 || !trackLine.matches(spec[1]) || !startLine.matches(spec[2])) return null
            val bin = fileLine.matchEntire(spec.first())?.groupValues?.get(1) ?: return null
            if (!safe(bin, "bin") || !result.add(bin)) return null
            if (Discovery.isoSystem(null) { offset, size ->
                    userData(offset, size) { at, bytes -> read(bin, at, bytes) ?: byteArrayOf() }
                } != GamePlatform.PSX) return null
            // Redump-style separate audio tracks. Each must name its own sibling and
            // actually contain a full sector at INDEX 01 after its INDEX 00 pregap.
            var cursor = 3
            var number = 2
            while (cursor < spec.size) {
                if (cursor + 4 > spec.size || result.size >= MAX_COMPANIONS) return null
                val name = fileLine.matchEntire(spec[cursor])?.groupValues?.get(1) ?: return null
                if (!safe(name, "bin") || !result.add(name)) return null
                val track = audioTrack.matchEntire(spec[cursor + 1]) ?: return null
                if (track.groupValues[1].toInt() != number || !pregap.matches(spec[cursor + 2])) return null
                val index = audioStart.matchEntire(spec[cursor + 3])?.groupValues ?: return null
                val frames = index[3].toLong()
                if (frames >= 75) return null
                val sector = (index[1].toLong() * 60 + index[2].toLong()) * 75 + frames
                if (read(name, sector * 2352L, 2352)?.size != 2352) return null
                cursor += 4
                number++
            }
        }
        return result.toList().takeIf { it.size <= MAX_COMPANIONS }
    }

    private fun userData(offset: Long, size: Int, read: ReadBlock): ByteArray {
        if (offset !in 0..900_000_000L || offset % 2048 != 0L || size !in 1..65536) return byteArrayOf()
        val sectors = (size + 2047) / 2048
        val data = read(offset / 2048 * 2352, sectors * 2352)
        if (data.size != sectors * 2352) return byteArrayOf()
        val result = ByteArray(size)
        repeat(sectors) { i ->
            val at = i * 2352
            if (data[at].toInt() != 0 || (1..10).any { data[at + it].toInt() != -1 } ||
                data[at + 11].toInt() != 0 || data[at + 15].toInt() != 2 ||
                data[at + 18].toInt() and 0x20 != 0) return byteArrayOf()
            val start = at + 24
            data.copyInto(result, i * 2048, start, start + minOf(2048, size - i * 2048))
        }
        return result
    }
}
