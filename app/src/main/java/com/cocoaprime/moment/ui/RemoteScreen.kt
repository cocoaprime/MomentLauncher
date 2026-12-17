package com.cocoaprime.moment.ui

import android.Manifest
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.romm.Problem
import com.cocoaprime.moment.romm.RemoteGame
import com.cocoaprime.moment.romm.RommConnection
import com.cocoaprime.moment.romm.asProblem
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import com.cocoaprime.moment.state.RemoteBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private val mint = Color(0xFF9BE3C0)
private val quiet = Color(0xFFB1BDCC)
private val amber = Color(0xFFFFC6AD)
private val blue = Color(0xFFA6C8ED)

@Composable
internal fun RemoteScreen(
    model: MomentViewModel, isMain: Boolean, dual: Boolean, catalogueHere: Boolean,
    canLaunchOnSecondDisplay: Boolean, play: () -> Unit,
) {
    val context = LocalContext.current
    val connection = model.connection(context)
    val account = connection.account
    if (isMain) LaunchedEffect(account?.key) {
        if (account != null) model.prepareRemote(context, account)
    }
    val browser = model.browser
    val details = model.page != Page.REMOTE
    val active = if (details) isMain else !dual || catalogueHere
    when {
        connection.stage == RommConnection.Stage.LOADING || account != null &&
            (browser == null || browser.account.key != account.key || browser.stage == RemoteBrowser.Stage.LOADING) ->
            RemoteMessage("Opening RoMM…", "Checking the offline catalogue on this device.")
        account == null || browser == null -> {
            if (active) {
                ReconcileMenuFocus()
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MenuButton("back", 0, { model.back() }, outlined = true) { Text("← Local library") }
                    Text("RoMM", style = MaterialTheme.typography.headlineLarge)
                    Text("Connect your server to browse its games and covers. Local games work independently.", color = quiet)
                    connection.result.problem?.let { Text(it.guidance, color = amber) }
                    MenuButton("account", 10, model::showServer) { Text("RoMM connection") }
                }
            } else RemoteMessage("RoMM", "Server catalogue")
        }
        model.page == Page.TRANSFERS && active -> TransfersScreen(model, browser)
        model.page == Page.TRANSFERS -> TransfersCompanion(model.transfers)
        model.page == Page.FOLDER_DOWNLOAD && active && model.folderReview != null ->
            FolderDownloadScreen(model, checkNotNull(model.folderReview))
        model.linking && active && browser.selected != null -> LinkScreen(model, checkNotNull(browser.selected))
        details && active -> RemoteDetails(model, browser, canLaunchOnSecondDisplay, play)
        details -> key(browser.choice.selected) { RemoteCompanion(browser) }
        else -> LibraryGrid(model, active, dual, play)
    }
}

@Composable
private fun RemoteMessage(title: String, description: String) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
        Spacer(Modifier.height(8.dp))
        Text(description, color = quiet)
    }
}

@Composable
internal fun RefreshButton(model: MomentViewModel, browser: RemoteBrowser, order: Int = 10) {
    val context = LocalContext.current
    val page = model.page
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (model.browser === browser && model.page == page) {
            if (granted) browser.refresh() else browser.permissionDenied()
        }
    }
    MenuButton("refresh", order, {
        when {
            browser.canCancel -> browser.cancel()
            browser.busy -> Unit
            !canRefresh(context, browser) -> if (Build.VERSION.SDK_INT >= 37)
                request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            else -> browser.refresh()
        }
    }, compact = true, outlined = browser.snapshot.syncedAt > 0 && browser.problem == null) {
        Text(when {
            browser.canCancel -> "Cancel refresh"
            browser.busy -> "Saving…"
            browser.problem != null -> "Retry"
            else -> "Refresh"
        })
    }
}

@Composable
internal fun RemoteCover(
    browser: RemoteBrowser, game: RemoteGame, modifier: Modifier, small: Boolean = false,
    fallback: (@Composable () -> Unit)? = null,
) {
    val linked = LocalMenu.current.model.linkedGame(game)
    if (linked != null && linked.artVersion > 0) {
        GameArt(linked, modifier, thumbnail = small, fallback = fallback)
        return
    }
    val online = browser.online
    // Recreate the image state synchronously on a row change. A late result must never
    // be shown for a different game, even for the first frame after a D-pad press.
    key(browser, game.identity, game.cover, online, browser.imageVersion) {
        var loading by remember { mutableStateOf(game.cover != null) }
        val preview = remember { browser.cachedImage(game) }
        val art = when {
            game.cover == null -> null
            preview != null && (small || !online) -> preview
            else -> produceState(preview) {
                if (online) delay(if (small) 95L else 125L)
                value = browser.image(game, online, large = !small) ?: preview
                loading = false
            }.value
        }
        Box(modifier.clip(RoundedCornerShape(if (small) 6.dp else 16.dp)).background(Color(0xFF162435)),
            contentAlignment = Alignment.Center) {
            if (art != null) {
                Image(art.asImageBitmap(), contentDescription = "Cover for ${game.title}",
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else if (fallback != null) fallback() else if (small) {
                Text(game.platform.slug.take(3).uppercase().ifBlank { "•" }, color = blue, fontSize = 11.sp,
                    maxLines = 1, fontWeight = FontWeight.Bold)
            } else Text(when {
                loading -> "Loading cover…"
                game.cover == null -> "No cover"
                !online -> "Cover not saved"
                else -> "Cover unavailable"
            }, color = quiet, modifier = Modifier.padding(10.dp))
        }
    }
}

@Composable
internal fun RemoteCompanion(browser: RemoteBrowser, game: RemoteGame? = browser.selected) {
    if (game == null) {
        RemoteMessage("RoMM", if (browser.choice.filtered) "No matching games" else "Choose a game on the other screen.")
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(18.dp)) {
        val height = maxHeight
        val wide = maxWidth > height * 1.3f
        if (wide) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                RemoteCover(browser, game, Modifier.weight(0.85f).fillMaxHeight())
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) { CompanionText(game, 6) }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RemoteCover(browser, game, Modifier.fillMaxWidth().height(height * 0.60f))
                CompanionText(game, 3)
            }
        }
    }
}

@Composable
private fun CompanionText(game: RemoteGame, lines: Int) {
    val local = LocalMenu.current.model.linkedGame(game)
    val title = local?.customTitle?.ifBlank { null } ?: game.title
    val description = local?.description?.ifBlank { null } ?: game.summary
    Text("ROMM  /  ${game.platform.name.uppercase()}", fontWeight = FontWeight.Bold,
        color = blue, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
    Text(game.filename, color = quiet, fontSize = 14.sp)
    if (description.isNotBlank()) Text(description, color = Color(0xFFD5DDE8),
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun RemoteDetails(
    model: MomentViewModel, browser: RemoteBrowser, canLaunchOnSecondDisplay: Boolean, play: () -> Unit,
) {
    val selected = browser.selected
    key(selected?.let(model::linkFor), selected?.let(model::transferFor)?.active, browser.online, browser.busy) { ReconcileMenuFocus() }
    val online = browser.online
    key(selected?.identity, online, browser.imageVersion) {
        var detail by remember { mutableStateOf<RemoteGame?>(null) }
        var error by remember { mutableStateOf<Problem?>(null) }
        LaunchedEffect(selected) {
            if (selected != null && online) {
                try {
                    detail = browser.details(selected)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (issue: Exception) {
                    error = issue.asProblem()
                }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MenuButton("back", 0, { model.back() }, outlined = true) { Text(if (model.fromShelf) "← Library" else "← RoMM library") }
            if (selected == null) {
                Text("This selection is no longer in the saved catalogue.", color = amber)
                return@Column
            }
            val game = detail ?: selected
            val local = model.linkedGame(selected)
            val title = local?.customTitle?.ifBlank { null } ?: game.title
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RemoteCover(browser, game, Modifier.size(94.dp, 125.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ROMM  ·  ${game.platform.name}", color = blue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(title, color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    if (title != game.title) Text(game.title, color = quiet, fontSize = 14.sp)
                    Text(game.filename, color = quiet, fontSize = 14.sp)
                    val size = game.size?.let { "  ·  " + Formatter.formatFileSize(LocalContext.current, it) }.orEmpty()
                    Text("Record #${game.id}$size", color = quiet, fontSize = 13.sp)
                }
            }
            if (!online || browser.busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RefreshButton(model, browser, order = 2)
                    browser.problem?.let { Text(it.guidance, color = amber, fontSize = 13.sp) }
                }
            }
            LocalActions(model, browser, selected, canLaunchOnSecondDisplay, play)
            Text(when {
                !online -> "Offline  ·  Saved catalogue details"
                error != null -> "Showing saved details. " + error?.guidance.orEmpty()
                detail == null -> "Checking details…"
                else -> "Details checked with RoMM"
            }, color = if (error == null) quiet else amber, fontSize = 13.sp)
            if (game.facts.isNotEmpty()) Text(game.facts, color = mint, fontSize = 14.sp,
                modifier = Modifier.menuControl("facts", 100, onActivate = {}).padding(6.dp))
            val text = local?.description?.ifBlank { null } ?: game.summary.ifBlank { "No description available." }
            // Long summaries must remain readable with a D-pad on a short screen.
            readableSections(text).forEachIndexed { index, paragraph ->
                Text(paragraph, color = Color(0xFFD5DDE8), modifier = Modifier
                    .menuControl("summary$index", 120 + index, onActivate = {}).padding(6.dp))
            }
        }
    }
}

private fun readableSections(text: String): List<String> = buildList {
    for (paragraph in text.lineSequence()) {
        var rest = paragraph.trim()
        while (rest.length > 210) {
            val end = rest.lastIndexOf(' ', 210).takeIf { it >= 100 }
                ?: if (rest[209].isHighSurrogate()) 209 else 210
            add(rest.take(end))
            rest = rest.substring(end).trimStart()
        }
        if (rest.isNotEmpty()) add(rest)
    }
}
