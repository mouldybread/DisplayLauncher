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

/**
 * [action] is already resolved: null means the app's main entry, and data with no action is
 * ACTION_VIEW. [data] is null when it was missing or blank.
 */
data class IntentRequest(
    val packageName: String,
    val action: String?,
    val data: String?,
    val extras: Map<String, Any>,
)

data class UninstallRequest(val packageName: String)

data class EsphomeSettingsRequest(val enabled: Boolean)

data class RemoteInstallRequest(val enabled: Boolean)

/**
 * Reads and validates request bodies into typed requests. Contains no Android code and does no
 * I/O: a body that could not be read arrives as null. Every Invalid result is a 400.
 */
object ApiRequests {
    const val INVALID_JSON = "Invalid JSON body"
    const val PACKAGE_REQUIRED = "Package name is required"
    const val ENABLED_REQUIRED = "enabled must be true or false"
    const val ACTION_VIEW = "android.intent.action.VIEW"

    private val gson = Gson()

    fun launch(body: String?): ParseResult<LaunchRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        return when (val name = packageName(json)) {
            is ParseResult.Invalid -> name
            is ParseResult.Ok -> ParseResult.Ok(LaunchRequest(name.value))
        }
    }

    fun launchIntent(body: String?): ParseResult<IntentRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        val packageName = when (val name = packageName(json)) {
            is ParseResult.Invalid -> return name
            is ParseResult.Ok -> name.value
        }
        val action = when (val field = text(json, "action")) {
            is ParseResult.Invalid -> return field
            is ParseResult.Ok -> field.value?.trim()?.takeIf { it.isNotEmpty() }
        }
        val data = when (val field = text(json, "data")) {
            is ParseResult.Invalid -> return field
            is ParseResult.Ok -> field.value?.takeIf { it.isNotBlank() }
        }
        val extras = when (val parsed = IntentExtras.parse(json)) {
            is ParseResult.Invalid -> return parsed
            is ParseResult.Ok -> parsed.value
        }
        val resolved = action ?: if (data != null) ACTION_VIEW else null
        return ParseResult.Ok(IntentRequest(packageName, resolved, data, extras))
    }

    fun uninstall(body: String?): ParseResult<UninstallRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        return when (val name = packageName(json)) {
            is ParseResult.Invalid -> name
            is ParseResult.Ok -> ParseResult.Ok(UninstallRequest(name.value))
        }
    }

    /**
     * The ESPHome switch: a JSON object whose `enabled` is true or false. A missing field, a string
     * such as "true", a number and null are all refused, so the setting only changes on purpose.
     */
    fun esphomeSettings(body: String?): ParseResult<EsphomeSettingsRequest> {
        val json = parseJson(body) ?: return ParseResult.Invalid(INVALID_JSON)
        val value = json.get("enabled")
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isBoolean) {
            return ParseResult.Invalid(ENABLED_REQUIRED)
        }
        return ParseResult.Ok(EsphomeSettingsRequest(value.asBoolean))
    }

    /**
     * The one rule for a package name: it must be there and not empty. The HTTP routes and the
     * ESPHome launch_app service (#38) both use it, so a name one of them refuses the other
     * refuses too. It does not check that the app is installed; the launch does that (NotFound).
     */
    fun checkPackageName(value: String?): ParseResult<String> =
        if (value.isNullOrEmpty()) ParseResult.Invalid(PACKAGE_REQUIRED) else ParseResult.Ok(value)

    /**
     * The Remote install switch, read the same strict way as the ESPHome switch: `enabled` must be
     * true or false, so the setting only changes on purpose.
     */
    fun remoteInstall(body: String?): ParseResult<RemoteInstallRequest> =
        when (val parsed = esphomeSettings(body)) {
            is ParseResult.Invalid -> parsed
            is ParseResult.Ok -> ParseResult.Ok(RemoteInstallRequest(parsed.value.enabled))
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

    private fun packageName(json: JsonObject): ParseResult<String> {
        return when (val field = text(json, "packageName")) {
            is ParseResult.Invalid -> field
            is ParseResult.Ok -> checkPackageName(field.value)
        }
    }

    /** A string field. Missing and null give null; any other type is refused. */
    private fun text(json: JsonObject, name: String): ParseResult<String?> {
        val value = json.get(name)
        if (value == null || value.isJsonNull) return ParseResult.Ok(null)
        if (value.isJsonPrimitive && value.asJsonPrimitive.isString) return ParseResult.Ok(value.asString)
        return ParseResult.Invalid("$name must be a string")
    }
}
