package com.cocoaprime.moment.download

import android.database.SQLException
import androidx.core.database.sqlite.transaction
import com.cocoaprime.moment.catalog.*
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream

internal fun interface ContentSource {
    suspend fun fetch(account: ServerAccount, file: GameFile, consume: suspend (InputStream) -> Unit)
    suspend fun verifyFolder(account: ServerAccount, plan: FolderManifest) {
        throw ConnectionIssue(Problem.FOLDER_LAYOUT)
    }
    suspend fun part(account: ServerAccount, plan: FolderManifest, part: FolderPart,
                     consume: suspend (InputStream) -> Unit) {
        throw ConnectionIssue(Problem.FOLDER_LAYOUT)
    }
}

internal class ServerContent(
    private val client: CatalogueClient = CatalogueClient(),
    private val http: RommHttp = RommHttp(),
) : ContentSource {
    override suspend fun fetch(account: ServerAccount, file: GameFile, consume: suspend (InputStream) -> Unit) {
        client.verifyDownload(account, file)
        http.content(account, file, consume)
    }

    override suspend fun verifyFolder(account: ServerAccount, plan: FolderManifest) {
        if (client.folderManifest(account, plan.record) != plan) throw ConnectionIssue(Problem.DOWNLOAD_CHANGED)
    }

    override suspend fun part(account: ServerAccount, plan: FolderManifest, part: FolderPart,
                              consume: suspend (InputStream) -> Unit) {
        http.folderContent(account, plan, part, consume)
    }
}

/** Blocking file and database work belongs on IO. No network access during recovery or removal. */
internal class DownloadStore(
    private val database: GameDatabase,
    private val files: DownloadFiles = DownloadFiles(database.app),
    private val source: ContentSource = ServerContent(),
) {
    val folders = FolderHistory(database)
    private val app = database.app
    private val journal = TransferJournal(database)
    private var recovered = false

    fun emulatorAvailable(game: LocalGame) = files.emulatorAvailable(game.platform, game.key)
    private val LocalGame.extension get() = name.substringAfterLast('.').lowercase()
    fun check(file: GameFile): Destination = files.check(file.size, file.platform)
    fun find(id: RemoteId) = journal.find(id)

    fun available(game: LocalGame): Boolean {
        val copy = game.download ?: return false
        return runCatching {
            val target = files.target(copy.ticket, game.extension)
            files.uri(copy.ticket, game.extension) == game.uri && target.isFile && target.canRead() && target.length() == copy.size
        }.getOrDefault(false)
    }

    @Synchronized fun recoverOnce() {
        if (recovered) return
        for (job in journal.pending()) {
            try {
                when (job.phase) {
                    Phase.QUEUED, Phase.RECEIVING -> fail(job, Problem.DOWNLOAD_INTERRUPTED)
                    Phase.VERIFYING -> {
                        val uri = files.verify(job.ticket, job.file) {}
                        journal.publish(job, uri) {}
                    }
                    Phase.REMOVING -> finishRemoval(job)
                    Phase.FAILED -> files.discard(job.ticket, job.file.extension)
                    Phase.READY -> Unit
                }
            } catch (error: Exception) {
                // A broken destination must not block an independent document launch.
                if (job.phase == Phase.VERIFYING) fail(job, error.downloadProblem())
            }
        }
        recovered = true
    }

    @Synchronized fun failures(): List<Transfer> {
        recoverOnce()
        return journal.pending().filter { it.phase == Phase.FAILED }
    }

    /** Retry only the failed attempt that the user reviewed. No late tap may replace another job. */
    @Synchronized fun enqueue(file: GameFile, retryTicket: String?): Transfer {
        recoverOnce()
        val previous = find(file.identity)
        if (previous?.ticket != retryTicket || (previous != null && previous.phase != Phase.FAILED)) {
            throw ConnectionIssue(Problem.DOWNLOAD_EXISTS)
        }
        if (previous != null && previous.file != file) throw ConnectionIssue(Problem.DOWNLOAD_CHANGED)
        check(file).problem?.let { throw ConnectionIssue(it) }
        if (previous != null) files.discard(previous.ticket, previous.file.extension)
        return journal.enqueue(file, files.newTicket(file.extension), previous)
    }

    /** The queue owns cancellation, including while this ticket is still waiting for its turn. */
    suspend fun install(
        account: ServerAccount, queued: Transfer,
        claim: () -> Unit, progress: (Phase, Long) -> Unit,
    ): Library = install(account, queued, claim, progress, 0L)

    suspend fun install(
        account: ServerAccount, queued: Transfer,
        claim: () -> Unit, progress: (Phase, Long) -> Unit, reserved: Long,
    ): Library {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val file = queued.file
        if (account.key != file.identity.owner) throw ConnectionIssue(Problem.CHANGED)
        val job = journal.receiving(queued)
        // Another item may have used space or the emulator may have disappeared while waiting.
        files.check(file.size + reserved, file.platform).problem?.let { throw ConnectionIssue(it) }
        progress(Phase.RECEIVING, 0)
        source.fetch(account, file) { input ->
            caller.ensureActive()
            files.receive(job.ticket, file, input) { bytes ->
                caller.ensureActive()
                progress(Phase.RECEIVING, bytes)
            }
        }
        caller.ensureActive()
        val verifying = journal.verifying(job)
        progress(Phase.VERIFYING, 0)
        val uri = files.verify(job.ticket, file) { bytes ->
            caller.ensureActive()
            progress(Phase.VERIFYING, bytes)
        }
        return journal.publish(verifying, uri) {
            caller.ensureActive()
            claim()
        }
    }

    suspend fun export(
        account: ServerAccount, file: FolderExport, reserved: Long,
        claim: () -> Unit, progress: (Phase, Long) -> Unit,
    ) {
        val plan = file.plan
        progress(Phase.RECEIVING, 0)
        if (account.key != file.identity.owner) throw ConnectionIssue(Problem.CHANGED)
        source.verifyFolder(account, plan)
        try {
            val target = AndroidFolderTarget(app, file.tree, reserved, plan.takeIf { file.useRoot })
            saveFolder(plan, target, { part, consume ->
                source.part(account, plan, part, consume)
            }, claim) { percent ->
                val verifying = percent >= 50
                val fraction = if (verifying) percent - 50 else percent
                progress(if (verifying) Phase.VERIFYING else Phase.RECEIVING, file.size * fraction / 50)
            }
            if (file.useRoot) registerVerified(file, target.entryUri(plan))
        } catch (e: ConnectionIssue) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw ConnectionIssue(Problem.FOLDER_WRITE)
        }
    }

    /** Register only the URI returned after rename, readback and container validation.
     * Normal scans reuse its document key. These files remain user-owned even when linked. */
    private fun registerVerified(file: FolderExport, uri: android.net.Uri) {
        val plan = file.plan
        database.writableDatabase.transaction {
            val current = library()
            if (current.folder?.tree != file.tree || grantFor(uri) != file.tree)
                throw ConnectionIssue(Problem.FOLDER_INTERRUPTED)
            val existing = current.games.singleOrNull { documentKey(it.uri) == documentKey(uri) }
            val id = if (existing == null) {
                insertOrThrow("game", null, gameValues(plan.entry, uri, plan.system).apply {
                    put("child_uri", uri.toString())
                })
            } else {
                if (existing.childUri != uri || existing.platform != plan.system || existing.missing)
                    return@transaction
                existing.id
            }
            val record = plan.record
            val owner = record.identity.owner
            if (owner to id in current.byInstallation || owner to record.id in current.byRemote) return@transaction
            val disc = if (record.discCandidate()) plan.discEvidence() else null
            if (disc == null && plan.single == null) return@transaction
            val entry = plan.parts.single { it.name == plan.entry }
            addLink(owner, record.id, record.platform.id, id, FileFingerprint(plan.size, entry.digest), disc)
        }
    }

    /** A published game wins over an interruption arriving just after its commit. */
    fun fail(job: Transfer, problem: Problem): Boolean {
        if (journal.fail(job, problem)) {
            // Persist first so cleanup can repeat safely if the process exits here.
            runCatching { files.discard(job.ticket, job.file.extension) }
            return true
        }
        val current = find(job.file.identity)
        return current?.ticket != job.ticket || current.phase != Phase.READY
    }

    @Synchronized fun dismiss(id: RemoteId, ticket: String) {
        val job = find(id)
        check(job?.ticket == ticket && job.phase == Phase.FAILED)
        files.discard(ticket, job.file.extension)
        journal.dismiss(ticket)
    }

    @Synchronized fun remove(game: LocalGame): Library {
        val ticket = checkNotNull(game.download).ticket
        check(game.uri == files.uri(ticket, game.extension))
        return finishRemoval(journal.markRemoving(game))
    }

    private fun finishRemoval(job: Transfer): Library {
        files.discard(job.ticket, job.file.extension)
        return journal.forget(job)
    }
}

internal fun Exception.downloadProblem() = when (this) {
    is kotlinx.coroutines.TimeoutCancellationException -> Problem.DOWNLOAD_TIMEOUT
    is CancellationException -> Problem.DOWNLOAD_CANCELLED
    is SQLException -> Problem.DOWNLOAD_WRITE
    else -> asProblem()
}
