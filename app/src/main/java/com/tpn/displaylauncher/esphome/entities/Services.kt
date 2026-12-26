package com.tpn.displaylauncher.esphome.entities

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.ApiRequests
import com.tpn.displaylauncher.ParseResult
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceArgument
import com.tpn.displaylauncher.esphome.protocol.ExecuteServiceRequest
import com.tpn.displaylauncher.esphome.protocol.ListEntitiesServicesResponse
import com.tpn.displaylauncher.esphome.protocol.ServiceArgType
import com.tpn.displaylauncher.esphome.protocol.ServiceArgument
import com.tpn.displaylauncher.esphome.protocol.SupportsResponseType

/** What a service call did. The log gets this and nothing else about it. */
enum class ServiceOutcome { REFUSED, DONE, NOT_FOUND, FAILED }

/** The names are final: Home Assistant shows a service as `esphome.<device>_<name>`. */
object ServiceNames {
    const val LAUNCH_APP = "launch_app"
    const val PACKAGE_NAME = "package_name"
}

/**
 * The key of a service. It is the FNV-1 hash like an entity key, but of `service.` and the name,
 * not of the name alone: the service `launch_app` and the select with the object id `launch_app`
 * would otherwise share a key, and the design says no entity or service key is shared. A client
 * treats the key as an opaque number, so the prefix is safe. A test checks that no key repeats.
 */
object ServiceKeys {
    fun forName(name: String): Int = EntityKeys.forObjectId("service.$name")
}

/**
 * A service Home Assistant can call (CP4 of #38). A call carries one value per argument, in the
 * order of the listing. A call with fewer values gets zero, false or empty text for the rest, so
 * a missing argument and an empty one are the same; a call with more values than the listing, or
 * for another key, is refused. A refused call has no side effect.
 */
class UserService(
    val name: String,
    val description: String,
    val args: List<ServiceArgument>,
    private val run: (List<ExecuteServiceArgument>) -> ServiceOutcome
) {
    val key: Int = ServiceKeys.forName(name)

    fun info(): ListEntitiesServicesResponse =
        ListEntitiesServicesResponse(name, key, args, SupportsResponseType.NONE, description)

    fun execute(request: ExecuteServiceRequest): ServiceOutcome {
        if (request.key != key || request.args.size > args.size) return ServiceOutcome.REFUSED
        val padded = request.args + List(args.size - request.args.size) { ExecuteServiceArgument() }
        return run(padded)
    }
}

/**
 * The services of the design note (docs/design/esphome-services.md), built for one backend.
 *
 * Only `launch_app` is offered. `launch_intent` is deliberately not exposed (its data and extras
 * can carry tokens or URLs with secrets, Home Assistant keeps service calls in its logs and
 * history, and the call decides whether an installer opens). `uninstall` and `upload_apk` are not
 * exposed either: they are destructive or large, work only when Remote install is on, and only
 * open a dialog that someone at the screen must confirm.
 */
object LauncherServices {
    fun build(backend: EntityBackend): List<UserService> = listOf(
        UserService(
            ServiceNames.LAUNCH_APP,
            "Launch an app by its package name",
            listOf(
                ServiceArgument(
                    ServiceNames.PACKAGE_NAME,
                    ServiceArgType.STRING,
                    "Package name of the app to launch",
                    "com.example.app"
                )
            )
        ) { values ->
            when (val checked = ApiRequests.checkPackageName(values[0].stringValue)) {
                is ParseResult.Invalid -> ServiceOutcome.REFUSED
                is ParseResult.Ok -> outcomeOf(backend.launch(checked.value))
            }
        }
    )

    private fun outcomeOf(result: ActionResult): ServiceOutcome = when (result) {
        ActionResult.Done, ActionResult.ConfirmationRequested -> ServiceOutcome.DONE
        ActionResult.NotFound -> ServiceOutcome.NOT_FOUND
        ActionResult.ProbablyBlocked, ActionResult.Failed -> ServiceOutcome.FAILED
    }
}
