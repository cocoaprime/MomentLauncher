package com.cocoaprime.moment.launch

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import com.cocoaprime.moment.MainActivity
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.home.HomePlatform
import com.cocoaprime.moment.home.LibraryTask
import com.cocoaprime.moment.state.NavigationStore

/** A separate task under Dolphin gives us a normal-exit signal on either display. */
class DolphinSessionActivity : ComponentActivity() {
    private var leftForDolphin = false
    private var excludedLibrary: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == RESUME_TASK || savedInstanceState == null && fromHistory(intent)) {
            // A stale Home or Recents action must never start a game with an old document.
            finish()
            return
        }
        enableEdgeToEdge()
        leftForDolphin = savedInstanceState?.getBoolean("leftForDolphin") ?: false
        excludedLibrary = savedInstanceState?.getInt(EXCLUDED_TASK, -1)?.takeIf { it >= 0 }
        if (savedInstanceState == null) {
            val uri = intent.data
            if (uri == null || uri.scheme != "content") {
                returnToMoment(failed = true)
                return
            }
            excludedLibrary = LibraryTask.hideDuringPlay(
                this, intent.getIntExtra(LIBRARY_TASK, -1), HomePlatform(applicationContext).role(),
                passive = needsCompanionTask(intent)
            )
            try {
                startActivity(EmulatorProfile.DOLPHIN.request(this,
                    LocalGame(intent.getStringExtra(GAME_NAME).orEmpty(), uri)))
            } catch (_: RuntimeException) {
                runCatching { revokeUriPermission(DolphinLaunchIntent.PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                returnToMoment(failed = true)
                return
            }
            NavigationStore(applicationContext)
                .recordLaunch(intent.getLongExtra(GAME_ID, 0L))
        }
    }

    override fun onPause() {
        if (!isFinishing) leftForDolphin = true
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (leftForDolphin && !isFinishing) returnToMoment()
    }

    override fun onDestroy() {
        if (isFinishing) LibraryTask.restore(this, excludedLibrary)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("leftForDolphin", leftForDolphin)
        excludedLibrary?.let { outState.putInt(EXCLUDED_TASK, it) }
        super.onSaveInstanceState(outState)
    }

    private fun returnToMoment(failed: Boolean = false) {
        LibraryTask.restore(this, excludedLibrary)
        excludedLibrary = null
        val returnIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (failed) action = FAILED
        }
        val origin = intent.getIntExtra(RETURN_DISPLAY, Display.DEFAULT_DISPLAY)
        try {
            val options = getSystemService(DisplayManager::class.java).getDisplay(origin)?.let {
                ActivityOptions.makeBasic().setLaunchDisplayId(it.displayId).toBundle()
            }
            startActivity(returnIntent, options)
        } catch (_: IllegalArgumentException) {
            // The display can disappear between lookup and dispatch.
            startActivity(returnIntent)
        } catch (_: SecurityException) {
            startActivity(returnIntent)
        }
        finishAndRemoveTask()
    }

    companion object {
        private const val GAME_ID = "gameId"
        private const val GAME_NAME = "gameName"
        private const val RETURN_DISPLAY = "returnDisplay"
        private const val LIBRARY_TASK = "libraryTask"
        private const val EXCLUDED_TASK = "excludedTask"
        const val FAILED = "com.cocoaprime.moment.DOLPHIN_FAILED"

        /** Only inspect this app's own session task. The isolated root remains below
         * Dolphin during sleep. On ordinary exit the root is the only activity left. */
        internal fun hasGameOnTop(context: Context): Boolean = gameTask(context) != null

        // Home can resume the user's existing task without dispatching a second game.
        internal fun gameTask(context: Context): ActivityManager.AppTask? {
            val root = ComponentName(context, DolphinSessionActivity::class.java)
            val manager = context.getSystemService(ActivityManager::class.java)
            return manager.appTasks.firstOrNull { task ->
                val info = runCatching { task.taskInfo }.getOrNull() ?: return@firstOrNull false
                info.baseIntent.component == root && info.numActivities > 1
            }
        }

        private const val RESUME_TASK = "com.cocoaprime.moment.RESUME_DOLPHIN_TASK"

        internal fun fromHistory(intent: Intent) =
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

        /** Recheck the exact task after a window transition. Never replay a launch intent. */
        internal fun resumeExisting(context: Context, taskId: Int): Boolean = runCatching {
            val task = gameTask(context) ?: return false
            val info = task.taskInfo ?: return false
            if (taskId < 0 || info.taskId != taskId || info.numActivities <= 1) return false
            if (needsCompanionTask(info.baseIntent)) {
                // On Thor moveToFront on the other display can also raise Android Home.
                task.startActivity(context, resumeIntent(context), null)
            } else task.moveToFront()
            true
        }.getOrDefault(false)

        /** With AppTask.startActivity on an active task NEW_TASK only brings it
         * forward. The private target is deliberately inert if that task just ended. */
        internal fun resumeIntent(context: Context) =
            Intent(context, DolphinSessionActivity::class.java).setAction(RESUME_TASK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private const val OTHER_SCREEN = "com.cocoaprime.moment.DOLPHIN_OTHER_SCREEN"

        /** A session marker survives the base-intent filter without identifying hardware
         * or an edition. It belongs only to the private task, never the Dolphin intent. */
        internal fun needsCompanionTask(base: Intent) = base.identifier == OTHER_SCREEN

        fun createIntent(
            context: Context, game: LocalGame, returnDisplayId: Int, targetDisplayId: Int = returnDisplayId,
        ): Intent =
            Intent(context, DolphinSessionActivity::class.java).apply {
                require(game.platform == GamePlatform.GAMECUBE && game.uri.scheme == "content")
                data = game.uri
                // Android 13 can destroy an excluded background task behind Home the next
                // time another app opens. Keep the primary game reachable in Recents.
                if (targetDisplayId != returnDisplayId) {
                    identifier = OTHER_SCREEN
                    addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                }
                putExtra(GAME_ID, game.id)
                putExtra(GAME_NAME, game.name)
                putExtra(RETURN_DISPLAY, returnDisplayId)
                if (context is MainActivity) putExtra(LIBRARY_TASK, context.taskId)
                // A new session must not reuse an idle library or move Moment's task.
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
    }
}
