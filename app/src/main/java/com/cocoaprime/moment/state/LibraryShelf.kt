package com.cocoaprime.moment.state

import com.cocoaprime.moment.catalog.Library
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.catalog.localPlatform
import com.cocoaprime.moment.romm.GameFile
import com.cocoaprime.moment.romm.wuaCandidate
import com.cocoaprime.moment.romm.discCandidate
import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.romm.RemoteSnapshot

enum class Availability(val label: String) {
    ALL("All sources"), LOCAL("On device"), DOWNLOAD("Downloadable"), REVIEW("Needs review"),
}

internal fun Library.availability(game: RemoteGame): Availability {
    val key = game.identity.owner to game.id
    val link = byRemote[key]
    val local = if (link == null) downloads[key] else byKey["game:${link.gameId}"]
    return when {
        link != null && (local == null || !link.matches(game, local)) -> Availability.REVIEW
        local != null && (local.missing || local.folderOnly && folder?.unavailable == true) -> Availability.REVIEW
        local != null -> Availability.LOCAL
        GameFile.unavailableReason(game) == null || game.wuaCandidate() || game.discCandidate() -> Availability.DOWNLOAD
        else -> Availability.REVIEW
    }
}

internal data class PlatformCard(
    val title: String, val platform: GamePlatform?, val serverId: Long?,
    val local: Int, val remote: Int, val samples: List<String>,
) {
    val key = platform?.id ?: serverId?.let { "server:$it" } ?: "all"
    val count get() = local + remote
}

internal val BrowseOptions.systemKey get() = platform?.id ?: serverSystem?.let { "server:$it" } ?: "all"

private fun Library.represented(game: RemoteGame, visible: Map<String, *>): Boolean {
    val key = game.identity.owner to game.id
    val link = byRemote[key]
    val paired = link?.let { byKey["game:${it.gameId}"] }
    return downloads[key]?.key in visible || paired != null && paired.key in visible && link.matches(game, paired)
}

/** Build once per library or snapshot. The same identity rule drives counts and the actual grid. */
internal fun Library.platformCards(snapshot: RemoteSnapshot?): List<PlatformCard> {
    val local = games.groupBy { it.platform }
    val remote = snapshot?.games.orEmpty().filterNot { represented(it, byKey) }
    val mapped = remote.groupBy { it.localPlatform }
    fun card(title: String, system: GamePlatform?, serverId: Long?,
             files: List<LocalGame>, records: List<RemoteGame>) =
        PlatformCard(title, system, serverId, files.size, records.size,
            (files.take(3).map { it.key } + records.take(3).map { it.key }).take(3))
    return buildList {
        add(card("All games", null, null, games, remote))
        for (system in GamePlatform.entries) {
            val files = local[system].orEmpty()
            val records = mapped[system].orEmpty()
            if (files.isNotEmpty() || records.isNotEmpty()) add(card(system.label, system, null, files, records))
        }
        for ((id, records) in mapped[null].orEmpty().groupBy { it.platform.id }) {
            add(card(records.first().platform.name, null, id, emptyList(), records))
        }
    }
}

/** The extra rows are references into one account's complete catalogue, never local installations. */
internal class LibraryShelf(
    local: BrowseResults, options: BrowseOptions, library: Library, snapshot: RemoteSnapshot?,
    favourites: Set<String> = emptySet(),
) {
    val remote = if (snapshot == null || options.filter in setOf(GameFilter.INSTALLED, GameFilter.RECENT, GameFilter.MISSING))
        emptyList() else snapshot.games.filter { game ->
            (options.serverSystem == null || options.serverSystem == game.platform.id) &&
                (options.platform == null || options.platform == game.localPlatform) &&
                (options.filter == GameFilter.ALL || options.filter.name == game.localPlatform?.name ||
                    options.filter == GameFilter.FAVOURITES && game.key in favourites) &&
                (options.query.isEmpty() || game.title.contains(options.query, true) ||
                    game.filename.contains(options.query, true) || game.platform.name.contains(options.query, true) ||
                    game.facts.contains(options.query, true)) &&
                !library.represented(game, local.position)
        }.sortedWith(compareBy<RemoteGame, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id })
    val rows = if (remote.isEmpty()) local.rows else local.games.map { it.key } + remote.map { it.key }
    val position = if (remote.isEmpty()) local.position else rows.withIndex().associate { it.value to it.index }
    val byKey = remote.associateBy { it.key }
}
