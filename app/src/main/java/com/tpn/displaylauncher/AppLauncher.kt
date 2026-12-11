package com.tpn.displaylauncher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import java.io.File

data class AppInfo(
    val name: String,
    val packageName: String
)

class AppLauncher(val context: Context) : LauncherActions {

    private companion object {
        const val TAG = "AppLauncher"
    }

    override val apkDir: File
        get() = File(context.cacheDir, "apk")

    override fun getInstalledApps(): List<AppInfo> {
        val packageManager = context.packageManager

        // Query for apps that have a launcher activity (includes user-installed + system launchable apps)
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolveInfos = packageManager.queryIntentActivities(mainIntent, 0)

        return resolveInfos
            .mapNotNull { resolveInfo ->
                try {
                    val activityInfo = resolveInfo.activityInfo
                    val appName = activityInfo.loadLabel(packageManager).toString()
                    val packageName = activityInfo.packageName
                    AppInfo(appName, packageName)
                } catch (e: Exception) {
                    null
                }
            }
            .distinctBy { it.packageName } // Remove duplicates if an app has multiple launcher activities
            .sortedBy { it.name.lowercase() }
    }

    override fun launchApp(packageName: String): ActionResult {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                ActionResult.NotFound
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                ActionResult.Done
            }
        } catch (e: ActivityNotFoundException) {
            ActionResult.NotFound
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch app (${e.javaClass.simpleName})")
            ActionResult.Failed
        }
    }

    /**
     * [action] null means the app's main entry. [ApiRequests] turns data with no action into
     * ACTION_VIEW before this is called, so data is never dropped.
     */
    override fun launchAppWithIntent(
        packageName: String,
        action: String?,
        data: String?,
        extras: Map<String, Any>?
    ): ActionResult {
        return try {
            val packageManager = context.packageManager
            val uri = data?.takeIf { it.isNotEmpty() }
            val intent: Intent? = if (action == null) {
                packageManager.getLaunchIntentForPackage(packageName)
            } else if (uri != null) {
                Intent(action).setData(uri.toUri()).setPackage(packageName)
            } else if (action == Intent.ACTION_MAIN) {
                // MAIN without data targets the launcher activity directly
                packageManager.getLaunchIntentForPackage(packageName)
            } else {
                Intent(action).setPackage(packageName)
            }

            if (intent == null) {
                ActionResult.NotFound
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                extras?.forEach { (key, value) ->
                    putIntentExtra(intent, key, value)
                }
                context.startActivity(intent)
                ActionResult.Done
            }
        } catch (e: ActivityNotFoundException) {
            ActionResult.NotFound
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch with intent (${e.javaClass.simpleName})")
            ActionResult.Failed
        }
    }

    // Helper to safely attach native primitive types to an Intent
    private fun putIntentExtra(intent: Intent, key: String, value: Any) {
        when (value) {
            is Boolean -> intent.putExtra(key, value)
            is Int -> intent.putExtra(key, value)
            is Long -> intent.putExtra(key, value)
            is Float -> intent.putExtra(key, value)
            is Double -> intent.putExtra(key, value)
            is String -> intent.putExtra(key, value)
            else -> intent.putExtra(key, value.toString())
        }
    }

    override fun uninstallApp(packageName: String): ActionResult {
        return try {
            val intent = Intent(context, UninstallActivity::class.java).apply {
                putExtra("packageName", packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ActionResult.ConfirmationRequested
        } catch (e: Exception) {
            Log.e(TAG, "Uninstall error (${e.javaClass.simpleName})")
            ActionResult.Failed
        }
    }

    override fun installApkFromFile(apkFile: File): ActionResult {
        return try {
            val intent = Intent(context, InstallActivity::class.java).apply {
                putExtra("apkPath", apkFile.absolutePath)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ActionResult.ConfirmationRequested
        } catch (e: Exception) {
            Log.e(TAG, "Install error (${e.javaClass.simpleName})")
            try {
                apkFile.delete()
            } catch (e: Exception) {
                // Ignore
            }
            ActionResult.Failed
        }
    }

    override fun cleanupOldApks() {
        try {
            val apkDir = this.apkDir
            if (apkDir.exists()) {
                val now = System.currentTimeMillis()
                apkDir.listFiles()?.forEach { file ->
                    // Delete files older than 10 minutes
                    if (now - file.lastModified() > 600000) {
                        file.delete()
                    }
                }
            }
        } catch (e: Exception) {
            // Ignore cleanup errors
        }
    }

    /** Packages that handle uninstall and install requests on this device, plus known names. */
    override fun installerPackages(): Set<String> {
        val result = IntentPolicy.FALLBACK_INSTALLERS.toMutableSet()
        try {
            val pm = context.packageManager
            val probes = listOf(
                Intent(Intent.ACTION_DELETE, "package:com.example".toUri()),
                Intent(Intent.ACTION_VIEW).setDataAndType(
                    "content://com.example/test.apk".toUri(),
                    "application/vnd.android.package-archive"
                ),
            )
            for (probe in probes) {
                pm.queryIntentActivities(probe, 0).forEach { result.add(it.activityInfo.packageName) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not resolve installer packages (${e.javaClass.simpleName})")
        }
        return result
    }
}
