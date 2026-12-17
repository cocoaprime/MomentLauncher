package com.cocoaprime.moment.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.state.*
import com.cocoaprime.moment.state.MomentViewModel.Sheet

@Composable
internal fun BoxScope.GridSheet(
    model: MomentViewModel, sheet: Sheet, dual: Boolean,
) {
    val server = model.browser
    val remote = model.page == Page.REMOTE
    val view = sheet == Sheet.VIEW
    val scope = LocalMenu.current
    ReconcileMenuFocus()
    Box(Modifier.matchParentSize().background(Ink.copy(alpha = .82f)).clickable { model.closeSheet() })
    Column(Modifier.align(Alignment.Center).arrive(sheet).padding(12.dp).widthIn(max = 430.dp).fillMaxWidth()
        .clip(RoundedCornerShape(18.dp)).background(Graphite).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (view) "View" else "Moment", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 23.sp)
            Text("${model.confirmLabel}  Choose     ${model.backLabel}  Back", color = Silver, fontSize = 13.sp,
                modifier = Modifier.clickable { model.closeSheet() }.heightIn(min = 48.dp).wrapContentHeight())
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable
            fun option(id: String, order: Int, label: String, enabled: Boolean = true, click: () -> Unit) {
                val focused = model.focusedControl() == id
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .menuControl(id, order, enabled, onActivate = click)
                    .clip(RoundedCornerShape(12.dp)).background(if (focused) Seafoam.copy(alpha = .12f) else Ink.copy(alpha = .38f))
                    .clickable(enabled = enabled, role = Role.Button) {
                        if (scope.active) { model.focusControl(id); click() }
                    }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), color = when {
                        !enabled -> Silver.copy(alpha = .45f)
                        focused -> Seafoam
                        else -> MaterialTheme.colorScheme.onSurface
                    }, fontWeight = FontWeight.Medium)
                    if (focused) Text("›", color = Seafoam, fontSize = 22.sp)
                }
            }
            if (view) {
                option("search", 0, "Search", !model.writing || model.scanning, model::beginSearch)
                val filters = listOf(GameFilter.ALL, GameFilter.FAVOURITES, GameFilter.RECENT,
                    GameFilter.INSTALLED, GameFilter.MISSING)
                filters.forEachIndexed { i, filter ->
                    option(filter.name, i + 1, when (filter) {
                        GameFilter.ALL -> "Library"
                        GameFilter.RECENT -> "Recently launched"
                        else -> filter.label
                    }) {
                        model.closeSheet()
                        model.changeCollection(filter)
                    }
                }
                if (!model.atHome && (model.games.isNotEmpty() || model.hasCatalogue)) {
                    option("platforms", 7, "Platforms", click = model::showPlatforms)
                }
                if (remote && server != null) {
                    option("availability", 10, server.choice.availability.label, click = server::cycleAvailability)
                    option("sort", 11, if (server.choice.descending) "Sort A–Z" else "Sort Z–A") {
                        model.closeSheet()
                        server.toggleSort()
                    }
                    if (server.choice.filtered) option("clear", 12, "Clear filters") {
                        model.closeSheet()
                        server.clear()
                    }
                } else {
                    option("romm", 8, "RoMM", !model.writing || model.scanning, model::showRemote)
                    if (model.hasCatalogue && server?.online != true) option("combined", 9, if (model.combined) "Local + RoMM" else "Include RoMM") {
                        model.closeSheet()
                        model.toggleCombined()
                    }
                    if (!model.atHome) option("sort", 11, if (model.browse.alphabetical) "Sort by catalogue order" else "Sort A–Z") {
                        model.closeSheet()
                        model.toggleSort()
                    }
                    if (!model.atHome && model.filtering) option("clear", 12, "Clear filters") {
                        model.closeSheet()
                        model.clearFilters()
                    }
                }
            } else {
                option("folder", 0, "Library folder") { model.menuPage(model::showFolder) }
                if (model.folder != null) {
                    if (model.scanning) option("scan", 1, "Cancel scan", click = model::cancelScan)
                    else option("scan", 1, "Rescan library", !model.writing) {
                        model.closeSheet()
                        model.folder?.let { model.scanFolder(it.tree, picked = false) }
                    }
                }
                option("downloads", 2, "Downloads", server != null) { model.menuPage(model::showTransfers) }
                val settings = if (model.updates?.available != null) "Settings & diagnostics · Update available" else "Settings & diagnostics"
                option("diagnostics", 3, settings) { model.menuPage(model::showDiagnostics) }
                // Keep the same row through the brief loss of the presentation on wake.
                option("swap", 4, if (dual) "Swap screen roles" else "Screen roles · Single display") {
                    if (dual) model.swapRoles() else model.menuPage(model::showDiagnostics)
                }
                option("buttons", 5, "Confirm with ${model.confirmLabel}   ·   Back with ${model.backLabel}", click = model::swapButtons)
                if (remote && server != null) {
                    option("account", 8, "RoMM connection", server.stage != RemoteBrowser.Stage.STORING) {
                        model.menuPage(model::showServer)
                    }
                    RefreshButton(model, server)
                    server.problem?.let { Text(it.guidance, color = Silver) }
                    model.mediaIssue?.let { Text(it, color = Silver) }
                }
                model.fileError?.let { Text(it, color = Silver) }
            }
        }
    }
}
