package com.cocoaprime.moment.download

import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.pm.PackageManager
import android.net.Uri
import android.os.StatFs
import androidx.core.content.FileProvider
import com.cocoaprime.moment.catalog.FileFingerprint
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.AndroidDocuments
import com.cocoaprime.moment.launch.Route
import com.cocoaprime.moment.state.NavigationStore
import com.cocoaprime.moment.romm.ConnectionIssue
import com.cocoaprime.moment.romm.GameFile
import com.cocoaprime.moment.romm.Problem
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID

internal data class Destination(val available: Long, val problem: Problem?)

/** The installation directory belongs only to Moment. Imported games never pass through this code. */
internal class DownloadFiles(
    context: Context,
    private val space: () -> Long = { StatFs(context.filesDir.path).availableBytes },
    private val emulator: ((Uri?) -> Boolean)? = null,
) {
    private val app = context.applicationContext
    private val stage = File(app.noBackupFilesDir, "receiving")
    private val installed = File(app.filesDir, "installed")

    fun emulatorAvailable(system: GamePlatform = GamePlatform.GAMECUBE, key: String? = null) =
        emulator?.invoke(null) ?: allowed(app, null, system, key)

    fun check(size: Long, system: GamePlatform = GamePlatform.GAMECUBE): Destination {
        val bytes = runCatching { space() }.getOrDefault(-1L)
        val problem = when {
            bytes < 0 -> Problem.DOWNLOAD_WRITE
            bytes - RESERVED < size -> Problem.DOWNLOAD_SPACE
            !emulatorAvailable(system) -> Problem.DOWNLOAD_EMULATOR
            else -> null
        }
        return Destination(bytes, problem)
    }

    fun newTicket(extension: String = "rvz"): String {
        val id = UUID.randomUUID().toString()
        if (part(id).exists() || target(id, extension).exists()) throw ConnectionIssue(Problem.DOWNLOAD_WRITE)
        return id
    }

    internal fun part(id: String) = File(stage, InstalledGameProvider.filename(id) + ".part")
    internal fun target(id: String, extension: String = "rvz") = File(installed, InstalledGameProvider.filename(id, extension))
    internal fun uri(id: String, extension: String = "rvz"): Uri =
        InstalledGameProvider.document(
            FileProvider.getUriForFile(app, InstalledGameProvider.AUTHORITY, target(id, extension))
        ).also {
            check(InstalledGameProvider.owns(it))
        }

    fun receive(id: String, file: GameFile, input: InputStream, progress: (Long) -> Unit) {
        val part = part(id)
        val output = writing {
            stage.mkdirs()
            if (!part.createNewFile()) throw IOException()
            part.outputStream()
        }
        output.use {
            file.receive(input, it, progress)
            writing { it.fd.sync() }
        }
    }

    /** Also handles recovery on either side of a move. Existence alone never counts as success. */
    fun verify(id: String, file: GameFile, progress: (Long) -> Unit): Uri = writing {
        val destination = target(id, file.extension)
        val staged = part(id)
        if (!destination.exists()) {
            installed.mkdirs()
            // Both paths are in app-private internal storage. Never replace an existing path.
            Files.move(staged.toPath(), destination.toPath())
        }
        if (destination.length() != file.size) throw ConnectionIssue(Problem.DOWNLOAD_INTEGRITY)
        val uri = uri(id, file.extension)
        // Validate from the same read-only provider and URI that the selected emulator will open.
        val input = app.contentResolver.openInputStream(uri) ?: throw IOException()
        input.buffered().use {
            if (file.platform == GamePlatform.GAMECUBE) {
                it.mark(512)
                file.checkContainer(it)
                it.reset()
            } else {
                try {
                    AndroidDocuments(app).validate(uri, file.filename, file.platform)
                } catch (_: com.cocoaprime.moment.catalog.LibraryProblem) {
                    throw ConnectionIssue(Problem.DOWNLOAD_CONTENT)
                }
            }
            if (!FileFingerprint(file.size, file.sha1).matches(it, progress)) {
                throw ConnectionIssue(Problem.DOWNLOAD_INTEGRITY)
            }
        }
        if (!(emulator?.invoke(uri) ?: allowed(app, uri, file.platform, null))) throw ConnectionIssue(Problem.DOWNLOAD_EMULATOR)
        Files.deleteIfExists(staged.toPath())
        uri
    }

    fun discard(id: String, extension: String = "rvz") = writing {
        Files.deleteIfExists(part(id).toPath())
        app.revokeUriPermission(uri(id, extension), FLAG_GRANT_READ_URI_PERMISSION)
        Files.deleteIfExists(target(id, extension).toPath())
    }

    companion object {
        // Leave headroom for Android, the library and other apps even on a large download.
        const val RESERVED = 256L * 1024 * 1024

        private fun allowed(context: Context, uri: Uri?, system: GamePlatform, key: String?): Boolean {
            val profile = Route.resolve(system, NavigationStore(context).load().routes, key)?.adapter ?: return false
            val manager = context.packageManager
            if (profile.availabilityError(manager) != null) return false
            if (uri == null) return true
            // Confirm an explicit read-only grant to the tested package. The normal launch
            // creates its own grant, so this probe need not leave the file shared.
            return runCatching {
                val uid = manager.getActivityInfo(profile.component, 0).applicationInfo.uid
                val read = FLAG_GRANT_READ_URI_PERMISSION
                context.grantUriPermission(profile.packageName, uri, read)
                try {
                    context.checkUriPermission(uri, -1, uid, read) == PackageManager.PERMISSION_GRANTED
                } finally {
                    context.revokeUriPermission(profile.packageName, uri, read)
                }
            }.getOrDefault(false)
        }
    }
}
