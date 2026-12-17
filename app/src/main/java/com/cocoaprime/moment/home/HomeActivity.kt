package com.cocoaprime.moment.home

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cocoaprime.moment.MainActivity
import com.cocoaprime.moment.launch.DolphinSessionActivity
import com.cocoaprime.moment.ui.theme.MomentTheme

internal data class HomeInfo(
    val role: HomeRole = HomeRole.UNAVAILABLE,
    val fromHome: Boolean = false,
    val inDolphin: Boolean = false,
    val refresh: Int = 0,
    val otherPanel: Boolean = false,
    val hasCatalogue: Boolean = false,
    val swapButtons: Boolean = false,
)

internal sealed interface HomeTarget {
    data object Library : HomeTarget
    data object RoMM : HomeTarget
    data object Dolphin : HomeTarget
    data object Settings : HomeTarget
    data object Switch : HomeTarget
    data object Request : HomeTarget
    data class App(val component: ComponentName) : HomeTarget
}

/** One-shot, process-local navigation. Neither exported Activity interprets external extras. */
internal object HomeCatalogueRequest {
    private var expires = 0L
    fun request() { expires = android.os.SystemClock.elapsedRealtime() + 5000 }
    fun consume(): Boolean {
        val pending = expires > android.os.SystemClock.elapsedRealtime()
        expires = 0
        return pending
    }
}

/** Separate task. No second library model and no presentation over another app's display. */
class HomeActivity : ComponentActivity() {
    private val platform by lazy { HomePlatform(applicationContext) }
    private var info by mutableStateOf(HomeInfo())
    private var message by mutableStateOf<String?>(null)
    private var entry by mutableIntStateOf(0)
    private val prompt = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
        message = if (info.role == HomeRole.CURRENT) null else
            "Moment is available in Home settings. You can keep using it as an ordinary app."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        setContent {
            MomentTheme {
                key(entry) {
                    HomeScreen(info, message, platform::apps, ::open, ::finish) { message = null }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Incoming intents only reset the dashboard. Ignore data, extras and grants.
        setIntent(intent)
        message = null
        entry++
        refresh()
    }

    private fun refresh() {
        val game = runCatching { DolphinSessionActivity.gameTask(this)?.taskInfo }.getOrNull()
        val navigation = runCatching { com.cocoaprime.moment.state.NavigationStore(this).load() }.getOrNull()
        info = HomeInfo(platform.role(), intent.hasCategory(Intent.CATEGORY_HOME),
            game != null, info.refresh + 1,
            game != null && DolphinSessionActivity.needsCompanionTask(game.baseIntent),
            hasCatalogue = navigation?.remote?.owner?.isNotBlank() == true,
            swapButtons = navigation?.swapButtons == true)
    }

    private fun open(target: HomeTarget) {
        if (!hasWindowFocus()) return
        message = null
        try {
            when (target) {
                HomeTarget.Library, HomeTarget.RoMM -> {
                    if (DolphinSessionActivity.hasGameOnTop(this)) {
                        refresh()
                        return
                    }
                    if (target == HomeTarget.RoMM && info.hasCatalogue) HomeCatalogueRequest.request()
                    // Reuse the entire library task. WatermelonDS may own a separate task.
                    // Relaunching its icon on every visit can stack extra MainActivities.
                    LibraryTask.find(this)?.moveToFront() ?: startActivity(
                        Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }
                HomeTarget.Dolphin -> {
                    val session = checkNotNull(DolphinSessionActivity.gameTask(this))
                    val active = checkNotNull(session.taskInfo)
                    check(active.numActivities > 1 && active.taskId >= 0)
                    if (DolphinSessionActivity.needsCompanionTask(active.baseIntent) ||
                        LibraryTask.find(this) == null) {
                        // A game on the other panel may already be visible. Bringing just
                        // that task forward leaves a focusable Home above the companion.
                        // Recreate a trimmed companion if necessary. It checks the active session
                        // again and never launches a new game from this intent.
                        startActivity(Intent(this, MainActivity::class.java).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        ))
                    }
                    check(DolphinSessionActivity.resumeExisting(this, active.taskId))
                }
                HomeTarget.Settings -> openSettings(home = false)
                HomeTarget.Switch -> openSettings(home = true)
                HomeTarget.Request -> prompt.launch(platform.requestHome())
                is HomeTarget.App -> startActivity(checkNotNull(platform.appIntent(target.component)))
            }
        } catch (_: RuntimeException) {
            refresh()
            HomeCatalogueRequest.consume()
            message = when (target) {
                HomeTarget.Request -> "Android couldn’t show the chooser. Try Home settings."
                HomeTarget.Switch, HomeTarget.Settings -> "Open Settings from the notification shade, then Apps and Default apps."
                HomeTarget.Dolphin -> "Couldn’t return to Dolphin. Check the other display or Recents."
                HomeTarget.Library, HomeTarget.RoMM -> "Couldn’t open Moment. Settings and other apps are still available."
                is HomeTarget.App -> "That app is no longer available. Choose another app."
            }
        }
    }

    private fun openSettings(home: Boolean) {
        if (home) {
            val chooser = platform.settingsIntent(home = true)
            if (chooser != null && runCatching { startActivity(chooser) }.isSuccess) return
        }
        startActivity(checkNotNull(platform.settingsIntent(home = false)))
    }

    companion object {
        internal fun preview(context: Context) =
            Intent(context, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
