package com.tpn.displaylauncher

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentExtrasTest {

    private fun parse(json: String): Map<String, Any> =
        when (val result = IntentExtras.parse(JsonParser.parseString(json).asJsonObject)) {
            is ParseResult.Ok -> result.value
            is ParseResult.Invalid -> throw AssertionError("expected extras, got: ${result.message}")
        }

    private fun invalid(json: String): String =
        when (val result = IntentExtras.parse(JsonParser.parseString(json).asJsonObject)) {
            is ParseResult.Ok -> throw AssertionError("expected an error, got: ${result.value}")
            is ParseResult.Invalid -> result.message
        }

    @Test
    fun extraStringSplitsPairsAndTypesValues() {
        val extras = parse("""{"extra_string":"camera_name:FRONT,protocol:mse,timeout:30"}""")
        assertEquals(mapOf("camera_name" to "FRONT", "protocol" to "mse", "timeout" to 30), extras)

        val typed = parse("""{"extra_string":"a:true,b:FALSE,c:12,d:5000000000,e:1.5,f:text"}""")
        assertEquals(
            mapOf("a" to true, "b" to false, "c" to 12, "d" to 5_000_000_000L, "e" to 1.5, "f" to "text"),
            typed
        )
    }

    @Test
    fun extraStringKeepsColonsInValuesTrimsAndIgnoresPairsWithoutOne() {
        val extras = parse("""{"extra_string":"url:http://x:80, bad , k : v "}""")
        assertEquals(mapOf("url" to "http://x:80", "k" to "v"), extras)
    }

    @Test
    fun extraStringKeepsNonCanonicalNumbersAsText() {
        val extras = parse(
            """{"extra_string":"zip:007,n:1e3,x:NaN,y:.5,z:5.,h:0x10,big:123456789012345678901234567890,neg:-3,dec:-0.25"}"""
        )
        assertEquals(
            mapOf(
                "zip" to "007", "n" to "1e3", "x" to "NaN", "y" to ".5", "z" to "5.", "h" to "0x10",
                "big" to "123456789012345678901234567890", "neg" to -3, "dec" to -0.25
            ),
            extras
        )
    }

    @Test
    fun individualExtrasKeepJsonTypes() {
        val extras = parse(
            """{"extra_name":"FRONT","extra_n":5,"extra_neg":-5,"extra_big":5000000000,"extra_ratio":1.5,"extra_exp":1e3,"extra_on":true,"extra_s":"5"}"""
        )
        assertEquals(
            mapOf(
                "name" to "FRONT", "n" to 5, "neg" to -5, "big" to 5_000_000_000L, "ratio" to 1.5,
                "exp" to 1000.0, "on" to true, "s" to "5"
            ),
            extras
        )
    }

    @Test
    fun individualExtrasOverrideExtraString() {
        assertEquals(mapOf("a" to "x"), parse("""{"extra_string":"a:1","extra_a":"x"}"""))
    }

    @Test
    fun aNullExtraStringCountsAsMissing() {
        assertTrue(parse("""{"extra_string":null}""").isEmpty())
    }

    @Test
    fun arraysObjectsAndNullAreRefused() {
        assertEquals("extra_list must be a string, number or boolean", invalid("""{"extra_list":[1,2]}"""))
        assertEquals("extra_obj must be a string, number or boolean", invalid("""{"extra_obj":{"a":1}}"""))
        assertEquals("extra_nothing must be a string, number or boolean", invalid("""{"extra_nothing":null}"""))
    }

    @Test
    fun numbersThatDoNotFitAreRefused() {
        assertEquals("extra_big is too large", invalid("""{"extra_big":123456789012345678901234567890}"""))
        assertEquals("extra_x is not a finite number", invalid("""{"extra_x":1e999}"""))
    }

    @Test
    fun extraStringMustBeAString() {
        assertEquals("extra_string must be a string", invalid("""{"extra_string":5}"""))
        assertEquals("extra_string must be a string", invalid("""{"extra_string":["a:1"]}"""))
    }

    @Test
    fun otherFieldsAreNotExtras() {
        assertTrue(parse("""{"packageName":"a","action":"x","data":"y"}""").isEmpty())
    }
}
