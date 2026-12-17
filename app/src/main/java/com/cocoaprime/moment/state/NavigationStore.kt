package com.cocoaprime.moment.state

import com.cocoaprime.moment.catalog.GamePlatform
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

enum class Page { CATALOGUE, LOCAL_DETAILS, DIAGNOSTICS, REMOVE_GAME, FOLDER, DISCONNECT, EDIT, SERVER,
    REMOTE, REMOTE_DETAILS, FOLDER_DOWNLOAD, LINK_PICKER, LINK_CONFIRM, UNLINK, DOWNLOAD, TRANSFERS, SETUP, EMULATORS, GAME_ROUTE,
}

data class NavigationState(
    val selection: String = "local",
    val page: Page = Page.CATALOGUE,
    val catalogueOnMain: Boolean = true,
    val playOnSecondDisplay: Boolean = false,
    val focus: Map<Page, String> = emptyMap(),
    val browse: BrowseOptions = BrowseOptions(),
    val favourites: Set<String> = emptySet(),
    val remote: RemoteChoice = RemoteChoice(),
    val serverFromRemote: Boolean = false,
    val localFromRemote: Boolean = false,
    // Entries using the opposite of the original M01 display preference.
    val alternateDisplay: Set<String> = emptySet(),
    val routes: Map<String, String> = emptyMap(),
    val positions: Map<String, String> = emptyMap(),
    val swapButtons: Boolean = false,
    val setupFrom: Page? = null,
)

/** Only user choices belong here. Android owns URI grants and display discovery. */
class NavigationStore(
    private val preferences: SharedPreferences,
    private val remotePreferences: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE),
        context.getSharedPreferences(REMOTE, Context.MODE_PRIVATE),
    )

    private fun remoteChoice(): RemoteChoice {
        val saved = remotePreferences.all
        return RemoteChoice(
            includeInLibrary = saved["includeInLibrary"] == true,
            descending = saved["descending"] == true,
            availability = Availability.entries.find { it.name == saved["availability"] } ?: Availability.ALL,
            owner = (saved["remoteOwner"] as? String).orEmpty(),
            selected = (saved["remoteId"] as? Long)?.takeIf { it > 0 },
            query = (saved["remoteQuery"] as? String).orEmpty().trim().take(BrowseOptions.QUERY_LIMIT),
            platform = (saved["remotePlatform"] as? Long)?.takeIf { it > 0 },
        )
    }

    // Existing selections, even with an empty library, count as a visit. No vault or network access.
    val offerSetup: Boolean get() = preferences.all.isEmpty() && remotePreferences.all.isEmpty()

    fun load(): NavigationState {
        val values = preferences.all
        val filter = GameFilter.entries.find { it.name == values["filter"] } ?: GameFilter.ALL
        val legacySystem = GamePlatform.entries.find { it.name == filter.name }
        return NavigationState(
            positions = (values["gridPositions"] as? Set<*>)?.filterIsInstance<String>()
                ?.associate { it.substringBefore('=') to it.substringAfter('=') }.orEmpty(),
            swapButtons = values["swapButtons"] == true,
            remote = remoteChoice(),
            routes = (values["routes"] as? Set<*>)?.filterIsInstance<String>()
                ?.filter { '=' in it }?.associate { it.substringBefore('=') to it.substringAfter('=') }.orEmpty(),
            serverFromRemote = values["serverFromRemote"] as? Boolean ?: false,
            localFromRemote = values["localFromRemote"] as? Boolean ?: false,
            setupFrom = when (values["setupFrom"]) {
                Page.CATALOGUE.name -> Page.CATALOGUE
                Page.DIAGNOSTICS.name -> Page.DIAGNOSTICS
                else -> null
            },
            selection = values["selection"] as? String ?: "local",
            page = Page.entries.find { it.name == values["page"] } ?: Page.CATALOGUE,
            catalogueOnMain = values["catalogueOnMain"] as? Boolean ?: true,
            playOnSecondDisplay = values["playOnSecondDisplay"] as? Boolean ?: false,
            focus = Page.entries.mapNotNull { page ->
                (values["focus_${page.name}"] as? String)?.let { page to it }
            }.toMap(),
            browse = BrowseOptions(
                query = (values["query"] as? String).orEmpty().trim().take(BrowseOptions.QUERY_LIMIT),
                filter = if (legacySystem == null) filter else GameFilter.ALL,
                serverSystem = (values["serverSystem"] as? Long)?.takeIf { it > 0 },
                platform = legacySystem ?: GamePlatform.fromId(values["gridPlatform"] as? String),
                alphabetical = values["alphabetical"] as? Boolean ?: false,
            ),
            favourites = (values["favourites"] as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty(),
            alternateDisplay = (values["alternateDisplay"] as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty(),
        )
    }

    fun save(state: NavigationState) {
        if (remoteChoice() != state.remote) {
            remotePreferences.edit {
                putBoolean("includeInLibrary", state.remote.includeInLibrary)
                remove("autoRefresh")
                putBoolean("descending", state.remote.descending)
                putString("availability", state.remote.availability.name)
                putString("remoteOwner", state.remote.owner)
                putString("remoteQuery", state.remote.query)
                putLong("remoteId", state.remote.selected ?: 0L)
                putLong("remotePlatform", state.remote.platform ?: 0L)
            }
        }
        preferences.edit {
            remove("hasRemoteChoice")
            putBoolean("serverFromRemote", state.serverFromRemote)
            putBoolean("localFromRemote", state.localFromRemote)
            putString("setupFrom", state.setupFrom?.name)
            putString("selection", state.selection)
            putString("page", state.page.name)
            putBoolean("catalogueOnMain", state.catalogueOnMain)
            putBoolean("playOnSecondDisplay", state.playOnSecondDisplay)
            putStringSet("gridPositions", state.positions.mapTo(mutableSetOf()) { "${it.key}=${it.value}" })
            putBoolean("swapButtons", state.swapButtons)
            putLong("serverSystem", state.browse.serverSystem ?: 0L)
            putString("gridPlatform", state.browse.platform?.id)
            putString("query", state.browse.query)
            putString("filter", state.browse.filter.name)
            putBoolean("alphabetical", state.browse.alphabetical)
            putStringSet("favourites", state.favourites)
            putStringSet("routes", state.routes.mapTo(mutableSetOf()) { "${it.key}=${it.value}" })
            putStringSet("alternateDisplay", state.alternateDisplay)
            Page.entries.forEach { putString("focus_${it.name}", state.focus[it]) }
        }
    }

    // Written only after Android accepts an emulator intent, including the private Dolphin session.
    // A stale navigation snapshot cannot undo a dispatch. IDs are never recycled.
    fun recent(): List<String> = (preferences.all["recent"] as? String).orEmpty()
        .split(',').filter { it.startsWith("game:") }.distinct().take(50)

    fun recordLaunch(gameId: Long) {
        if (gameId <= 0) return
        val rows = (listOf("game:$gameId") + recent()).distinct().take(50)
        preferences.edit { putString("recent", rows.joinToString(",")) }
    }

    companion object {
        const val NAME = "navigation"
        const val REMOTE = "remote_navigation"
    }
}
