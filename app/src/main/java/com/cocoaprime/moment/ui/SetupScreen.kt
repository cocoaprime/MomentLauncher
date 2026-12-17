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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.R
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page

private val mint = Color(0xFF9BE3C0)
private val muted = Color(0xFFB9C6D8)
private data class SetupLayout(val compact: Boolean)
private val LocalSetupLayout = compositionLocalOf<SetupLayout> { error("Setup layout missing") }

@Composable
internal fun SetupScreen(model: MomentViewModel, dual: Boolean) {
    SetupMenu(model, dual)
}

@Composable
internal fun SetupMenu(model: MomentViewModel, dual: Boolean) {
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
            CompositionLocalProvider(LocalSetupLayout provides SetupLayout(compact)) {
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Column(Modifier.weight(1f)) { LocalChoices(model) }
                        Column(Modifier.weight(1f)) { OtherChoices(model, dual) }
                    }
                } else {
                    LocalChoices(model)
                    OtherChoices(model, dual)
                }
            }
            if (!wide) Text(controls, color = muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun LocalChoices(model: MomentViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel("ON THIS DEVICE")
        Choice("folder", 5, "Library folder",
            "Choose your ROMs folder. Games are discovered automatically.",
            !model.writing, action = model::showFolder)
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
    action: () -> Unit) {
    val menu = LocalMenu.current
    val selected = menu.active && menu.model.focusedControl() == key
    val focused = selected && enabled
    val layout = LocalSetupLayout.current
    val compact = layout.compact
    val typography = MaterialTheme.typography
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
            val tint = when {
                focused -> Color(0xFFD5EDE6)
                else -> muted
            }
            Text(note, color = tint, style = if (compact) typography.bodySmall else typography.bodyMedium)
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
        "folder" -> "One folder" to "Choose Roms on your SD card. Moment saves games in GC, PSP and other system folders, and covers and details in downloaded_media."
        "swap" -> "Screen roles" to "Swapping moves the library and its artwork. Choose where a GameCube game opens from its details."
        "server" -> "RoMM is optional" to "Local games work without an account. You can connect later from the library."
        "library" -> "Explore the library" to "Choose a library folder when you are ready."
        else -> "Your library" to "Choose your ROMs folder to discover games automatically."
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
