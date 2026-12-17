package com.cocoaprime.moment.state

import android.net.Uri
import androidx.compose.runtime.*
import com.cocoaprime.moment.download.*
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.*

internal class FolderReview(
    scope: CoroutineScope,
    private val account: ServerAccount,
    val record: RemoteGame,
    private val queue: TransferQueue,
    manifest: suspend (RemoteGame) -> FolderManifest,
    private val onSubmitted: () -> Unit,
) {
    var plan by mutableStateOf<FolderManifest?>(null)
        private set
    var issue by mutableStateOf<Problem?>(null)
        private set
    private val job = scope.launch {
        try {
            plan = withContext(Dispatchers.IO) { manifest(record) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            issue = error.asProblem()
        }
    }

    fun save(root: Uri) {
        val manifest = plan ?: return
        issue = queue.submit(account, FolderExport(manifest, root, useRoot = true))
        if (issue == null) onSubmitted()
    }

    fun cancel() = job.cancel()
}
