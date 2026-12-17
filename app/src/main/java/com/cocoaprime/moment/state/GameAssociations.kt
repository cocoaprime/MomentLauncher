package com.cocoaprime.moment.state

import androidx.compose.runtime.*
import com.cocoaprime.moment.catalog.*
import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.romm.discCandidate
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

internal class LinkCandidates(remote: RemoteGame, library: Library) {
    val games = library.games.filter {
        !it.missing && remote.comparable(it) && (remote.identity.owner to it.id) !in library.byInstallation
    }.sortedWith(compareByDescending<LocalGame> { it.name == remote.filename }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id })
    val rows = games.map { it.key }
    val position = rows.withIndex().associate { it.value to it.index }
}

/** File comparisons are cancellable until the short database commit starts. */
internal class GameAssociations(
    private val scope: CoroutineScope,
    private val store: LocalGameStore?,
    private val saved: (Library, Boolean) -> Unit,
) {
    var candidates by mutableStateOf<LinkCandidates?>(null)
        private set
    var selected by mutableStateOf<LocalGame?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var issue by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null
    private var comparing = AtomicBoolean(false)

    fun choose(remote: RemoteGame, library: Library) {
        issue = null
        candidates = LinkCandidates(remote, library)
        selected = candidates?.games?.firstOrNull()
    }

    fun select(key: String) {
        if (busy) return
        val items = candidates ?: return
        selected = items.games[items.position[key] ?: return]
        issue = null
    }

    fun leave() {
        if (busy) return
        candidates = null
        selected = null
        issue = null
    }

    fun clearIssue() { issue = null }

    fun compare(remote: RemoteGame, browser: RemoteBrowser? = null) {
        val repository = store ?: return
        val game = selected ?: return
        val size = remote.size ?: return
        if (busy || !remote.comparable(game)) return
        val gate = AtomicBoolean(true)
        comparing = gate
        busy = true
        progress = 0
        issue = null
        job = scope.launch {
            try {
                val library = withContext(Dispatchers.IO) {
                    var last = -1
                    val manifest = if (remote.discCandidate()) {
                        if (browser?.online != true) throw LibraryProblem("Refresh RoMM to compare the disc tracks.")
                        browser.manifest(remote)
                    } else null
                    repository.link(remote, game, manifest, beforeCommit = {
                        ensureActive()
                        if (!gate.compareAndSet(true, false)) throw CancellationException()
                    }) { bytes ->
                        ensureActive()
                        val percent = (bytes.toDouble() / size * 100).toInt()
                        if (percent != last) {
                            last = percent
                            launch(Dispatchers.Main.immediate) { if (comparing === gate) progress = percent }
                        }
                    }
                }
                saved(library, true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                issue = (error as? LibraryProblem)?.explanation
                    ?: "Could not compare or save these games. Check access and storage."
            } finally {
                gate.set(false)
                busy = false
            }
        }
    }

    fun cancel() {
        if (comparing.compareAndSet(true, false)) {
            issue = "Comparison cancelled. Nothing linked."
            job?.cancel()
        }
    }

    fun unlink(link: GameLink) {
        val repository = store ?: return
        if (busy) return
        busy = true
        issue = null
        job = scope.launch {
            try {
                val library = withContext(Dispatchers.IO) { repository.unlink(link) }
                saved(library, false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                issue = (error as? LibraryProblem)?.explanation ?: "Could not remove the link. Try again."
            } finally {
                busy = false
            }
        }
    }
}
