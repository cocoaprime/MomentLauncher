package com.cocoaprime.moment.catalog

import java.io.IOException
import java.util.Locale

internal data class DocumentEntry(
    val id: String, val name: String, val directory: Boolean = false, val incomplete: Boolean = false,
    val size: Long? = null, val modified: Long? = null,
)
internal data class Detected(val file: DocumentEntry, val platform: GamePlatform, val path: String)
internal data class ScanReport(
    val matches: List<Detected>, val skipped: Int, val reviewCount: Int, val review: List<String>,
)

/** Names are used only to resolve relative references within an enumerated tree.
 * Every provider access goes through its original document ID. */
internal class TreeDiscovery(
    private val list: (String) -> List<DocumentEntry>,
    private val read: (DocumentEntry, Long, Int) -> ByteArray,
    private val checkActive: () -> Unit,
    private val progress: (Int) -> Unit = {},
    private val identify: ((DocumentEntry, GamePlatform?) -> Discovery.Finding)? = null,
) {
    private data class Directory(val id: String, val path: String, val hint: GamePlatform?, val depth: Int)
    private data class Candidate(val path: String, val file: DocumentEntry, val hint: GamePlatform?) {
        val extension = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    }

    fun scan(root: String, name: String): ScanReport {
        val pending = ArrayDeque<Directory>()
        pending.add(Directory(root, "", GamePlatform.hint(name), 0))
        val visited = hashSetOf(root)
        val files = mutableListOf<Candidate>()
        val matches = mutableListOf<Detected>()
        var skipped = 0
        var reviewCount = 0
        var total = 0
        val review = mutableListOf<String>()
        fun report(path: String, issue: String) {
            reviewCount++
            if (review.size < 24) review += "${path.takeLast(120)}  ·  $issue"
        }

        while (pending.isNotEmpty()) {
            checkActive()
            val parent = pending.removeFirst()
            for (file in list(parent.id)) {
                checkActive()
                if (++total > 100_000) throw LibraryProblem("Scan limit reached. Choose a smaller root.")
                if (total % 64 == 0) progress(total)
                if (!visited.add(file.id) || Discovery.ignore(file.name, file.directory)) {
                    skipped++
                    continue
                }
                if (file.name.isBlank() || file.name.any { it == '/' || it == '\\' || it.isISOControl() })
                    throw LibraryProblem("Invalid provider name. The previous list is unchanged.")
                val path = parent.path + file.name
                if (path.length > 2048) throw LibraryProblem("Folder path too long to inspect safely.")
                if (file.directory) {
                    if (file.incomplete || parent.depth >= 128)
                        throw LibraryProblem("Incomplete or excessively deep folder. Previous games retained.")
                    pending.add(Directory(file.id, "$path/", GamePlatform.hint(file.name) ?: parent.hint, parent.depth + 1))
                } else if (file.incomplete) {
                    skipped++
                } else {
                    val item = Candidate(path, file, parent.hint)
                    if (item.extension in Discovery.candidates || item.extension == "bin") files += item
                    else skipped++
                }
            }
        }
        val groups = files.groupBy { it.path.lowercase(Locale.ROOT) }
        val members = hashSetOf<String>()
        val sets = hashMapOf<String, String>()
        // Resolve CUE before M3U. Nested playlists are deliberately excluded, including cycles.
        for (kind in listOf("cue", "m3u")) for (item in files) {
            if (item.extension != kind) continue
            checkActive()
            val refs = try {
                val raw = read(item.file, 0, 65537)
                if (raw.size > 65536) emptyList() else {
                    val lines = raw.toString(Charsets.UTF_8).removePrefix("\uFEFF").lineSequence()
                        .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith('#') }.toList()
                    if (kind == "cue") lines.filter { it.startsWith("FILE", true) }.map {
                        val ref = cueFile.matchEntire(it)
                        ref?.groupValues?.get(1)?.ifBlank { ref.groupValues[2] }.orEmpty()
                    } else lines
                }
            } catch (_: IOException) { emptyList() }
            val valid = refs.size in 1..128 && refs.all { ref ->
                val parts = ref.replace('\\', '/').split('/')
                if (':' in ref || parts.any { it.isBlank() || it == "." || it == ".." }) return@all false
                val relative = item.path.dropLast(item.file.name.length) + parts.joinToString("/")
                val target = groups[relative.lowercase(Locale.ROOT)]?.singleOrNull() ?: return@all false
                if (kind == "cue") {
                    if (target.extension != "bin" || target.file.size == 0L) return@all false
                } else if (target.extension !in setOf("cue", "chd") ||
                    target.extension == "cue" && sets[target.file.id] != complete) return@all false
                true
            }
            if (valid) {
                for (ref in refs) {
                    val path = item.path.dropLast(item.file.name.length) + ref.replace('\\', '/')
                    members += groups.getValue(path.lowercase(Locale.ROOT)).single().file.id
                }
            }
            sets[item.file.id] = if (valid) complete else "Missing, ambiguous or unsafe disc reference."
        }
        var processed = 0
        for (item in files) {
            checkActive()
            val file = item.file
            if (++processed % 32 == 0) progress(total + processed)
            if (file.id in members || item.extension == "bin") { skipped++; continue }
            val set = sets[file.id]
            if (set != null) {
                val verified = if (set == complete && (item.hint == null || item.hint == GamePlatform.PSX)) {
                    val parent = item.path.dropLast(file.name.length)
                    try {
                        PlayStationDisc.companions(file.name) { name, offset, size ->
                            checkActive()
                            val target = groups[(parent + name).lowercase(Locale.ROOT)]?.singleOrNull()
                            if (target == null || target.file.name != name) null
                            else read(target.file, offset, size)
                        }
                    } catch (_: IOException) { null }
                } else null
                if (verified == null) report(item.path, set)
                else matches += Detected(file, GamePlatform.PSX, item.path)
                continue
            }
            val result = try {
                identify?.invoke(file, item.hint) ?: Discovery.inspect(file.name, item.hint, file.size) { at, bytes ->
                    read(file, at, bytes)
                }
            } catch (_: IOException) {
                Discovery.Finding(issue = "Cannot read header. Check access and rescan.")
            }
            if (result.platform != null) matches += Detected(file, result.platform, item.path)
            else report(item.path, requireNotNull(result.issue))
        }
        checkActive()
        return ScanReport(matches.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.file.name }),
            skipped, reviewCount, review)
    }

    companion object {
        private const val complete = "Disc set found. Companion access and platform need verification."
        private val cueFile = Regex("""(?i)FILE\s+(?:"([^"]+)"|(\S+))\s+BINARY""")
    }
}
