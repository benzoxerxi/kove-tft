package com.benzos.kovetft

import com.benzos.kovetft.core.*

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.webkit.JavascriptInterface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private object K {
    /** false = night binnacle (default), true = daylight/parchment for direct sun. */
    var day by mutableStateOf(false)

    val bg: Color get() = if (day) Color(0xFFF3EFE4) else Color(0xFF0A0B0C)
    val panel: Color get() = if (day) Color(0xFFFFFCF4) else Color(0xFF131518)
    val panel2: Color get() = if (day) Color(0xFFEAE4D6) else Color(0xFF1B1E22)
    val line: Color get() = if (day) Color(0xFFD5CCBA) else Color(0xFF2A2E34)
    val text: Color get() = if (day) Color(0xFF171512) else Color(0xFFF4F0E6)
    val muted: Color get() = if (day) Color(0xFF5A554B) else Color(0xFFA9A69D)
    val dim: Color get() = if (day) Color(0xFF6F685D) else Color(0xFF85837C)
    val accent: Color get() = if (day) Color(0xFFA85500) else Color(0xFFF2A23A)
    val onAccent: Color get() = if (day) Color(0xFFFFFFFF) else Color(0xFF1A1206)
    val accentTint: Color get() = accent.copy(alpha = if (day) 0.12f else 0.16f)
    val red: Color get() = if (day) Color(0xFFA3221B) else Color(0xFFFF6B5E)
    val green: Color get() = if (day) Color(0xFF176B45) else Color(0xFF66D49A)
    val blue: Color get() = if (day) Color(0xFF1F5B8F) else Color(0xFF7FB8E8)
    val purple: Color get() = if (day) Color(0xFF5A3E92) else Color(0xFFC2A6FF)
    val logBg: Color get() = if (day) Color(0xFFF9F5EA) else Color(0xFF070809)
}

object Lang {
    /** This project is English-only. */
    fun t(@Suppress("UNUSED_PARAMETER") k: String, e: String): String = e
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Edge-to-edge fullscreen: content draws behind system bars; bars stay hidden.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val prefs = getSharedPreferences("kove_tft", Context.MODE_PRIVATE)
        K.day = prefs.getBoolean("day_mode", false)
        KoveBle.init(applicationContext)
        KoveMirror.setFill(prefs.getBoolean("fill_screen", false))
        KoveRemote.start(applicationContext)
        setContent {
            MaterialTheme(
                colorScheme = if (K.day) lightColorScheme(
                    primary = K.accent,
                    background = K.bg,
                    surface = K.panel,
                    onSurface = K.text,
                    onBackground = K.text,
                ) else darkColorScheme(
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
    var pendingNavDest by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var showQr by remember { mutableStateOf(false) }
    var autoTried by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(keepOn, KoveMirror.active) {
        // Mirroring needs the display awake; locking the phone always stops MediaProjection.
        view.keepScreenOn = keepOn || (KoveMirror.active && !KoveMirror.navMode)
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(KoveBle.deviceName) {
        if (ssid.isBlank() && KoveBle.deviceName.startsWith("CQKY", ignoreCase = true)) {
            ssid = KoveBle.deviceName
        }
    }

    val activity = ctx as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    fun enterFullscreen() {
        val act = activity ?: return
        val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enterFullscreen()
                // Listener start is one-shot: retry after the user grants call permissions in Settings.
                if (KoveCall.hasBasePermissions(ctx)) KoveCall.start(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        enterFullscreen()
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(KoveMirror.active, KoveMirror.fillScreen) { enterFullscreen() }

    LaunchedEffect(Unit) {
        if (KoveCall.hasBasePermissions(ctx)) KoveCall.start(ctx)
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
        val navPending = pendingNavDest
        if (navPending != null) {
            pendingNavDest = null
            if (KoveWifi.hasPermissions(ctx) && bleOk && KoveBle.hasScanPermissions(ctx) && KoveBle.connected && ssid.isNotBlank()) {
                KoveMirror.lastError = ""
                KoveTftService.startNav(ctx, navPending.first, navPending.second, ssid.trim(), pass)
            } else {
                KoveMirror.lastError = "Permission denied — nearby Wi-Fi / Bluetooth required"
                LogStore.add("ERR", "TFT NAV: Wi-Fi/Bluetooth permission denied")
            }
        } else if (pendingMirror) {
            pendingMirror = false
            if (KoveWifi.hasPermissions(ctx) && bleOk && KoveBle.connected && ssid.isNotBlank()) {
                captureLauncher.launch(mpm.createScreenCaptureIntent())
            } else {
                KoveMirror.lastError = "Wi-Fi permission denied — nearby Wi-Fi requires permission"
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

    val callPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        LogStore.add("CALL", "permissions: ${KoveCall.permissionSummary(ctx)}")
        if (KoveCall.hasBasePermissions(ctx)) KoveCall.start(ctx)
        else LogStore.add("ERR", "Call alerts need Phone state + Answer calls permissions")
    }
    fun requestCallAlerts() {
        callPermLauncher.launch(
            arrayOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.ANSWER_PHONE_CALLS,
            )
        )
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
    fun startNavFrom(lat: Double, lon: Double) {
        if (!KoveBle.connected) {
            KoveBle.status = "First connect Kove BLE"
            KoveMirror.lastError = "Connect to the bike first"
            LogStore.add("ERR", "TFT NAV: BLE not connected")
            return
        }
        prefs.edit().putString("wifi_ssid", ssid.trim()).putString("wifi_pass", pass).apply()
        if (ssid.isBlank()) {
            KoveMirror.lastError = "Wi-Fi SSID is empty — scan QR in Mirror"
            LogStore.add("ERR", "TFT NAV: Wi-Fi SSID is empty")
            return
        }
        if (!KoveWifi.hasPermissions(ctx) || !KoveBle.hasScanPermissions(ctx)) {
            pendingNavDest = lat to lon
            permLauncher.launch(neededPerms())
            return
        }
        KoveMirror.lastError = ""
        LogStore.add("MIRROR", "TFT NAV requested from map dest=$lat,$lon")
        KoveTftService.startNav(ctx, lat, lon, ssid.trim(), pass)
    }

    var tab by rememberSaveable { mutableStateOf("ride") }

    val content: @Composable () -> Unit = {
        when (tab) {
            "mirror" -> MirrorScreen(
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
            "console" -> ConsoleScreen()
            else -> InfoScreen()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(K.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (tab == "ride") {
            MapHomeScreen(
                ssid = ssid,
                pass = pass,
                onScan = { startScan() },
                onStopScan = { KoveBle.stopScan() },
                onConnect = { connectTo(it) },
                onConnectLast = { askThen { if (KoveBle.connectLast()) KoveTftService.start(ctx) } },
                onStartNav = { lat, lon -> startNavFrom(lat, lon) },
                onStopNav = { KoveTftService.stopMirror(ctx) },
                onOpenTab = { tab = it },
                onToggleDay = { K.day = !K.day; prefs.edit().putBoolean("day_mode", K.day).apply() },
                onCallSetup = { requestCallAlerts() },
            )
        } else {
            Column(Modifier.fillMaxSize()) {
                TopBar(
                    keepOn = keepOn,
                    onToggleKeepOn = { keepOn = !keepOn },
                    onToggleDay = { K.day = !K.day; prefs.edit().putBoolean("day_mode", K.day).apply() },
                        onMirrorClick = { tab = "mirror" },
                    onMap = { tab = "ride" },
                )
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        }
    }
}

private val Sans = FontFamily.SansSerif
private val Mono = FontFamily.Monospace
private val TabOrder = listOf("ride", "nav", "mirror", "console", "info")

private fun tabLabel(tab: String): String = when (tab) {
    "ride" -> Lang.t("მგზავრობა", "Ride")
    "nav" -> Lang.t("ნავი", "Nav")
    "mirror" -> Lang.t("მირორი", "Mirror")
    "console" -> Lang.t("კონსოლი", "Console")
    else -> Lang.t("ინფო", "Info")
}

@Composable
private fun DividerLine(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(K.line))
}

@Composable
private fun TopChip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(44.dp).clip(RoundedCornerShape(10.dp))
            .background(if (active) K.accentTint else Color.Transparent)
            .border(1.dp, if (active) K.accent.copy(alpha = 0.65f) else K.line, RoundedCornerShape(10.dp))
            .clickable { onClick() }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (active) K.accent else K.muted, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun LangPill(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(44.dp).clip(RoundedCornerShape(9.dp))
            .background(if (active) K.accent else Color.Transparent)
            .clickable { onClick() }.padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (active) K.onAccent else K.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun TopBar(
    keepOn: Boolean,
    onToggleKeepOn: () -> Unit,
    onToggleDay: () -> Unit,
    onMirrorClick: () -> Unit,
    onMap: (() -> Unit)? = null,
) {
    val connected = KoveBle.connected
    val busy = KoveBle.connecting || KoveBle.scanning
    val dot = when { connected -> K.green; busy -> K.accent; else -> K.dim }
    Column(Modifier.fillMaxWidth().background(K.panel)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onMap != null) {
                TopChip(Lang.t("რუკა", "MAP"), active = false, onClick = onMap)
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("KOVE TFT", color = K.text, fontSize = if (onMap != null) 16.sp else 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, maxLines = 1)
                if (onMap == null) Text(
                    Lang.t("525X · დიაგნოსტიკა და მირორინგი", "525X · diagnostics & mirroring"),
                    color = K.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            TopChip(if (keepOn) Lang.t("ეკრანი ჩართ.", "SCREEN ON") else Lang.t("ეკრანი", "SCREEN"), active = keepOn, onClick = onToggleKeepOn)
            Spacer(Modifier.width(4.dp))
            TopChip(if (K.day) Lang.t("ღამე", "NIGHT") else Lang.t("დღე", "DAY"), active = K.day, onClick = onToggleDay)
            Spacer(Modifier.width(4.dp))
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(K.panel2)
                    .border(1.dp, K.line, RoundedCornerShape(10.dp)).padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(dot, RoundedCornerShape(50)))
            Spacer(Modifier.width(8.dp))
            val status = when {
                connected -> "${KoveBle.deviceName.ifBlank { "Kove TFT" }} · ${KoveBle.speed} km/h"
                busy -> KoveBle.status
                else -> Lang.t("მზადაა", "Ready")
            }
            Text(
                status + if (KoveRemote.lastOkAt > 0 && System.currentTimeMillis() - KoveRemote.lastOkAt < 8000) " · SYNC" else "",
                color = K.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (KoveMirror.active || KoveMirror.lastError.isNotBlank()) {
                val ok = KoveMirror.active && KoveMirror.lastError.isBlank()
                Box(
                    Modifier.clip(RoundedCornerShape(8.dp))
                        .background(if (ok) K.accentTint else K.red.copy(alpha = 0.14f))
                        .clickable { onMirrorClick() }.padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        if (ok) Lang.t("მირორი · ${KoveMirror.frames}", "Mirror · ${KoveMirror.frames}")
                        else Lang.t("მირორის შეცდომა", "Mirror error"),
                        color = if (ok) K.accent else K.red, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                }
            }
        }
        DividerLine()
    }
}

@Composable
private fun BottomNav(current: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(K.panel)) {
        DividerLine()
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            TabOrder.forEach { tab ->
                val sel = tab == current
                Column(
                    Modifier.weight(1f).fillMaxHeight().clickable { onSelect(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.width(22.dp).height(2.dp).background(if (sel) K.accent else Color.Transparent, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.height(9.dp))
                    Text(
                        tabLabel(tab), color = if (sel) K.text else K.muted,
                        fontSize = 12.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun NavRail(current: String, onSelect: (String) -> Unit) {
    Row(Modifier.height(IntrinsicSize.Max)) {
        Column(
            Modifier.width(104.dp).fillMaxHeight().background(K.panel).padding(top = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                Lang.t("მენიუ", "MENU"), color = K.dim, fontSize = 10.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            TabOrder.forEach { tab ->
                val sel = tab == current
                Row(
                    Modifier.fillMaxWidth().height(60.dp).clickable { onSelect(tab) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(3.dp).height(30.dp).background(if (sel) K.accent else Color.Transparent, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        tabLabel(tab), color = if (sel) K.text else K.muted,
                        fontSize = 13.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                    )
                }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(K.line))
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = K.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = K.muted, fontSize = 12.sp)
    }
}

@Composable
private fun KoveButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = when {
        !enabled -> K.panel2
        danger -> K.red.copy(alpha = 0.14f)
        primary -> K.accent
        else -> K.panel2
    }
    val fg = when {
        !enabled -> K.dim
        danger -> K.red
        primary -> K.onAccent
        else -> K.text
    }
    val bc = when {
        danger -> K.red.copy(alpha = 0.55f)
        primary -> Color.Transparent
        else -> K.line
    }
    Box(
        modifier.heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).background(bg)
            .border(1.dp, bc, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled) { onClick() }.padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
private fun KoveChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val fg = when {
        !enabled -> K.dim
        selected -> K.accent
        else -> K.text
    }
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
            .background(if (selected) K.accentTint else K.panel2)
            .border(1.dp, if (selected) K.accent.copy(alpha = 0.65f) else K.line, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onClick() }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun KoveField(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    password: Boolean = false,
    placeholder: String = "",
) {
    Column(modifier) {
        Text(label, color = K.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValue,
            placeholder = if (placeholder.isNotBlank()) ({ Text(placeholder, color = K.dim, fontSize = 13.sp, fontFamily = if (mono) Mono else Sans) }) else null,
            textStyle = TextStyle(color = K.text, fontSize = 15.sp, fontFamily = if (mono) Mono else Sans),
            visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = K.accent, unfocusedBorderColor = K.line,
                focusedContainerColor = K.panel2, unfocusedContainerColor = K.panel2,
                cursorColor = K.accent,
            ),
        )
    }
}

@Composable
private fun RideScreen(
    ssid: String,
    pass: String,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (BluetoothDevice) -> Unit,
    onConnectLast: () -> Unit,
    onOpenMirror: () -> Unit,
    onOpenNav: () -> Unit,
    onStartMirror: () -> Unit,
    onStopMirror: () -> Unit,
    onStartNav: (Double, Double) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        ConnectionPanel(
            onScan = onScan, onStopScan = onStopScan,
            onConnect = onConnect, onConnectLast = onConnectLast,
        )
        Spacer(Modifier.height(18.dp))
        EmbeddedMapCard(onOpenNav = onOpenNav, onStartNav = onStartNav)
        Spacer(Modifier.height(20.dp))
        TelemetryHero()
        Spacer(Modifier.height(20.dp))
        MirrorQuickCard(onOpenMirror = onOpenMirror, onStartMirror = onStartMirror, onStopMirror = onStopMirror)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun EmbeddedMapCard(
    onOpenNav: () -> Unit,
    onStartNav: (Double, Double) -> Unit,
) {
    val ctx = LocalContext.current
    var web by remember { mutableStateOf<WebView?>(null) }
    val active = KoveMirror.active && KoveMirror.navMode
    val connected = KoveBle.connected
    fun readDestAndStart() {
        val wv = web
        if (wv == null) {
            Toast.makeText(ctx, Lang.t("რუკა ჯერ არ ჩატვირთულა", "Map is still loading"), Toast.LENGTH_SHORT).show()
            return
        }
        val js = "(function(){try{var d=window.__navDest;return d?JSON.stringify({lat:d.lat,lon:d.lon}):'';}catch(e){return '';}})()"
        wv.evaluateJavascript(js) { raw ->
            var started = false
            try {
                val decoded = org.json.JSONTokener(raw ?: "").nextValue()
                val s = decoded as? String ?: ""
                if (s.isNotBlank()) {
                    val o = org.json.JSONObject(s)
                    val lat = o.optDouble("lat", Double.NaN)
                    val lon = o.optDouble("lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        onStartNav(lat, lon)
                        started = true
                    }
                }
            } catch (_: Exception) { }
            if (!started) {
                LogStore.add("NAV", "No destination selected on the map")
                Toast.makeText(ctx, Lang.t("ჯერ აირჩიე დანიშნულება რუკაზე", "Select a destination on the map first"), Toast.LENGTH_SHORT).show()
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            try { web?.destroy() } catch (_: Exception) { }
            web = null
        }
    }
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(Lang.t("რუკა · დანიშნულება", "Map · destination"), trailing = "maps.benzos.uk")
        Spacer(Modifier.height(8.dp))
        Surface(
            color = K.panel, shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, K.line), modifier = Modifier.fillMaxWidth(),
        ) {
            Box(Modifier.fillMaxWidth().height(310.dp).clip(RoundedCornerShape(16.dp))) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        WebView(c).apply {
                            setBackgroundColor(android.graphics.Color.parseColor("#0A0B0C"))
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                setGeolocationEnabled(true)
                                mediaPlaybackRequiresUserGesture = false
                                useWideViewPort = true
                                loadWithOverviewMode = true
                            }
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    LogStore.add("NAV", "embedded map loaded")
                                }
                                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                                    LogStore.add("NAV", "map load error $errorCode: ${description ?: ""}")
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                                    callback?.invoke(origin, true, false)
                                }
                            }
                            loadUrl("https://maps.benzos.uk/?app=1&cut=0")
                            web = this
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (active) {
                KoveButton(Lang.t("TFT ნავიგაციის გაჩერება", "Stop TFT navigation"), Modifier.weight(1f), primary = false, danger = true, onClick = { KoveTftService.stopMirror(ctx) })
            } else {
                KoveButton(Lang.t("რუკიდან TFT ნავიგაცია", "Start TFT nav from map"), Modifier.weight(1f), enabled = connected, primary = true) {
                    readDestAndStart()
                }
            }
            KoveButton(Lang.t("ძებნა", "Search"), Modifier.weight(0.55f), primary = false, onClick = onOpenNav)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            Lang.t(
                "მოძებნე ან აირჩიე ადგილი ჩვენს რუკაზე, მერე დააჭირე „რუკიდან TFT ნავიგაცია“. ტელეფონი შემდეგ შეგიძლია ჩაკეტო.",
                "Search or pick a place on our map, then tap “Start TFT nav from map”. You can lock the phone afterwards.",
            ),
            color = K.muted, fontSize = 12.sp, lineHeight = 17.sp,
        )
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
    val stateColor = when { connected -> K.green; connecting || scanning -> K.accent; else -> K.muted }
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(Lang.t("დაკავშირება", "Connection"), trailing = null)
        Spacer(Modifier.height(8.dp))
        Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line)) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(stateColor, RoundedCornerShape(50)))
                    Spacer(Modifier.width(8.dp))
                    Text(KoveBle.status, color = stateColor, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    if (connected) {
                        KoveChip(Lang.t("გათიშვა", "Disconnect"), selected = false) {
                            KoveBle.disconnect()
                            KoveTftService.stop(ctx)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (connected) {
                    Text(KoveBle.deviceName.ifBlank { "Kove TFT" }, color = K.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    Text("${KoveBle.deviceAddress} · MTU ${KoveBle.mtu}", color = K.muted, fontSize = 12.sp, fontFamily = Mono)
                } else if (connecting) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = K.accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(KoveBle.deviceName.ifBlank { "Kove TFT" }, color = K.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        KoveChip(Lang.t("გაუქმება", "Cancel"), selected = false) {
                            KoveBle.disconnect()
                            KoveTftService.stop(ctx)
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KoveButton(
                            if (scanning) Lang.t("სკანირების გაჩერება", "Stop scan") else Lang.t("Kove-ს ძებნა", "Find Kove"),
                            modifier = Modifier.weight(1f), primary = true,
                        ) { if (scanning) onStopScan() else onScan() }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (scanning) Lang.t("ვეძებ CQKY_ მოწყობილობებს…", "Looking for CQKY_ devices…")
                        else Lang.t("Kove 525X · BLE E0FF", "Kove 525X · BLE E0FF"),
                        color = K.muted, fontSize = 12.sp,
                    )
                    if (KoveBle.lastDeviceAddress.isNotBlank() && !scanning) {
                        Spacer(Modifier.height(10.dp))
                        DividerLine()
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(Lang.t("ბოლო მოწყობილობა", "Last device"), color = K.muted, fontSize = 12.sp)
                                Text(KoveBle.lastDeviceName.ifBlank { "Kove TFT" }, color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            KoveChip(Lang.t("დაკავშირება", "Connect"), selected = true, onClick = onConnectLast)
                        }
                    }
                    if (KoveBle.scanResults.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        DividerLine()
                        Spacer(Modifier.height(8.dp))
                        KoveBle.scanResults.forEach { row ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                                    .clickable { onConnect(row.device) }.padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(row.name, color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (row.isKove) {
                                            Spacer(Modifier.width(6.dp))
                                            Text("KOVE", color = K.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.border(1.dp, K.accent.copy(alpha = 0.6f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 2.dp))
                                        }
                                    }
                                    Text("${row.address} · RSSI ${row.rssi}", color = K.muted, fontSize = 11.sp, fontFamily = Mono)
                                }
                                Text(Lang.t("დაკავშირება", "Connect"), color = K.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                KoveBle.lastError.takeIf { it.isNotBlank() && !connected }?.let {
                    Spacer(Modifier.height(10.dp))
                    Surface(color = K.red.copy(alpha = 0.10f), shape = RoundedCornerShape(10.dp)) {
                        Text("⚠ $it", color = K.red, fontSize = 12.sp, modifier = Modifier.padding(10.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryHero() {
    val c = KoveBle.connected
    val speed = if (c) KoveBle.speed else 0
    val max = if (c) KoveBle.maxSpeed else 0
    val avg = if (c) KoveBle.averageSpeed else 0
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Lang.t("სიჩქარე", "Speed"), color = K.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(
                if (c && KoveBle.lastRxAt > 0) Lang.t("განახლდა ${formatTime(KoveBle.lastRxAt)}", "updated ${formatTime(KoveBle.lastRxAt)}")
                else Lang.t("მონაცემები არ არის", "No data yet"),
                color = K.muted, fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                if (c) "$speed" else "—",
                style = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Light, fontSize = 76.sp, lineHeight = 78.sp, letterSpacing = (-2).sp, fontFeatureSettings = "tnum"),
                color = K.text, maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            Text("km/h", color = K.muted, fontSize = 16.sp, modifier = Modifier.padding(bottom = 16.dp))
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 14.dp)) {
                Text(Lang.t("მაქს ${if (c) max else "—"}", "max ${if (c) max else "—"}"), color = K.muted, fontSize = 12.sp)
                Text(Lang.t("საშუალო ${if (c) avg else "—"}", "avg ${if (c) avg else "—"}"), color = K.muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        val frac = if (c) (speed / 180f).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().height(3.dp).background(K.line, RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(frac).height(3.dp).background(K.accent, RoundedCornerShape(3.dp)))
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1.25f)) {
                Text(Lang.t("რეინჯი", "Range"), color = K.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (c && KoveBle.enduranceKm >= 0) "${KoveBle.enduranceKm}" else "—",
                        style = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 36.sp, fontFeatureSettings = "tnum"),
                        color = K.text,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("km", color = K.muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
                }
                Spacer(Modifier.height(6.dp))
                FuelBars(if (c) KoveBle.remainingOil else -1)
            }
            Box(Modifier.width(1.dp).height(70.dp).background(K.line))
            Column(Modifier.weight(1f)) {
                Text(Lang.t("საბურავი", "Tyres"), color = K.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (c && KoveBle.tirePressure > 0) String.format(Locale.US, "%.1f", KoveBle.tirePressure) else "—",
                        style = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 36.sp, fontFeatureSettings = "tnum"),
                        color = K.text,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("bar", color = K.muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
                }
                Spacer(Modifier.height(6.dp))
                Text(Lang.t("TPMS", "TPMS"), color = K.dim, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        DividerLine()
        MetricRow(Lang.t("ტრიპი", "Trip"), if (c) String.format(Locale.US, "%.1f", KoveBle.tripKm) else "—", "km")
        DividerLine()
        MetricRow(Lang.t("ოდომეტრი", "Odometer"), if (c) formatOdo(KoveBle.odometerKm) else "—", "km")
        DividerLine()
        MetricRow(Lang.t("სიმაღლე", "Altitude"), if (c && KoveBle.altitude != null) "${KoveBle.altitude}" else "—", "m")
        if (!c) {
            Spacer(Modifier.height(12.dp))
            Text(
                Lang.t("დაუკავშირდი Kove-ს — მონაცემები აქ ცოცხლად გამოჩნდება.", "Connect to Kove — live values will appear here."),
                color = K.muted, fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String, unit: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = K.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            style = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 18.sp, fontFeatureSettings = "tnum"),
            color = K.text,
        )
        Spacer(Modifier.width(5.dp))
        Text(unit, color = K.muted, fontSize = 12.sp, modifier = Modifier.width(24.dp))
    }
}

@Composable
private fun FuelBars(bars: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(8) { i ->
            Box(
                Modifier.width(18.dp).height(6.dp).background(
                    if (bars > i) K.text else K.line, RoundedCornerShape(3.dp)
                )
            )
        }
    }
}

@Composable
private fun MirrorQuickCard(
    onOpenMirror: () -> Unit,
    onStartMirror: () -> Unit,
    onStopMirror: () -> Unit,
) {
    val active = KoveMirror.active
    val connected = KoveBle.connected
    val ready = connected && KoveMirror.W > 0
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(Lang.t("TFT მირორინგი", "TFT Mirror"))
        Spacer(Modifier.height(8.dp))
        Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line)) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(if (active) K.green else K.dim, RoundedCornerShape(50)))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (active) KoveMirror.status else Lang.t("მზადაა მისაბმელად", "Ready to mirror"),
                        color = if (active) K.accent else K.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (active && KoveMirror.frames > 0) {
                        Text("${KoveMirror.frames}", color = K.green, fontSize = 12.sp, fontFamily = Mono)
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (active) {
                    KoveButton(Lang.t("მირორინგის გაჩერება", "Stop mirror"), Modifier.fillMaxWidth(), primary = false, danger = true, onClick = onStopMirror)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KoveButton(Lang.t("მირორინგის დაწყება", "Start mirror"), Modifier.weight(1f), enabled = connected, primary = true, onClick = onStartMirror)
                        KoveButton(Lang.t("პარამეტრები", "Setup"), Modifier.weight(0.8f), primary = false, onClick = onOpenMirror)
                    }
                }
                if (!active) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        Lang.t("დასაწყებად: BLE → Wi-Fi → START → მოტოზე UP ~2 წმ.", "To start: BLE → Wi-Fi → START → hold UP on dash ~2 s."),
                        color = K.muted, fontSize = 12.sp,
                    )
                }
                if (!ready && !active) {
                    Spacer(Modifier.height(6.dp))
                    Text(Lang.t("ჯერ დაუკავშირდი Kove-ს BLE-ით.", "Connect Kove over BLE first."), color = K.muted, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MirrorScreen(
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
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        SectionHeader(Lang.t("TFT მირორინგი · Wi-Fi", "TFT Mirror · Wi-Fi"), trailing = "${KoveMirror.W}×${KoveMirror.H}")
        Spacer(Modifier.height(8.dp))
        Text(
            Lang.t(
                "ლოკალური Wi-Fi (მობილური ინტერნეტი რჩება). პაროლს QR-დან ავტომატურად ჩავწერთ.",
                "Local-only Wi-Fi (mobile internet stays on). QR fills SSID + password automatically.",
            ),
            color = K.muted, fontSize = 12.sp, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(14.dp))
        KoveField(Lang.t("Wi-Fi SSID", "Wi-Fi SSID"), ssid, onSsid, Modifier.fillMaxWidth(), mono = true)
        Spacer(Modifier.height(10.dp))
        KoveField(Lang.t("პაროლი", "Password"), pass, onPass, Modifier.fillMaxWidth(), password = true)
        Spacer(Modifier.height(10.dp))
        KoveButton(Lang.t("QR კოდის სკანირება", "Scan QR code"), Modifier.fillMaxWidth(), primary = false, onClick = onQr)
        Spacer(Modifier.height(18.dp))
        Text(Lang.t("ზომა", "Size"), color = K.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(800 to 480, 1024 to 600, 1280 to 640, 800 to 640).forEach { (w, h) ->
                KoveChip(
                    "$w×$h", selected = KoveMirror.W == w && KoveMirror.H == h,
                    modifier = Modifier.weight(1f), enabled = !active,
                ) {
                    KoveMirror.setSize(w, h)
                    LogStore.add("MIRROR", "size set to ${w}x${h}")
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("FILL · " + Lang.t("სრული ეკრანი", "Fill screen"), color = K.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (KoveMirror.fillActive) Lang.t("ცენტრიდან crop აქტიურია", "Center-crop active")
                        else Lang.t("ჰორიზონტალურად — შავი ზოლების გარეშე", "Landscape — no letterbox bars"),
                        color = if (KoveMirror.fillScreen) K.accent else K.muted, fontSize = 12.sp,
                    )
                }
                Switch(checked = KoveMirror.fillScreen, onCheckedChange = { onFill() }, enabled = !active)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Telltale("Wi-Fi", KoveMirror.wifiConnected || KoveWifi.connected)
            Telltale("CTRL", KoveMirror.controlConnected)
            Telltale("VIDEO", KoveMirror.videoConnected)
            Telltale("HB", KoveMirror.heartbeatConnected)
            if (KoveMirror.fillScreen) Telltale("FILL", KoveMirror.fillActive)
        }
        Spacer(Modifier.height(14.dp))
        if (active) {
            KoveButton(Lang.t("მირორინგის გაჩერება", "Stop mirror"), Modifier.fillMaxWidth(), primary = false, danger = true, onClick = onStop)
        } else {
            KoveButton(Lang.t("მირორინგის დაწყება", "Start mirror"), Modifier.fillMaxWidth(), enabled = c && ssid.isNotBlank(), primary = true, onClick = onStart)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(KoveMirror.status, color = if (active) K.accent else K.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            if (KoveMirror.frames > 0) Text("${KoveMirror.frames} frames", color = K.green, fontSize = 11.sp, fontFamily = Mono)
        }
        if (KoveMirror.lastError.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(color = K.red.copy(alpha = 0.10f), shape = RoundedCornerShape(10.dp)) {
                Text("⚠ ${KoveMirror.lastError}", color = K.red, fontSize = 12.sp, modifier = Modifier.padding(10.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            Lang.t(
                "START-ის შემდეგ დაშბორდზე UP ღილაკი დაიჭირე ~2 წამი. FILL საჭიროებს ტელეფონის ჰორიზონტალურ მდგომარეობას. ტელეფონი არ უნდა ჩაკეტო — Android კასტს აჩერებს ეკრანის ჩაქრობაზე.",
                "After START, hold UP on the dash for ~2 s. FILL requires the phone in landscape. Keep the phone unlocked — Android stops screen capture when it locks.",
            ),
            color = K.muted, fontSize = 12.sp, lineHeight = 17.sp,
        )
        if (!c) {
            Spacer(Modifier.height(8.dp))
            Text(Lang.t("მირორინგამდე საჭიროა BLE კავშირი.", "BLE connection is required before mirroring."), color = K.muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun Telltale(label: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(if (on) K.green else K.line, RoundedCornerShape(50)))
        Spacer(Modifier.width(5.dp))
        Text("$label ${if (on) "✓" else "·"}", color = if (on) K.green else K.muted, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun InfoScreen() {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        InfoPanel()
    }
}

@Composable
private fun InfoPanel() {
    val c = KoveBle.connected
    val hasInfo = KoveBle.firmwareVersion.isNotBlank() || KoveBle.tuc.isNotBlank() || KoveBle.mtu > 0 || KoveBle.versionInfoPresent()
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(Lang.t("მოწყობილობის ინფორმაცია", "Device info"))
        Spacer(Modifier.height(8.dp))
        Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line)) {
            Column(Modifier.padding(14.dp)) {
                if (!hasInfo && !c) {
                    Text(Lang.t("ჯერ არ არის ინფორმაცია — დაუკავშირდი Kove-ს BLE-ით.", "No information yet — connect Kove over BLE."), color = K.muted, fontSize = 13.sp)
                } else {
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
                        "cloud sync",
                        when {
                            !KoveRemote.configured -> Lang.t("გამორთულია", "off")
                            KoveRemote.lastOkAt > 0 -> "synced ${formatTime(KoveRemote.lastOkAt)} · ${KoveRemote.sentLogs} logs"
                            KoveRemote.lastError.isNotBlank() -> "error: ${KoveRemote.lastError.take(70)}"
                            else -> Lang.t("მუშაობს…", "connecting…")
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(Lang.t("პროტოკოლის დეტალები — დიაგნოსტიკის ჩანართში.", "Protocol details live in the Console tab."), color = K.muted, fontSize = 12.sp)
    }
}

private fun KoveBle.versionInfoPresent(): Boolean = firmwareVersion.isNotBlank() || sysVersion.isNotBlank() || mcuVersion.isNotBlank() || btVersion.isNotBlank()

@Composable
private fun InfoLine(k: String, v: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(k, color = K.muted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(2.dp))
        Text(v, color = K.text, fontSize = 13.sp, fontFamily = Mono, lineHeight = 17.sp)
    }
    DividerLine()
}

@Composable
private fun ConsoleScreen() {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
        ActionsPanel()
        Spacer(Modifier.height(8.dp))
        LogPanel(Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun ActionsPanel() {
    val c = KoveBle.connected
    var expanded by rememberSaveable { mutableStateOf(false) }
    var custom by rememberSaveable { mutableStateOf("") }
    Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Lang.t("დიაგნოსტიკა", "Diagnostics"), color = K.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(Lang.t("ბრძანებები · POLL · JSON", "Commands · Poll · JSON"), color = K.muted, fontSize = 11.sp)
                }
                Text(if (expanded) Lang.t("დამალვა", "Hide") else Lang.t("გახსნა", "Open"), color = K.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(12.dp))
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("PROBE", "PAIR", "VERSION", "TUC", "CAR_INFO", "CLOCK").chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { cmd ->
                                KoveChip(
                                    when (cmd) { "CAR_INFO" -> "CAR INFO"; else -> cmd },
                                    selected = false, enabled = c, modifier = Modifier.weight(1f),
                                ) { KoveBle.command(cmd) }
                            }
                        }
                        if (row.size == 3 && row.first() != "TUC") Spacer(Modifier.height(6.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("POLL", color = K.muted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0 to "OFF", 1000 to "1s", 2000 to "2s", 5000 to "5s", 10000 to "10s").forEach { (ms, label) ->
                        val sel = if (ms == 0) !KoveBle.autoPoll else (KoveBle.autoPoll && KoveBle.pollMs == ms)
                        KoveChip(label, selected = sel, enabled = c, modifier = Modifier.weight(1f)) {
                            if (ms == 0) KoveBle.setPolling(false, KoveBle.pollMs) else KoveBle.setPolling(true, ms)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                KoveField(
                    Lang.t("JSON ბრძანება", "JSON command"), custom, { custom = it },
                    Modifier.fillMaxWidth(), mono = true,
                    placeholder = "{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}",
                )
                Spacer(Modifier.height(8.dp))
                KoveButton(Lang.t("გაგზავნა", "Send"), Modifier.fillMaxWidth(), enabled = c && custom.isNotBlank(), primary = true) {
                    KoveBle.sendJson(custom)
                }
            }
        }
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

    Surface(color = K.logBg, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line), modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Lang.t("კონსოლი", "Console"), color = K.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text("${filtered.size}${if (hold) Lang.t(" · შეჩერებული", " · held") else ""}", color = if (hold) K.accent else K.muted, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                KoveChip(if (hold) Lang.t("ლაივი", "Live") else "Hold", selected = hold) {
                    if (hold) { hold = false; held = emptyList() }
                    else { held = LogStore.entries.toList(); hold = true }
                }
                Spacer(Modifier.width(4.dp))
                KoveChip(if (autoScroll) "Auto" else "Manual", selected = autoScroll) { autoScroll = !autoScroll }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("ALL", "RX", "TX", "DATA", "ERR", "SYS").forEach { f ->
                    KoveChip(f, selected = filter == f, modifier = Modifier.weight(1f)) { filter = f }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KoveChip(Lang.t("კოპირება", "Copy"), selected = false, modifier = Modifier.weight(1f)) {
                    val text = LogStore.buildText(filtered)
                    cm.setPrimaryClip(ClipData.newPlainText("Kove TFT log", text))
                    Toast.makeText(ctx, Lang.t("დაკოპირდა", "Copied"), Toast.LENGTH_SHORT).show()
                }
                KoveChip(Lang.t("გაზიარება", "Share"), selected = false, modifier = Modifier.weight(1f)) { LogStore.shareLatest(ctx) }
                KoveChip(Lang.t("გასუფთავება", "Clear"), selected = false, modifier = Modifier.weight(1f)) {
                    if (hold) held = emptyList()
                    LogStore.clearDisplay()
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (filtered.isEmpty()) {
                    Text(
                        Lang.t("ლოგი ცარიელია — დაუკავშირდი ან გახსენი დიაგნოსტიკა.", "Log is empty — connect or open Diagnostics."),
                        color = K.muted, fontSize = 12.sp,
                    )
                } else {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(filtered) { _, e ->
                            LogRow(e)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                Lang.t("ავტომატურად ინახება ტელეფონში · kove-tft-*.jsonl", "Auto-saved on phone · kove-tft-*.jsonl"),
                color = K.muted, fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun LogRow(e: LogEntry) {
    val col = when (e.dir) {
        "RX" -> K.blue
        "TX" -> K.purple
        "DATA" -> K.green
        "ERR" -> K.red
        "SYS" -> K.accent
        else -> K.muted
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(e.ts)),
            color = K.dim, fontSize = 10.sp, fontFamily = Mono, modifier = Modifier.width(60.dp),
        )
        Text(
            e.dir, color = col, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
            fontFamily = Mono, modifier = Modifier.width(40.dp),
        )
        Text(
            e.text, color = if (e.dir == "ERR") K.red else K.text,
            fontSize = 11.sp, fontFamily = Mono, lineHeight = 16.sp, modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun NavScreen(
    ssid: String,
    pass: String,
    onStartNav: (Double, Double) -> Unit,
) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Triple<String, Double, Double>>>(emptyList()) }
    var selected by remember { mutableStateOf<Triple<String, Double, Double>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val active = KoveMirror.active && KoveMirror.navMode
    val c = KoveBle.connected
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    fun search() {
        val q = query.trim()
        if (q.isBlank()) return
        error = ""
        val coord = Regex("^-?\\d+(?:\\.\\d+)?\\s*,\\s*-?\\d+(?:\\.\\d+)?$")
        if (coord.matches(q)) {
            val p = q.split(",")
            val la = p[0].trim().toDoubleOrNull()
            val lo = p[1].trim().toDoubleOrNull()
            if (la != null && lo != null) {
                selected = Triple("$la, $lo", la, lo)
                results = emptyList()
                return
            }
        }
        searching = true
        results = emptyList()
        Thread {
            try {
                val enc = java.net.URLEncoder.encode(q, "UTF-8")
                val url = java.net.URL("https://nominatim.openstreetmap.org/search?format=json&limit=6&accept-language=en&q=$enc")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("User-Agent", "KoveTFT/0.6")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val arr = org.json.JSONArray(body)
                val list = ArrayList<Triple<String, Double, Double>>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val name = o.optString("display_name", "")
                    val la = o.optString("lat", "").toDoubleOrNull() ?: continue
                    val lo = o.optString("lon", "").toDoubleOrNull() ?: continue
                    if (name.isNotBlank()) list.add(Triple(name, la, lo))
                }
                main.post {
                    results = list
                    searching = false
                    if (list.isEmpty()) error = Lang.t("ადგილი ვერ მოიძებნა", "No place found")
                }
            } catch (e: Exception) {
                main.post {
                    searching = false
                    error = "${e.javaClass.simpleName}: ${e.message ?: "search failed"}"
                }
            }
        }.start()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        SectionHeader(Lang.t("TFT ნავიგაცია", "TFT Navigation"), trailing = "maps.benzos.uk")
        Spacer(Modifier.height(8.dp))
        Text(
            Lang.t(
                "ჩვენივე რუკა პირდაპირ TFT-ზე. ტელეფონი შეგიძლია ჩაკეტო — ეკრანი აღარ არის საჭირო. ტელეფონი სამაგრში დაადე/ჯიბეში ჩადე.",
                "Our own map rendered directly on the TFT. You can lock the phone — the screen is no longer needed.",
            ),
            color = K.muted, fontSize = 12.sp, lineHeight = 17.sp,
        )
        Spacer(Modifier.height(12.dp))
        KoveField(
            Lang.t("დანიშნულება", "Destination"), query,
            { query = it; selected = null },
            Modifier.fillMaxWidth(),
            placeholder = Lang.t("ადგილის სახელი ან lat,lon", "Place name or lat,lon"),
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KoveButton(
                if (searching) Lang.t("ვეძებ…", "Searching…") else Lang.t("ძებნა", "Search"),
                Modifier.weight(1f), enabled = query.isNotBlank() && !searching, primary = false,
            ) { search() }
        }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text("⚠ $error", color = K.red, fontSize = 12.sp)
        }
        if (results.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line)) {
                Column(Modifier.padding(6.dp)) {
                    results.forEach { r ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable { selected = r; results = emptyList(); query = r.first }
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                        ) {
                            Text(r.first, color = K.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(String.format(Locale.US, "%.5f, %.5f", r.second, r.third), color = K.muted, fontSize = 11.sp, fontFamily = Mono)
                        }
                    }
                }
            }
        }
        val sel = selected
        if (sel != null) {
            Spacer(Modifier.height(10.dp))
            Surface(color = K.panel, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, K.line)) {
                Column(Modifier.padding(14.dp)) {
                    Text(Lang.t("არჩეული დანიშნულება", "Selected destination"), color = K.muted, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(sel.first, color = K.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(String.format(Locale.US, "%.5f, %.5f", sel.second, sel.third), color = K.muted, fontSize = 11.sp, fontFamily = Mono)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (active) {
            KoveButton(Lang.t("TFT ნავიგაციის გაჩერება", "Stop TFT navigation"), Modifier.fillMaxWidth(), primary = false, danger = true) {
                KoveTftService.stopMirror(ctx)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(K.accent, RoundedCornerShape(50)))
                Spacer(Modifier.width(8.dp))
                Text(KoveMirror.status, color = K.accent, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${KoveMirror.frames} f", color = K.green, fontSize = 11.sp, fontFamily = Mono)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                Lang.t(
                    "ტელეფონის ჩაკეტვა ახლა უსაფრთხოა. დაშბორდზე UP ღილაკი დაიჭირე ~2 წმ ტრანსმისიის დასაწყებად.",
                    "Locking the phone is safe now. Hold UP on the dash for ~2 s to show the stream.",
                ),
                color = K.muted, fontSize = 12.sp, lineHeight = 17.sp,
            )
        } else {
            KoveButton(
                Lang.t("TFT ნავიგაციის დაწყება", "Start TFT navigation"),
                Modifier.fillMaxWidth(),
                enabled = sel != null && c && ssid.isNotBlank(),
                primary = true,
            ) {
                sel?.let { onStartNav(it.second, it.third) }
            }
            Spacer(Modifier.height(8.dp))
            if (!c) Text(Lang.t("ჯერ BLE-ით დაუკავშირდი Kove-ს.", "Connect Kove over BLE first."), color = K.muted, fontSize = 12.sp)
            if (ssid.isBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(Lang.t("Wi-Fi SSID ცარიელია — მირორის ჩანართში QR-ით შეავსე.", "Wi-Fi SSID is empty — fill it with QR in the Mirror tab."), color = K.muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun httpGetText(url: String, timeoutMs: Int = 9000): String {
    val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        setRequestProperty("User-Agent", "KoveTFT/0.8.4 (+https://github.com/benzoxerxi/kove-tft)")
        setRequestProperty("Accept", "application/json")
    }
    return try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw RuntimeException("HTTP $code ${body.take(100)}")
        body
    } finally {
        try { conn.disconnect() } catch (_: Exception) { }
    }
}

private fun photonSearch(q: String): List<Triple<String, Double, Double>> {
    val enc = java.net.URLEncoder.encode(q, "UTF-8")
    val body = httpGetText("https://photon.komoot.io/api/?q=$enc&limit=6&lang=en")
    val features = org.json.JSONObject(body).optJSONArray("features") ?: return emptyList()
    val out = ArrayList<Triple<String, Double, Double>>()
    for (i in 0 until features.length()) {
        val f = features.optJSONObject(i) ?: continue
        val pr = f.optJSONObject("properties") ?: continue
        val name = pr.optString("name").trim()
        val street = pr.optString("street").trim()
        val title = name.ifBlank { street }
        if (title.isBlank()) continue
        val bits = ArrayList<String>()
        if (street.isNotBlank() && street != title) bits.add(street)
        val house = pr.optString("housenumber").trim()
        if (house.isNotBlank() && bits.isNotEmpty()) bits[0] = "$house ${bits[0]}"
        listOf("district", "city", "state", "country").forEach { k ->
            val v = pr.optString(k).trim()
            if (v.isNotBlank() && v != title && v != street && bits.none { it == v }) bits.add(v)
        }
        val full = if (bits.isEmpty()) title else "$title, ${bits.joinToString(", ")}"
        val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
        if (c.length() < 2) continue
        val lon = c.optDouble(0, Double.NaN)
        val lat = c.optDouble(1, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) continue
        out.add(Triple(full, lat, lon))
    }
    return out
}

private fun nominatimSearch(q: String): List<Triple<String, Double, Double>> {
    val enc = java.net.URLEncoder.encode(q, "UTF-8")
    val body = httpGetText("https://nominatim.openstreetmap.org/search?format=json&limit=6&accept-language=en&addressdetails=1&countrycodes=ge&q=$enc")
    val arr = org.json.JSONArray(body)
    val out = ArrayList<Triple<String, Double, Double>>()
    for (i in 0 until arr.length()) {
        val o = arr.getJSONObject(i)
        val name = o.optString("display_name", "").trim()
        val lat = o.optString("lat", "").toDoubleOrNull() ?: continue
        val lon = o.optString("lon", "").toDoubleOrNull() ?: continue
        if (name.isNotBlank()) out.add(Triple(name, lat, lon))
    }
    return out
}

private fun hasFineLocation(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun mapHomeUrl(day: Boolean): String {
    val theme = if (day) "light" else "dark"
    return "https://maps.benzos.uk/?app=1&cut=0&minimal=1&lang=en&voice=0&couriers=0&notes=0&theme=$theme&chart=binnacle"
}

@Composable
private fun MapHomeScreen(
    ssid: String,
    pass: String,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (BluetoothDevice) -> Unit,
    onConnectLast: () -> Unit,
    onStartNav: (Double, Double) -> Unit,
    onStopNav: () -> Unit,
    onOpenTab: (String) -> Unit,
    onToggleDay: () -> Unit,
    onCallSetup: () -> Unit,
) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Triple<String, Double, Double>>>(emptyList()) }
    var selected by remember { mutableStateOf<Triple<String, Double, Double>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var showMenu by remember { mutableStateOf(false) }
    val connected = KoveBle.connected
    val scanning = KoveBle.scanning
    val connecting = KoveBle.connecting
    val active = KoveMirror.active
    val navActive = active && KoveMirror.navMode
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val pulse by rememberInfiniteTransition(label = "bikePulse").animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Reverse),
        label = "bikePulseAlpha",
    )
    val prefs = remember { ctx.getSharedPreferences("kove_tft", Context.MODE_PRIVATE) }
    var preciseLoc by remember { mutableStateOf(hasFineLocation(ctx)) }
    var lastLoc by remember { mutableStateOf<Location?>(null) }
    val locPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        preciseLoc = hasFineLocation(ctx)
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        LogStore.add("NAV", "location permissions: fine=$preciseLoc coarse=$coarse")
        if (!preciseLoc) error = "Location: choose Precise for street-level map"
    }
    fun askPreciseLocation() {
        locPermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    fun pushNativeFix(w: WebView?, loc: Location?) {
        if (w == null || loc == null) return
        val spdKmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        val hdg = if (loc.hasBearing()) loc.bearing.toDouble() else 0.0
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 99.0
        val js = String.format(
            java.util.Locale.US,
            "window.__nativeFix && window.__nativeFix(%.7f,%.7f,%.1f,%.1f,%.1f)",
            loc.latitude, loc.longitude, spdKmh, hdg, acc,
        )
        w.evaluateJavascript(js, null)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) preciseLoc = hasFineLocation(ctx)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(700)
        if (!hasFineLocation(ctx)) askPreciseLocation()
    }
    if (preciseLoc) {
        DisposableEffect(Unit) {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val listener = LocationListener { loc ->
                lastLoc = loc
                LogStore.add("NAV", String.format(java.util.Locale.US, "native GPS %.5f,%.5f acc=%.0fm", loc.latitude, loc.longitude, loc.accuracy))
                pushNativeFix(web, loc)
            }
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            var started = 0
            providers.forEach { provider ->
                try {
                    if (lm.isProviderEnabled(provider)) {
                        lm.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
                        started++
                    }
                } catch (_: Exception) { }
            }
            try {
                val last = providers.mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } }
                    .maxByOrNull { it.time }
                if (last != null) {
                    lastLoc = last
                    pushNativeFix(web, last)
                }
            } catch (_: Exception) { }
            LogStore.add("NAV", "native GPS listeners: $started provider(s), precise=$preciseLoc")
            onDispose { try { lm.removeUpdates(listener) } catch (_: Exception) { } }
        }
    }

    fun choose(r: Triple<String, Double, Double>) {
        selected = r
        query = r.first.substringBefore(",").trim().take(80)
        results = emptyList()
        error = ""
        web?.evaluateJavascript(
            "try{var la=${r.second},lo=${r.third},nm=${org.json.JSONObject.quote(r.first)};window.__navDest={lat:la,lon:lo,name:nm};if(typeof setDestination==='function'){setDestination(la,lo,nm);}}catch(e){}",
            null,
        )
    }

    fun search() {
        val q = query.trim()
        if (q.isBlank()) return
        error = ""
        val coord = Regex("^-?\\d+(?:\\.\\d+)?\\s*,\\s*-?\\d+(?:\\.\\d+)?$")
        if (coord.matches(q)) {
            val pr = q.split(",")
            val la = pr[0].trim().toDoubleOrNull()
            val lo = pr[1].trim().toDoubleOrNull()
            if (la != null && lo != null) {
                choose(Triple("$la, $lo", la, lo))
                return
            }
        }
        searching = true
        results = emptyList()
        error = ""
        Thread {
            var list: List<Triple<String, Double, Double>> = emptyList()
            var source = "photon"
            var fail = ""
            try {
                list = photonSearch(q)
            } catch (e: Exception) {
                fail = "${e.javaClass.simpleName}: ${e.message ?: "photon failed"}"
            }
            if (list.isEmpty()) {
                source = "nominatim"
                try {
                    list = nominatimSearch(q)
                } catch (e: Exception) {
                    fail += " | nominatim ${e.javaClass.simpleName}: ${e.message ?: "failed"}"
                }
            }
            val finalList = list
            val finalFail = fail
            main.post {
                results = finalList
                searching = false
                if (finalList.isEmpty()) error = "No place found"
                LogStore.add(
                    "NAV",
                    "search '$q' → ${finalList.size} results via $source" +
                        if (finalFail.isNotBlank()) " (errors: ${finalFail.take(180)})" else "",
                )
            }
        }.start()
    }

    fun sendNav() {
        val sel = selected
        if (sel != null) {
            onStartNav(sel.second, sel.third)
            return
        }
        val w = web
        if (w == null) { error = "Map is still loading"; return }
        w.evaluateJavascript(
            "(function(){try{var d=window.__navDest;return d?(d.lat+','+d.lon+'|'+(d.name||'')):''}catch(e){return ''}})()"
        ) { raw ->
            val str = try { org.json.JSONTokener(raw).nextValue() as? String ?: "" } catch (e: Exception) { "" }
            val ll = str.substringBefore("|").split(",")
            val la = ll.getOrNull(0)?.toDoubleOrNull()
            val lo = ll.getOrNull(1)?.toDoubleOrNull()
            if (la != null && lo != null) {
                error = ""
                onStartNav(la, lo)
            } else {
                error = "Tap the map or search for a destination."
            }
        }
    }

    BackHandler(enabled = showMenu || results.isNotEmpty() || selected != null) {
        when {
            showMenu -> showMenu = false
            results.isNotEmpty() -> { results = emptyList(); focus.clearFocus() }
            else -> selected = null
        }
    }

    LaunchedEffect(K.day) {
        web?.loadUrl(mapHomeUrl(K.day))
    }

    DisposableEffect(Unit) {
        onDispose {
            try { web?.destroy() } catch (_: Exception) { }
            web = null
        }
    }

    Box(Modifier.fillMaxSize().background(K.bg)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        setGeolocationEnabled(true)
                        mediaPlaybackRequiresUserGesture = false
                        useWideViewPort = true
                        loadWithOverviewMode = true
                    }
                    addJavascriptInterface(object {
                        @JavascriptInterface fun setMode(mode: String) { }
                        @JavascriptInterface fun setScreenDim(on: Boolean) { }
                    }, "BenzosNative")
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            LogStore.add("NAV", "map home loaded")
                            pushNativeFix(view, lastLoc)
                        }
                        override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                            LogStore.add("NAV", "map home load error $errorCode: ${description ?: ""}")
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                            callback?.invoke(origin, true, false)
                        }
                    }
                    loadUrl(mapHomeUrl(K.day))
                    web = this
                }
            },
        )

        // readability scrims — purely visual, never intercept touches
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(220.dp)
            .background(Brush.verticalGradient(listOf(K.bg.copy(alpha = 0.86f), K.bg.copy(alpha = 0.42f), Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(360.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, K.bg.copy(alpha = 0.60f), K.bg.copy(alpha = 0.94f)))))

        // ── top: full-width connect card (offline) → blinking dot (connected); MENU sits below ──
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (connected) {
                Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(18.dp).background(
                            K.green.copy(alpha = 0.10f + 0.20f * pulse),
                            RoundedCornerShape(50),
                        ),
                    )
                    Box(
                        Modifier.size(8.dp).background(
                            K.green.copy(alpha = 0.55f + 0.45f * pulse),
                            RoundedCornerShape(50),
                        ),
                    )
                }
            } else {
                Surface(
                    color = K.panel.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(
                        1.dp,
                        when {
                            scanning || connecting -> K.accent.copy(alpha = 0.48f)
                            else -> K.line.copy(alpha = 0.95f)
                        },
                    ),
                    shadowElevation = 10.dp,
                    modifier = Modifier.fillMaxWidth().animateContentSize(),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                                Box(
                                    Modifier.size(8.dp).background(
                                        if (scanning || connecting) K.accent else K.red.copy(alpha = 0.9f),
                                        RoundedCornerShape(50),
                                    ),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    when {
                                        scanning -> "Scanning…"
                                        connecting -> "Connecting…"
                                        else -> "TFT Offline"
                                    },
                                    color = K.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    when {
                                        scanning || connecting -> "Nearby bikes"
                                        else -> "Tap to connect your bike"
                                    },
                                    color = K.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (scanning || connecting) {
                                CircularProgressIndicator(Modifier.size(16.dp), color = K.accent, strokeWidth = 1.5.dp)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            KoveChip(
                                if (scanning) "Stop scan" else "Find bike",
                                selected = true,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { if (scanning) onStopScan() else onScan() }
                            if (KoveBle.lastDeviceAddress.isNotBlank() && !scanning && !connecting) {
                                KoveChip("Connect last", selected = false, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { onConnectLast() }
                            }
                        }
                        if (KoveBle.scanResults.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            KoveBle.scanResults.take(4).forEach { r ->
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onConnect(r.device) }
                                        .padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(r.name, color = K.text, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(if (r.isKove) "KOVE" else "Connect", color = K.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        KoveBle.lastError.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.height(4.dp))
                            Text("⚠ $it", color = K.red, fontSize = 11.sp, maxLines = 2)
                        }
                    }
                }
            }
            if (!preciseLoc) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = K.panel.copy(alpha = 0.94f),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, K.accent.copy(alpha = 0.55f)),
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(18.dp)).clickable { askPreciseLocation() },
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp).fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text("Enable Precise location", color = K.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ── bottom dock: search + primary action ──
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding().padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (results.isNotEmpty()) {
                Surface(
                    color = K.panel.copy(alpha = 0.94f),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, K.line.copy(alpha = 0.95f)),
                    shadowElevation = 14.dp,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Column(Modifier.heightIn(max = 228.dp).verticalScroll(rememberScrollState())) {
                        results.take(5).forEach { r ->
                            val title = r.first.substringBefore(",").trim()
                            val sub = r.first.substringAfter(",", "").trim()
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                    .clickable { choose(r); focus.clearFocus() }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(30.dp).background(K.panel2, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Search, contentDescription = null, tint = K.accent, modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(title, color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (sub.isNotBlank()) Text(sub, color = K.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            DividerLine(Modifier.padding(start = 52.dp, end = 12.dp))
                        }
                    }
                }
            }

            Surface(
                color = K.panel.copy(alpha = 0.94f),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, K.line.copy(alpha = 0.95f)),
                shadowElevation = 18.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it; error = ""; if (selected != null) selected = null },
                        placeholder = { Text("Search destination", color = K.muted.copy(alpha = 0.85f), fontSize = 15.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = K.muted, modifier = Modifier.size(20.dp)) },
                        trailingIcon = {
                            if (query.isNotBlank()) {
                                IconButton(onClick = { query = ""; results = emptyList(); selected = null; error = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear", tint = K.muted, modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        textStyle = TextStyle(color = K.text, fontSize = 16.sp, fontFamily = Sans),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); search() }),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = K.accent, unfocusedBorderColor = K.line,
                            focusedContainerColor = K.panel2, unfocusedContainerColor = K.panel2,
                            cursorColor = K.accent,
                        ),
                    )
                    if (searching) {
                        LinearProgressIndicator(
                            Modifier.fillMaxWidth().padding(top = 6.dp).height(2.dp),
                            color = K.accent, trackColor = Color.Transparent,
                        )
                    }
                    selected?.let { s ->
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = K.accentTint,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, K.accent.copy(alpha = 0.38f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(K.accent, RoundedCornerShape(50)))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    s.first.substringBefore(",").trim(),
                                    color = K.text, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(onClick = { selected = null; query = ""; error = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear destination", tint = K.muted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    if (error.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("⚠ $error", color = K.red, fontSize = 11.sp, maxLines = 2)
                    }
                    if (KoveMirror.lastError.isNotBlank() && !active) {
                        Spacer(Modifier.height(6.dp))
                        Text("⚠ ${KoveMirror.lastError}", color = K.red, fontSize = 11.sp, maxLines = 2)
                    }
                    Spacer(Modifier.height(8.dp))
                    if (active) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MapSendButton(
                                if (navActive) "On TFT ✓ · Tap to stop" else "Stop TFT mirror",
                                enabled = true, active = navActive, onClick = onStopNav,
                                modifier = Modifier.weight(1f),
                            )
                            MapBottomMenuButton { showMenu = true }
                        }
                        if (navActive) {
                            Spacer(Modifier.height(6.dp))
                            Text("You can lock the phone — the TFT keeps navigating.", color = K.muted, fontSize = 11.sp)
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MapSendButton(
                                "Send to TFT",
                                enabled = connected && ssid.isNotBlank(),
                                active = false, onClick = { sendNav() },
                                modifier = Modifier.weight(1f),
                            )
                            MapBottomMenuButton { showMenu = true }
                        }
                        if (!connected || ssid.isBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                when {
                                    !connected -> "Connect to your bike to send navigation."
                                    else -> "Wi-Fi SSID is empty — scan the QR code in Mirror."
                                },
                                color = K.muted, fontSize = 11.sp,
                            )
                        } else if (selected == null) {
                            Spacer(Modifier.height(6.dp))
                            Text("Tap the map or search for a destination.", color = K.muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        if (showMenu) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.48f)).clickable { showMenu = false })
            Surface(
                color = K.panel,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                border = BorderStroke(1.dp, K.line.copy(alpha = 0.95f)),
                shadowElevation = 24.dp,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).background(K.line, RoundedCornerShape(50)))
                    Spacer(Modifier.height(12.dp))
                    Text("MENU", color = K.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp)
                    Text("Kove TFT", color = K.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    MapMenuRow("Mirror", "Wi-Fi screen mirroring & QR") { showMenu = false; onOpenTab("mirror") }
                    MapMenuRow("Console", "BLE & navigation logs") { showMenu = false; onOpenTab("console") }
                    MapMenuRow("Info", "Telemetry & app info") { showMenu = false; onOpenTab("info") }
                    MapMenuRow(
                        "Android Auto",
                        "Beta: AA on TFT via head-unit server",
                    ) { showMenu = false; KoveTftService.startAa(ctx, ssid.trim(), pass) }
                    MapMenuRow(
                        "Call alerts",
                        if (KoveCall.hasBasePermissions(ctx)) "Incoming calls on TFT" else "Tap to allow phone & call access",
                    ) { showMenu = false; onCallSetup() }
                    MapMenuRow(
                        if (preciseLoc) "Location: Precise ✓" else "Location: enable Precise",
                        if (preciseLoc) "GPS is active" else "Needed for street-level map",
                    ) { showMenu = false; askPreciseLocation() }
                    if (connected) {
                        MapMenuRow("Disconnect bike", KoveBle.deviceName.ifBlank { "Connected" }) {
                            showMenu = false
                            KoveBle.disconnect()
                            KoveTftService.stop(ctx)
                        }
                    }
                    DividerLine(Modifier.padding(vertical = 4.dp))
                    KoveChip(
                        if (K.day) "Night mode" else "Day mode",
                        selected = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { onToggleDay() }
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

@Composable
private fun MapBottomMenuButton(onClick: () -> Unit) {
    Surface(
        color = K.panel2.copy(alpha = 0.96f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, K.line.copy(alpha = 0.95f)),
        shadowElevation = 8.dp,
        modifier = Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).clickable { onClick() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Menu, contentDescription = "Menu", tint = K.text, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun MapSendButton(
    text: String,
    enabled: Boolean,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(16.dp)
    val bg = when {
        active -> K.accent
        enabled -> K.accent.copy(alpha = 0.13f)
        else -> K.panel2.copy(alpha = 0.65f)
    }
    val fg = when {
        active -> K.onAccent
        enabled -> K.accent
        else -> K.dim
    }
    val bc = when {
        active -> Color.Transparent
        enabled -> K.accent.copy(alpha = 0.72f)
        else -> K.line.copy(alpha = 0.8f)
    }
    Surface(
        color = bg,
        shape = shape,
        border = BorderStroke(1.dp, bc),
        shadowElevation = if (enabled || active) 8.dp else 0.dp,
        modifier = modifier.fillMaxWidth().height(52.dp).clip(shape).clickable(enabled = enabled || active) { onClick() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun MapMenuRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }.padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = K.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = K.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("›", color = K.muted, fontSize = 22.sp)
    }
}
