package com.cocoaprime.moment.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cocoaprime.moment.catalog.*
import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.romm.GameFile
import com.cocoaprime.moment.romm.discCandidate
import com.cocoaprime.moment.romm.wuaCandidate
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import com.cocoaprime.moment.state.RemoteBrowser

private val accent = Color(0xFF9BE3C0)
private val muted = Color(0xFFB1BDCC)
private val warning = Color(0xFFFFC6AD)

@Composable
internal fun LinkScreen(model: MomentViewModel, remote: RemoteGame) {
    val state = model.associations
    if (model.page == Page.LINK_PICKER) {
        LinkPicker(model, remote)
        return
    }
    ReconcileMenuFocus()
    val unlink = model.page == Page.UNLINK
    val current = model.selectedLink
    val selected = state.selected
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (unlink) "Unlink this game?" else "Check both files", style = MaterialTheme.typography.headlineMedium)
        Text("RoMM  ·  ${remote.platform.name}  ·  #${remote.id}", color = accent, fontWeight = FontWeight.Bold)
        Text(remote.filename)
        if (unlink) {
            Text("This forgets the association for this RoMM account. The local entry, preferences and both files stay in place.", color = muted)
        } else {
            Text("Local copy  ·  ${selected?.platform?.label.orEmpty()}", color = accent, fontWeight = FontWeight.Bold)
            Text(selected?.name.orEmpty())
            val size = remote.size?.let { Formatter.formatFileSize(LocalContext.current, it) }.orEmpty()
            Text(if (remote.discCandidate()) "Moment will check the CUE and every BIN track ($size) against RoMM. No game files will be downloaded."
                else "Moment will read the local file and compare its size ($size) and SHA-1 with the RoMM record. Nothing is uploaded or copied.", color = muted)
        }
        if (state.busy && !unlink) {
            LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
        state.issue?.let { Text(it, color = warning) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MenuButton("back", 0, { model.back() }, outlined = true, enabled = !state.busy) { Text("Cancel") }
            if (unlink) {
                MenuButton("unlink", 10, { if (current != null) state.unlink(current) },
                    enabled = !state.busy && current != null) { Text("Unlink") }
            } else {
                MenuButton("compare", 10, {
                    if (state.busy) state.cancel() else state.compare(remote, model.browser)
                }, enabled = selected != null) {
                    Text(if (state.busy) "Cancel comparison  ·  ${state.progress}%" else "Compare and link")
                }
            }
        }
    }
}

@Composable
private fun LinkPicker(model: MomentViewModel, remote: RemoteGame) {
    val scope = LocalMenu.current
    val links = model.associations
    val matches = links.candidates
    BoxWithConstraints(Modifier.fillMaxSize()) {
        ReconcileMenuFocus()
        val reserved = 134.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
        val header = (maxHeight - reserved).coerceAtLeast(86.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.heightIn(max = header).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MenuButton("back", 0, { model.back() }, outlined = true) { Text("Cancel") }
                Text("Choose a local copy", style = MaterialTheme.typography.headlineSmall)
                Text(remote.filename, color = accent)
                Text("Only unlinked ${remote.platform.name} files of the same format are listed.", color = muted, fontSize = 14.sp)
            }
            if (matches == null || matches.games.isEmpty()) {
                Text("No eligible local files. Add the game in your local library first.", color = warning)
            } else NavigableRows(scope, matches.rows, matches.position, type = { "candidate" },
                footerLabel = "Review link") { index, focused ->
                val game = matches.games[index]
                val selected = game.id == links.selected?.id
                Row(Modifier.fillMaxWidth().rowFocus(focused)
                    .background(if (selected) Color(0xFF23423E) else Color(0xFF1B2230), RoundedCornerShape(14.dp))
                    .clickable { model.selectResult(game.key); model.reviewLink() }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GameArt(game, Modifier.size(54.dp), thumbnail = true)
                    Column(Modifier.weight(1f)) {
                        Text(game.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(game.name, color = muted, fontSize = 13.sp)
                        val source = when {
                            game.download != null -> "Download"
                            game.folderOnly -> "Folder"
                            else -> "File"
                        }
                        Text("$source  ·  Local #${game.id}", fontSize = 12.sp, color = accent)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalActions(
    model: MomentViewModel, browser: RemoteBrowser, record: RemoteGame, canLaunchOnSecondDisplay: Boolean,
    play: () -> Unit,
) {
    val link = model.linkFor(record)
    val local = model.linkedGame(record)
    val progress = model.verifyingLaunch
    val idle = !browser.busy && !model.writing && progress == null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val readable by produceState<Boolean?>(null, local, lifecycle, model.launchError) {
        value = null
        if (local != null && lifecycle == Lifecycle.State.RESUMED) value = model.canRead(local)
    }
    val canLaunch by produceState<Boolean?>(null, local, lifecycle, model.launchError) {
        value = if (local?.download != null && lifecycle == Lifecycle.State.RESUMED)
            model.downloadEmulatorAvailable(local) else null
    }
    val existing = model.installed(record)
    val unavailable = GameFile.unavailableReason(record)
    val missingCopy = link == null && existing?.missing == true
    val offer = link == null && existing == null && unavailable == null
    val transfer = model.transferFor(record)
    val status = when {
        transfer?.active == true -> transfer.caption()
        missingCopy -> "Download unavailable. Open local details to remove and retry."
        link == null && existing != null -> "Downloaded separately. Link your saved copy to play here."
        link == null -> "Remote only  ·  No linked local game"
        local == null -> "The RoMM file changed. Review the link before playing."
        readable == null -> "Checking local access…"
        local.download != null && readable == false -> "Download unavailable. Open local details to remove and retry."
        readable == false -> "Local file unavailable. Open local details to restore access."
        local.download != null && canLaunch == null -> "Checking emulator…"
        local.download != null && canLaunch == false -> "Saved in Moment. Check the selected emulator to play."
        local.download != null && model.launchError != null -> "Saved in Moment. Check the launch error below."
        local.download != null -> "Ready  ·  Saved in Moment  ·  ${local.name}"
        else -> "Linked  ·  ${local.name}"
    }
    val error = model.launchError
    Text(status, color = if (missingCopy || link != null && (local == null || readable == false)) warning else accent,
        fontWeight = FontWeight.SemiBold)
    model.notice?.let { Text(it, color = accent) }
    if (error != null) Text(error, color = warning)
    if (link == null) {
        if (transfer != null) {
            if (!transfer.active) {
                Text("Dismiss the stopped attempt in Downloads, then download again to your ROMs folder.",
                    color = warning)
            }
            MenuButton("download", 15, model::showTransfers, outlined = true) { Text("View downloads") }
            return
        }
        if (missingCopy) {
            MenuButton("localDetails", 5, model::inspectLocalCopy, enabled = idle, outlined = true) { Text("Local details") }
        }
        if (record.canCompare) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MenuButton("link", 10, model::chooseLink, enabled = idle && (!record.discCandidate() || browser.online), outlined = true) { Text("Link local game") }
            }
            if (offer) {
                if (!browser.online) Text("Refresh the RoMM library to download.", color = muted, fontSize = 13.sp)
            }
        }
        if (existing == null && (offer || record.discCandidate() || record.wuaCandidate())) {
            MenuButton("download", 15, model::reviewFolder, enabled = idle && browser.online) {
                Text("Download")
            }
            if (record.wuaCandidate()) Text("No RoMM checksum. Moment checks the archive’s own SHA-256 before saving. Use Cemu or Cidemu to play.", color = muted, fontSize = 13.sp)
            if (record.discCandidate()) Text("Already downloaded? Use Link local game to verify the existing CUE and all BIN tracks.",
                color = muted, fontSize = 13.sp)
        } else if (existing == null && unavailable != null) {
            Text(unavailable, color = muted, fontSize = 13.sp)
        }
        return
    }
    if (progress != null) {
        LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        Text("Checking the linked file before launch…", color = muted)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (local != null) {
            val route = model.route(local.platform, local.key)
            val profile = route?.adapter
            // Register the saved target during the short access check, but never launch
            // until this particular document has been read successfully.
            MenuButton("play", 10, {
                if (progress != null) model.cancelVerification?.invoke()
                else if (readable == true && (local.download == null || canLaunch != null)) play()
            }, enabled = progress != null || (profile != null && !model.writing && !local.missing && readable != false)) {
                Text(when {
                    progress != null -> "Cancel check  ·  $progress%"
                    profile == null -> "Direct launch unavailable"
                    local.missing -> "File unavailable"
                    readable == null || local.download != null && canLaunch == null -> "Checking access…"
                    readable != true -> "File unavailable"
                    else -> "Play in ${route.label}"
                })
            }
            if (canLaunchOnSecondDisplay && local.platform == GamePlatform.GAMECUBE) {
                MenuButton("display", 20, model::togglePlayDisplay, enabled = idle, outlined = true) {
                    Text(if (model.playOnSecondDisplay) "Display  ·  Second" else "Display  ·  Activity")
                }
            }
            MenuButton("localDetails", 30, model::inspectLocalCopy, enabled = idle, outlined = true) { Text("Local details") }
            MenuButton("favourite", 40, model::toggleFavourite, enabled = idle, outlined = true) {
                Text(if (model.isFavourite(local)) "★  Remove from favourites" else "☆  Add to favourites")
            }
        }
        MenuButton("unlink", 50, model::askUnlink, enabled = idle, outlined = true) {
            Text("Unlink", color = warning)
        }
    }
}
