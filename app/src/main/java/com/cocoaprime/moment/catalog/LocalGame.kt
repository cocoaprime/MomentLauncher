package com.cocoaprime.moment.catalog

import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale

/** The catalogue ID is independent of both document identity and display name. */
data class LocalGame(
    val name: String,
    val uri: Uri,
    val id: Long = 0,
    val childUri: Uri? = null,
    val missing: Boolean = false,
    val customTitle: String = "",
    val description: String = "",
    val artVersion: Long = 0,
    val platform: GamePlatform = GamePlatform.GAMECUBE,
    val download: InstalledCopy? = null,
) {
    val key get() = "game:$id"
    val folderOnly get() = childUri == uri
    val title get() = customTitle.ifBlank { name.substringBeforeLast('.').ifBlank { name } }
    val heading get() = customTitle.ifBlank { name }

    companion object {
        const val TITLE_LIMIT = 120
        const val DESCRIPTION_LIMIT = 600
    }
}

/** Ownership survives unlink and sign-out. A user-picked document never has this marker. */
@ConsistentCopyVisibility
data class InstalledCopy internal constructor(
    val ticket: String, val owner: String, val romId: Long, val size: Long, val sha1: String,
)

data class GameFolder(
    val tree: Uri,
    val name: String,
    val matched: Int,
    val skipped: Int,
    val unavailable: Boolean = false,
    val scannedAt: Long = 0,
    val reviewCount: Int = 0,
    val review: List<String> = emptyList(),
)

data class Library(
    val games: List<LocalGame> = emptyList(),
    val folder: GameFolder? = null,
    val links: List<GameLink> = emptyList(),
) {
    val byKey = games.associateBy { it.key }
    val downloads = games.mapNotNull { game -> game.download?.let { (it.owner to it.romId) to game } }.toMap()
    val byRemote = links.associateBy { it.owner to it.romId }
    val byInstallation = links.associateBy { it.owner to it.gameId }
}

data class GameSelection(val library: Library, val game: LocalGame, val alreadyPresent: Boolean = false)

class LibraryProblem(val explanation: String) : Exception(explanation)

/** Storage IDs are stable across upgrades. Candidate formats require separate content checks. */
enum class GamePlatform(
    val id: String, val label: String, val short: String, val slug: String,
    val formats: Set<String>, vararg val aliases: String,
) {
    GAMECUBE("gamecube", "GameCube", "GC", "ngc", setOf("rvz", "iso", "gcm", "gcz", "ciso"), "nintendo gamecube"),
    DS("nds", "Nintendo DS", "DS", "nds", setOf("nds")),
    THREE_DS("3ds", "Nintendo 3DS", "3DS", "3ds", setOf("3ds", "cci", "cxi", "app"), "n3ds"),
    PSP("psp", "PlayStation Portable", "PSP", "psp", setOf("iso", "cso", "chd", "pbp")),
    PSX("psx", "PlayStation", "PSX", "psx", setOf("chd", "cue", "m3u", "pbp", "iso"), "ps1", "psone"),
    GB("gb", "Game Boy", "GB", "gb", setOf("gb"), "gameboy"),
    GBC("gbc", "Game Boy Color", "GBC", "gbc", setOf("gbc"), "gameboycolor"),
    GBA("gba", "Game Boy Advance", "GBA", "gba", setOf("gba"), "gameboyadvance"),
    PS2("ps2", "PlayStation 2", "PS2", "ps2", setOf("iso"), "playstation2"),
    SWITCH("switch", "Nintendo Switch", "Switch", "switch", setOf("nsp", "xci", "nsz", "xcz"), "ns"),
    WIIU("wiiu", "Wii U", "Wii U", "wiiu", setOf("wua"), "nintendo wii u"),
    SNES("snes", "Super Nintendo", "SNES", "snes", setOf("sfc", "smc"), "super nintendo entertainment system", "super famicom", "sfc"),
    N64("n64", "Nintendo 64", "N64", "n64", setOf("z64", "v64", "n64")),
    SMS("sms", "Sega Master System", "SMS", "sms", setOf("sms"), "master system", "mastersystem"),
    NES("nes", "Nintendo Entertainment System", "NES", "nes", setOf("nes"), "famicom"),
    GENESIS("genesis", "Sega Mega Drive", "Genesis", "genesis", setOf("md", "gen"), "mega drive", "megadrive", "sega genesis", "md"),
    GG("gg", "Game Gear", "GG", "gamegear", setOf("gg"), "sega game gear");

    val accepted get() = when (this) {
        SWITCH -> "experimental extracted ExeFS .nsp only"
        PSX -> "CUE with MODE2/2352 data and optional audio BINs, or a matching M3U"
        THREE_DS -> "decrypted .3ds, .cci or .cxi"
        PSP -> ".iso or .cso (v1)"
        GAMECUBE -> ".rvz, .iso, .gcm or .gcz"
        else -> formats.joinToString { ".$it" }
    }

    fun supports(name: String): Boolean = when (this) {
        GAMECUBE -> GameCubeFileSupport.supports(name)
        PSX -> name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("cue", "m3u")
        THREE_DS -> name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("3ds", "cci", "cxi")
        PSP -> name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("iso", "cso")
        SWITCH -> name.endsWith(".nsp", ignoreCase = true)
        DS -> name.endsWith(".nds", ignoreCase = true)
        else -> name.substringAfterLast('.', "").lowercase(Locale.ROOT) in formats
    }

    companion object {
        fun fromId(value: String?) = entries.find { it.id == value }
        fun fromSlug(value: String) = entries.find { it.slug == value }
        private val hints = entries.flatMap { platform ->
            (platform.aliases.toList() + listOf(platform.short, platform.id, platform.label, platform.slug))
                .map { it.lowercase(Locale.ROOT) to platform }
        }.toMap()
        fun hint(component: String) = hints[component.lowercase(Locale.ROOT)]
    }
}

object GameCubeFileSupport {
    fun supports(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext != "ciso" && ext in GamePlatform.GAMECUBE.formats
    }
}

/** A provider's opaque ID can occur in both an individual picker URI and a tree URI. */
internal fun documentKey(uri: Uri): String {
    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
    val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
    return if (id == null) "uri:$uri" else "doc:${uri.encodedAuthority}/${Uri.encode(id)}"
}
