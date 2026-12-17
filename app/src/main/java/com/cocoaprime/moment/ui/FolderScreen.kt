package com.cocoaprime.moment.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cocoaprime.moment.state.MomentViewModel

@Composable
internal fun FolderScreen(model: MomentViewModel, onChoose: () -> Unit) {
    val source = model.folder
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        MenuButton("back", 0, onClick = { model.back() }, outlined = true) {
            Text(if (model.inSetup) "← Quick setup" else "← Back to library")
        }
        Text("LIBRARY FOLDER", color = Color(0xFF9BE3C0), fontWeight = FontWeight.Bold)
        Text(source?.name ?: "Choose a folder", style = MaterialTheme.typography.headlineMedium)
        if (source != null) {
            Text("Last complete scan · ${source.matched} matched · ${source.skipped} skipped · ${source.reviewCount} for review")
            if (source.scannedAt > 0) Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.scannedAt)))
            if (source.unavailable) {
                Text("The last list is still here. Check storage or reselect the same folder.",
                    color = Color(0xFFFFC6AD))
            }
        }
        Text("Choose the main folder containing your games. Moment checks subfolders when you return. " +
            "On device or SD card, select your ROMs folder to save downloads by system (GC, PSP, etc.) and game details and covers in downloaded_media. Existing games stay in place.", color = Color(0xFFB5C0D1))
        if (source != null && !model.scanning) {
            Text(if (model.romRoot == source.tree) "ROM downloads and media enabled"
                else "Read only · Reselect this folder to allow downloads and media.")
        }
        model.fileError?.let { Text(it, color = Color(0xFFFFC6AD)) }
        model.mediaIssue?.let { Text(it, color = Color(0xFFFFC6AD)) }
        model.notice?.let { Text(it, color = Color(0xFF9BE3C0)) }
        if (model.inSetup && source?.matched == 0 && !model.scanning) {
            Text("No supported games found. Check the folder, or go back and choose a single file.",
                color = Color(0xFFFFC6AD))
        }
        if (model.scanning) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Scanning… ${model.scanProgress} checks · Browse while Moment works.")
            MenuButton("cancel", 10, onClick = model::cancelScan, outlined = true) { Text("Cancel scan") }
        } else if (source == null) {
            MenuButton("tree", 10, onClick = onChoose) { Text("Choose library folder") }
        } else {
            MenuButton("scan", 10, onClick = { model.scanFolder(source.tree, picked = false) }) { Text("Rescan") }
            if (model.hasCatalogue && !source.unavailable && source.matched > 0) {
                model.metadataStatus?.let { Text(it, color = Color(0xFF9BE3C0)) }
                if (model.matchingMetadata) {
                    MenuButton("metadata", 15, onClick = model::cancelMetadata, outlined = true) { Text("Stop checking metadata") }
                } else {
                    MenuButton("metadata", 15, onClick = model::downloadMetadata, outlined = true) { Text("Download metadata from RoMM") }
                }
                if (model.alwaysDownloadMetadata) {
                    Text("Always download is on for this folder and RoMM account.")
                    MenuButton("askMetadata", 16, onClick = model::askBeforeMetadata, outlined = true) {
                        Text("Ask before downloading metadata")
                    }
                } else {
                    Text("Rescan checks the download folders automatically. Include other games to find matching titles, descriptions and covers. Your edits stay in place.")
                }
            }
            MenuButton("tree", 20, onClick = onChoose, outlined = true) { Text("Reselect folder") }
            MenuButton("change", 25, onClick = onChoose, outlined = true) { Text("Change folder") }
            Text("Changing folders keeps your entries and preferences. Games outside the new folder may need to be reconnected.")
            MenuButton("disconnect", 30, onClick = model::askToDisconnect, outlined = true) {
                Text("Disconnect folder", color = Color(0xFFFFC6AD))
            }
        }
        if (source != null && source.reviewCount > 0) {
            Text("NEEDS REVIEW · First ${source.review.size} of ${source.reviewCount}", color = Color(0xFFFFC6AD))
            source.review.forEachIndexed { index, message ->
                Text(message, modifier = Modifier.fillMaxWidth().menuControl("review$index", 100 + index, onActivate = {}).padding(12.dp))
            }
        }
    }
}

@Composable
internal fun DisconnectScreen(model: MomentViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Disconnect ${model.folder?.name}?", style = MaterialTheme.typography.headlineMedium)
        Text("Moment will forget ${model.games.count { it.folderOnly }} folder-only entries and their preferences. " +
            "Your files and games added individually will stay in place.")
        model.fileError?.let { Text(it, color = Color(0xFFFFC6AD)) }
        MenuButton("back", 0, onClick = { model.back() }, enabled = !model.writing) { Text("Cancel") }
        MenuButton("confirm", 10, onClick = model::disconnect, enabled = !model.writing, outlined = true) {
            Text("Disconnect folder", color = Color(0xFFFFC6AD))
        }
    }
}
