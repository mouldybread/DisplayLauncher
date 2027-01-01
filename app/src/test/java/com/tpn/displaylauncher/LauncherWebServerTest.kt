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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.SecureRandom

class LauncherWebServerTest {

    data class IntentCall(val packageName: String, val action: String?, val data: String?, val extras: Map<String, Any>?)

    class FakeLauncher(override val apkDir: File) : LauncherActions {
        val calls = mutableListOf<String>()
        val intents = mutableListOf<IntentCall>()
        val installed = mutableListOf<File>()
        var launchResult: ActionResult = ActionResult.Done
        var intentResult: ActionResult = ActionResult.Done
        var uninstallResult: ActionResult = ActionResult.ConfirmationRequested
        var installResult: ActionResult = ActionResult.ConfirmationRequested
        override fun getInstalledApps() = listOf(AppInfo("Kodi", "org.xbmc.kodi"))
        override fun launchApp(packageName: String): ActionResult { calls += "launch:$packageName"; return launchResult }
        override fun launchAppWithIntent(packageName: String, action: String?, data: String?, extras: Map<String, Any>?): ActionResult {
            calls += "intent:$packageName:$action"
            intents += IntentCall(packageName, action, data, extras)
            return intentResult
        }
        override fun uninstallApp(packageName: String): ActionResult { calls += "uninstall:$packageName"; return uninstallResult }
        override fun installApkFromFile(apkFile: File): ActionResult { calls += "install"; installed += apkFile; return installResult }
        override fun installerPackages() = setOf("com.vendor.installer")
        override fun cleanupOldApks() {}
    }

    /** Records whether anything read the body. */
    class TrackingStream(bytes: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        var touched = false
        override fun read(): Int { touched = true; return inner.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int { touched = true; return inner.read(b, off, len) }
    }

    inner class FakeSession(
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
        val stream = TrackingStream(body.toByteArray())
        var parsed = false
        override fun execute() {}
        override fun getCookies(): NanoHTTPD.CookieHandler? = null
        override fun getHeaders(): Map<String, String> = headerMap
        override fun getInputStream(): InputStream = stream
        override fun getMethod(): Method = method
        @Deprecated("") override fun getParms(): Map<String, String> = emptyMap()
        override fun getParameters(): Map<String, List<String>> = emptyMap()
        override fun getQueryParameterString(): String? = null
        override fun getUri(): String = uri
        override fun parseBody(files: MutableMap<String, String>) { parsed = true }
        override fun getRemoteIpAddress(): String = remote
        override fun getRemoteHostName(): String = remote
    }

    private val gson = Gson()
    private lateinit var tmp: File
    private lateinit var launcher: FakeLauncher
    private lateinit var access: AccessControl
    private lateinit var code: String
    private var packageOps = false
    private var now = 5_000_000L
    private lateinit var server: LauncherWebServer
    private var live: LauncherWebServer? = null

    private val protectedGets = listOf("/api/apps", "/api/settings", "/app.js")
    private val protectedPosts = listOf("/api/launch", "/api/launch-intent", "/api/uninstall", "/api/upload-apk", "/api/logout")

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("dl-test").toFile()
        launcher = FakeLauncher(File(tmp, "apk"))
        access = AccessControl(AccessControlTest.MapStore(), { now }, SecureRandom())
        code = access.getOrCreateCode()
        server = newServer(9091)
    }

    @After
    fun tearDown() {
        live?.stop()
        tmp.deleteRecursively()
    }

    private fun newServer(port: Int) = LauncherWebServer(
        port, launcher, access, { packageOps }, { path -> "asset:$path" }, File(tmp, "http-tmp"),
        allowedHosts = { listOf("192.168.1.20", "127.0.0.1", "localhost") },
    )

    private fun wrongCode() = if (code == "000000") "111111" else "000000"

    private fun body(response: Response): String {
        val out = ByteArrayOutputStream()
        response.data?.copyTo(out)
        return out.toString("UTF-8")
    }

    private fun json(response: Response): JsonObject = gson.fromJson(body(response), JsonObject::class.java)

    private fun post(uri: String, payload: String, headers: Map<String, String> = emptyMap(), remote: String = "192.168.1.50") =
        FakeSession(Method.POST, uri, mapOf("content-length" to payload.toByteArray().size.toString()) + headers, payload, remote)

    private fun withCode(c: String = code) = mapOf("x-access-code" to c)

    private fun login(): String {
        val response = server.serve(post("/api/login", "{\"code\":\"$code\"}", mapOf("content-type" to "application/json")))
        assertEquals(Response.Status.OK, response.status)
        val cookie = response.getHeader("Set-Cookie")
        return cookie.substringAfter("dl_session=").substringBefore(";")
    }

    // ---- Authentication on every protected route ------------------------------------------

    @Test
    fun everyProtectedRouteNeedsAuth() {
        val token = login()
        for (uri in protectedGets) {
            assertEquals(uri, Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, uri)).status)
            assertEquals(uri, Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, uri, withCode(wrongCode()), remote = "10.9.9.9")).status)
            assertEquals(uri, Response.Status.OK, server.serve(FakeSession(Method.GET, uri, withCode())).status)
            assertEquals(uri, Response.Status.OK, server.serve(FakeSession(Method.GET, uri, mapOf("cookie" to "x=1; dl_session=$token"))).status)
        }
        for (uri in protectedPosts) {
            val missing = server.serve(post(uri, "{}"))
            assertEquals(uri, Response.Status.UNAUTHORIZED, missing.status)
            assertEquals(uri, Response.Status.UNAUTHORIZED, server.serve(post(uri, "{}", withCode(wrongCode()), remote = "10.9.9.8")).status)
            assertEquals(uri, Response.Status.UNAUTHORIZED, server.serve(post(uri, "{}", mapOf("cookie" to "dl_session=forged"))).status)
            // adb-auto-enable's cookie name is not accepted.
            assertEquals(uri, Response.Status.UNAUTHORIZED, server.serve(post(uri, "{}", mapOf("cookie" to "adb_session=$token"))).status)
        }
        assertTrue(launcher.calls.isEmpty())
    }

    @Test
    fun unknownPathsAreProtectedToo() {
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/whatever")).status)
        assertEquals(Response.Status.NOT_FOUND, server.serve(FakeSession(Method.GET, "/api/whatever", withCode())).status)
    }

    @Test
    fun headerAndCookieBothWorkForAPost() {
        val token = login()
        assertEquals(true, json(server.serve(post("/api/launch", "{\"packageName\":\"a.b\"}", withCode()))).get("success").asBoolean)
        assertEquals(true, json(server.serve(post("/api/launch", "{\"packageName\":\"c.d\"}", mapOf("cookie" to "dl_session=$token")))).get("success").asBoolean)
        assertEquals(listOf("launch:a.b", "launch:c.d"), launcher.calls)
    }

    @Test
    fun rootShowsLoginPageWithoutAuthAndAppWithIt() {
        assertEquals("asset:web/login.html", body(server.serve(FakeSession(Method.GET, "/"))))
        assertEquals("asset:web/index.html", body(server.serve(FakeSession(Method.GET, "/", withCode()))))
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/", withCode(wrongCode()))).status)
    }

    @Test
    fun publicRoutes() {
        val health = server.serve(FakeSession(Method.GET, "/api/health"))
        assertEquals(Response.Status.OK, health.status)
        assertTrue(json(health).get("success").asBoolean)
        for (path in listOf("/login.js", "/session.js", "/style.css")) {
            assertEquals(path, Response.Status.OK, server.serve(FakeSession(Method.GET, path)).status)
        }
    }

    @Test
    fun rotatedCodeIsRefusedAndRevokesSessions() {
        val token = login()
        val old = code
        code = access.regenerateCode()
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/apps", withCode(old))).status)
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/apps", mapOf("cookie" to "dl_session=$token"))).status)
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", withCode())).status)
    }

    // ---- Login, cookie, logout -----------------------------------------------------------

    @Test
    fun loginSetsAStrictHttpOnlyCookieAndAFreshTokenEachTime() {
        val response = server.serve(post("/api/login", "code=$code", mapOf("content-type" to "application/x-www-form-urlencoded")))
        assertEquals(Response.Status.OK, response.status)
        val cookie = response.getHeader("Set-Cookie")
        assertTrue(cookie, cookie.matches(Regex("dl_session=[0-9a-f]{64}; Max-Age=31536000; Path=/; HttpOnly; SameSite=Strict")))
        assertFalse(body(response).contains(code))
        val first = cookie.substringAfter("=").substringBefore(";")
        assertTrue(first != login())
    }

    @Test
    fun wrongLoginIs401WithNoCookie() {
        val response = server.serve(post("/api/login", "{\"code\":\"${wrongCode()}\"}", mapOf("content-type" to "application/json")))
        assertEquals(Response.Status.UNAUTHORIZED, response.status)
        assertNull(response.getHeader("Set-Cookie"))
    }

    @Test
    fun logoutRevokesTheSessionAndClearsTheCookie() {
        val token = login()
        val response = server.serve(post("/api/logout", "", mapOf("cookie" to "dl_session=$token")))
        assertEquals(Response.Status.OK, response.status)
        assertTrue(response.getHeader("Set-Cookie").startsWith("dl_session=; Max-Age=0;"))
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/apps", mapOf("cookie" to "dl_session=$token"))).status)
    }

    // ---- Rate limiting -------------------------------------------------------------------

    @Test
    fun lockoutGives429WithRetryAfterAndExpires() {
        repeat(5) { server.serve(FakeSession(Method.GET, "/api/apps", withCode(wrongCode()))) }
        val locked = server.serve(FakeSession(Method.GET, "/api/apps", withCode()))
        assertEquals(Response.Status.TOO_MANY_REQUESTS, locked.status)
        assertEquals("60", locked.getHeader("Retry-After"))
        val loginLocked = server.serve(post("/api/login", "{\"code\":\"$code\"}", mapOf("content-type" to "application/json")))
        assertEquals(Response.Status.TOO_MANY_REQUESTS, loginLocked.status)
        // Another address is unaffected; X-Forwarded-For does not pick the address.
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", withCode(), remote = "192.168.1.51")).status)
        val spoofed = FakeSession(Method.GET, "/api/apps", withCode() + mapOf("x-forwarded-for" to "192.168.1.51", "x-real-ip" to "192.168.1.51"))
        assertEquals(Response.Status.TOO_MANY_REQUESTS, server.serve(spoofed).status)
        now += 60_001
        // Without a correct code in between, the next lockout lasts twice as long.
        repeat(5) { server.serve(FakeSession(Method.GET, "/api/apps", withCode(wrongCode()))) }
        assertEquals("120", server.serve(FakeSession(Method.GET, "/api/apps", withCode())).getHeader("Retry-After"))
        now += 120_001
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", withCode())).status)
    }

    @Test
    fun forwardedHeadersDoNotEscapeALockout() {
        repeat(5) { i ->
            server.serve(FakeSession(Method.GET, "/api/apps", withCode(wrongCode()) + mapOf("x-forwarded-for" to "10.0.0.$i")))
        }
        assertEquals(Response.Status.TOO_MANY_REQUESTS, server.serve(FakeSession(Method.GET, "/api/apps", withCode())).status)
    }

    // ---- Guard: Host, method, Origin, sizes ----------------------------------------------

    @Test
    fun foreignHostIsRefusedBeforeAnythingElse() {
        for (host in listOf("evil.example:9091", "tv.lan:9091", "192.168.1.20:80", null)) {
            val session = FakeSession(Method.GET, "/api/health", host = host)
            assertEquals(host.toString(), Response.Status.FORBIDDEN, server.serve(session).status)
        }
        val withCode = FakeSession(Method.GET, "/api/apps", withCode(), host = "evil.example:9091")
        assertEquals(Response.Status.FORBIDDEN, server.serve(withCode).status)
    }

    @Test
    fun otherMethodsAre405WithNoCors() {
        for (method in listOf(Method.OPTIONS, Method.PUT, Method.DELETE)) {
            val response = server.serve(FakeSession(method, "/api/launch", withCode()))
            assertEquals(Response.Status.METHOD_NOT_ALLOWED, response.status)
            assertNull(response.getHeader("Access-Control-Allow-Origin"))
        }
    }

    @Test
    fun crossOriginPostIsRefused() {
        val evil = post("/api/launch", "{\"packageName\":\"a\"}", withCode() + mapOf("origin" to "http://evil.example"))
        assertEquals(Response.Status.FORBIDDEN, server.serve(evil).status)
        assertFalse(evil.stream.touched)
        val evilReferer = post("/api/login", "{\"code\":\"$code\"}", mapOf("referer" to "http://192.168.1.20:8123/x"))
        assertEquals(Response.Status.FORBIDDEN, server.serve(evilReferer).status)
        val nullOrigin = post("/api/launch", "{\"packageName\":\"a\"}", withCode() + mapOf("origin" to "null"))
        assertEquals(Response.Status.FORBIDDEN, server.serve(nullOrigin).status)
        val same = post("/api/launch", "{\"packageName\":\"a\"}", withCode() + mapOf("origin" to "http://192.168.1.20:9091"))
        assertEquals(Response.Status.OK, server.serve(same).status)
        assertEquals(listOf("launch:a"), launcher.calls)
    }

    @Test
    fun oversizedBodiesAreRefusedBeforeAuthWithoutReading() {
        val big = FakeSession(Method.POST, "/api/launch", mapOf("content-length" to (16 * 1024 + 1).toString()), "x")
        val response = server.serve(big)
        assertEquals(Response.Status.PAYLOAD_TOO_LARGE, response.status)
        assertTrue(response.isCloseConnection)
        assertFalse(big.stream.touched)
        val bad = FakeSession(Method.POST, "/api/login", mapOf("content-length" to "-3"), "x")
        assertEquals(Response.Status.PAYLOAD_TOO_LARGE, server.serve(bad).status)

        val noLength = FakeSession(Method.POST, "/api/upload-apk", emptyMap(), "x")
        assertEquals(Response.Status.LENGTH_REQUIRED, server.serve(noLength).status)
        val hugeUpload = FakeSession(Method.POST, "/api/upload-apk", mapOf("content-length" to (RequestGuard.MAX_UPLOAD_BYTES + 1).toString()))
        assertEquals(Response.Status.PAYLOAD_TOO_LARGE, server.serve(hugeUpload).status)
        assertFalse(hugeUpload.stream.touched)
        assertFalse(hugeUpload.parsed)
    }

    @Test
    fun unauthenticatedBodiesAreNotRead() {
        val session = post("/api/launch", "{\"packageName\":\"a\"}")
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(session).status)
        assertFalse(session.stream.touched)
        val upload = FakeSession(Method.POST, "/api/upload-apk", mapOf("content-length" to "10"), "0123456789")
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(upload).status)
        assertFalse(upload.parsed)
    }

    // ---- Package operations --------------------------------------------------------------

    @Test
    fun packageOperationsAreOffByDefault() {
        assertFalse(json(server.serve(FakeSession(Method.GET, "/api/settings", withCode()))).get("remotePackageOps").asBoolean)
        assertEquals(Response.Status.FORBIDDEN, server.serve(post("/api/uninstall", "{\"packageName\":\"a\"}", withCode())).status)
        val upload = FakeSession(Method.POST, "/api/upload-apk", withCode() + mapOf("content-length" to "10"), "0123456789")
        assertEquals(Response.Status.FORBIDDEN, server.serve(upload).status)
        assertFalse(upload.parsed)
        assertTrue(launcher.calls.isEmpty())
    }

    @Test
    fun launchIntentRefusesInstallerIntentsWhileOff() {
        val refused = listOf(
            "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.DELETE\",\"data\":\"package:a.b\"}",
            "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.UNINSTALL_PACKAGE\"}",
            "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.INSTALL_PACKAGE\"}",
            "{\"packageName\":\"com.vendor.installer\",\"action\":\"android.intent.action.VIEW\"}",
            "{\"packageName\":\"com.android.packageinstaller\"}",
        )
        for (payload in refused) {
            assertEquals(payload, Response.Status.FORBIDDEN, server.serve(post("/api/launch-intent", payload, withCode())).status)
        }
        assertTrue(launcher.calls.isEmpty())
        val ok = server.serve(post("/api/launch-intent", "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.VIEW\",\"data\":\"https://x\"}", withCode()))
        assertTrue(json(ok).get("success").asBoolean)

        packageOps = true
        for (payload in refused) {
            assertEquals(payload, Response.Status.ACCEPTED, server.serve(post("/api/launch-intent", payload, withCode())).status)
        }
        assertEquals(Response.Status.ACCEPTED, server.serve(post("/api/uninstall", "{\"packageName\":\"a\"}", withCode())).status)
        assertTrue(launcher.calls.contains("uninstall:a"))
    }

    // ---- Errors and headers --------------------------------------------------------------

    @Test
    fun errorsHaveMeaningfulStatusesAndLeakNothing() {
        val bad = server.serve(post("/api/launch", "{not json", withCode()))
        assertEquals(Response.Status.BAD_REQUEST, bad.status)
        assertEquals("Invalid JSON body", json(bad).get("message").asString)
        val noPackage = server.serve(post("/api/launch", "{}", withCode()))
        assertEquals(Response.Status.BAD_REQUEST, noPackage.status)
        assertFalse(json(noPackage).get("success").asBoolean)

        val throwing = LauncherWebServer(
            9091, object : LauncherActions by launcher {
                override fun getInstalledApps(): List<AppInfo> = throw IllegalStateException("secret detail /data/x")
            }, access, { false }, { "x" }, tmp, allowedHosts = { listOf("192.168.1.20") },
        )
        val error = throwing.serve(FakeSession(Method.GET, "/api/apps", withCode()))
        assertEquals(Response.Status.INTERNAL_ERROR, error.status)
        val text = body(error)
        assertFalse(text.contains("secret"))
        assertTrue(text.contains("Internal error. Check the device log."))
    }

    @Test
    fun responsesNeverEchoTheCode() {
        val responses = listOf(
            server.serve(post("/api/login", "{\"code\":\"$code\"}", mapOf("content-type" to "application/json"))),
            server.serve(FakeSession(Method.GET, "/api/apps", withCode())),
            server.serve(FakeSession(Method.GET, "/api/settings", withCode())),
        )
        responses.forEach { assertFalse(body(it).contains(code)) }
    }

    @Test
    fun securityHeadersOnEveryResponse() {
        val responses = listOf(
            server.serve(FakeSession(Method.GET, "/api/health")),
            server.serve(FakeSession(Method.GET, "/")),
            server.serve(FakeSession(Method.GET, "/api/apps")),
            server.serve(FakeSession(Method.GET, "/api/health", host = "evil.example")),
        )
        for (r in responses) {
            assertEquals("DENY", r.getHeader("X-Frame-Options"))
            assertEquals(LauncherWebServer.CONTENT_SECURITY_POLICY, r.getHeader("Content-Security-Policy"))
            assertTrue(r.getHeader("Content-Security-Policy").contains("script-src 'self'"))
            assertEquals("nosniff", r.getHeader("X-Content-Type-Options"))
            assertEquals("same-origin", r.getHeader("Referrer-Policy"))
            assertEquals("no-store", r.getHeader("Cache-Control"))
            assertNull(r.getHeader("Access-Control-Allow-Origin"))
        }
    }

    // ---- Statuses and results (#32) ------------------------------------------------------

    @Test
    fun launchStatusesFollowTheResult() {
        fun launch() = server.serve(post("/api/launch", "{\"packageName\":\"a.b\"}", withCode()))
        assertEquals(Response.Status.OK, launch().status)

        launcher.launchResult = ActionResult.NotFound
        val missing = launch()
        assertEquals(Response.Status.NOT_FOUND, missing.status)
        assertFalse(json(missing).get("success").asBoolean)

        launcher.launchResult = ActionResult.Failed
        assertEquals(Response.Status.INTERNAL_ERROR, launch().status)

        launcher.launchResult = ActionResult.ProbablyBlocked
        val blocked = launch()
        assertEquals(Response.Status.CONFLICT, blocked.status)
        val body = json(blocked)
        assertFalse(body.get("success").asBoolean)
        assertEquals("probably_blocked", body.get("status").asString)
    }

    @Test
    fun aProbablyBlockedUninstallDoesNotClaimTheDialogOpened() {
        packageOps = true
        launcher.uninstallResult = ActionResult.ProbablyBlocked
        val r = server.serve(post("/api/uninstall", "{\"packageName\":\"a.b\"}", withCode()))
        assertEquals(Response.Status.CONFLICT, r.status)
        assertEquals("probably_blocked", json(r).get("status").asString)
    }

    @Test
    fun badRequestsGet400AndReachNothing() {
        packageOps = true
        val launchBodies = listOf("{not json", "[1]", "{}", "{\"packageName\":5}", "{\"packageName\":[\"a\"]}")
        for (payload in launchBodies) {
            assertEquals(payload, Response.Status.BAD_REQUEST, server.serve(post("/api/launch", payload, withCode())).status)
        }
        val intentBodies = listOf(
            "{\"packageName\":\"a\",\"extra_list\":[1]}",
            "{\"packageName\":\"a\",\"extra_nothing\":null}",
            "{\"packageName\":\"a\",\"action\":5}",
            "{\"packageName\":\"a\",\"extra_string\":5}",
        )
        for (payload in intentBodies) {
            assertEquals(payload, Response.Status.BAD_REQUEST, server.serve(post("/api/launch-intent", payload, withCode())).status)
        }
        assertEquals(Response.Status.BAD_REQUEST, server.serve(post("/api/uninstall", "{}", withCode())).status)
        assertTrue(launcher.calls.isEmpty())
    }

    @Test
    fun launchIntentPassesTheResolvedIntent() {
        fun send(payload: String) = server.serve(post("/api/launch-intent", payload, withCode()))
        send("{\"packageName\":\"a.b\",\"data\":\"https://x\"}")
        send(
            "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.MAIN\",\"data\":\"\"," +
                "\"extra_string\":\"camera_name:FRONTDOOR,timeout:30\"}"
        )
        send("{\"packageName\":\"a.b\"}")

        val (viewed, main, plain) = launcher.intents
        assertEquals(IntentCall("a.b", "android.intent.action.VIEW", "https://x", emptyMap()), viewed)
        assertEquals(
            IntentCall("a.b", "android.intent.action.MAIN", null, mapOf("camera_name" to "FRONTDOOR", "timeout" to 30)),
            main
        )
        assertEquals(IntentCall("a.b", null, null, emptyMap()), plain)
    }

    @Test
    fun launchIntentStatusesFollowTheResult() {
        fun send() = server.serve(post("/api/launch-intent", "{\"packageName\":\"a.b\"}", withCode()))
        assertEquals(Response.Status.OK, send().status)
        launcher.intentResult = ActionResult.NotFound
        assertEquals(Response.Status.NOT_FOUND, send().status)
        launcher.intentResult = ActionResult.Failed
        assertEquals(Response.Status.INTERNAL_ERROR, send().status)
    }

    @Test
    fun dialogRequestsAreAcceptedNotCompleted() {
        packageOps = true
        val uninstall = server.serve(post("/api/uninstall", "{\"packageName\":\"a\"}", withCode()))
        assertEquals(Response.Status.ACCEPTED, uninstall.status)
        val uninstallBody = json(uninstall)
        assertTrue(uninstallBody.get("success").asBoolean)
        assertEquals("confirmation_requested", uninstallBody.get("status").asString)

        val delete = server.serve(
            post("/api/launch-intent", "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.DELETE\",\"data\":\"package:a.b\"}", withCode())
        )
        assertEquals(Response.Status.ACCEPTED, delete.status)
        assertEquals("confirmation_requested", json(delete).get("status").asString)

        val view = server.serve(
            post("/api/launch-intent", "{\"packageName\":\"a.b\",\"action\":\"android.intent.action.VIEW\",\"data\":\"https://x\"}", withCode())
        )
        assertEquals(Response.Status.OK, view.status)
        assertNull(json(view).get("status"))

        launcher.uninstallResult = ActionResult.Failed
        assertEquals(Response.Status.INTERNAL_ERROR, server.serve(post("/api/uninstall", "{\"packageName\":\"a\"}", withCode())).status)
    }

    @Test
    fun uploadWithoutAFilePartGets400() {
        packageOps = true
        val upload = FakeSession(Method.POST, "/api/upload-apk", withCode() + mapOf("content-length" to "10"), "0123456789")
        assertEquals(Response.Status.BAD_REQUEST, server.serve(upload).status)
        assertTrue(upload.parsed)
        assertTrue(launcher.installed.isEmpty())
    }

    @Test
    fun aKnownPathWithTheWrongMethodGets405WithAllow() {
        val getOnPost = server.serve(FakeSession(Method.GET, "/api/launch", withCode()))
        assertEquals(Response.Status.METHOD_NOT_ALLOWED, getOnPost.status)
        assertEquals("POST", getOnPost.getHeader("Allow"))

        val postOnGet = server.serve(post("/api/apps", "", withCode()))
        assertEquals(Response.Status.METHOD_NOT_ALLOWED, postOnGet.status)
        assertEquals("GET, HEAD", postOnGet.getHeader("Allow"))

        val postOnHealth = server.serve(post("/api/health", ""))
        assertEquals(Response.Status.METHOD_NOT_ALLOWED, postOnHealth.status)
        assertEquals("GET, HEAD", postOnHealth.getHeader("Allow"))

        val getOnLogin = server.serve(FakeSession(Method.GET, "/api/login"))
        assertEquals(Response.Status.METHOD_NOT_ALLOWED, getOnLogin.status)
        assertEquals("POST", getOnLogin.getHeader("Allow"))

        // Authentication still comes first, and an unknown path is still a 404.
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/launch")).status)
        assertEquals(Response.Status.NOT_FOUND, server.serve(FakeSession(Method.GET, "/api/nothing", withCode())).status)
        assertTrue(launcher.calls.isEmpty())
    }

    // ---- Real socket: upload staging -----------------------------------------------------

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun rawRequest(port: Int, request: ByteArray): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().write(request)
            socket.getOutputStream().flush()
            return socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    @Test
    fun uploadIsStagedUnderAServerChosenName() {
        packageOps = true
        val port = freePort()
        live = newServer(port).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
        val boundary = "XyZ"
        val content = "PK-fake-apk"
        val multipart = ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"../../evil.apk\"\r\n" +
            "Content-Type: application/vnd.android.package-archive\r\n\r\n$content\r\n--$boundary--\r\n").toByteArray()
        val head = "POST /api/upload-apk HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nX-Access-Code: $code\r\n" +
            "Content-Type: multipart/form-data; boundary=$boundary\r\nContent-Length: ${multipart.size}\r\nConnection: close\r\n\r\n"
        val reply = rawRequest(port, head.toByteArray() + multipart)
        assertTrue(reply, reply.startsWith("HTTP/1.1 202"))
        assertTrue(reply, reply.contains("Install dialog opened"))
        assertTrue(reply, reply.contains("confirmation_requested"))
        val staged = launcher.installed.single()
        assertEquals(File(tmp, "apk").canonicalFile, staged.parentFile.canonicalFile)
        assertTrue(staged.name.matches(Regex("uploaded_[0-9]+\\.apk")))
        assertEquals(content, staged.readText())
        assertFalse(File(tmp, "evil.apk").exists())
    }

    @Test
    fun realSocketIgnoresForwardedForAndChecksHost() {
        val port = freePort()
        live = newServer(port).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
        val badHost = rawRequest(port, "GET /api/health HTTP/1.1\r\nHost: rebind.example:$port\r\nConnection: close\r\n\r\n".toByteArray())
        assertTrue(badHost, badHost.startsWith("HTTP/1.1 403"))
        repeat(5) {
            rawRequest(port, ("GET /api/apps HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nX-Access-Code: ${wrongCode()}\r\n" +
                "X-Forwarded-For: 10.1.1.$it\r\nConnection: close\r\n\r\n").toByteArray())
        }
        val locked = rawRequest(port, ("GET /api/apps HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nX-Access-Code: $code\r\n" +
            "X-Forwarded-For: 10.2.2.2\r\nConnection: close\r\n\r\n").toByteArray())
        assertTrue(locked, locked.startsWith("HTTP/1.1 429"))
        assertNotNull(Regex("(?i)retry-after: 60").find(locked))
    }

    // ---- Chunked bodies and the API token --------------------------------------------------

    @Test
    fun aChunkedPostIs411AndNotReadAsAnEmptyBody() {
        val session = FakeSession(Method.POST, "/api/launch", withCode() + mapOf("transfer-encoding" to "chunked"), "{}")
        val response = server.serve(session)
        assertEquals(Response.Status.LENGTH_REQUIRED, response.status)
        assertTrue(launcher.calls.isEmpty())
    }

    @Test
    fun aPostWithNoBodyAndNoLengthStillWorks() {
        // curl -X POST with no data sends neither Content-Length nor Transfer-Encoding.
        val response = server.serve(FakeSession(Method.POST, "/api/logout", withCode()))
        assertEquals(Response.Status.OK, response.status)
    }

    private fun bearer(token: String) = mapOf("authorization" to "Bearer $token")

    @Test
    fun theTokenRoutesNeedAuthAndNeverShowAnOldToken() {
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/token")).status)
        assertEquals(false, json(server.serve(FakeSession(Method.GET, "/api/token", withCode()))).get("exists").asBoolean)
        val made = json(server.serve(post("/api/token/regenerate", "", withCode())))
        val token = made.get("token").asString
        assertTrue(token.matches(Regex("[0-9a-f]{64}")))
        val status = body(server.serve(FakeSession(Method.GET, "/api/token", bearer(token))))
        assertEquals("{\"exists\":true}", status)
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", bearer(token))).status)
        assertEquals(Response.Status.OK, server.serve(post("/api/launch", "{\"packageName\":\"org.xbmc.kodi\"}", bearer(token))).status)
        assertEquals(Response.Status.OK, server.serve(post("/api/token/revoke", "", bearer(token))).status)
        assertEquals(Response.Status.UNAUTHORIZED, server.serve(FakeSession(Method.GET, "/api/apps", bearer(token))).status)
    }

    @Test
    fun aWrongTokenIs401WithoutFallingBackToTheCodeAndIsNotRateLimited() {
        access.regenerateApiToken()
        repeat(30) {
            val response = server.serve(FakeSession(Method.GET, "/api/apps", bearer("f".repeat(64)) + withCode()))
            assertEquals(Response.Status.UNAUTHORIZED, response.status)
            assertEquals("Wrong API token.", json(response).get("message").asString)
        }
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", withCode())).status)
    }

    @Test
    fun theTokenWorksDuringTheGlobalLockout() {
        val token = access.regenerateApiToken()
        for (i in 0 until 20) server.serve(FakeSession(Method.GET, "/api/apps", withCode(wrongCode()), remote = "10.0.0.$i"))
        assertEquals(Response.Status.TOO_MANY_REQUESTS, server.serve(FakeSession(Method.GET, "/api/apps", withCode())).status)
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", bearer(token))).status)
    }

    @Test
    fun theTokenStillNeedsTheHostAndOriginChecks() {
        val token = access.regenerateApiToken()
        val wrongHost = FakeSession(Method.GET, "/api/apps", bearer(token) + mapOf("host" to "evil.example:9091"))
        assertEquals(Response.Status.FORBIDDEN, server.serve(wrongHost).status)
        val crossSite = post("/api/launch", "{\"packageName\":\"org.xbmc.kodi\"}", bearer(token) + mapOf("origin" to "http://evil.example"))
        assertEquals(Response.Status.FORBIDDEN, server.serve(crossSite).status)
    }

    @Test
    fun otherAuthorizationSchemesFallThroughToTheCode() {
        val headers = mapOf("authorization" to "Basic dXNlcjpwYXNz") + withCode()
        assertEquals(Response.Status.OK, server.serve(FakeSession(Method.GET, "/api/apps", headers)).status)
    }

    // ---- docs/openapi.json matches the routes ----------------------------------------------

    @Test
    fun theOpenApiSpecListsEveryRouteWithItsMethodAndNothingElse() {
        val spec = gson.fromJson(File("../docs/openapi.json").readText(), JsonObject::class.java)
        val paths = spec.getAsJsonObject("paths")
        val documented = paths.entrySet().associate { (path, item) ->
            val methods = item.asJsonObject.keySet()
            assertEquals("$path documents one method", 1, methods.size)
            path to methods.single()
        }
        assertEquals(server.apiMethods(), documented)
        for ((path, item) in paths.entrySet()) {
            val op = item.asJsonObject.entrySet().single().value.asJsonObject
            assertTrue("$path has responses", op.getAsJsonObject("responses").size() > 0)
            val public = op.has("security") && op.getAsJsonArray("security").size() == 0
            assertEquals("$path is public exactly when the server makes it public", path in setOf("/api/health", "/api/login"), public)
        }
    }
}
