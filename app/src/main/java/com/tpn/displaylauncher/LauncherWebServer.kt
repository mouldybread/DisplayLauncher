package com.tpn.displaylauncher

import android.util.Log
import com.google.gson.Gson
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * HTTP API and web UI on port 9091. Every request passes the guard pipeline in [serve] before
 * any body is read; see docs/design/remote-auth.md. Bodies are validated by [ApiRequests], the
 * browser files come from [WebAssets], and the authenticated routes are listed in [routes].
 * Statuses and result mapping are described in docs/design/http-api.md. The four ESPHome routes
 * (CP8 of #38) ask [esphome] for what they show and do; see docs/design/esphome-ui.md.
 */
class LauncherWebServer(
    port: Int,
    private val actions: LauncherActions,
    private val access: AccessControl,
    private val packageOpsEnabled: () -> Boolean,
    private val assets: (String) -> String?,
    tempDir: File,
    private val allowedHosts: () -> Collection<String> = ::localHostnames,
    private val esphome: EsphomeControl? = null,
) : NanoHTTPD(port) {

    private val gson = Gson()
    private val uploadInProgress = AtomicBoolean(false)
    private val configuredPort = port

    private val routes = RouteTable(
        WebAssets.PROTECTED.map { (path, page) -> Route(path, post = false) { asset(page) } } + listOf(
            Route("/api/apps", post = false) { getApps() },
            Route("/api/icon", post = false) { appIcon(it.session) },
            Route("/api/settings", post = false) { settings() },
            Route("/api/launch", post = true) { launchApp(it.session, it.length) },
            Route("/api/launch-intent", post = true) { launchAppWithIntent(it.session, it.length) },
            Route("/api/uninstall", post = true, needsPackageOps = true) { uninstallApp(it.session, it.length) },
            Route("/api/upload-apk", post = true, needsPackageOps = true) { uploadApk(it.session) },
            Route("/api/logout", post = true) { logout(it.session) },
            Route("/api/esphome/status", post = false) { esphomeStatus() },
            Route("/api/esphome/settings", post = true) { esphomeSettings(it.session, it.length) },
            Route("/api/esphome/key", post = false) { esphomeKey() },
            Route("/api/esphome/regenerate-key", post = true) { esphomeRegenerateKey() },
            Route("/api/token", post = false) { tokenStatus() },
            Route("/api/token/regenerate", post = true) { tokenRegenerate() },
            Route("/api/token/revoke", post = true) { tokenRevoke() },
        )
    )

    /** Every /api/ path and its method ("get" or "post"), public ones included. docs/openapi.json must match it. */
    internal fun apiMethods(): Map<String, String> =
        routes.paths.filter { it.startsWith("/api/") }
            .associateWith { if (routes.find(it)!!.post) "post" else "get" } +
            mapOf("/api/health" to "get", "/api/login" to "post")

    init {
        setAsyncRunner(BoundedRunner(MAX_WORKERS, MAX_QUEUED))
        setTempFileManagerFactory { DirTempFileManager(tempDir) }
    }

    override fun serve(session: IHTTPSession): Response {
        val response = try {
            route(session)
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error serving request (${e.javaClass.simpleName})")
            internalError()
        }
        addSecurityHeaders(response)
        return response
    }

    private fun route(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val method = session.method
        val headers = session.headers
        val host = headers["host"]
        Log.d(TAG, "Request: $method $uri")

        // 1. DNS rebinding: only the device's own addresses and loopback name this server.
        if (!RequestGuard.isAllowedHost(host, allowedHosts(), configuredPort)) {
            return rejected(Response.Status.FORBIDDEN, "Unrecognized Host header. Use the device's IP address.")
        }
        // 2. Methods.
        if (method != Method.GET && method != Method.HEAD && method != Method.POST) {
            return rejected(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed.").apply {
                addHeader("Allow", "GET, HEAD, POST")
            }
        }
        // 3. Size, from Content-Length, before anything is read.
        val length = RequestGuard.contentLength(headers["content-length"])
        if (method == Method.POST) {
            // NanoHTTPD does not decode chunked bodies, so they would be read as empty.
            if (length == null && headers.containsKey("transfer-encoding")) {
                return rejected(Response.Status.LENGTH_REQUIRED, "Content-Length required.")
            }
            if (uri == "/api/upload-apk") {
                if (length == null) return rejected(Response.Status.LENGTH_REQUIRED, "Content-Length required.")
                if (length < 0 || length > RequestGuard.MAX_UPLOAD_BYTES) {
                    return rejected(Response.Status.PAYLOAD_TOO_LARGE, "Upload too large.")
                }
            } else if (length != null && (length < 0 || length > RequestGuard.MAX_BODY_BYTES)) {
                return rejected(Response.Status.PAYLOAD_TOO_LARGE, "Request body too large.")
            }
            // 4. CSRF: a POST from a browser page must come from this server's own pages.
            if (!RequestGuard.isSameOrigin(headers["origin"], headers["referer"], host)) {
                return rejected(Response.Status.FORBIDDEN, "Cross-origin request refused.")
            }
        }

        // Public routes.
        when (uri) {
            "/api/health" -> return if (method == Method.POST) methodNotAllowed("GET, HEAD") else jsonResponse(true, "Server is running")
            "/api/login" -> return if (method == Method.POST) login(session, length) else methodNotAllowed("POST")
        }
        WebAssets.PUBLIC[uri]?.let { return asset(it) }

        // 5. Authentication.
        val auth = authenticate(session)
        if (auth.outcome != AccessControl.Outcome.OK) {
            return if (uri == "/" && method != Method.POST && auth.outcome == AccessControl.Outcome.MISSING) {
                asset(WebAssets.LOGIN_PAGE)
            } else {
                authFailure(auth)
            }
        }

        // 6. Package operations need their own on-device setting.
        val route = routes.find(uri)
        if (route != null && route.needsPackageOps && !packageOpsEnabled()) {
            return rejected(Response.Status.FORBIDDEN, "Remote install/uninstall is turned off on the device.")
        }

        // 7. Handlers. A known path with the wrong method gets 405 with an Allow header.
        if (route == null) return notFound()
        if ((method == Method.POST) != route.post) return methodNotAllowed(if (route.post) "POST" else "GET, HEAD")
        return route.handler(RequestContext(session, length))
    }

    // ---- Access control -------------------------------------------------------------------

    private fun authenticate(session: IHTTPSession): AccessControl.Result {
        val headers = session.headers
        val token = readCookie(headers["cookie"], COOKIE_NAME)
        if (token != null && access.isValidSession(token)) return AccessControl.Result(AccessControl.Outcome.OK)
        // A bearer token decides on its own: no rate limiter, and no fallback to the code.
        AccessControl.bearerToken(headers["authorization"])?.let { bearer ->
            return AccessControl.Result(
                if (access.isValidApiToken(bearer)) AccessControl.Outcome.OK else AccessControl.Outcome.WRONG_TOKEN
            )
        }
        val code = headers["x-access-code"] ?: return AccessControl.Result(AccessControl.Outcome.MISSING)
        return access.checkCode(clientAddress(session), code)
    }

    private fun authFailure(result: AccessControl.Result): Response = when (result.outcome) {
        AccessControl.Outcome.LOCKED -> rejected(
            Response.Status.TOO_MANY_REQUESTS,
            "Too many wrong codes. Try again in ${result.retryAfterSeconds} seconds."
        ).apply { addHeader("Retry-After", result.retryAfterSeconds.toString()) }
        AccessControl.Outcome.WRONG_CODE -> rejected(Response.Status.UNAUTHORIZED, "Wrong access code.")
        AccessControl.Outcome.WRONG_TOKEN -> rejected(Response.Status.UNAUTHORIZED, "Wrong API token.")
        else -> rejected(
            Response.Status.UNAUTHORIZED,
            "Access code required. Log in with POST /api/login or send the X-Access-Code header."
        )
    }

    private fun login(session: IHTTPSession, length: Long?): Response {
        val body = readBody(session, length)
        val code = ApiRequests.loginCode(body, session.headers["content-type"])
        val result = access.checkCode(clientAddress(session), code)
        if (result.outcome != AccessControl.Outcome.OK) {
            Log.i(TAG, "Login refused (${result.outcome})")
            return authFailure(result)
        }
        val token = access.issueSession()
        Log.i(TAG, "Login succeeded")
        return jsonResponse(true, "Logged in").apply {
            addHeader("Set-Cookie", sessionCookie(token, SESSION_MAX_AGE_SECONDS))
        }
    }

    private fun logout(session: IHTTPSession): Response {
        access.revokeSession(readCookie(session.headers["cookie"], COOKIE_NAME))
        return jsonResponse(true, "Logged out").apply { addHeader("Set-Cookie", sessionCookie("", 0)) }
    }

    // ---- Handlers -------------------------------------------------------------------------

    private fun settings(): Response {
        val json = gson.toJson(mapOf("remotePackageOps" to packageOpsEnabled()))
        return newFixedLengthResponse(Response.Status.OK, MIME_JSON, json)
    }

    private fun getApps(): Response {
        return try {
            newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(actions.getInstalledApps()))
        } catch (e: Exception) {
            Log.e(TAG, "Error getting apps (${e.javaClass.simpleName})")
            internalError()
        }
    }

    /** An app's icon as a PNG, for the web page's app list. The browser may keep it for ten minutes. */
    private fun appIcon(session: IHTTPSession): Response {
        val name = session.parameters["package"]?.firstOrNull()
        if (name == null || !PACKAGE_NAME.matches(name)) {
            return failure(Response.Status.BAD_REQUEST, "A valid package parameter is required")
        }
        val png = try {
            actions.getAppIconPng(name)
        } catch (e: Exception) {
            Log.e(TAG, "Error reading an app icon (${e.javaClass.simpleName})")
            return internalError()
        } ?: return failure(Response.Status.NOT_FOUND, "No icon for this app")
        return newFixedLengthResponse(Response.Status.OK, MIME_PNG, ByteArrayInputStream(png), png.size.toLong()).apply {
            addHeader("Cache-Control", "private, max-age=600")
        }
    }

    private fun launchApp(session: IHTTPSession, length: Long?): Response {
        val request = when (val parsed = ApiRequests.launch(readBodyOrNull(session, length))) {
            is ParseResult.Ok -> parsed.value
            is ParseResult.Invalid -> return failure(Response.Status.BAD_REQUEST, parsed.message)
        }
        return respond(
            actions.launchApp(request.packageName),
            done = "App launched successfully",
            confirm = "Dialog opened on the device. Confirm it there.",
            notFound = "App not found or it has nothing to launch",
            failed = "Failed to launch app",
        )
    }

    private fun launchAppWithIntent(session: IHTTPSession, length: Long?): Response {
        val request = when (val parsed = ApiRequests.launchIntent(readBodyOrNull(session, length))) {
            is ParseResult.Ok -> parsed.value
            is ParseResult.Invalid -> return failure(Response.Status.BAD_REQUEST, parsed.message)
        }

        val packageOperation = IntentPolicy.isPackageOperation(
            request.packageName, request.action, actions.installerPackages()
        )
        if (!packageOpsEnabled() && packageOperation) {
            return rejected(Response.Status.FORBIDDEN, "Remote install/uninstall is turned off on the device.")
        }
        // Intent data and extras are deliberately not logged.
        var result = actions.launchAppWithIntent(request.packageName, request.action, request.data, request.extras)
        // An install or uninstall intent only opens a dialog; the user still has to confirm it.
        if (result == ActionResult.Done && packageOperation) result = ActionResult.ConfirmationRequested
        return respond(
            result,
            done = "App launched successfully with intent",
            confirm = "Install or uninstall dialog opened on the device. Confirm it there.",
            notFound = "App or matching activity not found",
            failed = "Failed to launch app with intent",
        )
    }

    private fun uninstallApp(session: IHTTPSession, length: Long?): Response {
        val request = when (val parsed = ApiRequests.uninstall(readBodyOrNull(session, length))) {
            is ParseResult.Ok -> parsed.value
            is ParseResult.Invalid -> return failure(Response.Status.BAD_REQUEST, parsed.message)
        }
        return respond(
            actions.uninstallApp(request.packageName),
            done = "App uninstalled",
            confirm = "Uninstall dialog opened on the device. Confirm it there.",
            notFound = "App not found",
            failed = "Failed to open uninstall dialog",
        )
    }

    private fun uploadApk(session: IHTTPSession): Response {
        if (!uploadInProgress.compareAndSet(false, true)) {
            return rejected(Response.Status.CONFLICT, "Another upload is in progress.")
        }
        var apkFile: File? = null
        try {
            actions.cleanupOldApks()
            val files = HashMap<String, String>()
            session.parseBody(files)
            val tempPath = files["file"] ?: return failure(Response.Status.BAD_REQUEST, "No file uploaded")
            val tempFile = File(tempPath)
            if (tempFile.length() > RequestGuard.MAX_APK_BYTES) {
                tempFile.delete()
                return rejected(Response.Status.PAYLOAD_TOO_LARGE, "Upload too large.")
            }
            val apkDir = actions.apkDir
            if (!apkDir.exists()) apkDir.mkdirs()
            // The client's filename is never used.
            val staged = File(apkDir, "uploaded_${System.currentTimeMillis()}.apk")
            apkFile = staged
            tempFile.copyTo(staged, overwrite = true)
            tempFile.delete()
            val result = actions.installApkFromFile(staged)
            if (result == ActionResult.NotFound || result == ActionResult.Failed) staged.delete()
            return respond(
                result,
                done = "APK installed",
                confirm = "Install dialog opened on the device for the uploaded APK. Confirm it there.",
                notFound = "Install dialog not found",
                failed = "Failed to open install dialog",
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error uploading APK (${e.javaClass.simpleName})")
            apkFile?.delete()
            return internalError()
        } finally {
            uploadInProgress.set(false)
        }
    }

    // ---- API token ------------------------------------------------------------------------
    // The token is in one answer only, the one of the regenerate route. It is never logged.

    private fun tokenStatus(): Response =
        newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(mapOf("exists" to access.hasApiToken())))

    private fun tokenRegenerate(): Response {
        val replaced = access.hasApiToken()
        val token = access.regenerateApiToken()
        Log.i(TAG, if (replaced) "API token replaced" else "API token made")
        val body = mapOf("success" to true, "message" to "New API token made. It is shown once", "token" to token)
        return newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(body))
    }

    private fun tokenRevoke(): Response {
        access.revokeApiToken()
        Log.i(TAG, "API token removed")
        return jsonResponse(true, "API token removed")
    }

    // ---- ESPHome (CP8 of #38) -------------------------------------------------------------
    // The key leaves this server only in the answers of the key route and the regenerate route.
    // It is never logged: the log lines here name the route and nothing else.

    private fun statusFields(status: EsphomeStatus): Map<String, Any> = linkedMapOf(
        "enabled" to status.enabled,
        "running" to status.running,
        "name" to status.name,
        "port" to status.port,
        "clients" to status.clients,
    )

    private fun esphomeUnavailable(): Response =
        failure(Response.Status.SERVICE_UNAVAILABLE, "ESPHome control is not available.")

    private fun esphomeStatus(): Response {
        val control = esphome ?: return esphomeUnavailable()
        return newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(statusFields(control.status())))
    }

    private fun esphomeSettings(session: IHTTPSession, length: Long?): Response {
        val control = esphome ?: return esphomeUnavailable()
        val request = when (val parsed = ApiRequests.esphomeSettings(readBodyOrNull(session, length))) {
            is ParseResult.Ok -> parsed.value
            is ParseResult.Invalid -> return failure(Response.Status.BAD_REQUEST, parsed.message)
        }
        val status = control.setEnabled(request.enabled)
        Log.i(TAG, "ESPHome turned ${if (request.enabled) "on" else "off"} from the web page")
        val body = mapOf<String, Any>(
            "success" to true,
            "message" to if (request.enabled) "ESPHome turned on" else "ESPHome turned off",
        ) + statusFields(status)
        return newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(body))
    }

    private fun esphomeKey(): Response {
        val control = esphome ?: return esphomeUnavailable()
        return newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(mapOf("key" to control.key())))
    }

    private fun esphomeRegenerateKey(): Response {
        val control = esphome ?: return esphomeUnavailable()
        val change = control.regenerateKey()
        Log.i(TAG, "The ESPHome key was replaced (${change.disconnected} client(s) disconnected)")
        val body = mapOf<String, Any>(
            "success" to true,
            "message" to "New key saved",
            "key" to change.key,
            "disconnected" to change.disconnected,
        )
        return newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(body))
    }

    // ---- Helpers --------------------------------------------------------------------------

    /** Reads exactly the declared body, which the guard has already capped. */
    private fun readBody(session: IHTTPSession, length: Long?): String {
        val size = (length ?: 0L).toInt()
        if (size <= 0) return ""
        val buffer = ByteArray(size)
        val input: InputStream = session.inputStream
        var read = 0
        while (read < size) {
            val n = input.read(buffer, read, size - read)
            if (n < 0) break
            read += n
        }
        return String(buffer, 0, read, Charsets.UTF_8)
    }

    /** The body, or null if it could not be read. */
    private fun readBodyOrNull(session: IHTTPSession, length: Long?): String? = try {
        readBody(session, length)
    } catch (e: Exception) {
        null
    }

    private fun asset(path: String, mime: String): Response {
        val content = assets(path) ?: return internalError()
        return newFixedLengthResponse(Response.Status.OK, mime, content)
    }

    private fun asset(page: WebAssets.Asset): Response = asset(page.path, page.mime)

    /** Maps what the device did to a status. A dialog request is 202: the user has not confirmed yet. */
    private fun respond(result: ActionResult, done: String, confirm: String, notFound: String, failed: String): Response =
        when (result) {
            ActionResult.Done -> jsonResponse(true, done)
            ActionResult.ConfirmationRequested -> accepted(confirm)
            ActionResult.NotFound -> failure(Response.Status.NOT_FOUND, notFound)
            ActionResult.Failed -> failure(Response.Status.INTERNAL_ERROR, failed)
            ActionResult.ProbablyBlocked -> probablyBlocked()
        }

    /**
     * 409: the start was handed to Android, which probably dropped it because the app was in the
     * background without an exemption. The request can work once the device state changes.
     */
    private fun probablyBlocked(): Response = newFixedLengthResponse(
        Response.Status.CONFLICT,
        MIME_JSON,
        gson.toJson(
            mapOf(
                "success" to false,
                "status" to "probably_blocked",
                "message" to PROBABLY_BLOCKED_MESSAGE,
            )
        )
    )

    private fun jsonResponse(success: Boolean, message: String): Response =
        newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(mapOf("success" to success, "message" to message)))

    private fun accepted(message: String): Response = newFixedLengthResponse(
        Response.Status.ACCEPTED,
        MIME_JSON,
        gson.toJson(mapOf("success" to true, "status" to "confirmation_requested", "message" to message))
    )

    /** A failure after the body was read, so the connection can be reused. */
    private fun failure(status: Response.IStatus, message: String): Response =
        newFixedLengthResponse(status, MIME_JSON, gson.toJson(mapOf("success" to false, "message" to message)))

    private fun rejected(status: Response.IStatus, message: String): Response {
        val response = newFixedLengthResponse(status, MIME_JSON, gson.toJson(mapOf("success" to false, "message" to message)))
        // The request body may be unread, so do not reuse the connection.
        response.closeConnection(true)
        return response
    }

    private fun methodNotAllowed(allow: String): Response =
        rejected(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed.").apply { addHeader("Allow", allow) }

    /** An unknown path. */
    private fun notFound(): Response = newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")

    private fun internalError(): Response = failure(Response.Status.INTERNAL_ERROR, "Internal error. Check the device log.")

    companion object {
        private const val TAG = "LauncherWebServer"
        const val COOKIE_NAME = "dl_session"
        const val SESSION_MAX_AGE_SECONDS = 365L * 24 * 60 * 60
        const val MAX_WORKERS = 8
        const val MAX_QUEUED = 16
        private const val MIME_JSON = "application/json"
        private const val MIME_PNG = "image/png"

        /** What the icon route accepts as a package name: letters, digits, dots and underscores. */
        private val PACKAGE_NAME = Regex("[A-Za-z0-9._]{1,255}")

        const val CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; " +
            "img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; " +
            "form-action 'self'; object-src 'none'"

        const val PROBABLY_BLOCKED_MESSAGE =
            "Android probably blocked this start because Display Launcher is in the background, so nothing may have opened. " +
                "On Android 12 or newer, set Display Launcher as the home app. On Android 9 to 11, allow Display over other apps for it."

        fun addSecurityHeaders(response: Response) {
            response.addHeader("X-Frame-Options", "DENY")
            response.addHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY)
            response.addHeader("X-Content-Type-Options", "nosniff")
            response.addHeader("Referrer-Policy", "same-origin")
            // Everything is uncacheable unless the route says otherwise (the app icons do).
            if (response.getHeader("Cache-Control") == null) response.addHeader("Cache-Control", "no-store")
            response.addHeader("Cross-Origin-Resource-Policy", "same-origin")
        }

        fun sessionCookie(value: String, maxAgeSeconds: Long) =
            "$COOKIE_NAME=$value; Max-Age=$maxAgeSeconds; Path=/; HttpOnly; SameSite=Strict"

        fun readCookie(header: String?, name: String): String? {
            if (header == null) return null
            for (part in header.split(";")) {
                val trimmed = part.trim()
                if (trimmed.startsWith("$name=")) return trimmed.substring(name.length + 1)
            }
            return null
        }

        /** The socket peer address set by NanoHTTPD; request headers never change it. */
        fun clientAddress(session: IHTTPSession): String = session.remoteIpAddress ?: "unknown"

        /** Loopback names plus every current interface address, in Host-header form. */
        fun localHostnames(): Collection<String> {
            val names = mutableSetOf("127.0.0.1", "localhost", "[::1]")
            try {
                for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    for (address in Collections.list(nif.inetAddresses)) {
                        address.hostAddress?.let { names.add(RequestGuard.hostForm(it)) }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not list network interfaces (${e.javaClass.simpleName})")
            }
            return names
        }
    }

    /** Fixed worker pool instead of NanoHTTPD's thread per connection. */
    class BoundedRunner(threads: Int, queue: Int) : AsyncRunner {
        private val running = Collections.synchronizedSet(mutableSetOf<ClientHandler>())
        private val executor = ThreadPoolExecutor(
            threads, threads, 30, TimeUnit.SECONDS, ArrayBlockingQueue(queue)
        ).apply { allowCoreThreadTimeOut(true) }

        override fun closeAll() {
            synchronized(running) { running.toList() }.forEach { it.close() }
        }

        override fun closed(clientHandler: ClientHandler) {
            running.remove(clientHandler)
        }

        override fun exec(clientHandler: ClientHandler) {
            running.add(clientHandler)
            try {
                executor.execute(clientHandler)
            } catch (e: RejectedExecutionException) {
                running.remove(clientHandler)
                clientHandler.close()
            }
        }
    }

    /** Keeps NanoHTTPD's temp files in an app-private directory and deletes them per request. */
    class DirTempFileManager(private val dir: File) : TempFileManager {
        private val files = mutableListOf<File>()

        override fun createTempFile(filenameHint: String?): TempFile {
            if (!dir.exists()) dir.mkdirs()
            val file = File.createTempFile("nh-", ".tmp", dir)
            files.add(file)
            return object : TempFile {
                override fun delete() {
                    file.delete()
                }
                override fun getName(): String = file.absolutePath
                @Throws(IOException::class)
                override fun open(): OutputStream = file.outputStream()
            }
        }

        override fun clear() {
            files.forEach { it.delete() }
            files.clear()
        }
    }
}
