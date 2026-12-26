package com.tpn.displaylauncher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import android.provider.Settings
import android.util.LruCache
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

data class AppInfo(
    val name: String,
    val packageName: String
)

class AppLauncher(val context: Context) : LauncherActions {

    private companion object {
        const val TAG = "AppLauncher"

        // Icons are drawn at 96 by 96 pixels: sharp at 48 dp on a 2x screen and small to send.
        const val ICON_PX = 96
        const val ICON_CACHE_ENTRIES = 128

        // An adaptive icon has layers 108 dp wide, and a launcher shows the middle 72 dp through its mask.
        const val ADAPTIVE_LAYER_DP = 108f
        const val ADAPTIVE_VISIBLE_DP = 72f

        val LAUNCHER_CATEGORIES = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
    }

    // PNG bytes by package and install time, so an updated app gets a fresh icon.
    private val iconCache = LruCache<String, ByteArray>(ICON_CACHE_ENTRIES)

    override val apkDir: File
        get() = File(context.cacheDir, "apk")

    override fun getInstalledApps(): List<AppInfo> {
        val packageManager = context.packageManager

        // Apps with a launcher activity: the phone category and the Android TV one. Many TV apps,
        // Android TV Settings among them, declare only LEANBACK_LAUNCHER.
        val resolveInfos = LAUNCHER_CATEGORIES.flatMap { category ->
            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
        }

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

    /** The app's icon as a bitmap, or null when the package is not installed or not visible. */
    fun loadIconBitmap(packageName: String, sizePx: Int = ICON_PX): Bitmap? {
        return try {
            val icon = context.packageManager.getApplicationIcon(packageName)
            if (icon is AdaptiveIconDrawable) drawAdaptiveIcon(icon, sizePx) else icon.toBitmap(sizePx, sizePx)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Draws the two layers of an adaptive icon without the system mask. Drawing the icon itself cuts it
     * with the device's mask shape, which left a thin line along the edge of a rounded tile that sits
     * close to the mask. Here the middle 72 dp of the 108 dp layers fill the bitmap, the same part a
     * launcher shows, and the shape of each icon is whatever its layers draw.
     */
    private fun drawAdaptiveIcon(icon: AdaptiveIconDrawable, sizePx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val layer = (sizePx * ADAPTIVE_LAYER_DP / ADAPTIVE_VISIBLE_DP).roundToInt()
        val offset = (sizePx - layer) / 2
        listOfNotNull(icon.background, icon.foreground).forEach { drawable ->
            drawable.setBounds(offset, offset, offset + layer, offset + layer)
            drawable.draw(canvas)
        }
        return bitmap
    }

    override fun getAppIconPng(packageName: String): ByteArray? {
        val installedAt = try {
            context.packageManager.getPackageInfo(packageName, 0).lastUpdateTime
        } catch (e: Exception) {
            return null
        }
        val key = "$packageName:$installedAt"
        iconCache.get(key)?.let { return it }
        val bitmap = loadIconBitmap(packageName) ?: return null
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        iconCache.put(key, bytes)
        return bytes
    }

    override fun launchApp(packageName: String): ActionResult {
        return try {
            val intent = launchIntentFor(packageName)
            if (intent == null) {
                ActionResult.NotFound
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                start(intent, ActionResult.Done)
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
                launchIntentFor(packageName)
            } else if (uri != null) {
                Intent(action).setData(uri.toUri()).setPackage(packageName)
            } else if (action == Intent.ACTION_MAIN) {
                // MAIN without data targets the launcher activity directly
                launchIntentFor(packageName)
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
                start(intent, ActionResult.Done)
            }
        } catch (e: ActivityNotFoundException) {
            ActionResult.NotFound
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch with intent (${e.javaClass.simpleName})")
            ActionResult.Failed
        }
    }

    /**
     * The app's launcher entry, or its Android TV one when it has no phone launcher activity. The
     * phone entry comes first, so an app that has both opens as it did before.
     */
    private fun launchIntentFor(packageName: String): Intent? {
        val pm = context.packageManager
        return pm.getLaunchIntentForPackage(packageName) ?: pm.getLeanbackLaunchIntentForPackage(packageName)
    }

    /** Starts [intent] and answers [started], or [ActionResult.ProbablyBlocked] when Android probably dropped it. */
    private fun start(intent: Intent, started: ActionResult): ActionResult {
        val blocked = BackgroundLaunch.probablyBlocked(
            sdk = Build.VERSION.SDK_INT,
            hasVisibleWindow = MainActivity.isVisible,
            canDrawOverlays = Settings.canDrawOverlays(context),
            isDefaultHome = isDefaultHome(),
        )
        context.startActivity(intent)
        if (!blocked) return started
        Log.w(TAG, "Started from the background without an exemption, so Android probably blocked it")
        return ActionResult.ProbablyBlocked
    }

    private fun isDefaultHome(): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName == context.packageName
    } catch (e: Exception) {
        false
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
            start(intent, ActionResult.ConfirmationRequested)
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
            start(intent, ActionResult.ConfirmationRequested)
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
