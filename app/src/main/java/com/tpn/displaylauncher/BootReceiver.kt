package com.tpn.displaylauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Starts [LauncherService], and so the web server and ESPHome API, after a reboot or an update of this
 * app. Android does not restart an updated app's service on its own, and from Android 12 it refuses a
 * foreground service start from the background; these broadcasts are exempt, so the start is allowed.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!startsService(intent.action)) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, LauncherService::class.java))
        } catch (e: Exception) {
            Log.e("BootReceiver", "Could not start the service after ${intent.action}", e)
        }
    }

    companion object {
        fun startsService(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
