package com.tpn.displaylauncher

import fi.iki.elonen.NanoHTTPD

/** What a route handler needs from a request that passed the guard pipeline. */
class RequestContext(val session: NanoHTTPD.IHTTPSession, val length: Long?)

/**
 * One authenticated route. [post] says whether it answers POST (true) or GET and HEAD (false).
 * [needsPackageOps] routes are refused while remote install is off.
 */
class Route(
    val path: String,
    val post: Boolean,
    val needsPackageOps: Boolean = false,
    val handler: (RequestContext) -> NanoHTTPD.Response,
)

class RouteTable(routes: List<Route>) {
    private val byPath = routes.associateBy { it.path }

    init {
        require(byPath.size == routes.size) { "Duplicate route path" }
    }

    val paths: Set<String> get() = byPath.keys

    fun find(path: String): Route? = byPath[path]
}
