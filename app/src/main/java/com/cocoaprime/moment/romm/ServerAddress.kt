package com.cocoaprime.moment.romm

import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Only this parser may turn user input into an origin. Never log the origin or a secret. */
class ServerAddress private constructor(
    internal val base: String,
    val plainHttp: Boolean,
    val localNetwork: Boolean,
) {
    internal fun api(route: String): URL {
        require(API_ROUTE.matches(route) && ".." !in route && "//" !in route)
        return URL(base + "api/" + route)
    }

    internal fun accountKey(userId: Long): String {
        require(userId > 0)
        return sha256("$base#$userId")
    }

    override fun toString() = "ServerAddress(redacted)"

    companion object {
        const val MAX_ADDRESS = 512
        private val NAME = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
        private val PREFIX = Regex("[A-Za-z0-9_~-][A-Za-z0-9_~.-]*")
        private val API_ROUTE = Regex("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_.~-]+)*(\\?[a-zA-Z0-9_=&.-]+)?")

        fun parse(input: String, allowPrivateHttp: Boolean): ServerAddress {
            val text = input.trim()
            if (text.length !in 1..MAX_ADDRESS) throw ConnectionIssue(Problem.ADDRESS)
            val uri = runCatching { URI(text) }.getOrNull() ?: throw ConnectionIssue(Problem.ADDRESS)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host?.lowercase(Locale.ROOT) ?: throw ConnectionIssue(Problem.ADDRESS)
            val labels = host.split('.')
            if (scheme !in listOf("http", "https") || uri.isOpaque || uri.rawUserInfo != null ||
                uri.rawQuery != null || uri.rawFragment != null || uri.rawAuthority.endsWith(':') ||
                host.length > 253 || labels.any { !NAME.matches(it) } ||
                (uri.port != -1 && uri.port !in 1..65535)) throw ConnectionIssue(Problem.ADDRESS)

            val path = uri.rawPath.trim('/')
            if ("//" in uri.rawPath || path.isNotEmpty() && path.split('/').any { !PREFIX.matches(it) }) {
                throw ConnectionIssue(Problem.ADDRESS)
            }
            val ipv4 = labels.mapNotNull { it.toIntOrNull() }
            val numeric = host.all { it == '.' || it in '0'..'9' }
            if (numeric && (ipv4.size != 4 || ipv4.any { it !in 0..255 } || ipv4.joinToString(".") != host)) {
                throw ConnectionIssue(Problem.ADDRESS)
            }
            val privateIp = numeric && (ipv4[0] == 10 ||
                ipv4[0] == 172 && ipv4[1] in 16..31 || ipv4[0] == 192 && ipv4[1] == 168)
            val http = scheme == "http"
            if (http && !privateIp) throw ConnectionIssue(Problem.PUBLIC_HTTP)
            if (http && !allowPrivateHttp) throw ConnectionIssue(Problem.HTTP_CONSENT)
            val port = uri.port.takeIf { it > 0 && it != (if (http) 80 else 443) }
            val base = "$scheme://$host" + (port?.let { ":$it" } ?: "") +
                (if (path.isEmpty()) "/" else "/$path/")
            return ServerAddress(base, http, privateIp || host.endsWith(".local") || labels.size == 1)
        }
    }
}

internal fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }

/** A token belongs to this exact validated server, including its scheme, port and path. */
class ServerLogin(val address: ServerAddress, token: String) {
    internal val token = token.trim().also {
        if (it.length !in 1..MAX_TOKEN || !TOKEN.matches(it)) throw ConnectionIssue(Problem.TOKEN)
    }
    override fun toString() = "ServerLogin(redacted)"

    companion object {
        const val MAX_TOKEN = 2048
        private val TOKEN = Regex("[A-Za-z0-9_.~+/-]+={0,2}")
    }
}

class ServerAccount(val login: ServerLogin, internal val userId: Long) {
    val key = login.address.accountKey(userId)
    override fun toString() = "ServerAccount(redacted)"
}
