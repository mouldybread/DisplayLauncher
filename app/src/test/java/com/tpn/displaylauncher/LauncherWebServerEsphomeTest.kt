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

/** The four ESPHome routes of the web server (CP8 of #38) and the body of the settings route. */
class LauncherWebServerEsphomeTest {

    class FakeControl : EsphomeControl {
        val calls = mutableListOf<String>()
        var enabled = false
        var running = false
        var clients = 2
        var key = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA="
        var nextKey = "ZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXphYmNkZWZnaGk="

        private fun snapshot() = EsphomeStatus(enabled, running, "display-launcher-1a2b", 6053, clients)

        override fun status(): EsphomeStatus {
            calls += "status"
            return snapshot()
        }

        override fun setEnabled(enabled: Boolean): EsphomeStatus {
            calls += "enable:$enabled"
            this.enabled = enabled
            running = enabled
            return snapshot()
        }

        override fun key(): String {
            calls += "key"
            return key
        }

        override fun regenerateKey(): KeyChange {
            calls += "regenerate"
            key = nextKey
            return KeyChange(key, clients)
        }
    }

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
    private lateinit var access: AccessControl
    private lateinit var code: String
    private val control = FakeControl()
    private lateinit var server: LauncherWebServer

    private val getRoutes = listOf("/api/esphome/status", "/api/esphome/key")
    private val postRoutes = listOf("/api/esphome/settings", "/api/esphome/regenerate-key")

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("dl-esphome-test").toFile()
        access = AccessControl(AccessControlTest.MapStore(), { 5_000_000L }, SecureRandom())
        code = access.getOrCreateCode()
        server = newServer(control)
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun newServer(esphome: EsphomeControl?) = LauncherWebServer(
        9091, LauncherWebServerTest.FakeLauncher(File(tmp, "apk")), access, { false }, { path -> "asset:$path" },
        File(tmp, "http-tmp"),
        allowedHosts = { listOf("192.168.1.20", "127.0.0.1", "localhost") },
        esphome = esphome,
    )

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
    fun everyEsphomeRouteNeedsTheCode() {
        for (uri in getRoutes) {
            assertEquals(uri, Response.Status.UNAUTHORIZED, get(uri).status)
            assertEquals(uri, Response.Status.UNAUTHORIZED, get(uri, withCode(wrongCode())).status)
        }
        for (uri in postRoutes) {
            assertEquals(uri, Response.Status.UNAUTHORIZED, post(uri, "{\"enabled\":true}").status)
            assertEquals(uri, Response.Status.UNAUTHORIZED, post(uri, "{\"enabled\":true}", withCode(wrongCode())).status)
        }
        assertTrue("nothing may reach the control without a code: ${control.calls}", control.calls.isEmpty())
        for (uri in getRoutes) assertEquals(uri, Response.Status.OK, get(uri, withCode()).status)
        for (uri in postRoutes) assertEquals(uri, Response.Status.OK, post(uri, "{\"enabled\":true}", withCode()).status)
    }

    @Test
    fun aSessionCookieWorksToo() {
        val login = post("/api/login", "{\"code\":\"$code\"}", mapOf("content-type" to "application/json"))
        val token = login.getHeader("Set-Cookie").substringAfter("dl_session=").substringBefore(";")
        val cookie = mapOf("cookie" to "dl_session=$token")
        assertEquals(Response.Status.OK, get("/api/esphome/status", cookie).status)
        assertEquals(Response.Status.OK, get("/api/esphome/key", cookie).status)
    }

    @Test
    fun aCrossOriginPostIsRefusedAndDoesNothing() {
        val evil = withCode() + mapOf("origin" to "http://evil.example")
        assertEquals(Response.Status.FORBIDDEN, post("/api/esphome/settings", "{\"enabled\":true}", evil).status)
        assertEquals(Response.Status.FORBIDDEN, post("/api/esphome/regenerate-key", "", evil).status)
        assertTrue(control.calls.isEmpty())
        val same = withCode() + mapOf("origin" to "http://192.168.1.20:9091")
        assertEquals(Response.Status.OK, post("/api/esphome/regenerate-key", "", same).status)
    }

    @Test
    fun aKnownPathWithTheWrongMethodGets405WithAllow() {
        for (uri in getRoutes) {
            val response = post(uri, "", withCode())
            assertEquals(uri, Response.Status.METHOD_NOT_ALLOWED, response.status)
            assertEquals(uri, "GET, HEAD", response.getHeader("Allow"))
        }
        for (uri in postRoutes) {
            val response = get(uri, withCode())
            assertEquals(uri, Response.Status.METHOD_NOT_ALLOWED, response.status)
            assertEquals(uri, "POST", response.getHeader("Allow"))
        }
        assertTrue(control.calls.isEmpty())
    }

    // ---- Status, settings -----------------------------------------------------------------

    @Test
    fun statusHasExactlyTheFiveFieldsAndNeverAKey() {
        control.enabled = true
        control.running = true
        val response = get("/api/esphome/status", withCode())
        assertEquals(Response.Status.OK, response.status)
        val fields = json(response)
        assertEquals(setOf("enabled", "running", "name", "port", "clients"), fields.keySet())
        assertTrue(fields.get("enabled").asBoolean)
        assertTrue(fields.get("running").asBoolean)
        assertEquals("display-launcher-1a2b", fields.get("name").asString)
        assertEquals(6053, fields.get("port").asInt)
        assertEquals(2, fields.get("clients").asInt)
    }

    @Test
    fun settingsTurnsItOnAndOffAndAnswersWithTheNewStatus() {
        val on = json(post("/api/esphome/settings", "{\"enabled\":true}", withCode()))
        assertTrue(on.get("success").asBoolean)
        assertEquals("ESPHome turned on", on.get("message").asString)
        assertTrue(on.get("enabled").asBoolean)
        assertTrue(on.get("running").asBoolean)
        assertEquals(6053, on.get("port").asInt)

        val off = json(post("/api/esphome/settings", "{\"enabled\":false}", withCode()))
        assertEquals("ESPHome turned off", off.get("message").asString)
        assertFalse(off.get("enabled").asBoolean)
        assertFalse(off.get("running").asBoolean)
        assertEquals(listOf("enable:true", "enable:false"), control.calls)
    }

    @Test
    fun settingsRefusesABodyThatIsNotExactlyAnEnabledSwitch() {
        val bad = listOf(
            "", "{not json", "[true]", "{}", "{\"enabled\":\"true\"}", "{\"enabled\":1}",
            "{\"enabled\":null}", "{\"enabled\":[true]}", "{\"on\":true}",
        )
        for (payload in bad) {
            val response = post("/api/esphome/settings", payload, withCode())
            assertEquals(payload, Response.Status.BAD_REQUEST, response.status)
            assertFalse(payload, json(response).get("success").asBoolean)
        }
        assertTrue("a refused body changes nothing: ${control.calls}", control.calls.isEmpty())
    }

    // ---- The key --------------------------------------------------------------------------

    @Test
    fun theKeyRouteReturnsTheKeyAndIsNotCached() {
        val response = get("/api/esphome/key", withCode())
        assertEquals(Response.Status.OK, response.status)
        assertEquals(setOf("key"), json(response).keySet())
        assertEquals(control.key, json(get("/api/esphome/key", withCode())).get("key").asString)
        assertEquals("no-store", response.getHeader("Cache-Control"))
        assertEquals("same-origin", response.getHeader("Cross-Origin-Resource-Policy"))
    }

    @Test
    fun regenerateReturnsTheNewKeyAndHowManyClientsWereClosed() {
        val old = control.key
        val response = post("/api/esphome/regenerate-key", "", withCode())
        assertEquals(Response.Status.OK, response.status)
        val fields = json(response)
        assertEquals(setOf("success", "message", "key", "disconnected"), fields.keySet())
        assertTrue(fields.get("success").asBoolean)
        assertEquals(control.nextKey, fields.get("key").asString)
        assertEquals(2, fields.get("disconnected").asInt)
        assertEquals(listOf("regenerate"), control.calls)
        assertFalse("the message must not hold a key", fields.get("message").asString.contains(old))
        assertFalse(fields.get("message").asString.contains(control.nextKey))
    }

    @Test
    fun onlyTheKeyAndRegenerateAnswersCarryAKey() {
        val others = listOf(
            get("/api/esphome/status", withCode()),
            post("/api/esphome/settings", "{\"enabled\":true}", withCode()),
            post("/api/esphome/settings", "{\"enabled\":\"x\"}", withCode()),
            get("/api/esphome/status"),
            get("/api/settings", withCode()),
            get("/api/apps", withCode()),
        )
        for (response in others) {
            val text = body(response)
            assertFalse(text, text.contains(control.key))
            assertFalse(text, text.contains(control.nextKey))
        }
    }

    @Test
    fun theKeyChangeNeverPrintsItsKey() {
        val change = KeyChange("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=", 3)
        assertFalse(change.toString().contains(change.key))
        assertTrue(change.toString().contains("3"))
    }

    // ---- No control -----------------------------------------------------------------------

    @Test
    fun withoutAControlEveryEsphomeRouteAnswers503() {
        val bare = newServer(null)
        for (uri in getRoutes) {
            val response = get(uri, withCode(), bare)
            assertEquals(uri, Response.Status.SERVICE_UNAVAILABLE, response.status)
            assertFalse(json(response).get("success").asBoolean)
        }
        for (uri in postRoutes) {
            assertEquals(uri, Response.Status.SERVICE_UNAVAILABLE, post(uri, "{\"enabled\":true}", withCode(), bare).status)
        }
    }

    // ---- The body parser ------------------------------------------------------------------

    @Test
    fun theSettingsParserAcceptsOnlyTrueAndFalse() {
        assertEquals(ParseResult.Ok(EsphomeSettingsRequest(true)), ApiRequests.esphomeSettings("{\"enabled\":true}"))
        assertEquals(ParseResult.Ok(EsphomeSettingsRequest(false)), ApiRequests.esphomeSettings("{\"enabled\":false}"))
        assertEquals(
            ParseResult.Ok(EsphomeSettingsRequest(true)),
            ApiRequests.esphomeSettings("{\"enabled\":true,\"other\":5}")
        )
        assertEquals(ParseResult.Invalid(ApiRequests.INVALID_JSON), ApiRequests.esphomeSettings(null))
        assertEquals(ParseResult.Invalid(ApiRequests.INVALID_JSON), ApiRequests.esphomeSettings("{oops"))
        for (payload in listOf("{}", "{\"enabled\":\"true\"}", "{\"enabled\":0}", "{\"enabled\":null}", "{\"enabled\":{}}")) {
            assertEquals(payload, ParseResult.Invalid(ApiRequests.ENABLED_REQUIRED), ApiRequests.esphomeSettings(payload))
        }
    }
}
