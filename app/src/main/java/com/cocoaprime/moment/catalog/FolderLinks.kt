package com.cocoaprime.moment.catalog

import androidx.core.database.sqlite.transaction
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private data class Verified(val game: LocalGame, val remote: RemoteGame, val file: FileFingerprint, val disc: String?)

/** Only consider documents from a completed traversal. A path narrows the search, never proves identity.
 * Older downloads have no persistent receipt. Broader matching of imports requires an explicit request. */
internal suspend fun LocalGameStore.matchFolder(
    saved: Library, snapshot: RemoteSnapshot, imports: Boolean,
    offer: (Long) -> Unit = {}, only: Set<Long>? = null, always: Boolean = false,
    manifest: suspend (RemoteGame) -> FolderManifest,
): List<RemoteGame> {
    val owner = snapshot.owner
    val folder = saved.folder ?: return emptyList()
    if (folder.unavailable || snapshot.issue != null) return emptyList()
    val scan = detected
    val context = currentCoroutineContext()
    val ignored = database.readableDatabase.rawQuery("SELECT game_id FROM unlinked WHERE owner=?", arrayOf(owner)).use {
        buildSet { while (it.moveToNext()) add(it.getLong(0)) }
    }
    val records = snapshot.games.filter { it.identity.owner == owner && it.canCompare }
    val discs = records.filter { it.discCandidate() }.groupBy { it.filename }
    val singles = records.filter { it.fileSha1 != null }.groupBy { it.localPlatform to it.size }
    val verified = mutableListOf<Verified>()
    for (game in saved.games) {
        context.ensureActive()
        if (game.missing || game.download != null || game.id in ignored || owner to game.id in saved.byInstallation) continue
        if (only != null && game.id !in only) continue
        val item = scan[game.childUri] ?: continue
        fun includeImport(): Boolean {
            if (game.artVersion != 0L && game.description.isNotBlank()) return false
            if (!always) offer(game.id)
            return always
        }
        val parent = item.path.substringBeforeLast('/', "")
        try {
            if (game.platform == GamePlatform.PSX && game.name.endsWith(".cue", true)) {
                val name = parent.substringAfterLast('/')
                val remote = (discs[name] ?: discs[game.name.dropLast(4)])
                    ?.singleOrNull() ?: continue
                if (owner to remote.id in saved.byRemote || owner to remote.id in saved.downloads) continue
                if (!imports && parent != "PSX/${remote.filename}") {
                    if (!includeImport()) continue
                }
                val plan = manifest(remote)
                if (plan.record != remote || plan.entry != game.name) continue
                val evidence = plan.discEvidence()
                verifiedDisc(game, evidence) { context.ensureActive() }
                verified += Verified(game, remote, FileFingerprint(plan.size, plan.parts.single { it.name == plan.entry }.digest), evidence)
            } else {
                val length = item.file.size ?: continue
                val options = singles[game.platform to length]?.filter { it.comparable(game) }.orEmpty()
                if (options.none { owner to it.id !in saved.byRemote && owner to it.id !in saved.downloads }) continue
                if (!imports && (parent != game.platform.short || options.none { it.filename == game.name })) {
                    if (!includeImport()) continue
                }
                val hash = fingerprint(game, length) { context.ensureActive() } ?: continue
                val remote = options.singleOrNull { it.fileSha1 == hash } ?: continue
                if (owner to remote.id in saved.byRemote) continue
                if (!imports && remote.filename != game.name && !includeImport()) continue
                verified += Verified(game, remote, FileFingerprint(length, hash), null)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // One inaccessible file or unavailable manifest must not prevent unrelated matches.
            context.ensureActive()
        }
    }
    if (verified.isEmpty()) return emptyList()
    return database.writableDatabase.transaction {
        context.ensureActive()
        val current = library()
        if (current.folder != folder || detected !== scan) return@transaction emptyList()
        verified.groupBy { it.remote.id }.values.mapNotNull { matches ->
            val (game, remote, file, disc) = matches.singleOrNull() ?: return@mapNotNull null
            if (current.byKey[game.key] != game || owner to game.id in current.byInstallation ||
                owner to remote.id in current.byRemote || owner to remote.id in current.downloads) return@mapNotNull null
            if (rawQuery("SELECT 1 FROM unlinked WHERE owner=? AND game_id=?",
                    arrayOf(owner, game.id.toString())).use { it.moveToFirst() }) return@mapNotNull null
            addLink(owner, remote.id, remote.platform.id, game.id, file, disc)
            remote
        }.also { context.ensureActive() }
    }
}
