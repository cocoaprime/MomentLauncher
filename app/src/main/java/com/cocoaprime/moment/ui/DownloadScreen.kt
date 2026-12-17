package com.cocoaprime.moment.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.download.*
import com.cocoaprime.moment.romm.GameFile
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.RemoteBrowser

private val quiet = Color(0xFFB1BDCC)
private val highlight = Color(0xFF9BE3C0)
private val warning = Color(0xFFFFC6AD)

internal fun DownloadItem.caption() = when {
    stopping -> if (active) "Cancelling…" else "Dismissing…"
    phase == Phase.QUEUED -> if (ticket == null) "Preparing…" else "Queued"
    phase == Phase.RECEIVING -> "Downloading  ·  $percent%"
    phase == Phase.VERIFYING -> "Verifying saved game  ·  $percent%"
    else -> "Needs attention"
}

@Composable
private fun Progress(item: DownloadItem) {
    val context = LocalContext.current
    Text(item.caption(), color = highlight, style = MaterialTheme.typography.titleMedium)
    if (item.phase != Phase.QUEUED) {
        LinearProgressIndicator(progress = { item.bytes.toFloat() / item.file.size }, modifier = Modifier.fillMaxWidth())
        Text("${Formatter.formatFileSize(context, item.bytes)} of ${Formatter.formatFileSize(context, item.file.size)}",
            color = quiet, fontSize = 14.sp)
    }
}

@Composable
private fun NotificationOption() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val permission = Manifest.permission.POST_NOTIFICATIONS
    var allowed by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    var asked by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        asked = true
    }
    if (!allowed) {
        if (asked) Text("Notifications are off. You can still check progress in Downloads.", color = quiet)
        else MenuButton("notifications", 100, { request.launch(permission) }, compact = true, outlined = true) {
            Text("Allow progress notifications")
        }
    }
}

/** Always show the actual queue on the other panel, even if another RoMM row was selected.
 * Read the same immutable snapshots as the active menu. No second requests, controls or navigator. */
@Composable
internal fun TransfersCompanion(rows: List<DownloadItem>) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("MOMENT  /  DOWNLOADS", color = highlight, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp)
        if (rows.isEmpty()) {
            Text("Queue empty", style = MaterialTheme.typography.headlineSmall)
            Text("Find saved games in your local library.", color = quiet)
            return@Column
        }
        val summary = rows.groupingBy { item ->
            when {
                item.stopping -> if (item.active) "cancelling" else "dismissing"
                !item.active -> "stopped"
                item.phase == Phase.VERIFYING -> "verifying"
                item.phase == Phase.RECEIVING -> "downloading"
                else -> "queued"
            }
        }.eachCount().entries.joinToString("  ·  ") { (label, count) -> "$count $label" }
        Text(summary, style = MaterialTheme.typography.titleLarge)
        for (item in rows) {
            val color = if (!item.active) warning else if (item.phase == Phase.QUEUED) quiet else highlight
            Surface(shape = MaterialTheme.shapes.medium, color = Color(0xFF1B2230)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("#${item.id.number}  ·  ${item.caption()}", fontWeight = FontWeight.SemiBold,
                        color = color, fontSize = 14.sp)
                    Text(item.file.filename, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.active && item.phase != Phase.QUEUED) {
                        LinearProgressIndicator(progress = { item.bytes.toFloat() / item.file.size },
                            modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransfersScreen(model: MomentViewModel, browser: RemoteBrowser) {
    val rows = model.transfers
    // An action can disappear asynchronously, even when the user never moved the D-pad.
    // Reconcile on changes to the controls, without scrolling on each progress tick.
    val controls = rows.map { Triple(it.id, it.active, it.stopping) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        key(controls, browser.busy, browser.online) {
            ReconcileMenuFocus()
            MenuButton("back", 0, { model.back() }, outlined = true) { Text("← Back to RoMM") }
        }
        Text("Downloads", style = MaterialTheme.typography.headlineMedium)
        Text(if (rows.isEmpty()) "No pending downloads. Find saved games in your local library."
             else "Up to two at once  ·  ${rows.size} of ${TransferQueue.LIMIT} slots in use",
            color = quiet, fontSize = 14.sp)
        model.notice?.let { Text(it, color = highlight) }
        NotificationOption()
        rows.forEachIndexed { index, item ->
            key(item.id) {
                val id = item.id.number
                val order = 10 + index * 2
                val record = browser.snapshot.byId[id]
                val changed = record?.let(GameFile::from) != item.file
                val linked = record?.let(model::linkFor) != null
                Surface(color = Color(0xFF1B2230), shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${item.file.platform.label.uppercase()}  ·  #$id", color = highlight, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(item.file.filename, fontWeight = FontWeight.SemiBold)
                        if (item.file !is GameFile) Text("Folder copy", color = quiet)
                        if (item.active) Progress(item)
                        else {
                            item.problem?.let { Text(it.guidance, color = warning) }
                            when {
                                item.file !is GameFile ->
                                    Text("Check the destination, then dismiss and choose Download again.", color = quiet)
                                linked -> Text("A local game is already linked. Dismiss this attempt.", color = quiet)
                                changed ->
                                    Text("This edition changed. Dismiss and review the new file.", color = quiet)
                                else -> Text("Dismiss and download again to your ROMs folder.", color = quiet)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MenuButton("${if (item.active) "cancel" else "dismiss"}:$id", order + 1,
                                { model.stopTransfer(item) }, enabled = !item.stopping, outlined = true, compact = true) {
                                Text(if (item.active) "Cancel download" else "Dismiss")
                            }
                        }
                    }
                }
            }
        }
    }
}
