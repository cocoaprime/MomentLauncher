package com.cocoaprime.moment.romm

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.cocoaprime.moment.catalog.GameLink
import com.cocoaprime.moment.catalog.LocalGame
import java.io.File

/** Only a complete snapshot is published. All methods run on IO. No local games or login data here. */
internal class RemoteCache(context: Context, name: String? = "romm.db") : SQLiteOpenHelper(
    context.applicationContext, name?.let { File(context.noBackupFilesDir, it).path }, null, 2,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE snapshot (
                slot INTEGER PRIMARY KEY CHECK (slot = 1),
                owner TEXT NOT NULL, synced INTEGER NOT NULL DEFAULT 0,
                platforms INTEGER NOT NULL DEFAULT 0, total INTEGER NOT NULL DEFAULT 0,
                issue TEXT
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE rom (
                id INTEGER PRIMARY KEY, platform_id INTEGER NOT NULL, slug TEXT NOT NULL,
                system TEXT NOT NULL, title TEXT NOT NULL, filename TEXT NOT NULL,
                summary TEXT NOT NULL, size INTEGER, cover TEXT, facts TEXT NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE TABLE preview (ref TEXT PRIMARY KEY, image BLOB NOT NULL)")
        addFileHash(db)
    }

    private fun addFileHash(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE rom ADD COLUMN file_sha1 TEXT")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) addFileHash(db)
    }

    private fun SQLiteDatabase.owner() = rawQuery("SELECT owner FROM snapshot", null).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    private fun SQLiteDatabase.requireOwner(owner: String) {
        if (owner() != owner) throw ConnectionIssue(Problem.CHANGED)
    }

    /** Called when activating the vault, saving a different account or signing out. */
    fun activate(owner: String?) = writableDatabase.transaction {
        if (owner() != owner || owner == null) {
            delete("rom", null, null)
            delete("preview", null, null)
            delete("snapshot", null, null)
            if (owner != null) execSQL("INSERT INTO snapshot(slot,owner) VALUES(1,?)", arrayOf(owner))
        }
    }

    private val fields = "id, platform_id, slug, system, title, filename, summary, size, cover, facts, file_sha1"

    private fun Cursor.game(owner: String): RemoteGame {
        val id = getLong(0)
        val platform = RemotePlatform(getLong(1), getString(2), getString(3))
        return RemoteGame(
            RemoteId(owner, id), platform, getString(4), getString(5), getString(6),
            if (isNull(7)) null else getLong(7), CoverRef.stored(platform.id, id, getString(8)),
            getString(9), getString(10),
        )
    }

    /** Cold local artwork uses only the active snapshot and its own preview in one read.
     * An edition, format, digest or account change makes the old association ineligible. */
    fun linkedImage(link: GameLink, local: LocalGame): ByteArray? = readableDatabase.rawQuery("""
        SELECT $fields, image FROM rom JOIN preview ON ref=cover CROSS JOIN snapshot
        WHERE owner=? AND synced>0 AND id=?
    """.trimIndent(), arrayOf(link.owner, link.romId.toString())).use { row ->
        if (!row.moveToFirst()) return null
        val game = row.game(link.owner)
        if (game.cover != null && link.matches(game, local)) row.getBlob(row.getColumnIndexOrThrow("image"))
        else null
    }

    fun read(account: ServerAccount): RemoteSnapshot = readableDatabase.transaction {
        requireOwner(account.key)
        rawQuery("SELECT synced, platforms, total, issue FROM snapshot", null).use { state ->
            check(state.moveToFirst())
            val games = rawQuery("SELECT $fields FROM rom ORDER BY id", null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.game(account.key)) }
            }
            if (games.size != state.getInt(2)) throw ConnectionIssue(Problem.CACHE)
            RemoteSnapshot(account.key, games, state.getInt(1), state.getLong(0),
                Problem.entries.find { it.name == state.getString(3) })
        }
    }

    fun mark(owner: String, problem: Problem) = writableDatabase.transaction {
        requireOwner(owner)
        execSQL("UPDATE snapshot SET issue=?", arrayOf(problem.name))
    }

    fun replace(next: RemoteSnapshot, ensureActive: () -> Unit = {}) = writableDatabase.transaction {
        requireOwner(next.owner)
        require(next.syncedAt > 0 && next.platforms >= 0)
        delete("rom", null, null)
        compileStatement("""
            INSERT INTO rom(id,platform_id,slug,system,title,filename,summary,size,cover,facts,file_sha1)
            VALUES(?,?,?,?,?,?,?,?,?,?,?)
        """.trimIndent()).use { insert ->
            next.games.forEach { game ->
                ensureActive()
                require(game.identity.owner == next.owner)
                insert.clearBindings()
                insert.bindLong(1, game.id)
                insert.bindLong(2, game.platform.id)
                insert.bindString(3, game.platform.slug)
                insert.bindString(4, game.platform.name)
                insert.bindString(5, game.title)
                insert.bindString(6, game.filename)
                insert.bindString(7, game.summary)
                game.size?.let { insert.bindLong(8, it) }
                game.cover?.let { insert.bindString(9, it.relative) }
                insert.bindString(10, game.facts)
                game.fileSha1?.let { insert.bindString(11, it) }
                insert.executeInsert()
            }
        }
        execSQL("DELETE FROM preview WHERE ref NOT IN (SELECT cover FROM rom WHERE cover IS NOT NULL)")
        execSQL("UPDATE snapshot SET synced=?,platforms=?,total=?,issue=NULL",
            arrayOf<Any>(next.syncedAt, next.platforms, next.games.size))
        ensureActive()
    }

    fun image(owner: String, ref: CoverRef): ByteArray? = readableDatabase.rawQuery(
        "SELECT image FROM preview, snapshot WHERE owner=? AND ref=?", arrayOf(owner, ref.relative),
    ).use { if (it.moveToFirst()) it.getBlob(0) else null }

    fun saveImage(owner: String, ref: CoverRef, bytes: ByteArray) = writableDatabase.transaction {
        requireOwner(owner)
        require(bytes.size in 1..com.cocoaprime.moment.catalog.Artwork.MAX_STORED_BYTES)
        // A late fetch cannot reintroduce an image that disappeared on refresh or sign-out.
        execSQL("""
            INSERT OR REPLACE INTO preview(ref,image)
            SELECT ?,? WHERE EXISTS(SELECT 1 FROM rom WHERE cover=?)
        """.trimIndent(), arrayOf(ref.relative, bytes, ref.relative))
        var count = 0L
        val evict = mutableListOf<Long>()
        rawQuery("SELECT rowid,length(image) FROM preview ORDER BY rowid DESC", null).use {
            while (it.moveToNext()) {
                count += it.getLong(1)
                if (count > 32L * 1024 * 1024) evict.add(it.getLong(0))
            }
        }
        evict.forEach { execSQL("DELETE FROM preview WHERE rowid=?", arrayOf(it)) }
    }

    companion object {
        @Volatile private var instance: RemoteCache? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: RemoteCache(context.applicationContext).also { instance = it }
        }
    }
}
