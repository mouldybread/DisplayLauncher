package com.tpn.displaylauncher.esphome.entities

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.esphome.protocol.BinarySensorStateResponse
import com.tpn.displaylauncher.esphome.protocol.EntityCategory
import com.tpn.displaylauncher.esphome.protocol.SelectCommandRequest
import com.tpn.displaylauncher.esphome.protocol.SelectStateResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntitiesTest {
    private val alpha = AppInfo("Alpha", "com.example.alpha")
    private val beta = AppInfo("Beta", "com.example.beta")

    private fun utf8Size(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    @Test
    fun `the key is the FNV-1 hash of the object id`() {
        assertEquals(0x050c5d7e, EntityKeys.forObjectId("a"))
        assertEquals(0x31f0b262, EntityKeys.forObjectId("foobar"))
        assertEquals(0x9d0cea6c.toInt(), EntityKeys.forObjectId("launch_app"))
        assertEquals(0xb22ceb9f.toInt(), EntityKeys.forObjectId("remote_install"))
    }

    @Test
    fun `the object ids are final`() {
        assertEquals("launch_app", EntityObjectIds.LAUNCH_APP)
        assertEquals("remote_install", EntityObjectIds.REMOTE_INSTALL)
    }

    @Test
    fun `the entities are the select and the sensor, with different keys`() {
        val entities = EntityCatalog(FakeBackend(listOf(alpha, beta), true)).build().entities
        assertEquals(listOf("launch_app", "remote_install"), entities.map { it.objectId })
        assertEquals(listOf("Launch app", "Remote install"), entities.map { it.name })
        assertEquals(listOf(EntityCategory.NONE, EntityCategory.DIAGNOSTIC), entities.map { it.category })
        assertEquals(entities.size, entities.map { it.key }.toSet().size)
    }

    @Test
    fun `the select is left out when there are no apps`() {
        val built = EntityCatalog(FakeBackend(emptyList(), true)).build()
        assertEquals(listOf("remote_install"), built.entities.map { it.objectId })
        assertFalse(built.appListCut)
    }

    @Test
    fun `the sensor follows the Remote install setting`() {
        val backend = FakeBackend(listOf(alpha), false)
        val sensor = EntityCatalog(backend).build().entities.first { it.objectId == "remote_install" }
        assertEquals(BinarySensorStateResponse(sensor.key, false), sensor.state())
        backend.remoteInstall = true
        assertEquals(BinarySensorStateResponse(sensor.key, true), sensor.state())
    }

    @Test
    fun `the select has no state the API can give, so it is always missing`() {
        val select = EntityCatalog(FakeBackend(listOf(alpha))).build().entities.first { it.objectId == "launch_app" }
        assertEquals(SelectStateResponse(select.key, "", missingState = true), select.state())
    }

    @Test
    fun `a command for an option launches its package through the backend`() {
        val backend = FakeBackend(listOf(alpha, beta))
        val select = EntityCatalog(backend).build().entities.first { it.objectId == "launch_app" }
        assertEquals(CommandOutcome.DONE, select.command(SelectCommandRequest(select.key, "Beta")))
        assertEquals(listOf("com.example.beta"), backend.launched.toList())
    }

    @Test
    fun `a command for an option that is not listed, or for another key, is ignored`() {
        val backend = FakeBackend(listOf(alpha, beta))
        val select = EntityCatalog(backend).build().entities.first { it.objectId == "launch_app" }
        assertEquals(CommandOutcome.IGNORED, select.command(SelectCommandRequest(select.key, "Gamma")))
        assertEquals(CommandOutcome.IGNORED, select.command(SelectCommandRequest(select.key, "")))
        assertEquals(CommandOutcome.IGNORED, select.command(SelectCommandRequest(select.key, "com.example.beta")))
        assertEquals(CommandOutcome.IGNORED, select.command(SelectCommandRequest(select.key + 1, "Beta")))
        assertTrue(backend.launched.isEmpty())
    }

    @Test
    fun `a launch that cannot run is reported, not queued`() {
        val backend = FakeBackend(listOf(alpha))
        val select = EntityCatalog(backend).build().entities.first { it.objectId == "launch_app" }
        backend.launchResult = ActionResult.NotFound
        assertEquals(CommandOutcome.NOT_FOUND, select.command(SelectCommandRequest(select.key, "Alpha")))
        backend.launchResult = ActionResult.Failed
        assertEquals(CommandOutcome.FAILED, select.command(SelectCommandRequest(select.key, "Alpha")))
        backend.launchResult = ActionResult.ProbablyBlocked
        assertEquals(CommandOutcome.FAILED, select.command(SelectCommandRequest(select.key, "Alpha")))
        assertEquals(3, backend.launched.size)
    }

    @Test
    fun `the sensor takes no command`() {
        val sensor = EntityCatalog(FakeBackend(listOf(alpha))).build().entities.first { it.objectId == "remote_install" }
        assertEquals(CommandOutcome.IGNORED, sensor.command(SelectCommandRequest(sensor.key, "Alpha")))
    }

    @Test
    fun `the options are the app names, in order`() {
        val built = AppOptions.build(listOf(alpha, beta))
        assertEquals(listOf("Alpha", "Beta"), built.options)
        assertEquals(mapOf("Alpha" to "com.example.alpha", "Beta" to "com.example.beta"), built.packages)
        assertFalse(built.cut)
    }

    @Test
    fun `two apps with the same name get the package name in the option`() {
        val built = AppOptions.build(listOf(AppInfo("Same", "a.one"), AppInfo("Same", "b.two"), alpha))
        assertEquals(listOf("Same (a.one)", "Same (b.two)", "Alpha"), built.options)
        assertEquals("b.two", built.packages["Same (b.two)"])
    }

    @Test
    fun `an empty name or a name that is too long falls back to the package name`() {
        val built = AppOptions.build(listOf(AppInfo("", "x.y"), AppInfo("n".repeat(300), "a.b")))
        assertEquals(listOf("x.y", "a.b"), built.options)
    }

    @Test
    fun `an app that cannot be given a unique option is left out`() {
        val built = AppOptions.build(listOf(AppInfo("", "x.y"), AppInfo("x.y", "other.pkg")))
        assertEquals(listOf("x.y", "x.y (other.pkg)"), built.options)
        val none = AppOptions.build(listOf(AppInfo("", "p".repeat(300))))
        assertTrue(none.options.isEmpty())
    }

    @Test
    fun `every option is unique even when a name looks like a disambiguated one`() {
        val built = AppOptions.build(
            listOf(AppInfo("Foo (b.two)", "a.one"), AppInfo("Foo", "b.two"), AppInfo("Foo", "c.three"))
        )
        assertEquals(listOf("Foo (b.two)", "b.two", "Foo (c.three)"), built.options)
        assertEquals(built.options.size, built.options.toSet().size)
    }

    @Test
    fun `a very large list is cut to fit one frame`() {
        val apps = (0 until 2000).map { AppInfo("App$it".padEnd(50, 'x'), "com.example.app$it") }
        val built = AppOptions.build(apps)
        assertTrue(built.cut)
        assertTrue(built.options.size in 1 until apps.size)
        assertTrue(built.options.sumOf { utf8Size(it) + 3 } <= AppOptions.MAX_OPTIONS_BYTES)
        assertEquals(apps.take(built.options.size).map { it.name }, built.options)
        val frame = EntityCatalog(FakeBackend(apps)).build()
        assertTrue(frame.appListCut)
        assertTrue(frame.entities.first().info().encode().size < 32768)
    }
}
