package com.cocoaprime.moment.download

import android.content.Context
import com.cocoaprime.moment.catalog.GameDatabase
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.romm.*
import org.json.JSONObject

/** Record an explicit attempt before dispatch, never its destination or a bearer token.
 * A crash spanning provider rename is ambiguous. Ask the user to scan, never retry or remove it. */
internal class FolderHistory(private val database: GameDatabase) {
    private val prefs by lazy {
        database.app.getSharedPreferences("exports_" + database.databaseName, Context.MODE_PRIVATE)
    }

    fun begin(file: FolderExport): String {
        val ticket = java.util.UUID.randomUUID().toString()
        val json = JSONObject().put("owner", file.identity.owner).put("id", file.identity.number)
            .put("platform", file.platform.id).put("name", file.filename).put("size", file.size)
        check(prefs.edit().putString(ticket, json.toString()).commit())
        return ticket
    }

    fun clear(ticket: String) {
        check(prefs.edit().remove(ticket).commit())
    }

    fun stopped(): List<DownloadItem> = prefs.all.mapNotNull { (ticket, value) ->
        runCatching {
            val json = JSONObject(value as String)
            val id = RemoteId(json.getString("owner"), json.getLong("id"))
            val system = checkNotNull(GamePlatform.fromId(json.getString("platform")))
            val size = json.getLong("size")
            val name = json.getString("name")
            require(size > 0 && safeFolderName(name))
            DownloadItem(StoppedFolder(id, system, name, size), ticket, Phase.FAILED,
                problem = Problem.FOLDER_INTERRUPTED)
        }.getOrNull()
    }
}
