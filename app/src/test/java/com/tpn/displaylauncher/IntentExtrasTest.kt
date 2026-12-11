package com.tpn.displaylauncher

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins what the extras parser does today, so the extraction cannot change it. #32 changes some of it. */
class IntentExtrasTest {

    private fun parse(json: String) = IntentExtras.parse(JsonParser.parseString(json).asJsonObject)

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
    fun extraStringTypingQuirks() {
        // Leading zeros are lost and exponent forms become doubles. #32 changes both.
        val extras = parse("""{"extra_string":"zip:007,n:1e3"}""")
        assertEquals(mapOf("zip" to 7, "n" to 1000.0), extras)
    }

    @Test
    fun individualExtrasKeepJsonTypes() {
        val extras = parse(
            """{"extra_name":"FRONT","extra_n":5,"extra_big":5000000000,"extra_ratio":1.5,"extra_on":true,"extra_s":"5"}"""
        )
        assertEquals(
            mapOf("name" to "FRONT", "n" to 5, "big" to 5_000_000_000L, "ratio" to 1.5, "on" to true, "s" to "5"),
            extras
        )
    }

    @Test
    fun individualExtrasOverrideExtraString() {
        assertEquals(mapOf("a" to "x"), parse("""{"extra_string":"a:1","extra_a":"x"}"""))
    }

    @Test
    fun nonPrimitiveExtrasBecomeJsonText() {
        val extras = parse("""{"extra_list":[1,2],"extra_obj":{"a":1},"extra_nothing":null}""")
        assertEquals(mapOf("list" to "[1,2]", "obj" to "{\"a\":1}", "nothing" to "null"), extras)
    }

    @Test
    fun otherFieldsAreNotExtras() {
        assertTrue(parse("""{"packageName":"a","action":"x","data":"y"}""").isEmpty())
    }
}
