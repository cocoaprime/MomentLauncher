package com.cocoaprime.moment.update

import android.content.Context
import android.content.pm.PackageManager
import com.cocoaprime.moment.BuildConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import java.io.File
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal data class Update(val version: String, val id: Long, val size: Long, val digest: String)

private const val API = "https://api.github.com/repos/cocoaprime/MomentLauncher/releases"
private val versionPattern = Regex("""(\d{1,4})\.(\d{1,4})\.(\d{1,4})(?:-rc\.(\d{1,4}))?""")

private fun rank(version: String): Long {
    val parts = versionPattern.matchEntire(version)?.groupValues ?: return -1
    return ((parts[1].toLong() * 10000 + parts[2].toLong()) * 10000 + parts[3].toLong()) *
        100000 + (parts[4].toLongOrNull() ?: 10000)
}

internal fun latest(releases: JSONArray, current: String): Update? {
    var best: Update? = null
    var highest = rank(current)
    require(highest >= 0)
    for (i in 0 until releases.length()) {
        val release = releases.getJSONObject(i)
        if (release.optBoolean("draft", true)) continue
        val version = release.getString("tag_name").removePrefix("v")
        if (!current.contains("-rc.") && (release.optBoolean("prerelease") || version.contains("-rc."))) continue
        if (rank(version) <= highest) continue
        val assets = release.getJSONArray("assets")
        for (j in 0 until assets.length()) {
            val asset = assets.getJSONObject(j)
            if (asset.optString("name") != "Moment-$version.apk" || asset.optString("state") != "uploaded") continue
            val digest = asset.getString("digest")
            require(digest.matches(Regex("sha256:[0-9a-f]{64}")))
            val candidate = Update(version, asset.getLong("id"), asset.getLong("size"), digest.substringAfter(':'))
            require(candidate.id > 0 && candidate.size in 1..128L * 1024 * 1024)
            best = candidate
            highest = rank(version)
            break
        }
    }
    return best
}

internal fun assetRedirect(location: String): URL = URL(location).also {
    require(it.protocol == "https" && it.host == "release-assets.githubusercontent.com" &&
        it.port in listOf(-1, 443) && it.userInfo == null && it.ref == null)
}

internal class GitHubLimited : java.io.IOException()

internal class GitHubUpdates {
    private suspend fun <T> request(
        url: URL, accept: String, body: suspend (HttpsURLConnection) -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", "Moment-Android")
            if (connection.responseCode in listOf(403, 429)) throw GitHubLimited()
            return body(connection)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun check(): Update? =
        request(URL("$API?per_page=20"), "application/vnd.github+json") { response ->
            check(response.responseCode == 200)
            val bytes = java.io.ByteArrayOutputStream()
            response.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(bytes.size() + count <= 2 * 1024 * 1024)
                    bytes.write(buffer, 0, count)
                }
            }
            latest(JSONArray(bytes.toString("UTF-8")), BuildConfig.VERSION_NAME)
        }

    suspend fun download(context: Context, update: Update): File {
        val directory = File(context.cacheDir, "updates")
        check(directory.mkdirs() || directory.isDirectory)
        val apk = File(directory, "Moment.apk")
        try {
            val type = "application/octet-stream"
            request(URL("$API/assets/${update.id}"), type) { response ->
                if (response.responseCode == 302) {
                    val url = assetRedirect(requireNotNull(response.getHeaderField("Location")))
                    request(url, type) {
                        check(it.responseCode == 200)
                        copy(it.inputStream, apk, update)
                    }
                } else {
                    check(response.responseCode == 200)
                    copy(response.inputStream, apk, update)
                }
            }
            verifyPackage(context, apk, update.version)
            return apk
        } catch (error: Exception) {
            apk.delete()
            throw error
        }
    }

    internal suspend fun copy(source: java.io.InputStream, apk: File, update: Update) {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        source.use { input ->
            apk.outputStream().use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    check(size <= update.size)
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
            }
        }
        check(size == update.size && digest.digest().joinToString("") { "%02x".format(it) } == update.digest)
    }
}

@Suppress("DEPRECATION")
internal fun verifyPackage(context: Context, apk: File, version: String) {
    val pm = context.packageManager
    val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val next = checkNotNull(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES))
    check(next.packageName == installed.packageName && next.versionName == version &&
        next.longVersionCode > installed.longVersionCode)
    val signer = checkNotNull(installed.signingInfo).apkContentsSigners.single()
    check(checkNotNull(next.signingInfo).apkContentsSigners.single() == signer)
}
