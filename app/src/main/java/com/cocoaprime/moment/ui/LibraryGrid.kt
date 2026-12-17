package com.cocoaprime.moment.ui

import android.text.format.Formatter
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.launch.EmulatorProfile
import com.cocoaprime.moment.romm.*
import com.cocoaprime.moment.state.*
import com.cocoaprime.moment.state.MomentViewModel.Sheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal val Ink = Color(0xFF090B11)
internal val Graphite = Color(0xFF202531)
internal val Seafoam = Color(0xFF83F5D6)
internal val Silver = Color(0xFFBAC2CE)
private val frame = RoundedCornerShape(9.dp)

private enum class Action(val label: String) {
    PLAY("Play"), DOWNLOAD("Download"), STATUS("Downloads"), REPAIR("Fix access"),
    ROUTE("Emulator"), REVIEW("Review"), OFFLINE("Reconnect"), WAIT("Checking…")
}

private fun MomentViewModel.action(game: LocalGame?, remote: RemoteGame?, profiles: Set<EmulatorProfile>?): Action {
    if (remote != null && transferFor(remote) != null) return Action.STATUS
    if (game != null) {
        if (game.missing || game.folderOnly && folder?.unavailable == true) return Action.REPAIR
        if (profiles == null || writing) return Action.WAIT
        if (route(game.platform, game.key)?.adapter !in profiles) return Action.ROUTE
        if (remote != null || game.download != null) {
            val readable = gridAccess?.takeIf { it.first == game }?.second ?: return Action.WAIT
            if (!readable) return Action.REPAIR
        }
        return Action.PLAY
    }
    if (remote == null || linkFor(remote) != null || installed(remote) != null ||
        GameFile.unavailableReason(remote) != null && !remote.discCandidate() && !remote.wuaCandidate()) return Action.REVIEW
    if (browser?.busy == true || writing) return Action.WAIT
    return if (browser?.online == true) Action.DOWNLOAD else Action.OFFLINE
}

@Composable
internal fun LibraryGrid(
    model: MomentViewModel, active: Boolean, dual: Boolean, play: () -> Unit,
) {
    val scope = LocalMenu.current
    val navigator = scope.navigator
    val home = model.atHome
    val cards = if (home) model.platforms else emptyList()
    val card = if (home) cards[model.homeIndex] else null
    val key = if (home) null else model.gridKey
    val remote = if (home) null else model.gridRemote
    val local = key?.let { model.launchGame }
    val title = local?.customTitle?.takeIf { it.isNotBlank() } ?: remote?.title
        ?: local?.let { model.metadata(it)?.title ?: it.title }.orEmpty()
    val system = local?.platform?.label ?: remote?.platform?.name.orEmpty()
    val manager = LocalContext.current.packageManager
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (active) LaunchedEffect(manager, lifecycle) {
        if (lifecycle == Lifecycle.State.RESUMED) model.gridProfiles = withContext(Dispatchers.IO) {
            EmulatorProfile.entries.filterTo(mutableSetOf()) { it.availabilityError(manager) == null }
        }
    }
    // Match the linked-game access check in Details. Skip transient tiles during a held scroll.
    val check = local?.takeIf { remote != null || it.download != null }
    if (active) LaunchedEffect(check, lifecycle) {
        model.gridAccess = null
        if (check != null && lifecycle == Lifecycle.State.RESUMED) {
            delay(85)
            model.gridAccess = check to model.canRead(check)
        }
    }
    val profiles = model.gridProfiles
    val action = model.action(local, remote, profiles)
    val favourite = model.favourite(local?.key ?: key.orEmpty())
    val remoteView = model.page == Page.REMOTE
    val browser = model.browser
    val filtered = if (remoteView) browser?.choice?.filtered == true else model.filtering
    fun current() = scope.current && !model.atHome && model.gridEnabled && model.gridKey == key && model.gridRemote == remote && (key == null || model.launchGame == local)
    fun primary() {
        if (card != null) {
            if (scope.current) model.openPlatform(card)
            return
        }
        if (!current() || action != model.action(local, remote, model.gridProfiles)) return
        when {
            key == null && filtered -> if (remoteView) browser?.clear() else model.clearFilters()
            key == null && remoteView -> model.openSheet(Sheet.MENU)
            key == null -> model.showFolder()
            action == Action.WAIT -> Unit
            action == Action.PLAY -> play()
            action == Action.STATUS -> model.showTransfers()
            else -> {
                model.confirm()
                if (action == Action.DOWNLOAD) model.reviewFolder()
                if (action == Action.OFFLINE) model.focusControl("refresh")
                if (action == Action.ROUTE) model.focusControl(if (remote != null) "localDetails" else "route")
            }
        }
    }
    if (!active) {
        if (card != null) {
            PlatformPreview(model, card, ::primary)
        } else if (key == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (filtered) "No matching games" else if (remoteView) "RoMM" else "Your library is empty",
                    style = MaterialTheme.typography.headlineSmall)
            }
        } else {
            if (local != null && remote == null) LaunchedEffect(model, local.id, model.results) {
                delay(75)
                model.warmAdjacentCovers(local)
            }
            val status = remote?.let(model::transferFor)?.caption() ?: when {
                action == Action.WAIT -> "Checking…"
                action == Action.REPAIR -> "Storage unavailable"
                action == Action.ROUTE -> "Check emulator"
                local != null -> "On device"
                action == Action.OFFLINE -> "Offline catalogue"
                action == Action.REVIEW -> "Needs review"
                else -> "Available to download"
            }
            val bytes = local?.download?.size ?: remote?.size
            val size = bytes?.let { "   ·   " + Formatter.formatFileSize(LocalContext.current, it) }.orEmpty()
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val short = maxHeight < 360.dp * LocalDensity.current.fontScale
                val panel = if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier
                Column(panel.fillMaxSize().padding(if (short) 10.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box((if (short) Modifier.height(64.dp) else Modifier.weight(1f)).fillMaxWidth().arrive(key, step = navigator.grid?.movement).clip(frame).background(
                        Brush.linearGradient(listOf(Color(0xFF23403F), Graphite, Color(0xFF141923))))) {
                        Cover(model, local, remote, title, system, false)
                    }
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 31.sp,
                        letterSpacing = (-.7).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("$system   ·   $status$size", color = Silver, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(::primary, enabled = model.gridEnabled && action != Action.WAIT, shape = frame,
                            modifier = Modifier.heightIn(min = 48.dp)) { Text(action.label, fontWeight = FontWeight.Bold) }
                        OutlinedButton({ if (current()) model.confirm() }, enabled = model.gridEnabled,
                            shape = frame, modifier = Modifier.heightIn(min = 48.dp)) { Text("Details") }
                        OutlinedButton({ if (current()) model.toggleFavourite() }, enabled = model.gridEnabled,
                            shape = frame, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (favourite) "★ Saved" else "☆ Favourite") }
                    }
                }
            }
        }
        return
    }
    val items = if (home) emptyList() else model.menuRows()
    val count = if (home) cards.size else if (items.firstOrNull() == "local") 0 else items.size
    val index = if (home) model.homeIndex else key?.let(model::rowIndex) ?: -1
    val enabled = model.gridEnabled
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale
        val narrow = maxWidth < 620.dp || maxWidth < maxHeight * 1.4f
        val compact = maxWidth < 460.dp * scale
        val columns = when {
            home && maxWidth < 480.dp * scale -> 2
            home && (narrow || scale > 1.25f) -> 3
            home -> 4
            scale > 1.4f && compact -> 2
            maxWidth < 415.dp -> 3
            narrow -> 4
            else -> 6
        }
        val rows = when {
            maxHeight < 285.dp * scale || compact && scale > 1.5f -> 1
            maxHeight > maxWidth * 1.6f && maxHeight >= 660.dp * scale -> 3
            else -> 2
        }
        val slotCount = columns * rows
        val start = index.coerceAtLeast(0) / slotCount * slotCount
        // Prepare at most one page in the existing LRU. Never fetch RoMM artwork speculatively.
        if (enabled && !home && browser != null && lifecycle == Lifecycle.State.RESUMED) {
            LaunchedEffect(items, start, slotCount, browser) {
                val step = navigator.grid?.pageMovement
                val next = if (step == GridStep.UP || step == GridStep.PREVIOUS) start - slotCount else start + slotCount
                if (next !in items.indices) return@LaunchedEffect
                delay(24)
                val page = (next until minOf(next + slotCount, items.size)).mapNotNull { i ->
                    val id = items[i]
                    val record = model.remoteAt(id)
                    val game = model.localAt(id) ?: record?.let(model::linkedGame)
                    if (game != null && game.artVersion != 0L) null else record ?: game?.let(model::metadata)
                }
                withContext(Dispatchers.IO) {
                    for (source in page) {
                        if (source.cover != null && browser.cachedImage(source) == null) {
                            browser.image(source, allowNetwork = false)
                        }
                    }
                }
            }
        }
        val gap = (maxWidth * .016f).coerceIn(7.dp, 20.dp)
        val activate by rememberUpdatedState { primary() }
        DisposableEffect(navigator, scope.page, columns, rows, home) {
            val grid = MenuNavigator.Grid(scope.page, columns, rows, home) { activate() }
            navigator.grid = grid
            onDispose { if (navigator.grid === grid) navigator.grid = null }
        }
        val background = if (model.sheet == null) Modifier else Modifier.clearAndSetSemantics { }
        Column(background.fillMaxSize().padding(horizontal = maxWidth * .03f)) {
            GridHeader(model, compact, index + 1, count)
            val surface = Modifier.weight(1f).fillMaxWidth().pointerInput(enabled, columns, rows, home) {
                if (enabled) {
                    var travel = 0f
                    detectHorizontalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
                        if (travel > 32.dp.toPx()) navigator.step(GridStep.PREVIOUS)
                        if (travel < -32.dp.toPx()) navigator.step(GridStep.NEXT)
                    }) { change, dx -> change.consume(); travel += dx }
                }
            }
            if (count == 0) {
                val label = when {
                    filtered -> "Clear"
                    remoteView -> "Menu"
                    model.folder == null -> "Choose library folder"
                    else -> "Check library folder"
                }
                Column(surface.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(when {
                        remoteView && browser?.busy == true -> "Loading RoMM…"
                        filtered -> "No matching games"
                        remoteView && browser?.online != true -> "RoMM offline"
                        remoteView -> "No games on RoMM"
                        model.folder?.unavailable == true -> "Library folder unavailable"
                        model.scanning -> "Scanning…"
                        else -> "Your library is empty"
                    }, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Button(::primary, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("${model.confirmLabel}   $label")
                    }
                }
            } else {
                // Compose only the visible page. The selected ID is the durable page anchor.
                val section = if (home) "home" else if (remoteView) browser?.choice?.platform else model.browse.systemKey
                Column(surface.arrive(start, section, navigator.grid?.pageMovement),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    repeat(rows) { y ->
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            repeat(columns) { x ->
                                val pos = start + y * columns + x
                                val item = items.getOrNull(pos)
                                val systemCard = cards.getOrNull(pos)
                                val slot = Modifier.weight(1f).fillMaxHeight()
                                if (systemCard != null) key(systemCard.key) {
                                    PlatformTile(systemCard, index == pos, enabled, slot) {
                                        if (scope.current && model.platforms.getOrNull(pos)?.key == systemCard.key) {
                                            if (model.homeIndex == pos) model.openPlatform(systemCard)
                                            else model.highlightPlatform(pos)
                                        }
                                    }
                                } else if (item == null) Spacer(slot)
                                else {
                                    // Keep the animator with the slot, but reset presses and artwork by game ID.
                                    val lifted = slot.lift(item == key)
                                    ReusableContent(item) {
                                        Tile(model, item, item == key, enabled, lifted) {
                                            if (scope.current) navigator.touch(item)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!dual && key != null) Text(title, Modifier.padding(top = 6.dp), color = Color.White,
                fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val small = this@BoxWithConstraints.maxWidth < 655.dp * scale
            FlowRow(Modifier.fillMaxWidth().heightIn(min = 52.dp), itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                if (home) {
                    Hint(model.confirmLabel, "Open", enabled, true, ::primary)
                } else if (key != null) {
                    Hint(model.confirmLabel, action.label, enabled, true, ::primary)
                    Hint("X", if (compact) "" else "Details", enabled) { if (current()) model.confirm() }
                    Hint("Y", if (compact) "" else if (favourite) "Saved" else if (small) "Star" else "Favourite",
                        enabled, favourite) { if (current()) model.toggleFavourite() }
                }
                if (!home && !small && (model.filtering || model.games.isNotEmpty() || remoteView || model.hasCatalogue)) Hint(model.backLabel, "Back", enabled) { if (current()) model.back() }
                if (!small && count > slotCount) Text("L2  /  R2   Page", fontSize = 12.sp, color = Silver)
                Hint(if (compact) "" else "Select", "View", enabled) { model.openSheet(Sheet.VIEW) }
                Hint(if (compact) "" else "Start", "Menu", enabled) { model.openSheet(Sheet.MENU) }
            }
        }
        val message = when {
            model.verifyingLaunch != null -> "Checking file   ${model.verifyingLaunch}%   ·   ${model.backLabel} Cancel"
            remote != null && model.installed(remote)?.missing == true -> "Download unavailable · Open Details"
            model.launchError != null -> model.launchError
            model.fileError != null -> model.fileError
            model.folder?.unavailable == true && !remoteView -> "Storage unavailable   ·   Start → Library folder"
            remoteView && browser?.problem != null -> "Refresh incomplete   ·   Start → Retry"
            else -> model.notice ?: model.updates?.available?.let { "Moment ${it.version} available   ·   Start → Settings & diagnostics" }
        }
        var show by remember(message) { mutableStateOf(true) }
        LaunchedEffect(message) {
            if (message != null && model.verifyingLaunch == null) { delay(3000); show = false }
        }
        if (message != null && show) Text(message, Modifier.align(Alignment.BottomCenter)
            .padding(bottom = 56.dp).background(Graphite, frame).padding(12.dp), color = Seafoam)
        model.sheet?.let { GridSheet(model, it, dual) }
    }
}

@Composable
private fun Hint(button: String, label: String, enabled: Boolean, lit: Boolean = false, click: () -> Unit) {
    Row(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
        if (label.isEmpty()) contentDescription = when (button) {
            "L1" -> "Previous platform"
            "R1" -> "Next platform"
            "X" -> "Details"
            else -> "Toggle favourite"
        }
    }.clip(frame).clickable(enabled = enabled, onClick = click)
        .padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
        if (button.isNotEmpty()) Text(button, Modifier.background(if (lit) Seafoam else Graphite, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp), color = if (lit) Ink else Silver,
            fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1)
        if (label.isNotEmpty()) Text(label, color = if (lit) Seafoam else Color.White, fontSize = 13.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GridHeader(model: MomentViewModel, compact: Boolean, position: Int, count: Int) {
    val server = model.browser
    val navigator = LocalMenu.current.navigator
    val remote = model.page == Page.REMOTE
    val view = model.browse
    val choice = server?.choice
    val home = model.atHome
    val platform = if (home) "Platforms" else if (remote) server?.snapshot?.systems?.find { it.id == choice?.platform }?.name
        else view.platform?.label ?: view.serverSystem?.let { id -> server?.snapshot?.systems?.find { it.id == id }?.name }
    val collection = when {
        home -> model.platforms.first().count.let { if (it == 1) "1 game" else "$it games" } +
            if (server?.online == true) "  ·  RoMM" else ""
        remote -> "RoMM" + if (choice?.availability == Availability.ALL) "" else " · ${choice?.availability?.label}"
        view.filter != GameFilter.ALL -> view.filter.label
        model.combined -> "Library + RoMM"
        else -> "Library"
    }
    val query = if (home) "" else if (remote) choice?.query.orEmpty() else view.query
    val status = when {
        (remote || model.combined || home) && server?.busy == true -> server.progress?.let { "Reading ${it.read} / ${it.total}" } ?: "Refreshing…"
        (remote || model.combined || home && model.hasCatalogue) && server?.online != true -> "Offline"
        model.scanning -> "Scanning…"
        else -> ""
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(.9f), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(20.dp)) {
                drawRoundRect(Seafoam, cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                drawLine(Ink, Offset(0f, size.height), Offset(size.width, 0f), 4.dp.toPx())
            }
            if (!compact) Text(" moment", fontWeight = FontWeight.Black, fontSize = 20.sp,
                letterSpacing = (-1).sp, maxLines = 1)
        }
        Hint("L1", "", model.gridEnabled) { navigator.switchPlatform(-1) }
        Column(Modifier.weight(1.5f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(platform ?: "All systems", fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(collection + if (query.isBlank()) "" else " · $query", color = Seafoam,
                fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Hint("R1", "", model.gridEnabled) { navigator.switchPlatform(1) }
        Column(Modifier.weight(.9f), horizontalAlignment = Alignment.End) {
            val jobs = model.transfers.size
            Text("$position / $count", fontWeight = FontWeight.SemiBold,
                fontSize = if (compact) 12.sp else 14.sp, maxLines = 1)
            if (jobs > 0) Text("↓ $jobs", fontSize = 12.sp, lineHeight = 14.sp, color = Seafoam)
            if (status.isNotEmpty()) Text(status, color = Silver, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
        }
    }
}

@Composable
private fun Tile(model: MomentViewModel, id: String, focused: Boolean, enabled: Boolean, modifier: Modifier, tap: () -> Unit) {
    val local = model.localAt(id)
    val remote = if (local == null) model.remoteAt(id) else null
    val copy = local ?: remote?.let { model.linkedGame(it) ?: model.installed(it) }
    val title = copy?.customTitle?.takeIf { it.isNotBlank() } ?: remote?.title
        ?: local?.let { model.metadata(it)?.title ?: it.title } ?: return
    val system = local?.platform?.label ?: remote?.platform?.name.orEmpty()
    val badge = buildList {
        if (model.favourite(copy?.key ?: id)) add("★")
        when {
            copy?.missing == true || remote != null && model.installed(remote)?.missing == true || copy?.folderOnly == true && model.folder?.unavailable == true -> add("!")
            remote != null && model.transferFor(remote) != null -> add(if (model.transferFor(remote)?.active == true) "…" else "!")
            remote != null && copy == null -> add(when {
                model.linkFor(remote) != null || model.installed(remote) != null -> "!"
                !remote.discCandidate() && !remote.wuaCandidate() && GameFile.unavailableReason(remote) != null -> "!"
                model.browser?.online != true -> "○"
                else -> "↓"
            })
        }
    }.joinToString(" ")
    Box(modifier.semantics {
        stateDescription = buildList {
            if (badge.contains('★')) add("Favourite")
            if (badge.contains('↓')) add("Available to download")
            if (badge.contains('○')) add("Offline catalogue")
            if (badge.contains('…')) add("Transferring")
            if (badge.contains('!')) add("Needs attention")
        }.joinToString()
        selected = focused
        contentDescription = "$title · $system · ${local?.name ?: remote?.filename}"
    }.then(if (focused) Modifier.border(3.dp, Seafoam, RoundedCornerShape(13.dp)) else Modifier)
        .padding(5.dp).clip(frame).background(Graphite).clickable(enabled = enabled, role = Role.Button, onClick = tap)) {
        Cover(model, copy, remote, title, system, true)
        if (remote != null && (copy == null || copy.missing || copy.folderOnly && model.folder?.unavailable == true))
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .22f)))
        if (badge.isNotEmpty()) Text(badge, Modifier.align(Alignment.TopEnd).padding(4.dp)
            .background(Color(0xEC090B11), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
            fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Seafoam)
    }
}

@Composable
internal fun Cover(model: MomentViewModel, local: LocalGame?, remote: RemoteGame?, title: String, system: String, small: Boolean) {
    val placeholder = @Composable {
        val color = coverColors[Math.floorMod(title.hashCode(), coverColors.size)]
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(color, Graphite)))) {
            Canvas(Modifier.matchParentSize()) {
                val radius = size.minDimension * .32f
                val center = Offset(size.width * .7f, size.height * .26f)
                repeat(5) { i ->
                    drawCircle(Color.White.copy(alpha = .13f), radius * (1f - .18f * i), center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(radius * .055f))
                }
            }
            Column(Modifier.align(Alignment.BottomStart).padding(if (small) 9.dp else 22.dp)) {
                Text(system, fontWeight = FontWeight.Medium, fontSize = if (small) 10.sp else 14.sp,
                    lineHeight = if (small) 12.sp else 17.sp, color = Silver, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(title, fontWeight = FontWeight.Bold, fontSize = if (small) 16.sp else 26.sp,
                    lineHeight = if (small) 18.sp else 29.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val source = remote ?: local?.takeIf { it.artVersion == 0L }?.let(model::metadata)
    val browser = model.browser
    if (source?.cover != null && browser != null) RemoteCover(browser, source, Modifier.fillMaxSize(), small, placeholder)
    else if (remote != null && local == null) placeholder()
    else GameArt(local, Modifier.fillMaxSize(), small, model, browsing = !small, fallback = placeholder)
}

private val coverColors = listOf(Color(0xFF174C54), Color(0xFF504275), Color(0xFF7A3854),
    Color(0xFF33547D), Color(0xFF755131), Color(0xFF275349))
