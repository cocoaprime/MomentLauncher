package com.cocoaprime.moment.download

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import com.cocoaprime.moment.catalog.GamePlatform
import com.cocoaprime.moment.catalog.StorageTree
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.cocoaprime.moment.catalog.AndroidDocuments
import com.cocoaprime.moment.catalog.FileFingerprint
import com.cocoaprime.moment.catalog.LibraryProblem
import com.cocoaprime.moment.romm.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** WUA v1 hashes the complete archive with just the embedded digest field zeroed.
 * Compare against the previously reviewed footer on receive and independent provider readback. */
internal fun FolderPart.verifyBytes(input: InputStream, output: OutputStream?, progress: (Long) -> Unit): Boolean {
    if (digest.length == 40) return FileFingerprint(size, digest).readAndCheck(input, output, progress)
    if (size < 144 || !name.endsWith(".wua", true)) return false
    val sha = java.security.MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var position = 0L
    while (position < size - 48) {
        progress(position)
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), size - 48 - position).toInt())
        if (count <= 0) return false
        sha.update(buffer, 0, count)
        output?.write(buffer, 0, count)
        position += count
    }
    val tail = ByteArray(48)
    try {
        java.io.DataInputStream(input).readFully(tail)
    } catch (_: java.io.EOFException) {
        return false
    }
    if (input.read() != -1) return false
    sha.update(ByteArray(32))
    sha.update(tail, 32, 16)
    val actual = sha.digest()
    if (!actual.contentEquals(tail.copyOf(32)) || actual.joinToString("") { "%02x".format(it) } != digest)
        return false
    output?.write(tail)
    progress(size)
    return true
}

internal interface FolderTarget {
    fun begin(name: String)
    fun create(name: String, remaining: Long): OutputStream
    fun open(name: String): InputStream
    fun validate(plan: FolderManifest)
    fun publish(name: String)
    fun discard()
}

/** A folder copy belongs to the user. No Ready state, database row, persistent write grant
 * or removal capability is created here. A later ordinary library scan owns discovery. */
internal suspend fun saveFolder(
    plan: FolderManifest, target: FolderTarget,
    fetch: suspend (FolderPart, suspend (InputStream) -> Unit) -> Unit,
    claim: () -> Unit = {},
    progress: (Int) -> Unit,
) {
    val job = currentCoroutineContext()
    var received = 0L
    var last = -1
    fun report(bytes: Long) {
        job.ensureActive()
        val percent = ((received + bytes) * 50 / plan.size).toInt()
        if (percent != last) {
            last = percent
            progress(percent)
        }
    }
    var published = false
    try {
        report(0)
        target.begin(plan.folder)
        for (part in plan.parts) {
            job.ensureActive()
            target.create(part.name, plan.size - received).use { output ->
                fetch(part) { input ->
                    if (!part.verifyBytes(input, output, ::report)) throw ConnectionIssue(Problem.DOWNLOAD_INTEGRITY)
                }
            }
            received += part.size
        }
        for (part in plan.parts) {
            job.ensureActive()
            target.open(part.name).buffered().use { stream ->
                if (plan.system == GamePlatform.GAMECUBE) {
                    stream.mark(512)
                    checkNotNull(plan.single).checkContainer(stream)
                    stream.reset()
                }
                if (!part.verifyBytes(stream, null, ::report))
                    throw ConnectionIssue(Problem.DOWNLOAD_INTEGRITY)
            }
            received += part.size
        }
        target.validate(plan)
        job.ensureActive()
        claim()
        target.publish(plan.folder)
        published = true
        target.validate(plan)
    } finally {
        if (!published) runCatching { target.discard() }
    }
}

/** Single files in the ROM root are staged alongside their final name. Disc sets
 * and explicit standalone exports keep their own directory until all tracks verify. */
internal class AndroidFolderTarget(
    context: Context, private val tree: Uri, private val reserved: Long = 0,
    private val layout: FolderManifest? = null,
) : FolderTarget {
    private val resolver = context.contentResolver
    private val docs = AndroidDocuments(context)
    private val storage = StorageTree(resolver, tree)
    private val parent = layout?.let { storage.directory(storage.root, it.system.short) } ?: storage.root
    private val flat = layout?.parts?.size == 1
    private var staging: Uri? = null
    private val children = mutableMapOf<String, Uri>()
    fun entryUri(plan: FolderManifest): Uri = children.getValue(plan.entry)
    private val temp = "Moment-${UUID.randomUUID()}.partial"
    private fun fail(): Nothing = throw ConnectionIssue(Problem.FOLDER_WRITE)

    private fun checkFree(name: String) {
        if (storage.children(parent).any { it.name.equals(name, true) })
            throw ConnectionIssue(Problem.FOLDER_EXISTS)
    }

    override fun begin(name: String) {
        checkFree(layout?.outputName ?: name)
        if (!flat) staging = storage.create(parent, Document.MIME_TYPE_DIR, temp)
    }

    override fun create(name: String, remaining: Long): OutputStream {
        val file = if (flat) storage.create(parent, "application/octet-stream", temp)
            else storage.create(staging ?: fail(), "application/octet-stream", name)
        children[name] = file
        val handle = resolver.openFileDescriptor(file, "w") ?: fail()
        try {
            val stat = Os.fstatvfs(handle.fileDescriptor)
            if (stat.f_frsize <= 0 || stat.f_bavail <= (remaining + reserved + DownloadFiles.RESERVED - 1) / stat.f_frsize)
                throw ConnectionIssue(Problem.FOLDER_SPACE)
            return ParcelFileDescriptor.AutoCloseOutputStream(handle)
        } catch (failure: Exception) {
            handle.close()
            throw failure
        }
    }

    override fun open(name: String) = resolver.openInputStream(children.getValue(name)) ?: fail()

    override fun validate(plan: FolderManifest) {
        try {
            val entry = children.getValue(plan.entry)
            if (children.values.any { !docs.canOpen(it) }) fail()
            val companions = docs.validate(entry, plan.entry, plan.system)
            if ((companions + entry).toSet() != children.values.toSet())
                throw ConnectionIssue(Problem.FOLDER_LAYOUT)
        } catch (_: LibraryProblem) {
            throw ConnectionIssue(if (plan.system == GamePlatform.PSX) Problem.FOLDER_LAYOUT else Problem.DOWNLOAD_CONTENT)
        }
    }

    override fun publish(name: String) {
        val finalName = layout?.outputName ?: name
        checkFree(finalName)
        val source = if (flat) children.getValue(finalName) else staging ?: fail()
        val renamed = DocumentsContract.renameDocument(resolver, source, finalName) ?: fail()
        staging = null
        // No cleanup can delete a published file, even on a failed post-rename check.
        val expected = children.keys.toList()
        children.clear()
        if (storage.displayName(renamed) != finalName) fail()
        if (flat) children[finalName] = renamed else {
            val entries = storage.children(renamed)
            if (entries.size != expected.size) fail()
            for (key in expected) {
                val entry = entries.singleOrNull { it.name == key && !it.incomplete && !it.directory } ?: fail()
                children[key] = storage.document(entry.id)
            }
        }
    }

    override fun discard() {
        for (uri in children.values) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        val dir = staging ?: return
        // Never recursively remove a directory if another process has put files inside it.
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir))
        resolver.query(query, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use {
            if (!it.moveToFirst() && !it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                !it.extras.containsKey(DocumentsContract.EXTRA_ERROR)) DocumentsContract.deleteDocument(resolver, dir)
        }
    }
}
