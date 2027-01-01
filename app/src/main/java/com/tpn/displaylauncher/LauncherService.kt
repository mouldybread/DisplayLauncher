package com.tpn.displaylauncher

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.tpn.displaylauncher.esphome.EsphomeSettings
import com.tpn.displaylauncher.esphome.discovery.AndroidDiscovery
import com.tpn.displaylauncher.esphome.discovery.EsphomeAdvertiser
import com.tpn.displaylauncher.esphome.entities.LauncherBackend
import com.tpn.displaylauncher.esphome.noise.NoiseKey
import com.tpn.displaylauncher.esphome.server.EsphomeServer
import com.tpn.displaylauncher.esphome.server.PortFallback
import com.tpn.displaylauncher.esphome.server.NoiseKeySource

/**
 * Foreground service that keeps the web server and the ESPHome server running. Each server's
 * lifecycle (idempotent starts, one cancellable retry path, teardown) is in a [ServerSupervisor];
 * this class supplies the Android parts. See docs/design/launcher-service.md.
 */
class LauncherService : Service() {

    private lateinit var supervisor: ServerSupervisor
    private lateinit var esphomeSupervisor: ServerSupervisor

    // The running ESPHome server and its mDNS record, for the ESPHome routes of the web server.
    @Volatile
    private var esphomeHandle: EsphomeHandle? = null

    // One handler for the periodic check and the supervisors' retries, so onDestroy can clear all.
    private val handler = Handler(Looper.getMainLooper())
    private val monitoringRunnable = object : Runnable {
        override fun run() {
            try {
                AppLauncher(applicationContext).cleanupOldApks()
                supervisor.reconcile()
                esphomeSupervisor.reconcile()
            } catch (e: Exception) {
                Log.e(TAG, "Error in server monitoring: ${e.message}", e)
            }

            // Check again in 60 seconds
            handler.postDelayed(this, MONITOR_INTERVAL_MS)
        }
    }

    /**
     * What the ESPHome routes of the web server ask for (CP8 of #38). The setting is saved first and
     * the supervisor then makes the server match it, so the answer says what is running now. The
     * key is read and replaced through the same store the ESPHome server asks at every handshake;
     * a replaced key is saved before any client is closed. Nothing here logs a key.
     */
    private val esphomeControl = object : EsphomeControl {
        private fun settings() = RemoteSettings.get(applicationContext)

        private fun live(): EsphomeHandle? = esphomeHandle?.takeIf { it.isAlive }

        override fun status(): EsphomeStatus {
            val settings = settings()
            val handle = live()
            return EsphomeStatus(
                enabled = settings.esphome.enabled,
                running = handle != null,
                name = settings.esphomeIdentity.identity().name,
                port = handle?.port ?: EsphomeSettings.PORT,
                clients = handle?.clientCount ?: 0,
            )
        }

        override fun setEnabled(enabled: Boolean): EsphomeStatus {
            settings().esphome.enabled = enabled
            esphomeSupervisor.reconcile()
            return status()
        }

        override fun key(): String = settings().esphomeKeys.getOrCreateText()

        override fun regenerateKey(): KeyChange {
            val key = settings().esphomeKeys.regenerate()
            val text = NoiseKey.encode(key)
            key.fill(0)
            // The new key is saved, so a client that comes back at once meets only the new key.
            val disconnected = live()?.disconnectClients() ?: 0
            return KeyChange(text, disconnected)
        }
    }

    companion object {
        private const val TAG = "LauncherService"
        const val NOTIFICATION_ID = 1
        const val CHANNEL_ID = "LauncherServiceChannel"
        const val PORT = 9091
        private const val MONITOR_INTERVAL_MS = 60_000L

        /** Sent by the settings overlay after the web server or ESPHome setting changes. */
        const val ACTION_APPLY_SETTINGS = "com.tpn.displaylauncher.APPLY_SETTINGS"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Some devices disable BootReceiver behind the app's back, which takes it out
    // of the BOOT_COMPLETED resolution set and stops the app ever starting at
    // boot. A shell cannot undo that for an app that is not test-only, and
    // reinstalling loses the app's adb key, but the app may set its own
    // components, so it is repaired here on every service start.
    private fun ensureBootReceiverEnabled() {
        try {
            val receiver = ComponentName(this, BootReceiver::class.java)
            // Anything that is not enabled, rather than the one disabled state:
            // DISABLED_USER and DISABLED_UNTIL_USED keep it out of the resolution
            // set just as surely, and DEFAULT means the manifest value, enabled.
            val state = packageManager.getComponentEnabledSetting(receiver)

            if (state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
                state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {

                packageManager.setComponentEnabledSetting(
                    receiver,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                Log.i(TAG, "BootReceiver was disabled by OS. Re-enabled it.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not check or re-enable BootReceiver", e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")

        ensureBootReceiverEnabled()
        createNotificationChannel()

        supervisor = ServerSupervisor(
            enabled = { RemoteSettings.get(applicationContext).webServerEnabled },
            prepare = { promoteToForeground() },
            bringUp = { startWebServer() },
            scheduler = HandlerScheduler(handler),
            onGiveUp = {
                Log.e(TAG, "Could not run in the foreground. Stopping the service.")
                stopSelf()
            },
            log = { message, error ->
                if (error != null) Log.e(TAG, message, error) else Log.w(TAG, message)
            },
        )

        // The ESPHome server runs when its own setting is on, whatever the web server setting is.
        // The service is already in the foreground by the time this supervisor runs, so it has
        // nothing to prepare and nothing to give up.
        esphomeSupervisor = ServerSupervisor(
            enabled = { RemoteSettings.get(applicationContext).esphome.enabled },
            prepare = {},
            bringUp = { startEsphomeServer() },
            scheduler = HandlerScheduler(handler),
            onGiveUp = {},
            log = { message, error ->
                if (error != null) Log.e(TAG, message, error) else Log.w(TAG, message)
            },
            label = "ESPHome server",
        )

        // Check the servers once a minute from now on
        handler.removeCallbacks(monitoringRunnable)
        handler.postDelayed(monitoringRunnable, MONITOR_INTERVAL_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service started")
        // Every start, including ACTION_APPLY_SETTINGS, applies the current on-device settings.
        // A healthy server is left running, so repeated starts do not rebind a port. The web
        // supervisor goes first: it puts the service in the foreground.
        supervisor.reconcile()
        if (!supervisor.gaveUp) esphomeSupervisor.reconcile()

        return if (supervisor.gaveUp) START_NOT_STICKY else START_STICKY
    }

    /** Goes (or stays) in the foreground and refreshes the notification. Throws if it cannot. */
    private fun promoteToForeground() {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            notificationIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val settings = RemoteSettings.get(applicationContext)
        val lines = mutableListOf(
            if (settings.webServerEnabled) "Web server running on port $PORT" else "Web server turned off"
        )
        if (settings.esphome.enabled) lines.add("ESPHome on port ${esphomeHandle?.takeIf { it.isAlive }?.port ?: EsphomeSettings.PORT}")

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Display Launcher")
            .setContentText(lines.joinToString(". "))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()

        // On Android 13+ (API 33), check if POST_NOTIFICATIONS is granted.
        // Note: We still call startForeground() regardless, as the OS requires it
        // to prevent foreground service timeout crashes, but the OS will safely
        // suppress the visual notification if the runtime permission is denied.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "POST_NOTIFICATIONS permission is not granted. Service will run, but notification display will be suppressed.")
        }

        startForeground(NOTIFICATION_ID, notification)
    }

    /** Redraws the notification, for example when the ESPHome server ends up on another port. */
    private fun refreshNotification() {
        try {
            promoteToForeground()
        } catch (e: Exception) {
            Log.w(TAG, "Could not refresh the notification", e)
        }
    }
    /** Creates and starts the web server. Throws if the port cannot be bound. */
    private fun startWebServer(): ManagedServer {
        val settings = RemoteSettings.get(applicationContext)
        settings.access.getOrCreateCode()

        val server = LauncherWebServer(
            port = PORT,
            actions = AppLauncher(applicationContext),
            access = settings.access,
            packageOpsEnabled = { settings.remotePackageOps },
            assets = { path -> readAsset(path) },
            tempDir = java.io.File(cacheDir, "http-tmp"),
            esphome = esphomeControl,
        )
        try {
            server.start()
        } catch (e: Exception) {
            runCatching { server.stop() }
            throw e
        }
        Log.d(TAG, "Web server started successfully")
        return WebServerHandle(server)
    }

    /**
     * Creates and starts the ESPHome server, then publishes its mDNS record. Throws if the port
     * cannot be bound, and then nothing is published. The connection is encrypted with the Noise
     * key from the private `remote_access` preferences (made on first use); the server asks for it
     * at the start of every handshake, so a key that was replaced applies to the next client.
     * Plaintext is allowed only in a debuggable build (the runtime check chosen in CP0, because
     * BuildConfig does not exist here), so a release build serves encrypted clients only and a
     * plaintext client gets ESPHome's reject. The entities use the same [AppLauncher] as the HTTP
     * routes and read the Remote install setting.
     *
     * The record is published after the port is open and removed before it is closed (CP7), so a
     * client that finds the device can always connect, and turning the feature off leaves no record.
     */
    private fun startEsphomeServer(): ManagedServer =
        PortFallback.firstFree(EsphomeSettings.PORT, PortFallback.DEFAULT_TRIES) { port -> startEsphomeServerOn(port) }

    /** Starts the ESPHome server and its mDNS record on one port. Throws a BindException when the port is busy. */
    private fun startEsphomeServerOn(port: Int): ManagedServer {
        val settings = RemoteSettings.get(applicationContext)
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val identity = settings.esphomeIdentity.identity()
        val server = EsphomeServer.start(
            identity = identity,
            port = port,
            limits = EsphomeServer.Limits(allowPlaintext = debuggable),
            backend = LauncherBackend(AppLauncher(applicationContext)) { settings.remotePackageOps },
            noiseKey = NoiseKeySource { settings.esphomeKeys.getOrCreate() },
            log = { message -> Log.w(TAG, message) },
        )
        Log.d(TAG, "ESPHome server started on port ${server.port}")
        if (server.port != EsphomeSettings.PORT) {
            Log.w(TAG, "Port ${EsphomeSettings.PORT} is in use, so ESPHome listens on port ${server.port}")
        }

        // Discovery never stops the server: a device that cannot publish its record can still be added by address.
        val advertiser = try {
            AndroidDiscovery.advertiser(
                context = applicationContext,
                identity = identity,
                port = server.port,
                scheduler = HandlerScheduler(handler),
                log = { message -> Log.i(TAG, message) },
            )?.also { it.start() }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not publish the mDNS record", e)
            null
        }
        return EsphomeHandle(server, advertiser).also {
            esphomeHandle = it
            refreshNotification()
        }
    }

    private fun readAsset(path: String): String? = try {
        assets.open(path).bufferedReader().use { it.readText() }
    } catch (e: java.io.IOException) {
        Log.e(TAG, "Missing web asset $path")
        null
    }

    private fun createNotificationChannel() {
        val serviceChannel = NotificationChannel(
            CHANNEL_ID,
            "Display Launcher Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the web server and the ESPHome server running"
            setShowBadge(false)
        }

        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(serviceChannel)
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "Service destroyed")

        // Clear the periodic check and any pending retry, then stop the servers.
        handler.removeCallbacksAndMessages(null)
        if (::supervisor.isInitialized) supervisor.shutdown()
        if (::esphomeSupervisor.isInitialized) esphomeSupervisor.shutdown()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // From Android 12 the alarm cannot start a foreground service, so it would only be refused;
        // START_STICKY, boot and the app's own update (BootReceiver) start the service instead.
        if (!restartAlarmWorks(Build.VERSION.SDK_INT)) return
        Log.d(TAG, "Task removed, restarting service")

        // Restart the service
        val restartServiceIntent = Intent(applicationContext, this::class.java)
        // A foreground start: from Android 8 a plain service start from the background is refused.
        val restartServicePendingIntent = PendingIntent.getForegroundService(
            applicationContext,
            1,
            restartServiceIntent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmService = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmService.set(
            AlarmManager.ELAPSED_REALTIME,
            android.os.SystemClock.elapsedRealtime() + 1000,
            restartServicePendingIntent
        )
    }
}

/** Backs [ServerSupervisor]'s retry with the service's main-thread handler. */
private class HandlerScheduler(private val handler: Handler) : Scheduler {
    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
        val runnable = Runnable { task() }
        handler.postDelayed(runnable, delayMs)
        return Cancellable { handler.removeCallbacks(runnable) }
    }
}

/** Lets the supervisor watch and stop a started [LauncherWebServer]. */
private class WebServerHandle(private val server: LauncherWebServer) : ManagedServer {
    override val isAlive: Boolean get() = server.isAlive
    override fun stop() = server.stop()
}

/**
 * The ESPHome server and its mDNS record as one thing to supervise. The record goes first when it
 * stops, so nothing points at a closed port, and a failure to remove it never keeps the server open.
 * It also gives the ESPHome routes the number of connected clients and a way to close them all.
 */
private class EsphomeHandle(
    private val server: EsphomeServer,
    private val advertiser: EsphomeAdvertiser?
) : ManagedServer {
    override val isAlive: Boolean get() = server.isAlive

    val clientCount: Int get() = server.clientCount

    val port: Int get() = server.port

    fun disconnectClients(): Int = server.disconnectClients()

    override fun stop() {
        try {
            advertiser?.stop()
        } finally {
            server.stop()
        }
    }
}

/** Whether the alarm set in [LauncherService.onTaskRemoved] can start the service on this Android version. */
internal fun restartAlarmWorks(sdk: Int): Boolean = sdk < Build.VERSION_CODES.S
