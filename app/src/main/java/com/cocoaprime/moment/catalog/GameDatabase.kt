package com.cocoaprime.moment.catalog

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.net.toUri

internal class GameDatabase(
    context: Context,
    name: String? = "library.db",
    private val legacy: SharedPreferences? = null,
) : SQLiteOpenHelper(context.applicationContext, name, null, 10, {
    // Android's default corruption handler deletes the database and retries an empty open.
    // Preserve the library for recovery. Let SQLite report the failure to the Retry screen.
}) {
    internal val app = context.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE game (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                platform TEXT NOT NULL,
                document_key TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL,
                uri TEXT NOT NULL
            )
        """.trimIndent())
        createFolder(db)
        addRecovery(db)
        addMetadata(db)
        createLinks(db)
        createTransfers(db)
        addScanReport(db)
        addTransferPlatform(db)
        addDiscEvidence(db)
        createUnlinked(db)
        // SQLiteOpenHelper commits creation and the one-time 0.3.0 import together.
        // Keep the reference even if its provider needs repair on first Play.
        val values = legacy?.all ?: return
        val name = values["name"] as? String ?: return
        val uri = (values["uri"] as? String)?.toUri() ?: return
        if (uri.scheme == "content" && !uri.authority.isNullOrBlank()) {
            db.insertOrThrow("game", null, gameValues(name, uri))
        }
    }

    private fun createFolder(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game ADD COLUMN child_uri TEXT")
        db.execSQL("""
            CREATE TABLE folder (
                id INTEGER PRIMARY KEY CHECK(id = 1),
                tree TEXT NOT NULL,
                name TEXT NOT NULL,
                matched INTEGER NOT NULL,
                skipped INTEGER NOT NULL
            )
        """.trimIndent())
    }

    private fun addRecovery(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game ADD COLUMN missing INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE folder ADD COLUMN unavailable INTEGER NOT NULL DEFAULT 0")
    }

    private fun addMetadata(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game ADD COLUMN title TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE game ADD COLUMN description TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE game ADD COLUMN artwork BLOB")
        db.execSQL("ALTER TABLE game ADD COLUMN art_version INTEGER NOT NULL DEFAULT 0")
    }

    private fun createLinks(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE game_link (
                owner TEXT NOT NULL,
                rom_id INTEGER NOT NULL,
                platform_id INTEGER NOT NULL,
                game_id INTEGER NOT NULL REFERENCES game(id) ON DELETE CASCADE,
                size INTEGER NOT NULL CHECK(size > 0),
                sha1 TEXT NOT NULL CHECK(length(sha1) = 40),
                PRIMARY KEY(owner, rom_id),
                UNIQUE(owner, game_id)
            )
        """.trimIndent())
        // Repairing the same document may change the URI used to reach it. Replacing the
        // underlying document or platform requires a new comparison even if the row survives.
        db.execSQL("""
            CREATE TRIGGER forget_replaced_game AFTER UPDATE OF document_key, platform ON game
            WHEN OLD.document_key <> NEW.document_key OR OLD.platform <> NEW.platform
            BEGIN DELETE FROM game_link WHERE game_id = OLD.id; END
        """.trimIndent())
    }

    private fun createTransfers(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE transfer (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                owner TEXT NOT NULL,
                rom_id INTEGER NOT NULL,
                platform_id INTEGER NOT NULL,
                filename TEXT NOT NULL,
                size INTEGER NOT NULL CHECK(size > 0),
                sha1 TEXT NOT NULL CHECK(length(sha1) = 40),
                ticket TEXT UNIQUE NOT NULL,
                phase TEXT NOT NULL,
                problem TEXT,
                game_id INTEGER UNIQUE REFERENCES game(id) ON DELETE RESTRICT,
                UNIQUE(owner, rom_id),
                CHECK((phase IN ('READY', 'REMOVING')) = (game_id IS NOT NULL))
            )
        """.trimIndent())
    }

    private fun addScanReport(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE folder ADD COLUMN scanned_at INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE folder ADD COLUMN review_count INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE folder ADD COLUMN review TEXT NOT NULL DEFAULT ''")
    }

    // RC7 and schema 7 only offered single GameCube RVZ transfers.
    private fun addTransferPlatform(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE transfer ADD COLUMN system TEXT NOT NULL DEFAULT 'gamecube'")
    }

    private fun addDiscEvidence(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game_link ADD COLUMN disc TEXT")
    }

    private fun createUnlinked(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE unlinked (
            owner TEXT NOT NULL, game_id INTEGER NOT NULL REFERENCES game(id) ON DELETE CASCADE,
            PRIMARY KEY(owner, game_id))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createFolder(db)
        if (oldVersion < 3) addRecovery(db)
        if (oldVersion < 4) addMetadata(db)
        if (oldVersion < 5) createLinks(db)
        if (oldVersion < 6) createTransfers(db)
        if (oldVersion < 7) addScanReport(db)
        if (oldVersion < 8) addTransferPlatform(db)
        if (oldVersion < 9) addDiscEvidence(db)
        if (oldVersion < 10) createUnlinked(db)
    }
}

internal fun gameValues(
    name: String, uri: android.net.Uri, platform: GamePlatform = GamePlatform.GAMECUBE,
) = ContentValues().apply {
    put("platform", platform.id)
    put("document_key", documentKey(uri))
    put("name", name)
    put("uri", uri.toString())
}

internal fun SQLiteDatabase.library(): Library {
    val games = rawQuery("""
        SELECT g.id, g.name, g.uri, g.child_uri, g.missing OR COALESCE(t.phase='REMOVING', 0),
               g.title, g.description, CASE WHEN g.artwork IS NULL THEN 0 ELSE g.art_version END, g.platform,
               t.ticket, t.owner, t.rom_id, t.size, t.sha1
        FROM game g LEFT JOIN transfer t ON g.id=t.game_id ORDER BY g.id
    """.trimIndent(), null).use {
        buildList {
            while (it.moveToNext()) add(LocalGame(
                it.getString(1), it.getString(2).toUri(), it.getLong(0), it.getString(3)?.toUri(), it.getInt(4) != 0,
                it.getString(5), it.getString(6), it.getLong(7),
                checkNotNull(GamePlatform.fromId(it.getString(8))),
                if (it.isNull(9)) null else InstalledCopy(
                    it.getString(9), it.getString(10), it.getLong(11), it.getLong(12), it.getString(13),
                ),
            ))
        }
    }
    val folder = rawQuery("SELECT tree, name, matched, skipped, unavailable, scanned_at, review_count, review FROM folder", null).use {
        if (it.moveToFirst()) GameFolder(it.getString(0).toUri(), it.getString(1), it.getInt(2), it.getInt(3),
            it.getInt(4) != 0, it.getLong(5), it.getInt(6), it.getString(7).lines().filter(String::isNotBlank))
        else null
    }
    val links = rawQuery("SELECT owner,rom_id,platform_id,game_id,size,sha1,disc FROM game_link", null).use {
        buildList {
            while (it.moveToNext()) add(GameLink(
                it.getString(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getString(5), it.getString(6),
            ))
        }
    }
    return Library(games, folder, links)
}

internal fun SQLiteDatabase.addLink(
    owner: String, romId: Long, platformId: Long, gameId: Long, file: FileFingerprint, disc: String? = null,
) {
    delete("unlinked", "owner=? AND game_id=?", arrayOf(owner, gameId.toString()))
    insertOrThrow("game_link", null, ContentValues().apply {
        put("owner", owner)
        put("rom_id", romId)
        put("platform_id", platformId)
        put("game_id", gameId)
        put("size", file.length)
        put("sha1", file.sha1)
        put("disc", disc)
    })
}
