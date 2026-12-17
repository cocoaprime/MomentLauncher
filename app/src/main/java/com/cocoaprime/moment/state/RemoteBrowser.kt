package com.cocoaprime.moment.state

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.*

/** Saved independently of the local shelf. No credentials or server address in navigation. */
data class RemoteChoice(
    val owner: String = "",
    val selected: Long? = null,
    val query: String = "",
    val platform: Long? = null,
    val includeInLibrary: Boolean = false,
    val availability: Availability = Availability.ALL,
    val descending: Boolean = false,
) {
    val filtered get() = query.isNotEmpty() || platform != null || availability != Availability.ALL
}

internal class RemoteRows(
    snapshot: RemoteSnapshot,
    view: RemoteChoice,
    localTitle: (RemoteGame) -> String?,
    availability: (RemoteGame) -> Availability = { Availability.ALL },
) {
    val games = snapshot.games.filter { game ->
        (view.platform == null || view.platform == game.platform.id) &&
            (view.availability == Availability.ALL || availability(game) == view.availability) &&
            (view.query.isEmpty() || game.title.contains(view.query, ignoreCase = true) ||
                game.filename.contains(view.query, ignoreCase = true) ||
                game.platform.name.contains(view.query, ignoreCase = true) ||
                game.facts.contains(view.query, ignoreCase = true) ||
                localTitle(game)?.contains(view.query, ignoreCase = true) == true)
    }.sortedWith(compareBy<RemoteGame, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.filename }.thenBy { it.id }).let { if (view.descending) it.asReversed() else it }
    val rows = games.map { it.key }
    val position = rows.withIndex().associate { it.value to it.index }
}

/** One browser is shared by both displays. Restore cached selections independently of the foreground refresh. */
internal class RemoteBrowser(
    private val scope: CoroutineScope,
    private val repository: RemoteRepository,
    initial: RemoteChoice,
    private val localTitle: (RemoteGame) -> String?,
    private val availability: (RemoteGame) -> Availability = { Availability.ALL },
    private val changed: (RemoteChoice, String?) -> Unit,
) {
    enum class Stage { LOADING, IDLE, READING, STORING }

    val account get() = repository.account
    var snapshot by mutableStateOf(RemoteSnapshot(account.key))
        private set
    var choice by mutableStateOf(initial.takeIf { it.owner == account.key } ?: RemoteChoice(account.key))
        private set
    var results by mutableStateOf(RemoteRows(snapshot, choice, localTitle, availability))
        private set
    val selected get() = snapshot.byId[choice.selected]
    var stage by mutableStateOf(Stage.LOADING)
        private set
    var progress by mutableStateOf<PageProgress?>(null)
        private set
    var online by mutableStateOf(false)
        private set
    var problem by mutableStateOf<Problem?>(null)
        private set
    private var running: Job? = null
    var imageVersion by mutableIntStateOf(0)
        private set

    var refreshDue by mutableStateOf(true)
        private set
    private var refreshStarted = 0L

    // A periodic reconciliation also picks up removals offset by additions and older metadata edits.
    suspend fun pollCatalogue() {
        if (!online && problem !in setOf(Problem.NETWORK, Problem.TIMEOUT, Problem.BUSY, Problem.SERVER)) return
        var wait = 20_000L
        while (true) {
            delay(wait)
            if (busy || refreshDue) return
            val current = snapshot
            val changed = try {
                (online && SystemClock.elapsedRealtime() - refreshStarted >= 15 * 60_000L) ||
                    withContext(Dispatchers.IO) { repository.changed(current) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (busy || snapshot !== current) return
                problem = error.asProblem()
                if (problem in setOf(Problem.UNAUTHORIZED, Problem.FORBIDDEN, Problem.TLS, Problem.REDIRECT)) {
                    online = false
                    return
                }
                wait = (wait * 2).coerceAtMost(120_000L)
                continue
            }
            if (busy || snapshot !== current) return
            problem = null
            if (changed || !online) {
                requestRefresh()
                return
            }
            wait = 20_000L
        }
    }

    fun requestRefresh() {
        refreshDue = true
    }

    fun permissionDenied() {
        if (busy) return
        online = false
        problem = Problem.PERMISSION
        refreshDue = false
    }

    val busy get() = stage != Stage.IDLE
    val canCancel get() = stage == Stage.READING

    fun open() {
        if (running != null) return
        stage = Stage.LOADING
        running = scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { repository.restore() }
                problem = saved.issue
                publish(saved, choice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                problem = error.asProblem()
                changed(choice.copy(selected = null), "refresh")
            } finally {
                if (isActive) stage = Stage.IDLE
            }
        }
    }

    fun refresh() {
        if (busy) return
        refreshStarted = SystemClock.elapsedRealtime()
        refreshDue = false
        stage = Stage.READING
        progress = null
        problem = null
        running = scope.launch {
            try {
                val incoming = withContext(Dispatchers.IO) {
                    repository.refresh { step ->
                        withContext(Dispatchers.Main.immediate) {
                            progress = step
                            if (step.read == step.total) stage = Stage.STORING
                        }
                    }
                }
                ensureActive()
                publish(incoming, choice)
                imageVersion++
                online = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                online = false
                problem = error.asProblem()
            } finally {
                if (isActive) stage = Stage.IDLE
            }
        }
    }

    fun cancel() {
        if (!canCancel) return
        running?.cancel()
        online = false
        stage = Stage.IDLE
        problem = Problem.INTERRUPTED
    }

    fun pauseForSettings() {
        refreshDue = true
        cancel()
        online = false
    }

    fun dispose() {
        running?.cancel()
        online = false
    }

    fun select(key: String) {
        val game = results.position[key]?.let { results.games[it] } ?: return
        choice = choice.copy(selected = game.id)
        changed(choice, key)
    }

    fun search(query: String) = publish(snapshot,
        choice.copy(query = query.trim().take(BrowseOptions.QUERY_LIMIT)), selectFirst = true)

    fun clear() = publish(snapshot, choice.copy(query = "", platform = null, availability = Availability.ALL), selectFirst = true)

    /** A title or link can change while we are away from the list. Keep details pinned until Back. */
    fun recheckSearch() {
        if (stage != Stage.LOADING && (choice.query.isNotBlank() || choice.availability != Availability.ALL)) publish(snapshot, choice)
    }

    fun cycleAvailability() {
        val modes = Availability.entries
        publish(snapshot, choice.copy(availability = modes[(choice.availability.ordinal + 1) % modes.size]),
            keepFilter = true)
    }

    fun setLibrary(enabled: Boolean) {
        choice = choice.copy(includeInLibrary = enabled)
        changed(choice, null)
    }

    fun openFromLibrary(game: RemoteGame): Boolean {
        if (game.identity.owner != account.key || snapshot.byId[game.id] != game) return false
        publish(snapshot, choice.copy(query = "", platform = null, availability = Availability.ALL,
            selected = game.id), selectFirst = true)
        return true
    }

    fun changePlatform(id: Long?, remembered: Long?) =
        publish(snapshot, choice.copy(platform = id, selected = remembered), selectFirst = true)

    fun toggleSort() = publish(snapshot, choice.copy(descending = !choice.descending), selectFirst = true)

    private fun publish(
        next: RemoteSnapshot, view: RemoteChoice, selectFirst: Boolean = false, keepFilter: Boolean = false,
    ) {
        val options = view.copy(platform = view.platform?.takeIf { id -> next.systems.any { it.id == id } })
        val rows = RemoteRows(next, options, localTitle, availability)
        val old = next.byId[options.selected]?.takeIf { it.key in rows.position }
        val index = if (keepFilter || selectFirst) 0 else selected?.key?.let(results.position::get) ?: 0
        val selection = old ?: rows.games.getOrNull(index.coerceAtMost(rows.games.lastIndex))
        snapshot = next
        results = rows
        choice = options.copy(selected = selection?.id)
        val focus = when {
            keepFilter -> selection?.key ?: "clear"
            selectFirst || old == null -> selection?.key ?: if (choice.filtered) "clear" else "refresh"
            else -> null
        }
        changed(choice, focus)
    }

    fun cachedImage(game: RemoteGame) = repository.cachedImage(game)

    suspend fun image(game: RemoteGame, allowNetwork: Boolean, large: Boolean = false): Bitmap? = withContext(Dispatchers.IO) {
        try {
            repository.image(game, allowNetwork, large)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun manifest(game: RemoteGame) = repository.manifest(game)

    suspend fun details(game: RemoteGame) = withContext(Dispatchers.IO) {
        repository.details(game)
    }
}
