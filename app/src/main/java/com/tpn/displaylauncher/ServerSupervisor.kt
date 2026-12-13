package com.tpn.displaylauncher

/** A running server that the supervisor can watch and stop. */
interface ManagedServer {
    val isAlive: Boolean
    fun stop()
}

/** A scheduled task that can be cancelled before it runs. */
fun interface Cancellable {
    fun cancel()
}

/** Runs a task once after a delay. The service backs it with a Handler. */
fun interface Scheduler {
    fun schedule(delayMs: Long, task: () -> Unit): Cancellable
}

/**
 * Keeps a server in the state the settings ask for, from one entry point, [reconcile].
 *
 * - Starts are idempotent: a healthy server is left alone, so repeated starts of the service
 *   never rebind the port.
 * - There is one retry path. A failed attempt schedules at most one pending retry with
 *   exponential backoff, and every [reconcile] cancels it before acting, so the service start,
 *   the periodic check and the retry cannot overlap.
 * - [shutdown] cancels the pending retry, and a task that still fires afterwards does nothing.
 *
 * It has no Android types, so it runs in JVM unit tests. See docs/design/launcher-service.md.
 * The service has one supervisor for the web server and one for the ESPHome server (#38).
 *
 * @param prepare runs first on every reconcile. The service puts itself in the foreground here,
 *   and throws if it cannot. A failure counts as a failed attempt and, when attempts run out,
 *   calls [onGiveUp].
 * @param bringUp creates and starts a server. It throws if the port cannot be bound. When
 *   attempts run out here, the supervisor stops quick retries and leaves the next try to the
 *   periodic check.
 * @param label what the log calls the server.
 */
class ServerSupervisor(
    private val enabled: () -> Boolean,
    private val prepare: () -> Unit,
    private val bringUp: () -> ManagedServer,
    private val scheduler: Scheduler,
    private val onGiveUp: () -> Unit,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    private val maxAttempts: Int = 5,
    private val backoffMs: (attempt: Int) -> Long = { attempt -> 5_000L shl (attempt - 1).coerceIn(0, 4) },
    private val label: String = "web server",
) {
    private var server: ManagedServer? = null
    private var pending: Cancellable? = null
    private var attempts = 0
    private var closed = false

    /** True once the supervisor gave up because the service could not go to the foreground. */
    @Volatile
    var gaveUp = false
        private set

    /** Brings the server in line with the settings. Safe to call at any time and any number of times. */
    @Synchronized
    fun reconcile() {
        if (closed) return
        cancelPending()

        try {
            prepare()
        } catch (e: Exception) {
            failed("Could not run in the foreground", e, giveUpWhenExhausted = true)
            return
        }

        if (!enabled()) {
            stopServer()
            attempts = 0
            return
        }
        if (server?.isAlive == true) {
            attempts = 0
            return
        }

        stopServer()
        try {
            server = bringUp()
            attempts = 0
        } catch (e: Exception) {
            failed("Could not start the $label", e, giveUpWhenExhausted = false)
        }
    }

    /** Stops the server and the pending retry for good. */
    @Synchronized
    fun shutdown() {
        closed = true
        cancelPending()
        stopServer()
    }

    private fun failed(message: String, error: Exception, giveUpWhenExhausted: Boolean) {
        attempts = minOf(attempts + 1, maxAttempts)
        if (attempts < maxAttempts) {
            val delay = backoffMs(attempts)
            log("$message (attempt $attempts of $maxAttempts). Retrying in ${delay / 1000} seconds.", error)
            pending = scheduler.schedule(delay) { retry() }
        } else if (giveUpWhenExhausted) {
            log("$message (attempt $attempts of $maxAttempts). Giving up.", error)
            gaveUp = true
            shutdown()
            onGiveUp()
        } else {
            log("$message (attempt $attempts of $maxAttempts). The periodic check will try again.", error)
        }
    }

    @Synchronized
    private fun retry() {
        pending = null
        reconcile()
    }

    private fun cancelPending() {
        pending?.cancel()
        pending = null
    }

    private fun stopServer() {
        val running = server ?: return
        server = null
        try {
            running.stop()
        } catch (e: Exception) {
            log("Error stopping the $label", e)
        }
    }
}
