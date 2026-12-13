package com.tpn.displaylauncher.esphome.entities

import com.tpn.displaylauncher.ActionResult
import com.tpn.displaylauncher.AppInfo
import java.util.concurrent.CopyOnWriteArrayList

/** An [EntityBackend] with no Android: it records every launch, and its apps and setting can change. */
class FakeBackend(
    initialApps: List<AppInfo> = emptyList(),
    initialRemoteInstall: Boolean = false
) : EntityBackend {
    @Volatile
    var appList: List<AppInfo> = initialApps

    @Volatile
    var remoteInstall: Boolean = initialRemoteInstall

    @Volatile
    var launchResult: ActionResult = ActionResult.Done

    val launched = CopyOnWriteArrayList<String>()

    override fun apps(): List<AppInfo> = appList
    override fun remoteInstallEnabled(): Boolean = remoteInstall
    override fun launch(packageName: String): ActionResult {
        launched.add(packageName)
        return launchResult
    }
}
