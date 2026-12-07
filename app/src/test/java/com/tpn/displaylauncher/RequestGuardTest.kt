package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTest {
    private val hosts = listOf("192.168.1.20", "127.0.0.1", "localhost", "[fe80::1]")

    @Test
    fun hostMustBeADeviceAddressOnTheServerPort() {
        assertTrue(RequestGuard.isAllowedHost("192.168.1.20:9091", hosts, 9091))
        assertTrue(RequestGuard.isAllowedHost("LOCALHOST:9091", hosts, 9091))
        assertTrue(RequestGuard.isAllowedHost("[fe80::1]:9091", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost("192.168.1.20:8080", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost("192.168.1.20", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost("evil.example:9091", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost("tv.lan:9091", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost(null, hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost("", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost(":9091", hosts, 9091))
        assertFalse(RequestGuard.isAllowedHost("[fe80::1", hosts, 9091))
    }

    @Test
    fun originThenRefererMustMatchHost() {
        val host = "192.168.1.20:9091"
        assertTrue(RequestGuard.isSameOrigin("http://192.168.1.20:9091", null, host))
        assertFalse(RequestGuard.isSameOrigin("http://evil.example", null, host))
        assertFalse(RequestGuard.isSameOrigin("null", null, host))
        assertFalse(RequestGuard.isSameOrigin("https://192.168.1.20:9091", null, host))
        assertFalse(RequestGuard.isSameOrigin("http://192.168.1.20:8123", null, host))
        assertTrue(RequestGuard.isSameOrigin(null, "http://192.168.1.20:9091/", host))
        assertFalse(RequestGuard.isSameOrigin(null, "http://192.168.1.20:9091.evil.example/", host))
        assertFalse(RequestGuard.isSameOrigin(null, "http://evil.example/", host))
        // Origin wins over a matching Referer.
        assertFalse(RequestGuard.isSameOrigin("http://evil.example", "http://192.168.1.20:9091/", host))
        // Neither header: not a browser page; still needs the code.
        assertTrue(RequestGuard.isSameOrigin(null, null, host))
    }

    @Test
    fun contentLengthParsing() {
        assertNull(RequestGuard.contentLength(null))
        assertEquals(0L, RequestGuard.contentLength("0"))
        assertEquals(16384L, RequestGuard.contentLength(" 16384 "))
        assertEquals(-1L, RequestGuard.contentLength("-5"))
        assertEquals(-1L, RequestGuard.contentLength("abc"))
        assertEquals(-1L, RequestGuard.contentLength("99999999999999999999999"))
    }

    @Test
    fun limits() {
        assertEquals(16L * 1024, RequestGuard.MAX_BODY_BYTES)
        assertEquals(200L * 1024 * 1024, RequestGuard.MAX_APK_BYTES)
        assertTrue(RequestGuard.MAX_UPLOAD_BYTES > RequestGuard.MAX_APK_BYTES)
    }

    @Test
    fun hostFormBracketsIpv6AndDropsScope() {
        assertEquals("10.0.0.2", RequestGuard.hostForm("10.0.0.2"))
        assertEquals("[fe80::1]", RequestGuard.hostForm("FE80::1%wlan0"))
    }
}
