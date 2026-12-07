package com.tpn.displaylauncher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.core.content.edit
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : ComponentActivity() {

    private companion object {
        // Overlay buttons, in D-pad order. Apps follow at index BUTTON_COUNT.
        const val BTN_SET_DEFAULT = 0
        const val BTN_ANDROID_SETTINGS = 1
        const val BTN_NEW_CODE = 2
        const val BTN_WEB_SERVER = 3
        const val BTN_REMOTE_INSTALL = 4
        const val BTN_HIDE = 5
        const val BUTTON_COUNT = 6
    }

    private lateinit var appLauncher: AppLauncher
    private lateinit var settings: RemoteSettings
    private lateinit var launcherService: Intent

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        appLauncher = AppLauncher(this)
        appLauncher.cleanupOldApks()
        settings = RemoteSettings.get(this)

        launcherService = Intent(this, LauncherService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(launcherService)
        } else {
            startService(launcherService)
        }

        setContent {
            LauncherUI()
        }
    }

    /** Asks the service to apply the web server setting now. */
    private fun applyServiceSettings() {
        val intent = Intent(this, LauncherService::class.java).setAction(LauncherService.ACTION_APPLY_SETTINGS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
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

        val allApps = remember { mutableStateOf(appLauncher.getInstalledApps()) }
        val totalItems = BUTTON_COUNT + allApps.value.size
        val ipAddress = remember { getLocalIpAddress() }
        var accessCode by remember { mutableStateOf(settings.access.getOrCreateCode()) }
        var webServerOn by remember { mutableStateOf(settings.webServerEnabled) }
        var remoteInstallOn by remember { mutableStateOf(settings.remotePackageOps) }
        var confirmNewCode by remember { mutableStateOf(false) }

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
                BTN_HIDE -> showUI = false
            }
        }

        LaunchedEffect(showUI) {
            if (showUI && !hasSeenUI) {
                prefs.edit { putBoolean("has_seen_ui", true) }
                hasSeenUI = true
            }
            if (!showUI) confirmNewCode = false
            if (showUI) {
                accessCode = settings.access.getOrCreateCode()
                try {
                    focusRequester.requestFocus()
                } catch (e: Exception) {
                    // Ignore if node is not attached
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (showUI) Color(0xFF667eea) else Color.Black)
                .focusRequester(focusRequester)
                .onKeyEvent { keyEvent ->
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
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
                                if (showUI && selectedIndex in 1 until BUTTON_COUNT) {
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
                                } else false
                            }
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                if (showUI) {
                                    when (selectedIndex) {
                                        in 0 until BUTTON_COUNT -> {
                                            activate(selectedIndex)
                                            true
                                        }
                                        else -> {
                                            val appIndex = selectedIndex - BUTTON_COUNT
                                            if (appIndex in allApps.value.indices) {
                                                appLauncher.launchApp(allApps.value[appIndex].packageName)
                                                showUI = false
                                            }
                                            true
                                        }
                                    }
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
                            Text(
                                text = "🚀 Display Launcher",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = if (webServerOn) "http://$ipAddress:${LauncherService.PORT}" else "Web server off",
                                fontSize = 13.sp,
                                color = Color.White.copy(alpha = 0.7f),
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = "Access code: ${formatCode(accessCode)}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        OverlayButton(BTN_HIDE, selectedIndex, "Hide UI") { activate(BTN_HIDE) }
                    }

                    HorizontalDivider(
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.3f),
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(allApps.value) { index, app ->
                            val itemIndex = index + BUTTON_COUNT
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .background(
                                            if (itemIndex == selectedIndex) Color.White.copy(alpha = 0.2f)
                                            else Color.Transparent
                                        )
                                        .border(
                                            width = if (itemIndex == selectedIndex) 2.dp else 0.dp,
                                            color = if (itemIndex == selectedIndex) Color.White else Color.Transparent
                                        )
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = app.name,
                                            fontSize = 18.sp,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = app.packageName,
                                            fontSize = 12.sp,
                                            color = Color.White.copy(alpha = 0.7f)
                                        )
                                    }
                                }
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = Color.White.copy(alpha = 0.2f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun OverlayButton(index: Int, selectedIndex: Int, label: String, onClick: () -> Unit) {
        val selected = index == selectedIndex
        Button(
            onClick = onClick,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.border(
                width = if (selected) 3.dp else 0.dp,
                color = if (selected) Color.White else Color.Transparent
            ),
            colors = if (selected) {
                ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.3f))
            } else {
                ButtonDefaults.buttonColors()
            }
        ) {
            Text(label, fontSize = 13.sp)
        }
    }
}
