package com.cocoaprime.moment.romm

import com.cocoaprime.moment.catalog.Discovery
import com.cocoaprime.moment.catalog.PlayStationDisc
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.localPlatform
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder

/** Only flat, hashed files can ever be created in the user-selected tree. */
internal data class FolderPart(val id: Long, val name: String, val size: Long, val digest: String) {
    init {
        require(id > 0 && safeFolderName(name) && size > 0)
        require((digest.length == 40 || digest.length == 64 && name.endsWith(".wua", true)) &&
            digest.all { it in "0123456789abcdef" } && digest.any { it != '0' })
    }

    override fun toString() = "FolderPart(redacted)"
}

internal fun safeFolderName(name: String) = name.length in 1..240 && name.toByteArray().size <= 240 &&
    name.trim() == name && !name.endsWith('.') && !Discovery.ignore(name, false) &&
    name.all { it.isLetterOrDigit() || it in " ._()-+,!&'[]" }

internal fun RemoteGame.wuaCandidate() = localPlatform == GamePlatform.WIIU && fileSha1 == null &&
    size != null && size in 512L..(Long.MAX_VALUE / 100) && filename.endsWith(".wua", true) &&
    safeFolderName(filename) && safeFolderName(filename.dropLast(4))

internal fun RemoteGame.wuaContent(account: ServerAccount): URL {
    require(identity.owner == account.key && wuaCandidate())
    val segment = URLEncoder.encode(filename, "UTF-8").replace("+", "%20")
    return URL(account.login.address.base + "api/roms/$id/content/$segment")
}

internal fun RemoteGame.discCandidate() = localPlatform == GamePlatform.PSX && fileSha1 == null &&
    size != null && size in 294L..900_065_536L && safeFolderName(filename)

internal data class FolderManifest(val record: RemoteGame, val parts: List<FolderPart>) {
    val size = requireNotNull(record.size)
    val system = requireNotNull(record.localPlatform)
    val single = GameFile.from(record)
    val entry = if (single != null || record.wuaCandidate()) record.filename else parts.single { it.name.endsWith(".cue", true) }.name
    val folder = if (single != null || record.wuaCandidate()) record.filename.substringBeforeLast('.') else record.filename

    val outputName get() = if (parts.size == 1) entry else folder

    init {
        require(safeFolderName(folder))
        require(parts.sumOf { it.size } == size)
        if (single != null) {
            val part = parts.single()
            require(part.name == single.filename && part.size == single.size && part.digest == single.sha1)
        } else if (record.wuaCandidate()) {
            val part = parts.single()
            require(part.id == record.id && part.name == record.filename && part.digest.length == 64)
        } else {
            require(record.discCandidate() && parts.size in 2..PlayStationDisc.MAX_COMPANIONS + 1)
            require(parts.distinctBy { it.id }.size == parts.size)
            require(parts.distinctBy { it.name.lowercase() }.size == parts.size)
            require(parts.filter { it.name != entry }.all {
                it.name.endsWith(".bin", true) && it.size in 2352L..900_000_000L && it.size % 2352 == 0L
            })
            require(parts.single { it.name == entry }.size <= 65_536)
        }
    }

    fun url(account: ServerAccount, part: FolderPart): URL {
        if (account.key != record.identity.owner || part !in parts) throw ConnectionIssue(Problem.CHANGED)
        single?.let { return it.contentUrl(account) }
        if (record.wuaCandidate()) return record.wuaContent(account)
        val segment = URLEncoder.encode(part.name, "UTF-8").replace("+", "%20")
        return URL(account.login.address.base + "api/roms/${part.id}/files/content/$segment")
    }

    override fun toString() = "FolderManifest(redacted)"
}

internal fun discManifest(game: RemoteGame, json: JSONObject): FolderManifest {
    fun changed(): Nothing = throw ConnectionIssue(Problem.DOWNLOAD_CHANGED)
    if (!game.discCandidate() || json.positiveId("id") != game.id ||
        json.positiveId("platform_id") != game.platform.id || json.opt("platform_slug") != game.platform.slug ||
        json.opt("fs_name") != game.filename || json.integer("fs_size_bytes") != game.size ||
        json.opt("has_file_on_disk") != true || json.opt("missing_from_fs") != false ||
        json.opt("has_simple_single_file") != false) changed()
    val path = json.opt("full_path") as? String ?: changed()
    val files = json.optJSONArray("files") ?: changed()
    if (!path.endsWith("/${game.filename}") || files.length() !in 2..PlayStationDisc.MAX_COMPANIONS + 1) throw ConnectionIssue(Problem.FOLDER_LAYOUT)
    var left = requireNotNull(game.size)
    try {
        val parts = List(files.length()) { i ->
            val file = files.getJSONObject(i)
            val name = file.getString("file_name")
            val bytes = file.integer("file_size_bytes")
            if (file.positiveId("rom_id") != game.id || file.opt("is_top_level") != true ||
                file.opt("missing_from_fs") != false || file.opt("full_path") != "$path/$name" ||
                bytes !in 1..left) changed()
            left -= bytes
            FolderPart(file.positiveId("id"), name, bytes, file.optString("sha1_hash").lowercase())
        }
        if (left != 0L) changed()
        if (parts.count { it.name.endsWith(".cue", true) } != 1) throw ConnectionIssue(Problem.FOLDER_LAYOUT)
        return FolderManifest(game, parts.sortedBy { it.id })
    } catch (_: IllegalArgumentException) {
        throw ConnectionIssue(Problem.FOLDER_LAYOUT)
    }
}
