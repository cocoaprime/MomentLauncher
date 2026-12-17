package com.cocoaprime.moment.catalog

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import com.cocoaprime.moment.romm.ConnectionIssue
import com.cocoaprime.moment.romm.Problem

/** Only a successful, explicit library selection opts into writes. An older read grant
 * or a saved standalone destination is never implicit permission to publish media. */
internal object RomStorage {
    const val PROVIDER = "com.android.externalstorage.documents"
    private const val ROOT = "library_root"
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private fun prefs(context: Context) = context.getSharedPreferences("folder_destinations", Context.MODE_PRIVATE)

    fun writable(context: Context, tree: Uri): Boolean =
        tree.authority == PROVIDER && prefs(context).getString(ROOT, null) == tree.toString() &&
            context.contentResolver.persistedUriPermissions.any {
                it.uri == tree && it.isReadPermission && it.isWritePermission
            }

    fun select(context: Context, tree: Uri) {
        if (tree.authority != PROVIDER) return
        try {
            context.contentResolver.takePersistableUriPermission(tree, WRITE)
            prefs(context).edit { putString(ROOT, tree.toString()) }
        } catch (_: SecurityException) {
            // Scanning remains available with read-only access.
        }
    }

    fun detach(context: Context, tree: Uri) {
        val saved = prefs(context)
        if (saved.getString(ROOT, null) != tree.toString()) return
        saved.edit { remove(ROOT) }
        if (tree.toString() !in saved.all.values)
            runCatching { context.contentResolver.releasePersistableUriPermission(tree, WRITE) }
    }
}

/** Resolve only direct children returned by the built-in provider. Never infer an SD
 * card path, accept an incomplete listing, or silently use a provider-renamed folder. */
internal class StorageTree(val resolver: ContentResolver, val tree: Uri) {
    init {
        require(tree == DocumentsContract.buildTreeDocumentUri(RomStorage.PROVIDER,
            DocumentsContract.getTreeDocumentId(tree)))
    }
    val root = document(DocumentsContract.getTreeDocumentId(tree))
    fun document(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    fun children(parent: Uri): List<DocumentEntry> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        return resolver.query(query, FolderScanner.columns, null, null, null)?.use {
            FolderScanner.entries(it, CancellationSignal())
        } ?: throw ConnectionIssue(Problem.FOLDER_WRITE)
    }

    fun directory(parent: Uri, name: String): Uri = synchronized(directoryLock) {
        val matches = children(parent).filter { it.name.equals(name, true) }
        if (matches.isNotEmpty()) {
            val entry = matches.singleOrNull()?.takeIf { it.directory && !it.incomplete }
                ?: throw ConnectionIssue(Problem.FOLDER_EXISTS)
            document(entry.id)
        } else create(parent, Document.MIME_TYPE_DIR, name)
    }

    fun create(parent: Uri, mime: String, name: String): Uri {
        val created = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw ConnectionIssue(Problem.FOLDER_WRITE)
        if (displayName(created) != name) throw ConnectionIssue(Problem.FOLDER_EXISTS)
        return created
    }

    fun displayName(uri: Uri): String = resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME),
        null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: throw ConnectionIssue(Problem.FOLDER_WRITE)

    companion object {
        private val directoryLock = Any()
    }
}
