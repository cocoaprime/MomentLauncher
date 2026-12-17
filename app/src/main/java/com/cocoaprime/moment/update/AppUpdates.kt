package com.cocoaprime.moment.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.cocoaprime.moment.romm.AccountVault
import kotlinx.coroutines.*
import java.io.File

internal class AppUpdates(
    private val app: Context,
    private val scope: CoroutineScope,
    private val findUpdate: suspend () -> Update? = GitHubUpdates()::check,
) {
    private var cleanupFailed = false
    private var lastCheck: Long? = null
    private var verified: File? = null
    var available by mutableStateOf<Update?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("Ready to check for updates.")
        private set

    private fun runTask(message: String, failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = message
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GitHubLimited) {
                status = "GitHub limited or refused this request. Try again later."
            } catch (_: Exception) {
                status = failure
            } finally {
                if (cleanupFailed) status += " Couldn’t remove old GitHub access. Revoke the old token on GitHub."
                busy = false
            }
        }
    }

    fun checkUpdates(automatic: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (automatic && lastCheck?.let { now - it < 6 * 60 * 60_000L } == true) return
        runTask("Checking GitHub…", "Couldn’t check updates. Check the connection and try again.") {
            val firstCheck = lastCheck == null
            lastCheck = now
            val next = withContext(Dispatchers.IO) {
                // Retire the private updater without reading its token or touching the RoMM vault.
                if (firstCheck) {
                    try {
                        AccountVault(app, "github-updates").erase()
                    } catch (_: Exception) {
                        // Retry next cold start. Public checks never use this vault.
                        cleanupFailed = true
                    }
                }
                findUpdate()
            }
            if (available != next) verified = null
            available = next
            status = if (next == null) "Moment is up to date." else "Moment ${next.version} is available."
        }
    }

    val ready get() = verified != null

    fun download() {
        val next = available ?: return
        runTask("Downloading and verifying Moment…", "Download or verification failed. Nothing installed.") {
            verified = withContext(Dispatchers.IO) {
                GitHubUpdates().download(app, next)
            }
            status = "Moment ${next.version} verified. Android will ask before installing."
        }
    }

    fun install(context: Context) {
        val file = verified ?: return
        try {
            if (!file.isFile) {
                verified = null
                status = "The cached update expired. Download it again."
                return
            }
            if (!context.packageManager.canRequestPackageInstalls()) {
                status = "Allow installs from Moment, then return and choose Install."
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri()))
                return
            }
            val uri = FileProvider.getUriForFile(context, "${app.packageName}.updates", file)
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val installer = checkNotNull(context.packageManager.resolveActivity(intent,
                PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY)).activityInfo
            intent.setClassName(installer.packageName, installer.name)
            context.startActivity(intent)
        } catch (_: Exception) {
            status = "Couldn’t open Android’s package installer."
        }
    }
}
