package com.cocoaprime.moment.catalog

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.core.net.toUri
import java.security.MessageDigest
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Portable per-system indexes and bounded previews. The private databases remain
 * available during eject, failed writes and incomplete server refreshes. Never export
 * credentials, document URIs, server origins, cover request paths or launch settings. */
internal class GameMedia(private val context: Context, private val database: GameDatabase) {
    private val resolver = context.contentResolver
    private val previous = context.getSharedPreferences("media_versions", Context.MODE_PRIVATE)

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    // A removable card is untrusted. Only reuse a preview we encoded, published
    // and can still verify against a private receipt for this exact account and asset.
    fun readCover(tree: Uri, game: RemoteGame): ByteArray? {
        val name = game.coverFile() ?: return null
        val receipt = previous.getString(sha256("$tree/$name"), null) ?: return null
        val uri = receipt.substringAfter(':').toUri()
        if (grantFor(uri) != tree || !RomStorage.writable(context, tree)) return null
        return resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(Artwork.MAX_STORED_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val n = input.read(buffer, size, buffer.size - size)
                if (n <= 0) break
                size += n
            }
            if (size !in 1..Artwork.MAX_STORED_BYTES) return null
            buffer.copyOf(size).takeIf { digest(it) == receipt.substringBefore(':') }
        }
    }

    private fun RemoteGame.coverFile() = cover?.let {
        "Moment-${id}-${sha256(identity.owner + it.relative).take(24)}.webp"
    }

    suspend fun sync(tree: Uri, library: Library, snapshot: RemoteSnapshot?, cache: RemoteCache) {
        val storage = StorageTree(resolver, tree)
        val media by lazy { storage.directory(storage.root, "downloaded_media") }
        val local = library.games.filter { !it.missing }.groupBy { it.platform }
        val remote = snapshot?.takeIf { it.syncedAt > 0 && it.issue == null }
            ?.games.orEmpty().groupBy { it.localPlatform }
        for (system in GamePlatform.entries) {
            currentCoroutineContext().ensureActive()
            val games = local[system].orEmpty()
            val records = remote[system].orEmpty()
            if (games.isEmpty() && records.isEmpty()) continue
            if (!RomStorage.writable(context, tree)) return
            val dir = MediaDirectory(storage, storage.directory(media, system.short))
            if (games.isNotEmpty()) {
                val list = JSONArray()
                for (game in games.sortedBy { it.id }) {
                    currentCoroutineContext().ensureActive()
                    val item = JSONObject().put("id", game.id).put("filename", game.name)
                        .put("title", game.title).put("description", game.description)
                    if (game.artVersion > 0) {
                        database.readableDatabase.rawQuery(
                            "SELECT artwork FROM game WHERE id=? AND art_version=?",
                            arrayOf(game.id.toString(), game.artVersion.toString())
                        ).use { row ->
                            if (row.moveToFirst() && !row.isNull(0)) {
                                val bytes = row.getBlob(0)
                                val name = "Moment-local-${game.id}-${digest(bytes).take(24)}.webp"
                                dir.save(name, bytes)
                                item.put("cover", name)
                            }
                        }
                    }
                    list.put(item)
                }
                dir.index("local", system, list)
            }
            if (records.isNotEmpty()) {
                val list = JSONArray()
                for (game in records.sortedBy { it.id }) {
                    currentCoroutineContext().ensureActive()
                    val item = JSONObject().put("id", game.id).put("filename", game.filename)
                        .put("title", game.title).put("description", game.summary).put("facts", game.facts)
                        .put("bytes", game.size).put("sha1", game.fileSha1)
                    game.coverFile()?.let { name ->
                        item.put("cover", name)
                        if (!dir.contains(name)) cache.image(game.identity.owner, checkNotNull(game.cover))
                            ?.let { dir.save(name, it) }
                    }
                    list.put(item)
                }
                dir.index("romm-" + sha256(records.first().identity.owner).take(16), system, list)
            }
        }
    }

    fun cover(tree: Uri, game: RemoteGame, bytes: ByteArray) {
        val system = game.localPlatform ?: return
        val name = game.coverFile() ?: return
        if (!RomStorage.writable(context, tree)) return
        val storage = StorageTree(resolver, tree)
        val media = storage.directory(storage.root, "downloaded_media")
        MediaDirectory(storage, storage.directory(media, system.short)).save(name, bytes)
    }

    private inner class MediaDirectory(val storage: StorageTree, val folder: Uri) {
        private val files = storage.children(folder).associateBy { it.name.lowercase() }
        fun contains(name: String) = name.lowercase() in files

        // New content is verified before publication. Only retire our last recorded
        // index if its current bytes still match. Leave all foreign or edited files alone.
        fun index(source: String, system: GamePlatform, games: JSONArray) {
            val data = JSONObject().put("system", system.short).put("games", games).toString(2)
            val digest = sha256(data)
            val key = sha256("$folder/$source")
            val old = previous.getString(key, null)
            fun filename(hash: String) = "Moment-$source-$hash.json"
            if (old == digest && contains(filename(digest))) return
            save(filename(digest), data.toByteArray())
            if (old != null && old != digest) {
                val entry = files[filename(old).lowercase()]
                if (entry != null && !entry.directory && !entry.incomplete) {
                    val uri = storage.document(entry.id)
                    val hash = java.security.MessageDigest.getInstance("SHA-256")
                    resolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(16384)
                        while (true) {
                            val count = input.read(buffer)
                            if (count <= 0) break
                            hash.update(buffer, 0, count)
                        }
                        if (hash.digest().joinToString("") { "%02x".format(it) } == old)
                            DocumentsContract.deleteDocument(resolver, uri)
                    }
                }
            }
            previous.edit { putString(key, digest) }
        }

        fun save(name: String, bytes: ByteArray) {
            if (contains(name)) return
            val temp = storage.create(folder, "application/octet-stream", "Moment-${UUID.randomUUID()}.partial")
            var published = false
            try {
                checkNotNull(resolver.openOutputStream(temp, "w")).use { it.write(bytes) }
                checkNotNull(resolver.openInputStream(temp)).use {
                    val buffer = ByteArray(16384)
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = it.read(buffer)
                        check(count > 0 && offset + count <= bytes.size)
                        for (i in 0 until count) check(bytes[offset + i] == buffer[i])
                        offset += count
                    }
                    check(it.read() == -1)
                }
                val file = checkNotNull(DocumentsContract.renameDocument(resolver, temp, name))
                published = true
                check(storage.displayName(file) == name)
                if (name.endsWith(".webp") && !name.startsWith("Moment-local-")) {
                    previous.edit { putString(sha256("${storage.tree}/$name"), "${digest(bytes)}:$file") }
                }
            } finally {
                if (!published) runCatching { DocumentsContract.deleteDocument(resolver, temp) }
            }
        }
    }
}
