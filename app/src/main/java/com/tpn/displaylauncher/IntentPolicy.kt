package com.tpn.displaylauncher

/**
 * Decides whether a remote /api/launch-intent request is really a package operation, which is
 * refused while remote install/uninstall is turned off. Contains no Android code.
 */
object IntentPolicy {
    val PACKAGE_ACTIONS = setOf(
        "android.intent.action.DELETE",
        "android.intent.action.UNINSTALL_PACKAGE",
        "android.intent.action.INSTALL_PACKAGE",
    )

    val FALLBACK_INSTALLERS = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    fun isPackageOperation(packageName: String, action: String?, installerPackages: Set<String>): Boolean {
        if (action != null && action.trim() in PACKAGE_ACTIONS) return true
        return packageName.trim() in installerPackages || packageName.trim() in FALLBACK_INSTALLERS
    }
}
