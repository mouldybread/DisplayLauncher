package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiRequestsTest {

    private val invalidJson = ParseResult.Invalid(ApiRequests.INVALID_JSON)
    private val packageRequired = ParseResult.Invalid(ApiRequests.PACKAGE_REQUIRED)
    private val view = ApiRequests.ACTION_VIEW
    private val main = "android.intent.action.MAIN"

    @Test
    fun launchNeedsAJsonObjectWithAStringPackageName() {
        assertEquals(invalidJson, ApiRequests.launch(null))
        assertEquals(invalidJson, ApiRequests.launch(""))
        assertEquals(invalidJson, ApiRequests.launch("{not json"))
        assertEquals(invalidJson, ApiRequests.launch("[1]"))
        assertEquals(packageRequired, ApiRequests.launch("{}"))
        assertEquals(packageRequired, ApiRequests.launch("""{"packageName":""}"""))
        assertEquals(packageRequired, ApiRequests.launch("""{"packageName":null}"""))
        assertEquals(ParseResult.Invalid("packageName must be a string"), ApiRequests.launch("""{"packageName":5}"""))
        assertEquals(ParseResult.Invalid("packageName must be a string"), ApiRequests.launch("""{"packageName":["a"]}"""))
        assertEquals(ParseResult.Ok(LaunchRequest("a.b")), ApiRequests.launch("""{"packageName":"a.b"}"""))
    }

    @Test
    fun uninstallValidatesLikeLaunch() {
        assertEquals(invalidJson, ApiRequests.uninstall(null))
        assertEquals(packageRequired, ApiRequests.uninstall("{}"))
        assertEquals(ParseResult.Invalid("packageName must be a string"), ApiRequests.uninstall("""{"packageName":true}"""))
        assertEquals(ParseResult.Ok(UninstallRequest("a.b")), ApiRequests.uninstall("""{"packageName":"a.b"}"""))
    }

    @Test
    fun dataWithNoActionIsAViewIntent() {
        assertEquals(
            ParseResult.Ok(IntentRequest("a", view, "x", emptyMap())),
            ApiRequests.launchIntent("""{"packageName":"a","data":"x"}""")
        )
        assertEquals(
            ParseResult.Ok(IntentRequest("a", view, "x", emptyMap())),
            ApiRequests.launchIntent("""{"packageName":"a","action":"","data":"x"}""")
        )
    }

    @Test
    fun noActionAndNoDataMeansTheMainEntry() {
        assertEquals(
            ParseResult.Ok(IntentRequest("a", null, null, emptyMap())),
            ApiRequests.launchIntent("""{"packageName":"a"}""")
        )
        assertEquals(
            ParseResult.Ok(IntentRequest("a", null, null, emptyMap())),
            ApiRequests.launchIntent("""{"packageName":"a","action":"  ","data":" "}""")
        )
    }

    @Test
    fun anExplicitActionIsKeptAndTrimmed() {
        assertEquals(
            ParseResult.Ok(IntentRequest("a", main, null, mapOf("k" to "v"))),
            ApiRequests.launchIntent(
                """{"packageName":"a","action":"android.intent.action.MAIN","data":"","extra_string":"k:v"}"""
            )
        )
        assertEquals(
            ParseResult.Ok(IntentRequest("a", view, "x", emptyMap())),
            ApiRequests.launchIntent("""{"packageName":"a","action":" android.intent.action.VIEW ","data":"x"}""")
        )
    }

    @Test
    fun launchIntentRefusesBadFields() {
        assertEquals(invalidJson, ApiRequests.launchIntent("nope"))
        assertEquals(packageRequired, ApiRequests.launchIntent("""{"action":"android.intent.action.VIEW"}"""))
        assertEquals(
            ParseResult.Invalid("action must be a string"),
            ApiRequests.launchIntent("""{"packageName":"a","action":5}""")
        )
        assertEquals(
            ParseResult.Invalid("data must be a string"),
            ApiRequests.launchIntent("""{"packageName":"a","data":["x"]}""")
        )
        assertEquals(
            ParseResult.Invalid("extra_list must be a string, number or boolean"),
            ApiRequests.launchIntent("""{"packageName":"a","extra_list":[1]}""")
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
        assertEquals("123456", ApiRequests.loginCode("code=123456", null))
    }
}
