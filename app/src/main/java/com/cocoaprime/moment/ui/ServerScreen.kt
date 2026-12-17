package com.cocoaprime.moment.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.romm.Problem
import com.cocoaprime.moment.romm.RommConnection
import com.cocoaprime.moment.romm.ServerAddress
import com.cocoaprime.moment.romm.ServerLogin
import com.cocoaprime.moment.state.MomentViewModel

private val Heading = Color(0xFF9BE3C0)
private val Hint = Color(0xFFB8C4D6)
private val Alert = Color(0xFFFFC6AD)

@Composable
internal fun ServerScreen(model: MomentViewModel, connection: RommConnection) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        connection.permission(it)
    }
    val submit = {
        val needsPermission = Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        connection.check(needsPermission) {
            if (Build.VERSION.SDK_INT >= 37) permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }
    var confirming by remember { mutableStateOf(false) }
    val result = connection.result
    LaunchedEffect(connection.stage, connection.editing, result, connection.message) {
        when {
            connection.canCancel -> model.focusControl("cancelCheck")
            connection.idle && (result.problem != null || connection.message != null) -> model.focusControl("report")
        }
    }
    if (confirming) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Sign out of RoMM?", style = MaterialTheme.typography.headlineMedium)
            Text("Moment will forget the connection, cached catalogue and covers on this device. Your local games and the server token stay unchanged.")
            MenuButton("back", 0, { confirming = false; model.focusControl("signOut") }) { Text("Cancel") }
            MenuButton("forget", 10, {
                confirming = false
                connection.signOut()
            }, outlined = true) { Text("Sign out", color = Alert) }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (connection.idle) key(connection.editing) { ReconcileMenuFocus() }
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val split = maxWidth >= 650.dp * scale
        val short = maxHeight < 220.dp * scale
        val scroll = Modifier.verticalScroll(rememberScrollState())
        if (split) {
            Row(Modifier.fillMaxSize().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Column(Modifier.weight(1f).then(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ServerSummary(connection, model, short)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ServerActions(connection, submit) { model.focusControl("back"); confirming = true }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().then(scroll).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ServerSummary(connection, model, short)
                ServerActions(connection, submit) { model.focusControl("back"); confirming = true }
            }
        }
    }
}

@Composable
private fun ServerSummary(connection: RommConnection, model: MomentViewModel, short: Boolean) {
    MenuButton("back", 0, { model.back() }, outlined = true) {
        Text(when {
            model.inSetup -> "← Quick setup"
            model.serverFromRemote -> "← RoMM library"
            else -> "← Diagnostics"
        })
    }
    Text("RoMM connection", style = MaterialTheme.typography.headlineMedium)
    val account = connection.account
    val status = connection.result
    val label = when {
        connection.stage == RommConnection.Stage.LOADING -> "Opening secure storage…"
        account != null && account.login.address.plainHttp -> "Saved on device · Private HTTP"
        account != null -> "Saved on device · HTTPS"
        else -> "No saved connection"
    }
    Text(label, color = Hint)
    // If the status panel is taller than the viewport, bring the actual
    // outcome into view. Keep one report stop in the controller order.
    val outcome = status.problem?.guidance ?: connection.message
    val focusOutcome = short && connection.idle && outcome != null
    val report = Modifier.menuControl("report", 5, revealOn = outcome, onActivate = {})
    Column(Modifier.fillMaxWidth().then(if (focusOutcome) Modifier else report)
        .background(Color(0xFF1B2534), RoundedCornerShape(12.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (connection.editing) "SETUP CHECK" else "LAST CHECK", fontSize = 12.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = Heading)
        Text("Server   ·   " + (status.version?.let { "RoMM $it" } ?: "Unverified"))
        Text("Account   ·   " + if (status.authenticated) "Verified" else "Unverified")
        Text("Catalogue   ·   " + if (status.catalogue) "Read access" else "Unchecked")
        val progress = when (connection.stage) {
            RommConnection.Stage.CHECKING -> "Checking connection…"
            RommConnection.Stage.PERMISSION -> "Waiting for nearby devices permission…"
            RommConnection.Stage.SAVING -> "Updating secure storage…"
            else -> null
        }
        if (progress != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(progress, color = Hint)
        } else if (outcome != null) {
            Text(outcome, color = if (status.problem == null) Heading else Alert,
                modifier = if (focusOutcome) Modifier.fillMaxWidth().then(report).padding(8.dp) else Modifier,
                style = if (focusOutcome) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge)
        }
    }
    Text("Local play works without a server. A connection check reads a sample of the catalogue.",
        color = Hint, fontSize = 14.sp)
}

@Composable
private fun ServerActions(connection: RommConnection, submit: () -> Unit, askSignOut: () -> Unit) {
    val model = LocalMenu.current.model
    var field by remember { mutableStateOf<String?>(null) }
    if (connection.canCancel) {
        MenuButton("cancelCheck", 10, connection::cancel, outlined = true) { Text("Cancel check") }
        return
    }
    if (!connection.idle) return
    if (connection.editing) {
        Text("Server address", fontWeight = FontWeight.Bold)
        MenuButton("address", 10, { field = "address" }, outlined = true) {
            Text(if (connection.address.isBlank()) "Enter address" else "Edit address")
        }
        if (connection.chooseProtocol) {
            Text("Choose how to connect before entering the token.", color = Hint)
            MenuButton("https", 12, { connection.selectProtocol(true); model.focusControl("token") }) {
                Text("Use HTTPS")
            }
            if (connection.privateAddress) MenuButton("private", 13, {
                connection.selectProtocol(false)
                model.focusControl("http")
            }, outlined = true) { Text("Use private HTTP") }
        }
        if (connection.address.startsWith("http:", ignoreCase = true)) {
            Text("HTTP sends your token and library in plain text. Only use a trusted private network.",
                color = Alert, fontSize = 14.sp)
            MenuButton("http", 15, connection::toggleHttp, outlined = !connection.allowHttp) {
                Text(if (connection.allowHttp) "Private HTTP allowed · Turn off" else "Allow private HTTP")
            }
        }
        Text("Use a RoMM API token with permission to read your account, platforms and games.",
            color = Hint, fontSize = 14.sp)
        MenuButton("token", 20, { field = "token" }, enabled = !connection.chooseProtocol, outlined = true) {
            Text(if (connection.hasToken) "Replace token" else "Enter API token")
        }
        MenuButton("submit", 30, submit, enabled = !connection.chooseProtocol) { Text("Check and save") }
        if (connection.account != null) MenuButton("discard", 35, {
            connection.leave()
            model.focusControl("retry")
        }, outlined = true) {
            Text("Discard changes")
        }
        when (field) {
            "address" -> TextPrompt("Server URL", connection.address, ServerAddress.MAX_ADDRESS,
                { field = null }, confirm = "Use address", privateInput = true) {
                connection.changeAddress(it)
                field = null
            }
            "token" -> TextPrompt("API token", "", ServerLogin.MAX_TOKEN,
                { field = null }, confirm = "Use token", password = true) {
                connection.changeToken(it)
                field = null
            }
        }
    } else {
        if (connection.account != null) {
            if (connection.account?.login?.address?.plainHttp == true) {
                Text("Private HTTP is unencrypted. Use this connection only on a trusted network.", color = Alert)
            }
            MenuButton("retry", 10, submit) { Text("Check connection") }
        }
        MenuButton("change", 20, {
            connection.beginEdit()
            model.focusControl("address")
        }, outlined = true) { Text("Change connection") }
    }
    if (!connection.editing && (connection.account != null || connection.result.problem == Problem.STORE)) {
        if (connection.account != null) MenuButton("browse", 30, model::showRemote, outlined = true) {
            Text("Browse RoMM")
        }
        MenuButton("signOut", 40, askSignOut, outlined = true) { Text("Sign out", color = Alert) }
    }
}
