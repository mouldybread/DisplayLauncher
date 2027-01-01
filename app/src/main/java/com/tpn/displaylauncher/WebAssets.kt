package com.tpn.displaylauncher

/** The browser files the server serves from the app's assets, with their paths and content types. */
object WebAssets {
    const val MIME_JS = "application/javascript; charset=utf-8"
    const val MIME_CSS = "text/css; charset=utf-8"
    const val MIME_HTML_UTF8 = "text/html; charset=utf-8"
    const val MIME_SVG = "image/svg+xml; charset=utf-8"

    class Asset(val path: String, val mime: String)

    /** Shown at "/" to a browser that has no session. */
    val LOGIN_PAGE = Asset("web/login.html", MIME_HTML_UTF8)

    /** Shown at "/" once the request is authenticated. */
    val INDEX_PAGE = Asset("web/index.html", MIME_HTML_UTF8)

    /** Served without authentication, because the login page needs it. */
    val PUBLIC: Map<String, Asset> = mapOf(
        "/login.js" to Asset("web/login.js", MIME_JS),
        "/session.js" to Asset("web/session.js", MIME_JS),
        "/theme.js" to Asset("web/theme.js", MIME_JS),
        "/style.css" to Asset("web/style.css", MIME_CSS),
        "/favicon.svg" to Asset("web/favicon.svg", MIME_SVG),
    )

    /** Served after authentication, for GET and HEAD only. */
    val PROTECTED: Map<String, Asset> = mapOf(
        "/" to INDEX_PAGE,
        "/app.js" to Asset("web/app.js", MIME_JS),
        "/esphome.js" to Asset("web/esphome.js", MIME_JS),
        "/token.js" to Asset("web/token.js", MIME_JS),
    )

    val all: List<Asset> get() = listOf(LOGIN_PAGE) + PUBLIC.values + PROTECTED.values
}
