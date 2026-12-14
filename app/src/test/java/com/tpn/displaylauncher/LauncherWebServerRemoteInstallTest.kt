package com.tpn.displaylauncher

import com.google.gson.Gson
import com.google.gson.JsonObject
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.SecureRandom

/** The Remote install route of the web server (CP10 of #38) and the body parser behind it. */
class LauncherWebServerRemoteInstallTest {

    private class FakeSession(
        private val method: Method,
        private val uri: String,
        headers: Map<String, String> = emptyMap(),
        body: String = "",
        private val remote: String = "192.168.1.50",
        host: String? = "192.168.1.20:9091",
    ) : IHTTPSession {
        private val headerMap = HashMap<String, String>().apply {
            if (host != null) put("host", host)
            headers.forEach { (k, v) -> put(k.lowercase(), v) }
        }
        private val stream = ByteArrayInputStream(body.toByteArray())
        override fun execute() {}
        override fun getCookies(): NanoHTTPD.CookieHandler? = null
        override fun getHeaders(): Map<String, String> = headerMap
        override fun getInputStream(): InputStream = stream
        override fun getMethod(): Method = method
        @Deprecated("") override fun getParms(): Map<String, String> = emptyMap()
        override fun getParameters(): Map<String, List<String>> = emptyMap()
        override fun getQueryParameterString(): String? = null
        override fun getUri(): String = uri
        override fun parseBody(files: MutableMap<String, String>) {}
        override fun getRemoteIpAddress(): String = remote
        override fun getRemoteHostName(): String = remote
    }

    private val gson = Gson()
    private lateinit var tmp: File
    private lateinit var launcher: LauncherWebServerTest.FakeLauncher
    private lateinit var access: AccessControl
    private lateinit var code: String
    private lateinit var server: LauncherWebServer

    /** What the device has as its Remote install setting, and every change the route asked for. */
    private var ops = false
    private val changes = mutableListOf<Boolean>()

    private val route = "/api/remote-install"
    private val turnOn = "{\"enabled\":true}"
    private val turnOff = "{\"enabled\":false}"

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("dl-remote-install-test").toFile()
        launcher = LauncherWebServerTest.FakeLauncher(File(tmp, "apk"))
        access = AccessControl(AccessControlTest.MapStore(), { 5_000_000L }, SecureRandom())
        code = access.getOrCreateCode()
        server = newServer(withSetter = true)
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun newServer(withSetter: Boolean): LauncherWebServer {
        val setter: (Boolean) -> Unit = { value ->
            changes += value
            ops = value
        }
        return LauncherWebServer(
            9091, launcher, access, { ops }, { path -> "asset:$path" }, File(tmp, "http-tmp"),
            allowedHosts = { listOf("192.168.1.20", "127.0.0.1", "localhost") },
            changePackageOps = if (withSetter) setter else null,
        )
    }

    private fun withCode(c: String = code) = mapOf("x-access-code" to c)

    private fun wrongCode() = if (code == "000000") "111111" else "000000"

    private fun get(uri: String, headers: Map<String, String> = emptyMap(), srv: LauncherWebServer = server) =
        srv.serve(FakeSession(Method.GET, uri, headers))

    private fun post(uri: String, payload: String, headers: Map<String, String> = emptyMap(), srv: LauncherWebServer = server) =
        srv.serve(
            FakeSession(Method.POST, uri, mapOf("content-length" to payload.toByteArray().size.toString()) + headers, payload)
        )

    private fun body(response: Response): String {
        val out = ByteArrayOutputStream()
        response.data?.copyTo(out)
        return out.toString("UTF-8")
    }

    private fun json(response: Response): JsonObject = gson.fromJson(body(response), JsonObject::class.java)

    // ---- Access ---------------------------------------------------------------------------

    @Test
    fun theRouteNeedsTheCode() {
        assertEquals(Response.Status.UNAUTHORIZED, post(route, turnOn).status)
        assertEquals(Response.Status.UNAUTHORIZED, post(route, turnOn, withCode(wrongCode())).status)
        assertTrue("nothing may change without a code: $changes", changes.isEmpty())
        assertFalse(ops)
        assertEquals(Response.Status.OK, post(route, turnOn, withCode()).status)
    }

    @Test
    fun aSessionCookieWorksToo() {
        val login = post("/api/login", "{\"code\":\"$code\"}", mapOf("content-type" to "application/json"))
        val token = login.getHeader("Set-Cookie").substringAfter("dl_session=").substringBefore(";")
        assertEquals(Response.Status.OK, post(route, turnOn, mapOf("cookie" to "dl_session=$token")).status)
        assertTrue(ops)
    }

    @Test
    fun aCrossOriginPostIsRefusedAndChangesNothing() {
        val evil = withCode() + mapOf("origin" to "http://evil.example")
        assertEquals(Response.Status.FORBIDDEN, post(route, turnOn, evil).status)
        assertTrue(changes.isEmpty())
        assertFalse(ops)
        val same = withCode() + mapOf("origin" to "http://192.168.1.20:9091")
        assertEquals(Response.Status.OK, post(route, turnOn, same).status)
        assertTrue(ops)
    }

    @Test
    fun aGetGets405WithAllowPost() {
        val response = get(route, withCode())
        assertEquals(Response.Status.METHOD_NOT_ALLOWED, response.status)
        assertEquals("POST", response.getHeader("Allow"))
        assertTrue(changes.isEmpty())
    }

    // ---- The change -----------------------------------------------------------------------

    @Test
    fun turningItOnAndOffChangesTheSettingAndAnswersWithIt() {
        val on = json(post(route, turnOn, withCode()))
        assertTrue(on.get("success").asBoolean)
        assertEquals("Remote install turned on", on.get("message").asString)
        assertTrue(on.get("remotePackageOps").asBoolean)
        assertEquals(setOf("success", "message", "remotePackageOps"), on.keySet())
        assertTrue(json(get("/api/settings", withCode())).get("remotePackageOps").asBoolean)

        val off = json(post(route, turnOff, withCode()))
        assertEquals("Remote install turned off", off.get("message").asString)
        assertFalse(off.get("remotePackageOps").asBoolean)
        assertFalse(json(get("/api/settings", withCode())).get("remotePackageOps").asBoolean)
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun theSettingGatesTheUninstallRouteAsBefore() {
        val uninstall = "{\"packageName\":\"a.b\"}"
        assertEquals(Response.Status.FORBIDDEN, post("/api/uninstall", uninstall, withCode()).status)
        assertEquals(Response.Status.OK, post(route, turnOn, withCode()).status)
        assertEquals(Response.Status.ACCEPTED, post("/api/uninstall", uninstall, withCode()).status)
        assertEquals(Response.Status.OK, post(route, turnOff, withCode()).status)
        assertEquals(Response.Status.FORBIDDEN, post("/api/uninstall", uninstall, withCode()).status)
    }

    @Test
    fun anInvalidBodyIsRefusedAndChangesNothing() {
        val bad = listOf(
            "", "{not json", "[true]", "{}", "{\"enabled\":\"true\"}", "{\"enabled\":1}",
            "{\"enabled\":null}", "{\"enabled\":[true]}", "{\"on\":true}",
        )
        for (payload in bad) {
            val response = post(route, payload, withCode())
            assertEquals(payload, Response.Status.BAD_REQUEST, response.status)
            assertFalse(payload, json(response).get("success").asBoolean)
        }
        assertTrue("a refused body changes nothing: $changes", changes.isEmpty())
        assertFalse(ops)
    }

    @Test
    fun withoutASetterTheRouteAnswers503AndChangesNothing() {
        val bare = newServer(withSetter = false)
        val response = post(route, turnOn, withCode(), bare)
        assertEquals(Response.Status.SERVICE_UNAVAILABLE, response.status)
        assertFalse(json(response).get("success").asBoolean)
        assertTrue(changes.isEmpty())
        assertFalse(ops)
    }

    @Test
    fun theAnswerNeverHoldsTheCode() {
        val responses = listOf(
            post(route, turnOn, withCode()),
            post(route, "{oops", withCode()),
            post(route, turnOff, withCode()),
        )
        responses.forEach { assertFalse(body(it).contains(code)) }
    }

    // ---- The body parser ------------------------------------------------------------------

    @Test
    fun theParserAcceptsOnlyTrueAndFalse() {
        assertEquals(ParseResult.Ok(RemoteInstallRequest(true)), ApiRequests.remoteInstall("{\"enabled\":true}"))
        assertEquals(ParseResult.Ok(RemoteInstallRequest(false)), ApiRequests.remoteInstall("{\"enabled\":false}"))
        assertEquals(
            ParseResult.Ok(RemoteInstallRequest(true)),
            ApiRequests.remoteInstall("{\"enabled\":true,\"other\":5}")
        )
        assertEquals(ParseResult.Invalid(ApiRequests.INVALID_JSON), ApiRequests.remoteInstall(null))
        assertEquals(ParseResult.Invalid(ApiRequests.INVALID_JSON), ApiRequests.remoteInstall("{oops"))
        for (payload in listOf("{}", "{\"enabled\":\"true\"}", "{\"enabled\":0}", "{\"enabled\":null}", "{\"enabled\":{}}")) {
            assertEquals(payload, ParseResult.Invalid(ApiRequests.ENABLED_REQUIRED), ApiRequests.remoteInstall(payload))
        }
    }
}
