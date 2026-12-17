package com.cocoaprime.moment.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.launch.Route
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun EmulatorSettings(model: MomentViewModel) {
    val game = model.localGame.takeIf { model.page == Page.GAME_ROUTE }
    val manager = LocalContext.current.packageManager
    val issues by produceState<Map<Route, String?>>(emptyMap(), manager) {
        value = withContext(Dispatchers.IO) {
            Route.entries.associateWith { it.adapter?.availabilityError(manager) }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MenuButton("back", 0, onClick = { model.back() }, outlined = true) { Text("← Back") }
        Text(game?.title ?: "Emulator settings", style = MaterialTheme.typography.headlineMedium)
        Text(if (game == null) "Defaults apply unless a game has its own setting."
            else "Choose a setting for this game only.", color = Color(0xFFB5C0D1))
        for (system in GamePlatform.entries) {
            if (game != null && system != game.platform) continue
            val key = game?.key ?: system.id
            val route = model.route(system, game?.key)
            val order = 10 + system.ordinal * 10
            Text(system.label, color = Color(0xFF8FD8D7), style = MaterialTheme.typography.titleMedium)
            val reset = if (game == null) "Recommended" else "Use platform default"
            val fallback = if (game == null) Route.recommended(system) else model.route(system)
            MenuButton("reset$key", order, onClick = { model.setRoute(system, null) },
                outlined = model.hasRoute(key)) { Text("$reset  ·  ${fallback?.label ?: "Check settings"}") }
            Route.options(system).forEachIndexed { index, option ->
                if (option.adapter != null && (game != null || Route.options(system).size > 1)) {
                    MenuButton("$key-${option.name}", order + index + 1,
                        onClick = { model.setRoute(system, option) },
                        outlined = !model.hasRoute(key) || route != option) { Text(option.label) }
                }
            }
            val message = when {
                route == null -> "Incompatible setting. Restore the default."
                route.adapter == null -> "Discovery only · Direct launch is awaiting verification."
                route !in issues -> "Checking emulator…"
                issues[route] == null && route.core != null ->
                    "Core status unknown. Verify ${route.coreFilename} in RetroArch → Load Core. Use Core Downloader if missing."
                else -> issues[route] ?: "Available · ${system.accepted}"
            }
            Text(message, color = Color(0xFFB5C0D1))
        }
    }
}
