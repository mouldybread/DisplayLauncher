package com.tpn.displaylauncher

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import fi.iki.elonen.NanoHTTPD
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

/** What the web server can ask the device to do. Implemented by [AppLauncher]. */
interface LauncherActions {
    val apkDir: File
    fun getInstalledApps(): List<AppInfo>
    fun launchApp(packageName: String): Boolean
    fun launchAppWithIntent(packageName: String, action: String?, data: String?, extras: Map<String, Any>?): Boolean
    fun uninstallApp(packageName: String): Boolean
    fun installApkFromFile(apkFile: File): Boolean
    fun installerPackages(): Set<String>
    fun cleanupOldApks()
}

/**
 * HTTP API and web UI on port 9091. Every request passes the guard pipeline in [serve] before
 * any body is read; see docs/design/remote-auth.md.
 */
class LauncherWebServer(
    port: Int,
    private val actions: LauncherActions,
    private val access: AccessControl,
    private val packageOpsEnabled: () -> Boolean,
    private val assets: (String) -> String?,
    tempDir: File,
    private val allowedHosts: () -> Collection<String> = ::localHostnames,
) : NanoHTTPD(port) {

    private val gson = Gson()
    private val uploadInProgress = AtomicBoolean(false)
    private val configuredPort = port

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
            "/api/health" -> return if (method == Method.POST) notFound() else jsonResponse(true, "Server is running")
            "/api/login" -> return if (method == Method.POST) login(session, length) else notFound()
            "/login.js" -> return asset("web/login.js", MIME_JS)
            "/session.js" -> return asset("web/session.js", MIME_JS)
            "/style.css" -> return asset("web/style.css", MIME_CSS)
        }

        // 5. Authentication.
        val auth = authenticate(session)
        if (auth.outcome != AccessControl.Outcome.OK) {
            return if (uri == "/" && method != Method.POST && auth.outcome == AccessControl.Outcome.MISSING) {
                asset("web/login.html", MIME_HTML_UTF8)
            } else {
                authFailure(auth)
            }
        }

        // 6. Package operations need their own on-device setting.
        if ((uri == "/api/uninstall" || uri == "/api/upload-apk") && !packageOpsEnabled()) {
            return rejected(Response.Status.FORBIDDEN, "Remote install/uninstall is turned off on the device.")
        }

        // 7. Handlers.
        val get = method != Method.POST
        return when (uri) {
            "/" -> if (get) asset("web/index.html", MIME_HTML_UTF8) else notFound()
            "/app.js" -> if (get) asset("web/app.js", MIME_JS) else notFound()
            "/api/apps" -> if (get) getApps() else notFound()
            "/api/settings" -> if (get) settings() else notFound()
            "/api/launch" -> if (!get) launchApp(session, length) else notFound()
            "/api/launch-intent" -> if (!get) launchAppWithIntent(session, length) else notFound()
            "/api/uninstall" -> if (!get) uninstallApp(session, length) else notFound()
            "/api/upload-apk" -> if (!get) uploadApk(session) else notFound()
            "/api/logout" -> if (!get) logout(session) else notFound()
            else -> notFound()
        }
    }

    // ---- Access control -------------------------------------------------------------------

    private fun authenticate(session: IHTTPSession): AccessControl.Result {
        val headers = session.headers
        val token = readCookie(headers["cookie"], COOKIE_NAME)
        if (token != null && access.isValidSession(token)) return AccessControl.Result(AccessControl.Outcome.OK)
        val code = headers["x-access-code"] ?: return AccessControl.Result(AccessControl.Outcome.MISSING)
        return access.checkCode(clientAddress(session), code)
    }

    private fun authFailure(result: AccessControl.Result): Response = when (result.outcome) {
        AccessControl.Outcome.LOCKED -> rejected(
            Response.Status.TOO_MANY_REQUESTS,
            "Too many wrong codes. Try again in ${result.retryAfterSeconds} seconds."
        ).apply { addHeader("Retry-After", result.retryAfterSeconds.toString()) }
        AccessControl.Outcome.WRONG_CODE -> rejected(Response.Status.UNAUTHORIZED, "Wrong access code.")
        else -> rejected(
            Response.Status.UNAUTHORIZED,
            "Access code required. Log in with POST /api/login or send the X-Access-Code header."
        )
    }

    private fun login(session: IHTTPSession, length: Long?): Response {
        val body = readBody(session, length)
        val code = parseLoginCode(body, session.headers["content-type"])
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

    private fun parseLoginCode(body: String, contentType: String?): String? {
        if (contentType?.contains("application/json", ignoreCase = true) == true) {
            return try {
                gson.fromJson(body, JsonObject::class.java)?.get("code")?.takeIf { it.isJsonPrimitive }?.asString
            } catch (e: Exception) {
                null
            }
        }
        for (pair in body.split("&")) {
            val parts = pair.split("=", limit = 2)
            if (parts.size == 2 && parts[0] == "code") {
                return try {
                    java.net.URLDecoder.decode(parts[1], "UTF-8")
                } catch (e: Exception) {
                    null
                }
            }
        }
        return null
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

    private fun launchApp(session: IHTTPSession, length: Long?): Response {
        val json = readJson(session, length) ?: return jsonResponse(false, "Invalid JSON body")
        val packageName = stringField(json, "packageName")
        if (packageName.isNullOrEmpty()) return jsonResponse(false, "Package name is required")
        return if (actions.launchApp(packageName)) {
            jsonResponse(true, "App launched successfully")
        } else {
            jsonResponse(false, "Failed to launch app")
        }
    }

    private fun launchAppWithIntent(session: IHTTPSession, length: Long?): Response {
        val json = readJson(session, length) ?: return jsonResponse(false, "Invalid JSON body")
        val packageName = stringField(json, "packageName")
        val action = stringField(json, "action")
        val data = stringField(json, "data")
        val extras = parseExtras(json)
        if (packageName.isNullOrEmpty()) return jsonResponse(false, "Package name is required")

        if (!packageOpsEnabled() &&
            IntentPolicy.isPackageOperation(packageName, action, actions.installerPackages())
        ) {
            return rejected(Response.Status.FORBIDDEN, "Remote install/uninstall is turned off on the device.")
        }
        // Intent data and extras are deliberately not logged.
        return if (actions.launchAppWithIntent(packageName, action, data, extras)) {
            jsonResponse(true, "App launched successfully with intent")
        } else {
            jsonResponse(false, "Failed to launch app with intent")
        }
    }

    private fun uninstallApp(session: IHTTPSession, length: Long?): Response {
        val json = readJson(session, length) ?: return jsonResponse(false, "Invalid JSON body")
        val packageName = stringField(json, "packageName")
        if (packageName.isNullOrEmpty()) return jsonResponse(false, "Package name is required")
        return if (actions.uninstallApp(packageName)) {
            jsonResponse(true, "Uninstall dialog opened")
        } else {
            jsonResponse(false, "Failed to open uninstall dialog")
        }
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
            val tempPath = files["file"] ?: return jsonResponse(false, "No file uploaded")
            val tempFile = File(tempPath)
            if (tempFile.length() > RequestGuard.MAX_APK_BYTES) {
                tempFile.delete()
                return rejected(Response.Status.PAYLOAD_TOO_LARGE, "Upload too large.")
            }
            val apkDir = actions.apkDir
            if (!apkDir.exists()) apkDir.mkdirs()
            // The client's filename is never used.
            apkFile = File(apkDir, "uploaded_${System.currentTimeMillis()}.apk")
            tempFile.copyTo(apkFile, overwrite = true)
            tempFile.delete()
            return if (actions.installApkFromFile(apkFile)) {
                jsonResponse(true, "Install dialog opened for uploaded APK")
            } else {
                apkFile.delete()
                jsonResponse(false, "Failed to open install dialog")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error uploading APK (${e.javaClass.simpleName})")
            apkFile?.delete()
            return internalError()
        } finally {
            uploadInProgress.set(false)
        }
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

    private fun readJson(session: IHTTPSession, length: Long?): JsonObject? = try {
        gson.fromJson(readBody(session, length), JsonObject::class.java)
    } catch (e: Exception) {
        null
    }

    private fun stringField(json: JsonObject, name: String): String? {
        val value = json.get(name) ?: return null
        return if (value.isJsonPrimitive) value.asString else null
    }

    private fun asset(path: String, mime: String): Response {
        val content = assets(path) ?: return internalError()
        return newFixedLengthResponse(Response.Status.OK, mime, content)
    }

    private fun jsonResponse(success: Boolean, message: String): Response =
        newFixedLengthResponse(Response.Status.OK, MIME_JSON, gson.toJson(mapOf("success" to success, "message" to message)))

    private fun rejected(status: Response.IStatus, message: String): Response {
        val response = newFixedLengthResponse(status, MIME_JSON, gson.toJson(mapOf("success" to false, "message" to message)))
        // The request body may be unread, so do not reuse the connection.
        response.closeConnection(true)
        return response
    }

    /** A known path with the wrong method keeps its pre-#3 404; statuses for those are P6. */
    private fun notFound(): Response = newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")

    private fun internalError(): Response = jsonResponse(false, "Internal error. Check the device log.")

    companion object {
        private const val TAG = "LauncherWebServer"
        const val COOKIE_NAME = "dl_session"
        const val SESSION_MAX_AGE_SECONDS = 365L * 24 * 60 * 60
        const val MAX_WORKERS = 8
        const val MAX_QUEUED = 16
        private const val MIME_JSON = "application/json"
        private const val MIME_JS = "application/javascript; charset=utf-8"
        private const val MIME_CSS = "text/css; charset=utf-8"
        private const val MIME_HTML_UTF8 = "text/html; charset=utf-8"

        const val CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; " +
            "img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; " +
            "form-action 'self'; object-src 'none'"

        fun addSecurityHeaders(response: Response) {
            response.addHeader("X-Frame-Options", "DENY")
            response.addHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY)
            response.addHeader("X-Content-Type-Options", "nosniff")
            response.addHeader("Referrer-Policy", "same-origin")
            response.addHeader("Cache-Control", "no-store")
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

        /** Parses intent extras: extra_string with smart typing, and extra_* fields keeping JSON types. */
        fun parseExtras(json: JsonObject): Map<String, Any> {
            val extras = mutableMapOf<String, Any>()
            json.get("extra_string")?.takeIf { it.isJsonPrimitive }?.asString?.let { extraString ->
                extraString.split(",").forEach { pair ->
                    val parts = pair.split(":", limit = 2)
                    if (parts.size == 2) {
                        val k = parts[0].trim()
                        val v = parts[1].trim()
                        extras[k] = when {
                            v.equals("true", ignoreCase = true) -> true
                            v.equals("false", ignoreCase = true) -> false
                            v.toIntOrNull() != null -> v.toInt()
                            v.toLongOrNull() != null -> v.toLong()
                            v.toDoubleOrNull() != null -> v.toDouble()
                            else -> v
                        }
                    }
                }
            }
            json.entrySet().forEach { (key, value) ->
                if (key.startsWith("extra_") && key != "extra_string") {
                    val extraKey = key.removePrefix("extra_")
                    if (value.isJsonPrimitive) {
                        val primitive = value.asJsonPrimitive
                        when {
                            primitive.isBoolean -> extras[extraKey] = primitive.asBoolean
                            primitive.isNumber -> {
                                val numStr = primitive.asString
                                if (numStr.contains(".")) {
                                    extras[extraKey] = primitive.asDouble
                                } else {
                                    val longVal = primitive.asLong
                                    extras[extraKey] = if (longVal in Int.MIN_VALUE..Int.MAX_VALUE) longVal.toInt() else longVal
                                }
                            }
                            primitive.isString -> extras[extraKey] = primitive.asString
                        }
                    } else {
                        extras[extraKey] = value.toString()
                    }
                }
            }
            return extras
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
