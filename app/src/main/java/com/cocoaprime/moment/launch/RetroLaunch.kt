package com.cocoaprime.moment.launch

import com.cocoaprime.moment.download.InstalledGameProvider
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.cocoaprime.moment.catalog.LocalGame
import com.cocoaprime.moment.catalog.PlayStationDisc

/** RetroArch 1.22.2 VfsImplementationSaf rebuilds a child ID from a tree ID and
 * a relative document name. Only use a provider where that operation is reversible. */
internal object RetroLaunch {
    fun serialize(uri: Uri): String? {
        if (uri.scheme != "content" ||
            (uri.authority != "com.android.externalstorage.documents" && !InstalledGameProvider.owns(uri)) ||
            !DocumentsContract.isTreeUri(uri) || uri.pathSegments.size != 4 ||
            uri.pathSegments[2] != "document") return null
        val root = DocumentsContract.getTreeDocumentId(uri)
        val id = DocumentsContract.getDocumentId(uri)
        if (!id.startsWith("$root/")) return null
        val child = id.substring(root.length + 1)
        if (child.split('/').any { it.isBlank() || it == "." || it == ".." || it.any(Char::isISOControl) } ||
            child.any { it == '\\' || it == '#' }) return null
        val tree = DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority), root)
        if (DocumentsContract.buildDocumentUriUsingTree(tree, "$root/$child") != uri) return null
        val encoded = tree.toString().replace("%", "%25").replace("/", "%2F")
        return "saf://$encoded/$child".takeIf { it.toByteArray().size < 1024 }
    }

    fun request(game: LocalGame, route: Route, dataDir: String, companions: List<Uri> = emptyList()): Intent {
        require(route.adapter == EmulatorProfile.RETROARCH && game.platform in route.systems)
        require(game.platform.supports(game.name))
        val core = requireNotNull(route.coreFilename)
        require(dataDir.startsWith('/') && dataDir.endsWith("/" + EmulatorProfile.RETROARCH.packageName))
        val path = requireNotNull(serialize(game.uri))
        require((route == Route.SWAN) == companions.isNotEmpty() && companions.size <= PlayStationDisc.MAX_COMPANIONS &&
            companions.distinct().size == companions.size && game.uri !in companions)
        val grant = ClipData.newRawUri(game.name, game.uri)
        for (child in companions) {
            val companion = requireNotNull(serialize(child))
            require(companion.substringBeforeLast('/') == path.substringBeforeLast('/'))
            require(companion.endsWith(".bin", true) || companion.endsWith(".cue", true))
            grant.addItem(ClipData.Item(child))
        }
        return Intent(Intent.ACTION_MAIN).apply {
            component = EmulatorProfile.RETROARCH.component
            putExtra("LIBRETRO", "$dataDir/cores/$core")
            putExtra("ROM", path)
            clipData = grant
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
