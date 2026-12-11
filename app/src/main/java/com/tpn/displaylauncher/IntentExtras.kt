package com.tpn.displaylauncher

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Turns the extra_string and extra_* fields of a launch-intent request into intent extras.
 * The rules are in docs/design/http-api.md.
 */
object IntentExtras {
    private val WHOLE_NUMBER = Regex("-?[0-9]+")
    private val INTEGER = Regex("-?(0|[1-9][0-9]*)")
    private val DECIMAL = Regex("-?(0|[1-9][0-9]*)\\.[0-9]+")

    fun parse(json: JsonObject): ParseResult<Map<String, Any>> {
        val extras = mutableMapOf<String, Any>()

        val extraString = json.get("extra_string")
        if (extraString != null && !extraString.isJsonNull) {
            if (!(extraString.isJsonPrimitive && extraString.asJsonPrimitive.isString)) {
                return ParseResult.Invalid("extra_string must be a string")
            }
            extraString.asString.split(",").forEach { pair ->
                val parts = pair.split(":", limit = 2)
                if (parts.size == 2) {
                    extras[parts[0].trim()] = typedText(parts[1].trim())
                }
            }
        }

        for ((key, value) in json.entrySet()) {
            if (!key.startsWith("extra_") || key == "extra_string") continue
            when (val typed = typedJson(key, value)) {
                is ParseResult.Invalid -> return typed
                is ParseResult.Ok -> extras[key.removePrefix("extra_")] = typed.value
            }
        }
        return ParseResult.Ok(extras)
    }

    /** A value in extra_string: true and false, canonical integers and canonical decimals are typed. */
    private fun typedText(v: String): Any = when {
        v.equals("true", ignoreCase = true) -> true
        v.equals("false", ignoreCase = true) -> false
        INTEGER.matches(v) -> v.toIntOrNull() ?: v.toLongOrNull() ?: v
        DECIMAL.matches(v) -> v.toDouble()
        else -> v
    }

    /** An extra_* field keeps its JSON type. Arrays, objects and null are refused. */
    private fun typedJson(key: String, value: JsonElement): ParseResult<Any> {
        if (!value.isJsonPrimitive) return ParseResult.Invalid("$key must be a string, number or boolean")
        val primitive = value.asJsonPrimitive
        return when {
            primitive.isBoolean -> ParseResult.Ok(primitive.asBoolean)
            primitive.isString -> ParseResult.Ok(primitive.asString)
            else -> number(key, primitive.asString)
        }
    }

    private fun number(key: String, text: String): ParseResult<Any> {
        if (WHOLE_NUMBER.matches(text)) {
            val whole = text.toLongOrNull() ?: return ParseResult.Invalid("$key is too large")
            return ParseResult.Ok(if (whole in Int.MIN_VALUE..Int.MAX_VALUE) whole.toInt() else whole)
        }
        val decimal = text.toDoubleOrNull()
        if (decimal == null || decimal.isNaN() || decimal.isInfinite()) {
            return ParseResult.Invalid("$key is not a finite number")
        }
        return ParseResult.Ok(decimal)
    }
}
