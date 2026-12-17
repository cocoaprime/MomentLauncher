package com.cocoaprime.moment.romm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Session state is shared by the two windows. No draft, token or result in saved-state bundles. */
internal class RommConnection(
    private val scope: CoroutineScope,
    private val accounts: Accounts,
    private val checker: ConnectionCheck = CheckServer(),
    private val changedProfile: (ServerAccount?) -> Unit = {},
    private val beforeProfileChange: suspend (String, Boolean) -> Unit = { _, _ -> },
) {
    enum class Stage { LOADING, IDLE, PERMISSION, CHECKING, SAVING }
    var stage by mutableStateOf(Stage.LOADING)
        private set
    var account by mutableStateOf<ServerAccount?>(null)
        private set
    var result by mutableStateOf(CheckResult())
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var editing by mutableStateOf(false)
        private set
    var address by mutableStateOf("")
        private set
    var allowHttp by mutableStateOf(false)
        private set
    private var token by mutableStateOf("")
    val hasToken get() = token.isNotEmpty()
    val idle get() = stage == Stage.IDLE
    val canCancel get() = stage == Stage.CHECKING || stage == Stage.PERMISSION
    private var running: Job? = null
    private var awaiting: ServerLogin? = null

    init {
        scope.launch {
            try {
                account = withContext(Dispatchers.IO) { accounts.load() }
                editing = account == null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result = CheckResult(problem = Problem.STORE)
            } finally {
                stage = Stage.IDLE
            }
        }
    }

    fun beginEdit() {
        if (!idle) return
        clearDraft()
        address = account?.login?.address?.base.orEmpty()
        editing = true
        resetResult()
    }

    fun changeAddress(value: String) {
        if (!editing || !idle) return
        if (address != value.trim()) {
            address = value.trim()
            // A token typed for one host must never migrate to a newly edited host.
            token = ""
            allowHttp = false
            resetResult()
        }
    }

    val chooseProtocol get() = address.isNotEmpty() && "://" !in address &&
        runCatching { ServerAddress.parse("https://$address", false) }.isSuccess
    val privateAddress get() = chooseProtocol &&
        runCatching { ServerAddress.parse("http://$address", true) }.isSuccess

    fun selectProtocol(secure: Boolean) {
        if (chooseProtocol && (secure || privateAddress)) changeAddress((if (secure) "https://" else "http://") + address)
    }

    fun changeToken(value: String) {
        if (!editing || !idle) return
        token = value.trim()
        resetResult()
    }

    fun toggleHttp() {
        if (editing && idle) {
            allowHttp = !allowHttp
            resetResult()
        }
    }

    fun check(needsPermission: Boolean, request: () -> Unit) {
        if (!idle) return
        resetResult()
        val login = try {
            if (editing) ServerLogin(ServerAddress.parse(address, allowHttp), token)
            else account?.login ?: return
        } catch (error: ConnectionIssue) {
            result = CheckResult(problem = error.problem)
            return
        }
        if (login.address.localNetwork && needsPermission) {
            stage = Stage.PERMISSION
            awaiting = login
            request()
        } else {
            probe(login)
        }
    }

    fun permission(granted: Boolean) {
        val login = awaiting ?: return
        awaiting = null
        if (granted) probe(login) else {
            stage = Stage.IDLE
            result = CheckResult(problem = Problem.PERMISSION)
        }
    }

    private fun probe(login: ServerLogin) {
        val replacing = editing
        val previous = if (replacing) null else account?.userId
        stage = Stage.CHECKING
        running = scope.launch {
            try {
                val (report, verified) = withContext(Dispatchers.IO) { checker.check(login, previous) }
                ensureActive()
                result = report
                if (verified != null && report.catalogue && report.problem == null) {
                    if (replacing) {
                        stage = Stage.SAVING
                        account?.let { beforeProfileChange(it.key, it.key != verified.key) }
                        withContext(Dispatchers.IO) { accounts.save(verified) }
                    }
                    if (replacing) changedProfile(verified)
                    account = verified
                    clearDraft()
                    editing = false
                    message = if (replacing) "Connection saved on this device." else "Connection verified."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                result = result.copy(problem = if (stage == Stage.SAVING) Problem.STORE else error.asProblem())
            } finally {
                // A cancelled, slow socket may finish after a different attempt has started.
                if (coroutineContext[Job]?.isCancelled != true) stage = Stage.IDLE
            }
        }
    }

    fun cancel() {
        if (!canCancel) return
        awaiting = null
        running?.cancel()
        stage = Stage.IDLE
        result = CheckResult()
        message = "Check cancelled. Nothing changed."
    }

    fun leave() {
        cancel()
        clearDraft()
        editing = account == null && result.problem != Problem.STORE
        if (result.problem != Problem.STORE) resetResult()
    }

    fun signOut() {
        if (!idle) return
        stage = Stage.SAVING
        clearDraft()
        scope.launch {
            try {
                account?.let { beforeProfileChange(it.key, true) }
                withContext(Dispatchers.IO) { accounts.erase() }
                changedProfile(null)
                account = null
                editing = true
                result = CheckResult()
                message = "Signed out. Local games are unchanged."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result = CheckResult(problem = Problem.STORE)
            } finally {
                stage = Stage.IDLE
            }
        }
    }

    private fun clearDraft() {
        address = ""
        token = ""
        allowHttp = false
    }

    private fun resetResult() {
        result = CheckResult()
        message = null
    }
}
