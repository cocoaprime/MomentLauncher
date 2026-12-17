package com.cocoaprime.moment.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.BuildConfig
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.home.HomeActivity
import com.cocoaprime.moment.state.BrowseOptions
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import com.cocoaprime.moment.state.MenuNavigator

data class DisplayInfo(
    val id: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
    val rotation: Int,
    val state: String,
    val flags: Int,
    val eligible: Boolean,
)

@Composable
fun MomentScreen(
    model: MomentViewModel,
    isMain: Boolean,
    hasSecondScreen: Boolean,
    displays: List<DisplayInfo>,
    mainDisplayId: Int,
    secondaryDisplayId: Int?,
    displayError: String?,
    localError: String?,
    canLaunchOnSecondDisplay: Boolean,
    onPickGame: (GamePlatform) -> Unit,
    onPlayGame: () -> Unit,
    navigator: MenuNavigator,
    passive: Boolean = false,
) {
    if (isMain && !passive && (model.page == Page.CATALOGUE || model.page == Page.LOCAL_DETAILS || model.page == Page.FOLDER) && model.hasCatalogue && !model.loading) {
        val context = LocalContext.current
        val account = model.connection(context).account
        LaunchedEffect(account?.key) { if (account != null) model.prepareRemote(context, account) }
    }
    if (isMain && !passive) model.browser?.let { AutoRefresh(model, it) }
    if (isMain && !passive) {
        val count = model.metadataPromptCount
        if (count > 0) MetadataPrompt(count, model::answerMetadataPrompt)
    }
    if (isMain && !passive && model.searching) {
        val remote = model.page == Page.REMOTE
        TextPrompt(if (remote) "Search RoMM" else "Search title or filename",
            if (remote) model.browser?.choice?.query.orEmpty() else model.browse.query,
            BrowseOptions.QUERY_LIMIT, dismiss = model::dismissSearch, confirm = "Search", save = model::search)
    }
    val pickDocument = { onPickGame(model.localGame?.platform ?: GamePlatform.GAMECUBE) }
    val catalogueHere = if (isMain) model.catalogueOnMain else !model.catalogueOnMain
    val listPage = model.page == Page.CATALOGUE || model.page == Page.REMOTE
    val activeMenu = !passive && if (!listPage) isMain else (!hasSecondScreen || catalogueHere)
    CompositionLocalProvider(LocalMenu provides rememberMenuScope(model, navigator, activeMenu)) {
    // The catalogue, setup and server own menus inside a constrained layout. Their controls
    // are first registered during measurement, after this parent finishes composing.
    if (!listPage && model.page != Page.SERVER && model.page != Page.SETUP && !model.browsingRemote) ReconcileMenuFocus()
    val inset = WindowInsets.safeDrawing
    val backdrop = Color(0xFF090B11)
    val detail = model.page == Page.LOCAL_DETAILS || model.page == Page.REMOTE_DETAILS
    val entrance = if (detail && !passive) Modifier.arrive(model.page) else Modifier
    Surface(modifier = Modifier.fillMaxSize().background(backdrop).windowInsetsPadding(inset).then(entrance), color = backdrop) {
        when {
            model.loading || model.loadFailed -> LibraryLoading(model, isMain)
            passive && model.launchGame?.platform == GamePlatform.DS -> Box(
                Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
            ) { Text("Opening WatermelonDS…", color = Color.White) }
            passive -> LocalArtworkScreen(model.launchGame, model, passive = true)
            !isMain && model.inSetup -> SetupCompanion(model)
            isMain && model.page == Page.SETUP -> SetupScreen(model, hasSecondScreen, onPickGame)
            model.browsingRemote -> RemoteScreen(model, isMain, hasSecondScreen, catalogueHere, canLaunchOnSecondDisplay, onPlayGame)
            isMain && model.page == Page.SERVER -> ServerScreen(model, model.connection(LocalContext.current))
            isMain && (model.page == Page.EMULATORS || model.page == Page.GAME_ROUTE) -> EmulatorSettings(model)
            isMain && model.page == Page.DIAGNOSTICS -> DiagnosticsScreen(model, displays, mainDisplayId, secondaryDisplayId, displayError)
            isMain && model.page == Page.LOCAL_DETAILS -> LocalDetailsScreen(model, localError, mainDisplayId, secondaryDisplayId, canLaunchOnSecondDisplay, pickDocument, onPlayGame)
            isMain && model.page == Page.REMOVE_GAME -> RemoveGameScreen(model)
            isMain && model.page == Page.FOLDER -> FolderScreen(model, pickDocument)
            isMain && model.page == Page.DISCONNECT -> DisconnectScreen(model)
            isMain && model.page == Page.EDIT -> EditScreen(model, pickDocument)
            model.page == Page.CATALOGUE -> LibraryGrid(model, activeMenu, hasSecondScreen, onPlayGame)
            else -> LocalArtworkScreen(model.localGame, model)
        }
    }
    }
}

internal fun deviceLabel(manufacturer: String, model: String): String {
    val make = manufacturer.trim()
    val name = model.trim()
    return if (name.equals(make, ignoreCase = true) || name.startsWith("$make ", ignoreCase = true)) name
    else "$make $name".trim()
}

@Composable
private fun DiagnosticsScreen(
    model: MomentViewModel, displays: List<DisplayInfo>, mainDisplayId: Int,
    secondaryDisplayId: Int?, error: String?,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MenuButton("back", 0, onClick = { model.back() }, outlined = true) { Text("← Back") }
        Text("Diagnostics", color = Color.White, style = MaterialTheme.typography.headlineMedium)
        Text("${BuildConfig.APPLICATION_ID}  ·  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  ·  ${BuildConfig.BUILD_TYPE}", color = Color(0xFFD5DDE8))
        model.updates?.let { updates ->
            val context = LocalContext.current
            Text("Moment updates", style = MaterialTheme.typography.titleMedium)
            Text(updates.status, color = Color(0xFFB8C4D6))
            if (updates.available != null) {
                val safe = !model.writing && model.transfers.none { it.active }
                MenuButton("update", 1, {
                    if (updates.ready) updates.install(context) else updates.download()
                }, enabled = safe && !updates.busy) {
                    Text(if (updates.ready) "Install update" else "Download update")
                }
                if (!safe) Text("Finish active transfers and library changes first.")
            }
            MenuButton("checkUpdates", 2, { updates.checkUpdates() }, enabled = !updates.busy) {
                Text("Check for updates")
            }
        }
        Text("Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT} · ${deviceLabel(Build.MANUFACTURER, Build.MODEL)}", color = Color(0xFFD5DDE8))
        Text("Catalogue: ${if (model.catalogueOnMain) "activity display" else "second display"}. Artwork: ${if (model.catalogueOnMain) "second display" else "activity display"}.", color = Color(0xFF8FD8D7))
        MenuButton("swap", 10, onClick = model::swapRoles, enabled = secondaryDisplayId != null) { Text("Swap screen roles") }
        if (secondaryDisplayId == null) Text("Single-screen mode: a supported presentation display is not active.", color = Color(0xFFADB7C9))
        if (error != null) Text("Presentation error: $error", color = Color(0xFFFFC6AD))
        Text("Detected displays (${displays.size})", color = Color.White, fontWeight = FontWeight.Bold)
        displays.forEachIndexed { index, display ->
            Column(Modifier.fillMaxWidth().menuControl("displayInfo$index", 20 + index, onActivate = {}).background(Color(0xFF1B2230), RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text("${display.name} (ID ${display.id})", color = Color.White, fontWeight = FontWeight.Bold)
                Text("${display.width} × ${display.height} px · ${"%.1f".format(display.refreshRate)} Hz · rotation ${display.rotation}", color = Color(0xFFD5DDE8))
                Text("State ${display.state} · flags 0x${display.flags.toString(16)} · presentation eligible ${display.eligible}", color = Color(0xFFADB7C9), fontSize = 12.sp)
                Text(when (display.id) { mainDisplayId -> "Activity display"; secondaryDisplayId -> "Presentation display"; else -> "No Moment window" }, color = Color(0xFF8FD8D7), fontSize = 12.sp)
            }
        }
        MenuButton("emulators", 990, onClick = model::configureRoutes, outlined = true) { Text("Emulator settings") }
        MenuButton("server", 1000, onClick = model::showServer, outlined = true) {
            Text("RoMM connection")
        }
        MenuButton("setup", 1010, onClick = model::showSetup, outlined = true, enabled = !model.writing) {
            Text("Quick setup")
        }
        val context = LocalContext.current
        MenuButton("home", 1020, onClick = { context.startActivity(HomeActivity.preview(context)) },
            outlined = true) {
            Text("Apps & Home")
        }
    }
}
