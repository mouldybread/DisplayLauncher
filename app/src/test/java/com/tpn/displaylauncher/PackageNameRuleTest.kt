package com.tpn.displaylauncher

import org.junit.Assert.assertEquals
import org.junit.Test

/** The one package name rule (#38 CP4): the HTTP routes and the ESPHome service must agree. */
class PackageNameRuleTest {
    @Test
    fun `a missing or empty name is refused with the message of the routes`() {
        val refused = ParseResult.Invalid(ApiRequests.PACKAGE_REQUIRED)
        assertEquals(refused, ApiRequests.checkPackageName(null))
        assertEquals(refused, ApiRequests.checkPackageName(""))
    }

    @Test
    fun `any other name is accepted as it is`() {
        assertEquals(ParseResult.Ok("com.example.app"), ApiRequests.checkPackageName("com.example.app"))
        assertEquals(ParseResult.Ok(" "), ApiRequests.checkPackageName(" "))
    }

    @Test
    fun `the launch route gives the same answer as the rule`() {
        assertEquals(ApiRequests.checkPackageName(""), packageOf(ApiRequests.launch("""{"packageName":""}""")))
        assertEquals(ApiRequests.checkPackageName(null), packageOf(ApiRequests.launch("""{}""")))
        assertEquals(
            ApiRequests.checkPackageName("a.b"),
            packageOf(ApiRequests.launch("""{"packageName":"a.b"}"""))
        )
    }

    @Test
    fun `the other routes that take a package name give the same answer`() {
        assertEquals(ParseResult.Invalid(ApiRequests.PACKAGE_REQUIRED), ApiRequests.uninstall("""{"packageName":""}"""))
        assertEquals(
            ParseResult.Invalid(ApiRequests.PACKAGE_REQUIRED),
            ApiRequests.launchIntent("""{"packageName":""}""")
        )
    }

    @Test
    fun `a name that is not text is still refused by the route`() {
        assertEquals(
            ParseResult.Invalid("packageName must be a string"),
            ApiRequests.launch("""{"packageName":5}""")
        )
    }

    private fun packageOf(result: ParseResult<LaunchRequest>): ParseResult<String> = when (result) {
        is ParseResult.Invalid -> result
        is ParseResult.Ok -> ParseResult.Ok(result.value.packageName)
    }
}
