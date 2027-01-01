package com.tpn.displaylauncher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStartTest {
    @Test
    fun bootAndOwnUpdateStartTheService() {
        assertTrue(BootReceiver.startsService("android.intent.action.BOOT_COMPLETED"))
        assertTrue(BootReceiver.startsService("android.intent.action.LOCKED_BOOT_COMPLETED"))
        assertTrue(BootReceiver.startsService("android.intent.action.MY_PACKAGE_REPLACED"))
    }

    @Test
    fun otherBroadcastsDoNot() {
        assertFalse(BootReceiver.startsService("android.intent.action.PACKAGE_REPLACED"))
        assertFalse(BootReceiver.startsService(null))
    }

    @Test
    fun restartAlarmOnlyBelowAndroid12() {
        assertTrue(restartAlarmWorks(28))
        assertTrue(restartAlarmWorks(30))
        assertFalse(restartAlarmWorks(31))
        assertFalse(restartAlarmWorks(35))
    }
}
