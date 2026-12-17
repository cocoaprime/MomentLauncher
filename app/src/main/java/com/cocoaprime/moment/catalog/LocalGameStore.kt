package com.cocoaprime.moment.catalog

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.core.database.sqlite.transaction
import com.cocoaprime.moment.romm.RemoteCache
import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.download.DownloadStore
import com.cocoaprime.moment.download.DownloadService
import com.cocoaprime.moment.download.TransferQueue
import com.cocoaprime.moment.download.InstalledGameProvider

/** Blocking operations. The ViewModel runs these on IO, serialized for grant handoffs. */
class LocalGameStore internal constructor(
    internal val database: GameDatabase,
    private val documents: DocumentAccess,
    internal val downloads: DownloadStore = DownloadStore(database),
    linkedImage: ((GameLink, LocalGame) -> ByteArray?)? = null,
    startService: (() -> Unit)? = null,
    private val readFolder: ((Uri, CancellationSignal) -> FolderListing)? = null,
) {
    internal val covers = CoverCache(database, linkedImage)
    internal val queue = TransferQueue(downloads, startService)

    @Synchronized internal fun edit(id: Long, title: String, description: String): Library {
        require(title.length <= LocalGame.TITLE_LIMIT && description.length <= LocalGame.DESCRIPTION_LIMIT)
        return database.writableDatabase.transaction {
            val values = ContentValues().apply {
                put("title", title.trim())
                put("description", description.trim())
            }
            check(update("game", values, "id = ?", arrayOf(id.toString())) == 1)
            library()
        }
    }

    @Synchronized internal fun setArtwork(id: Long, bytes: ByteArray?): Library {
        require(bytes == null || bytes.size in 1..Artwork.MAX_STORED_BYTES)
        return database.writableDatabase.transaction {
            compileStatement("UPDATE game SET artwork = ?, art_version = art_version + 1 WHERE id = ?").use {
                if (bytes == null) it.bindNull(1) else it.bindBlob(1, bytes)
                it.bindLong(2, id)
                check(it.executeUpdateDelete() == 1)
            }
            library()
        }
    }

    @Synchronized fun load(): Library {
        downloads.recoverOnce()
        val result = database.readableDatabase.library()
        // A device restore can include the database but exclude the private ROMs. This is
        // only a cheap IO check. Play still compares the full file with its recorded digest.
        val missing = result.downloads.values.filter { !it.missing && !downloads.available(it) }
        // Preserve ownership and edits for explicit removal. Even a failed marker write
        // (for example, on full storage) must not offer a missing copy for play.
        for (game in missing) runCatching { markUnavailable(game) }
        val folder = result.folder
        val lostGrant = folder != null && !folder.unavailable &&
            !runCatching { documents.hasGrant(folder.tree) }.getOrDefault(false)
        if (missing.isEmpty() && !lostGrant) return result
        val lost = missing.mapTo(hashSetOf()) { it.id }
        return result.copy(
            games = if (lost.isEmpty()) result.games else result.games.map {
                if (it.id in lost) it.copy(missing = true) else it
            },
            folder = if (lostGrant) folder?.copy(unavailable = true) else folder,
        )
    }

    fun canRead(uri: Uri): Boolean = try {
        documents.hasGrant(grantFor(uri)) && documents.canOpen(uri)
    } catch (_: Exception) {
        false
    }

    /** Only another reference to this exact provider document can act as fallback. */
    fun readableGame(game: LocalGame): LocalGame? {
        if (game.missing || (game.download != null && !downloads.available(game))) return null
        if (canRead(game.uri)) return game
        val other = game.childUri ?: return null
        return if (other != game.uri && documentKey(other) == documentKey(game.uri) && canRead(other))
            game.copy(uri = other) else null
    }

    /** A manually picked ISO and a previously indexed document both need current evidence. */
    internal fun validateLaunch(game: LocalGame): List<Uri> = documents.validate(game.uri, game.name, game.platform)

    /** No raw paths or new grants. A successful comparison cannot substitute a different document. */
    internal fun fingerprint(game: LocalGame, length: Long, checkActive: () -> Unit): String? {
        val local = readableGame(game) ?: return null
        return documents.input(local.uri)?.use { input ->
            val hash = java.security.MessageDigest.getInstance("SHA-1")
            val buffer = ByteArray(256 * 1024)
            var remaining = length
            while (remaining > 0) {
                checkActive()
                val count = input.read(buffer)
                if (count <= 0 || count > remaining) return null
                hash.update(buffer, 0, count)
                remaining -= count
            }
            if (input.read() != -1) return null
            hash.digest().joinToString("") { "%02x".format(it) }
        }
    }

    internal fun verifiedGame(game: LocalGame, expected: FileFingerprint, progress: (Long) -> Unit): LocalGame {
        val readable = readableGame(game)
            ?: throw LibraryProblem("Local file unavailable. Restore access and try again.")
        val same = documents.input(readable.uri)?.use { expected.matches(it, progress) }
            ?: throw LibraryProblem("The local file could not be read. Check storage and try again.")
        if (!same) throw LibraryProblem("The files differ. Choose the same game, edition and file format.")
        return readable
    }

    internal fun verifiedDisc(game: LocalGame, evidence: String, progress: (Long) -> Unit): LocalGame {
        val local = readableGame(game) ?: throw LibraryProblem("Restore the disc folder and rescan.")
        val disc = org.json.JSONObject(evidence)
        fun mismatch(): Nothing = throw LibraryProblem("The CUE or tracks differ. Check the disc edition and rescan.")
        if (local.platform != GamePlatform.PSX || disc.getString("entry") != local.name) mismatch()
        val members = (validateLaunch(local) + local.uri).associateBy { documents.displayName(it) }
        val files = disc.getJSONArray("files")
        if (members.size != files.length()) mismatch()
        var completed = 0L
        for (i in 0 until files.length()) {
            val part = files.getJSONObject(i)
            val uri = members[part.getString("name")] ?: mismatch()
            val expected = FileFingerprint(part.getLong("size"), part.getString("sha1"))
            if (documents.input(uri)?.use { input ->
                    expected.matches(input) { progress(completed + it) }
                } != true) mismatch()
            completed += expected.length
        }
        return local
    }

    @Synchronized internal fun link(
        remote: RemoteGame, game: LocalGame, manifest: com.cocoaprime.moment.romm.FolderManifest? = null, beforeCommit: () -> Unit = {}, progress: (Long) -> Unit,
    ): Library {
        if (!remote.comparable(game)) throw LibraryProblem("Choose a matching system and file format.")
        if (manifest != null && manifest.record != remote) throw LibraryProblem("The disc record changed. Refresh RoMM.")
        val disc = manifest?.discEvidence()
        val hash = remote.fileSha1 ?: manifest?.parts?.single { it.name == manifest.entry }?.digest
            ?: throw LibraryProblem("Refresh RoMM to check the disc tracks.")
        val file = FileFingerprint(checkNotNull(remote.size), hash)
        val owner = remote.identity.owner
        fun validate(library: Library) {
            if (library.byKey[game.key] != game) throw LibraryProblem("This local game changed. Choose it again.")
            if (library.byRemote.containsKey(owner to remote.id) ||
                library.byInstallation.containsKey(owner to game.id)) {
                throw LibraryProblem("Already linked. Unlink the other pair before linking these games.")
            }
        }
        validate(database.readableDatabase.library())
        if (disc == null) verifiedGame(game, file, progress) else verifiedDisc(game, disc, progress)
        return database.writableDatabase.transaction {
            validate(library())
            beforeCommit()
            addLink(owner, remote.id, remote.platform.id, game.id, file, disc)
            library()
        }
    }

    @Synchronized internal fun unlink(link: GameLink): Library = database.writableDatabase.transaction {
        val removed = delete("game_link", "owner=? AND rom_id=? AND game_id=? AND sha1=?",
            arrayOf(link.owner, link.romId.toString(), link.gameId.toString(), link.sha1))
        if (removed != 1) throw LibraryProblem("The link changed. Reopen the game to check its status.")
        execSQL("INSERT OR IGNORE INTO unlinked VALUES (?,?)", arrayOf(link.owner, link.gameId))
        library()
    }

    /** Enumerate outside the write transaction. Never replace a different source silently. */
    @Volatile internal var detected = emptyMap<Uri, Detected>()
        private set
    private val scanner by lazy { FolderScanner(database.app.contentResolver) }

    @Synchronized fun scan(
        tree: Uri, signal: CancellationSignal, picked: Boolean = true, replace: Boolean = false,
        automatic: Boolean = false, progress: (Int) -> Unit = {},
    ): Library {
        val db = database.writableDatabase
        val before = db.library()
        if (before.folder != null && before.folder.tree != tree && !(picked && replace)) {
            throw LibraryProblem("Choose the same folder to repair access. To switch, choose Change folder.")
        }
        val alreadyHeld = documents.hasGrant(tree)
        try {
            if (!alreadyHeld && !picked) throw LibraryProblem("Read access was lost. Reselect this folder.")
            val listing = readFolder?.invoke(tree, signal) ?: scanner.read(tree, signal, automatic, progress)
            signal.throwIfCanceled()
            if (!alreadyHeld) documents.take(tree)
            check(documents.hasGrant(tree))
            val result = db.publish(before, listing, signal)
            if (before.folder != null && before.folder.tree != tree) {
                // Retire only the replaced tree after the new source is committed. A manual grant is separate.
                before.games.forEach { it.childUri?.let(documents::revokeLaunch) }
                documents.detachStorage(before.folder.tree)
                releaseUnused(before.folder.tree)
            }
            detected = listing.detected
            if (picked) documents.enableStorage(tree)
            return result
        } catch (failure: Exception) {
            if (!alreadyHeld && picked) releaseUnused(tree)
            if (before.folder?.tree == tree && failure !is OperationCanceledException) {
                runCatching { db.execSQL("UPDATE folder SET unavailable = 1") }
            }
            throw failure
        }
    }

    @Synchronized fun disconnect(folder: GameFolder): Library {
        val db = database.writableDatabase
        val before = db.library()
        val result = db.transaction {
            check(delete("folder", "tree = ?", arrayOf(folder.tree.toString())) == 1)
            delete("game", "child_uri = uri", null)
            execSQL("UPDATE game SET child_uri = NULL WHERE child_uri IS NOT NULL")
            library()
        }
        before.games.forEach { it.childUri?.let(documents::revokeLaunch) }
        documents.detachStorage(folder.tree)
        releaseUnused(folder.tree)
        return result
    }

    /** A null target adds a new game. A relink may only affect its original row. */
    @Synchronized fun pick(
        uri: Uri, targetId: Long?, platform: GamePlatform = GamePlatform.GAMECUBE,
    ): GameSelection {
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() || uri.authority == InstalledGameProvider.AUTHORITY) {
            throw LibraryProblem("Choose a document from Android’s file picker.")
        }
        val name = documents.displayName(uri)
        if (!platform.supports(name)) {
            throw LibraryProblem("Choose one ${platform.label} ${platform.accepted} file.")
        }
        val db = database.writableDatabase
        val games = db.library().games
        val previous = targetId?.let { id ->
            games.find { it.id == id } ?: throw LibraryProblem("The selected game is no longer on this shelf.")
        }
        if (previous?.download != null) {
            throw LibraryProblem("Keep this download or remove it first. Import other games from the library.")
        }
        val key = documentKey(uri)
        val match = games.find { documentKey(it.uri) == key }
        if ((previous != null && previous.platform != platform) || (match != null && match.platform != platform)) {
            throw LibraryProblem("This entry belongs to a different system. Choose a ${platform.label} game.")
        }
        if (previous != null && match != null && match.id != previous.id) {
            throw LibraryProblem("That file belongs to another game on your shelf. Choose a different file.")
        }
        val current = previous ?: match
        val alreadyHeld = documents.hasGrant(uri)
        documents.take(uri)
        val selection = try {
            check(canRead(uri))
            documents.validate(uri, name, platform)
            db.transaction {
                val values = gameValues(name, uri, platform).apply { put("missing", 0) }
                if (previous != null && match == null) values.putNull("child_uri")
                val id = if (current == null) {
                    insertOrThrow("game", null, values)
                } else {
                    check(update("game", values, "id = ?", arrayOf(current.id.toString())) == 1)
                    current.id
                }
                val result = library()
                GameSelection(result, result.games.single { it.id == id }, targetId == null && match != null)
            }
        } catch (failure: Exception) {
            if (!alreadyHeld && current?.uri != uri) releaseUnused(uri)
            throw failure
        }
        if (current != null && current.uri != uri) retire(current)
        return selection
    }

    @Synchronized internal fun markUnavailable(game: LocalGame) {
        if (game.download == null) return
        database.writableDatabase.execSQL("UPDATE game SET missing=1 WHERE id=? AND uri=?",
            arrayOf<Any>(game.id, game.uri.toString()))
    }

    @Synchronized fun remove(game: LocalGame, deleteFile: Boolean = false): Library {
        if (game.download != null) return downloads.remove(game)
        val current = database.readableDatabase.library().byKey[game.key]
        check(current?.uri == game.uri && current.childUri == game.childUri)
        if (deleteFile && !documents.delete(game.childUri ?: game.uri))
            throw LibraryProblem("Couldn’t delete the game file. Check that the library folder allows writing, then retry.")
        val result = database.writableDatabase.transaction {
            check(delete("game", "id = ? AND uri = ?", arrayOf(game.id.toString(), game.uri.toString())) == 1)
            library()
        }
        retire(game)
        return result
    }

    private fun retire(game: LocalGame) {
        game.childUri?.let(documents::revokeLaunch)
        if (!game.folderOnly) releaseUnused(game.uri)
    }

    private fun releaseUnused(uri: Uri) {
        // A gone provider may have already released its grant.
        runCatching { documents.release(uri) }
    }

    companion object {
        @Volatile private var shared: LocalGameStore? = null

        fun get(context: Context): LocalGameStore = shared ?: synchronized(this) {
            val app = context.applicationContext
            shared ?: LocalGameStore(
                GameDatabase(app, legacy = app.getSharedPreferences("local_game", Context.MODE_PRIVATE)),
                AndroidDocuments(app),
                linkedImage = { link, game -> RemoteCache.get(app).linkedImage(link, game) },
                startService = { DownloadService.request(app) },
            ).also { shared = it }
        }
    }
}
