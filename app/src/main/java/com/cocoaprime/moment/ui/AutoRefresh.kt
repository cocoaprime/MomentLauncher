package com.cocoaprime.moment.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cocoaprime.moment.state.MomentViewModel
import com.cocoaprime.moment.state.Page
import com.cocoaprime.moment.state.RemoteBrowser

internal fun canRefresh(context: Context, browser: RemoteBrowser): Boolean =
    Build.VERSION.SDK_INT < 37 || !browser.account.login.address.localNetwork ||
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/** Only the interactive activity observes sleep. A wake is consumed by one foreground catalogue. */
@Composable
internal fun AutoRefresh(model: MomentViewModel, browser: RemoteBrowser) {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val displays = context.getSystemService(DisplayManager::class.java)
    val power = context.getSystemService(PowerManager::class.java)
    fun awake(): Boolean = power.isInteractive && when (displays.getDisplay(Display.DEFAULT_DISPLAY)?.state) {
        Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> false
        else -> true
    }
    var interactive by remember(browser) { mutableStateOf(awake()) }
    DisposableEffect(context, browser) {
        fun observe(now: Boolean) {
            if (!now && interactive) browser.requestRefresh()
            interactive = now
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) observe(awake())
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = observe(awake())
        }
        displays.registerDisplayListener(listener, null)
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            context.unregisterReceiver(receiver)
            displays.unregisterDisplayListener(listener)
        }
    }
    val foreground = interactive && lifecycle == Lifecycle.State.RESUMED && canRefresh(context, browser)
    val allowed = foreground &&
        (model.page == Page.REMOTE || model.page == Page.REMOTE_DETAILS ||
            model.page == Page.CATALOGUE || model.page == Page.LOCAL_DETAILS || model.page == Page.FOLDER) &&
        !model.searching && !model.writing && model.verifyingLaunch == null && !browser.busy &&
        model.transfers.none { it.active }
    if (allowed && !browser.refreshDue && model.gridEnabled && !model.scanning && !model.matchingMetadata) {
        LaunchedEffect(browser, browser.snapshot.syncedAt) { browser.pollCatalogue() }
    }
    LaunchedEffect(browser, allowed, browser.refreshDue) {
        if (allowed && browser.refreshDue && !browser.busy) browser.refresh()
    }
}
