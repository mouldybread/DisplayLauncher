package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WebRoutesTest {

    @Test
    fun everyServedAssetExistsInTheApp() {
        for (asset in WebAssets.all) {
            val file = File("src/main/assets/${asset.path}")
            assertTrue("missing ${asset.path}", file.isFile)
        }
    }

    @Test
    fun assetTablesKeepTheirPathsAndTypes() {
        assertEquals(
            setOf("/login.js", "/session.js", "/theme.js", "/style.css", "/favicon.svg"),
            WebAssets.PUBLIC.keys
        )
        assertEquals(setOf("/", "/app.js", "/esphome.js", "/token.js"), WebAssets.PROTECTED.keys)
        assertEquals(WebAssets.MIME_CSS, WebAssets.PUBLIC.getValue("/style.css").mime)
        assertEquals(WebAssets.MIME_JS, WebAssets.PUBLIC.getValue("/theme.js").mime)
        assertEquals(WebAssets.MIME_SVG, WebAssets.PUBLIC.getValue("/favicon.svg").mime)
        assertEquals("web/favicon.svg", WebAssets.PUBLIC.getValue("/favicon.svg").path)
        assertEquals(WebAssets.MIME_JS, WebAssets.PROTECTED.getValue("/app.js").mime)
        assertEquals(WebAssets.MIME_JS, WebAssets.PROTECTED.getValue("/esphome.js").mime)
        assertEquals("web/esphome.js", WebAssets.PROTECTED.getValue("/esphome.js").path)
        assertEquals("web/index.html", WebAssets.PROTECTED.getValue("/").path)
        assertEquals("web/login.html", WebAssets.LOGIN_PAGE.path)
    }

    @Test
    fun theEsphomeScriptIsNotPublic() {
        // It is code for the control panel only; the login page does not need it.
        assertNull(WebAssets.PUBLIC["/esphome.js"])
    }

    @Test
    fun routeTableFindsRoutesByPath() {
        val table = RouteTable(
            listOf(
                Route("/a", post = false) { error("not called") },
                Route("/b", post = true, needsPackageOps = true) { error("not called") },
            )
        )
        assertEquals(setOf("/a", "/b"), table.paths)
        assertNotNull(table.find("/a"))
        assertTrue(table.find("/b")!!.needsPackageOps)
        assertTrue(table.find("/b")!!.post)
        assertNull(table.find("/c"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun routeTableRefusesDuplicatePaths() {
        RouteTable(
            listOf(
                Route("/a", post = false) { error("not called") },
                Route("/a", post = true) { error("not called") },
            )
        )
    }
}
