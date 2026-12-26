package com.tpn.displaylauncher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundLaunchTest {
    private fun blocked(sdk: Int, visible: Boolean = false, overlay: Boolean = false, home: Boolean = false) =
        BackgroundLaunch.probablyBlocked(sdk, visible, overlay, home)

    @Test fun android9HasNoLimit() = assertFalse(blocked(28))

    @Test fun android10And11BlockTheHomeAppWithoutOverlay() {
        assertTrue(blocked(29, home = true))
        assertTrue(blocked(30, home = true))
    }

    @Test fun overlayPermissionAllowsTheStart() {
        assertFalse(blocked(29, overlay = true))
        assertFalse(blocked(35, overlay = true))
    }

    @Test fun aVisibleWindowAllowsTheStart() = assertFalse(blocked(29, visible = true))

    @Test fun android12AndNewerAllowTheDefaultHomeApp() {
        assertFalse(blocked(31, home = true))
        assertFalse(blocked(34, home = true))
    }

    @Test fun android12AndNewerBlockAnAppThatIsNotHome() = assertTrue(blocked(34))
}
