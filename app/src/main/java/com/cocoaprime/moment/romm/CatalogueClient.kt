package com.cocoaprime.moment.romm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal data class PageProgress(val read: Int, val total: Int, val pages: Int)

/** The only successful result is a complete, ordered, identity-checked snapshot. */
internal class CatalogueClient(
    private val api: ReadApi = RommHttp(),
    private val pageSize: Int = 50,
    private val now: () -> Long = System::currentTimeMillis,
) {
    init { require(pageSize in 1..1000) }

    private fun updatedAt(item: JSONObject) = try {
        // Older Android Instant parsers reject RoMM's numeric UTC offset.
        java.time.OffsetDateTime.parse(item.optString("updated_at")).toInstant()
    } catch (_: java.time.format.DateTimeParseException) {
        null
    }

    suspend fun changed(account: ServerAccount, snapshot: RemoteSnapshot): Boolean {
        val route = gamesRoute(1, 0) + "&order_by=updated_at&order_dir=desc&with_rom_id_index=false&with_char_index=false"
        val page = JSONObject(api.json(account.login, route))
        val total = page.integer("total")
        val items = page.getJSONArray("items")
        if (total !in 0..MAX_GAMES.toLong() || page.integer("offset") != 0L || page.integer("limit") != 1L ||
            items.length() != minOf(total, 1L).toInt()) incomplete()
        if (total != snapshot.games.size.toLong()) return true
        if (total == 0L) return false
        val item = items.getJSONObject(0)
        if (item.positiveId("id") !in snapshot.byId) return true
        val newest = updatedAt(item) ?: return false
        return snapshot.newestUpdate?.let { newest > it } ?: false
    }

    suspend fun fetch(
        account: ServerAccount,
        report: suspend (PageProgress) -> Unit = {},
    ): RemoteSnapshot = withTimeoutOrNull(150_000L) {
        val login = account.login
        verifyUser(JSONObject(api.json(login, "users/me")), account.userId)
        val platforms = readPlatforms(JSONArray(api.json(login, "platforms")))
        val games = ArrayList<RemoteGame>()
        var expected: Int? = null
        var pages = 0
        var characters = 0L
        var newest: java.time.Instant? = null
        do {
            currentCoroutineContext().ensureActive()
            val offset = games.size
            val route = gamesRoute(pageSize, offset) + "&order_by=id&order_dir=asc"
            val page = JSONObject(api.json(login, route))
            val total = page.integer("total")
            if (total > MAX_GAMES) throw ConnectionIssue(Problem.SIZE)
            if (total < 0 || page.integer("offset") != offset.toLong() ||
                page.integer("limit") != pageSize.toLong() ||
                expected != null && total != expected.toLong()) incomplete()
            expected = total.toInt()
            val items = page.getJSONArray("items")
            if (items.length() != minOf(pageSize, expected - offset)) incomplete()
            for (i in 0 until items.length()) {
                val json = items.getJSONObject(i)
                updatedAt(json)?.let { if (newest == null || it > newest) newest = it }
                val system = platforms[json.positiveId("platform_id")] ?: incomplete()
                val game = game(account, system, json)
                if (games.isNotEmpty() && games.last().id >= game.id) incomplete()
                characters += game.summary.length + game.title.length + game.filename.length + game.facts.length
                if (characters > MAX_CHARS) throw ConnectionIssue(Problem.SIZE)
                games.add(game)
            }
            pages++
            report(PageProgress(games.size, expected, pages))
        } while (games.size < expected)
        RemoteSnapshot(account.key, games, platforms.size, now(), newestUpdate = newest)
    } ?: throw ConnectionIssue(Problem.TIMEOUT)

    /** An open detail view must never be filled with a response for another edition. */
    suspend fun details(account: ServerAccount, current: RemoteGame): RemoteGame {
        if (current.identity.owner != account.key) throw ConnectionIssue(Problem.CHANGED)
        val raw = JSONObject(api.json(account.login, "roms/${current.id}"))
        val result = game(account, current.platform, raw)
        if (result.identity != current.identity || result.filename != current.filename ||
            result.size != current.size || result.fileSha1 != current.fileSha1) incomplete()
        return result
    }

    /** Always recheck the account and the single top-level file before requesting content. */
    suspend fun verifyDownload(account: ServerAccount, file: GameFile) {
        if (file.identity.owner != account.key) throw ConnectionIssue(Problem.CHANGED)
        val login = account.login
        verifyUser(JSONObject(api.json(login, "users/me")), account.userId)
        val rom = JSONObject(api.json(login, "roms/${file.identity.number}"))
        val files = rom.optJSONArray("files")
        val item = files?.optJSONObject(0)
        if (rom.positiveId("id") != file.identity.number || rom.positiveId("platform_id") != file.platformId ||
            rom.opt("platform_slug") != file.platform.slug || rom.opt("fs_name") != file.filename ||
            rom.integer("fs_size_bytes") != file.size || singleFileHash(rom, file.size) != file.sha1 ||
            files?.length() != 1 || item == null || item.opt("is_top_level") != true ||
            item.opt("missing_from_fs") != false || item.positiveId("rom_id") != file.identity.number ||
            item.opt("file_name") != file.filename || item.integer("file_size_bytes") != file.size ||
            (item.opt("sha1_hash") as? String)?.lowercase() != file.sha1) {
            throw ConnectionIssue(Problem.DOWNLOAD_CHANGED)
        }
    }

    suspend fun folderManifest(account: ServerAccount, game: RemoteGame): FolderManifest {
        if (account.key != game.identity.owner) throw ConnectionIssue(Problem.CHANGED)
        val single = GameFile.from(game)
        if (single != null) {
            verifyDownload(account, single)
            if (!safeFolderName(single.filename) || !safeFolderName(single.filename.substringBeforeLast('.')))
                throw ConnectionIssue(Problem.FOLDER_LAYOUT)
            return FolderManifest(game, listOf(FolderPart(game.id, single.filename, single.size, single.sha1)))
        }
        verifyUser(JSONObject(api.json(account.login, "users/me")), account.userId)
        val raw = JSONObject(api.json(account.login, "roms/${game.id}"))
        if (game.wuaCandidate()) {
            val files = raw.optJSONArray("files")
            val part = files?.optJSONObject(0)
            if (raw.positiveId("id") != game.id || raw.positiveId("platform_id") != game.platform.id ||
                raw.opt("platform_slug") != "wiiu" || raw.opt("fs_name") != game.filename ||
                raw.integer("fs_size_bytes") != game.size || raw.opt("has_file_on_disk") != true ||
                raw.opt("missing_from_fs") != false || raw.opt("has_simple_single_file") != true ||
                files?.length() != 1 || part == null || part.opt("is_top_level") != true ||
                part.opt("missing_from_fs") != false || part.positiveId("rom_id") != game.id ||
                part.opt("file_name") != game.filename || part.integer("file_size_bytes") != game.size ||
                (!raw.isNull("sha1_hash") && raw.opt("sha1_hash") != "") ||
                (!part.isNull("sha1_hash") && part.opt("sha1_hash") != ""))
                throw ConnectionIssue(Problem.DOWNLOAD_CHANGED)
            val hash = api.wuaDigest(account, game)
            return FolderManifest(game, listOf(FolderPart(game.id, game.filename, requireNotNull(game.size), hash)))
        }
        return discManifest(game, raw)
    }

    private fun readPlatforms(array: JSONArray): Map<Long, RemotePlatform> = buildMap {
        for (i in 0 until array.length()) {
            val json = array.getJSONObject(i)
            val id = json.positiveId("id")
            val display = json.text("display_name", 160).ifEmpty { json.text("name", 160) }
            val platform = RemotePlatform(id, json.text("slug", 80), display.ifEmpty { "System #$id" })
            if (put(id, platform) != null) incomplete()
        }
    }

    private fun game(account: ServerAccount, platform: RemotePlatform, json: JSONObject): RemoteGame {
        val id = json.positiveId("id")
        if (json.positiveId("platform_id") != platform.id) incomplete()
        val file = json.opt("fs_name") as? String ?: throw ConnectionIssue(Problem.RESPONSE)
        if (file.isBlank() || file.length > 1024 || file.any { it.isISOControl() }) {
            throw ConnectionIssue(Problem.RESPONSE)
        }
        val bytes = if (json.isNull("fs_size_bytes")) null else json.integer("fs_size_bytes")
        if (bytes != null && bytes < 0) throw ConnectionIssue(Problem.RESPONSE)
        val metadata = json.optJSONObject("metadatum")
        if (metadata != null && !metadata.isNull("rom_id") && metadata.positiveId("rom_id") != id) incomplete()
        val facts = listOfNotNull(
            metadata?.strings("genres"),
            metadata?.strings("developers"),
            json.strings("regions"),
            json.strings("languages"),
        ).joinToString("  ·  ")
        return RemoteGame(
            RemoteId(account.key, id), platform, json.text("name", 240).ifEmpty { file },
            file, json.text("summary", 8_192), bytes,
            CoverRef.parse(account.login.address, platform.id, id, json.opt("path_cover_small") as? String)
                ?: CoverRef.parse(account.login.address, platform.id, id, json.opt("path_cover_large") as? String),
            facts, singleFileHash(json, bytes),
        )
    }

    // Only the single-file contract has a comparable byte length and hash. Platform
    // conversions, archives, aggregate directories and RetroAchievements hashes are separate.
    private fun singleFileHash(json: JSONObject, length: Long?): String? {
        if (json.opt("has_simple_single_file") != true || json.opt("has_file_on_disk") != true ||
            json.opt("missing_from_fs") != false || length == null || length <= 0) return null
        val hash = (json.opt("sha1_hash") as? String)?.lowercase() ?: return null
        return hash.takeIf { SHA1.matches(it) && it.any { ch -> ch != '0' } }
    }

    private fun JSONObject.text(key: String, max: Int): String =
        (opt(key) as? String)?.trim()?.take(max).orEmpty()

    private fun JSONObject.strings(key: String): String? {
        val values = optJSONArray(key) ?: return null
        return (0 until minOf(5, values.length())).mapNotNull {
            (values.opt(it) as? String)?.trim()?.take(64)?.ifBlank { null }
        }.joinToString(", ").ifEmpty { null }
    }

    private fun incomplete(): Nothing = throw ConnectionIssue(Problem.CHANGED_LIST)

    companion object {
        // The in-memory index stays bounded even if the service reports an absurd total.
        private val SHA1 = Regex("[0-9a-f]{40}")
        private const val MAX_GAMES = 25_000L
        private const val MAX_CHARS = 16L * 1024 * 1024
    }
}
