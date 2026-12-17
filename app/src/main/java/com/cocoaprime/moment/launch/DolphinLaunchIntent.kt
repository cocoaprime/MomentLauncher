package com.cocoaprime.moment.launch

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.LocalGame

object DolphinLaunchIntent {
    const val PACKAGE = "org.dolphinemu.dolphinemu"
    const val ACTIVITY = "$PACKAGE.ui.main.MainActivity"

    fun create(context: Context, game: LocalGame): Intent = Intent(Intent.ACTION_MAIN).apply {
        require(game.platform == GamePlatform.GAMECUBE && game.uri.scheme == "content")
        component = ComponentName(PACKAGE, ACTIVITY)
        data = game.uri
        clipData = ClipData.newUri(context.contentResolver, game.name, game.uri)
        // The dedicated session task hosts this fresh entry and its emulation
        // activity. Keep both above the session so normal exit resumes it.
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
