package com.cocoaprime.moment.download

import android.content.ContentValues
import com.cocoaprime.moment.catalog.GamePlatform
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.core.database.sqlite.transaction
import com.cocoaprime.moment.catalog.*
import com.cocoaprime.moment.romm.*

internal enum class Phase { QUEUED, RECEIVING, VERIFYING, READY, FAILED, REMOVING }

internal data class Transfer(
    val ticket: String, val file: GameFile, val phase: Phase,
    val problem: Problem? = null, val gameId: Long? = null,
)

/** Each retry has a new private ticket. Only that ticket can advance, fail or publish its work. */
internal class TransferJournal(private val database: GameDatabase) {
    private val db get() = database.writableDatabase

    fun find(id: RemoteId): Transfer? =
        rows("owner=? AND rom_id=?", arrayOf(id.owner, id.number.toString())).singleOrNull()

    fun pending(): List<Transfer> = rows("phase <> 'READY'", emptyArray())

    private fun rows(where: String, args: Array<String>) = db.rawQuery("""
        SELECT ticket,owner,rom_id,platform_id,filename,size,sha1,phase,problem,game_id,system
        FROM transfer WHERE $where ORDER BY id
    """.trimIndent(), args).use {
        buildList {
            while (it.moveToNext()) {
                val file = GameFile(RemoteId(it.getString(1), it.getLong(2)), it.getLong(3),
                    it.getString(4), it.getLong(5), it.getString(6), checkNotNull(GamePlatform.fromId(it.getString(10))))
                add(Transfer(it.getString(0), file, Phase.valueOf(it.getString(7)),
                    if (it.isNull(8)) null else Problem.valueOf(it.getString(8)),
                    if (it.isNull(9)) null else it.getLong(9)))
            }
        }
    }

    private fun SQLiteDatabase.checkLink(file: GameFile) {
        val linked = rawQuery("SELECT 1 FROM game_link WHERE owner=? AND rom_id=?",
            arrayOf(file.identity.owner, file.identity.number.toString())).use { it.moveToFirst() }
        if (linked) throw ConnectionIssue(Problem.DOWNLOAD_EXISTS)
    }

    fun enqueue(file: GameFile, ticket: String, retry: Transfer?) = db.transaction {
        checkLink(file)
        if (find(file.identity) != retry) throw ConnectionIssue(Problem.DOWNLOAD_EXISTS)
        if (retry != null) {
            if (retry.phase != Phase.FAILED) throw ConnectionIssue(Problem.DOWNLOAD_EXISTS)
            check(delete("transfer", "ticket=? AND phase='FAILED'", arrayOf(retry.ticket)) == 1)
        }
        insertOrThrow("transfer", null, ContentValues().apply {
            put("owner", file.identity.owner)
            put("rom_id", file.identity.number)
            put("platform_id", file.platformId)
            put("filename", file.filename)
            put("system", file.platform.id)
            put("size", file.size)
            put("sha1", file.sha1)
            put("ticket", ticket)
            put("phase", Phase.QUEUED.name)
        })
        Transfer(ticket, file, Phase.QUEUED)
    }

    fun receiving(job: Transfer): Transfer = db.transaction {
        check(job.phase == Phase.QUEUED && find(job.file.identity) == job)
        checkLink(job.file)
        advance(job, Phase.RECEIVING)
    }

    fun verifying(job: Transfer): Transfer {
        check(job.phase == Phase.RECEIVING)
        return advance(job, Phase.VERIFYING)
    }

    private fun advance(job: Transfer, next: Phase): Transfer {
        check(db.update("transfer", ContentValues().apply { put("phase", next.name) },
            "ticket=? AND phase=?", arrayOf(job.ticket, job.phase.name)) == 1)
        return job.copy(phase = next)
    }

    fun dismiss(ticket: String) {
        check(db.delete("transfer", "ticket=? AND phase='FAILED'", arrayOf(ticket)) == 1)
    }

    fun fail(job: Transfer, error: Problem): Boolean = db.update("transfer", ContentValues().apply {
        put("phase", Phase.FAILED.name)
        put("problem", error.name)
    }, "ticket=? AND phase IN ('QUEUED','RECEIVING','VERIFYING')", arrayOf(job.ticket)) == 1

    fun publish(job: Transfer, uri: Uri, claim: () -> Unit): Library = db.transaction {
        check(job.phase == Phase.VERIFYING && find(job.file.identity) == job)
        val file = job.file
        checkLink(file)
        val id = insertOrThrow("game", null, gameValues(file.filename, uri, file.platform))
        addLink(file.identity.owner, file.identity.number, file.platformId, id, FileFingerprint(file.size, file.sha1))
        check(update("transfer", ContentValues().apply {
            put("phase", Phase.READY.name)
            put("game_id", id)
        }, "ticket=? AND phase='VERIFYING'", arrayOf(job.ticket)) == 1)
        val result = library()
        // A cancellation that wins the race rolls back the row, the link and Ready together.
        claim()
        result
    }

    fun markRemoving(game: LocalGame): Transfer = db.transaction {
        val install = checkNotNull(game.download)
        val current = checkNotNull(find(RemoteId(install.owner, install.romId)))
        check(current.gameId == game.id && current.ticket == install.ticket)
        check(update("transfer", ContentValues().apply { put("phase", Phase.REMOVING.name) },
            "ticket=? AND phase IN ('READY','REMOVING')", arrayOf(current.ticket)) == 1)
        current.copy(phase = Phase.REMOVING)
    }

    fun forget(job: Transfer): Library = db.transaction {
        val gameId = checkNotNull(job.gameId)
        check(delete("transfer", "ticket=? AND phase='REMOVING' AND game_id=?",
            arrayOf(job.ticket, gameId.toString())) == 1)
        check(delete("game", "id=?", arrayOf(gameId.toString())) == 1)
        library()
    }
}
