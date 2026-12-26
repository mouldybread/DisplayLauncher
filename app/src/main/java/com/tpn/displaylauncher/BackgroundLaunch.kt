package com.tpn.displaylauncher

/**
 * Whether Android probably stopped an activity start that Display Launcher made while it was in the
 * background. Android drops such a start without an error, so without this check the API and
 * ESPHome would report a launch that never appeared. See docs/design/background-launch.md.
 *
 * It covers the exemptions this app can hold. Android 9 has no limit. From Android 10 a start is
 * allowed while the app has a visible window or holds Display over other apps, and from Android 12
 * also while it is the default home app. Other exemptions (a recent foreground activity, a vendor
 * change) can still let a start through, so a true result means probably blocked, not certainly.
 */
object BackgroundLaunch {
    const val FIRST_LIMITED_SDK = 29
    const val FIRST_HOME_EXEMPT_SDK = 31

    fun probablyBlocked(sdk: Int, hasVisibleWindow: Boolean, canDrawOverlays: Boolean, isDefaultHome: Boolean): Boolean {
        if (sdk < FIRST_LIMITED_SDK) return false
        if (hasVisibleWindow || canDrawOverlays) return false
        if (sdk >= FIRST_HOME_EXEMPT_SDK && isDefaultHome) return false
        return true
    }
}
