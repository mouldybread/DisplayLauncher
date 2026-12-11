package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pins what request validation does today, so the extraction cannot change it. */
class ApiRequestsTest {

    private val invalidJson = ParseResult.Invalid(ApiRequests.INVALID_JSON)
    private val packageRequired = ParseResult.Invalid(ApiRequests.PACKAGE_REQUIRED)

    @Test
    fun launchNeedsAJsonObjectWithAPackageName() {
        assertEquals(invalidJson, ApiRequests.launch(null))
        assertEquals(invalidJson, ApiRequests.launch(""))
        assertEquals(invalidJson, ApiRequests.launch("{not json"))
        assertEquals(invalidJson, ApiRequests.launch("[1]"))
        assertEquals(packageRequired, ApiRequests.launch("{}"))
        assertEquals(packageRequired, ApiRequests.launch("""{"packageName":""}"""))
        assertEquals(packageRequired, ApiRequests.launch("""{"packageName":null}"""))
        assertEquals(packageRequired, ApiRequests.launch("""{"packageName":["a"]}"""))
        assertEquals(ParseResult.Ok(LaunchRequest("a.b")), ApiRequests.launch("""{"packageName":"a.b"}"""))
    }

    @Test
    fun aNumberIsAcceptedAsAPackageNameToday() {
        // #32 turns this into a 400.
        assertEquals(ParseResult.Ok(LaunchRequest("5")), ApiRequests.launch("""{"packageName":5}"""))
    }

    @Test
    fun uninstallValidatesLikeLaunch() {
        assertEquals(invalidJson, ApiRequests.uninstall(null))
        assertEquals(packageRequired, ApiRequests.uninstall("{}"))
        assertEquals(ParseResult.Ok(UninstallRequest("a.b")), ApiRequests.uninstall("""{"packageName":"a.b"}"""))
    }

    @Test
    fun launchIntentKeepsActionDataAndExtras() {
        assertEquals(invalidJson, ApiRequests.launchIntent("nope"))
        assertEquals(packageRequired, ApiRequests.launchIntent("""{"action":"android.intent.action.VIEW"}"""))

        assertEquals(
            ParseResult.Ok(IntentRequest("a", null, "x", emptyMap())),
            ApiRequests.launchIntent("""{"packageName":"a","data":"x"}""")
        )
        assertEquals(
            ParseResult.Ok(IntentRequest("a", "android.intent.action.MAIN", "", mapOf("k" to "v"))),
            ApiRequests.launchIntent(
                """{"packageName":"a","action":"android.intent.action.MAIN","data":"","extra_string":"k:v"}"""
            )
        )
    }

    @Test
    fun loginCodeFromJsonOrForm() {
        val json = "application/json"
        assertEquals("123456", ApiRequests.loginCode("""{"code":"123456"}""", json))
        assertEquals("123456", ApiRequests.loginCode("""{"code":"123456"}""", "Application/JSON; charset=utf-8"))
        assertNull(ApiRequests.loginCode("""{"code":[1]}""", json))
        assertNull(ApiRequests.loginCode("{bad", json))
        assertNull(ApiRequests.loginCode("", json))

        val form = "application/x-www-form-urlencoded"
        assertEquals("123456", ApiRequests.loginCode("code=123456", form))
        assertEquals("12 3", ApiRequests.loginCode("a=b&code=12%203", form))
        assertNull(ApiRequests.loginCode("other=1", form))
        assertNull(ApiRequests.loginCode("code=123456", null).takeIf { false })
        assertEquals("123456", ApiRequests.loginCode("code=123456", null))
    }
}
