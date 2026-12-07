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

    class FakeLauncher(override val apkDir: File) : LauncherActions {
        val calls = mutableListOf<String>()
        val installed = mutableListOf<File>()
        override fun getInstalledApps() = listOf(AppInfo("Kodi", "org.xbmc.kodi"))
        override fun launchApp(packageName: String): Boolean { calls += "launch:$packageName"; return true }
        override fun launchAppWithIntent(packageName: String, action: String?, data: String?, extras: Map<String, Any>?): Boolean {
            calls += "intent:$packageName:$action"; return true
        }
        override fun uninstallApp(packageName: String): Boolean { calls += "uninstall:$packageName"; return true }
        override fun installApkFromFile(apkFile: File): Boolean { calls += "install"; installed += apkFile; return true }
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
            assertEquals(payload, Response.Status.OK, server.serve(post("/api/launch-intent", payload, withCode())).status)
        }
        assertEquals(Response.Status.OK, server.serve(post("/api/uninstall", "{\"packageName\":\"a\"}", withCode())).status)
        assertTrue(launcher.calls.contains("uninstall:a"))
    }

    // ---- Errors and headers --------------------------------------------------------------

    @Test
    fun existingErrorsKeep200AndLeakNothing() {
        val bad = server.serve(post("/api/launch", "{not json", withCode()))
        assertEquals(Response.Status.OK, bad.status)
        assertEquals("Invalid JSON body", json(bad).get("message").asString)
        val noPackage = server.serve(post("/api/launch", "{}", withCode()))
        assertEquals(Response.Status.OK, noPackage.status)
        assertFalse(json(noPackage).get("success").asBoolean)

        val throwing = LauncherWebServer(
            9091, object : LauncherActions by launcher {
                override fun getInstalledApps(): List<AppInfo> = throw IllegalStateException("secret detail /data/x")
            }, access, { false }, { "x" }, tmp, allowedHosts = { listOf("192.168.1.20") },
        )
        val error = throwing.serve(FakeSession(Method.GET, "/api/apps", withCode()))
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
        assertTrue(reply, reply.startsWith("HTTP/1.1 200"))
        assertTrue(reply, reply.contains("Install dialog opened"))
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
}
