package com.cocoaprime.moment.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.catalog.CoverSize
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.state.MomentViewModel
import kotlinx.coroutines.delay

private val Mint = Color(0xFF9BE3C0)
private val Muted = Color(0xFFB5C0D1)
private val Warning = Color(0xFFFFC6AD)
private val discColors = listOf(0xFF277463, 0xFF475494, 0xFF993F5F, 0xFF996433, 0xFF2F638C)

@Composable
internal fun ReturnToDolphin(issue: Boolean, resume: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("MOMENT  /  GAMECUBE", color = Mint, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp)
                Text("Dolphin is still open", style = MaterialTheme.typography.headlineMedium)
                Button(onClick = resume, shape = shape, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .border(3.dp, Color(0xFFFFD166), shape)) {
                    Text("Return to Dolphin", fontWeight = FontWeight.SemiBold)
                }
                Text(if (issue) "Couldn’t return. Try again or select the game in Android Recents."
                    else "To choose another game, select Exit Emulation in Dolphin first.",
                    color = if (issue) Warning else Muted)
            }
        }
    }
}

@Composable
internal fun LibraryLoading(model: MomentViewModel, isMain: Boolean) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(if (model.loadFailed) "Couldn’t open your library." else "Opening your library…", color = Color.White)
        if (isMain && model.loadFailed) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = model::loadLibrary, modifier = Modifier.border(3.dp, Color(0xFFFFD166), RoundedCornerShape(12.dp))) {
                Text("Retry")
            }
            Text("Check free space and retry. If this continues, keep your data and check for a Moment update.",
                color = Muted, modifier = Modifier.padding(top = 12.dp))
            Text("Press Home to reach Android Settings or switch launchers.", color = Muted,
                modifier = Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
internal fun GameArt(
    game: LocalGame?, modifier: Modifier, thumbnail: Boolean = false,
    model: MomentViewModel = LocalMenu.current.model, browsing: Boolean = false,
    fallback: (@Composable () -> Unit)? = null,
) {
    val link = game?.let(model::coverLink)
    if (game == null || (game.artVersion == 0L && link == null)) {
        fallback?.invoke() ?: MediaPlaceholder(game, modifier)
        return
    }
    // Key only the producer. Draw an exact in-memory hit immediately, and never
    // keep the previous game's pixels while a disk read is in flight.
    val revision = if (link != null) model.browser?.imageVersion else null
    val size = if (thumbnail && fallback != null) CoverSize.PREVIEW else if (thumbnail) CoverSize.THUMBNAIL else CoverSize.FULL
    val preview = browsing && !thumbnail && game.artVersion != 0L
    val bitmap = key(model, game.id, game.artVersion, size, link, revision, preview) {
        remember { model.cachedCover(game, size) } ?: run {
            // Local page turns can otherwise measure a title and system for every
            // tile, only to throw both away when disk previews arrive one frame later.
            var reading by remember { mutableStateOf(thumbnail && game.artVersion != 0L && fallback != null) }
            // Only upgrade the current preview when navigation settles. The keyed
            // producer is cancelled on another selection or artwork replacement.
            val initial = remember { if (preview) model.cachedCover(game, CoverSize.PREVIEW) else null }
            val result by produceState(initial) {
                if (preview) {
                    if (value == null) value = model.cover(game, CoverSize.PREVIEW, null)
                    delay(300)
                }
                model.cover(game, size, link)?.let { value = it }
                reading = false
            }
            if (reading) return
            result
        }
    }
    if (bitmap == null) fallback?.invoke() ?: MediaPlaceholder(game, modifier)
    else Image(
        bitmap.asImageBitmap(), "Artwork for ${game.title}",
        modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C2534)),
        contentScale = ContentScale.Fit,
    )
}

@Composable
private fun MediaPlaceholder(game: LocalGame?, modifier: Modifier) {
    val base = Color(discColors[((game?.id ?: 1) - 1).mod(discColors.size)])
    if (game?.platform == GamePlatform.DS) {
        Cartridge(base, modifier)
        return
    }
    Spacer(modifier.clip(RoundedCornerShape(12.dp)).drawWithCache {
        val backdrop = Brush.linearGradient(listOf(base, Color(0xFF101C2A)))
        val radius = size.minDimension * 0.39f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val shine = Brush.sweepGradient(listOf(
            Color.White.copy(0.28f), Color.White.copy(0.78f), Color.White.copy(0.12f),
            Color.White.copy(0.72f), Color.White.copy(0.28f),
        ), center)
        val rim = Stroke(1.dp.toPx())
        onDrawBehind {
            drawRect(backdrop)
            drawCircle(shine, radius, center)
            drawCircle(Color.White.copy(0.44f), radius * 0.95f, center, style = rim)
            drawCircle(base, radius * 0.32f, center)
            drawCircle(Color(0xFF101C2A), radius * 0.18f, center)
        }
    })
}

@Composable
private fun Cartridge(base: Color, modifier: Modifier) {
    Spacer(modifier.clip(RoundedCornerShape(12.dp)).drawWithCache {
        val backdrop = Brush.linearGradient(listOf(base, Color(0xFF101C2A)))
        val side = size.minDimension * 0.70f
        val left = (size.width - side) * 0.5f
        val top = (size.height - side) * 0.5f
        val shell = Path().apply {
            moveTo(left, top + side * 0.16f)
            lineTo(left + side * 0.16f, top)
            lineTo(left + side, top)
            lineTo(left + side, top + side)
            lineTo(left, top + side)
            close()
        }
        val plastic = Brush.linearGradient(listOf(Color(0xFF4B5769), Color(0xFF17202E)))
        val rim = Stroke((side * 0.018f).coerceAtLeast(1f))
        val label = Brush.linearGradient(listOf(Color.White, Color(0xFFC9E2E5)))
        onDrawBehind {
            drawRect(backdrop)
            drawPath(shell, plastic)
            drawPath(shell, Color.White.copy(0.55f), style = rim)
            drawRoundRect(label, Offset(left + side * 0.10f, top + side * 0.20f),
                Size(side * 0.80f, side * 0.62f), CornerRadius(side * 0.06f))
            drawRoundRect(base, Offset(left + side * 0.19f, top + side * 0.30f),
                Size(side * 0.62f, side * 0.25f), CornerRadius(side * 0.03f))
            drawRoundRect(base.copy(alpha = 0.6f), Offset(left + side * 0.19f, top + side * 0.62f),
                Size(side * 0.40f, side * 0.07f), CornerRadius(side * 0.03f))
        }
    })
}

@Composable
private fun LocalArtworkCard(game: LocalGame?, modifier: Modifier) {
    Box(modifier) {
        GameArt(game, Modifier.fillMaxSize())
        Text(game?.platform?.short ?: "GC", Modifier.padding(12.dp).background(Color(0xB0141C28), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp), color = Color.White, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun LocalArtworkScreen(
    game: LocalGame?, model: MomentViewModel, passive: Boolean = false,
) {
    // Reset scrolling between games without rebuilding the whole companion. GameArt
    // isolates the image producer separately by game and artwork revision.
    if (!passive && game == null) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("MOMENT  /  LIBRARY", color = Mint, fontWeight = FontWeight.Bold)
            Text(if (model.games.isEmpty()) "One folder for your games" else "Select a game",
                style = MaterialTheme.typography.headlineMedium)
            Text(if (model.games.isEmpty()) "Include subfolders for each system or mix games in one place."
                else "Artwork and details will appear here.", color = Muted)
        }
        return
    }
    val scroll = key(game?.id, passive) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(if (passive) "Dolphin session · companion view only" else "LOCAL GAME  ·  ${game?.platform?.label?.uppercase() ?: "GAMECUBE"}",
            color = Mint, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        LocalArtworkCard(game, Modifier.fillMaxWidth().height(215.dp))
        Text(game?.let { it.customTitle.ifBlank { model.metadata(it)?.title ?: it.heading } } ?: "Choose a GameCube game", color = Color.White, style = MaterialTheme.typography.headlineMedium,
            maxLines = if (passive) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        if (game != null) {
            if (game.customTitle.isNotEmpty()) Text(game.name, color = Muted, fontSize = 13.sp)
            val description = game.description.ifBlank { model.metadata(game)?.summary.orEmpty() }
            if (!passive && description.isNotBlank()) Text(description, color = Color(0xFFE2E9F2))
        } else Text("Select a file from the library.", color = Mint)
    }
}

@Composable
internal fun LocalDetailsScreen(
    model: MomentViewModel, error: String?, mainDisplayId: Int, secondaryDisplayId: Int?,
    canLaunchOnSecondDisplay: Boolean, onPickGame: () -> Unit, onPlayGame: () -> Unit,
) {
    val game = model.localGame
    val platform = game?.platform ?: GamePlatform.GAMECUBE
    val route = model.route(platform, game?.key)
    val profile = route?.adapter
    val second = model.playOnSecondDisplay && canLaunchOnSecondDisplay && secondaryDisplayId != null
    val destination = if (second) "second display (ID $secondaryDisplayId)" else "activity display (ID $mainDisplayId)"
    val problem = model.fileError
    val downloaded = game?.download != null
    val checking = model.verifyingLaunch
    key(game?.id) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MenuButton("back", 0, onClick = { model.back() }, outlined = true) { Text(if (model.localFromRemote) "← RoMM details" else "← Back to library") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                GameArt(game, Modifier.size(84.dp), thumbnail = true)
                Column(Modifier.weight(1f)) {
                    Text("LOCAL GAME · ${platform.label.uppercase()}", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(game?.let { it.customTitle.ifBlank { model.metadata(it)?.title ?: it.heading } } ?: "Choose one game", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    if (game != null && game.customTitle.isNotEmpty()) Text(game.name, color = Muted, fontSize = 13.sp)
                }
            }
            val recover = game?.folderOnly == true && (game.missing || model.folder?.unavailable == true || problem != null)
            // A scrolled page can otherwise reveal just the button and clip its explanation.
            val repair = remember { BringIntoViewRequester() }
            LaunchedEffect(problem) {
                if (problem != null) {
                    withFrameNanos { }
                    repair.bringIntoView()
                }
            }
            Column(Modifier.bringIntoViewRequester(repair), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(when {
                    downloaded && game?.missing == true -> "Unavailable. Remove this download and retry from RoMM."
                    downloaded -> "Saved in Moment’s internal storage. You can play offline."
                    game?.missing == true -> "Missing from the last scan. Restore and rescan, or choose its new file."
                    problem != null -> problem
                    recover -> "Check folder access or select this game directly."
                    game == null -> "Select an .rvz, .iso, .gcm or .gcz document. Your file stays in place."
                    platform == GamePlatform.DS -> "Open this .nds game in the selected WatermelonDS build first so it can find your saves."
                    platform == GamePlatform.PSX -> "Keep all disc tracks together. Verify the matching BIOS in RetroArch’s System directory."
                    route?.core != null -> "From the selected library folder. RetroArch controls saves."
                    game.folderOnly && profile == null -> "From ${model.folder?.name}. Discovery only."
                    game.folderOnly -> "From ${model.folder?.name}. Select this file directly to keep it independent of the folder."
                    platform != GamePlatform.GAMECUBE -> "Selected document · ${platform.label}"
                    else -> "Add games to your library folder, then rescan from the Start menu."
                }.let { if (downloaded && game?.missing == true) it else model.notice ?: it },
                    color = if (recover || problem != null || game?.missing == true) Warning else Muted, fontSize = 14.sp)
                if (recover) {
                    MenuButton("folder", 15, onClick = model::showFolder, outlined = true) { Text("Manage library folder") }
                }
                if (!downloaded && profile != null && route.core == null) MenuButton("picker", 20, onClick = onPickGame, enabled = !model.writing, outlined = true) {
                    Text(when {
                        model.importing -> "Checking file…"
                        game == null -> "Choose GC file"
                        problem != null || recover -> "Reselect ${platform.short} file"
                        else -> "Change ${platform.short} file"
                    })
                }
            }
            if (route?.core != null) {
                Text("Check Load Core in RetroArch for ${route.coreFilename}. If missing, use Core Downloader. Quit RetroArch before switching games.", color = Muted)
            } else if (platform == GamePlatform.THREE_DS) {
                Text("Azahar controls screen layout and touch. Use a decrypted base game and finish setup in Azahar first.", color = Muted)
            } else if (platform == GamePlatform.WIIU) {
                Text("Use a Wii U game archive (.wua). Finish setup in ${profile?.label ?: "your Wii U emulator"} before playing. This route is experimental.", color = Muted)
            } else if (platform == GamePlatform.SWITCH) {
                Text("Experimental. Check your game, firmware and key requirements in Eden first. Only standalone ExeFS NSP is recognised.", color = Muted)
            } else if (platform == GamePlatform.PS2) {
                Text("Finish setup and select your PS2 BIOS in ARMSX2 before playing. Use a PS2 ISO.", color = Muted)
            } else if (platform == GamePlatform.PSP) {
                Text("Complete PPSSPP setup first. Use Exit to return to Moment.", color = Muted)
            } else if (platform == GamePlatform.DS) {
                Text("WatermelonDS uses both screens. After Home, resume it from Recents. After Exit, press Back if its library appears.", color = Muted)
            } else if (platform == GamePlatform.GAMECUBE) {
                Text("Game display request: $destination", color = Muted)
                if (canLaunchOnSecondDisplay) {
                    MenuButton("display", 30, onClick = model::togglePlayDisplay, outlined = true) { Text("Change game display") }
                }
            }
            if (error != null) Text(error, color = Warning)
            // Installation guidance can push the highlighted Play below the fold.
            if (profile == null) Text("Direct launch unavailable. Review Emulator settings.", color = Warning)
            else key(error) {
                MenuButton("play", 40, onClick = {
                    if (checking != null) model.cancelVerification?.invoke() else onPlayGame()
                }, enabled = game != null && !game.missing && !model.writing) {
                    Text(if (checking != null) "Cancel check  ·  $checking%" else "Play in ${route.label}")
                }
            }
            if (game != null) {
                MenuButton("edit", 45, onClick = model::editDetails, enabled = !model.writing, outlined = true) {
                    Text("Edit details")
                }
                MenuButton("favourite", 48, onClick = model::toggleFavourite, enabled = !model.writing, outlined = true) {
                    Text(if (model.isFavourite(game)) "★  Remove from favourites" else "☆  Add to favourites")
                }
                MenuButton("route", 49, onClick = model::configureRoutes, outlined = true) { Text("Emulator settings") }
                MenuButton("remove", 50, onClick = model::askToRemove, enabled = !model.writing, outlined = true) {
                    Text(if (downloaded) "Remove download" else "Remove from library", color = Warning)
                }
                if (!downloaded) MenuButton("delete", 51, onClick = model::askToDelete,
                    enabled = !model.writing, outlined = true) { Text("Delete from device", color = Warning) }
                val description = game.description.ifBlank { model.metadata(game)?.summary.orEmpty() }
                if (description.isNotBlank()) Text(description, color = Muted,
                    modifier = Modifier.menuControl("notes", 60, onActivate = {}).padding(8.dp))
            }
        }
    }
}

@Composable
internal fun RemoveGameScreen(model: MomentViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val downloaded = model.localGame?.download != null
        val deleting = model.deletingFile
        Text(if (deleting) "Delete from device?" else if (downloaded) "Delete this download?" else "Remove from Moment?",
            color = Color.White, style = MaterialTheme.typography.headlineMedium)
        Text(model.localGame?.name.orEmpty(), color = Mint, fontWeight = FontWeight.Bold)
        Text(if (deleting) "Permanently deletes the selected game file, its library entry and preferences. This cannot be undone. Your RoMM server, saves and other files stay unchanged."
            else if (downloaded) "Deletes Moment’s saved file, its library entry and preferences. Your server and imported files stay unchanged."
            else "This removes the library entry and its preferences. The original game file stays on your device.",
            color = Muted)
        if (deleting && model.localGame?.platform == GamePlatform.PSX)
            Text("Only the selected CUE or M3U file is deleted. Companion discs and tracks are kept because other games may use them.", color = Muted)
        if (!deleting && model.localGame?.childUri != null) Text("A new scan can add this file again.", color = Muted)
        model.fileError?.let { Text(it, color = Warning) }
        MenuButton("back", 0, onClick = { model.back() }, enabled = !model.importing) { Text("Cancel") }
        MenuButton("confirmRemove", 10, onClick = model::removeSelected, enabled = !model.importing, outlined = true) {
            Text(if (deleting) "Permanently delete file" else if (downloaded) "Delete download" else "Remove entry", color = Warning)
        }
    }
}
