package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.SecureRandom

class AccessControlTest {

    class MapStore : AccessControl.Store {
        val values = HashMap<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    private var now = 1_000_000L
    private lateinit var store: MapStore
    private lateinit var access: AccessControl
    private lateinit var code: String

    @Before
    fun setUp() {
        store = MapStore()
        access = AccessControl(store, { now }, SecureRandom())
        code = access.getOrCreateCode()
    }

    private fun wrong(): String = if (code == "000000") "111111" else "000000"

    private fun fail(client: String, times: Int) = repeat(times) { access.checkCode(client, wrong()) }

    @Test
    fun codeIsSixDigitsAndPersists() {
        assertTrue(code.matches(Regex("[0-9]{6}")))
        assertEquals(code, access.getOrCreateCode())
        val reloaded = AccessControl(store, { now }, SecureRandom())
        assertEquals(code, reloaded.getOrCreateCode())
    }

    @Test
    fun malformedStoredCodeIsReplaced() {
        store.values[AccessControl.KEY_CODE] = "12ab"
        assertTrue(AccessControl(store, { now }, SecureRandom()).getOrCreateCode().matches(Regex("[0-9]{6}")))
    }

    @Test
    fun rightCodeAcceptedWrongCodeRefusedMissingReported() {
        assertEquals(AccessControl.Outcome.OK, access.checkCode("a", code).outcome)
        assertEquals(AccessControl.Outcome.OK, access.checkCode("a", code.substring(0, 3) + " " + code.substring(3)).outcome)
        assertEquals(AccessControl.Outcome.WRONG_CODE, access.checkCode("a", wrong()).outcome)
        assertEquals(AccessControl.Outcome.WRONG_CODE, access.checkCode("a", "").outcome)
        assertEquals(AccessControl.Outcome.MISSING, access.checkCode("a", null).outcome)
    }

    @Test
    fun regenerateChangesCodeAndRevokesEverySession() {
        val token = access.issueSession()
        val old = code
        val fresh = access.regenerateCode()
        assertNotEquals(old, fresh)
        assertFalse(access.isValidSession(token))
        assertEquals(AccessControl.Outcome.WRONG_CODE, access.checkCode("a", old).outcome)
        assertEquals(AccessControl.Outcome.OK, access.checkCode("a", fresh).outcome)
    }

    @Test
    fun fiveFailuresLockOutForOneMinuteEvenForTheRightCode() {
        fail("a", 4)
        assertEquals(AccessControl.Outcome.OK, access.checkCode("a", code).outcome)
        fail("a", 5)
        val locked = access.checkCode("a", code)
        assertEquals(AccessControl.Outcome.LOCKED, locked.outcome)
        assertEquals(60L, locked.retryAfterSeconds)
        now += 30_000
        assertEquals(30L, access.checkCode("a", code).retryAfterSeconds)
        now += 30_001
        assertEquals(AccessControl.Outcome.OK, access.checkCode("a", code).outcome)
    }

    @Test
    fun lockoutDoublesUpToOneHour() {
        val expected = listOf(60L, 120L, 240L, 480L, 960L, 1920L, 3600L, 3600L)
        for (seconds in expected) {
            fail("a", 5)
            assertEquals(seconds, access.checkCode("a", code).retryAfterSeconds)
            // Wait out the lockout and the global window, without a correct code (which would reset).
            now += maxOf(seconds * 1000, AccessControl.GLOBAL_WINDOW_MS) + 1
        }
    }

    @Test
    fun correctCodeClearsTheAddressRecord() {
        fail("a", 5)
        now += 60_001
        assertEquals(AccessControl.Outcome.OK, access.checkCode("a", code).outcome)
        fail("a", 5)
        assertEquals(60L, access.checkCode("a", code).retryAfterSeconds)
    }

    @Test
    fun lockoutIsPerSourceAddress() {
        fail("a", 5)
        assertEquals(AccessControl.Outcome.LOCKED, access.checkCode("a", code).outcome)
        assertEquals(AccessControl.Outcome.OK, access.checkCode("b", code).outcome)
    }

    @Test
    fun globalLimitLocksEveryoneAfterTwentyFailuresInTenMinutes() {
        for (i in 0 until 20) access.checkCode("client$i", wrong())
        val result = access.checkCode("fresh", code)
        assertEquals(AccessControl.Outcome.LOCKED, result.outcome)
        assertEquals(600L, result.retryAfterSeconds)
        now += AccessControl.GLOBAL_WINDOW_MS
        assertEquals(AccessControl.Outcome.OK, access.checkCode("fresh", code).outcome)
    }

    @Test
    fun sessionsAreRandomHashedAndRevocable() {
        val first = access.issueSession()
        val second = access.issueSession()
        assertNotEquals(first, second)
        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
        assertTrue(access.isValidSession(first))
        assertFalse(store.values.values.any { it.contains(first) })
        assertFalse(access.isValidSession("nope"))
        assertFalse(access.isValidSession(null))
        assertFalse(access.isValidSession(""))
        access.revokeSession(first)
        assertFalse(access.isValidSession(first))
        assertTrue(access.isValidSession(second))
    }

    @Test
    fun sessionsSurviveRestart() {
        val token = access.issueSession()
        assertTrue(AccessControl(store, { now }, SecureRandom()).isValidSession(token))
    }

    @Test
    fun atMostTwentySessionsOldestDropped() {
        val tokens = (0 until 21).map { access.issueSession() }
        assertFalse(access.isValidSession(tokens[0]))
        tokens.drop(1).forEach { assertTrue(access.isValidSession(it)) }
    }
}
