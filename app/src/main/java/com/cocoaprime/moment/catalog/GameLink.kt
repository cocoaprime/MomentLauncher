package com.cocoaprime.moment.catalog

import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.romm.FolderManifest
import com.cocoaprime.moment.romm.discCandidate
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest

/** A verified pair, scoped to the exact server base and enabled user via its opaque account key. */
data class GameLink(
    val owner: String,
    val romId: Long,
    val platformId: Long,
    val gameId: Long,
    val size: Long,
    val sha1: String,
    internal val disc: String? = null,
) {
    internal fun matches(remote: RemoteGame, local: LocalGame) =
        remote.identity.owner == owner && romId == remote.id && platformId == remote.platform.id &&
            gameId == local.id && size == remote.size && remote.comparable(local) &&
            if (disc == null) remote.fileSha1 == sha1
            else remote.discCandidate() && JSONObject(disc).let {
                it.getString("folder") == remote.filename && it.getString("entry") == local.name
            }
}

internal val RemoteGame.localPlatform: GamePlatform? get() = GamePlatform.fromSlug(platform.slug)

internal val RemoteGame.canCompare: Boolean get() =
    discCandidate() || localPlatform?.supports(filename) == true && fileSha1 != null && size != null && size > 0

internal fun RemoteGame.comparable(game: LocalGame) =
    canCompare && game.platform == localPlatform && game.platform.supports(game.name) &&
        (if (discCandidate()) game.name.endsWith(".cue", true)
         else game.name.substringAfterLast('.').equals(filename.substringAfterLast('.'), ignoreCase = true))

/** Store each checked digest independently. The CUE hash alone cannot identify the audio tracks. */
internal fun FolderManifest.discEvidence(): String {
    require(record.discCandidate())
    val files = JSONArray()
    for (part in parts) files.put(JSONObject().put("name", part.name).put("size", part.size).put("sha1", part.digest))
    return JSONObject().put("folder", folder).put("entry", entry).put("files", files).toString()
}

/** Check exactly the file bytes. In particular, never compare a disc image to its converted container. */
internal class FileFingerprint(val length: Long, val sha1: String) {
    init {
        require(length > 0 && sha1.matches(Regex("[0-9a-f]{40}")))
    }

    fun matches(input: InputStream, progress: (Long) -> Unit = {}): Boolean =
        readAndCheck(input, null, progress)

    fun readAndCheck(input: InputStream, output: java.io.OutputStream?, progress: (Long) -> Unit): Boolean {
        val digest = MessageDigest.getInstance("SHA-1")
        val bytes = ByteArray(256 * 1024)
        var read = 0L
        while (true) {
            progress(read)
            val count = input.read(bytes)
            if (count == -1) break
            if (count <= 0 || count > length - read) return false
            output?.write(bytes, 0, count)
            digest.update(bytes, 0, count)
            read += count
        }
        return read == length && matchesDigest(digest.digest())
    }

    fun matchesDigest(hash: ByteArray): Boolean {
        if (hash.size != 20) return false
        return hash.indices.all { i ->
            sha1.substring(i * 2, i * 2 + 2).toInt(16) == (hash[i].toInt() and 0xff)
        }
    }
}
