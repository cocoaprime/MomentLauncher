package com.cocoaprime.moment.download

import com.cocoaprime.moment.catalog.FileFingerprint
import com.cocoaprime.moment.romm.*
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Keep storage failures distinct from failures while reading the network. */
internal inline fun <T> writing(block: () -> T): T = try {
    block()
} catch (issue: ConnectionIssue) {
    throw issue
} catch (_: IOException) {
    throw ConnectionIssue(Problem.DOWNLOAD_WRITE)
} catch (_: SecurityException) {
    throw ConnectionIssue(Problem.DOWNLOAD_WRITE)
}

internal fun GameFile.receive(input: InputStream, output: OutputStream, progress: (Long) -> Unit) {
    val target = object : OutputStream() {
        override fun write(b: Int) = writing { output.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) = writing { output.write(b, off, len) }
    }
    if (!FileFingerprint(size, sha1).readAndCheck(input, target, progress)) {
        throw ConnectionIssue(Problem.DOWNLOAD_INTEGRITY)
    }
}

/**
 * Sanity-check the two big-endian RVZ headers as well as the server's full-file fingerprint.
 * See Dolphin's docs/WiaAndRvz.md and DiscIO/WIABlob.h. No disc data is decompressed here.
 */
internal fun GameFile.checkContainer(input: InputStream) {
    fun invalid(): Nothing = throw ConnectionIssue(Problem.DOWNLOAD_CONTENT)
    val stream = DataInputStream(input)
    val first = ByteArray(0x48)
    val sha = MessageDigest.getInstance("SHA-1")
    try {
        stream.readFully(first)
        val fields = ByteBuffer.wrap(first)
        val secondSize = fields.getInt(12)
        if (fields.getInt(0) != 0x52565a01 || secondSize !in 0xd5..0xdc ||
            fields.getLong(0x2c) != size || fields.getLong(0x24) <= 0 || size <= first.size + secondSize) invalid()
        sha.update(first, 0, 0x34)
        if (!sha.digest().contentEquals(first.copyOfRange(0x34, 0x48))) invalid()
        val second = ByteArray(secondSize)
        stream.readFully(second)
        if (ByteBuffer.wrap(second).getInt(0) != 1 ||
            !sha.digest(second).contentEquals(first.copyOfRange(0x10, 0x24))) invalid()
    } catch (_: EOFException) {
        invalid()
    }
}
