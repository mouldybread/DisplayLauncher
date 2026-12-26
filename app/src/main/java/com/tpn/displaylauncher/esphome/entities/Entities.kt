package com.tpn.displaylauncher.esphome.entities

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.ApiRequests
import com.tpn.displaylauncher.AppInfo
import com.tpn.displaylauncher.IntentPolicy
import com.tpn.displaylauncher.LauncherActions
import com.tpn.displaylauncher.ParseResult
import com.tpn.displaylauncher.esphome.protocol.BinarySensorStateResponse
import com.tpn.displaylauncher.esphome.protocol.EntityCategory
import com.tpn.displaylauncher.esphome.protocol.EntityCommand
import com.tpn.displaylauncher.esphome.protocol.EntityHeader
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesBinarySensorResponse
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesSelectResponse
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesTextResponse
import com.tpn.displaylauncher.esphome.protocol.MAX_TEXT_VALUE_BYTES
import com.tpn.displaylauncher.esphome.protocol.Message
import com.tpn.displaylauncher.esphome.protocol.SelectCommandRequest
import com.tpn.displaylauncher.esphome.protocol.SelectStateResponse
import com.tpn.displaylauncher.esphome.protocol.TextCommandRequest
import com.tpn.displaylauncher.esphome.protocol.TextStateResponse

/**
 * What the entities read and do. It has no Android types, so the server and its tests run on the
 * JVM. [LauncherBackend] is the real one: it uses the same [LauncherActions] as the HTTP routes.
 * Any function may be called from any thread.
 */
interface EntityBackend {
    /**
     * The launchable apps, as `GET /api/apps` lists them. This queries the package manager, so it
     * is read when a client lists and about every few seconds while a client is subscribed (CP5),
     * never more often.
     */
    fun apps(): List<AppInfo>

    /** The Remote install setting, as `GET /api/settings` reports it (remotePackageOps). Cheap; read about once a second. */
    fun remoteInstallEnabled(): Boolean

    /** Launches an app, as `POST /api/launch` does. With a next launch intent set, as `POST /api/launch-intent` does. */
    fun launch(packageName: String): ActionResult

    /** True when [setNextIntent] works. A backend that cannot hold an intent has no text entity. */
    val supportsNextIntent: Boolean get() = false

    /**
     * Sets the intent the next [launch] carries, or clears it for blank text. Returns false, and keeps
     * what was set before, when the text is not a valid intent.
     */
    fun setNextIntent(text: String): Boolean = false
}

/**
 * The intent the next launch carries (docs/design/esphome-next-intent.md). The text is the body of
 * `POST /api/launch-intent` without `packageName`, for example
 * `{"action":"android.intent.action.VIEW","data":"https://example.com"}`. It is used once: [take]
 * clears it, and it expires after [ttlMs] so a forgotten intent cannot reach a later launch.
 */
class NextIntent(private val clock: () -> Long, private val ttlMs: Long = DEFAULT_TTL_MS) {
    private var text: String? = null
    private var setAtMs = 0L

    /** Blank text clears. Text that is not a valid intent is refused and the earlier one stays. */
    @Synchronized
    fun set(value: String): Boolean {
        if (value.isBlank()) {
            text = null
            return true
        }
        if (!isValid(value)) return false
        text = value
        setAtMs = clock()
        return true
    }

    /** The intent, which is cleared by this call, or null when there is none or it has expired. */
    @Synchronized
    fun take(): String? {
        val value = text ?: return null
        text = null
        return if (clock() - setAtMs <= ttlMs) value else null
    }

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
        private const val PLACEHOLDER_PACKAGE = "placeholder.package"
        private val gson = Gson()

        /** The text as a request body for [package], or null when it is not a JSON object. A packageName in the text is replaced. */
        fun withPackage(value: String, packageName: String): String? {
            val json = try {
                gson.fromJson(value, JsonObject::class.java)
            } catch (e: Exception) {
                null
            } ?: return null
            json.addProperty("packageName", packageName)
            return json.toString()
        }

        /** The same checks as the HTTP route, so the two cannot drift. */
        fun isValid(value: String): Boolean {
            val body = withPackage(value, PLACEHOLDER_PACKAGE) ?: return false
            return ApiRequests.launchIntent(body) is ParseResult.Ok
        }
    }
}

class LauncherBackend(
    private val actions: LauncherActions,
    private val remoteInstall: () -> Boolean,
    private val nextIntent: NextIntent
) : EntityBackend {
    /**
     * The way the service makes one: `LauncherBackend(actions) { remoteInstallSetting }`. A trailing
     * lambda goes to the last parameter, so the next intent is not a default parameter of the
     * primary constructor; this one makes it.
     */
    constructor(actions: LauncherActions, remoteInstall: () -> Boolean) :
        this(actions, remoteInstall, NextIntent({ System.currentTimeMillis() }))

    override fun apps(): List<AppInfo> = actions.getInstalledApps()
    override fun remoteInstallEnabled(): Boolean = remoteInstall()

    override val supportsNextIntent: Boolean get() = true
    override fun setNextIntent(text: String): Boolean = nextIntent.set(text)

    /**
     * Without a next intent this is `POST /api/launch`. With one it is `POST /api/launch-intent` for
     * [packageName]: the package of the launch always wins over one in the text, and an intent that
     * is a package operation is refused while Remote install is off, as the HTTP route does.
     */
    override fun launch(packageName: String): ActionResult {
        val pending = nextIntent.take() ?: return actions.launchApp(packageName)
        val body = NextIntent.withPackage(pending, packageName) ?: return ActionResult.Failed
        val request = when (val parsed = ApiRequests.launchIntent(body)) {
            is ParseResult.Invalid -> return ActionResult.Failed
            is ParseResult.Ok -> parsed.value
        }
        if (!remoteInstall() &&
            IntentPolicy.isPackageOperation(request.packageName, request.action, actions.installerPackages())
        ) {
            return ActionResult.Failed
        }
        return actions.launchAppWithIntent(request.packageName, request.action, request.data, request.extras)
    }
}

/**
 * The entity keys. A key is a 32-bit hash of the entity's object id, so it is the same on every run
 * and for every client. The hash is FNV-1, the one ESPHome documents for its own ids; clients treat
 * a key as an opaque number, so the choice only has to be stable and free of collisions (a test
 * checks that for every entity).
 */
object EntityKeys {
    private const val FNV_OFFSET = -2128831035 // 2166136261
    private const val FNV_PRIME = 16777619

    fun forObjectId(objectId: String): Int {
        var hash = FNV_OFFSET
        for (byte in objectId.toByteArray(Charsets.UTF_8)) {
            hash *= FNV_PRIME
            hash = hash xor (byte.toInt() and 0xFF)
        }
        return hash
    }
}

/** The object ids are final: Home Assistant keeps an entity it has seen, so a rename leaves a dead one behind. */
object EntityObjectIds {
    const val LAUNCH_APP = "launch_app"
    const val REMOTE_INSTALL = "remote_install"
    const val NEXT_INTENT = "next_intent"
}

/** What a command did. The log gets this and nothing else about it. */
enum class CommandOutcome { IGNORED, DONE, NOT_FOUND, FAILED }

/** One entity: how it is listed, what state it reports, and which command it accepts. */
abstract class Entity(val objectId: String, val name: String, val category: EntityCategory) {
    val key: Int = EntityKeys.forObjectId(objectId)

    protected fun header(): EntityHeader = EntityHeader(objectId, key, name, category)

    abstract fun info(): Message

    /** The state message, or null for an entity that has none. */
    abstract fun state(): Message?

    /** Applies [message] when it is a valid command for this entity. */
    open fun command(message: EntityCommand): CommandOutcome = CommandOutcome.IGNORED
}

/** A read-only on or off value. */
class BinarySensorEntity(
    objectId: String,
    name: String,
    category: EntityCategory = EntityCategory.NONE,
    private val read: () -> Boolean
) : Entity(objectId, name, category) {
    override fun info(): Message = ListEntitiesBinarySensorResponse(header())
    override fun state(): Message = BinarySensorStateResponse(key, read())
}

/**
 * The Launch app select. The API has no foreground-app route, so the state is always sent with
 * `missing_state` set and Home Assistant shows it as unknown. A command for an option that is not
 * in this select's list is ignored. [packages] maps each option to the package it launches.
 */
class SelectEntity(
    objectId: String,
    name: String,
    val options: List<String>,
    private val packages: Map<String, String>,
    private val launch: (String) -> ActionResult
) : Entity(objectId, name, EntityCategory.NONE) {
    override fun info(): Message = ListEntitiesSelectResponse(header(), options)

    override fun state(): Message = SelectStateResponse(key, "", missingState = true)

    override fun command(message: EntityCommand): CommandOutcome {
        if (message !is SelectCommandRequest || message.key != key) return CommandOutcome.IGNORED
        val packageName = packages[message.state] ?: return CommandOutcome.IGNORED
        return when (launch(packageName)) {
            ActionResult.Done, ActionResult.ConfirmationRequested -> CommandOutcome.DONE
            ActionResult.NotFound -> CommandOutcome.NOT_FOUND
            ActionResult.ProbablyBlocked, ActionResult.Failed -> CommandOutcome.FAILED
        }
    }
}

/**
 * The Next launch intent text. A value is handed to [set], which says whether it was accepted; a
 * refused value has no effect. Like the select it has no state: it is always sent with
 * `missing_state` set, so the intent, which can carry a URL with a secret, is never reported back
 * to Home Assistant and never reaches its history.
 */
class TextEntity(
    objectId: String,
    name: String,
    private val set: (String) -> Boolean
) : Entity(objectId, name, EntityCategory.NONE) {
    override fun info(): Message = ListEntitiesTextResponse(header())

    override fun state(): Message = TextStateResponse(key, "", missingState = true)

    override fun command(message: EntityCommand): CommandOutcome {
        if (message !is TextCommandRequest || message.key != key) return CommandOutcome.IGNORED
        return if (set(message.state)) CommandOutcome.DONE else CommandOutcome.IGNORED
    }
}

/**
 * Turns the app list into select options. An option is the app's name. When two apps share a name,
 * each becomes `Name (package.name)`, so every option is unique. An empty name, a name that is too
 * long or one that clashes falls back to the package name. The options together are kept under
 * [MAX_OPTIONS_BYTES], so the list message always fits in one frame. Apps after the cut are left
 * out and the list is marked cut, which the server logs (CP5 keeps the cut: see
 * docs/design/esphome-applist.md).
 */
object AppOptions {
    /** What one option adds to the message besides its text: the tag and the length. */
    private const val OPTION_OVERHEAD_BYTES = 3

    /** The frame cap is 32768 bytes; the rest of the message is under 300. */
    const val MAX_OPTIONS_BYTES = 30_000

    class Built(val options: List<String>, val packages: Map<String, String>, val cut: Boolean)

    fun build(apps: List<AppInfo>): Built {
        val nameCounts = apps.groupingBy { it.name }.eachCount()
        val options = ArrayList<String>()
        val packages = LinkedHashMap<String, String>()
        var bytes = 0
        var cut = false
        for (app in apps) {
            val label = app.name
            val pkg = app.packageName
            val candidates = when {
                label.isEmpty() -> listOf(pkg)
                (nameCounts[label] ?: 0) > 1 -> listOf("$label ($pkg)", pkg)
                else -> listOf(label, "$label ($pkg)", pkg)
            }
            val option = candidates.firstOrNull {
                it.isNotEmpty() && utf8Size(it) <= MAX_TEXT_VALUE_BYTES && it !in packages
            } ?: continue
            val cost = utf8Size(option) + OPTION_OVERHEAD_BYTES
            if (bytes + cost > MAX_OPTIONS_BYTES) {
                cut = true
                break
            }
            bytes += cost
            options.add(option)
            packages[option] = pkg
        }
        return Built(options, packages, cut)
    }

    private fun utf8Size(text: String): Int = text.toByteArray(Charsets.UTF_8).size
}

/** Builds the entities of the design note (docs/design/esphome-entities.md) for one backend. */
class EntityCatalog(private val backend: EntityBackend) {
    /** [appDigest] is the [AppListDigest] of the app list these entities were built from. */
    class Built(val entities: List<Entity>, val appListCut: Boolean, val appDigest: String)

    /** Reads the app list now, so a client gets the apps that are installed when it lists. */
    fun build(): Built {
        val apps = AppOptions.build(backend.apps())
        val entities = ArrayList<Entity>()
        if (apps.options.isNotEmpty()) {
            entities.add(
                SelectEntity(EntityObjectIds.LAUNCH_APP, "Launch app", apps.options, apps.packages) {
                    backend.launch(it)
                }
            )
        }
        entities.add(
            BinarySensorEntity(EntityObjectIds.REMOTE_INSTALL, "Remote install", EntityCategory.DIAGNOSTIC) {
                backend.remoteInstallEnabled()
            }
        )
        if (backend.supportsNextIntent) {
            entities.add(TextEntity(EntityObjectIds.NEXT_INTENT, "Next launch intent") { backend.setNextIntent(it) })
        }
        return Built(entities, apps.cut, AppListDigest.of(apps))
    }
}
