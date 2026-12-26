package com.tpn.displaylauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Overlay colors, in one place. The overlay is a dark neutral surface with off-white text and one
 * muted accent. Body text on [Background] and on [ButtonFill] is well above 4.5:1.
 */
private object OverlayPalette {
    val Background = Color(0xFF111418)
    val Text = Color(0xFFE8EAED)
    val TextSecondary = Text.copy(alpha = 0.7f)
    val Accent = Color(0xFF8AA4D6)
    val ButtonFill = Color(0xFF2A3240)
    val Divider = Text.copy(alpha = 0.16f)
    val Message = Color(0xFFF2B8B5)
    val MessageFill = Color(0xFF2B1F1F)

    // The Uninstall button once it has been pressed a first time. Text on it is about 6.5:1.
    val DangerFill = Color(0xFF8C1D18)

    val Scheme = darkColorScheme(
        primary = Accent,
        onPrimary = Background,
        background = Background,
        onBackground = Text,
        surface = Background,
        onSurface = Text,
    )
}

class MainActivity : ComponentActivity() {

    companion object {
        /**
         * True from onStart to onStop. While the launcher is on screen Android lets the app start
         * activities from the background, so [BackgroundLaunch] reads this. There is one instance
         * (singleTask), so a flag is enough.
         */
        @Volatile
        var isVisible = false
            private set

        // Overlay buttons, in D-pad order. Apps follow at index BUTTON_COUNT.
        private const val BTN_SET_DEFAULT = 0
        private const val BTN_ANDROID_SETTINGS = 1
        private const val BTN_NEW_CODE = 2
        private const val BTN_WEB_SERVER = 3
        private const val BTN_REMOTE_INSTALL = 4
        private const val BTN_ESPHOME = 5
        private const val BTN_HIDE = 6
        private const val BUTTON_COUNT = 7

        // How long the failed-launch message stays up.
        private const val MESSAGE_MS = 4000L

        // How long an Uninstall button that was pressed once waits for the second press.
        private const val UNINSTALL_ARM_MS = 3000L

        // A package change often arrives as several broadcasts; wait for them to settle.
        private const val REFRESH_DEBOUNCE_MS = 200L
    }

    private lateinit var appLauncher: AppLauncher
    private lateinit var settings: RemoteSettings
    private lateinit var launcherService: Intent

    // Bumped on resume and on every package broadcast. The overlay re-reads the app list when it changes.
    private var appListVersion by mutableIntStateOf(0)
    private var packageReceiverRegistered = false
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            appListVersion++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        appLauncher = AppLauncher(this)
        appLauncher.cleanupOldApks()
        settings = RemoteSettings.get(this)

        launcherService = Intent(this, LauncherService::class.java)
        startForegroundService(launcherService)

        setContent {
            MaterialTheme(colorScheme = OverlayPalette.Scheme) {
                LauncherUI()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
        // Installs and removals started from the web interface land here while the overlay is open.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        packageReceiverRegistered = true
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the system install or uninstall screen.
        appListVersion++
    }

    override fun onStop() {
        isVisible = false
        if (packageReceiverRegistered) {
            unregisterReceiver(packageReceiver)
            packageReceiverRegistered = false
        }
        super.onStop()
    }

    /** Asks the service to apply the web server and ESPHome settings now. */
    private fun applyServiceSettings() {
        val intent = Intent(this, LauncherService::class.java).setAction(LauncherService.ACTION_APPLY_SETTINGS)
        startForegroundService(intent)
    }

    private fun openHomeSettings() {
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun formatCode(code: String) = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (!address.isLoopbackAddress && address is Inet4Address) {
                        return address.hostAddress ?: "Unknown"
                    }
                }
            }
        } catch (e: Exception) {
            // Ignore exception
        }
        return "Offline"
    }

    @Composable
    fun LauncherUI() {
        val prefs = remember { getSharedPreferences("launcher_prefs", Context.MODE_PRIVATE) }
        var hasSeenUI by remember { mutableStateOf(prefs.getBoolean("has_seen_ui", false)) }
        var showUI by remember { mutableStateOf(false) }
        var lastTapTime by remember { mutableLongStateOf(0L) }
        var tapCount by remember { mutableIntStateOf(0) }
        var selectedIndex by remember { mutableIntStateOf(0) }
        val listState = rememberLazyListState()
        val coroutineScope = rememberCoroutineScope()

        val focusRequester = remember { FocusRequester() }

        // Filled off the main thread: queryIntentActivities can be slow on a device with many apps.
        val allApps = remember { mutableStateOf(emptyList<AppInfo>()) }
        val totalItems = BUTTON_COUNT + allApps.value.size
        val ipAddress = remember { getLocalIpAddress() }
        var accessCode by remember { mutableStateOf(settings.access.getOrCreateCode()) }
        var webServerOn by remember { mutableStateOf(settings.webServerEnabled) }
        var remoteInstallOn by remember { mutableStateOf(settings.remotePackageOps) }
        var esphomeOn by remember { mutableStateOf(settings.esphome.enabled) }
        var confirmNewCode by remember { mutableStateOf(false) }
        var launchMessage by remember { mutableStateOf<String?>(null) }

        // The selected app row can have its Uninstall button selected. D-pad right gets there, and left
        // goes back to the row. Up and down always move between rows, so they never stop on the button.
        var uninstallFocused by remember { mutableStateOf(false) }
        // The package whose Uninstall button was pressed once. A second press starts the uninstall.
        var armedUninstall by remember { mutableStateOf<String?>(null) }

        // Runs a button's action; used by touch and by the D-pad.
        fun activate(button: Int) {
            if (button != BTN_NEW_CODE) confirmNewCode = false
            when (button) {
                BTN_SET_DEFAULT -> openHomeSettings()
                BTN_ANDROID_SETTINGS -> startActivity(Intent(Settings.ACTION_SETTINGS))
                BTN_NEW_CODE -> {
                    if (confirmNewCode) {
                        accessCode = settings.access.regenerateCode()
                        confirmNewCode = false
                    } else {
                        confirmNewCode = true
                    }
                }
                BTN_WEB_SERVER -> {
                    webServerOn = !webServerOn
                    settings.webServerEnabled = webServerOn
                    applyServiceSettings()
                }
                BTN_REMOTE_INSTALL -> {
                    remoteInstallOn = !remoteInstallOn
                    settings.remotePackageOps = remoteInstallOn
                }
                BTN_ESPHOME -> {
                    esphomeOn = !esphomeOn
                    settings.esphome.enabled = esphomeOn
                    applyServiceSettings()
                }
                BTN_HIDE -> showUI = false
            }
        }

        // Launches the app at appIndex in the app list. Used by tap, center, Enter and A, so they
        // all end the same way: the overlay hides only when the launch worked.
        fun launchAppAt(appIndex: Int) {
            val app = allApps.value.getOrNull(appIndex) ?: return
            if (appLauncher.launchApp(app.packageName) == ActionResult.Done) {
                launchMessage = null
                showUI = false
            } else {
                launchMessage = "Couldn't open ${app.name}"
            }
        }

        // The first press of an app's Uninstall button arms it, and a second press starts the uninstall.
        // Android still asks for its own confirmation on screen, which someone has to accept there.
        fun uninstallAppAt(appIndex: Int) {
            val app = allApps.value.getOrNull(appIndex) ?: return
            if (armedUninstall != app.packageName) {
                armedUninstall = app.packageName
                return
            }
            armedUninstall = null
            if (appLauncher.uninstallApp(app.packageName) != ActionResult.ConfirmationRequested) {
                launchMessage = "Couldn't uninstall ${app.name}"
            }
        }

        // Publishes a freshly read list and keeps the selection on the same app. If that app is
        // gone, the index is clamped to the new list. Runs on the main thread.
        fun publishApps(fresh: List<AppInfo>) {
            if (fresh == allApps.value) return
            val selectedPackage = allApps.value.getOrNull(selectedIndex - BUTTON_COUNT)?.packageName
            allApps.value = fresh
            if (selectedIndex >= BUTTON_COUNT) {
                val moved = selectedPackage
                    ?.let { pkg -> fresh.indexOfFirst { it.packageName == pkg } }
                    ?.takeIf { it >= 0 }
                if (moved == null) {
                    // The selected app is gone, for example after an uninstall.
                    uninstallFocused = false
                    armedUninstall = null
                }
                selectedIndex = when {
                    moved != null -> BUTTON_COUNT + moved
                    fresh.isEmpty() -> BUTTON_COUNT - 1
                    else -> selectedIndex.coerceAtMost(BUTTON_COUNT + fresh.size - 1)
                }
            }
        }

        // First read, as soon as the activity starts.
        LaunchedEffect(Unit) {
            publishApps(withContext(Dispatchers.Default) { appLauncher.getInstalledApps() })
        }

        // Re-read while the overlay is open: when it opens, on resume and on package changes. A newer
        // change restarts this effect, which drops the read in flight.
        LaunchedEffect(showUI, appListVersion) {
            if (!showUI) return@LaunchedEffect
            delay(REFRESH_DEBOUNCE_MS)
            publishApps(withContext(Dispatchers.Default) { appLauncher.getInstalledApps() })
        }

        LaunchedEffect(showUI) {
            if (showUI && !hasSeenUI) {
                prefs.edit { putBoolean("has_seen_ui", true) }
                hasSeenUI = true
            }
            if (!showUI) {
                confirmNewCode = false
                uninstallFocused = false
                armedUninstall = null
            }
            launchMessage = null
            if (showUI) {
                accessCode = settings.access.getOrCreateCode()
                esphomeOn = settings.esphome.enabled
                try {
                    focusRequester.requestFocus()
                } catch (e: Exception) {
                    // Ignore if node is not attached
                }
            }
        }

        LaunchedEffect(launchMessage) {
            if (launchMessage != null) {
                delay(MESSAGE_MS)
                launchMessage = null
            }
        }

        // An Uninstall button that is not pressed a second time goes back to normal.
        LaunchedEffect(armedUninstall) {
            if (armedUninstall != null) {
                delay(UNINSTALL_ARM_MS)
                armedUninstall = null
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (showUI) OverlayPalette.Background else Color.Black)
                .focusRequester(focusRequester)
                .onKeyEvent { keyEvent ->
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                        launchMessage = null
                        when (keyEvent.nativeKeyEvent.keyCode) {
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (!showUI) {
                                    val currentTime = System.currentTimeMillis()
                                    if (currentTime - lastTapTime < 1000) {
                                        tapCount++
                                        if (tapCount >= 3) {
                                            showUI = true
                                            tapCount = 0
                                            selectedIndex = 0
                                            return@onKeyEvent true
                                        }
                                    } else {
                                        tapCount = 1
                                    }
                                    lastTapTime = currentTime
                                    true
                                } else {
                                    confirmNewCode = false
                                    uninstallFocused = false
                                    armedUninstall = null
                                    if (selectedIndex < BUTTON_COUNT) {
                                        selectedIndex = BUTTON_COUNT
                                        coroutineScope.launch {
                                            listState.animateScrollToItem(0)
                                        }
                                    } else {
                                        selectedIndex = (selectedIndex + 1).coerceAtMost(totalItems - 1)
                                        coroutineScope.launch {
                                            listState.animateScrollToItem((selectedIndex - BUTTON_COUNT).coerceAtLeast(0))
                                        }
                                    }
                                    true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (showUI) {
                                    confirmNewCode = false
                                    uninstallFocused = false
                                    armedUninstall = null
                                    if (selectedIndex == BUTTON_COUNT) {
                                        selectedIndex = 0
                                    } else if (selectedIndex > BUTTON_COUNT) {
                                        selectedIndex -= 1
                                        coroutineScope.launch {
                                            listState.animateScrollToItem((selectedIndex - BUTTON_COUNT).coerceAtLeast(0))
                                        }
                                    }
                                    true
                                } else false
                            }
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (showUI && uninstallFocused) {
                                    // Back from the Uninstall button to its app row.
                                    uninstallFocused = false
                                    armedUninstall = null
                                    true
                                } else if (showUI && selectedIndex in 1 until BUTTON_COUNT) {
                                    confirmNewCode = false
                                    selectedIndex -= 1
                                    true
                                } else false
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (showUI && selectedIndex < BUTTON_COUNT - 1) {
                                    confirmNewCode = false
                                    selectedIndex += 1
                                    true
                                } else if (showUI && selectedIndex >= BUTTON_COUNT && !uninstallFocused &&
                                    allApps.value.getOrNull(selectedIndex - BUTTON_COUNT) != null
                                ) {
                                    // From an app row to its Uninstall button, the only way to reach it by key.
                                    uninstallFocused = true
                                    true
                                } else false
                            }
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER,
                            KeyEvent.KEYCODE_BUTTON_A -> {
                                if (showUI) {
                                    if (selectedIndex in 0 until BUTTON_COUNT) {
                                        activate(selectedIndex)
                                    } else if (uninstallFocused) {
                                        uninstallAppAt(selectedIndex - BUTTON_COUNT)
                                    } else {
                                        launchAppAt(selectedIndex - BUTTON_COUNT)
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                            KeyEvent.KEYCODE_BACK -> {
                                if (showUI) {
                                    showUI = false
                                    true
                                } else false
                            }
                            else -> false
                        }
                    } else {
                        false
                    }
                }
                .then(
                    if (!showUI) {
                        Modifier.pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val centerX = size.width / 2f
                                val centerY = size.height / 2f
                                val tapRadius = 200f

                                val distance = kotlin.math.sqrt(
                                    (offset.x - centerX) * (offset.x - centerX) +
                                            (offset.y - centerY) * (offset.y - centerY)
                                )

                                if (distance <= tapRadius) {
                                    val currentTime = System.currentTimeMillis()
                                    if (currentTime - lastTapTime < 1000) {
                                        tapCount++
                                        if (tapCount >= 3) {
                                            showUI = true
                                            tapCount = 0
                                        }
                                    } else {
                                        tapCount = 1
                                    }
                                    lastTapTime = currentTime
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .focusable()
        ) {
            if (!showUI && !hasSeenUI) {
                Text(
                    text = "Press DPAD DOWN 3x to show settings",
                    color = Color.White.copy(alpha = 0.3f),
                    fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            if (showUI) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(painter = painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(44.dp))
                            Text(text = "Display Launcher",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = OverlayPalette.Text
                            )
                            Text(
                                text = if (webServerOn) "http://$ipAddress:${LauncherService.PORT}" else "Web server off",
                                fontSize = 13.sp,
                                color = OverlayPalette.TextSecondary,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = "Access code: ${formatCode(accessCode)}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = OverlayPalette.Text
                        )
                    }

                    // The buttons are centered when they fit. When they do not, the row is as wide as its
                    // content and scrolls, so the width of this box is the minimum width of the row.
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .widthIn(min = maxWidth),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OverlayButton(BTN_SET_DEFAULT, selectedIndex, "Set Default") { activate(BTN_SET_DEFAULT) }
                            OverlayButton(BTN_ANDROID_SETTINGS, selectedIndex, "Android Settings") { activate(BTN_ANDROID_SETTINGS) }
                            OverlayButton(BTN_NEW_CODE, selectedIndex, if (confirmNewCode) "Press again: new code" else "New code") {
                                activate(BTN_NEW_CODE)
                            }
                            OverlayButton(BTN_WEB_SERVER, selectedIndex, if (webServerOn) "Web server: On" else "Web server: Off") {
                                activate(BTN_WEB_SERVER)
                            }
                            OverlayButton(BTN_REMOTE_INSTALL, selectedIndex, if (remoteInstallOn) "Remote install: On" else "Remote install: Off") {
                                activate(BTN_REMOTE_INSTALL)
                            }
                            OverlayButton(BTN_ESPHOME, selectedIndex, if (esphomeOn) "ESPHome: On" else "ESPHome: Off") {
                                activate(BTN_ESPHOME)
                            }
                            OverlayButton(BTN_HIDE, selectedIndex, "Hide UI") { activate(BTN_HIDE) }
                        }
                    }

                    HorizontalDivider(
                        thickness = 1.dp,
                        color = OverlayPalette.Divider,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        // Keyed by package so the scroll position follows an app when the list changes around it.
                        itemsIndexed(allApps.value, key = { _, app -> app.packageName }) { index, app ->
                            val itemIndex = index + BUTTON_COUNT
                            val selected = itemIndex == selectedIndex
                            val rowShape = RoundedCornerShape(6.dp)
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pointerInput(app.packageName) {
                                            detectTapGestures {
                                                selectedIndex = itemIndex
                                                uninstallFocused = false
                                                armedUninstall = null
                                                launchAppAt(index)
                                            }
                                        }
                                        .padding(vertical = 6.dp)
                                        .background(
                                            if (selected) OverlayPalette.Accent.copy(alpha = 0.16f)
                                            else Color.Transparent,
                                            rowShape
                                        )
                                        .border(
                                            width = if (selected) 1.dp else 0.dp,
                                            color = if (selected) OverlayPalette.Accent else Color.Transparent,
                                            shape = rowShape
                                        )
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // The icon is read off the main thread. Until it arrives, a plain square holds its place.
                                    AppIcon(
                                        packageName = app.packageName,
                                        load = { appLauncher.loadIconBitmap(it) },
                                        placeholder = OverlayPalette.Divider
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = app.name,
                                            fontSize = 18.sp,
                                            color = OverlayPalette.Text,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = app.packageName,
                                            fontSize = 12.sp,
                                            color = OverlayPalette.TextSecondary
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    // A tap on the button selects it and counts as a press. The row's own tap
                                    // handler does not see it, because the button handles the touch first.
                                    UninstallButton(
                                        focused = selected && uninstallFocused,
                                        armed = armedUninstall == app.packageName,
                                    ) {
                                        selectedIndex = itemIndex
                                        uninstallFocused = true
                                        uninstallAppAt(index)
                                    }
                                }
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = OverlayPalette.Divider
                                )
                            }
                        }
                    }
                }

                launchMessage?.let { message ->
                    Text(
                        text = message,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = OverlayPalette.Message,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(24.dp)
                            .background(OverlayPalette.MessageFill, RoundedCornerShape(8.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }

    /**
     * The Uninstall button at the right of an app row. It is drawn by hand, not as a Material button,
     * so it never takes keyboard focus: the D-pad is handled for the whole screen, and [focused] says
     * whether the selection is on this button. It is outlined while selected and turns red once it has
     * been pressed a first time.
     */
    @Composable
    private fun UninstallButton(focused: Boolean, armed: Boolean, onClick: () -> Unit) {
        val shape = RoundedCornerShape(8.dp)
        val currentOnClick by rememberUpdatedState(onClick)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .pointerInput(Unit) { detectTapGestures { currentOnClick() } }
                .background(if (armed) OverlayPalette.DangerFill else OverlayPalette.ButtonFill, shape)
                .border(
                    width = if (focused) 1.5.dp else 0.dp,
                    color = if (focused) OverlayPalette.Accent else Color.Transparent,
                    shape = shape
                )
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                text = if (armed) "Press again" else "Uninstall",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (armed) OverlayPalette.Text else OverlayPalette.Message
            )
        }
    }

    @Composable
    private fun OverlayButton(index: Int, selectedIndex: Int, label: String, onClick: () -> Unit) {
        val selected = index == selectedIndex
        Button(
            onClick = onClick,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            // The outline is the button's own border, so it follows the button's shape and size.
            // A Modifier.border on the outside wrapped the extra space Material adds around a
            // button to make a 48 dp touch target, which left a strip of background above and
            // below the button and gave the outline the radius of the taller box.
            border = if (selected) BorderStroke(1.5.dp, OverlayPalette.Accent) else null,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (selected) OverlayPalette.Accent.copy(alpha = 0.28f) else OverlayPalette.ButtonFill,
                contentColor = OverlayPalette.Text
            )
        ) {
            Text(label, fontSize = 13.sp)
        }
    }
}
