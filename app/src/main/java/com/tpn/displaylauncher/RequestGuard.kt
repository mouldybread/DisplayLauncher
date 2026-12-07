package com.tpn.displaylauncher

import java.util.Locale

/**
 * Checks on request headers that protect the web server against DNS rebinding, cross-site
 * requests and oversized bodies. Contains no Android code so it can be unit tested.
 */
object RequestGuard {
    /** Largest JSON or form body accepted on any route except the APK upload. */
    const val MAX_BODY_BYTES = 16L * 1024

    /** Largest APK accepted, plus room for the multipart framing around it. */
    const val MAX_APK_BYTES = 200L * 1024 * 1024
    const val MAX_UPLOAD_BYTES = MAX_APK_BYTES + 64L * 1024

    /**
     * True when the Host header names one of [allowedHostnames] on [port]. IPv6 names are
     * compared in bracketed form. A Host without a port only matches when [port] is 80.
     */
    fun isAllowedHost(hostHeader: String?, allowedHostnames: Collection<String>, port: Int): Boolean {
        if (hostHeader == null) return false
        val host = hostHeader.trim().lowercase(Locale.ROOT)
        val name: String
        var portPart: String? = null
        if (host.startsWith("[")) {
            val end = host.indexOf(']')
            if (end < 0) return false
            name = host.substring(0, end + 1)
            val rest = host.substring(end + 1)
            if (rest.startsWith(":")) portPart = rest.substring(1) else if (rest.isNotEmpty()) return false
        } else {
            val colon = host.lastIndexOf(':')
            if (colon < 0) {
                name = host
            } else {
                name = host.substring(0, colon)
                portPart = host.substring(colon + 1)
            }
        }
        if (portPart == null) {
            if (port != 80) return false
        } else if (portPart != port.toString()) {
            return false
        }
        if (name.isEmpty()) return false
        return allowedHostnames.any { it.lowercase(Locale.ROOT) == name }
    }

    /**
     * True when a state-changing request comes from this server's own pages. Origin wins,
     * Referer is the fallback. A request with neither header is not from a browser page; it is
     * allowed here and still needs the access code.
     */
    fun isSameOrigin(origin: String?, referer: String?, hostHeader: String?): Boolean {
        if (hostHeader == null) return false
        val expected = "http://" + hostHeader.trim().lowercase(Locale.ROOT)
        if (origin != null) return origin.trim().lowercase(Locale.ROOT) == expected
        if (referer != null) {
            val value = referer.trim().lowercase(Locale.ROOT)
            return value == expected || value.startsWith("$expected/")
        }
        return true
    }

    /** Parsed Content-Length: null when absent, -1 when malformed or negative. */
    fun contentLength(header: String?): Long? {
        if (header == null) return null
        return header.trim().toLongOrNull()?.takeIf { it >= 0 } ?: -1
    }

    /** Formats an interface address as it appears in a Host header (IPv6 bracketed, no scope). */
    fun hostForm(address: String): String {
        val noScope = address.substringBefore('%')
        return if (noScope.contains(':')) "[${noScope.lowercase(Locale.ROOT)}]" else noScope
    }
}
