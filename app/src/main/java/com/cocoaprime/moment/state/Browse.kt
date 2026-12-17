package com.cocoaprime.moment.state

import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.Library
import com.cocoaprime.moment.catalog.LocalGame

enum class GameFilter(val label: String) {
    ALL("All games"), FAVOURITES("Favourites"), RECENT("Recent"), MISSING("Missing"),
    GAMECUBE("GameCube"), DS("Nintendo DS"), THREE_DS("Nintendo 3DS"), PSP("PSP"), PSX("PlayStation"),
    GB("Game Boy"), GBC("Game Boy Color"), GBA("Game Boy Advance"), PS2("PlayStation 2"), SWITCH("Switch"),
    WIIU("Wii U"), SNES("Super Nintendo"), N64("Nintendo 64"), SMS("Sega Master System"),
    NES("NES"), GENESIS("Sega Mega Drive"), GG("Game Gear"), INSTALLED("Installed"),
}

data class BrowseOptions(
    val query: String = "",
    val filter: GameFilter = GameFilter.ALL,
    val alphabetical: Boolean = false,
    val platform: GamePlatform? = null,
    val serverSystem: Long? = null,
) {
    val restricted get() = query.isNotEmpty() || filter != GameFilter.ALL || platform != null || serverSystem != null

    fun results(library: Library, favourites: Set<String>, recent: List<String>): BrowseResults {
        if (serverSystem != null) return BrowseResults(emptyList(), offerImport = false)
        val source = when (filter) {
            GameFilter.ALL -> library.games
            GameFilter.FAVOURITES -> library.games.filter { it.key in favourites }
            GameFilter.RECENT -> recent.mapNotNull { library.byKey[it] }
            GameFilter.INSTALLED -> library.games.filterNot { it.missing || it.folderOnly && library.folder?.unavailable == true }
            GameFilter.MISSING -> library.games.filter { it.missing }
            else -> library.games.filter { it.platform.name == filter.name }
        }
        val system = if (platform == null) source else source.filter { it.platform == platform }
        val matches = if (query.isEmpty()) system else system.filter {
            it.title.contains(query, ignoreCase = true) || it.name.contains(query, ignoreCase = true)
        }
        val games = if (alphabetical) matches.sortedWith(
            compareBy<LocalGame, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id },
        ) else matches
        return BrowseResults(games, offerImport = !restricted)
    }

    companion object {
        const val QUERY_LIMIT = 100
    }
}

/** Complete keyboard order independent of which rows the lazy layout has composed. */
class BrowseResults(val games: List<LocalGame>, offerImport: Boolean) {
    val rows = buildList {
        games.forEach { add(it.key) }
        if (offerImport && games.isEmpty()) add("local")
    }
    val position = rows.withIndex().associate { it.value to it.index }
    fun neighbour(index: Int): String? = if (rows.isEmpty()) null else rows[index.coerceIn(rows.indices)]
}
