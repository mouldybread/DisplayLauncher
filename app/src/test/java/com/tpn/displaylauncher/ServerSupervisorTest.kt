package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.BindException

private class FakeServer : ManagedServer {
    var alive = true
    var stopCount = 0
    override val isAlive: Boolean get() = alive
    override fun stop() {
        stopCount++
        alive = false
    }
}

private class FakeScheduler : Scheduler {
    class Task(val delayMs: Long, val body: () -> Unit) : Cancellable {
        var cancelled = false
        var ran = false
        override fun cancel() {
            cancelled = true
        }
    }

    val tasks = mutableListOf<Task>()
    val pending: List<Task> get() = tasks.filter { !it.cancelled && !it.ran }

    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
        val scheduled = Task(delayMs, task)
        tasks.add(scheduled)
        return scheduled
    }

    fun runNext() {
        val next = pending.first()
        next.ran = true
        next.body()
    }

    /** Runs a task even if it was cancelled, as a callback that was already queued would. */
    fun fireLate(task: Task) {
        task.body()
    }
}

private class Rig(startEnabled: Boolean = true, maxAttempts: Int = 5) {
    var enabled = startEnabled
    var prepareFailures = 0
    var bindFailures = 0
    var prepares = 0
    var giveUps = 0
    val servers = mutableListOf<FakeServer>()
    val scheduler = FakeScheduler()

    val supervisor = ServerSupervisor(
        enabled = { enabled },
        prepare = {
            prepares++
            if (prepareFailures > 0) {
                prepareFailures--
                throw IllegalStateException("not allowed to run in the foreground")
            }
        },
        bringUp = {
            if (bindFailures > 0) {
                bindFailures--
                throw BindException("Address already in use")
            }
            FakeServer().also { servers.add(it) }
        },
        scheduler = scheduler,
        onGiveUp = { giveUps++ },
        maxAttempts = maxAttempts,
    )
}

class ServerSupervisorTest {

    @Test
    fun repeatedStartsKeepOneHealthyServer() {
        val rig = Rig()
        repeat(3) { rig.supervisor.reconcile() }

        assertEquals(1, rig.servers.size)
        assertEquals(0, rig.servers[0].stopCount)
        assertTrue(rig.scheduler.pending.isEmpty())
    }

    @Test
    fun aDeadServerIsReplaced() {
        val rig = Rig()
        rig.supervisor.reconcile()
        rig.servers[0].alive = false
        rig.supervisor.reconcile()

        assertEquals(2, rig.servers.size)
        assertEquals(1, rig.servers[0].stopCount)
        assertTrue(rig.servers[1].isAlive)
    }

    @Test
    fun bindFailureRetriesWithBackoffThenLeavesItToThePeriodicCheck() {
        val rig = Rig()
        rig.bindFailures = Int.MAX_VALUE
        rig.supervisor.reconcile()
        repeat(4) { rig.scheduler.runNext() }

        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L), rig.scheduler.tasks.map { it.delayMs })
        assertTrue(rig.scheduler.pending.isEmpty())
        assertTrue(rig.servers.isEmpty())
        assertEquals(0, rig.giveUps)

        // The periodic check tries once more and succeeds when the port is free.
        rig.bindFailures = 0
        rig.supervisor.reconcile()
        assertEquals(1, rig.servers.size)
    }

    @Test
    fun backoffGrowsThenLevelsOff() {
        val rig = Rig(maxAttempts = 8)
        rig.bindFailures = Int.MAX_VALUE
        rig.supervisor.reconcile()
        repeat(6) { rig.scheduler.runNext() }

        assertEquals(
            listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 80_000L, 80_000L),
            rig.scheduler.tasks.map { it.delayMs }
        )
    }

    @Test
    fun successResetsTheAttemptCount() {
        val rig = Rig()
        rig.bindFailures = 1
        rig.supervisor.reconcile()
        rig.scheduler.runNext()
        assertEquals(1, rig.servers.size)
        assertTrue(rig.scheduler.pending.isEmpty())

        rig.servers[0].alive = false
        rig.bindFailures = 1
        rig.supervisor.reconcile()
        assertEquals(5_000L, rig.scheduler.tasks.last().delayMs)
    }

    @Test
    fun failedForegroundPromotionRetriesAndThenSucceeds() {
        val rig = Rig()
        rig.prepareFailures = 2
        rig.supervisor.reconcile()
        assertTrue(rig.servers.isEmpty())
        assertEquals(1, rig.scheduler.pending.size)

        rig.scheduler.runNext()
        assertTrue(rig.servers.isEmpty())
        assertEquals(1, rig.scheduler.pending.size)

        rig.scheduler.runNext()
        assertEquals(1, rig.servers.size)
        assertTrue(rig.scheduler.pending.isEmpty())
        assertEquals(0, rig.giveUps)
        assertFalse(rig.supervisor.gaveUp)
    }

    @Test
    fun failedForegroundPromotionGivesUpAtTheCap() {
        val rig = Rig()
        rig.prepareFailures = Int.MAX_VALUE
        rig.supervisor.reconcile()
        repeat(4) { rig.scheduler.runNext() }

        assertEquals(1, rig.giveUps)
        assertTrue(rig.supervisor.gaveUp)
        assertTrue(rig.scheduler.pending.isEmpty())
        assertTrue(rig.servers.isEmpty())
        assertEquals(5, rig.prepares)

        rig.supervisor.reconcile()
        assertEquals(5, rig.prepares)
    }

    @Test
    fun disablingTheServerCancelsAPendingRetry() {
        val rig = Rig()
        rig.bindFailures = Int.MAX_VALUE
        rig.supervisor.reconcile()
        val retry = rig.scheduler.pending.single()

        rig.enabled = false
        rig.supervisor.reconcile()

        assertTrue(retry.cancelled)
        assertTrue(rig.scheduler.pending.isEmpty())
        assertTrue(rig.servers.isEmpty())
    }

    @Test
    fun disablingStopsARunningServerAndEnablingStartsANewOne() {
        val rig = Rig()
        rig.supervisor.reconcile()
        rig.enabled = false
        rig.supervisor.reconcile()
        assertEquals(1, rig.servers[0].stopCount)
        assertFalse(rig.servers[0].isAlive)

        rig.enabled = true
        rig.supervisor.reconcile()
        assertEquals(2, rig.servers.size)
    }

    @Test
    fun aReconcileCancelsThePendingRetry() {
        val rig = Rig()
        rig.bindFailures = 1
        rig.supervisor.reconcile()
        val retry = rig.scheduler.pending.single()

        // The periodic check or a service start arrives before the retry fires.
        rig.supervisor.reconcile()

        assertTrue(retry.cancelled)
        assertTrue(rig.scheduler.pending.isEmpty())
        assertEquals(1, rig.servers.size)
    }

    @Test
    fun teardownWithARetryPendingStartsNothing() {
        val rig = Rig()
        rig.bindFailures = 1
        rig.supervisor.reconcile()
        val retry = rig.scheduler.pending.single()

        rig.supervisor.shutdown()
        assertTrue(retry.cancelled)

        // A callback that was already queued fires late and must do nothing.
        rig.scheduler.fireLate(retry)
        rig.supervisor.reconcile()

        assertTrue(rig.servers.isEmpty())
        assertEquals(1, rig.prepares)
    }

    @Test
    fun teardownStopsARunningServer() {
        val rig = Rig()
        rig.supervisor.reconcile()
        rig.supervisor.shutdown()

        assertEquals(1, rig.servers[0].stopCount)
        assertFalse(rig.servers[0].isAlive)
    }
}
