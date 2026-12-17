package com.cocoaprime.moment.catalog

import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import com.cocoaprime.moment.launch.EmulatorProfile
import com.cocoaprime.moment.download.InstalledGameProvider

internal interface DocumentAccess {
    fun displayName(uri: Uri): String
    fun hasGrant(uri: Uri): Boolean
    fun take(uri: Uri)
    fun enableStorage(tree: Uri) {}
    fun detachStorage(tree: Uri) {}
    fun release(uri: Uri)
    fun revokeLaunch(uri: Uri) {}
    fun validate(uri: Uri, name: String, platform: GamePlatform): List<Uri> = emptyList()
    fun canOpen(uri: Uri): Boolean
    fun delete(uri: Uri): Boolean = false
    fun input(uri: Uri): java.io.InputStream? = null
}

internal class AndroidDocuments(context: Context) : DocumentAccess {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val read = FLAG_GRANT_READ_URI_PERMISSION

    override fun displayName(uri: Uri): String = resolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
    )?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: uri.lastPathSegment.orEmpty()

    override fun hasGrant(uri: Uri) =
        InstalledGameProvider.owns(uri) || resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    override fun take(uri: Uri) = resolver.takePersistableUriPermission(uri, read)

    override fun revokeLaunch(uri: Uri) {
        for (profile in EmulatorProfile.entries) {
            runCatching { app.revokeUriPermission(profile.packageName, uri, read) }
        }
    }

    override fun enableStorage(tree: Uri) = RomStorage.select(app, tree)
    override fun detachStorage(tree: Uri) = RomStorage.detach(app, tree)

    override fun release(uri: Uri) {
        revokeLaunch(uri)
        // A platform export can independently own this same tree grant.
        if (uri.toString() in app.getSharedPreferences("folder_destinations", Context.MODE_PRIVATE).all.values) return
        resolver.releasePersistableUriPermission(uri, read)
    }

    override fun validate(uri: Uri, name: String, platform: GamePlatform): List<Uri> {
        if (platform == GamePlatform.PSX) {
            if (!DocumentsContract.isTreeUri(uri) || uri.authority != "com.android.externalstorage.documents")
                throw LibraryProblem("Scan this disc set in an Android storage folder.")
            val id = DocumentsContract.getDocumentId(uri)
            if (!id.endsWith("/$name") || name.contains('/')) throw LibraryProblem("Rescan this disc set.")
            val parent = id.dropLast(name.length)
            fun child(file: String) = DocumentsContract.buildDocumentUriUsingTree(uri, parent + file)
            val companions = PlayStationDisc.companions(name) { file, offset, size ->
                resolver.openAssetFileDescriptor(child(file), "r")?.use { it.block(offset, size) }
            } ?: throw LibraryProblem("Check the cue sheet and all disc tracks, then rescan.")
            return companions.map(::child)
        }
        val result = resolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            asset.createInputStream().use { input ->
                Discovery.inspect(name, null, asset.length.takeIf { it >= 0 }) { offset, length ->
                    if (offset != 0L) input.channel.position(asset.startOffset + offset)
                    input.block(length)
                }
            }
        }
        if (result?.platform != platform) throw LibraryProblem(result?.issue
            ?: "Cannot confirm this is a ${platform.label} game. Check the file and rescan.")
        return emptyList()
    }

    private fun android.content.res.AssetFileDescriptor.block(offset: Long, count: Int): ByteArray =
        createInputStream().use { input ->
            if (offset != 0L) input.channel.position(startOffset + offset)
            input.block(count)
        }

    private fun java.io.InputStream.block(count: Int): ByteArray {
        val data = ByteArray(count)
        var total = 0
        while (total < count) {
            val n = read(data, total, count - total)
            if (n <= 0) break
            total += n
        }
        return if (total == count) data else data.copyOf(total)
    }

    override fun input(uri: Uri) = resolver.openInputStream(uri)
    override fun delete(uri: Uri): Boolean {
        val mime = resolver.getType(uri) ?: throw LibraryProblem("Storage is unavailable. Reconnect it and retry.")
        require(mime != DocumentsContract.Document.MIME_TYPE_DIR)
        return DocumentsContract.deleteDocument(resolver, uri)
    }
    override fun canOpen(uri: Uri) = resolver.openFileDescriptor(uri, "r")?.use { true } == true
}
