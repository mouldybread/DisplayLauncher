package com.tpn.displaylauncher.esphome.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListWatcherTest {
    private var time = 0L
    private val watcher = AppListWatcher(30_000) { time }

    private fun stale(current: String, vararg given: Pair<String, String>): List<String> =
        watcher.staleClients(current, mapOf(*given))

    @Test
    fun `clients that have the current list are never closed`() {
        assertTrue(stale("a", "c1" to "a").isEmpty())
        assertTrue(stale("a", "c1" to "a").isEmpty())
    }

    @Test
    fun `no clients means nothing to close`() {
        assertTrue(stale("a").isEmpty())
        assertTrue(stale("b").isEmpty())
    }

    @Test
    fun `a change is acted on only after the list is the same on two checks`() {
        assertTrue(stale("b", "c1" to "a").isEmpty())
        assertEquals(listOf("c1"), stale("b", "c1" to "a"))
    }

    @Test
    fun `a list that keeps changing is not acted on until it stops`() {
        assertTrue(stale("b", "c1" to "a").isEmpty())
        assertTrue(stale("c", "c1" to "a").isEmpty())
        assertTrue(stale("d", "c1" to "a").isEmpty())
        assertEquals(listOf("c1"), stale("d", "c1" to "a"))
    }

    @Test
    fun `only the clients that are out of date are returned`() {
        stale("b", "c1" to "a", "c2" to "b", "c3" to "a")
        assertEquals(listOf("c1", "c3"), stale("b", "c1" to "a", "c2" to "b", "c3" to "a"))
    }

    @Test
    fun `a second close waits for the interval and is not lost`() {
        stale("b", "c1" to "a")
        assertEquals(listOf("c1"), stale("b", "c1" to "a"))

        time = 5_000
        stale("c", "c1" to "b")
        assertTrue(stale("c", "c1" to "b").isEmpty())
        time = 29_999
        assertTrue(stale("c", "c1" to "b").isEmpty())
        time = 30_000
        assertEquals(listOf("c1"), stale("c", "c1" to "b"))
    }

    @Test
    fun `a limited check does not start the interval again`() {
        stale("b", "c1" to "a")
        stale("b", "c1" to "a")
        time = 10_000
        stale("c", "c1" to "b")
        assertTrue(stale("c", "c1" to "b").isEmpty())
        time = 30_000
        assertEquals(listOf("c1"), stale("c", "c1" to "b"))
    }

    @Test
    fun `the first close is not delayed by the interval`() {
        time = 1
        stale("b", "c1" to "a")
        assertEquals(listOf("c1"), stale("b", "c1" to "a"))
    }

    @Test
    fun `a quiet period does not use up the first close`() {
        time = 100_000
        stale("a", "c1" to "a")
        stale("a", "c1" to "a")
        time = 100_100
        stale("b", "c1" to "a")
        assertEquals(listOf("c1"), stale("b", "c1" to "a"))
    }

    @Test
    fun `a burst of installs closes the client once, after it stops`() {
        var given = "v0"
        for (step in 1..50) {
            time = step * 1_000L
            assertTrue("step $step", watcher.staleClients("v$step", mapOf("c1" to given)).isEmpty())
        }
        time = 51_000
        assertEquals(listOf("c1"), watcher.staleClients("v50", mapOf("c1" to given)))
        given = "v50"
        time = 52_000
        assertTrue(watcher.staleClients("v50", mapOf("c1" to given)).isEmpty())
    }
}
