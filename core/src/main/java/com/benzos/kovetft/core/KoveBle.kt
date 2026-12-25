package com.benzos.kovetft.core

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ScanRow(
    val name: String,
    val address: String,
    val rssi: Int,
    val isKove: Boolean,
    val device: BluetoothDevice,
)

/** Kove / ThinkerRide BLE link, live telemetry state and log stream (single process singleton). */
object KoveBle {
    val SERVICE: UUID = UUID.fromString("0000e0ff-3c17-d293-8e48-14fe2e4da212")
    val WRITE_CHAR: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
    val NOTIFY_CHAR: UUID = UUID.fromString("0000ffe2-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val main = Handler(Looper.getMainLooper())
    private const val MAX_RECONNECT_ATTEMPTS = 15
    private var appCtx: Context? = null
    private var prefs: android.content.SharedPreferences? = null

    // UI state
    var scanning by mutableStateOf(false)
    var connecting by mutableStateOf(false)
    var connected by mutableStateOf(false)
    var status by mutableStateOf("Not connected")
    var deviceName by mutableStateOf("")
    var deviceAddress by mutableStateOf("")
    var speed by mutableStateOf(0)
    var maxSpeed by mutableStateOf(0)
    var averageSpeed by mutableStateOf(0)
    var odometerKm by mutableStateOf(0)
    var tripKm by mutableStateOf(0.0)
    var tirePressure by mutableStateOf(-1.0)
    var remainingOil by mutableStateOf(-1)
    var enduranceKm by mutableStateOf(-1)
    var altitude by mutableStateOf<Int?>(null)
    var firmwareVersion by mutableStateOf("")
    var sysVersion by mutableStateOf("")
    var mcuVersion by mutableStateOf("")
    var btVersion by mutableStateOf("")
    var tuc by mutableStateOf("")
    var tucs by mutableStateOf<Int?>(null)
    var lockStatus by mutableStateOf<Int?>(null)
    var needActive by mutableStateOf<Int?>(null)
    var bid by mutableStateOf("")
    var lastRxAt by mutableStateOf(0L)
    var rxCount by mutableStateOf(0)
    var mtu by mutableStateOf(0)
    var autoPoll by mutableStateOf(true)
    var pollMs by mutableStateOf(2000)
    var lastError by mutableStateOf("")
    var lastDeviceName by mutableStateOf("")
    var lastDeviceAddress by mutableStateOf("")

    val scanResults = mutableStateListOf<ScanRow>()

    /** Called whenever connection/telemetry changes (foreground service notification). */
    var onUpdate: (() -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var notifyChar2: BluetoothGattCharacteristic? = null
    private var adapter: BluetoothAdapter? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private val rxBuffer = StringBuilder()
    private var manualDisconnect = false
    private var reconnectAttempts = 0
    private val reconnectRunnable = object : Runnable {
        override fun run() {
            if (manualDisconnect || connected || connecting) return
            val addr = deviceAddress.ifBlank { lastDeviceAddress }
            val ad = adapter
            if (addr.isBlank() || ad == null || !ad.isEnabled) {
                status = "Connection lost — tap Connect"
                update()
                return
            }
            reconnectAttempts += 1
            log("SYS", "auto-reconnect attempt #$reconnectAttempts to $addr")
            try {
                connect(ad.getRemoteDevice(addr), auto = true)
            } catch (e: Exception) {
                log("ERR", "auto-reconnect failed: ${e.message}")
                scheduleReconnect()
            }
        }
    }

    private val clockFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun init(ctx: Context) {
        if (appCtx == null) {
            appCtx = ctx.applicationContext
            LogStore.init(appCtx!!)
            prefs = appCtx!!.getSharedPreferences("kove_tft", Context.MODE_PRIVATE)
            lastDeviceName = prefs?.getString("last_name", "") ?: ""
            lastDeviceAddress = prefs?.getString("last_addr", "") ?: ""
            adapter = (appCtx!!.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        }
    }

    fun hasScanPermissions(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            granted(ctx, Manifest.permission.BLUETOOTH_SCAN) && granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    private fun log(dir: String, text: String) {
        LogStore.add(dir, text)
    }

    private fun update() {
        onUpdate?.invoke()
    }

    private fun fail(msg: String) {
        lastError = msg
        status = msg
        log("ERR", msg)
        update()
    }

    // ───────────────────────── Scan ─────────────────────────

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = try { dev.name } catch (_: SecurityException) { null } ?: result.scanRecord?.deviceName ?: return
            val isKove = name.contains("CQKY", ignoreCase = true) ||
                name.contains("KOVE", ignoreCase = true) ||
                (result.scanRecord?.serviceUuids?.any { it.uuid.toString().startsWith("0000e0ff", true) } == true)
            main.post {
                val idx = scanResults.indexOfFirst { it.address == dev.address }
                val row = ScanRow(name, dev.address, result.rssi, isKove, dev)
                if (idx >= 0) scanResults[idx] = row else scanResults.add(row)
                val sorted = scanResults.sortedWith(compareByDescending<ScanRow> { it.isKove }.thenByDescending { it.rssi }).take(40)
                scanResults.clear()
                scanResults.addAll(sorted)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                scanning = false
                fail("Scan failed: code $errorCode")
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(): Boolean {
        val ctx = appCtx ?: return false
        if (!hasScanPermissions(ctx)) {
            fail("Bluetooth permission required")
            return false
        }
        val ad = adapter
        if (ad == null || !ad.isEnabled) {
            fail("Bluetooth is off")
            return false
        }
        stopScan()
        scanResults.clear()
        scanning = true
        status = "Scanning…"
        log("SYS", "BLE scan started (Kove: CQKY_… / service E0FF)")
        update()
        return try {
            scanner = ad.bluetoothLeScanner
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner?.startScan(null, settings, scanCallback)
            true
        } catch (e: Exception) {
            scanning = false
            fail("Scan error: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!scanning && scanner == null) return
        try { scanner?.stopScan(scanCallback) } catch (_: Exception) { }
        scanner = null
        if (scanning) {
            scanning = false
            log("SYS", "BLE scan stopped")
            update()
        }
    }

    // ───────────────────────── Connect ─────────────────────────

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice, auto: Boolean = false) {
        val ctx = appCtx ?: return
        if (!auto) {
            reconnectAttempts = 0
            main.removeCallbacks(reconnectRunnable)
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)) {
            fail("Bluetooth connect permission required")
            return
        }
        stopScan()
        manualDisconnect = false
        connecting = true
        lastError = ""
        deviceName = try { device.name } catch (_: Exception) { null } ?: deviceName.ifBlank { "Kove TFT" }
        deviceAddress = device.address
        lastDeviceAddress = device.address
        status = if (auto) "Reconnecting (attempt $reconnectAttempts)…" else "Connecting…"
        log("SYS", if (auto) "Reconnect → $deviceName (${device.address}) attempt $reconnectAttempts" else "Connecting to $deviceName (${device.address})")
        update()
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) { }
        gatt = null
        writeChar = null
        notifyChar = null
        notifyChar2 = null
        rxBuffer.setLength(0)
        try {
            gatt = device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            connecting = false
            fail("connectGatt failed: ${e.javaClass.simpleName}: ${e.message}")
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (manualDisconnect || connected || connecting) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            status = "Connection lost — tap Connect"
            log("SYS", "auto-reconnect stopped after $reconnectAttempts attempts")
            update()
            return
        }
        val next = reconnectAttempts + 1
        val delay = when {
            next <= 2 -> 1500L
            next <= 5 -> 3000L
            next <= 9 -> 5000L
            else -> 8000L
        }
        status = "Connection lost — reconnect in ${delay / 1000}s ($next/$MAX_RECONNECT_ATTEMPTS)"
        log("SYS", "reconnect scheduled in ${delay}ms (attempt $next/$MAX_RECONNECT_ATTEMPTS)")
        update()
        main.removeCallbacks(reconnectRunnable)
        main.postDelayed(reconnectRunnable, delay)
    }

    @SuppressLint("MissingPermission")
    fun connectLast(): Boolean {
        val ctx = appCtx ?: return false
        val ad = adapter
        val addr = lastDeviceAddress
        if (ad == null || !ad.isEnabled || addr.isBlank()) {
            fail("No previous Kove device")
            return false
        }
        return try {
            connect(ad.getRemoteDevice(addr))
            true
        } catch (e: Exception) {
            fail("Last device unavailable: ${e.message}")
            false
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, gattStatus: Int, newState: Int) {
            if (g !== gatt) {
                log("SYS", "stale GATT callback ignored (state=$newState status=$gattStatus)")
                if (newState == BluetoothProfile.STATE_DISCONNECTED) { try { g.close() } catch (_: Exception) { } }
                return
            }
            log("SYS", "GATT state=$newState status=$gattStatus")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { status = "Discovering services…"; update() }
                try {
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    g.discoverServices()
                    g.requestMtu(247)
                } catch (e: Exception) {
                    log("ERR", "discover/Mtu failed: ${e.message}")
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasManual = manualDisconnect
                clearGatt()
                main.post {
                    connected = false
                    connecting = false
                    status = if (wasManual) "Disconnected" else "Connection lost (status=$gattStatus)"
                    log("SYS", if (wasManual) "Disconnected by user" else "Connection lost (GATT status $gattStatus)")
                    update()
                    if (!wasManual) scheduleReconnect()
                }
                if (!wasManual) {
                    // keep last device so the user can reconnect with one tap
                }
            }
            if (gattStatus == BluetoothGatt.GATT_FAILURE && newState == BluetoothProfile.STATE_DISCONNECTED) {
                main.post { fail("GATT failure — device out of range?") }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, discoveryStatus: Int) {
            if (g !== gatt) return
            log("SYS", "onServicesDiscovered status=$discoveryStatus (${g.services.size} services)")
            try {
                for (svc in g.services) {
                    val chars = svc.characteristics.joinToString(",") { c ->
                        val pr = c.properties
                        val f = buildString {
                            if (pr and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) append("n")
                            if (pr and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) append("i")
                            if (pr and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) append("w")
                            if (pr and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) append("W")
                            if (pr and BluetoothGattCharacteristic.PROPERTY_READ != 0) append("r")
                        }
                        c.uuid.toString().takeLast(12).take(8) + ":" + f
                    }
                    log("SYS", "GATT svc ${svc.uuid} chars=[$chars]")
                }
            } catch (_: Exception) { }
            if (discoveryStatus != BluetoothGatt.GATT_SUCCESS) {
                main.post { fail("Service discovery failed ($discoveryStatus)") }
                return
            }
            val svc = g.services.firstOrNull { it.uuid.toString().startsWith("0000e0ff", true) }
            if (svc == null) {
                val names = g.services.joinToString("\n") { s ->
                    "• ${s.uuid}\n  " + s.characteristics.joinToString(", ") { c ->
                        c.uuid.toString().take(8) + ":" + c.properties.toString(16)
                    }
                }
                log("SYS", "GATT services:\n$names")
                main.post { fail("Kove service 0000e0ff not found on this device") }
                try { g.disconnect() } catch (_: Exception) { }
                return
            }
            val charsDesc = svc.characteristics.joinToString(", ") { c ->
                c.uuid.toString().take(8) + ":" + c.properties.toString(16)
            }
            log("SYS", "Kove service found: chars=$charsDesc")
            writeChar = svc.characteristics.firstOrNull { it.uuid.toString().startsWith("0000ffe1", true) }
            notifyChar = svc.characteristics.firstOrNull { it.uuid.toString().startsWith("0000ffe2", true) }
            notifyChar2 = svc.characteristics.firstOrNull { it.uuid.toString().startsWith("0000ffe3", true) }
            if (writeChar == null || notifyChar == null) {
                main.post { fail("Kove FFE1/FFE2 characteristics missing") }
                try { g.disconnect() } catch (_: Exception) { }
                return
            }
            try {
                g.setCharacteristicNotification(notifyChar, true)
                val cccd = notifyChar!!.getDescriptor(CCCD)
                if (cccd != null) {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    val started = g.writeDescriptor(cccd)
                    log("SYS", "Enabling FFE2 notifications (descriptor write=$started)")
                } else {
                    log("SYS", "CCCD missing — continuing without descriptor")
                    onReady(g)
                }
            } catch (e: Exception) {
                main.post { fail("Notification subscribe failed: ${e.message}") }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (g !== gatt) return
            log("SYS", "Descriptor ${descriptor.uuid.toString().take(8)} status=$status")
            if (descriptor.uuid == CCCD) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    if (!connected) {
                        enableExtraNotify(g)
                        onReady(g)
                    } else {
                        log("SYS", "extra CCCD write ok")
                    }
                } else main.post { fail("Notification subscribe failed (status=$status)") }
            }
        }

        private fun enableExtraNotify(g: BluetoothGatt) {
            val ch = notifyChar2 ?: return
            try {
                g.setCharacteristicNotification(ch, true)
                val d = ch.getDescriptor(CCCD)
                if (d != null) {
                    @Suppress("DEPRECATION")
                    d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    val ok = g.writeDescriptor(d)
                    log("SYS", "Enabling FFE3 notifications (descriptor write=$ok)")
                } else {
                    log("SYS", "FFE3 has no CCCD")
                }
            } catch (e: Exception) {
                log("SYS", "FFE3 subscribe failed: ${e.message}")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (g !== gatt) return
            main.post {
                mtu = newMtu
                log("SYS", "MTU=$newMtu status=$status")
                update()
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (g !== gatt) return
            @Suppress("DEPRECATION")
            val v = c.value ?: return
            onNotify(v)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (g !== gatt) return
            onNotify(value)
        }
    }

    @SuppressLint("MissingPermission")
    private fun onReady(g: BluetoothGatt) {
        main.post {
            connected = true
            connecting = false
            reconnectAttempts = 0
            main.removeCallbacks(reconnectRunnable)
            status = "Connected"
            lastRxAt = 0L
            rxCount = 0
            log("SYS", "Connected — Kove TFT ready (${deviceName} ${deviceAddress})")
            prefs?.edit()?.putString("last_addr", deviceAddress)?.putString("last_name", deviceName)?.apply()
            lastDeviceAddress = deviceAddress
            lastDeviceName = deviceName
            update()
            startProbe()
        }
    }

    private fun clearGatt() {
        try { gatt?.disconnect() } catch (_: Exception) { }
        try { gatt?.close() } catch (_: Exception) { }
        gatt = null
        writeChar = null
        notifyChar = null
        notifyChar2 = null
        rxBuffer.setLength(0)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        manualDisconnect = true
        reconnectAttempts = 0
        writeQueue.clear()
        writePumpScheduled = false
        writeRetries = 0
        main.removeCallbacksAndMessages(null)
        log("SYS", "Disconnect requested")
        try { gatt?.disconnect() } catch (_: Exception) { }
        clearGatt()
        connected = false
        connecting = false
        status = "Disconnected"
        update()
    }

    // ───────────────────────── BLE notifications & telemetry ─────────────────────────

    private fun onNotify(value: ByteArray) {
        val text = try { String(value, Charsets.UTF_8) } catch (_: Exception) { "" }
        main.post { processNotification(value, text) }
    }

    private fun processNotification(value: ByteArray, text: String) {
        lastRxAt = System.currentTimeMillis()
        rxCount += 1
        val printable = text.all { it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 }
        if (printable && text.isNotBlank()) {
            LogStore.add("RX", text.trim())
            if (KoveMedia.parseMusicControlStatus(text) != null) {
                KoveMedia.handle(appCtx, text) { LogStore.add("BTN", it) }
            }
            val frames = KoveProtocol.framesFrom(rxBuffer, text)
            for (f in frames) {
                val m = KoveProtocol.parse(f) ?: continue
                KoveProtocol.describe(m)?.let { LogStore.add("DATA", it) }
                applyMessage(m)
            }
        } else {
            val hex = value.joinToString(" ") { String.format("%02X", it) }
            LogStore.add("RX", "hex ${value.size}b: $hex")
        }
        update()
    }

    private fun applyMessage(m: KoveMessage) {
        if (m.msgId == 10) {
            when (m.item) {
                1 -> {
                    m.current?.let { speed = it.coerceAtLeast(0) }
                    m.max?.let { maxSpeed = it }
                    m.average?.let { averageSpeed = it }
                }
                2 -> {
                    m.totalRaw?.let { odometerKm = KoveProtocol.odometerKm(it) }
                    m.subtotalRaw?.let { tripKm = KoveProtocol.tripKm(it) }
                }
                3 -> {
                    m.tirePressure?.let { tirePressure = it }
                    m.remainingOil?.let { remainingOil = it }
                    m.endurance?.let { enduranceKm = it }
                }
                4 -> m.tag?.let { sendClock(it) }
                6 -> {
                    m.version?.let { firmwareVersion = it }
                    m.sysVersion?.let { sysVersion = it }
                    m.mcuVersion?.let { mcuVersion = it }
                    m.btVersion?.let { btVersion = it }
                }
                53 -> {
                    m.lockStatus?.let { lockStatus = it }
                    m.needActive?.let { needActive = it }
                    m.bid?.let { bid = it }
                }
            }
        } else if (m.msgId == 27) {
            when (m.funcName) {
                "TUC" -> {
                    m.tuc?.let { tuc = it }
                    m.tucs?.let { tucs = it }
                }
            }
        } else if (m.msgId == 25 && m.msgType == 17) {
            m.altitude?.let { altitude = it }
        }
    }

    // ───────────────────────── Writes ─────────────────────────

    @SuppressLint("MissingPermission")
    private fun writeNow(json: String): Boolean {
        val g = gatt
        val w = writeChar
        if (g == null || w == null || !connected) {
            LogStore.add("ERR", "TX skipped (not connected): $json")
            return false
        }
        return try {
            val bytes = json.toByteArray(Charsets.UTF_8)
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(w, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                w.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                w.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(w)
            }
            LogStore.add("TX", "$json  → write=$ok")
            ok
        } catch (e: Exception) {
            LogStore.add("ERR", "TX failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    // GATT allows one outstanding write; back-to-back writes return false and the packet is lost.
    // All sends go through one paced queue (>=250 ms) with one retry when the stack reports busy.
    private val writeQueue = ArrayDeque<String>()
    private var writePumpScheduled = false
    private var writeRetries = 0
    private val writePump: Runnable = object : Runnable {
        override fun run() {
            writePumpScheduled = false
            val json = writeQueue.removeFirstOrNull() ?: return
            val ok = writeNow(json)
            if (ok) {
                writeRetries = 0
            } else if (connected && writeChar != null && writeRetries < 2) {
                writeRetries++
                writeQueue.addFirst(json)
            } else {
                writeRetries = 0
                if (connected && writeChar != null) LogStore.add("ERR", "TX dropped after retries: $json")
            }
            if (writeQueue.isNotEmpty()) {
                writePumpScheduled = true
                main.postDelayed(this, 250L)
            }
        }
    }

    fun sendJson(json: String) {
        val clean = json.trim()
        if (clean.isEmpty()) return
        main.post {
            if (writeQueue.size >= 24) {
                LogStore.add("ERR", "TX queue full — dropping: $clean")
            } else {
                writeQueue.addLast(clean)
            }
            if (!writePumpScheduled) {
                writePumpScheduled = true
                main.postDelayed(writePump, 0L)
            }
        }
    }

    private fun sendClock(tag: Int) {
        val now = clockFmt.format(Date())
        sendJson("{\"msg_id\":11,\"time\":\"$now\",\"tag\":$tag}")
        LogStore.add("SYS", "Clock sync reply tag=$tag time=$now")
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!connected) return
            if (autoPoll) sendJson("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}")
            val next = if (pollMs > 0) pollMs.toLong() else 2000L
            main.postDelayed(this, next)
        }
    }

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!connected) return
            sendJson("{\"msg_id\":25,\"msg_type\":24,\"msg_source\":2,\"status\":1}")
            main.postDelayed(this, 5000L)
        }
    }

    private fun startProbe() {
        main.removeCallbacks(pollRunnable)
        main.removeCallbacks(heartbeatRunnable)
        // paced initial handshake (raw JSON works on 525X; logs show every response)
        main.postDelayed({ if (connected) sendJson("{\"msg_id\":27,\"func\":\"PAIR\",\"act\":\"get_pairinfo\"}") }, 200)
        main.postDelayed({ if (connected) sendJson("{\"msg_id\":13}") }, 500)
        main.postDelayed({ if (connected) sendJson("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}") }, 800)
        main.postDelayed({ if (connected) sendJson("{\"msg_id\":27,\"func\":\"CAR_INFO\",\"act\":\"get_car_info\"}") }, 1100)
        main.postDelayed({
            if (connected) {
                val now = clockFmt.format(Date())
                sendJson("{\"msg_id\":11,\"time\":\"$now\",\"tag\":-1}")
                sendJson("{\"msg_id\":11,\"time\":\"$now\",\"tag\":0}")
            }
        }, 1400)
        main.postDelayed(pollRunnable, 2000)
        main.postDelayed(heartbeatRunnable, 3000)
    }

    /** Enable mirror (type 23) and DVR/record (type 21) flags on the TFT over BLE. */
    fun sendMirrorFlags() {
        if (!connected) {
            LogStore.add("SYS", "mirror flags skipped (BLE not connected)")
            return
        }
        sendJson("{\"msg_id\":25,\"msg_type\":23,\"msg_source\":2,\"status\":1}")
        sendJson("{\"msg_id\":25,\"msg_type\":21,\"msg_source\":2,\"status\":1}")
        LogStore.add("SYS", "mirror flags queued (msg_type 23 + 21)")
    }

    /** Manual one-shot commands from the UI. */
    fun command(kind: String) {
        when (kind) {
            "PAIR" -> sendJson("{\"msg_id\":27,\"func\":\"PAIR\",\"act\":\"get_pairinfo\"}")
            "VERSION" -> sendJson("{\"msg_id\":13}")
            "TUC" -> sendJson("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}")
            "CAR_INFO" -> sendJson("{\"msg_id\":27,\"func\":\"CAR_INFO\",\"act\":\"get_car_info\"}")
            "CLOCK" -> {
                val now = clockFmt.format(Date())
                sendJson("{\"msg_id\":11,\"time\":\"$now\",\"tag\":-1}")
                sendJson("{\"msg_id\":11,\"time\":\"$now\",\"tag\":0}")
            }
            "PROBE" -> startProbe()
        }
    }

    fun setPolling(enabled: Boolean, ms: Int) {
        autoPoll = enabled
        pollMs = ms
        if (connected) {
            main.removeCallbacks(pollRunnable)
            main.postDelayed(pollRunnable, ms.toLong().coerceAtLeast(500L))
        }
        LogStore.add("SYS", "Polling enabled=$enabled interval=${ms}ms")
    }
}
