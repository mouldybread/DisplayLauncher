package com.tpn.displaylauncher

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The six-digit access code, the sessions created by logging in with it, and the limits on
 * wrong guesses. Contains no Android code so it can be unit tested. See docs/design/remote-auth.md.
 */
class AccessControl(
    private val store: Store,
    private val clock: () -> Long,
    private val random: SecureRandom,
) {

    /** Minimal key/value storage, backed by SharedPreferences on the device. */
    interface Store {
        fun getString(key: String): String?
        fun putString(key: String, value: String)
    }

    enum class Outcome { OK, MISSING, WRONG_CODE, LOCKED }

    data class Result(val outcome: Outcome, val retryAfterSeconds: Long = 0)

    private class Attempts {
        var failures = 0
        var lockouts = 0
        var lockedUntilMs = 0L
    }

    private val attempts = HashMap<String, Attempts>()
    private val globalFailures = ArrayDeque<Long>()

    /** Returns the current code, creating one the first time. */
    @Synchronized
    fun getOrCreateCode(): String {
        val code = store.getString(KEY_CODE)
        return if (isWellFormed(code)) code!! else newCode(null)
    }

    /** Replaces the code and logs out every session. */
    @Synchronized
    fun regenerateCode(): String {
        val code = newCode(store.getString(KEY_CODE))
        store.putString(KEY_SESSIONS, "")
        return code
    }

    /**
     * Checks a code supplied by [client] (the socket address). Wrong codes count towards that
     * client's lockout and towards the global limit; while either is active even the right code
     * is refused.
     */
    @Synchronized
    fun checkCode(client: String, suppliedCode: String?): Result {
        val now = clock()
        val globalWaitMs = globalRetryAfterMs(now)
        if (globalWaitMs > 0) return Result(Outcome.LOCKED, toSeconds(globalWaitMs))

        var entry = attempts[client]
        if (entry != null && entry.lockedUntilMs > now) {
            return Result(Outcome.LOCKED, toSeconds(entry.lockedUntilMs - now))
        }
        if (suppliedCode == null) return Result(Outcome.MISSING)

        if (codeMatches(suppliedCode)) {
            attempts.remove(client)
            return Result(Outcome.OK)
        }

        globalFailures.addLast(now)
        if (entry == null) {
            pruneClients(now)
            entry = Attempts()
            attempts[client] = entry
        }
        entry.failures++
        if (entry.failures >= FAILURES_BEFORE_LOCKOUT) {
            val seconds = minOf(MAX_LOCKOUT_SECONDS, BASE_LOCKOUT_SECONDS shl minOf(entry.lockouts, 10))
            entry.lockedUntilMs = now + seconds * 1000
            entry.lockouts++
            entry.failures = 0
        }
        return Result(Outcome.WRONG_CODE)
    }

    /** Creates a session and returns its token. Only a hash of the token is stored. */
    @Synchronized
    fun issueSession(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        val token = toHex(bytes)
        val hashes = loadSessions()
        hashes.add(hash(token))
        while (hashes.size > MAX_SESSIONS) hashes.removeAt(0)
        saveSessions(hashes)
        return token
    }

    @Synchronized
    fun isValidSession(token: String?): Boolean {
        if (token.isNullOrEmpty() || token.length > MAX_TOKEN_LENGTH) return false
        val candidate = hash(token)
        return loadSessions().any { MessageDigest.isEqual(it.toByteArray(), candidate.toByteArray()) }
    }

    @Synchronized
    fun revokeSession(token: String?) {
        if (token.isNullOrEmpty() || token.length > MAX_TOKEN_LENGTH) return
        val hashes = loadSessions()
        if (hashes.remove(hash(token))) saveSessions(hashes)
    }

    private fun newCode(previous: String?): String {
        var code: String
        do {
            code = (1_000_000 + random.nextInt(1_000_000)).toString().substring(1)
        } while (code == previous)
        store.putString(KEY_CODE, code)
        return code
    }

    private fun codeMatches(supplied: String): Boolean {
        val expected = getOrCreateCode()
        val candidate = supplied.replace(Regex("\\s"), "")
        return MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), candidate.toByteArray(Charsets.UTF_8))
    }

    private fun globalRetryAfterMs(now: Long): Long {
        while (globalFailures.isNotEmpty() && globalFailures.first() <= now - GLOBAL_WINDOW_MS) {
            globalFailures.removeFirst()
        }
        if (globalFailures.size < GLOBAL_MAX_FAILURES) return 0
        return globalFailures.first() + GLOBAL_WINDOW_MS - now
    }

    private fun pruneClients(now: Long) {
        if (attempts.size < MAX_TRACKED_CLIENTS) return
        attempts.entries.removeAll { it.value.lockedUntilMs <= now }
        if (attempts.size >= MAX_TRACKED_CLIENTS) attempts.remove(attempts.keys.first())
    }

    private fun loadSessions(): MutableList<String> =
        store.getString(KEY_SESSIONS).orEmpty().split(",").filter { it.isNotEmpty() }.toMutableList()

    private fun saveSessions(hashes: List<String>) = store.putString(KEY_SESSIONS, hashes.joinToString(","))

    companion object {
        const val CODE_LENGTH = 6
        const val FAILURES_BEFORE_LOCKOUT = 5
        const val BASE_LOCKOUT_SECONDS = 60L
        const val MAX_LOCKOUT_SECONDS = 3600L
        const val GLOBAL_MAX_FAILURES = 20
        const val GLOBAL_WINDOW_MS = 10 * 60 * 1000L
        const val MAX_SESSIONS = 20
        const val MAX_TOKEN_LENGTH = 128
        const val MAX_TRACKED_CLIENTS = 1000

        const val KEY_CODE = "access_code"
        const val KEY_SESSIONS = "access_sessions"

        private fun toSeconds(ms: Long) = (ms + 999) / 1000

        private fun isWellFormed(code: String?) =
            code != null && code.length == CODE_LENGTH && code.all { it in '0'..'9' }

        private fun hash(token: String): String =
            toHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))

        private fun toHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                sb.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            return sb.toString()
        }
    }
}
