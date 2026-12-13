package com.tpn.displaylauncher.esphome.entities

import java.security.MessageDigest

/**
 * A fingerprint of the app list a client was given (CP5 of #38): the options, the package behind
 * each option, and whether the list was cut to fit one frame. Two lists with the same fingerprint
 * look the same to the client and launch the same packages. It is a SHA-256 in lowercase hex, so
 * it is cheap to keep per client and to compare. An empty list has a fingerprint too, so a client
 * that was given no select is told when the first app appears.
 */
object AppListDigest {
    fun of(built: AppOptions.Built): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (option in built.options) {
            update(digest, option)
            update(digest, built.packages[option] ?: "")
        }
        digest.update(if (built.cut) 1 else 0)
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** Each text is written with its length, so ["ab", "c"] and ["a", "bc"] are not the same list. */
    private fun update(digest: MessageDigest, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (shift in intArrayOf(24, 16, 8, 0)) digest.update((bytes.size ushr shift).toByte())
        digest.update(bytes)
    }
}

/**
 * Decides which clients to close when the app list changes. It has no sockets and no threads: the
 * server calls [staleClients] about every five seconds and closes what it returns.
 *
 * Two rules keep a burst of installs from reconnecting Home Assistant over and over:
 * - **Settled**: nothing is closed until the list has been the same on two checks in a row, so an
 *   install of many apps closes the client once the installs stop, not at the first one.
 * - **Rate limit**: after a close, no other close for [minCloseIntervalMs]. A client that is stale
 *   when the limit ends is closed then, so a change is never lost, only delayed.
 *
 * Not thread safe; the server calls it from one thread.
 */
class AppListWatcher(
    private val minCloseIntervalMs: Long = DEFAULT_MIN_CLOSE_INTERVAL_MS,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private var previous: String? = null
    private var lastCloseAt: Long? = null

    /**
     * [current] is the digest of the list now; [given] is the digest each subscribed client was
     * given. Returns the clients to close now: those whose digest differs, when the list is settled
     * and the rate limit allows a close. Otherwise an empty list.
     */
    fun <K> staleClients(current: String, given: Map<K, String>): List<K> {
        val settled = current == previous
        previous = current
        val stale = given.filterValues { it != current }.keys
        if (stale.isEmpty() || !settled) return emptyList()
        val time = now()
        val last = lastCloseAt
        if (last != null && time - last < minCloseIntervalMs) return emptyList()
        lastCloseAt = time
        return stale.toList()
    }

    companion object {
        const val DEFAULT_MIN_CLOSE_INTERVAL_MS = 30_000L
    }
}
