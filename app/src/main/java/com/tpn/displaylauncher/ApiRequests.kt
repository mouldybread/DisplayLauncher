package com.tpn.displaylauncher

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.net.URLDecoder

/** The result of reading and validating a request body. */
sealed interface ParseResult<out T> {
    data class Ok<out T>(val value: T) : ParseResult<T>
    data class Invalid(val message: String) : ParseResult<Nothing>
}

data class LaunchRequest(val packageName: String)

data class IntentRequest(
    val packageName: String,
    val action: String?,
    val data: String?,
    val extras: Map<String, Any>,
)

data class UninstallRequest(val packageName: String)

/**
 * Reads and validates request bodies into typed requests. Contains no Android code and does no
 * I/O: a body that could not be read arrives as null.
 */
object ApiRequests {
    const val INVALID_JSON = "Invalid JSON body"
    const val PACKAGE_REQUIRED = "Package name is required"

    private val gson = Gson()

    fun launch(body: String?): ParseResult<LaunchRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        val packageName = stringField(json, "packageName")
        if (packageName.isNullOrEmpty()) return ParseResult.Invalid(PACKAGE_REQUIRED)
        return ParseResult.Ok(LaunchRequest(packageName))
    }

    fun launchIntent(body: String?): ParseResult<IntentRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        val packageName = stringField(json, "packageName")
        val action = stringField(json, "action")
        val data = stringField(json, "data")
        val extras = IntentExtras.parse(json)
        if (packageName.isNullOrEmpty()) return ParseResult.Invalid(PACKAGE_REQUIRED)
        return ParseResult.Ok(IntentRequest(packageName, action, data, extras))
    }

    fun uninstall(body: String?): ParseResult<UninstallRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        val packageName = stringField(json, "packageName")
        if (packageName.isNullOrEmpty()) return ParseResult.Invalid(PACKAGE_REQUIRED)
        return ParseResult.Ok(UninstallRequest(packageName))
    }

    /** The access code from a login body, sent as JSON or as a form field. Null if there is none. */
    fun loginCode(body: String, contentType: String?): String? {
        if (contentType?.contains("application/json", ignoreCase = true) == true) {
            return try {
                gson.fromJson(body, JsonObject::class.java)?.get("code")?.takeIf { it.isJsonPrimitive }?.asString
            } catch (e: Exception) {
                null
            }
        }
        for (pair in body.split("&")) {
            val parts = pair.split("=", limit = 2)
            if (parts.size == 2 && parts[0] == "code") {
                return try {
                    URLDecoder.decode(parts[1], "UTF-8")
                } catch (e: Exception) {
                    null
                }
            }
        }
        return null
    }

    private fun parseJson(body: String?): JsonObject? {
        if (body == null) return null
        return try {
            gson.fromJson(body, JsonObject::class.java)
        } catch (e: Exception) {
            null
        }
    }

    private fun stringField(json: JsonObject, name: String): String? {
        val value = json.get(name) ?: return null
        return if (value.isJsonPrimitive) value.asString else null
    }
}
