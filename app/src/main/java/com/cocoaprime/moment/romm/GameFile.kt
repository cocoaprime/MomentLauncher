package com.cocoaprime.moment.romm

import java.net.URL
import com.cocoaprime.moment.catalog.GamePlatform
import java.net.URLEncoder

/** Shared progress fields. An external export never becomes a managed installation. */
internal sealed interface TransferContent {
    val identity: RemoteId
    val platform: GamePlatform
    val filename: String
    val size: Long
    val volume: String get() = "primary"
}

internal data class FolderExport(val plan: FolderManifest, val tree: android.net.Uri, val useRoot: Boolean = false) : TransferContent {
    override val identity get() = plan.record.identity
    override val platform get() = plan.system
    override val filename get() = if (useRoot) plan.outputName else plan.folder
    override val size get() = plan.size
    override val volume = android.provider.DocumentsContract.getTreeDocumentId(tree).substringBefore(':')
    override fun toString() = "FolderExport(redacted)"
}

/** An interruption marker has no URI, credentials or permission to restart work. */
internal data class StoppedFolder(
    override val identity: RemoteId,
    override val platform: GamePlatform,
    override val filename: String,
    override val size: Long,
) : TransferContent {
    override fun toString() = "StoppedFolder(redacted)"
}

internal data class GameFile(
    override val identity: RemoteId,
    val platformId: Long,
    override val filename: String,
    override val size: Long,
    val sha1: String,
    override val platform: GamePlatform = GamePlatform.GAMECUBE,
) : TransferContent {
    init {
        require(problem(platformId, platform, filename, size, sha1) == null)
    }

    val extension get() = filename.substringAfterLast('.').lowercase()

    fun contentUrl(account: ServerAccount): URL {
        if (identity.owner != account.key) throw ConnectionIssue(Problem.CHANGED)
        val segment = URLEncoder.encode(filename, "UTF-8").replace("+", "%20")
        return URL(account.login.address.base + "api/roms/${identity.number}/content/$segment?purpose=download")
    }

    override fun toString() = "GameFile(redacted)"

    companion object {
        private val digest = Regex("[0-9a-f]{40}")

        val formats = mapOf(
            GamePlatform.GAMECUBE to setOf("rvz"),
            GamePlatform.DS to setOf("nds"),
            GamePlatform.GB to setOf("gb"),
            GamePlatform.GBC to setOf("gbc"),
            GamePlatform.GBA to setOf("gba"),
            GamePlatform.WIIU to GamePlatform.WIIU.formats,
            GamePlatform.N64 to GamePlatform.N64.formats,
            GamePlatform.SMS to GamePlatform.SMS.formats,
            GamePlatform.SNES to GamePlatform.SNES.formats,
            GamePlatform.NES to GamePlatform.NES.formats,
            GamePlatform.GENESIS to GamePlatform.GENESIS.formats,
            GamePlatform.GG to GamePlatform.GG.formats,
            GamePlatform.PS2 to setOf("iso"),
            GamePlatform.PSP to setOf("iso", "cso"),
            GamePlatform.THREE_DS to setOf("3ds", "cci", "cxi"),
        )

        // The queue calculates progress in Long bytes * 100. Actual capacity is checked
        // against the destination at review, reservation and the start of each transfer.
        private fun problem(
            platformId: Long, platform: GamePlatform?, name: String, bytes: Long?, hash: String?,
        ): String? = when {
            platformId <= 0 || platform == null || platform !in formats ->
                "Downloads are unavailable for this system."
            name.substringAfterLast('.', "").lowercase() !in formats.getValue(platform) ->
                "Download requires one supported file for ${platform.label} (${formats.getValue(platform).joinToString { ".$it" }})."
            bytes == null || bytes !in 294L..(Long.MAX_VALUE / 100) ->
                "Missing or invalid file size. Rescan this game in RoMM and refresh."
            hash == null || !digest.matches(hash) || hash.all { it == '0' } ->
                "A single-file checksum is required. Refresh RoMM to check this record."
            name.length !in 4..255 || name.trim() != name || name.startsWith('.') ||
                name.toByteArray().size > 255 || name.any { !it.isLetterOrDigit() && it !in " ._()-+,!&'[]#" } ->
                "Unsupported filename. Use a simple filename on RoMM and refresh."
            else -> null
        }

        fun unavailableReason(game: RemoteGame): String? =
            problem(game.platform.id, GamePlatform.fromSlug(game.platform.slug), game.filename, game.size, game.fileSha1)

        fun from(game: RemoteGame): GameFile? {
            if (unavailableReason(game) != null) return null
            return GameFile(game.identity, game.platform.id, game.filename, checkNotNull(game.size),
                checkNotNull(game.fileSha1), checkNotNull(GamePlatform.fromSlug(game.platform.slug)))
        }
    }
}
