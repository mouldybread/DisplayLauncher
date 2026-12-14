package com.tpn.displaylauncher.esphome.entities

import com.tpn.displaylauncher.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListDigestTest {
    private fun digest(vararg apps: AppInfo) = AppListDigest.of(AppOptions.build(apps.toList()))

    private val alpha = AppInfo("Alpha", "com.example.alpha")
    private val beta = AppInfo("Beta", "com.example.beta")

    @Test
    fun `the digest is 64 lowercase hex characters`() {
        val value = digest(alpha)
        assertEquals(64, value.length)
        assertTrue(value.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `the same list gives the same digest`() {
        assertEquals(digest(alpha, beta), digest(alpha, beta))
        assertEquals(digest(), digest())
    }

    @Test
    fun `an added, removed or renamed app changes the digest`() {
        val base = digest(alpha, beta)
        assertNotEquals(base, digest(alpha))
        assertNotEquals(base, digest(alpha, beta, AppInfo("Gamma", "com.example.gamma")))
        assertNotEquals(base, digest(alpha, AppInfo("Beta 2", "com.example.beta")))
    }

    @Test
    fun `a different package behind the same name changes the digest`() {
        assertNotEquals(digest(alpha), digest(AppInfo("Alpha", "com.other.alpha")))
    }

    @Test
    fun `an empty list is not the same as a list with an app`() {
        assertNotEquals(digest(), digest(alpha))
    }

    @Test
    fun `the cut flag is part of the digest`() {
        val options = listOf("a")
        val packages = mapOf("a" to "p")
        assertNotEquals(
            AppListDigest.of(AppOptions.Built(options, packages, false)),
            AppListDigest.of(AppOptions.Built(options, packages, true))
        )
    }

    @Test
    fun `where one text ends and the next begins matters`() {
        val one = AppOptions.Built(listOf("ab", "c"), mapOf("ab" to "p", "c" to "q"), false)
        val two = AppOptions.Built(listOf("a", "bc"), mapOf("a" to "p", "bc" to "q"), false)
        assertNotEquals(AppListDigest.of(one), AppListDigest.of(two))
        val third = AppOptions.Built(listOf("a"), mapOf("a" to "bp"), false)
        val fourth = AppOptions.Built(listOf("ab"), mapOf("ab" to "p"), false)
        assertNotEquals(AppListDigest.of(third), AppListDigest.of(fourth))
    }

    @Test
    fun `the catalog reports the digest of the list it was built from`() {
        val backend = FakeBackend(listOf(alpha, beta), true)
        val built = EntityCatalog(backend).build()
        assertEquals(digest(alpha, beta), built.appDigest)
        backend.appList = listOf(alpha)
        assertEquals(digest(alpha), EntityCatalog(backend).build().appDigest)
    }

    @Test
    fun `the remote install setting does not change the digest`() {
        val backend = FakeBackend(listOf(alpha), true)
        val before = EntityCatalog(backend).build().appDigest
        backend.remoteInstall = false
        assertEquals(before, EntityCatalog(backend).build().appDigest)
    }
}
