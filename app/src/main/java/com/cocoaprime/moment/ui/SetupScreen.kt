package com.cocoaprime.moment.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cocoaprime.moment.R
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.launch.EmulatorProfile
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val mint = Color(0xFF9BE3C0)
private val muted = Color(0xFFB9C6D8)
private data class SetupLayout(val profiles: Set<EmulatorProfile>?, val compact: Boolean)
private val LocalSetupLayout = compositionLocalOf<SetupLayout> { error("Setup layout missing") }

@Composable
internal fun SetupScreen(model: MomentViewModel, dual: Boolean, pick: (GamePlatform) -> Unit) {
    val manager = LocalContext.current.packageManager
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val available by produceState<Set<EmulatorProfile>?>(null, manager, lifecycle) {
        if (lifecycle == Lifecycle.State.RESUMED) value = withContext(Dispatchers.IO) {
            EmulatorProfile.entries.filterTo(mutableSetOf()) { it.availabilityError(manager) == null }
        }
    }
    SetupMenu(model, dual, available, pick)
}

@Composable
internal fun SetupMenu(
    model: MomentViewModel, dual: Boolean, available: Set<EmulatorProfile>?, pick: (GamePlatform) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        ReconcileMenuFocus()
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val wide = maxWidth >= 720.dp * scale
        // A card taller than the viewport could never be fully revealed by A.
        val compact = maxHeight < 165.dp * scale && maxWidth < 300.dp * scale
        val controls = "D-pad to move  ·  ${model.confirmLabel} to select  ·  ${model.backLabel} to " + if (model.firstSetup) "skip" else "go back"
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (compact) 10.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null,
                    Modifier.size(58.dp).background(Color(0xFF1D2B37), RoundedCornerShape(16.dp)))
                Column(Modifier.weight(1f)) {
                    Text(if (model.firstSetup) "Welcome to Moment" else "Quick setup",
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("Start with your ROMs folder.", color = muted)
                }
                if (wide) Text(controls, color = mint, fontSize = 14.sp)
            }
            CompositionLocalProvider(LocalSetupLayout provides SetupLayout(available, compact)) {
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Column(Modifier.weight(1f)) { LocalChoices(model, pick) }
                        Column(Modifier.weight(1f)) { OtherChoices(model, dual) }
                    }
                } else {
                    LocalChoices(model, pick)
                    OtherChoices(model, dual)
                }
            }
            if (!wide) Text(controls, color = muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun LocalChoices(model: MomentViewModel, pick: (GamePlatform) -> Unit) {
    val available = LocalSetupLayout.current.profiles
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("ON THIS DEVICE")
        // Keep a failure on the action that opened Files, including when the heading has scrolled away.
        val issue = model.fileError
        val failedControl = remember(issue) { if (issue != null) model.focusedControl() else null }
        Choice("folder", 5, "Library folder",
            "Recommended for RoMM. Choose a folder on your SD card for games and media.", !model.writing, action = model::showFolder)
        val gc = when (available?.contains(EmulatorProfile.DOLPHIN)) {
            true -> "Choose an RVZ file. Official Dolphin is installed."
            false -> "Choose an RVZ file. Install or enable official Dolphin to play."
            null -> "Choose an RVZ file for official Dolphin."
        }
        Choice("add", 10, "Add a GameCube game", gc, !model.writing,
            issue = issue.takeIf { failedControl == "add" }) { pick(GamePlatform.GAMECUBE) }
        val ds = if (available?.contains(EmulatorProfile.WATERMELON_DS) == false)
            "Install WatermelonDS from GitHub and open your .nds file there first."
        else "Open your .nds file in the GitHub build of WatermelonDS first."
        Choice("addDS", 20, "Add a Nintendo DS game", ds, !model.writing,
            issue = issue.takeIf { failedControl == "addDS" }) { pick(GamePlatform.DS) }
    }
}

@Composable
private fun OtherChoices(model: MomentViewModel, dual: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("OPTIONS")
        if (dual) {
            val layout = if (model.catalogueOnMain) "Library here, artwork on the other screen."
                else "Artwork here, library on the other screen."
            Choice("swap", 40, "Swap screen roles", layout, !model.importing, action = model::swapRoles)
        } else {
            Text("Library and artwork share this screen. You can swap roles when a second screen is available.",
                color = muted)
        }
        Choice("server", 50, "RoMM connection", "Optional. Browse your server using an API token.",
            !model.writing, action = model::showServer)
        Choice("library", 60, "Open library",
            "Skip setup or return later through Diagnostics → Quick setup.", !model.importing, action = model::finishSetup)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = mint, fontSize = 12.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun Choice(key: String, order: Int, title: String, note: String, enabled: Boolean,
    issue: String? = null, action: () -> Unit) = key(issue) {
    val menu = LocalMenu.current
    val selected = menu.active && menu.model.focusedControl() == key
    val focused = selected && enabled
    val layout = LocalSetupLayout.current
    val compact = layout.compact
    val typography = MaterialTheme.typography
    // A late package check can resize this card or a card above it. Reveal
    // the current choice again without replacing its input or click handlers.
    Row(Modifier.fillMaxWidth().menuControl(key, order, enabled, revealOn = layout, onActivate = action)
        .clip(RoundedCornerShape(12.dp))
        .background(if (focused) Color(0xFF203D39) else Color(0xFF1B2332))
        .clickable(enabled = menu.active && enabled, role = Role.Button) {
            if (menu.active) {
                menu.model.focusControl(key)
                action()
            }
        }.padding(horizontal = if (compact) 10.dp else 16.dp, vertical = if (compact) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) Color.White else muted, fontWeight = FontWeight.SemiBold,
                style = if (compact) typography.titleSmall else typography.titleMedium)
            val caption = if (selected && menu.model.importing) "Checking the selected file…" else issue ?: note
            val tint = when {
                issue != null -> Color(0xFFFFC6AD)
                focused -> Color(0xFFD5EDE6)
                else -> muted
            }
            Text(caption, color = tint, style = if (compact) typography.bodySmall else typography.bodyMedium)
        }
        if (enabled && !compact) Text(if (key == "swap") "⇄" else "›", color = mint, fontSize = 24.sp)
    }
}

/** This panel explains the active choice. All interactive setup actions belong to the activity. */
@Composable
internal fun SetupCompanion(model: MomentViewModel) {
    val choice = when (model.page) {
        Page.FOLDER, Page.DISCONNECT -> "folder"
        Page.SERVER -> "server"
        else -> model.focusedControl()
    }
    val (title, note) = when (choice) {
        "addDS" -> "Nintendo DS" to "Choose the same file you opened in WatermelonDS. Both screens belong to the game while you play."
        "folder" -> "One folder" to "Choose Roms on your SD card. Moment saves games in GC, PSP and other system folders, and covers and details in downloaded_media."
        "swap" -> "Screen roles" to "Swapping moves the library and its artwork. Choose where a GameCube game opens from its details."
        "server" -> "RoMM is optional" to "Local games work without an account. You can connect later from the library."
        "library" -> "Explore the library" to "Choose a library folder or add a game when you are ready."
        else -> "GameCube" to "Choose a game in Files, then select Play in Dolphin. You can choose the game screen in its details."
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionLabel("MOMENT  /  QUICK SETUP")
        Column(Modifier.fillMaxWidth().background(Color(0xFF1B2332), RoundedCornerShape(18.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(86.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium, color = Color.White)
            Text(note, color = muted)
        }
        Text(if (model.catalogueOnMain) "This screen will show artwork." else "This screen will show the library.",
            color = mint, fontWeight = FontWeight.SemiBold)
    }
}
