package com.benzos.kovetft

import com.benzos.kovetft.core.*

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private object K {
    val bg = Color(0xFF0B0D10)
    val panel = Color(0xFF12161C)
    val panel2 = Color(0xFF171C24)
    val line = Color(0xFF252D38)
    val text = Color(0xFFF1F5F9)
    val muted = Color(0xFF8A97A8)
    val dim = Color(0xFF5E6B7B)
    val accent = Color(0xFFFFB300)
    val red = Color(0xFFE8503A)
    val green = Color(0xFF3DDC97)
    val blue = Color(0xFF58A6FF)
    val purple = Color(0xFFB48CFF)
    val logBg = Color(0xFF07090B)
}

object Lang {
    var ka by mutableStateOf(true)
    fun t(k: String, e: String): String = if (ka) k else e
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KoveBle.init(applicationContext)
        KoveMirror.setFill(getSharedPreferences("kove_tft", Context.MODE_PRIVATE).getBoolean("fill_screen", false))
        KoveRemote.configure(BuildConfig.KOVE_INGEST_URL, BuildConfig.KOVE_INGEST_KEY, BuildConfig.VERSION_NAME)
        KoveRemote.start(applicationContext)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = K.accent,
                    background = K.bg,
                    surface = K.panel,
                    onSurface = K.text,
                    onBackground = K.text,
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = K.bg) {
                    KoveTftApp()
                }
            }
        }
    }
}

private fun formatOdo(km: Int): String = if (km <= 0) "—" else String.format(Locale.US, "%,d", km)
private fun formatTime(ts: Long): String =
    if (ts <= 0) "—" else SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ts))

@Composable
private fun KoveTftApp() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("kove_tft", Context.MODE_PRIVATE) }
    var keepOn by rememberSaveable { mutableStateOf(false) }
    var pendingDevice by remember { mutableStateOf<BluetoothDevice?>(null) }
    var ssid by rememberSaveable { mutableStateOf(prefs.getString("wifi_ssid", "") ?: "") }
    var pass by remember { mutableStateOf(prefs.getString("wifi_pass", "") ?: "") }
    var pendingMirror by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var autoTried by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(KoveBle.deviceName) {
        if (ssid.isBlank() && KoveBle.deviceName.startsWith("CQKY", ignoreCase = true)) {
            ssid = KoveBle.deviceName
        }
    }

    val activity = ctx as? Activity
    LaunchedEffect(KoveMirror.active, KoveMirror.fillScreen) {
        if (activity != null) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            if (KoveMirror.active && KoveMirror.fillScreen) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!autoTried) {
            autoTried = true
            if (KoveBle.lastDeviceAddress.isNotBlank() && KoveBle.hasScanPermissions(ctx) &&
                !KoveBle.connected && !KoveBle.connecting) {
                LogStore.add("SYS", "app opened → auto-connect last ${KoveBle.lastDeviceName.ifBlank { "Kove TFT" }}")
                KoveTftService.start(ctx)
                KoveBle.connectLast()
            }
        }
    }

    fun neededPerms(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        list.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    val mpm = remember { ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager }
    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showQr = true else LogStore.add("ERR", "Camera permission denied — QR scan unavailable")
    }
    val captureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            LogStore.add("MIRROR", "screen capture consent granted → starting mirror")
            KoveTftService.startMirror(ctx, res.resultCode, res.data!!, ssid.trim(), pass)
        } else {
            LogStore.add("MIRROR", "screen capture consent cancelled")
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        val bleOk = if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        if (pendingMirror) {
            pendingMirror = false
            if (KoveWifi.hasPermissions(ctx) && bleOk && KoveBle.connected && ssid.isNotBlank()) {
                captureLauncher.launch(mpm.createScreenCaptureIntent())
            } else {
                LogStore.add("ERR", "Wi-Fi permission denied — local-only Wi-Fi requires Nearby Wi-Fi/Location")
            }
        } else if (bleOk && KoveBle.hasScanPermissions(ctx)) {
            val d = pendingDevice
            if (d != null) {
                pendingDevice = null
                KoveTftService.start(ctx)
                KoveBle.connect(d)
            } else {
                KoveBle.startScan()
            }
        } else {
            KoveBle.status = "Bluetooth permission denied"
            LogStore.add("ERR", "Bluetooth permission denied")
        }
    }

    fun askThen(action: () -> Unit) {
        if (KoveBle.hasScanPermissions(ctx)) action() else {
            permLauncher.launch(neededPerms())
        }
    }

    fun startScan() = askThen { KoveBle.startScan() }
    fun connectTo(dev: BluetoothDevice) = askThen {
        KoveTftService.start(ctx)
        KoveBle.connect(dev)
    }
    fun startMirror() {
        if (!KoveBle.connected) {
            KoveBle.status = "First connect Kove BLE"
            LogStore.add("ERR", "Mirror: BLE not connected")
            return
        }
        prefs.edit().putString("wifi_ssid", ssid.trim()).putString("wifi_pass", pass).apply()
        if (ssid.isBlank()) {
            LogStore.add("ERR", "Mirror: Wi-Fi SSID is empty")
            return
        }
        if (!KoveWifi.hasPermissions(ctx) || !KoveBle.hasScanPermissions(ctx)) {
            pendingMirror = true
            permLauncher.launch(neededPerms())
            return
        }
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    Column(Modifier.fillMaxSize().background(K.bg)) {
        TopBar(
            keepOn = keepOn,
            onToggleKeepOn = { keepOn = !keepOn },
        )
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            val wide = maxWidth >= 700.dp
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.width(370.dp).fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(end = 8.dp, bottom = 8.dp)
                    ) {
                        Spacer(Modifier.height(8.dp))
                        ConnectionPanel(
                            onScan = { startScan() },
                            onStopScan = { KoveBle.stopScan() },
                            onConnect = { connectTo(it) },
                            onConnectLast = { askThen { if (KoveBle.connectLast()) KoveTftService.start(ctx) } },
                        )
                        Spacer(Modifier.height(8.dp))
                        TelemetryPanel()
                        Spacer(Modifier.height(8.dp))
                        InfoPanel()
                        Spacer(Modifier.height(8.dp))
                        ActionsPanel()
                        Spacer(Modifier.height(8.dp))
                        MirrorPanel(
                            ssid = ssid, pass = pass,
                            onSsid = { ssid = it }, onPass = { pass = it },
                            onStart = { startMirror() },
                            onStop = { KoveTftService.stopMirror(ctx) },
                            onQr = {
                                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showQr = true
                                else cameraPermLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onFill = {
                                val n = !KoveMirror.fillScreen
                                KoveMirror.setFill(n)
                                prefs.edit().putBoolean("fill_screen", n).apply()
                                LogStore.add("MIRROR", if (n) "FILL on — center-crop fullscreen (phone must be landscape)" else "FILL off — direct projection")
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    LogPanel(Modifier.weight(1f).fillMaxHeight().padding(top = 8.dp, bottom = 8.dp))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 430.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Spacer(Modifier.height(8.dp))
                        ConnectionPanel(
                            onScan = { startScan() },
                            onStopScan = { KoveBle.stopScan() },
                            onConnect = { connectTo(it) },
                            onConnectLast = { askThen { if (KoveBle.connectLast()) KoveTftService.start(ctx) } },
                        )
                        Spacer(Modifier.height(8.dp))
                        TelemetryPanel()
                        Spacer(Modifier.height(8.dp))
                        InfoPanel()
                        Spacer(Modifier.height(8.dp))
                        ActionsPanel()
                        Spacer(Modifier.height(8.dp))
                        MirrorPanel(
                            ssid = ssid, pass = pass,
                            onSsid = { ssid = it }, onPass = { pass = it },
                            onStart = { startMirror() },
                            onStop = { KoveTftService.stopMirror(ctx) },
                            onQr = {
                                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showQr = true
                                else cameraPermLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onFill = {
                                val n = !KoveMirror.fillScreen
                                KoveMirror.setFill(n)
                                prefs.edit().putBoolean("fill_screen", n).apply()
                                LogStore.add("MIRROR", if (n) "FILL on — center-crop fullscreen (phone must be landscape)" else "FILL off — direct projection")
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    LogPanel(Modifier.weight(1f).fillMaxWidth().padding(bottom = 8.dp))
                }
            }
        }
    }
    if (showQr) {
        QrScannerDialog(
            onResult = { text ->
                showQr = false
                val parsed = KoveQr.parse(text)
                if (parsed != null) {
                    ssid = parsed.first
                    pass = parsed.second
                    prefs.edit().putString("wifi_ssid", ssid).putString("wifi_pass", pass).apply()
                    LogStore.add("WIFI", "QR parsed: ssid=${parsed.first} password=${if (parsed.second.isBlank()) "none" else "set"}")
                } else {
                    LogStore.add("ERR", "QR is not a Kove Wi-Fi code")
                }
            },
            onDismiss = { showQr = false },
        )
    }
}

@Composable
private fun TopBar(keepOn: Boolean, onToggleKeepOn: () -> Unit) {
    val connected = KoveBle.connected
    val busy = KoveBle.connecting || KoveBle.scanning
    val dot = when { connected -> K.green; busy -> K.accent; else -> K.dim }
    Row(
        Modifier.fillMaxWidth().background(K.panel).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).background(dot, RoundedCornerShape(5.dp)))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text("KOVE TFT", color = K.text, fontSize = 15.sp, fontWeight = FontWeight.Black, letterSpacing = 1.6.sp)
            Text(
                (if (connected) "LIVE · ${KoveBle.deviceName} · ${KoveBle.speed} km/h"
                else if (busy) KoveBle.status
                else Lang.t("ლაივ დიაგნოსტიკა · მზადაა", "live diagnostics · idle")) +
                    if (KoveRemote.lastOkAt > 0 && System.currentTimeMillis() - KoveRemote.lastOkAt < 8000) " · SYNC✓" else "",
                color = K.muted, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.Monospace,
            )
        }
        MiniButton(if (keepOn) "SCREEN ON" else "SCREEN", active = keepOn, onClick = onToggleKeepOn)
        Spacer(Modifier.width(6.dp))
        MiniButton(if (Lang.ka) "EN" else "ქა", active = false, onClick = { Lang.ka = !Lang.ka })
    }
}

@Composable
private fun ConnectionPanel(
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (BluetoothDevice) -> Unit,
    onConnectLast: () -> Unit,
) {
    val ctx = LocalContext.current
    val connected = KoveBle.connected
    val connecting = KoveBle.connecting
    val scanning = KoveBle.scanning
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                Lang.t("კავშირი", "LINK"), color = K.text, fontSize = 12.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.weight(1f),
            )
            Text(
                KoveBle.status,
                color = when { connected -> K.green; connecting || scanning -> K.accent; else -> K.muted },
                fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (connected) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(KoveBle.deviceName.ifBlank { "Kove TFT" }, color = K.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("${KoveBle.deviceAddress} · MTU ${KoveBle.mtu}", color = K.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
                MiniButton(Lang.t("გათიშვა", "DISCONNECT"), active = false) {
                    KoveBle.disconnect()
                    KoveTftService.stop(ctx)
                }
            }
        } else if (connecting) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = K.accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    KoveBle.deviceName.ifBlank { "Kove TFT" } + " — " + KoveBle.status,
                    color = K.text, fontSize = 12.sp, modifier = Modifier.weight(1f),
                )
                MiniButton(Lang.t("გაუქმება", "CANCEL"), false) {
                    KoveBle.disconnect()
                    KoveTftService.stop(ctx)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniButton(
                    if (scanning) Lang.t("გაჩერება", "STOP SCAN") else Lang.t("სკანირება", "SCAN"),
                    active = scanning,
                    onClick = { if (scanning) onStopScan() else onScan() },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (scanning) Lang.t("ვეძებ Kove-ს… (CQKY_…)", "Looking for Kove… (CQKY_…)")
                    else Lang.t("Kove 525X BLE · E0FF / FFE1 / FFE2", "Kove 525X BLE · E0FF / FFE1 / FFE2"),
                    color = K.muted, fontSize = 10.sp, modifier = Modifier.weight(1f),
                )
            }
            if (KoveBle.lastDeviceAddress.isNotBlank() && !scanning) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(Lang.t("ბოლო მოწყობილობა", "Last device"), color = K.dim, fontSize = 9.sp)
                        Text("${KoveBle.lastDeviceName.ifBlank { "Kove TFT" }} · ${KoveBle.lastDeviceAddress}", color = K.text, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    MiniButton(Lang.t("დაკავშირება", "CONNECT"), true) { onConnectLast() }
                }
            }
            if (KoveBle.scanResults.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    Lang.t("ნაპოვნი მოწყობილობები — შეეხე დასაკავშირებლად", "Found devices — tap to connect"),
                    color = K.dim, fontSize = 9.sp,
                )
                Spacer(Modifier.height(4.dp))
                KoveBle.scanResults.forEach { row ->
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .background(K.panel2, RoundedCornerShape(8.dp))
                            .border(1.dp, if (row.isKove) K.accent.copy(alpha = 0.5f) else K.line, RoundedCornerShape(8.dp))
                            .clickable { onConnect(row.device) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(row.name, color = K.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (row.isKove) {
                                    Spacer(Modifier.width(6.dp))
                                    Text("KOVE", color = K.accent, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.border(1.dp, K.accent, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
                                }
                            }
                            Text("${row.address} · RSSI ${row.rssi}", color = K.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                        }
                        Text(Lang.t("დაკავშირება", "CONNECT"), color = K.accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        KoveBle.lastError.takeIf { it.isNotBlank() && !connected }?.let {
            Spacer(Modifier.height(6.dp))
            Text("⚠ $it", color = K.red, fontSize = 10.sp)
        }
    }
}

@Composable
private fun TelemetryPanel() {
    val c = KoveBle.connected
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("LIVE TELEMETRY", color = K.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
            Text(
                if (c && KoveBle.lastRxAt > 0) "updated ${formatTime(KoveBle.lastRxAt)}" else Lang.t("მონაცემები არ არის", "no data yet"),
                color = K.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard(
                Modifier.weight(1f),
                Lang.t("სიჩქარე", "SPEED"),
                if (c) "${KoveBle.speed}" else "—", "km/h",
                if (c) "max ${KoveBle.maxSpeed} · avg ${KoveBle.averageSpeed}" else "—",
            )
            StatCard(
                Modifier.weight(1f),
                Lang.t("ოდომეტრი", "ODOMETER"),
                formatOdo(if (c) KoveBle.odometerKm else 0), "km",
                if (c) "raw 0.1 km decoded" else "—",
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard(
                Modifier.weight(1f),
                Lang.t("ტრიპი", "TRIP"),
                if (c) String.format(Locale.US, "%.1f", KoveBle.tripKm) else "—", "km",
                "subtotal / 10",
            )
            StatCard(
                Modifier.weight(1f),
                Lang.t("საწვავი / რეინჯი", "FUEL / RANGE"),
                if (c && KoveBle.remainingOil >= 0) "${KoveBle.remainingOil}" else "—",
                if (c && KoveBle.enduranceKm >= 0) "bars · ${KoveBle.enduranceKm} km" else "bars",
                "remaining_oil / endurance",
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard(
                Modifier.weight(1f),
                Lang.t("საბურავი", "TYRES"),
                if (c && KoveBle.tirePressure > 0) String.format(Locale.US, "%.1f", KoveBle.tirePressure) else "—",
                "TPMS",
                "tire_pressure",
            )
            StatCard(
                Modifier.weight(1f),
                Lang.t("სიმაღლე", "ALTITUDE"),
                if (c && KoveBle.altitude != null) "${KoveBle.altitude}" else "—", "m",
                "msg 25 / type 17",
            )
        }
        if (!c) {
            Spacer(Modifier.height(8.dp))
            Text(
                Lang.t("დაუკავშირდი Kove-ს — მონაცემები ცოცხლად გამოჩნდება.", "Connect to Kove — live values will appear here."),
                color = K.dim, fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun StatCard(modifier: Modifier, label: String, value: String, unit: String, sub: String) {
    Column(
        modifier.background(K.panel2, RoundedCornerShape(9.dp))
            .border(1.dp, K.line, RoundedCornerShape(9.dp)).padding(9.dp)
    ) {
        Text(label, color = K.muted, fontSize = 8.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = K.text, fontSize = 22.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Text(unit, color = K.muted, fontSize = 9.sp, modifier = Modifier.padding(bottom = 3.dp), maxLines = 1)
        }
        Spacer(Modifier.height(2.dp))
        Text(sub, color = K.dim, fontSize = 8.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun InfoPanel() {
    val c = KoveBle.connected
    val hasInfo = KoveBle.firmwareVersion.isNotBlank() || KoveBle.tuc.isNotBlank() || KoveBle.mtu > 0 || KoveBle.versionInfoPresent()
    if (!c && !hasInfo) return
    Panel {
        Text("TFT / SCREEN INFO", color = K.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(6.dp))
        InfoLine("device", "${KoveBle.deviceName} · ${KoveBle.deviceAddress}")
        if (KoveBle.firmwareVersion.isNotBlank()) InfoLine("firmware", KoveBle.firmwareVersion)
        if (KoveBle.sysVersion.isNotBlank()) InfoLine("sys", KoveBle.sysVersion)
        if (KoveBle.mcuVersion.isNotBlank()) InfoLine("mcu", KoveBle.mcuVersion)
        if (KoveBle.btVersion.isNotBlank()) InfoLine("bt", KoveBle.btVersion)
        if (KoveBle.tuc.isNotBlank()) InfoLine("TUC", KoveBle.tuc)
        if (KoveBle.tucs != null) InfoLine("activated (tucs)", KoveBle.tucs.toString())
        if (KoveBle.lockStatus != null) InfoLine("lock_status", KoveBle.lockStatus.toString())
        if (KoveBle.needActive != null) InfoLine("need_active", KoveBle.needActive.toString())
        if (KoveBle.bid.isNotBlank()) InfoLine("bid", KoveBle.bid)
        InfoLine("MTU / RX", "${KoveBle.mtu} · ${KoveBle.rxCount} packets")
        InfoLine(
            "cloud live",
            when {
                !KoveRemote.configured -> "off (set KOVE_INGEST_URL + KOVE_INGEST_KEY to build)"
                KoveRemote.lastOkAt > 0 -> "synced ${formatTime(KoveRemote.lastOkAt)} · ${KoveRemote.sentLogs} logs"
                KoveRemote.lastError.isNotBlank() -> "error: ${KoveRemote.lastError.take(70)}"
                else -> "connecting…"
            },
        )
    }
}

private fun KoveBle.versionInfoPresent(): Boolean = firmwareVersion.isNotBlank() || sysVersion.isNotBlank() || mcuVersion.isNotBlank() || btVersion.isNotBlank()

@Composable
private fun InfoLine(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.5.dp)) {
        Text(k, color = K.dim, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(100.dp))
        Text(v, color = K.text, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ActionsPanel() {
    val c = KoveBle.connected
    var custom by rememberSaveable { mutableStateOf("") }
    Panel {
        Text(Lang.t("ბრძანებები", "COMMANDS"), color = K.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("PROBE" to "PROBE", "PAIR" to "PAIR", "VERSION" to "VERSION", "TUC" to "TUC", "CAR_INFO" to "CAR INFO", "CLOCK" to "CLOCK").forEach { (cmd, label) ->
                MiniButton(label, active = false, enabled = c) { KoveBle.command(cmd) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("POLL", color = K.dim, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val opts = listOf(0 to "OFF", 1000 to "1s", 2000 to "2s", 5000 to "5s", 10000 to "10s")
                opts.forEach { (ms, label) ->
                    val active = if (ms == 0) !KoveBle.autoPoll else (KoveBle.autoPoll && KoveBle.pollMs == ms)
                    MiniButton(label, active = active, enabled = c) {
                        if (ms == 0) KoveBle.setPolling(false, KoveBle.pollMs) else KoveBle.setPolling(true, ms)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = custom,
                onValueChange = { custom = it },
                placeholder = { Text("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}", color = K.dim, fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                textStyle = androidx.compose.ui.text.TextStyle(color = K.text, fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                singleLine = true,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = K.accent, unfocusedBorderColor = K.line,
                    focusedContainerColor = K.panel2, unfocusedContainerColor = K.panel2,
                    cursorColor = K.accent,
                ),
            )
            Spacer(Modifier.width(6.dp))
            MiniButton(Lang.t("გაგზავნა", "SEND"), active = true, enabled = c && custom.isNotBlank()) {
                KoveBle.sendJson(custom)
            }
        }
    }
}

@Composable
private fun MirrorPanel(
    ssid: String,
    pass: String,
    onSsid: (String) -> Unit,
    onPass: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onQr: () -> Unit,
    onFill: () -> Unit,
) {
    val c = KoveBle.connected
    val active = KoveMirror.active
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                Lang.t("TFT მირორინგი · Wi-Fi", "TFT MIRROR · Wi-Fi"),
                color = K.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp,
                modifier = Modifier.weight(1f),
            )
            Text("${KoveMirror.W}×${KoveMirror.H}", color = K.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            Lang.t(
                "ლოკალური Wi-Fi (ინტერნეტს არ გამორთავს). BLE → Wi-Fi → START MIRROR → მოტოზე UP ~2 წმ. FILL = ტელეფონი ჰორიზონტალურად, შავი ზოლების გარეშე (ცენტრით).",
                "Local-only Wi-Fi (keeps mobile internet). BLE → Wi-Fi → START MIRROR → long-press UP on the dash. FILL = phone landscape, no letterbox bars (center crop).",
            ),
            color = K.muted, fontSize = 9.sp, lineHeight = 12.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = ssid,
                onValueChange = onSsid,
                label = { Text("Wi-Fi SSID", color = K.dim, fontSize = 9.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(color = K.text, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                singleLine = true,
                modifier = Modifier.weight(1.2f).height(56.dp),
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = K.accent, unfocusedBorderColor = K.line,
                    focusedContainerColor = K.panel2, unfocusedContainerColor = K.panel2,
                    cursorColor = K.accent,
                ),
            )
            OutlinedTextField(
                value = pass,
                onValueChange = onPass,
                label = { Text(Lang.t("პაროლი", "password"), color = K.dim, fontSize = 9.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(color = K.text, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.weight(1f).height(56.dp),
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = K.accent, unfocusedBorderColor = K.line,
                    focusedContainerColor = K.panel2, unfocusedContainerColor = K.panel2,
                    cursorColor = K.accent,
                ),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Lang.t("ზომა", "SIZE"), color = K.dim, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf(800 to 480, 1024 to 600, 1280 to 640, 800 to 640).forEach { (w, h) ->
                    MiniButton("$w×$h", active = KoveMirror.W == w && KoveMirror.H == h, enabled = !active) {
                        KoveMirror.setSize(w, h)
                        LogStore.add("MIRROR", "size set to ${w}x${h}")
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MiniButton("FILL", active = KoveMirror.fillScreen, enabled = !active, onClick = onFill)
            Spacer(Modifier.width(6.dp))
            Text(
                Lang.t(
                    if (KoveMirror.fillActive) "ცენტრიდან crop აქტიურია" else "ჰორიზონტალურად — მთელი ეკრანი შავი ზოლების გარეშე",
                    if (KoveMirror.fillActive) "center-crop active" else "landscape — fill screen, no bars",
                ),
                color = if (KoveMirror.fillScreen) K.accent else K.dim, fontSize = 9.sp,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (active) {
                MiniButton(Lang.t("გაჩერება", "STOP MIRROR"), active = true, onClick = onStop)
            } else {
                MiniButton("START MIRROR", active = true, enabled = c && ssid.isNotBlank(), onClick = onStart)
            }
            MiniButton("QR", active = false, onClick = onQr)
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                MirrorBadge("Wi-Fi", KoveMirror.wifiConnected || KoveWifi.connected)
                MirrorBadge("CTRL", KoveMirror.controlConnected)
                MirrorBadge("VIDEO", KoveMirror.videoConnected)
                MirrorBadge("HB", KoveMirror.heartbeatConnected)
                if (KoveMirror.fillScreen) MirrorBadge("FILL", KoveMirror.fillActive)
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                KoveMirror.status,
                color = if (active) K.accent else K.muted, fontSize = 9.sp,
                fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (KoveMirror.frames > 0) {
                Spacer(Modifier.width(6.dp))
                Text("${KoveMirror.frames} frames", color = K.green, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            }
        }
        if (KoveMirror.lastError.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("⚠ ${KoveMirror.lastError}", color = K.red, fontSize = 9.sp)
        }
        if (!c) {
            Spacer(Modifier.height(4.dp))
            Text(
                Lang.t("მირორინგამდე საჭიროა BLE კავშირი (PAIR/მონაცემები).", "BLE connection is required before mirroring."),
                color = K.dim, fontSize = 9.sp,
            )
        }
    }
}

@Composable
private fun MirrorBadge(label: String, ok: Boolean) {
    Box(
        Modifier.background(if (ok) K.green.copy(alpha = 0.16f) else K.panel2, RoundedCornerShape(6.dp))
            .border(1.dp, if (ok) K.green else K.line, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp)
    ) {
        Text(
            "$label ${if (ok) "✓" else "·"}",
            color = if (ok) K.green else K.dim, fontSize = 8.5.sp,
            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun LogPanel(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var hold by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<List<LogEntry>>(emptyList()) }
    var filter by rememberSaveable { mutableStateOf("ALL") }
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    val entriesLive = LogStore.entries
    val source = if (hold) held else entriesLive
    val filtered = remember(source, source.size, filter) {
        if (filter == "ALL") source.toList() else source.filter { it.dir == filter }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(filtered.lastOrNull()?.ts, filtered.size, autoScroll, hold) {
        if (autoScroll && !hold && filtered.isNotEmpty()) {
            try { listState.scrollToItem(filtered.lastIndex) } catch (_: Exception) { }
        }
    }
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    Column(
        modifier.background(K.logBg, RoundedCornerShape(10.dp))
            .border(1.dp, K.line, RoundedCornerShape(10.dp))
            .padding(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("LIVE LOG", color = K.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.width(6.dp))
            Text("${filtered.size}${if (hold) " · HELD" else ""}", color = if (hold) K.accent else K.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.weight(1f))
            MiniButton(if (hold) Lang.t("LIVE", "LIVE") else "HOLD", active = hold) {
                if (hold) { hold = false; held = emptyList() }
                else { held = LogStore.entries.toList(); hold = true }
            }
            Spacer(Modifier.width(5.dp))
            MiniButton("AUTO", active = autoScroll) { autoScroll = !autoScroll }
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("ALL", "RX", "TX", "DATA", "ERR", "SYS").forEach { f ->
                    MiniButton(f, active = filter == f) { filter = f }
                }
            }
            Spacer(Modifier.width(4.dp))
            MiniButton(Lang.t("კოპირ", "COPY"), false) {
                val text = LogStore.buildText(filtered)
                cm.setPrimaryClip(ClipData.newPlainText("Kove TFT log", text))
                Toast.makeText(ctx, Lang.t("დაკოპირდა", "Copied"), Toast.LENGTH_SHORT).show()
            }
            Spacer(Modifier.width(4.dp))
            MiniButton(Lang.t("გაზიარ", "SHARE"), false) { LogStore.shareLatest(ctx) }
            Spacer(Modifier.width(4.dp))
            MiniButton(Lang.t("გასუფთ", "CLEAR"), false) {
                if (hold) held = emptyList()
                LogStore.clearDisplay()
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            Lang.t("ტელეფონის ფაილში ავტომატურად ინახება · kove-tft-*.jsonl", "auto-saved to phone file · kove-tft-*.jsonl"),
            color = K.dim, fontSize = 8.5.sp, fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.height(4.dp))
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF040607), RoundedCornerShape(7.dp)).padding(5.dp)) {
            if (filtered.isEmpty()) {
                Text(
                    Lang.t("ლოგი ცარიელია — დაუკავშირდი ან დააჭირე PROBE-ს", "Log is empty — connect or press PROBE"),
                    color = K.dim, fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                )
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(filtered) { _, e ->
                        val col = when (e.dir) {
                            "RX" -> K.blue
                            "TX" -> K.purple
                            "DATA" -> K.green
                            "ERR" -> K.red
                            "SYS" -> K.accent
                            else -> K.muted
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                            Text(
                                SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(e.ts)),
                                color = K.dim, fontSize = 9.sp, fontFamily = FontFamily.Monospace,
                                modifier = Modifier.width(62.dp),
                            )
                            Text(
                                e.dir.padEnd(4), color = col, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace, modifier = Modifier.width(34.dp),
                            )
                            Text(
                                e.text, color = if (e.dir == "ERR") K.red else K.text,
                                fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 12.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniButton(
    text: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val bg = when {
        !enabled -> K.panel
        active -> K.accent
        else -> K.panel2
    }
    val fg = when {
        !enabled -> K.dim
        active -> Color(0xFF15120A)
        else -> K.text
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .border(1.dp, if (active && enabled) K.accent else K.line, RoundedCornerShape(7.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(text, color = fg, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = K.panel,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, K.line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), content = content)
    }
}
