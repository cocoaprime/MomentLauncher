package com.cocoaprime.moment.romm

import java.net.URI
import java.net.URL

/** ROM numbers only have meaning in the context of this server and user. */
internal data class RemoteId(val owner: String, val number: Long) {
    init { require(owner.isNotBlank() && number > 0) }
}

internal data class RemotePlatform(val id: Long, val slug: String, val name: String)

internal data class RemoteGame(
    val identity: RemoteId,
    val platform: RemotePlatform,
    val title: String,
    val filename: String,
    val summary: String,
    val size: Long?,
    val cover: CoverRef?,
    val facts: String,
    val fileSha1: String? = null,
) {
    val id get() = identity.number
    val key get() = "rom:$id"
}

internal data class RemoteSnapshot(
    val owner: String,
    val games: List<RemoteGame> = emptyList(),
    val platforms: Int = 0,
    val syncedAt: Long = 0,
    val issue: Problem? = null,
    val newestUpdate: java.time.Instant? = null,
) {
    val byId = games.associateBy { it.id }
    val systems = games.map { it.platform }.distinctBy { it.id }.sortedWith(
        compareBy<RemotePlatform, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id },
    )
}

/**
 * Keep a validated relative reference, never the private origin. This RoMM instance
 * serves thumbnails without credentials. Do not treat a server-supplied URL as an API route.
 */
internal class CoverRef private constructor(val relative: String) {
    fun url(address: ServerAddress) = URL(address.base + relative)

    /** Same validated account-relative asset, including its cache version. */
    fun variant(large: Boolean) = CoverRef(if (large) relative.replace("/cover/small.", "/cover/big.")
        else relative.replace("/cover/big.", "/cover/small."))
    override fun equals(other: Any?) = other is CoverRef && other.relative == relative
    override fun hashCode() = relative.hashCode()
    override fun toString() = "CoverRef(redacted)"

    companion object {
        private val pattern = Regex(
            """assets/romm/resources/roms/([1-9][0-9]*)/([1-9][0-9]*)/cover/(?:small|big)\.(png|jpg|jpeg|webp)(\?(?:[A-Za-z0-9_=:.+-]|%20){1,100})?""",
        )

        fun parse(address: ServerAddress, platform: Long, rom: Long, raw: String?): CoverRef? {
            if (raw.isNullOrBlank() || raw.length > 900 || raw.startsWith("//")) return null
            val input = runCatching { URI(raw.replace(" ", "%20")) }.getOrNull() ?: return null
            if (input.isOpaque || input.rawUserInfo != null || input.rawFragment != null) return null
            val base = URI(address.base)
            // Check original path before resolving: URI.resolve can normalize away dot segments.
            if (input.rawPath.split('/').any { it == ".." || it == "." } || "//" in input.rawPath) return null
            if (input.isAbsolute) {
                if (!base.scheme.equals(input.scheme, true) || !base.host.equals(input.host, true) ||
                    base.port != input.port || input.rawAuthority.endsWith(':')) return null
            } else if (input.rawAuthority != null) return null
            val path = input.rawPath
            val suffix = if (path.startsWith('/')) {
                if (!path.startsWith(base.rawPath)) return null
                path.removePrefix(base.rawPath)
            } else path
            val relative = suffix + (input.rawQuery?.let { "?$it" } ?: "")
            return stored(platform, rom, relative)
        }

        /** Only bounded, identity-specific paths are valid even after a cold cache read. */
        fun stored(platform: Long, rom: Long, relative: String?): CoverRef? {
            if (relative == null || relative.length > 900) return null
            val match = pattern.matchEntire(relative) ?: return null
            if (match.groupValues[1] != platform.toString() || match.groupValues[2] != rom.toString()) return null
            return CoverRef(relative)
        }
    }
}
