package com.tpn.displaylauncher.esphome.discovery

import com.tpn.displaylauncher.Cancellable
import com.tpn.displaylauncher.Scheduler
import com.tpn.displaylauncher.esphome.DeviceIdentity
import com.tpn.displaylauncher.esphome.discovery.EsphomeAdvertiser.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EsphomeAdvertiserTest {
    private val identity = DeviceIdentity(name = "display-launcher-1a2b", macAddress = "02:AB:CD:EF:01:23")

    private class Registered(val record: ServiceRecord, val callback: ServiceRegistrar.Callback) {
        var unregisterCalls = 0
        var throwOnUnregister = false

        fun unregister() {
            unregisterCalls++
            if (throwOnUnregister) throw IllegalStateException("gone")
        }
    }

    private class FakeRegistrar : ServiceRegistrar {
        val all = mutableListOf<Registered>()
        var throwOnRegister = false
        var answerAtOnce = false
        var confirmRemovalAtOnce = false

        override fun register(record: ServiceRecord, callback: ServiceRegistrar.Callback): ServiceRegistrar.Registration {
            if (throwOnRegister) throw IllegalStateException("no service")
            val registration = Registered(record, callback)
            all.add(registration)
            if (answerAtOnce) callback.onRegistered(record.serviceName)
            return ServiceRegistrar.Registration {
                registration.unregister()
                if (confirmRemovalAtOnce) callback.onUnregistered()
            }
        }
    }

    private class FakeNetwork : NetworkSource {
        var kind: NetworkKind? = NetworkKind.WIFI
        var onChange: (() -> Unit)? = null
        var watches = 0
        var cancels = 0

        override fun current() = kind

        override fun watch(onChange: () -> Unit): Cancellable {
            this.onChange = onChange
            watches++
            return Cancellable { cancels++ }
        }

        fun change(to: NetworkKind?) {
            kind = to
            onChange?.invoke()
        }
    }

    private class FakeScheduler : Scheduler {
        class Task(val delayMs: Long, val run: () -> Unit) {
            var cancelled = false
            var done = false
        }

        val tasks = mutableListOf<Task>()

        override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
            val scheduled = Task(delayMs, task)
            tasks.add(scheduled)
            return Cancellable { scheduled.cancelled = true }
        }

        fun pending() = tasks.filter { !it.cancelled && !it.done }

        fun runNext() {
            val next = pending().first()
            next.done = true
            next.run()
        }
    }

    private val registrar = FakeRegistrar()
    private val network = FakeNetwork()
    private val scheduler = FakeScheduler()
    private val logs = mutableListOf<String>()

    private fun advertiser() = EsphomeAdvertiser(identity, 6053, registrar, network, scheduler, { logs.add(it) })

    private fun EsphomeAdvertiser.startAndRegister(): Registered {
        start()
        val first = registrar.all.last()
        first.callback.onRegistered(first.record.serviceName)
        return first
    }

    @Test
    fun `start publishes the record once and the state follows the answer`() {
        val a = advertiser()
        assertEquals(State.IDLE, a.state)
        a.start()
        assertEquals(State.REGISTERING, a.state)
        assertNull(a.registeredName)
        assertEquals(1, registrar.all.size)
        val first = registrar.all[0]
        assertEquals("_esphomelib._tcp", first.record.serviceType)
        assertEquals(6053, first.record.port)
        assertEquals("wifi", first.record.txt["network"])

        first.callback.onRegistered(first.record.serviceName)
        assertEquals(State.REGISTERED, a.state)
        assertEquals("display-launcher-1a2b", a.registeredName)

        a.start()
        assertEquals(1, registrar.all.size)
        assertEquals(1, network.watches)
    }

    @Test
    fun `an answer that comes before register returns is handled`() {
        registrar.answerAtOnce = true
        val a = advertiser()
        a.start()
        assertEquals(State.REGISTERED, a.state)
    }

    @Test
    fun `a name that was changed to avoid a clash is kept and logged`() {
        val a = advertiser()
        a.start()
        registrar.all[0].callback.onRegistered("display-launcher-1a2b (2)")
        assertEquals(State.REGISTERED, a.state)
        assertEquals("display-launcher-1a2b (2)", a.registeredName)
        assertTrue(logs.contains("The mDNS name was changed to avoid a clash"))
    }

    @Test
    fun `stop removes the record once and cancels the network watch`() {
        val a = advertiser()
        val first = a.startAndRegister()
        a.stop()
        assertEquals(State.STOPPED, a.state)
        assertEquals(1, first.unregisterCalls)
        assertEquals(1, network.cancels)
        assertNull(a.registeredName)
        a.stop()
        assertEquals(1, first.unregisterCalls)
        first.callback.onUnregistered()
        assertEquals(1, registrar.all.size)
    }

    @Test
    fun `stop before the registration has finished removes the record when it exists`() {
        val a = advertiser()
        a.start()
        val first = registrar.all[0]
        a.stop()
        assertEquals(State.STOPPED, a.state)
        assertEquals(0, first.unregisterCalls)
        first.callback.onRegistered(first.record.serviceName)
        assertEquals(1, first.unregisterCalls)
        assertEquals(State.STOPPED, a.state)
        first.callback.onUnregistered()
        assertEquals(1, registrar.all.size)
    }

    @Test
    fun `stop before a registration that then fails publishes nothing and schedules nothing`() {
        val a = advertiser()
        a.start()
        a.stop()
        registrar.all[0].callback.onFailed(3)
        assertEquals(1, registrar.all.size)
        assertTrue(scheduler.pending().isEmpty())
    }

    @Test
    fun `stop without start is safe and a start after stop does nothing`() {
        val a = advertiser()
        a.stop()
        a.stop()
        a.start()
        assertEquals(State.STOPPED, a.state)
        assertEquals(0, registrar.all.size)
        assertEquals(0, network.watches)
    }

    @Test
    fun `a registrar that throws on removal does not stop stop`() {
        val a = advertiser()
        val first = a.startAndRegister()
        first.throwOnUnregister = true
        a.stop()
        assertEquals(State.STOPPED, a.state)
        assertTrue(logs.any { it.startsWith("The mDNS record could not be removed") })
    }

    @Test
    fun `a change of network removes the record and publishes it again with the new network`() {
        val a = advertiser()
        val first = a.startAndRegister()
        network.change(NetworkKind.ETHERNET)
        assertEquals(1000L, scheduler.pending().single().delayMs)
        assertEquals(0, first.unregisterCalls)

        scheduler.runNext()
        assertEquals(State.RESTARTING, a.state)
        assertEquals(1, first.unregisterCalls)
        assertEquals(1, registrar.all.size)

        first.callback.onUnregistered()
        assertEquals(2, registrar.all.size)
        assertEquals("ethernet", registrar.all[1].record.txt["network"])
        registrar.all[1].callback.onRegistered(identity.name)
        assertEquals(State.REGISTERED, a.state)
    }

    @Test
    fun `changes that come together make one restart`() {
        val a = advertiser()
        val first = a.startAndRegister()
        network.change(NetworkKind.ETHERNET)
        network.change(null)
        network.change(NetworkKind.WIFI)
        assertEquals(1, scheduler.pending().size)
        scheduler.runNext()
        first.callback.onUnregistered()
        assertEquals(2, registrar.all.size)
        assertEquals("wifi", registrar.all[1].record.txt["network"])
    }

    @Test
    fun `a change while the registration is in flight waits for it, then restarts`() {
        val a = advertiser()
        a.start()
        val first = registrar.all[0]
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        assertEquals(State.REGISTERING, a.state)
        assertEquals(0, first.unregisterCalls)

        first.callback.onRegistered(first.record.serviceName)
        assertEquals(State.RESTARTING, a.state)
        assertEquals(1, first.unregisterCalls)
        first.callback.onUnregistered()
        assertEquals(2, registrar.all.size)
        assertEquals("ethernet", registrar.all[1].record.txt["network"])
    }

    @Test
    fun `a change while the registration is in flight and then fails publishes again at once`() {
        val a = advertiser()
        a.start()
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        registrar.all[0].callback.onFailed(3)
        assertEquals(2, registrar.all.size)
        assertTrue(scheduler.pending().isEmpty())
    }

    @Test
    fun `a removal that is never confirmed does not stop the restart`() {
        val a = advertiser()
        a.startAndRegister()
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        assertEquals(3000L, scheduler.pending().single().delayMs)
        scheduler.runNext()
        assertEquals(2, registrar.all.size)
        assertTrue(logs.contains("The mDNS record was not confirmed removed in time"))
    }

    @Test
    fun `stop while the old record is being removed publishes nothing new`() {
        val a = advertiser()
        val first = a.startAndRegister()
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        a.stop()
        first.callback.onUnregistered()
        assertEquals(1, registrar.all.size)
        assertEquals(State.STOPPED, a.state)
    }

    @Test
    fun `a removal that is confirmed at once restarts without help`() {
        registrar.answerAtOnce = true
        registrar.confirmRemovalAtOnce = true
        val a = advertiser()
        a.start()
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        assertEquals(2, registrar.all.size)
        assertEquals(State.REGISTERED, a.state)
        assertEquals("ethernet", registrar.all[1].record.txt["network"])
    }

    @Test
    fun `a late answer of an old registration is ignored`() {
        val a = advertiser()
        val first = a.startAndRegister()
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        first.callback.onUnregistered()
        first.callback.onUnregistered()
        first.callback.onFailed(3)
        first.callback.onRegistered("other")
        assertEquals(2, registrar.all.size)
        assertEquals(State.REGISTERING, a.state)
        assertNull(a.registeredName)
    }

    @Test
    fun `a failed registration is tried again with a growing delay, and a success resets it`() {
        val a = advertiser()
        a.start()
        registrar.all[0].callback.onFailed(3)
        assertEquals(State.RETRY_WAIT, a.state)
        assertEquals(5_000L, scheduler.pending().single().delayMs)
        scheduler.runNext()
        assertEquals(2, registrar.all.size)

        registrar.all[1].callback.onFailed(3)
        assertEquals(10_000L, scheduler.pending().single().delayMs)
        scheduler.runNext()
        registrar.all[2].callback.onRegistered(identity.name)
        assertEquals(State.REGISTERED, a.state)

        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        registrar.all[2].callback.onUnregistered()
        registrar.all[3].callback.onFailed(3)
        assertEquals(5_000L, scheduler.pending().single().delayMs)
    }

    @Test
    fun `a registrar that throws is a failed registration`() {
        registrar.throwOnRegister = true
        val a = advertiser()
        a.start()
        assertEquals(State.RETRY_WAIT, a.state)
        assertTrue(logs.any { it.startsWith("mDNS registration could not be asked for") })
        registrar.throwOnRegister = false
        scheduler.runNext()
        assertEquals(State.REGISTERING, a.state)
        assertEquals(1, registrar.all.size)
    }

    @Test
    fun `a change of network cancels the wait and publishes again`() {
        val a = advertiser()
        a.start()
        registrar.all[0].callback.onFailed(3)
        network.change(NetworkKind.ETHERNET)
        assertEquals(2, scheduler.pending().size)
        scheduler.pending().last().let { it.done = true; it.run() }
        assertEquals(2, registrar.all.size)
        assertEquals("ethernet", registrar.all[1].record.txt["network"])
        assertTrue(scheduler.pending().isEmpty())
    }

    @Test
    fun `a record that cannot be made is a failure no retry fixes`() {
        val bad = EsphomeAdvertiser(identity.copy(name = ""), 6053, registrar, network, scheduler, { logs.add(it) })
        bad.start()
        assertEquals(State.FAILED, bad.state)
        assertEquals(0, registrar.all.size)
        network.change(NetworkKind.ETHERNET)
        assertTrue(scheduler.pending().isEmpty())
        bad.stop()
        assertEquals(State.STOPPED, bad.state)
    }

    @Test
    fun `a change after stop schedules nothing and publishes nothing`() {
        val a = advertiser()
        val first = a.startAndRegister()
        a.stop()
        // The removal's own timeout may still be pending; a change must add nothing to it.
        val pendingBefore = scheduler.pending().size
        network.change(NetworkKind.ETHERNET)
        assertEquals(pendingBefore, scheduler.pending().size)
        assertTrue(scheduler.pending().none { it.delayMs == 1000L })
        first.callback.onUnregistered()
        assertTrue(scheduler.pending().isEmpty())
        assertEquals(1, registrar.all.size)
        assertEquals(State.STOPPED, a.state)
    }

    @Test
    fun `the log never holds a record value`() {
        val a = advertiser()
        a.start()
        registrar.all[0].callback.onFailed(3)
        scheduler.runNext()
        registrar.all[1].callback.onRegistered("display-launcher-1a2b (2)")
        network.change(NetworkKind.ETHERNET)
        scheduler.runNext()
        a.stop()
        val values = listOf("02abcdef0123", "02:AB:CD:EF:01:23", "Noise_NNpsk0", "Display Launcher", "2026.11.3", "display-launcher-1a2b")
        for (line in logs) for (value in values) assertFalse("$line holds $value", line.contains(value))
    }
}
