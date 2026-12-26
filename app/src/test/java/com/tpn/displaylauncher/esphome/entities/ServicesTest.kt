package com.tpn.displaylauncher.esphome.entities

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.ApiRequests
import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.ParseResult
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceArgument
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceRequest
import com.tpn.displaylauncher.esphome.protocol.ServiceArgType
import com.tpn.displaylauncher.esphome.protocol.SupportsResponseType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServicesTest {
    private val backend = FakeBackend(listOf(AppInfo("Alpha", "com.example.alpha")), true)
    private val service = LauncherServices.build(backend).single()

    private fun call(vararg values: ExecuteServiceArgument, key: Int = service.key) =
        ExecuteServiceRequest(key, values.toList())

    private fun text(value: String) = ExecuteServiceArgument(stringValue = value)

    @Test
    fun `the only service is launch_app with one text argument`() {
        assertEquals("launch_app", service.name)
        assertEquals(listOf("package_name"), service.args.map { it.name })
        assertEquals(listOf(ServiceArgType.STRING), service.args.map { it.type })
        assertFalse(service.args[0].optional)
        assertEquals(SupportsResponseType.NONE, service.info().supportsResponse)
        assertEquals("launch_app", ServiceNames.LAUNCH_APP)
        assertEquals("package_name", ServiceNames.PACKAGE_NAME)
    }

    @Test
    fun `the intent, uninstall and install services are not offered`() {
        val names = LauncherServices.build(backend).map { it.name }
        assertEquals(listOf("launch_app"), names)
    }

    @Test
    fun `the key is the hash of service dot and the name, so it never meets the select key`() {
        assertEquals(EntityKeys.forObjectId("service.launch_app"), service.key)
        assertEquals(service.key, ServiceKeys.forName("launch_app"))
        assertTrue(service.key != EntityKeys.forObjectId("launch_app"))
    }

    @Test
    fun `no entity key and no service key is shared`() {
        val entities = EntityCatalog(backend).build().entities
        val keys = entities.map { it.key } + LauncherServices.build(backend).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(3, keys.size)
    }

    @Test
    fun `a call with a package name launches it`() {
        assertEquals(ServiceOutcome.DONE, service.execute(call(text("com.example.alpha"))))
        assertEquals(listOf("com.example.alpha"), backend.launched.toList())
    }

    @Test
    fun `a package that is not in the select list can still be launched, as the route does`() {
        assertEquals(ServiceOutcome.DONE, service.execute(call(text("com.other.app"))))
        assertEquals(listOf("com.other.app"), backend.launched.toList())
    }

    @Test
    fun `a missing, empty or non text name is refused with no side effect`() {
        assertEquals(ServiceOutcome.REFUSED, service.execute(call()))
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(ExecuteServiceArgument())))
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(text(""))))
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(ExecuteServiceArgument(boolValue = true))))
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(ExecuteServiceArgument(intValue = 5))))
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(ExecuteServiceArgument(floatValue = 1.5f))))
        assertTrue(backend.launched.isEmpty())
    }

    @Test
    fun `a call with more values than the listing, or for another key, is refused`() {
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(text("a.b"), text("c.d"))))
        assertEquals(ServiceOutcome.REFUSED, service.execute(call(text("a.b"), key = service.key + 1)))
        assertEquals(
            ServiceOutcome.REFUSED,
            service.execute(call(text("a.b"), key = EntityKeys.forObjectId("launch_app")))
        )
        assertTrue(backend.launched.isEmpty())
    }

    @Test
    fun `the service refuses exactly the names the launch route refuses`() {
        for (name in listOf("", "a", "a.b", " ", "com.example.alpha")) {
            val routeRefuses = ApiRequests.checkPackageName(name) is ParseResult.Invalid
            val serviceRefuses = service.execute(call(text(name))) == ServiceOutcome.REFUSED
            assertEquals("name '$name'", routeRefuses, serviceRefuses)
        }
    }

    @Test
    fun `a launch that cannot run is reported, not queued`() {
        backend.launchResult = ActionResult.NotFound
        assertEquals(ServiceOutcome.NOT_FOUND, service.execute(call(text("no.such.app"))))
        backend.launchResult = ActionResult.Failed
        assertEquals(ServiceOutcome.FAILED, service.execute(call(text("no.such.app"))))
        backend.launchResult = ActionResult.ProbablyBlocked
        assertEquals(ServiceOutcome.FAILED, service.execute(call(text("no.such.app"))))
        assertEquals(3, backend.launched.size)
    }

    @Test
    fun `the listing carries the name, the key, the argument and no response`() {
        val info = service.info()
        assertEquals("launch_app", info.name)
        assertEquals(service.key, info.key)
        assertEquals(1, info.args.size)
        assertEquals("package_name", info.args[0].name)
        assertTrue(info.description.isNotEmpty())
    }
}
