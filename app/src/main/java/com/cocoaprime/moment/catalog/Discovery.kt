package com.cocoaprime.moment.catalog

import com.cocoaprime.moment.catalog.GamePlatform.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

internal typealias ReadBlock = (offset: Long, length: Int) -> ByteArray

/** Recognition is independent of an emulator being installed or able to launch a format. */
internal object Discovery {
    val candidates = GamePlatform.entries.flatMap { it.formats }.toSet() + setOf("zip", "7z", "cia")
    private val ignored = setOf("bios", "firmware", "keys", "saves", "save", "savestates", "save states",
        "downloaded_media", "screenshots", "artwork", "covers", "cache", "temp", "tmp", "partial", "updates", "update", "dlc",
        "patches", "system", "nand", "cheats", "textures", "android", "thumbnails", "retroarch-core-options")
    private val extra = Regex("""(?i)(^|[\s_.(\[\-])(dlc|updates?|firmware|bios|patch|demo utility|installer)(?=$|[\s_.)\]\-])""")

    fun ignore(name: String, directory: Boolean): Boolean =
        (directory && name.startsWith("Moment-") && name.endsWith(".partial")) ||
            name.startsWith('.') || name.lowercase(Locale.ROOT) in ignored || extra.containsMatchIn(name) ||
            (!directory && name.substringBeforeLast('.').substringAfterLast('.').lowercase(Locale.ROOT) in
                setOf("part", "partial", "tmp", "crdownload", "download"))

    data class Finding(val platform: GamePlatform? = null, val issue: String? = null)

    fun inspect(name: String, hint: GamePlatform?, size: Long?, read: ReadBlock): Finding {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        fun review(message: String) = Finding(issue = message)
        if (ext in setOf("zip", "7z")) return review("Archive not opened. Use a verified single game.")
        if (ext in setOf("cia", "app", "nsz", "xcz", "xci"))
            return review("Base game and installation requirements unverified.")
        if (ext in setOf("ciso", "pbp", "chd"))
            return review("Container needs independent platform verification.")
        if (size != null && size <= 0) return review("Empty file.")
        val bytes = read(0, 512)
        val b = ByteBuffer.wrap(bytes)
        if (bytes.size < 32) return review("Truncated header.")
        val platform = when (ext) {
            "z64", "v64", "n64" -> if (AdditionalFormats.n64(ext, b.int, size)) N64
                else return review("Invalid Nintendo 64 image or byte order.")
            "sfc", "smc" -> if (AdditionalFormats.snes(size, read)) SNES
                else return review("Cannot verify the SNES header and checksum pair.")
            "sms", "gg" -> AdditionalFormats.sega(size, read)
                ?: return review("No supported Sega cartridge header.")
            "gen", "md" -> if (AdditionalFormats.genesis(bytes, size)) GENESIS
                else return review("Cannot verify a Mega Drive cartridge.")
            "nes" -> if (AdditionalFormats.nes(bytes, size)) NES else return review("Invalid iNES cartridge.")
            "wua" -> if (AdditionalFormats.wiiU(size, read)) WIIU
                else return review("Cannot verify a Wii U base game in this WUA archive.")
            "nsp" -> if (SwitchProgram.matches(bytes, size, read)) SWITCH
                else return review("Cannot verify a standalone Switch program. Only extracted ExeFS NSP is recognised.")
            "rvz" -> {
                if (bytes.size < 294 || b.getInt(0) != 0x52565a01) return review("Invalid RVZ header.")
                if (b.getInt(72) == 2 || b.getInt(112) == 0x5D1C9EA3) return review("Wii disc outside supported systems.")
                val length = b.getInt(12)
                val sha = MessageDigest.getInstance("SHA-1")
                if (b.getInt(72) != 1 || b.getInt(116) != 0xC2339F3D.toInt() ||
                    length !in 213..220 || b.getLong(36) <= 0 || b.getLong(44) <= 72 + length ||
                    size != null && b.getLong(44) != size ||
                    !sha.digest(bytes.copyOfRange(0, 52)).contentEquals(bytes.copyOfRange(52, 72)) ||
                    !sha.digest(bytes.copyOfRange(72, 72 + length)).contentEquals(bytes.copyOfRange(16, 36)))
                    return review("RVZ disc header or size mismatch.")
                GAMECUBE
            }
            "cso" -> if (CompressedDisc.portable(bytes, size, read) { length, reader ->
                isoSystem(length, reader) == PSP
            }) PSP else return review("Requires a PSP CSO v1 with 2048-byte blocks.")
            "gcz" -> if (CompressedDisc.gameCube(bytes, size, read)) GAMECUBE
                else return review("Cannot confirm a GameCube GCZ disc.")
            "gcm", "iso" -> when {
                b.getInt(24) == 0x5D1C9EA3 -> return review("Wii disc outside supported systems.")
                b.getInt(28) == 0xC2339F3D.toInt() && (size == null || size > 0x2440) -> GAMECUBE
                ext == "iso" -> isoSystem(size, read) ?: return review("No unique disc boot identifier.")
                else -> return review("Invalid GameCube image.")
            }
            "nds" -> {
                if (bytes.size < 352 || size != null && size < 512) return review("Truncated DS image.")
                b.order(ByteOrder.LITTLE_ENDIAN)
                if (crc(bytes, 350) != (b.getShort(350).toInt() and 65535) ||
                    b.getShort(348).toInt() and 65535 != 0xCF56 ||
                    !listOf(32, 48).all {
                        val start = b.getInt(it).toLong()
                        val count = b.getInt(it + 12).toLong()
                        start >= 512 && count > 0 && (size == null || start + count <= size)
                    }) return review("Invalid DS program header.")
                DS
            }
            "gb", "gbc" -> {
                if (bytes.size < 336 || size != null && size < 32768 || b.getInt(260) != 0xCEED6666.toInt() ||
                    (308..332).fold(0) { x, i -> x - bytes[i] - 1 }.toByte() != bytes[333])
                    return review("Invalid Game Boy header.")
                if (bytes[323].toInt() and 255 in setOf(128, 192)) GBC else GB
            }
            "gba" -> {
                if (bytes.size < 192 || size != null && size < 512 || b.getInt(4) != 0x24ffae51 ||
                    bytes[178].toInt() and 255 != 0x96 ||
                    (160..188).fold(-25) { x, i -> x - bytes[i] }.toByte() != bytes[189])
                    return review("Invalid GBA header.")
                GBA
            }
            "3ds", "cci", "cxi" -> {
                if (bytes.size < 512) return review("Truncated 3DS image.")
                val header = when {
                    b.getInt(256) == 0x4e435344 && ext != "cxi" -> {
                        val position = b.order(ByteOrder.LITTLE_ENDIAN).getInt(288).toLong() * 512
                        if (position !in 512..0x1000000L) return review("Invalid cartridge partition.")
                        read(position, 512)
                    }
                    ext == "cxi" -> bytes
                    else -> return review("Unknown 3DS image type.")
                }
                if (header.size < 512 || ByteBuffer.wrap(header).getInt(256) != 0x4e434348 ||
                    header[397].toInt() and 2 == 0 || header[399].toInt() and 4 == 0 ||
                    ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(284) != 0x00040000)
                    return review("Requires a decrypted 3DS base application.")
                THREE_DS
            }
            else -> return review("Unverified game format.")
        }
        if (platform == PSX) return review("Use a supported PlayStation CUE with a raw MODE2/2352 track.")
        if (ext !in platform.formats || hint != null && hint != platform)
            return review("Header identifies ${platform.label}. Check the extension and folder.")
        return Finding(platform)
    }

    private fun crc(data: ByteArray, length: Int): Int {
        var value = 0xffff
        for (i in 0 until length) {
            value = value xor (data[i].toInt() and 255)
            repeat(8) { value = (value ushr 1) xor if (value and 1 != 0) 0xa001 else 0 }
        }
        return value
    }

    /** ISO 9660 primary descriptor and bounded root directory. Never search arbitrary payload strings. */
    internal fun isoSystem(size: Long?, read: ReadBlock): GamePlatform? {
        val pvd = read(32768, 2048)
        if (pvd.size != 2048 || pvd[0].toInt() != 1 || String(pvd, 1, 5, Charsets.US_ASCII) != "CD001") return null
        fun extent(data: ByteArray, at: Int, limit: Int): ByteArray? {
            val view = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val start = view.getInt(at + 2).toLong() * 2048
            val length = view.getInt(at + 10)
            if (start < 32768 || length !in 1..limit || size != null && start + length > size) return null
            return read(start, length).takeIf { it.size == length }
        }
        val root = extent(pvd, 156, 65536) ?: return null
        val evidence = mutableSetOf<GamePlatform>()
        var pos = 0
        var bootRead = false
        while (pos < root.size) {
            val length = root[pos].toInt() and 255
            if (length == 0) { pos += 2048 - pos % 2048; continue }
            if (length < 34 || pos + length > root.size) return null
            val count = root[pos + 32].toInt() and 255
            if (count > length - 33) return null
            val name = String(root, pos + 33, count, Charsets.US_ASCII).substringBefore(';').uppercase(Locale.ROOT)
            if (name == "PSP_GAME" && root[pos + 25].toInt() and 2 != 0) evidence.add(PSP)
            if (name == "SYSTEM.CNF") {
                if (bootRead) return null
                bootRead = true
                val config = String(extent(root, pos, 8192) ?: return null, Charsets.US_ASCII)
                if (Regex("""(?im)^\s*BOOT2\s*=\s*cdrom0:""").containsMatchIn(config)) evidence.add(PS2)
                if (Regex("""(?im)^\s*BOOT\s*=\s*cdrom:""").containsMatchIn(config)) evidence.add(PSX)
            }
            pos += length
        }
        return evidence.singleOrNull()
    }
}
