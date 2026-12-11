package com.tpn.displaylauncher

import com.google.gson.JsonObject

/** Turns the extra_string and extra_* fields of a launch-intent request into intent extras. */
object IntentExtras {

    /** Parses intent extras: extra_string with smart typing, and extra_* fields keeping JSON types. */
    fun parse(json: JsonObject): Map<String, Any> {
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
