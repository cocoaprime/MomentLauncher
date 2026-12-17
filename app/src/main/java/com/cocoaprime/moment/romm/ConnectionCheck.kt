package com.cocoaprime.moment.romm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class CheckResult(
    val version: String? = null,
    val authenticated: Boolean = false,
    val catalogue: Boolean = false,
    val problem: Problem? = null,
)

internal interface ConnectionCheck {
    suspend fun check(login: ServerLogin, previousUser: Long? = null): Pair<CheckResult, ServerAccount?>
}

internal class CheckServer(private val api: ReadApi = RommHttp()) : ConnectionCheck {
    override suspend fun check(login: ServerLogin, previousUser: Long?): Pair<CheckResult, ServerAccount?> {
        var status = CheckResult()
        return try {
            withTimeoutOrNull(35_000L) {
                val heartbeat = JSONObject(api.json(login, "heartbeat"))
                val version = heartbeat.getJSONObject("SYSTEM").getString("VERSION")
                if (!VERSION.matches(version)) throw ConnectionIssue(Problem.RESPONSE)
                status = CheckResult(version)
                val id = verifyUser(JSONObject(api.json(login, "users/me")), previousUser)
                status = status.copy(authenticated = true)
                val platforms = JSONArray(api.json(login, "platforms"))
                if (platforms.length() > 0) platforms.getJSONObject(0).positiveId("id")
                val first = JSONObject(api.json(login, gamesRoute(1, 0)))
                val count = first.integer("total")
                val entries = first.getJSONArray("items")
                if (count < 0 || entries.length() != minOf(1L, count).toInt() ||
                    first.integer("offset") != 0L || first.integer("limit") != 1L) {
                    throw ConnectionIssue(Problem.RESPONSE)
                }
                if (count > 0) entries.getJSONObject(0).positiveId("id")
                status.copy(catalogue = true) to ServerAccount(login, id)
            } ?: (status.copy(problem = Problem.TIMEOUT) to null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            status.copy(problem = error.asProblem()) to null
        }
    }

    companion object {
        private val VERSION = Regex("v?[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}([.-][a-zA-Z0-9.-]{1,16})?")
    }
}

internal fun verifyUser(me: JSONObject, previousUser: Long?): Long {
    val id = me.positiveId("id")
    when (me.opt("enabled")) {
        false -> throw ConnectionIssue(Problem.INACTIVE)
        true -> Unit
        else -> throw ConnectionIssue(Problem.RESPONSE)
    }
    if (previousUser != null && previousUser != id) throw ConnectionIssue(Problem.CHANGED)
    return id
}

internal fun gamesRoute(limit: Int, offset: Int) =
    "roms?limit=$limit&offset=$offset&with_total=true&with_files=false&with_provider_metadata=false"

internal fun JSONObject.integer(name: String): Long = when (val number = opt(name)) {
    is Int -> number.toLong()
    is Long -> number
    else -> throw ConnectionIssue(Problem.RESPONSE)
}

internal fun JSONObject.positiveId(name: String) =
    integer(name).takeIf { it > 0 } ?: throw ConnectionIssue(Problem.RESPONSE)
