package com.cocoaprime.moment.home

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.cocoaprime.moment.MainActivity

/** Only tasks rooted at the library belong here. Never change Android Home,
 * an emulator's own task or the private root underneath the running game. */
internal object LibraryTask {
    fun find(context: Context, id: Int? = null): ActivityManager.AppTask? {
        val library = ComponentName(context, MainActivity::class.java)
        val tasks = context.getSystemService(ActivityManager::class.java).appTasks
        return tasks.firstOrNull { task ->
            val info = runCatching { task.taskInfo }.getOrNull() ?: return@firstOrNull false
            info.baseIntent.component == library && info.numActivities > 0 && (id == null || info.taskId == id)
        }
    }

    /** Hide only the passive companion card while our Home supplies Return to Dolphin.
     * When the game is on the activity display the library is itself a Return action.
     * Excluding it lets Android trim the task that owns the other display's artwork. */
    fun hideDuringPlay(context: Context, id: Int, role: HomeRole, passive: Boolean): Int? {
        if (!passive || id < 0 || role != HomeRole.CURRENT) return null
        return runCatching {
            val task = find(context, id) ?: return null
            val flags = task.taskInfo?.baseIntent?.flags ?: return null
            if (flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0) return null
            task.setExcludeFromRecents(true)
            id
        }.getOrNull()
    }

    fun restore(context: Context, id: Int?) {
        if (id == null || id < 0) return
        // A task can go away between lookup and the platform call.
        runCatching { find(context, id)?.setExcludeFromRecents(false) }
    }
}
