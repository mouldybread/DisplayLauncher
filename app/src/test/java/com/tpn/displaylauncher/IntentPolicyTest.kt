package com.tpn.displaylauncher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentPolicyTest {
    private val installers = setOf("com.vendor.installer")

    @Test
    fun installAndUninstallActionsArePackageOperations() {
        for (action in listOf(
            "android.intent.action.DELETE",
            "android.intent.action.UNINSTALL_PACKAGE",
            "android.intent.action.INSTALL_PACKAGE",
            " android.intent.action.DELETE ",
        )) {
            assertTrue(action, IntentPolicy.isPackageOperation("com.example.app", action, installers))
        }
    }

    @Test
    fun intentsToTheInstallerArePackageOperations() {
        assertTrue(IntentPolicy.isPackageOperation("com.vendor.installer", "android.intent.action.VIEW", installers))
        assertTrue(IntentPolicy.isPackageOperation("com.android.packageinstaller", null, emptySet()))
        assertTrue(IntentPolicy.isPackageOperation("com.google.android.packageinstaller", "android.intent.action.MAIN", emptySet()))
    }

    @Test
    fun ordinaryLaunchesAreNot() {
        assertFalse(IntentPolicy.isPackageOperation("com.example.app", null, installers))
        assertFalse(IntentPolicy.isPackageOperation("com.example.app", "android.intent.action.VIEW", installers))
        assertFalse(IntentPolicy.isPackageOperation("com.example.app", "android.intent.action.MAIN", installers))
    }
}
