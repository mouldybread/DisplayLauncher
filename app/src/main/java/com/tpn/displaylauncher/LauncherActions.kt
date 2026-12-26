package com.tpn.displaylauncher

import java.io.File

/** How an action ended. The web server turns each one into an HTTP status. */
sealed interface ActionResult {
    /** The action ran. */
    data object Done : ActionResult

    /** A system dialog is open on the device. Nothing has happened until the user confirms it there. */
    data object ConfirmationRequested : ActionResult

    /** The package is not installed or not visible, or nothing in it can handle the request. */
    data object NotFound : ActionResult

    /**
     * The start was handed to Android, but Android probably dropped it because Display Launcher was
     * in the background without an exemption ([BackgroundLaunch]). Nothing may have opened.
     */
    data object ProbablyBlocked : ActionResult

    /** Anything else went wrong. The details are in the device log. */
    data object Failed : ActionResult
}

/** What the web server can ask the device to do. Implemented by [AppLauncher]. */
interface LauncherActions {
    val apkDir: File
    fun getInstalledApps(): List<AppInfo>
    fun launchApp(packageName: String): ActionResult
    fun launchAppWithIntent(packageName: String, action: String?, data: String?, extras: Map<String, Any>?): ActionResult
    fun uninstallApp(packageName: String): ActionResult
    fun installApkFromFile(apkFile: File): ActionResult
    fun installerPackages(): Set<String>
    fun cleanupOldApks()

    /** The app's launcher icon as a PNG, or null when the package is not installed or not visible. */
    fun getAppIconPng(packageName: String): ByteArray? = null
}
