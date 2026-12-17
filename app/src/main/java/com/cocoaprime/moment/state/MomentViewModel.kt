package com.cocoaprime.moment.state

import com.cocoaprime.moment.launch.Route
import com.cocoaprime.moment.catalog.GamePlatform
import android.content.Context
import androidx.core.content.edit
import com.cocoaprime.moment.romm.sha256
import android.net.Uri
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cocoaprime.moment.catalog.CoverSize
import com.cocoaprime.moment.catalog.GameSelection
import com.cocoaprime.moment.catalog.GameLink
import com.cocoaprime.moment.catalog.canCompare
import com.cocoaprime.moment.catalog.matchFolder
import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.romm.GameFile
import com.cocoaprime.moment.romm.discCandidate
import com.cocoaprime.moment.romm.wuaCandidate
import com.cocoaprime.moment.download.DownloadItem
import com.cocoaprime.moment.catalog.Library
import com.cocoaprime.moment.catalog.LibraryProblem
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.catalog.LocalGameStore
import com.cocoaprime.moment.romm.AccountVault
import com.cocoaprime.moment.romm.Accounts
import com.cocoaprime.moment.romm.RemoteCache
import com.cocoaprime.moment.romm.RemoteRepository
import com.cocoaprime.moment.romm.RommConnection
import com.cocoaprime.moment.romm.ServerAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.cocoaprime.moment.catalog.GameMedia
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal enum class MetadataChoice { LATER, ONCE, ALWAYS }

/** One owner is passed to both the Activity and Presentation compositions. */
class MomentViewModel internal constructor(
    initial: NavigationState,
    private val persist: (NavigationState) -> Unit,
    private val store: LocalGameStore? = null,
    initialLibrary: Library = Library(),
    initialRecent: List<String> = emptyList(),
    private val accounts: Accounts? = null,
    private val repositoryFor: ((ServerAccount) -> RemoteRepository)? = null,
    private var offerSetup: Boolean = false,
    startOnPlatforms: Boolean = false,
) : ViewModel() {
    private var library by mutableStateOf(initialLibrary)
    private var navigation by mutableStateOf(if (store == null) initial.validated(library, offerSetup) else initial)
    private var recent = initialRecent
    private var indexed = library
    private var returnIndex = 0
    var results by mutableStateOf(navigation.browse.results(library, navigation.favourites, recent))
        private set
    // The durable snapshot changes on every input. A row change should not recompose
    // the page, all toolbar controls and the other screen's navigation chrome.
    val browse by derivedStateOf { navigation.browse }
    val filtering get() = browse.restricted
    var searching by mutableStateOf(false)
        private set
    val games get() = library.games
    val folder get() = library.folder
    internal var romRoot by mutableStateOf<Uri?>(null)
        private set
    private suspend fun refreshStorage(repository: LocalGameStore) {
        val tree = folder?.tree
        romRoot = withContext(Dispatchers.IO) {
            tree?.takeIf { com.cocoaprime.moment.catalog.RomStorage.writable(repository.database.app, it) }
        }
    }
    private val savingToFolder get() = store?.queue?.items.orEmpty().any {
        it.active && it.file is com.cocoaprime.moment.romm.FolderExport
    }
    val localGame get() = library.byKey[navigation.selection]
    val localSelected by derivedStateOf { shelfGame == null && (navigation.selection == "local" || localGame != null) }
    val page by derivedStateOf { navigation.page }
    val inSetup by derivedStateOf { navigation.setupFrom != null }
    val firstSetup get() = navigation.setupFrom == Page.CATALOGUE
    val catalogueOnMain by derivedStateOf { navigation.catalogueOnMain }
    val playOnSecondDisplay get() = navigation.playOnSecondDisplay xor
        ((launchGame?.key ?: navigation.selection) in navigation.alternateDisplay)

    var loading by mutableStateOf(false)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var importing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var fileError by mutableStateOf<String?>(null)
        private set
    var launchError by mutableStateOf<String?>(null)
        internal set
    var notice by mutableStateOf<String?>(null)
        private set

    private var scanSignal by mutableStateOf<CancellationSignal?>(null)
    var scanProgress by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    private var pendingRefresh: kotlinx.coroutines.Job? = null
    private var lastScanEnd: Long? = null
    val scanning get() = scanSignal != null
    val writing get() = importing || scanning || saving || associations.busy
    private var deferredPick: (() -> Unit)? = null
    private var remote: RommConnection? = null
    internal val updates = store?.let { com.cocoaprime.moment.update.AppUpdates(it.database.app, viewModelScope) }

    // Local play never waits on the vault or a catalogue request.
    internal fun connection(context: Context): RommConnection = remote ?: RommConnection(
        viewModelScope, accounts ?: AccountVault(context.applicationContext, cache = RemoteCache.get(context)),
        changedProfile = ::resetRemote,
        beforeProfileChange = { owner, forget -> store?.queue?.endSession(owner, forget) },
    ).also { remote = it }

    private val mediaLock = Mutex()
    private val media by lazy { store?.database?.let { GameMedia(it.app, it) } }
    internal var mediaIssue by mutableStateOf<String?>(null)
        private set

    private suspend fun writeMedia(tree: Uri, full: Boolean, write: suspend GameMedia.() -> Unit) {
        val writer = media ?: return
        mediaLock.withLock {
            if (romRoot != tree) return
            try {
                withContext(Dispatchers.IO) { writer.write() }
                if (full) mediaIssue = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mediaIssue = "Couldn’t save all game media. Check storage and reselect the ROMs folder. Your library is intact."
            }
        }
    }

    internal var browser by mutableStateOf<RemoteBrowser?>(null)
        private set
    internal val hasCatalogue by derivedStateOf { navigation.remote.owner.isNotBlank() }
    private val owner by derivedStateOf { navigation.remote.owner }
    // A failed wake refresh must not exchange the highlighted download for a local Play action.
    private var keepSnapshot by mutableStateOf(false)
    internal val combined by derivedStateOf {
        hasCatalogue && (browser?.online == true || navigation.remote.includeInLibrary || keepSnapshot)
    }
    private val source by derivedStateOf { browser?.snapshot?.takeIf { it.owner == owner } }
    private val catalogue by derivedStateOf {
        if (combined || browse.filter == GameFilter.FAVOURITES) source else null
    }
    internal val platforms by derivedStateOf { library.platformCards(if (combined) source else null) }
    private var homeRequested by mutableStateOf(startOnPlatforms && initial.page == Page.CATALOGUE)
    internal val atHome by derivedStateOf { homeRequested && page == Page.CATALOGUE && (games.isNotEmpty() || hasCatalogue) }
    private var homeKey by mutableStateOf(initial.browse.systemKey)
    internal val homeIndex get() = platforms.indexOfFirst { it.key == homeKey }.coerceAtLeast(0)
    internal fun highlightPlatform(index: Int) {
        if (atHome && gridEnabled) platforms.getOrNull(index)?.let { homeKey = it.key }
    }

    internal fun showPlatforms() {
        closeSheet()
        if (page == Page.REMOTE) showLocalLibrary()
        homeKey = browse.systemKey
        keepSnapshot = false
        homeRequested = true
    }

    internal fun openPlatform(card: PlatformCard) {
        if (!atHome || !gridEnabled || platforms[homeIndex].key != card.key) return
        keepSnapshot = browser?.online == true
        homeRequested = false
        changeBrowse(BrowseOptions(alphabetical = browse.alphabetical, platform = card.platform, serverSystem = card.serverId))
    }

    internal fun sampleRemote(key: String) = source?.byId?.get(key.removePrefix("rom:").toLongOrNull())
    internal val shelf by derivedStateOf { LibraryShelf(results, browse, library, catalogue, favourites) }
    private var remoteRow by mutableStateOf(initial.focus[Page.CATALOGUE]?.takeIf { it.startsWith("rom:") })
    internal val shelfGame by derivedStateOf {
        remoteRow?.let(shelf.byKey::get) ?: if (results.games.isEmpty()) shelf.remote.firstOrNull() else null
    }
    internal var fromShelf by mutableStateOf(false)
        private set

    internal fun toggleCombined() {
        if (!hasCatalogue) return
        val enabled = !combined
        keepSnapshot = false
        remoteRow = null
        val current = browser
        if (current == null) update(navigation.copy(remote = navigation.remote.copy(includeInLibrary = enabled)))
        else current.setLibrary(enabled)
        if (!enabled) focusControl(defaultControl())
    }

    val serverFromRemote get() = navigation.serverFromRemote
    val browsingRemote get() = page == Page.REMOTE || page == Page.REMOTE_DETAILS || linking || page == Page.FOLDER_DOWNLOAD || page == Page.TRANSFERS
    val localFromRemote get() = navigation.localFromRemote
    internal val linking get() = page == Page.LINK_PICKER || page == Page.LINK_CONFIRM || page == Page.UNLINK
    internal val associations = GameAssociations(viewModelScope, store, ::associationSaved)
    internal var verifyingLaunch by mutableStateOf<Int?>(null)
    internal var cancelVerification: (() -> Unit)? = null
    internal val selectedLink get() = browser?.selected?.let(::linkFor)
    internal fun linkFor(game: RemoteGame): GameLink? = library.byRemote[game.identity.owner to game.id]
    internal fun linkedGame(game: RemoteGame): LocalGame? {
        val link = linkFor(game) ?: return null
        return library.byKey["game:${link.gameId}"]?.takeIf { link.matches(game, it) }
    }
    internal val launchGame: LocalGame? get() = when {
        page == Page.REMOTE_DETAILS || page == Page.REMOTE -> browser?.selected?.let(::linkedGame)
        page == Page.CATALOGUE && shelfGame != null -> shelfGame?.let(::linkedGame)
        else -> localGame
    }

    internal suspend fun canRead(game: LocalGame) = withContext(Dispatchers.IO) {
        !game.missing && (store?.readableGame(game) != null || store == null)
    }

    internal suspend fun downloadEmulatorAvailable(game: LocalGame) = withContext(Dispatchers.IO) {
        store?.downloads?.emulatorAvailable(game) == true
    }

    internal fun installed(record: RemoteGame) = library.downloads[record.identity.owner to record.id]

    internal val transfers get() = store?.queue?.items.orEmpty().filter { it.id.owner == navigation.remote.owner }
    internal fun transferFor(record: RemoteGame) = store?.queue?.items?.firstOrNull { it.id == record.identity }
    private var transferOrigin = Page.REMOTE
    internal fun showTransfers() {
        if (!onGrid && page != Page.REMOTE_DETAILS) return
        transferOrigin = page
        update(navigation.copy(page = Page.TRANSFERS, focus = navigation.focus + (Page.TRANSFERS to "back")))
    }

    internal fun stopTransfer(item: DownloadItem) {
        if (page != Page.TRANSFERS || item.id.owner != browser?.account?.key) return
        val queue = store?.queue ?: return
        if (item.active) queue.cancel(item) else viewModelScope.launch { queue.dismiss(item) }
    }

    internal var folderReview by mutableStateOf<FolderReview?>(null)
        private set

    internal fun confirmFolder(review: FolderReview, root: Uri) {
        val server = browser ?: return
        if (page == Page.FOLDER_DOWNLOAD && folderReview === review && romRoot == root &&
            !writing && server.online && !server.busy && server.selected == review.record &&
            selectedLink == null && installed(review.record) == null && transferFor(review.record) == null)
            review.save(root)
    }

    internal fun reviewFolder() {
        val server = browser ?: return
        val record = server.selected ?: return
        if (page != Page.REMOTE_DETAILS || server.busy || !server.online || writing ||
            installed(record) != null || selectedLink != null || transferFor(record) != null ||
            (GameFile.from(record) == null && !record.discCandidate() && !record.wuaCandidate())) return
        val review = FolderReview(viewModelScope, server.account, record, store?.queue ?: return, server::manifest) {
            back()
            showTransfers()
        }
        folderReview = review
        update(navigation.copy(page = Page.FOLDER_DOWNLOAD,
            focus = navigation.focus + (Page.FOLDER_DOWNLOAD to "back")))

    }

    /** Progress is independent of the library. Re-read once after publication, allowing a concurrent
     * edit or scan to finish first. Never replace newer state or move an unrelated selection. */
    private suspend fun publishedDownload(repository: LocalGameStore) {
        while (true) {
            snapshotFlow { !loading && !writing }.first { it }
            if (loadFailed) return
            val previous = library
            val fresh = try {
                withContext(Dispatchers.IO) { repository.load() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "Saved. Reopen Moment to reload the library."
                return
            }
            if (loading || writing || previous !== library) continue
            library = fresh
            update(navigation)
            if (page == Page.REMOTE) browser?.recheckSearch()
            return
        }
    }

    internal fun chooseLink() {
        val record = browser?.selected ?: return
        if (page != Page.REMOTE_DETAILS || writing || browser?.busy != false ||
            !record.canCompare || linkFor(record) != null || transferFor(record)?.active == true) return
        clearFileError()
        associations.choose(record, library)
        update(navigation.copy(page = Page.LINK_PICKER, focus = navigation.focus + (Page.LINK_PICKER to "back")))
    }

    internal fun reviewLink() {
        if (page != Page.LINK_PICKER || associations.selected == null || writing) return
        associations.clearIssue()
        update(navigation.copy(page = Page.LINK_CONFIRM, focus = navigation.focus + (Page.LINK_CONFIRM to "back")))
    }

    internal fun askUnlink() {
        if (page != Page.REMOTE_DETAILS || selectedLink == null || writing || browser?.busy != false) return
        clearFileError()
        associations.clearIssue()
        update(navigation.copy(page = Page.UNLINK, focus = navigation.focus + (Page.UNLINK to "back")))
    }

    private fun associationSaved(result: Library, linked: Boolean) {
        library = result
        notice = if (linked) "File verified and linked." else "Unlinked. Both files are unchanged."
        update(navigation.copy(page = Page.REMOTE_DETAILS, focus = navigation.focus +
            (Page.REMOTE_DETAILS to if (linked) "localDetails" else "link")))
    }

    internal fun inspectLocalCopy() {
        if (page != Page.REMOTE_DETAILS || writing || verifyingLaunch != null) return
        // Allow recovery of an unlinked missing download, never use it as a Play target.
        val game = launchGame ?: browser?.selected?.let(::installed)
            ?.takeIf { selectedLink == null && it.missing } ?: return
        clearFileError()
        update(navigation.copy(
            selection = game.key, page = Page.LOCAL_DETAILS, localFromRemote = true,
            focus = navigation.focus + (Page.CATALOGUE to game.key) + (Page.LOCAL_DETAILS to "back"),
        ))
    }

    private fun resetRemote(replacement: ServerAccount?) {
        metadataJob?.cancel()
        metadataOffer = null
        metadataStatus = null
        browser?.dispose()
        browser = null
        keepSnapshot = false
        remoteRow = null
        fromShelf = false
        if (replacement?.key != navigation.remote.owner) {
            homeKey = "all"
            update(navigation.copy(positions = navigation.positions.filterNot { it.value.startsWith("rom:") || it.key.contains("server:") },
                browse = browse.copy(serverSystem = null),
                favourites = favourites.filterNotTo(mutableSetOf()) { it.startsWith("rom:") }, remote = RemoteChoice(owner = replacement?.key.orEmpty()),
                focus = navigation.focus - Page.REMOTE - Page.REMOTE_DETAILS - Page.TRANSFERS - Page.FOLDER_DOWNLOAD - Page.CATALOGUE))
        }
    }

    internal fun prepareRemote(context: Context, account: ServerAccount) {
        if ((!browsingRemote && !((page == Page.CATALOGUE || page == Page.LOCAL_DETAILS || page == Page.FOLDER) && navigation.remote.owner == account.key)) ||
            browser?.account?.key == account.key) return
        browser?.dispose()
        val repository = repositoryFor?.invoke(account) ?: RemoteRepository(account, RemoteCache.get(context),
            storedCover = { game -> romRoot?.let { media?.readCover(it, game) } },
            onCover = { game, bytes ->
                viewModelScope.launch {
                    val tree = romRoot ?: return@launch
                    writeMedia(tree, false) {
                        if (browser?.snapshot?.byId?.get(game.id) == game) cover(tree, game, bytes)
                    }
                }
            })
        val next = RemoteBrowser(viewModelScope, repository, navigation.remote,
            localTitle = { linkedGame(it)?.customTitle }, availability = { library.availability(it) }) { choice, focus ->
            if (browser?.account === account) {
                val lostDetails = page == Page.REMOTE_DETAILS && (navigation.remote.owner != choice.owner ||
                    navigation.remote.selected == null || navigation.remote.selected != choice.selected)
                if (lostDetails) fromShelf = false
                val targets = if (focus == null) navigation.focus else navigation.focus + (Page.REMOTE to focus)
                update(navigation.copy(remote = choice, focus = targets,
                    page = if (lostDetails) Page.REMOTE else page))
            }
        }
        browser = next
        next.open()
    }

    init {
        if (store != null) {
            loadLibrary()
            viewModelScope.launch {
                snapshotFlow { Triple(romRoot, library, browser?.snapshot) }.collect { (tree, saved, remote) ->
                    if (tree == null) mediaIssue = null
                    else if (tree == saved.folder?.tree && !saved.folder.unavailable) {
                        writeMedia(tree, true) { sync(tree, saved, remote, RemoteCache.get(store.database.app)) }
                    }
                }
            }
            viewModelScope.launch {
                store.queue.revisions.collect { if (it > 0) publishedDownload(store) }
            }
            viewModelScope.launch {
                store.queue.folderRevisions.collect { revision ->
                    if (revision > 0) {
                        snapshotFlow { !loading && !writing }.first { it }
                        notice = "Download verified. Games in your ROMs folder appear in the library. Scan other destinations separately."
                        if (!loadFailed) folder?.tree?.let { scanFolder(it, picked = false, automatic = true) }
                    }
                }
            }
        } else update(navigation)
    }

    fun loadLibrary() {
        val repository = store ?: return
        if (loading) return
        loading = true
        loadFailed = false
        viewModelScope.launch {
            try {
                repository.queue.restore()
                library = withContext(Dispatchers.IO) { repository.load() }
                refreshStorage(repository)
                update(navigation.validated(library, offerSetup))
                offerSetup = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                loadFailed = true
            } finally {
                loading = false
            }
            if (!loadFailed) {
                val pending = deferredPick
                deferredPick = null
                pending?.invoke()
            }
        }
    }

    private fun update(request: NavigationState, reindex: Boolean = false) {
        val previous = navigation
        val changedView = previous.browse != request.browse
        if (previous.page != request.page) {
            sheet = null
            if (request.page == Page.CATALOGUE || request.page == Page.REMOTE) menuReturn = null
        }
        if (changedView) remoteRow = request.focus[Page.CATALOGUE]?.takeIf { it.startsWith("rom:") }
        if (indexed !== library && request.favourites.any { it.startsWith("rom:") }) {
            val marked = request.favourites.mapTo(mutableSetOf()) { key ->
                if (!key.startsWith("rom:")) key else browser?.snapshot?.byId
                    ?.get(key.removePrefix("rom:").toLongOrNull())?.let(::linkedGame)?.key ?: key
            }
            if (marked != request.favourites) return update(request.copy(favourites = marked))
        }
        if (remoteRow != null && request.page == Page.CATALOGUE &&
            (indexed !== library || previous.page != request.page)) {
            val record = browser?.snapshot?.byId?.get(remoteRow?.removePrefix("rom:")?.toLongOrNull())
            val paired = record?.let(::linkedGame)
            if (paired != null) {
                remoteRow = null
                return update(request.copy(selection = paired.key, focus = request.focus + (Page.CATALOGUE to paired.key)))
            }
        }
        results.position[previous.selection]?.let { returnIndex = it }
        if (reindex || indexed !== library || changedView || previous.favourites !== request.favourites) {
            indexed = library
            results = request.browse.results(library, request.favourites, recent)
        }
        var next = request
        if (request.page == Page.CATALOGUE) {
            val selection = request.selection
            val invalid = selection.isNotEmpty() && selection !in results.position
            val remoteFocus = remoteRow != null && (keepSnapshot || browser?.online == true || request.remote.includeInLibrary || request.browse.filter == GameFilter.FAVOURITES)
            if (!remoteFocus && (changedView || (invalid && (results.rows.isNotEmpty() ||
                    previous.page != Page.CATALOGUE || previous.selection != selection ||
                    request.focus[Page.CATALOGUE] == null)))) {
                val key = if (!invalid) selection else results.neighbour(if (changedView) 0 else returnIndex)
                next = request.copy(selection = key ?: selection,
                    focus = request.focus + (Page.CATALOGUE to (key ?: "clear")))
            }
        }
        if (next.setupFrom != null && !next.page.isSetupStep) next = next.copy(setupFrom = null)
        if (previous == next) return
        navigation = next
        persist(next)
    }

    fun refreshRecent(value: List<String>) {
        if (value == recent) return
        recent = value
        if (!loading && !loadFailed) update(navigation, reindex = true)
    }

    fun beginSearch() {
        if ((!writing || scanning) && (page == Page.CATALOGUE || page == Page.REMOTE && browser != null)) searching = true
    }

    fun dismissSearch() { searching = false }

    fun search(query: String) {
        searching = false
        sheet = null
        if (page == Page.REMOTE) browser?.search(query)
        else {
            val base = if (atHome) BrowseOptions(alphabetical = browse.alphabetical) else browse
            homeRequested = false
            changeBrowse(base.copy(query = query.trim().take(BrowseOptions.QUERY_LIMIT)))
        }
    }

    internal enum class Sheet { VIEW, MENU }
    internal var sheet by mutableStateOf<Sheet?>(null)
        private set
    private var sheetFocus by mutableStateOf("")
    private var menuReturn: Pair<Page, Page>? = null
    internal val onGrid get() = page == Page.CATALOGUE || page == Page.REMOTE
    internal val swapButtons by derivedStateOf { navigation.swapButtons }
    internal val confirmLabel get() = if (swapButtons) "B" else "A"
    internal val backLabel get() = if (swapButtons) "A" else "B"
    internal fun swapButtons() = update(navigation.copy(swapButtons = !swapButtons))
    internal val gridRemote get() = if (page == Page.REMOTE) browser?.selected else shelfGame
    internal val gridKey get() = gridRemote?.key ?: if (page == Page.CATALOGUE)
        navigation.selection.takeIf { it in results.position && it != "local" } else null
    internal fun localAt(key: String) = library.byKey[key]
    internal fun remoteAt(key: String) = if (page == Page.REMOTE)
        browser?.snapshot?.byId?.get(key.removePrefix("rom:").toLongOrNull()) else shelf.byKey[key]

    internal var gridAccess by mutableStateOf<Pair<LocalGame, Boolean>?>(null)
    internal var gridProfiles by mutableStateOf<Set<com.cocoaprime.moment.launch.EmulatorProfile>?>(null)
    internal val gridEnabled get() = onGrid && sheet == null && !searching && metadataPromptCount == 0 &&
        !loading && !loadFailed && verifyingLaunch == null

    internal fun openSheet(value: Sheet) {
        if (!gridEnabled || page == Page.REMOTE && browser == null) return
        sheetFocus = if (value == Sheet.VIEW) "search" else "folder"
        sheet = value
    }

    internal fun closeSheet() { sheet = null }

    internal fun menuPage(open: () -> Unit) {
        val origin = page
        open()
        if (page != origin) menuReturn = origin to page
    }

    private fun BrowseOptions.slot() = "${filter.name}:${platform?.id ?: serverSystem?.let { "server:$it" }.orEmpty()}:${query.isNotEmpty()}"

    internal fun changeCollection(filter: GameFilter) {
        if (page == Page.REMOTE) showLocalLibrary()
        val base = if (atHome || filter == GameFilter.ALL) BrowseOptions(alphabetical = browse.alphabetical) else browse
        homeRequested = false
        changeBrowse(base.copy(filter = filter))
    }

    internal fun switchPlatform(delta: Int) {
        if (!gridEnabled) return
        if (atHome) {
            highlightPlatform(Math.floorMod(homeIndex + delta, platforms.size))
            return
        }
        if (page == Page.REMOTE) {
            val source = browser ?: return
            val ids = listOf(null) + source.snapshot.systems.map { it.id }
            val current = source.choice.platform
            val next = ids[Math.floorMod(ids.indexOf(current) + delta, ids.size)]
            val slot = "remote:${source.choice.availability}:"
            gridKey?.let { update(navigation.copy(positions = navigation.positions + ("$slot$current" to it))) }
            source.changePlatform(next, navigation.positions["$slot$next"]?.removePrefix("rom:")?.toLongOrNull())
        } else {
            val current = platforms.indexOfFirst { it.key == browse.systemKey }.coerceAtLeast(0)
            val next = platforms[Math.floorMod(current + delta, platforms.size)]
            changeBrowse(browse.copy(platform = next.platform, serverSystem = next.serverId))
        }
    }

    fun toggleSort() = changeBrowse(browse.copy(alphabetical = !browse.alphabetical))

    fun clearFilters() = changeBrowse(BrowseOptions(alphabetical = browse.alphabetical))

    private fun changeBrowse(options: BrowseOptions) {
        clearFileError()
        val current = gridKey
        val positions = if (current == null) navigation.positions else navigation.positions + (browse.slot() to current)
        val target = if (options.slot() != browse.slot()) positions[options.slot()] else current
        val key = target ?: current
        update(navigation.copy(browse = options, positions = positions,
            selection = key?.takeIf { it in library.byKey } ?: navigation.selection,
            focus = if (key == null) navigation.focus
                else navigation.focus + (Page.CATALOGUE to key)))
        if (remoteRow !in shelf.byKey) {
            remoteRow = null
            val match = navigation.selection.takeIf { it in results.position } ?: shelf.rows.firstOrNull()
            if (match != null && (focusedControl() != match || navigation.selection != match)) selectResult(match)
            else if (match == null) focusControl("clear")
        }
    }

    private val favourites by derivedStateOf { navigation.favourites }
    fun isFavourite(game: LocalGame) = game.key in favourites

    internal fun favourite(key: String) = key in favourites

    fun toggleFavourite() {
        val key = launchGame?.key ?: gridRemote?.key ?: return
        if (writing && !scanning) return
        val index = if (page == Page.CATALOGUE && browse.filter == GameFilter.FAVOURITES) shelf.position[key] else null
        val marked = navigation.favourites
        update(navigation.copy(favourites = if (key in marked) marked - key else marked + key))
        if (index != null) {
            val next = shelf.rows.getOrNull(index) ?: shelf.rows.lastOrNull()
            if (next != null) selectResult(next) else {
                remoteRow = null
                focusControl("clear")
            }
        }
    }

    fun selectResult(key: String) {
        when (page) {
            Page.REMOTE -> browser?.select(key)
            Page.LINK_PICKER -> {
                associations.select(key)
                focusControl(key)
            }
            Page.CATALOGUE -> if (key in shelf.byKey) {
                if (browser?.online == true) keepSnapshot = true
                remoteRow = key
                focusControl(key)
            } else if (key in results.position) selectRow(key)
            else -> Unit
        }
    }

    internal fun menuRows() = when (page) {
        Page.CATALOGUE -> shelf.rows
        Page.REMOTE -> browser?.results?.rows.orEmpty()
        Page.LINK_PICKER -> associations.candidates?.rows.orEmpty()
        else -> emptyList()
    }
    internal fun rowIndex(key: String) = when (page) {
        Page.CATALOGUE -> shelf.position[key]
        Page.REMOTE -> browser?.results?.position?.get(key)
        Page.LINK_PICKER -> associations.candidates?.position?.get(key)
        else -> null
    }

    fun defaultControl(): String = when (page) {
        Page.SETUP -> "folder"
        Page.CATALOGUE -> shelfGame?.key ?: navigation.selection.takeIf { it in shelf.position }
            ?: shelf.rows.firstOrNull() ?: navigation.selection.ifEmpty { "folder" }
        Page.REMOTE -> browser?.selected?.key ?: if (browser == null) "account" else "refresh"
        else -> "back"
    }
    fun focusedControl(): String = if (sheet != null) sheetFocus else navigation.focus[page] ?: defaultControl()

    fun focusControl(key: String) {
        if (sheet != null) { sheetFocus = key; return }
        if (verifyingLaunch != null && key != "play") cancelVerification?.invoke()
        update(navigation.copy(focus = navigation.focus + (page to key)))
    }

    fun importGame(readAndSave: () -> GameSelection) {
        if (loading || loadFailed) {
            // Android can deliver a picker result before the cold-start database read finishes.
            deferredPick = { importGame(readAndSave) }
            return
        }
        if (writing) return
        importing = true
        clearFileError()
        viewModelScope.launch {
            try {
                val chosen = withContext(Dispatchers.IO) { readAndSave() }
                library = chosen.library
                if (chosen.alreadyPresent) notice = "Already on your shelf. Opened the existing game."
                openPickerControl(chosen.game.key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = (failure as? LibraryProblem)?.explanation
                    ?: "Couldn’t save read access. Check the file and choose it again."
                if (page == Page.LOCAL_DETAILS) requestRepair(message)
                else fileError = message
            } finally {
                importing = false
            }
        }
    }

    fun editDetails() {
        if (writing || localGame == null) return
        clearFileError()
        navigateTo(Page.EDIT)
    }

    fun saveDetails(title: String, description: String) {
        val game = localGame ?: return
        save(game.id, "Details saved.") { it.edit(game.id, title, description) }
    }

    fun saveArtwork(id: Long, read: () -> ByteArray?) {
        save(id, "Artwork updated.") { it.setArtwork(id, read()) }
    }

    internal fun metadata(game: LocalGame): RemoteGame? {
        val link = library.byInstallation[owner to game.id] ?: return null
        return browser?.snapshot?.byId?.get(link.romId)?.takeIf { link.matches(it, game) }
    }

    internal fun coverLink(game: LocalGame): GameLink? =
        if (game.artVersion == 0L) library.byInstallation[owner to game.id] else null

    internal fun cachedCover(game: LocalGame, size: CoverSize) = store?.covers?.cached(game, size)

    /** Only the adjacent results in the current sort/filter, only local edits.
     * Cancelled by the artwork panel on selection change, play or dismissal. */
    internal suspend fun warmAdjacentCovers(game: LocalGame) {
        val view = results
        val index = view.position[game.key] ?: return
        for (i in intArrayOf(index + 1, index - 1)) {
            val neighbour = view.games.getOrNull(i) ?: continue
            if (neighbour.artVersion != 0L && cachedCover(neighbour, CoverSize.FULL) == null &&
                cachedCover(neighbour, CoverSize.PREVIEW) == null) {
                cover(neighbour, CoverSize.PREVIEW, null)
            }
        }
    }

    internal suspend fun cover(
        game: LocalGame, size: CoverSize, link: GameLink?,
    ): Bitmap? = withContext(Dispatchers.IO) {
        try {
            store?.covers?.load(game, size, link) ?: if (link != null && game.artVersion == 0L) {
                val server = browser
                metadata(game)?.let { server?.image(it, server.online, large = false) }
            } else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun save(id: Long, message: String, change: (LocalGameStore) -> Library) {
        val repository = store ?: return
        if (loading || loadFailed) {
            deferredPick = { save(id, message, change) }
            return
        }
        if (writing || localGame?.id != id || page != Page.EDIT) return
        clearFileError()
        saving = true
        viewModelScope.launch {
            try {
                library = withContext(Dispatchers.IO) { change(repository) }
                update(navigation)
                notice = message
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fileError = (failure as? LibraryProblem)?.explanation
                    ?: "Couldn’t save the change. Check your storage or choose another image."
            } finally {
                saving = false
            }
        }
    }

    fun showSetup() {
        if (page != Page.DIAGNOSTICS || writing) return
        clearFileError()
        update(navigation.copy(page = Page.SETUP, setupFrom = Page.DIAGNOSTICS,
            focus = navigation.focus + (Page.SETUP to "folder")))
    }

    fun finishSetup() {
        if (page == Page.SETUP && !importing) {
            clearFileError()
            navigateTo(Page.CATALOGUE)
        }
    }

    fun showFolder() {
        clearFileError()
        update(navigation.copy(page = Page.FOLDER, focus = navigation.focus +
            (Page.FOLDER to if (folder == null || folder?.unavailable == true) "tree" else "scan")))
    }

    /** Schedule only on entry to the foreground. Never poll on recomposition or selection. */
    fun foreground() {
        browser?.takeUnless { it.busy }?.requestRefresh()
        if (store == null || scanning) return
        pendingRefresh?.cancel()
        pendingRefresh = viewModelScope.launch {
            snapshotFlow { !loading && !writing }.first { it }
            val source = folder ?: return@launch
            if (loadFailed) return@launch
            val wait = lastScanEnd?.let { 15_000L - (android.os.SystemClock.elapsedRealtime() - it) } ?: 0L
            kotlinx.coroutines.delay(maxOf(850L, wait))
            snapshotFlow { !writing && verifyingLaunch == null }.first { it }
            if (!loading && !loadFailed && folder == source) {
                pendingRefresh = null
                scanFolder(source.tree, picked = false, automatic = true)
            }
        }
    }

    fun background() {
        pendingRefresh?.cancel()
        pendingRefresh = null
    }

    private data class MetadataOffer(val key: String, val ids: Set<Long>)
    private var metadataOffer by mutableStateOf<MetadataOffer?>(null)
    private val metadataPrefs by lazy {
        val database = checkNotNull(store).database
        database.app.getSharedPreferences("metadata_offers_" + database.databaseName, Context.MODE_PRIVATE)
    }
    internal val metadataPromptCount: Int get() {
        val offer = metadataOffer ?: return 0
        if (page != Page.CATALOGUE && page != Page.FOLDER || sheet != null || searching || writing || matchingMetadata ||
            verifyingLaunch != null || transfers.any { it.active } || browser?.online != true || browser?.busy != false) return 0
        return offer.ids.size
    }

    private var preferenceRevision by androidx.compose.runtime.mutableIntStateOf(0)
    internal val alwaysDownloadMetadata by derivedStateOf {
        preferenceRevision
        val tree = folder?.tree
        store != null && tree != null && hasCatalogue &&
            metadataPrefs.getBoolean("always_" + sha256("${navigation.remote.owner}/$tree"), false)
    }

    internal fun askBeforeMetadata() {
        val tree = folder?.tree ?: return
        val key = sha256("${navigation.remote.owner}/$tree")
        metadataPrefs.edit { remove("always_$key"); remove(key) }
        preferenceRevision++
    }

    internal fun answerMetadataPrompt(choice: MetadataChoice) {
        val offer = metadataOffer ?: return
        metadataOffer = null
        metadataPrefs.edit {
            putStringSet(offer.key, offer.ids.map { it.toString() }.toSet())
            if (choice == MetadataChoice.ALWAYS) putBoolean("always_${offer.key}", true)
        }
        preferenceRevision++
        if (choice != MetadataChoice.LATER) {
            notice = "Checking games for RoMM metadata…"
            // Use the completed traversal. Only compare games included in this offer.
            matchAfterScan(store ?: return, library, imports = true, only = offer.ids)
        }
    }

    private var metadataJob: kotlinx.coroutines.Job? = null
    internal var metadataStatus by mutableStateOf<String?>(null)
        private set
    internal var matchingMetadata by mutableStateOf(false)
        private set

    internal fun downloadMetadata() {
        val source = folder ?: return
        if (matchingMetadata || writing || page != Page.FOLDER) return
        if (browser?.online != true) browser?.requestRefresh()
        scanFolder(source.tree, picked = false, imports = true)
    }

    internal fun cancelMetadata() {
        metadataJob?.cancel()
        metadataStatus = "Stopped checking metadata. Verified links are kept."
    }

    // A scan can finish before the catalogue on cold start. Never hold the scanner or block
    // local play while waiting for a successful refresh, disc manifests or cover downloads.
    private fun matchAfterScan(repository: LocalGameStore, saved: Library, imports: Boolean,
                               automatic: Boolean = false, only: Set<Long>? = null) {
        if (!hasCatalogue || saved.games.none { it.childUri != null && !it.missing }) return
        val owner = navigation.remote.owner
        metadataJob = viewModelScope.launch {
            if (imports) metadataStatus = "Waiting for RoMM to refresh…"
            val server = snapshotFlow { browser?.takeIf {
                it.account.key == owner && !it.busy && !it.refreshDue && (it.online || imports)
            } }.first { it != null } ?: return@launch
            if (!server.online) {
                metadataStatus = "RoMM unavailable. Reconnect and try again."
                return@launch
            }
            matchingMetadata = true
            val snapshot = server.snapshot
            try {
                metadataStatus = "Checking local games against RoMM…"
                val key = sha256("$owner/${saved.folder?.tree}")
                val candidates = mutableSetOf<Long>()
                val linked = withContext(Dispatchers.IO) {
                    val always = !imports && metadataPrefs.getBoolean("always_$key", false)
                    repository.matchFolder(saved, snapshot, imports, { candidates.add(it) }, only, always, server::manifest)
                }
                if (linked.isNotEmpty()) publishedDownload(repository)
                val covers = if (imports) library.games.mapNotNull {
                    if (!it.missing && it.childUri != null && it.artVersion == 0L &&
                        (only == null || it.id in only)) metadata(it) else null
                } else linked
                var missing = 0
                for (record in covers) {
                    if (browser !== server || server.snapshot !== snapshot || !server.online) break
                    if (record.cover != null && server.image(record, true) == null) missing++
                }
                metadataStatus = "Linked ${linked.size} games · ${games.count {
                    it.childUri != null && !it.missing && owner to it.id !in library.byInstallation
                }} unlinked" + if (missing > 0) " · $missing covers unavailable" else ""
                if (only != null) notice = metadataStatus
                if (!imports && candidates.isNotEmpty() && browser === server) {
                    val previous = withContext(Dispatchers.IO) { metadataPrefs.getStringSet(key, emptySet()).orEmpty() }
                    val ids = candidates.filterTo(mutableSetOf()) { owner to it !in library.byInstallation }
                    if (ids.isNotEmpty() && (!automatic || ids.any { it.toString() !in previous })) {
                        metadataOffer = MetadataOffer(key, ids)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                metadataStatus = "Couldn’t finish checking metadata. Rescan to try again."
                if (only != null) notice = metadataStatus
            } finally {
                matchingMetadata = false
            }
        }
    }

    fun scanFolder(tree: Uri, picked: Boolean = true, replace: Boolean = false, automatic: Boolean = false,
                   imports: Boolean = false) {
        val repository = store ?: return
        if (loading || loadFailed) {
            deferredPick = { scanFolder(tree, picked, replace, automatic, imports) }
            return
        }
        if (writing) return
        if (replace && tree != folder?.tree && savingToFolder) {
            fileError = "Finish or cancel folder downloads before changing your ROMs folder."
            return
        }
        val signal = CancellationSignal()
        background()
        metadataJob?.cancel()
        metadataOffer = null
        metadataStatus = null
        scanProgress = 0
        scanSignal = signal
        if (!automatic) clearFileError()
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    repository.scan(tree, signal, picked, replace, automatic) { scanProgress = it }
                }
                val added = result.games.size - games.size
                matchAfterScan(repository, result, imports, automatic)
                library = result
                browser?.recheckSearch()
                refreshStorage(repository)
                // Never leave the current menu or change focus on an automatic refresh.
                val current = navigation
                if (current.selection == "local" && result.games.isNotEmpty() && page in listOf(Page.CATALOGUE, Page.FOLDER)) {
                    update(current.validated(result))
                } else update(current)
                if (!automatic && page == Page.FOLDER) {
                    val match = if (inSetup) games.firstOrNull { it.childUri != null && !it.missing } else null
                    if (match != null) {
                        selectRow(match.key)
                        navigateTo(Page.CATALOGUE)
                    } else focusControl("scan")
                }
                if (!automatic || added > 0) notice = "Added $added · ${games.count { it.missing }} missing · " +
                    "${result.folder?.matched} matched · ${result.folder?.reviewCount} for review"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OperationCanceledException) {
                notice = "Scan cancelled. Your library is unchanged."
            } catch (failure: Exception) {
                val retained = withContext(Dispatchers.IO) { runCatching { repository.load() }.getOrNull() }
                if (retained != null) {
                    library = retained
                    update(navigation)
                }
                fileError = (failure as? LibraryProblem)?.explanation
                    ?: "Scan failed. Your library is unchanged. Reconnect storage or reselect the folder."
                if (!automatic && page == Page.FOLDER) focusControl("tree")
            } finally {
                lastScanEnd = android.os.SystemClock.elapsedRealtime()
                scanSignal = null
            }
        }
    }

    fun cancelScan() {
        val signal = scanSignal ?: return
        viewModelScope.launch(Dispatchers.IO) { signal.cancel() }
    }

    override fun onCleared() {
        scanSignal?.cancel()
    }

    fun askToDisconnect() {
        if (folder == null || writing || page != Page.FOLDER) return
        clearFileError()
        update(navigation.copy(page = Page.DISCONNECT, focus = navigation.focus + (Page.DISCONNECT to "back")))
    }

    fun disconnect() {
        val repository = store ?: return
        val source = folder ?: return
        if (writing || page != Page.DISCONNECT) return
        metadataJob?.cancel()
        metadataOffer = null
        metadataStatus = null
        if (savingToFolder) {
            fileError = "Finish or cancel folder downloads before disconnecting."
            return
        }
        importing = true
        viewModelScope.launch {
            try {
                library = withContext(Dispatchers.IO) { repository.disconnect(source) }
                romRoot = null
                val keep = navigation.selection.takeUnless { it.startsWith("game:") && it !in library.byKey }
                    ?: (games.firstOrNull()?.key ?: "local")
                update(navigation.copy(
                    page = Page.CATALOGUE, selection = keep,
                    focus = navigation.focus + (Page.CATALOGUE to "folder") + (Page.FOLDER to "tree"),
                ).validated(library))
                notice = "Folder disconnected. Manual games and original files are unchanged."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                fileError = "Couldn’t disconnect the folder. Try again."
            } finally {
                importing = false
            }
        }
    }

    internal fun flagDownload(game: LocalGame) {
        if (game.download == null || library.byKey[game.key] != game) return
        library = library.copy(games = library.games.map { if (it.id == game.id) it.copy(missing = true) else it })
        update(navigation)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { store?.markUnavailable(game) }
        }
    }

    var deletingFile by mutableStateOf(false)
        private set

    fun askToDelete() {
        askToRemove()
        if (page == Page.REMOVE_GAME && !writing) deletingFile = true
    }

    fun askToRemove() {
        if (localGame == null || writing) return
        deletingFile = false
        clearFileError()
        update(navigation.copy(page = Page.REMOVE_GAME, focus = navigation.focus + (Page.REMOVE_GAME to "back")))
    }

    fun removeSelected() {
        val repository = store ?: return
        val game = localGame ?: return
        if (writing || page != Page.REMOVE_GAME) return
        val previousIndex = results.position[game.key] ?: 0
        val deleteFile = deletingFile
        importing = true
        viewModelScope.launch {
            try {
                library = withContext(Dispatchers.IO) { repository.remove(game, deleteFile) }
                val visible = browse.results(library, navigation.favourites, recent).games
                val nextKey = visible.getOrNull(previousIndex)?.key ?: visible.lastOrNull()?.key
                    ?: games.firstOrNull()?.key ?: "local"
                update(navigation.copy(
                    page = if (localFromRemote) Page.REMOTE_DETAILS else Page.CATALOGUE,
                    localFromRemote = false,
                    selection = nextKey,
                    routes = navigation.routes - game.key,
                    alternateDisplay = navigation.alternateDisplay - game.key,
                    favourites = navigation.favourites - game.key,
                    focus = navigation.focus + (Page.CATALOGUE to nextKey) + (Page.LOCAL_DETAILS to "back"),
                ))
                notice = if (deleteFile) "Game file deleted from this device. Your server is unchanged."
                    else if (game.download != null) "Download removed. Your server and imported files are unchanged."
                    else "Removed from Moment. The file is still on your device."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fileError = if (deleteFile) (failure as? LibraryProblem)?.explanation
                    ?: "Deletion incomplete. Check folder write access and rescan before retrying."
                    else if (game.download != null) "Removal incomplete. Check storage and retry."
                    else "Couldn’t remove this game. Your file is unchanged."
            } finally {
                importing = false
            }
        }
    }

    fun clearFileError() {
        fileError = null
        launchError = null
        notice = null
    }

    fun requestRepair(message: String) {
        fileError = message
        openPickerControl(localGame?.key ?: "local")
    }

    private fun openPickerControl(key: String) {
        homeRequested = false
        update(navigation.copy(
            selection = key,
            page = Page.LOCAL_DETAILS,
            focus = navigation.focus + (Page.CATALOGUE to key) +
                (Page.LOCAL_DETAILS to if (page == Page.SETUP) "play" else "picker"),
        ))
    }

    fun selectLocal() = selectRow(localGame?.key ?: games.firstOrNull()?.key ?: "local")

    fun selectGame(game: LocalGame) {
        if (library.byKey[game.key] == game) selectRow(game.key)
    }

    private fun selectRow(key: String) {
        remoteRow = null
        if (key != navigation.selection) clearFileError()
        update(navigation.copy(selection = key, focus = navigation.focus + (Page.CATALOGUE to key),
            browse = if (key in results.position) browse else BrowseOptions(alphabetical = browse.alphabetical)))
    }

    fun move(delta: Int) {
        results.neighbour((results.position[navigation.selection] ?: 0) + delta)?.let(::selectRow)
    }

    fun confirm() {
        if (atHome) {
            openPlatform(platforms[homeIndex])
            return
        }
        if (page == Page.LINK_PICKER) {
            reviewLink()
            return
        }
        if (page == Page.REMOTE && browser?.selected != null) {
            clearFileError()
            navigateTo(Page.REMOTE_DETAILS)
            return
        }
        if (page == Page.CATALOGUE) {
            val game = shelfGame
            if (game != null) {
                if (browser?.openFromLibrary(game) == true) {
                    remoteRow = game.key
                    fromShelf = true
                    update(navigation.copy(page = Page.REMOTE_DETAILS,
                        focus = navigation.focus + (Page.CATALOGUE to game.key) + (Page.REMOTE_DETAILS to "back")))
                }
                return
            }
        }
        if (page == Page.CATALOGUE && navigation.selection in results.position) {
            clearFileError()
            navigateTo(Page.LOCAL_DETAILS)
        }
    }

    fun showLocalLibrary() {
        if (page == Page.REMOTE) navigateTo(Page.CATALOGUE)
    }

    internal fun openHomeCatalogue() {
        viewModelScope.launch {
            snapshotFlow { !loading }.first { it }
            if (!loadFailed && hasCatalogue && !searching && !writing && verifyingLaunch == null &&
                page in setOf(Page.CATALOGUE, Page.LOCAL_DETAILS, Page.REMOTE_DETAILS, Page.DIAGNOSTICS)) {
                fromShelf = false
                showRemote()
            }
        }
    }

    fun showRemote() {
        if (writing && !scanning) return
        homeRequested = false
        clearFileError()
        navigateTo(Page.REMOTE)
    }

    fun showServer() {
        if (page != Page.DIAGNOSTICS && page != Page.REMOTE && page != Page.SETUP) return
        if (browser?.stage == RemoteBrowser.Stage.STORING) return
        browser?.pauseForSettings()
        update(navigation.copy(page = Page.SERVER, serverFromRemote = page == Page.REMOTE,
            focus = if (page == Page.SETUP) navigation.focus + (Page.SERVER to "back") else navigation.focus))
    }

    fun route(system: GamePlatform, key: String? = null) = Route.resolve(system, navigation.routes, key)

    fun hasRoute(key: String) = key in navigation.routes

    fun configureRoutes() {
        if (page == Page.DIAGNOSTICS) navigateTo(Page.EMULATORS)
        else if (page == Page.LOCAL_DETAILS && localGame != null) navigateTo(Page.GAME_ROUTE)
    }

    fun setRoute(system: GamePlatform, route: Route?) {
        val key = when (page) {
            Page.EMULATORS -> system.id
            Page.GAME_ROUTE -> localGame?.takeIf { it.platform == system }?.key ?: return
            else -> return
        }
        require(route == null || system in route.systems)
        val routes = if (route == null) navigation.routes - key else navigation.routes + (key to route.name)
        update(navigation.copy(routes = routes))
    }

    fun showDiagnostics() {
        if (!saving && !importing && !associations.busy && verifyingLaunch == null &&
            remote?.stage != RommConnection.Stage.SAVING) navigateTo(Page.DIAGNOSTICS)
    }

    fun back(): Boolean {
        // Back during a failed or pending upgrade must not rewrite the last working page.
        if (loading || loadFailed) return false
        if (page == Page.FOLDER_DOWNLOAD) {
            val review = folderReview
            review?.cancel()
            folderReview = null
        }
        if (verifyingLaunch != null) {
            cancelVerification?.invoke()
            return true
        }
        if (associations.busy) {
            associations.cancel()
            return true
        }
        if (searching) {
            dismissSearch()
            return true
        }
        if (sheet != null) {
            closeSheet()
            return true
        }
        val parent = menuReturn
        if (parent != null && parent.second == page && !saving && !importing && remote?.stage != RommConnection.Stage.SAVING) {
            menuReturn = null
            navigateTo(parent.first)
            if (page != Page.REMOTE || browser != null) sheet = Sheet.MENU
            return true
        }
        if (page == Page.CATALOGUE) {
            if (atHome) return false
            if (browse.query.isNotEmpty() || browse.filter != GameFilter.ALL) {
                changeBrowse(browse.copy(query = "", filter = GameFilter.ALL))
            } else if (games.isNotEmpty() || hasCatalogue) showPlatforms()
            else if (filtering) clearFilters() else return false
            return true
        }
        if (page == Page.REMOTE && browser?.choice?.filtered == true) {
            browser?.clear()
            return true
        }
        if (saving || remote?.stage == RommConnection.Stage.SAVING) return true
        if (importing && (page == Page.REMOVE_GAME || page == Page.DISCONNECT || page == Page.SETUP)) return true
        clearFileError()
        navigateTo(when (page) {
            Page.EMULATORS -> Page.DIAGNOSTICS
            Page.REMOVE_GAME, Page.EDIT, Page.GAME_ROUTE -> Page.LOCAL_DETAILS
            Page.DISCONNECT -> Page.FOLDER
            Page.SETUP -> navigation.setupFrom ?: Page.CATALOGUE
            Page.FOLDER -> if (inSetup) Page.SETUP else Page.CATALOGUE
            Page.SERVER -> when {
                inSetup -> Page.SETUP
                serverFromRemote -> Page.REMOTE
                else -> Page.DIAGNOSTICS
            }
            Page.REMOTE_DETAILS -> if (fromShelf) {
                fromShelf = false
                Page.CATALOGUE
            } else Page.REMOTE
            Page.TRANSFERS -> transferOrigin
            Page.LINK_PICKER, Page.UNLINK, Page.FOLDER_DOWNLOAD -> Page.REMOTE_DETAILS
            Page.LINK_CONFIRM -> Page.LINK_PICKER
            Page.LOCAL_DETAILS -> if (localFromRemote) Page.REMOTE_DETAILS else Page.CATALOGUE
            else -> Page.CATALOGUE
        })
        return true
    }

    fun swapRoles() = update(navigation.copy(catalogueOnMain = !catalogueOnMain))

    fun togglePlayDisplay() {
        val game = launchGame
        if (game == null) {
            update(navigation.copy(playOnSecondDisplay = !playOnSecondDisplay))
        } else {
            val choices = navigation.alternateDisplay
            update(navigation.copy(alternateDisplay =
                if (game.key in choices) choices - game.key else choices + game.key))
        }
    }

    private fun navigateTo(value: Page) {
        if (page == Page.SERVER && value != Page.SERVER) remote?.leave()
        if (linking && value != Page.LINK_PICKER && value != Page.LINK_CONFIRM) associations.leave()
        update(navigation.copy(page = value, localFromRemote = navigation.localFromRemote &&
            (value == Page.EDIT || value == Page.GAME_ROUTE || value == Page.REMOVE_GAME || value == Page.LOCAL_DETAILS)))
        if (value == Page.REMOTE) {
            fromShelf = false
            browser?.recheckSearch()
        }
    }
}

private val Page.isSetupStep get() = this == Page.SETUP || this == Page.SERVER ||
    this == Page.FOLDER || this == Page.DISCONNECT

private fun NavigationState.validated(library: Library, offerSetup: Boolean = false): NavigationState {
    // A legacy single document can exist without any of the newer navigation preferences.
    if (offerSetup && library.games.isEmpty() && library.folder == null) {
        return copy(page = Page.SETUP, setupFrom = Page.CATALOGUE, selection = "local")
    }
    val first = library.games.firstOrNull()?.key ?: "local"
    // RC7 allowed selection of a demonstration row even on unrelated pages.
    val retired = selection in setOf("solar", "lantern", "circuit", "moss")
    val key = if (selection == "local" || retired) first else selection
    val local = key == "local" || key in library.byKey
    val lost = !local && library.games.isNotEmpty()
    val mismatch = (page == Page.LOCAL_DETAILS && !local) || (retired && page == Page.LOCAL_DETAILS) ||
        ((page == Page.EDIT || page == Page.GAME_ROUTE) && key !in library.byKey)
    // Never restore a destructive confirmation, or offer Play for a vanished selection.
    val fallback = !local || mismatch || page == Page.REMOVE_GAME || page == Page.DISCONNECT
    return copy(
        selection = if (lost) "" else if (local) key else first,
        page = when {
            fallback -> Page.CATALOGUE
            page == Page.LINK_PICKER || page == Page.LINK_CONFIRM || page == Page.UNLINK ||
                page == Page.DOWNLOAD || page == Page.FOLDER_DOWNLOAD -> Page.REMOTE_DETAILS
            else -> page
        },
        localFromRemote = localFromRemote && !fallback && (page == Page.LOCAL_DETAILS || page == Page.EDIT || page == Page.GAME_ROUTE),
        setupFrom = setupFrom?.takeIf { !fallback && page.isSetupStep },
        focus = if (lost) (focus - Page.LOCAL_DETAILS) + (Page.CATALOGUE to "folder")
        else if (fallback) focus - Page.CATALOGUE else focus.mapValues { (p, value) ->
            if (p == Page.CATALOGUE && (value == "local" || (retired && value == selection))) first else value
        },
        routes = routes.filterKeys { !it.startsWith("game:") || it in library.byKey },
        alternateDisplay = alternateDisplay.intersect(library.byKey.keys),
        favourites = favourites.filterTo(mutableSetOf()) { it in library.byKey || remote.owner.isNotEmpty() && it.startsWith("rom:") },
    )
}
