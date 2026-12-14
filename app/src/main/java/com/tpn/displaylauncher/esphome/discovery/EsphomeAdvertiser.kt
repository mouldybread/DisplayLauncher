package com.tpn.displaylauncher.esphome.discovery

import com.tpn.displaylauncher.Cancellable
import com.tpn.displaylauncher.Scheduler
import com.tpn.displaylauncher.esphome.DeviceIdentity

/** Publishes one service. The Android implementation is `NsdServiceRegistrar`; tests use a fake. */
interface ServiceRegistrar {
    /** Starts registering [record] and returns at once. The answer comes through [callback], on any thread. */
    fun register(record: ServiceRecord, callback: Callback): Registration

    interface Callback {
        /** The record is published. [serviceName] is the name that was used, which may differ after a clash. */
        fun onRegistered(serviceName: String)

        /** The record could not be published. The registration is over. */
        fun onFailed(code: Int)

        /** The record is gone, whether it was removed cleanly or the removal failed. */
        fun onUnregistered()
    }

    fun interface Registration {
        /** Asks to remove the record. It does not block and does not throw for a record that is already gone. */
        fun unregister()
    }
}

/** The network the device is on, and a way to hear when it changes. */
interface NetworkSource {
    /** `wifi`, `ethernet`, or null when it is neither or not known. */
    fun current(): NetworkKind?

    /** Calls [onChange], on any thread, when the default network or its kind changes. Not called for the state at the time of the call. */
    fun watch(onChange: () -> Unit): Cancellable
}

/**
 * Keeps the `_esphomelib._tcp` record published while the ESPHome server runs (CP7 of #38).
 *
 * - [start] registers the record, once. A second call, or a call after [stop], does nothing.
 * - A change of network publishes the record again: the old record is removed first and the new one
 *   is made from the network the device is on by then. Changes that come within [debounceMs] of each
 *   other make one restart. A restart that is asked for while a registration is still in flight waits
 *   for it to finish.
 * - A failed registration is tried again with an increasing delay, until [stop].
 * - A name clash is handled by the system: it publishes under another instance name and says which.
 *   The instance name is not what Home Assistant uses to name the device (see the design note), so
 *   the new name is kept and logged.
 * - [stop] is safe at any time and any number of times, including before the registration has
 *   finished: the record is removed as soon as it exists, and nothing is published afterwards. It
 *   never blocks and never throws.
 *
 * Everything runs under one lock, so the system's callbacks (any thread), the scheduler and the
 * service's own calls can come in any order. A callback of a registration that is no longer the
 * current one is ignored. The log never holds a record value.
 */
class EsphomeAdvertiser(
    private val identity: DeviceIdentity,
    private val port: Int,
    private val registrar: ServiceRegistrar,
    private val network: NetworkSource,
    private val scheduler: Scheduler,
    private val log: (String) -> Unit = {},
    private val debounceMs: Long = 1_000,
    private val unregisterTimeoutMs: Long = 3_000,
    private val retryDelayMs: (attempt: Int) -> Long = { attempt -> 5_000L shl (attempt - 1).coerceIn(0, 4) }
) {
    enum class State {
        /** Not started. */
        IDLE,

        /** A registration is in flight. */
        REGISTERING,

        /** The record is published. */
        REGISTERED,

        /** The old record is being removed so that a new one can be published. */
        RESTARTING,

        /** A registration failed and the next try is scheduled. */
        RETRY_WAIT,

        /** The record could not be made at all, which no retry fixes. */
        FAILED,

        /** Stopped for good. */
        STOPPED
    }

    private val lock = Any()
    private var phase = State.IDLE
    private var active: Active? = null
    private var watcher: Cancellable? = null
    private var debounceTimer: Cancellable? = null
    private var taskTimer: Cancellable? = null
    private var reRegister = false
    private var attempts = 0
    private var name: String? = null

    val state: State get() = synchronized(lock) { phase }

    /** The instance name that is published now, or null when nothing is. */
    val registeredName: String? get() = synchronized(lock) { if (phase == State.REGISTERED) name else null }

    fun start() {
        synchronized(lock) {
            if (phase != State.IDLE) return
            watcher = try {
                network.watch { networkChanged() }
            } catch (e: RuntimeException) {
                log("The network could not be watched: ${e.javaClass.simpleName}")
                null
            }
            register()
        }
    }

    fun stop() {
        synchronized(lock) {
            if (phase == State.STOPPED) return
            val before = phase
            phase = State.STOPPED
            reRegister = false
            debounceTimer?.cancel()
            debounceTimer = null
            watcher?.cancel()
            watcher = null
            // A removal that is already in flight keeps its timeout.
            if (before != State.RESTARTING) {
                taskTimer?.cancel()
                taskTimer = null
            }
            // A registration still in flight is removed when it is confirmed (see registered).
            if (before == State.REGISTERED) active?.let { beginUnregister(it) }
        }
    }

    private fun networkChanged() {
        synchronized(lock) {
            if (phase == State.IDLE || phase == State.STOPPED || phase == State.FAILED) return
            debounceTimer?.cancel()
            debounceTimer = scheduler.schedule(debounceMs) { synchronized(lock) { restart() } }
        }
    }

    private fun restart() {
        debounceTimer = null
        when (phase) {
            State.IDLE, State.STOPPED, State.FAILED -> Unit
            State.RETRY_WAIT -> {
                taskTimer?.cancel()
                taskTimer = null
                attempts = 0
                register()
            }
            State.REGISTERING, State.RESTARTING -> reRegister = true
            State.REGISTERED -> {
                reRegister = true
                phase = State.RESTARTING
                active?.let { beginUnregister(it) }
            }
        }
    }

    private fun register() {
        val record = try {
            EsphomeRecords.build(identity, port, currentNetwork())
        } catch (e: IllegalArgumentException) {
            phase = State.FAILED
            log("The mDNS record is not valid")
            return
        }
        val registration = Active(record)
        active = registration
        name = null
        phase = State.REGISTERING
        try {
            registration.registration = registrar.register(record, registration)
        } catch (e: RuntimeException) {
            log("mDNS registration could not be asked for: ${e.javaClass.simpleName}")
            registrationFailed(registration, FAILED_TO_ASK)
        }
    }

    private fun currentNetwork(): NetworkKind? = try {
        network.current()
    } catch (e: RuntimeException) {
        null
    }

    private fun registered(from: Active, serviceName: String) {
        if (from !== active) return
        attempts = 0
        name = serviceName
        if (serviceName != from.record.serviceName) log("The mDNS name was changed to avoid a clash")
        if (phase == State.STOPPED || reRegister) {
            if (phase != State.STOPPED) phase = State.RESTARTING
            beginUnregister(from)
            return
        }
        phase = State.REGISTERED
    }

    private fun registrationFailed(from: Active, code: Int) {
        if (from !== active) return
        active = null
        name = null
        if (phase == State.STOPPED) return
        if (reRegister) {
            reRegister = false
            register()
            return
        }
        attempts++
        val delay = retryDelayMs(attempts)
        phase = State.RETRY_WAIT
        log("mDNS registration failed (code $code). Trying again in ${delay / 1000} seconds.")
        taskTimer?.cancel()
        taskTimer = scheduler.schedule(delay) { synchronized(lock) { retry() } }
    }

    private fun retry() {
        taskTimer = null
        if (phase == State.RETRY_WAIT) register()
    }

    private fun beginUnregister(from: Active) {
        taskTimer?.cancel()
        taskTimer = scheduler.schedule(unregisterTimeoutMs) { synchronized(lock) { unregisterTimedOut(from) } }
        try {
            from.registration?.unregister()
        } catch (e: RuntimeException) {
            log("The mDNS record could not be removed: ${e.javaClass.simpleName}")
        }
    }

    private fun unregistered(from: Active) {
        if (from !== active) return
        active = null
        name = null
        taskTimer?.cancel()
        taskTimer = null
        registerAgainIfAsked()
    }

    private fun unregisterTimedOut(from: Active) {
        if (from !== active) return
        log("The mDNS record was not confirmed removed in time")
        active = null
        name = null
        taskTimer = null
        registerAgainIfAsked()
    }

    private fun registerAgainIfAsked() {
        if (phase != State.STOPPED && reRegister) {
            reRegister = false
            register()
        }
    }

    /** One registration. It is the callback of the registrar and is compared by identity, so a late callback of an old one is ignored. */
    private inner class Active(val record: ServiceRecord) : ServiceRegistrar.Callback {
        var registration: ServiceRegistrar.Registration? = null

        override fun onRegistered(serviceName: String) = synchronized(lock) { registered(this, serviceName) }

        override fun onFailed(code: Int) = synchronized(lock) { registrationFailed(this, code) }

        override fun onUnregistered() = synchronized(lock) { unregistered(this) }
    }

    private companion object {
        /** The code in the log when the registrar threw instead of answering. */
        const val FAILED_TO_ASK = -1
    }
}
