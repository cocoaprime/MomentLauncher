package com.cocoaprime.moment.download

import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

// Keep the original 30-minute budget for small jobs. Allow an extra half hour per
// additional 2 GiB for a large disc, including its verification pass. Socket timeouts still apply.
internal fun transferTimeoutMs(size: Long): Long =
    (1 + (size - 1) / (2L shl 30)).coerceIn(1L, 6L) * 30 * 60_000L

/** An immutable UI snapshot. A null ticket means the request has not reached storage yet. */
internal data class DownloadItem(
    val file: TransferContent,
    val ticket: String? = null,
    val phase: Phase = Phase.QUEUED,
    val bytes: Long = 0,
    val stopping: Boolean = false,
    val problem: Problem? = null,
) {
    val id get() = file.identity
    val percent get() = (bytes * 100 / file.size).toInt()
    val active get() = phase != Phase.FAILED
}

/** The service sees only counts, phase and progress. Never pass an account in an Intent. */
internal interface TransferHost {
    fun show(remaining: Int, phase: Phase, percent: Int, running: Int)
    fun finish()
}

/**
 * Process-scoped FIFO. Main serializes commands and UI publication. Reservations use a separate
 * short IO lock so a second item is durable while the first file is still being received.
 * Only the two oldest attempts can run. No worker is created by a cold restore.
 */
@MainThread
internal class TransferQueue(
    private val store: DownloadStore,
    private val startService: (() -> Unit)? = null,
    private val deadline: Long? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val reservations = Mutex()
    private val waiting = mutableListOf<Attempt>()
    private val failures = linkedMapOf<RemoteId, DownloadItem>()
    private var stoppingBatch = false
    private var loaded = false
    private var host: TransferHost? = null
    private var starting: Job? = null
    private val published = MutableStateFlow(0L)
    val revisions: StateFlow<Long> get() = published

    var items by mutableStateOf<List<DownloadItem>>(emptyList())
        private set

    private val savedFolders = MutableStateFlow(0L)
    val folderRevisions: StateFlow<Long> get() = savedFolders

    private class Attempt(val account: ServerAccount, val retry: DownloadItem?, file: TransferContent) {
        var row = DownloadItem(file)
        val turn = CompletableDeferred<Long>()
        val open = AtomicBoolean(true)
        var interruption: Problem? = null
        lateinit var worker: Job
    }

    suspend fun restore() {
        if (loaded) return
        val (previous, folders) = withContext(Dispatchers.IO) { store.failures() to store.folders.stopped() }
        if (loaded) return
        for (job in previous) {
            failures[job.file.identity] = DownloadItem(job.file, job.ticket, Phase.FAILED,
                problem = job.problem ?: Problem.DOWNLOAD_INTERRUPTED)
        }
        for (row in folders) failures.putIfAbsent(row.id, row)
        loaded = true
        publish()
    }

    fun submit(account: ServerAccount, file: TransferContent, retry: DownloadItem? = null): Problem? {
        val id = file.identity
        if (!loaded) return Problem.BUSY
        if (file is StoppedFolder) return Problem.FOLDER_INTERRUPTED
        if (account.key != id.owner) return Problem.CHANGED
        if (file is FolderExport && (retry != null || waiting.any {
                val other = it.row.file as? FolderExport
                other?.tree == file.tree && (!other.useRoot || !file.useRoot || other.platform == file.platform) &&
                    other.filename.equals(file.filename, ignoreCase = true)
            })) return Problem.DOWNLOAD_EXISTS
        if (retry != null && retry.file != file) return Problem.DOWNLOAD_CHANGED
        if (failures[id] != retry || waiting.any { it.row.id == id }) return Problem.DOWNLOAD_EXISTS
        if (retry == null && items.count { it.id.owner == id.owner } >= LIMIT) return Problem.DOWNLOAD_QUEUE_FULL
        if (startService != null && host == null && starting == null) {
            try {
                startService.invoke()
            } catch (_: Exception) {
                return Problem.DOWNLOAD_SERVICE
            }
            starting = scope.launch {
                delay(12_000)
                serviceUnavailable()
            }
        }
        failures.remove(id)
        val attempt = Attempt(account, retry, file)
        waiting.add(attempt)
        attempt.worker = scope.launch(start = CoroutineStart.LAZY) { run(attempt) }
        publish()
        attempt.worker.start()
        return null
    }

    fun attach(service: TransferHost) {
        starting?.cancel()
        starting = null
        host = service
        publish()
    }

    fun serviceUnavailable(service: TransferHost? = null) {
        if (service != null && service !== host) return
        starting?.cancel()
        starting = null
        host = null
        waiting.toList().forEach { stop(it, Problem.DOWNLOAD_SERVICE) }
    }

    private fun publish() {
        items = waiting.map { it.row } + failures.values
        val next = waiting.firstOrNull()
        if (next == null) {
            val service = host
            host = null
            service?.finish()
            return
        }
        val running = waiting.take(PARALLELISM)
        val rows = running.map { it.row }
        val phase = rows.firstOrNull { it.phase == Phase.RECEIVING }?.phase ?: rows.first().phase
        host?.show(waiting.size, phase, rows.sumOf { it.percent } / rows.size, rows.count {
            it.phase == Phase.RECEIVING || it.phase == Phase.VERIFYING
        })
        if (stoppingBatch || startService != null && host == null) return
        for (attempt in running) {
            if (attempt.row.ticket == null) break
            if (attempt.turn.isCompleted || attempt.row.stopping) continue
            // Reserve space for bytes the other worker has not written to this volume yet.
            val pending = running.filter { it !== attempt && it.turn.isCompleted &&
                it.row.file.volume == attempt.row.file.volume && it.row.phase != Phase.VERIFYING }
                .sumOf { it.row.file.size - it.row.bytes }
            attempt.turn.complete(pending)
        }
    }

    fun cancel(row: DownloadItem) {
        val attempt = waiting.firstOrNull { it.row.id == row.id && it.row.ticket == row.ticket } ?: return
        stop(attempt, Problem.DOWNLOAD_CANCELLED)
    }

    private fun stop(attempt: Attempt, reason: Problem) {
        // The same gate is closed inside the transaction which publishes the installation.
        if (!attempt.open.compareAndSet(true, false)) return
        attempt.interruption = reason
        attempt.row = attempt.row.copy(stopping = true)
        // Let an in-flight reservation return its ticket so cancellation can be recorded durably.
        if (attempt.row.ticket != null) attempt.worker.cancel()
        publish()
    }

    private fun stopAll(tasks: List<Attempt>, reason: Problem) {
        // Cancellation can publish synchronously. Never grant a newly freed slot mid-batch.
        stoppingBatch = true
        try {
            tasks.forEach { stop(it, reason) }
        } finally {
            stoppingBatch = false
            publish()
        }
    }

    suspend fun endSession(owner: String, forget: Boolean) {
        val tasks = waiting.filter { it.row.id.owner == owner }
        stopAll(tasks, Problem.DOWNLOAD_INTERRUPTED)
        tasks.map { it.worker }.joinAll()
        if (forget) {
            val old = failures.values.filter { it.id.owner == owner }
            old.forEach { dismiss(it) }
        }
    }

    suspend fun dismiss(item: DownloadItem) {
        if (failures[item.id] != item || item.stopping) return
        failures[item.id] = item.copy(stopping = true)
        publish()
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                item.ticket?.let {
                    if (item.file is GameFile) store.dismiss(item.id, it) else store.folders.clear(it)
                }
            }
            failures.remove(item.id)
        } catch (error: Exception) {
            failures[item.id] = item.copy(problem = error.downloadProblem())
        } finally {
            publish()
        }
    }

    private suspend fun run(attempt: Attempt) {
        val file = attempt.row.file
        var job: Transfer? = null
        var failure: Problem? = null
        try {
            val queued = if (file is GameFile) reservations.withLock {
                withContext(Dispatchers.IO) { store.enqueue(file, attempt.retry?.ticket) }
            } else null
            job = queued
            val ticket = queued?.ticket ?: withContext(Dispatchers.IO) {
                store.folders.begin(file as FolderExport)
            }
            attempt.row = attempt.row.copy(ticket = ticket)
            attempt.interruption?.let { throw ConnectionIssue(it) }
            publish()
            val pending = attempt.turn.await()
            withContext(Dispatchers.IO) {
                withTimeout(deadline ?: transferTimeoutMs(file.size)) {
                    var previous = -1
                    var state: Phase? = null
                    val claim = {
                        if (!attempt.open.compareAndSet(true, false)) throw CancellationException()
                    }
                    val progress: (Phase, Long) -> Unit = { phase, count ->
                        val percent = (count * 100 / file.size).toInt()
                        if (phase != state || previous != percent) {
                            state = phase
                            previous = percent
                            launch(Dispatchers.Main.immediate) {
                                if (!attempt.row.stopping && attempt in waiting) {
                                    attempt.row = attempt.row.copy(phase = phase, bytes = count)
                                    publish()
                                }
                            }
                        }
                    }
                    when (file) {
                        is GameFile -> store.install(attempt.account, checkNotNull(queued), claim, progress, pending)
                        is StoppedFolder -> error("Cannot dispatch an interrupted export")
                        is FolderExport -> store.export(attempt.account, file, pending, claim, progress)
                    }
                }
            }
        } catch (error: Exception) {
            failure = attempt.interruption ?: error.downloadProblem()
        }
        attempt.open.set(false)
        withContext(NonCancellable) {
            val reason = failure
            val reserved = job
            if (reason != null && reserved != null) {
                try {
                    val failed = withContext(Dispatchers.IO) { store.fail(reserved, reason) }
                    if (!failed) failure = null
                } catch (_: Exception) {
                    failure = Problem.DOWNLOAD_WRITE
                }
            }
            if (failure == null && file is FolderExport) {
                try {
                    withContext(Dispatchers.IO) { store.folders.clear(checkNotNull(attempt.row.ticket)) }
                } catch (_: Exception) {
                    failure = Problem.FOLDER_INTERRUPTED
                }
            }
            waiting.remove(attempt)
            if (failure == null) {
                if (file is FolderExport) savedFolders.value++ else published.value++
            } else {
                val ticket = attempt.row.ticket ?: attempt.retry?.ticket
                failures[file.identity] = DownloadItem(file, ticket, Phase.FAILED, problem = failure)
                // Do not keep sending a rejected credential for later items.
                if (failure in listOf(Problem.UNAUTHORIZED, Problem.FORBIDDEN, Problem.CHANGED, Problem.INACTIVE)) {
                    stopAll(waiting.filter { it.row.id.owner == file.identity.owner }, checkNotNull(failure))
                }
            }
            publish()
        }
    }

    companion object {
        const val PARALLELISM = 2
        const val LIMIT = PARALLELISM + 12
    }
}
