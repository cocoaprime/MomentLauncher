package com.cocoaprime.moment.launch

/**
 * One opportunity to return input to an existing game on the other display.
 * During a Home swipe Android can briefly give the passive companion focus.
 * Observing the live task or becoming top-resumed cannot request a return.
 */
internal class ControllerReturn {
    private var requestedTask: Int? = null
    val pending: Boolean get() = requestedTask != null

    fun reconcile(companionTask: Int?, request: Boolean = false) {
        if (companionTask != requestedTask) cancel()
        if (request && companionTask != null && companionTask >= 0) requestedTask = companionTask
    }

    fun cancel() {
        requestedTask = null
    }

    fun takeIfReady(top: Boolean, focused: Boolean, resumed: Boolean): Int? {
        if (!top || !focused || !resumed) return null
        return requestedTask.also { cancel() }
    }
}
