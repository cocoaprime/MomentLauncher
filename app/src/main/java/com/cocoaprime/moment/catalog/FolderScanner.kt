package com.cocoaprime.moment.catalog

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException

/** One serialized reader per store. Reuse successful classifications only on a trusted
 * provider with size and modification time. Explicit scans always inspect the header. */
internal class FolderScanner(private val resolver: ContentResolver) {
    private data class Stamp(val item: DocumentEntry, val hint: GamePlatform?)
    private var previous = emptyMap<Stamp, Discovery.Finding>()
    private var lastRoot: Uri? = null

    fun read(tree: Uri, signal: CancellationSignal, automatic: Boolean, progress: (Int) -> Unit): FolderListing {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
        val id = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val name = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null, signal)
            ?.use {
                it.requireComplete()
                if (it.moveToFirst()) it.getString(0) else null
            } ?: throw LibraryProblem("Folder unavailable. Reconnect storage or reselect the folder.")
        val cache = mutableMapOf<Stamp, Discovery.Finding>()

        fun children(parent: String): List<DocumentEntry> {
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            return resolver.query(uri, columns + arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED),
                null, null, null, signal)?.use { entries(it, signal) }
                ?: throw LibraryProblem("Couldn’t list a subfolder. Reconnect storage and retry.")
        }

        fun readBlock(file: DocumentEntry, offset: Long, length: Int): ByteArray {
            signal.throwIfCanceled()
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
            val handle = resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw IOException()
            return handle.use {
                it.createInputStream().use { input ->
                    if (offset > 0) input.channel.position(it.startOffset + offset)
                    val data = ByteArray(length)
                    var total = 0
                    while (total < length) {
                        signal.throwIfCanceled()
                        val n = input.read(data, total, length - total)
                        if (n <= 0) break
                        total += n
                    }
                    if (total == length) data else data.copyOf(total)
                }
            }
        }

        val report = TreeDiscovery(::children, ::readBlock, signal::throwIfCanceled, progress) { file, hint ->
            val stamp = Stamp(file, hint)
            val trusted = tree.authority == "com.android.externalstorage.documents" &&
                (file.size ?: 0) > 0 && (file.modified ?: 0) > 0
            val cached = if (automatic && trusted && lastRoot == tree) previous[stamp] else null
            val finding = cached ?: Discovery.inspect(file.name, hint, file.size) { at, bytes ->
                readBlock(file, at, bytes)
            }
            if (trusted && finding.platform != null) cache[stamp] = finding
            finding
        }.scan(id, name)
        lastRoot = tree
        previous = cache
        return report.listing(tree, name, System.currentTimeMillis())
    }

    companion object {
        val columns get() = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS,
        )

        fun entries(cursor: Cursor, signal: CancellationSignal): List<DocumentEntry> {
            cursor.requireComplete()
            val id = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val title = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val type = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val flags = cursor.getColumnIndexOrThrow(Document.COLUMN_FLAGS)
            val size = cursor.getColumnIndex(Document.COLUMN_SIZE)
            val modified = cursor.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            val blocked = Document.FLAG_VIRTUAL_DOCUMENT or Document.FLAG_PARTIAL
            val entries = ArrayList<DocumentEntry>()
            while (cursor.moveToNext()) {
                signal.throwIfCanceled()
                if (entries.size >= 100_000) throw LibraryProblem("Folder too large. Select a smaller root.")
                entries += DocumentEntry(requireNotNull(cursor.getString(id)), requireNotNull(cursor.getString(title)),
                    requireNotNull(cursor.getString(type)) == Document.MIME_TYPE_DIR, cursor.getInt(flags) and blocked != 0,
                    if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size).takeIf { it >= 0 } else null,
                    if (modified >= 0 && !cursor.isNull(modified)) cursor.getLong(modified) else null)
            }
            cursor.requireComplete()
            signal.throwIfCanceled()
            return entries
        }

        private fun Cursor.requireComplete() {
            if (extras.getBoolean(DocumentsContract.EXTRA_LOADING) || extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                throw LibraryProblem("The provider returned an incomplete list. Try again when storage is available.")
            }
        }
    }
}

internal fun ScanReport.listing(tree: Uri, name: String, completed: Long = 0): FolderListing {
    val games = matches.map { (file, platform) ->
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
        LocalGame(file.name, uri, childUri = uri, platform = platform)
    }
    return FolderListing(GameFolder(tree, name, games.size, skipped,
        scannedAt = completed, reviewCount = reviewCount, review = review), games, games.mapIndexed { index, game -> game.uri to matches[index] }.toMap())
}

internal data class FolderListing(val folder: GameFolder, val children: List<LocalGame>,
    val detected: Map<Uri, Detected> = emptyMap())

internal fun grantFor(uri: Uri): Uri =
    if (DocumentsContract.isTreeUri(uri) && !com.cocoaprime.moment.download.InstalledGameProvider.owns(uri)) {
        DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority), DocumentsContract.getTreeDocumentId(uri))
    } else uri
