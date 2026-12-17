package com.cocoaprime.moment.download

import android.database.Cursor
import android.database.MatrixCursor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.net.Uri
import androidx.core.net.toUri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.cocoaprime.moment.BuildConfig

/** Never expose a staging directory, a server-supplied path or write/delete access. */
class InstalledGameProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r" || !owns(uri)) throw SecurityException("Read-only installed game required")
        return super.openFile(canonical(uri), mode)
    }

    // RetroArch asks for MIME and size on a single SAF document. Do not expose
    // any tree listing, sibling name, or grant to the parent.
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val source = canonical(uri)
        if (source == uri) return super.query(uri, projection, selection, selectionArgs, sortOrder)
        val columns = projection ?: arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE)
        val length = super.openFile(source, "r")?.use { it.statSize } ?: throw java.io.FileNotFoundException()
        return MatrixCursor(columns).apply {
            val row = newRow()
            for (column in columns) row.add(when (column) {
                Document.COLUMN_SIZE -> length
                Document.COLUMN_MIME_TYPE -> "application/octet-stream"
                Document.COLUMN_DISPLAY_NAME -> source.lastPathSegment
                Document.COLUMN_DOCUMENT_ID -> DocumentsContract.getDocumentId(uri)
                else -> null
            })
        }
    }

    override fun getType(uri: Uri): String? = super.getType(canonical(uri))

    private fun canonical(uri: Uri): Uri {
        if (!owns(uri)) throw SecurityException("Unknown game document")
        return if (!DocumentsContract.isTreeUri(uri)) uri else
            ("content://$AUTHORITY/rvz/" + DocumentsContract.getDocumentId(uri).substringAfter('/')).toUri()
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Use Moment to remove a download")

    companion object {
        internal const val AUTHORITY = BuildConfig.APPLICATION_ID + ".installed"
        private val ticket = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val extensions = com.cocoaprime.moment.romm.GameFile.formats.values.flatten().toSet()
        internal fun filename(id: String, extension: String = "rvz"): String {
            require(extension in extensions)
            require(ticket.matches(id))
            return "$id.$extension"
        }

        private val retro = com.cocoaprime.moment.romm.GameFile.formats
            .filterKeys { com.cocoaprime.moment.launch.Route.recommended(it).core != null }
            .values.flatten().toSet()

        internal fun document(source: Uri): Uri {
            val name = requireNotNull(source.lastPathSegment)
            if (name.substringAfterLast('.') !in retro) return source
            require(valid(name))
            return DocumentsContract.buildDocumentUriUsingTree(
                DocumentsContract.buildTreeDocumentUri(AUTHORITY, "games"), "games/$name")
        }

        private fun valid(name: String) =
            name.substringAfterLast('.', "") in extensions && ticket.matches(name.substringBeforeLast('.'))

        internal fun owns(uri: Uri): Boolean {
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: return false
            return valid(name) && uri == document("content://$AUTHORITY/rvz/$name".toUri())
        }
    }
}
