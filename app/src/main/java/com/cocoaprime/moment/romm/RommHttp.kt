package com.cocoaprime.moment.romm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import java.io.EOFException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.SSLException

/** Only fixed text reaches UI, including on errors. Platform exceptions can contain the URL. */
enum class Problem(val guidance: String) {
    ADDRESS("Enter an HTTPS server address or a private IPv4 HTTP address. Leave out credentials and query strings."),
    PUBLIC_HTTP("Use HTTPS. Unencrypted HTTP is only available for a private IPv4 address."),
    HTTP_CONSENT("Read the HTTP warning and enable it for this private address before connecting."),
    TOKEN("Enter a RoMM API token without a prefix or spaces."),
    NETWORK("Cannot reach the server. Check the address and network, then retry."),
    PERMISSION("Local network access is unavailable. Allow Nearby devices for Moment and retry."),
    TIMEOUT("The server took too long. Check the network and retry."),
    TLS("Could not verify HTTPS. Check the certificate, address and device time."),
    REDIRECT("The server redirected the request. Enter its final address directly."),
    UNAUTHORIZED("Token rejected (401). Check the token or create a new one."),
    FORBIDDEN("Access denied (403). Check account access and token permissions."),
    INACTIVE("The account is disabled. Check with the server administrator."),
    CHANGED("The saved account changed. Sign out and connect again."),
    NOT_FOUND("Endpoint not found (404). Check the base address and server version."),
    BUSY("The server is busy. Please try again later."),
    SERVER("The server could not complete this request. Try again later."),
    RESPONSE("Unexpected response. Check that this is a compatible RoMM server."),
    SIZE("The response exceeded the size limit. Try a smaller request."),
    INTERRUPTED("Refresh was interrupted. Try again."),
    CHANGED_LIST("The catalogue changed or a page was incomplete. Refresh again."),
    CACHE("Could not update the offline catalogue. Check device storage and retry."),
    STORE("Could not open secure storage. Check device storage or sign out and reconnect."),
    FOLDER_LAYOUT("Choose one supported file or a PlayStation folder with one CUE, a MODE2/2352 BIN and optional audio BINs. Each file needs a SHA-1 checksum."),
    WUA_CHECK("Couldn’t verify the Wii U archive. Check the file and server support for byte ranges, then refresh."),
    FOLDER_INTERRUPTED("Folder transfer interrupted. Check the destination and rescan before starting again."),
    FOLDER_SPACE("Not enough space in this folder. Leave at least 256 MiB free after downloading."),
    FOLDER_WRITE("Couldn’t save or verify the folder. Check free space, write access and the storage device."),
    FOLDER_EXISTS("That file or folder already exists. Choose a different destination or scan your existing copy."),
    DOWNLOAD_CHANGED("The file on RoMM changed. Refresh and check its edition before downloading."),
    DOWNLOAD_CONTENT("Expected one supported file for this system. Check the file on RoMM and retry."),
    DOWNLOAD_INTEGRITY("The file was incomplete or failed verification. Start the download again."),
    DOWNLOAD_SPACE("Not enough internal space. Free some space and retry."),
    DOWNLOAD_WRITE("Couldn't save the game. Check internal storage and try again."),
    DOWNLOAD_EMULATOR("Install or enable the selected emulator so it can read this game. Then retry."),
    DOWNLOAD_EXISTS("This game is already linked or has a download. Check its local details."),
    DOWNLOAD_INTERRUPTED("Download interrupted. Retry to start again from the beginning."),
    DOWNLOAD_CANCELLED("Download cancelled. No game was installed."),
    DOWNLOAD_OFFLINE("Stopped for offline use. Refresh RoMM and retry from the beginning."),
    DOWNLOAD_QUEUE_FULL("Up to 14 games can be in Downloads. Finish a download or dismiss a failed attempt."),
    DOWNLOAD_SERVICE("Background download unavailable. Open Moment and retry."),
    DOWNLOAD_TIMEOUT("Download timed out. Check the connection and retry from the beginning."),
}

class ConnectionIssue(val problem: Problem) : IOException(problem.name)

internal fun Exception.asProblem(): Problem = when (this) {
    is ConnectionIssue -> problem
    is SSLException -> Problem.TLS
    is SocketTimeoutException -> Problem.TIMEOUT
    is SecurityException -> Problem.PERMISSION
    is IOException -> Problem.NETWORK
    else -> Problem.RESPONSE
}

internal fun interface ReadApi {
    suspend fun json(login: ServerLogin, route: String): String
    suspend fun wuaDigest(account: ServerAccount, game: RemoteGame): String = throw ConnectionIssue(Problem.WUA_CHECK)
}

/** IO dispatcher only. No global authenticator, permissive TLS, URL credential or redirect hop. */
internal class RommHttp(
    private val open: (URL) -> HttpURLConnection = {
        it.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    },
) : ReadApi {
    override suspend fun json(login: ServerLogin, route: String): String {
        val url = login.address.api(route)
        val bearer = login.takeUnless { route == "heartbeat" }?.token
        return read(url, bearer, "application/json") { response ->
            val type = response.contentType?.substringBefore(';')?.trim()
            if (!"application/json".equals(type, ignoreCase = true)) throw ConnectionIssue(Problem.RESPONSE)
            response.body(4 * 1024 * 1024).decodeToString(throwOnInvalidSequence = true)
        }
    }

    // One bounded metadata request, never a resume. Refuse a full 200 response before opening its body.
    override suspend fun wuaDigest(account: ServerAccount, game: RemoteGame): String {
        val size = requireNotNull(game.size)
        val range = "${size - 144}-${size - 1}"
        return request(game.wuaContent(account), account.login.token, "application/octet-stream", range) { response ->
            if (response.getHeaderField("Content-Range") != "bytes $range/$size" ||
                response.contentLengthLong != 144L || !response.contentEncoding.equals("identity", true) &&
                response.contentEncoding != null) throw ConnectionIssue(Problem.WUA_CHECK)
            val footer = response.body(144)
            if (!com.cocoaprime.moment.catalog.AdditionalFormats.validFooter(footer, size) ||
                (96..127).all { footer[it] == 0.toByte() }) throw ConnectionIssue(Problem.WUA_CHECK)
            footer.copyOfRange(96, 128).joinToString("") { "%02x".format(it) }
        }
    }

    // Content transfers are explicit. No transparent retry, redirects or byte-range stitching.
    suspend fun content(
        account: ServerAccount, file: GameFile, consume: suspend (InputStream) -> Unit,
    ) = stream(account, file.contentUrl(account), file.size, consume)

    suspend fun folderContent(
        account: ServerAccount, manifest: FolderManifest, part: FolderPart, consume: suspend (InputStream) -> Unit,
    ) = stream(account, manifest.url(account, part), part.size, consume)

    private suspend fun stream(
        account: ServerAccount, url: URL, size: Long, consume: suspend (InputStream) -> Unit,
    ) = request(url, account.login.token, "application/octet-stream") { response ->
        val type = response.contentType?.substringBefore(';')?.trim()
        if (!"application/octet-stream".equals(type, ignoreCase = true) ||
            response.contentEncoding?.equals("identity", ignoreCase = true) == false ||
            response.getHeaderField("Content-Range") != null) {
            throw ConnectionIssue(Problem.DOWNLOAD_CONTENT)
        }
        val length = response.contentLengthLong
        if (length != -1L && length != size) throw ConnectionIssue(Problem.DOWNLOAD_INTEGRITY)
        response.inputStream.use { consume(it) }
    }

    /** The only token-bearing image requests are challenges for a validated RoMM path on
     * this exact origin. Never forward credentials on redirect or to external artwork. */
    suspend fun artwork(login: ServerLogin, ref: CoverRef, large: Boolean): ByteArray {
        suspend fun fetch(candidate: CoverRef): ByteArray = try {
            cover(login.address, candidate)
        } catch (e: ConnectionIssue) {
            if (e.problem != Problem.UNAUTHORIZED && e.problem != Problem.FORBIDDEN) throw e
            cover(login.address, candidate, login.token)
        }
        return try {
            fetch(ref.variant(large))
        } catch (e: ConnectionIssue) {
            if (e.problem !in setOf(Problem.NOT_FOUND, Problem.SIZE, Problem.RESPONSE)) throw e
            fetch(ref.variant(!large))
        }
    }

    suspend fun cover(address: ServerAddress, ref: CoverRef, token: String? = null): ByteArray {
        return read(ref.url(address), token, "image/png,image/jpeg,image/webp") { response ->
            val type = response.contentType?.substringBefore(';')?.trim()?.lowercase()
            if (type != "image/png" && type != "image/jpeg" && type != "image/webp") {
                throw ConnectionIssue(Problem.RESPONSE)
            }
            response.body(3 * 1024 * 1024)
        }
    }

    // A peer may close a keep-alive connection before returning even its status line.
    // Only repeat a bounded, side-effect-free GET whose result has not been published.
    private suspend fun <T> read(
        url: URL, token: String?, accept: String,
        receive: suspend (HttpURLConnection) -> T,
    ): T {
        return try {
            request(url, token, accept, receive = receive)
        } catch (error: IOException) {
            if (error is SSLException || error is ConnectionIssue || error is SocketTimeoutException ||
                error !is EOFException && error !is SocketException && error.cause !is EOFException &&
                error.message?.startsWith("unexpected end of stream", ignoreCase = true) != true) throw error
            delay(180)
            request(url, token, accept, receive = receive)
        }
    }

    private suspend fun HttpURLConnection.body(limit: Int): ByteArray {
        val expected = contentLengthLong
        if (expected > limit) throw ConnectionIssue(Problem.SIZE)
        val data = inputStream.use { it.limited(limit) }
        if (expected >= 0 && data.size.toLong() != expected) throw EOFException()
        return data
    }

    private suspend fun <T> request(
        url: URL, token: String?, accept: String, range: String? = null,
        receive: suspend (HttpURLConnection) -> T,
    ): T {
        currentCoroutineContext().ensureActive()
        val connection = open(url)
        try {
            connection.apply {
                connectTimeout = 6_000
                readTimeout = 10_000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", accept)
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Cache-Control", "no-store")
                if (range != null) setRequestProperty("Range", "bytes=$range")
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
            }
            val failure = when (connection.responseCode) {
                -1 -> throw EOFException()
                200 -> if (range == null) null else Problem.WUA_CHECK
                206 -> if (range != null) null else Problem.RESPONSE
                in 300..399 -> Problem.REDIRECT
                401 -> Problem.UNAUTHORIZED
                403 -> Problem.FORBIDDEN
                404 -> Problem.NOT_FOUND
                429, 503 -> Problem.BUSY
                in 500..599 -> Problem.SERVER
                else -> Problem.RESPONSE
            }
            if (failure != null) throw ConnectionIssue(failure)
            currentCoroutineContext().ensureActive()
            return receive(connection)
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun InputStream.limited(limit: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = read(buffer)
            if (count < 0) return bytes.toByteArray()
            if (count > limit - bytes.size()) throw ConnectionIssue(Problem.SIZE)
            bytes.write(buffer, 0, count)
        }
    }
}
