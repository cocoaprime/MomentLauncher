package com.cocoaprime.moment.ui

import android.provider.DocumentsContract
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
import androidx.compose.ui.unit.dp
import com.cocoaprime.moment.state.FolderReview
import com.cocoaprime.moment.state.MomentViewModel

@Composable
internal fun FolderDownloadScreen(model: MomentViewModel, review: FolderReview) {
    val context = LocalContext.current
    val plan = review.plan
    val root = model.romRoot
    val library = model.folder?.tree
    val pickRoot = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null && model.folderReview === review) model.scanFolder(tree)
    }
    key(plan, root, model.scanning) { ReconcileMenuFocus() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MenuButton("back", 0, { model.back() }, outlined = true) { Text("← RoMM details") }
        Text(review.record.title, style = MaterialTheme.typography.headlineSmall)
        review.issue?.let { Text(it.guidance, color = Color(0xFFFFC6AD)) }
        if (plan == null) {
            if (review.issue == null) Text("Checking the files on RoMM…")
            return@Column
        }
        Text("${plan.system.label}  ·  ${Formatter.formatFileSize(context, plan.size)}")
        val system = plan.system.short
        Text("ROMs folder", style = MaterialTheme.typography.titleMedium)
        if (model.scanning) {
            Text("Checking the library…")
            MenuButton("cancel", 10, model::cancelScan) { Text("Cancel scan") }
            return@Column
        }
        model.fileError?.let { Text(it, color = Color(0xFFFFC6AD)) }
        if (root != null) {
            Text("${DocumentsContract.getTreeDocumentId(root)} / $system / ${plan.outputName}")
            Text("Game details and covers go in downloaded_media / $system.")
            MenuButton("save", 10, {
                model.confirmFolder(review, root)
            }, enabled = !model.writing && model.browser?.online == true && model.browser?.busy == false) { Text("Save to $system") }
            Text("To switch storage, use Start → Library folder → Change folder.")
        } else {
            Text(if (library == null) "Choose a main folder on your device or SD card. Moment scans it and remembers it for all systems."
                else "Allow downloads by selecting the same library folder again. To switch, use Change folder in the library.")
            Text("Games go in $system. Game details and covers go in downloaded_media / $system.")
            MenuButton("root", 10, { pickRoot.launch(library) }, enabled = !model.writing) {
                Text(if (library == null) "Choose ROMs folder" else "Reselect ROMs folder")
            }
        }
        Text("Allow 256 MiB spare. Existing files are never replaced.")
        Text("Follow progress in Downloads. You can leave this screen. The copy belongs to you and survives uninstall.",
            modifier = Modifier.menuControl("ownership", 30, onActivate = {}).padding(4.dp))
        plan.parts.forEachIndexed { i, part ->
            Text("${part.name}  ·  ${Formatter.formatFileSize(context, part.size)}",
                modifier = Modifier.menuControl("part$i", 40 + i, onActivate = {}).padding(4.dp))
        }
    }
}
