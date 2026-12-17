package com.cocoaprime.moment.catalog

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import androidx.core.database.sqlite.transaction

/** Only a complete, successful listing may mark an individual entry missing. */
internal fun SQLiteDatabase.publish(
    before: Library, listing: FolderListing, signal: CancellationSignal,
): Library {
    val (source, all) = listing
    val previous = before.games.associateBy { documentKey(it.uri) }
    val (conflicts, children) = all.partition { child ->
        previous[documentKey(child.uri)]?.let { it.platform != child.platform } == true
    }
    val folder = source.copy(matched = children.size, reviewCount = source.reviewCount + conflicts.size,
        review = (conflicts.take(24).map { "${it.name.take(120)} · System changed. Check the original document." } +
            source.review).take(24))
    return transaction {
        delete("folder", null, null)
        insertOrThrow("folder", null, ContentValues().apply {
            put("id", 1)
            put("tree", folder.tree.toString())
            put("name", folder.name)
            put("matched", folder.matched)
            put("skipped", folder.skipped)
            put("scanned_at", folder.scannedAt)
            put("review_count", folder.reviewCount)
            put("review", folder.review.joinToString("\n"))
        })
        // Only folder-only rows depend on the tree. Preserve manual grants independently.
        val seen = children.mapTo(hashSetOf()) { documentKey(it.uri) }
        for ((key, game) in previous) {
            if (game.childUri == null || key in seen) continue
            signal.throwIfCanceled()
            if (game.folderOnly && game.missing) continue
            val change = ContentValues().apply {
                if (game.folderOnly) put("missing", 1) else putNull("child_uri")
            }
            check(update("game", change, "id = ?", arrayOf(game.id.toString())) == 1)
        }
        for (child in children) {
            signal.throwIfCanceled()
            val existing = previous[documentKey(child.uri)]
            if (existing?.childUri == child.uri && !existing.missing && existing.name == child.name) continue
            val values = ContentValues().apply {
                put("child_uri", child.uri.toString())
                put("name", child.name)
                put("missing", 0)
            }
            if (existing == null) {
                values.putAll(gameValues(child.name, child.uri, child.platform))
                insertOrThrow("game", null, values)
            } else {
                if (existing.folderOnly) values.put("uri", child.uri.toString())
                check(update("game", values, "id = ?", arrayOf(existing.id.toString())) == 1)
            }
        }
        signal.throwIfCanceled()
        library()
    }
}
