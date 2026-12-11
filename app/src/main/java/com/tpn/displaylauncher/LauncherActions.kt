package com.tpn.displaylauncher

import java.io.File

/** What the web server can ask the device to do. Implemented by [AppLauncher]. */
interface LauncherActions {
    val apkDir: File
    fun getInstalledApps(): List<AppInfo>
    fun launchApp(packageName: String): Boolean
    fun launchAppWithIntent(packageName: String, action: String?, data: String?, extras: Map<String, Any>?): Boolean
    fun uninstallApp(packageName: String): Boolean
    fun installApkFromFile(apkFile: File): Boolean
    fun installerPackages(): Set<String>
    fun cleanupOldApks()
}
