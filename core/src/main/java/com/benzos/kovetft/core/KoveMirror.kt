package com.benzos.kovetft.core

import android.app.Activity
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kove / ThinkerRide TFT mirroring session:
 *  - local-only Wi-Fi to the bike AP (default internet stays on cellular)
 *  - TCP servers: 17818 control, 15456 H.264 video, 15457 heartbeat
 *  - MediaProjection -> 800x480 Surface -> MediaCodec H.264 Annex-B
 */
object KoveMirror {
    private var targetWidth by mutableStateOf(800)
    private var targetHeight by mutableStateOf(480)
    val W: Int get() = targetWidth
    val H: Int get() = targetHeight

    fun setSize(w: Int, h: Int) {
        if (active) return
        targetWidth = w
        targetHeight = h
        notifyUi()
    }

    /** Center-crop the phone screen so it fills the TFT (removes letterbox bars). Landscape only. */
    var fillScreen by mutableStateOf(false)
        private set

    fun setFill(enabled: Boolean) {
        if (active) return
        fillScreen = enabled
        notifyUi()
    }

    /** True when the current session is TFT Navigation (own WebView map, no phone screen capture). */
    var navMode by mutableStateOf(false)
    var aaMode by mutableStateOf(false)
    private var aaReceiver: io.motohub.android.aa.AaReceiver? = null
        private set
    private var navLat = 0.0
    private var navLon = 0.0
    private var navPresentation: KoveNavPresentation? = null

    const val PORT_CONTROL = 17818
    const val PORT_VIDEO = 15456
    const val PORT_HEARTBEAT = 15457
    private const val DPI = 160

    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private var appCtx: Context? = null
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var executor = Executors.newCachedThreadPool()
    private var wifiSsid = ""
    private var wifiPassword = ""

    var active by mutableStateOf(false)
    var status by mutableStateOf("idle")
    var wifiConnected by mutableStateOf(false)
    var controlConnected by mutableStateOf(false)
    var videoConnected by mutableStateOf(false)
    var heartbeatConnected by mutableStateOf(false)
    var frames by mutableStateOf(0)
    var lastError by mutableStateOf("")
    var firmwareVersion by mutableStateOf("")
    var tucValue by mutableStateOf("")
    var tucsValue by mutableStateOf<Int?>(null)
    var productForm by mutableStateOf<Int?>(null)
    var dashMac by mutableStateOf("")
    var versionSeen by mutableStateOf(false)
    var fillActive by mutableStateOf(false)
    var onUpdate: (() -> Unit)? = null

    // servers / sockets
    private var controlServer: ServerSocket? = null
    private var videoServer: ServerSocket? = null
    private var heartbeatServer: ServerSocket? = null
    private var controlSocket: Socket? = null
    private var videoSocket: Socket? = null
    private var heartbeatSocket: Socket? = null
    private var controlOut: OutputStream? = null
    @Volatile private var videoOut: OutputStream? = null
    private val controlWriteLock = Any()
    private val videoWriteLock = Any()
    @Volatile private var handshakeDone = false
    @Volatile private var handshakeGen = 0
    private var activationWarned = false
    private val handshakeScheduled = AtomicBoolean(false)
    // Re-pushes the call overlay while a call is not idle (recovers a missed push / reloaded page).
    private val callReassert = object : Runnable {
        override fun run() {
            if (!active || navPresentation == null) return
            try { navPresentation?.showCall(KoveCall.state, KoveCall.number, KoveCall.name) } catch (_: Exception) { }
            if (KoveCall.state != "idle" && active && navPresentation != null) main.postDelayed(this, 1500L)
        }
    }

    // encoder
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: android.hardware.display.VirtualDisplay? = null
    @Volatile private var csd: ByteArray? = null
    @Volatile private var needCsd = true
    private var encoderThread: Thread? = null
    private var fillScaler: KoveFill? = null

    private fun log(tag: String, msg: String) = LogStore.add(tag, msg)
    private fun state(s: String) {
        status = s
        log("MIRROR", s)
        notifyUi()
    }
    private fun notifyUi() {
        main.post { onUpdate?.invoke() }
    }

    fun start(ctx: Context, proj: MediaProjection, ssid: String, password: String) {
        stopInternal(releaseWifi = true)
        navMode = false
        aaMode = false
        appCtx = ctx.applicationContext
        wifiSsid = ssid.trim()
        wifiPassword = password
        projection = proj
        running.set(true)
        active = true
        frames = 0
        lastError = ""
        handshakeDone = false
        handshakeScheduled.set(false)
        activationWarned = false
        executor = Executors.newCachedThreadPool()
        controlConnected = false
        videoConnected = false
        heartbeatConnected = false
        wifiConnected = false
        firmwareVersion = ""
        tucValue = ""
        tucsValue = null
        productForm = null
        dashMac = ""
        versionSeen = false
        fillActive = false
        status = "starting local Wi-Fi + projection"
        log("MIRROR", "SESSION START target=${W}x${H} ssid='${wifiSsid}' password=${if (password.isBlank()) "none" else "set"} fill=${if (fillScreen) "on" else "off"}")
        KoveBle.sendMirrorFlags()
        notifyUi()

        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                log("MIRROR", "MediaProjection stopped by system/user (locking the phone or turning the display off stops Android screen capture)")
                if (running.get()) {
                    main.post {
                        state("projection stopped — keep phone unlocked; press START MIRROR again")
                        stopInternal(releaseWifi = true)
                    }
                }
            }
        }
        projectionCallback = cb
        try {
            proj.registerCallback(cb, main)
        } catch (e: Exception) {
            log("ERR", "projection.registerCallback: ${e.message}")
        }

        KoveWifi.connectLocal(
            ctx = ctx,
            rawSsid = wifiSsid,
            password = password,
            onReady = { _network, ip ->
                if (!running.get()) return@connectLocal
                wifiConnected = true
                log("MIRROR", "Wi-Fi ready ip=$ip → starting TCP servers")
                state("Wi-Fi ready ($ip) · starting TCP 17818/15456/15457")
                startServers(ip)
                startEncoder()
            },
            onLost = {
                wifiConnected = false
                log("MIRROR", "Wi-Fi lost during mirror")
                closeClientSockets()
                state("Wi-Fi lost · waiting/reconnect or stop")
                notifyUi()
            },
            onError = { msg -> handleWifiFailure(msg) },
        )
    }

    /** Push current call state to the TFT navigation overlay (no-op outside NAV mode). */
    fun refreshCallOverlay() {
        // WebView methods must run on the main thread; never let a call-state callback throw into the void.
        main.removeCallbacks(callReassert)
        main.post {
            try {
                navPresentation?.showCall(KoveCall.state, KoveCall.number, KoveCall.name)
            } catch (e: Exception) {
                log("ERR", "call overlay push: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        if (KoveCall.state != "idle" && active && navMode) main.postDelayed(callReassert, 1500L)
    }

    /** Start TFT Navigation: our own map rendered in a private virtual display (phone can lock). */
    fun startNav(ctx: Context, ssid: String, password: String, lat: Double, lon: Double) {
        stopInternal(releaseWifi = true)
        navMode = true
        appCtx = ctx.applicationContext
        wifiSsid = ssid.trim()
        wifiPassword = password
        navLat = lat
        navLon = lon
        projection = null
        running.set(true)
        active = true
        frames = 0
        lastError = ""
        handshakeDone = false
        handshakeScheduled.set(false)
        activationWarned = false
        executor = Executors.newCachedThreadPool()
        controlConnected = false
        videoConnected = false
        heartbeatConnected = false
        wifiConnected = false
        firmwareVersion = ""
        tucValue = ""
        tucsValue = null
        productForm = null
        dashMac = ""
        versionSeen = false
        fillActive = false
        status = "starting TFT nav"
        log("MIRROR", "TFT NAV SESSION START target=${W}x${H} dest=$navLat,$navLon ssid='${wifiSsid}'")
        KoveBle.sendMirrorFlags()
        notifyUi()
        KoveWifi.connectLocal(
            ctx = ctx,
            rawSsid = wifiSsid,
            password = password,
            onReady = { _network, ip ->
                if (!running.get()) return@connectLocal
                wifiConnected = true
                log("MIRROR", "Wi-Fi ready ip=$ip → starting TFT nav servers")
                state("Wi-Fi ready ($ip) · TFT NAV")
                startServers(ip)
                startEncoder()
            },
            onLost = {
                wifiConnected = false
                log("MIRROR", "Wi-Fi lost during TFT nav")
                closeClientSockets()
                state("Wi-Fi lost · waiting/reconnect or stop")
                notifyUi()
            },
            onError = { msg -> handleWifiFailure(msg) },
        )
    }

    /** Start Android Auto mode: AA's decoded H.264 renders straight onto the encoder input surface. */
    fun startAa(ctx: Context, ssid: String, password: String) {
        stopInternal(releaseWifi = true)
        navMode = false
        aaMode = true
        appCtx = ctx.applicationContext
        wifiSsid = ssid.trim()
        wifiPassword = password
        projection = null
        running.set(true)
        active = true
        frames = 0
        lastError = ""
        handshakeDone = false
        handshakeScheduled.set(false)
        activationWarned = false
        executor = Executors.newCachedThreadPool()
        controlConnected = false
        videoConnected = false
        heartbeatConnected = false
        wifiConnected = false
        firmwareVersion = ""
        tucValue = ""
        tucsValue = null
        productForm = null
        dashMac = ""
        versionSeen = false
        fillActive = false
        status = "starting Android Auto"
        log("MIRROR", "AA SESSION START target=${W}x${H} ssid='${wifiSsid}'")
        KoveBle.sendMirrorFlags()
        notifyUi()
        KoveWifi.connectLocal(
            ctx = ctx,
            rawSsid = wifiSsid,
            password = password,
            onReady = { _network, ip ->
                if (!running.get()) return@connectLocal
                wifiConnected = true
                log("MIRROR", "Wi-Fi ready ip=$ip → starting AA servers")
                state("Wi-Fi ready ($ip) · ANDROID AUTO")
                startServers(ip)
                startEncoder()
            },
            onLost = {
                wifiConnected = false
                log("MIRROR", "Wi-Fi lost during Android Auto")
                closeClientSockets()
                state("Wi-Fi lost · waiting/reconnect or stop")
                notifyUi()
            },
            onError = { msg -> handleWifiFailure(msg) },
        )
    }

    private fun startAaReceiver(ctx: Context, surface: Surface) {
        try {
            val profile = io.motohub.android.androidauto.AndroidAutoCapabilityProfiles.fallback()
            val r = io.motohub.android.aa.AaReceiver(
                context = ctx,
                encoderSurface = surface,
                log = { msg -> log("AA", msg) },
                onVideoReady = { log("AA", "first AA video frame on encoder surface") },
                onSessionEnded = { clean, userExit -> log("AA", "session ended clean=$clean userExit=$userExit") },
                mapTouchToSource = { x, y -> x to y },
                capabilityProfile = profile,
            )
            aaReceiver = r
            val ok = r.start()
            log("AA", "AaReceiver.start()=$ok (listening :${io.motohub.android.aa.AaReceiver.listeningPort}, dialing AA head-unit server :5277)")
        } catch (e: Exception) {
            log("ERR", "AA start failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun handleWifiFailure(msg: String) {
        if (!running.get() && !active) return
        lastError = msg
        log("ERR", "mirror failed: $msg")
        stopInternal(releaseWifi = true)
        status = "failed: $msg"
        notifyUi()
    }

    fun stop() {
        log("MIRROR", "STOP requested")
        stopInternal(releaseWifi = true)
    }

    private fun stopInternal(releaseWifi: Boolean) {
        main.removeCallbacks(callReassert)
        val wasActive = active || running.get()
        running.set(false)
        active = false
        if (releaseWifi) KoveWifi.release()
        closeServersAndClients()
        stopEncoder()
        try {
            projectionCallback?.let { projection?.unregisterCallback(it) }
        } catch (_: Exception) { }
        projectionCallback = null
        try { projection?.stop() } catch (_: Exception) { }
        projection = null
        navMode = false
        aaMode = false
        try { executor.shutdownNow() } catch (_: Exception) { }
        wifiConnected = false
        controlConnected = false
        videoConnected = false
        heartbeatConnected = false
        notifyUi()
        if (wasActive) {
            status = "stopped"
            log("MIRROR", "SESSION STOPPED")
            notifyUi()
        } else {
            status = "idle"
        }
    }

    // ───────────────────────── Servers ─────────────────────────

    private fun bindServer(port: Int, ip: String): ServerSocket? {
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(ip, port))
            ss.soTimeout = 1200
            log("MIRROR", "LISTEN $ip:$port")
            ss
        } catch (e: Exception) {
            lastError = "bind $ip:$port failed: ${e.message}"
            log("ERR", lastError)
            null
        }
    }

    private fun startServers(ip: String) {
        if (controlServer != null) {
            log("MIRROR", "servers already running")
            return
        }
        controlServer = bindServer(PORT_CONTROL, ip)
        videoServer = bindServer(PORT_VIDEO, ip)
        heartbeatServer = bindServer(PORT_HEARTBEAT, ip)
        controlServer?.let { ss -> executor.execute { controlAcceptLoop(ss) } }
        videoServer?.let { ss -> executor.execute { videoAcceptLoop(ss) } }
        heartbeatServer?.let { ss -> executor.execute { heartbeatAcceptLoop(ss) } }
    }

    private fun closeServersAndClients() {
        closeClientSockets()
        try { controlServer?.close() } catch (_: Exception) { }
        try { videoServer?.close() } catch (_: Exception) { }
        try { heartbeatServer?.close() } catch (_: Exception) { }
        controlServer = null; videoServer = null; heartbeatServer = null
    }

    private fun closeClientSockets() {
        try { controlSocket?.close() } catch (_: Exception) { }
        try { videoSocket?.close() } catch (_: Exception) { }
        try { heartbeatSocket?.close() } catch (_: Exception) { }
        controlSocket = null; videoSocket = null; heartbeatSocket = null
        controlOut = null; videoOut = null
        controlConnected = false; videoConnected = false; heartbeatConnected = false
    }

    // ───────────────────────── Control 17818 ─────────────────────────

    private fun controlAcceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val s = try { ss.accept() } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            try { s.tcpNoDelay = true } catch (_: Exception) { }
            log("CTRL", "TFT connected to control 17818 from ${s.inetAddress?.hostAddress}:${s.port}")
            controlSocket = s
            controlConnected = true
            handshakeDone = false
            handshakeScheduled.set(false)
            activationWarned = false
            handshakeGen++
            val gen = handshakeGen
            notifyUi()
            executor.execute { controlClientLoop(s, gen) }
        }
    }

    private fun controlClientLoop(s: Socket, gen: Int) {
        try {
            val out = s.getOutputStream()
            controlOut = out
            versionSeen = false
            // Opening query only; the binary handshake is sent 100 ms after the dash's first packet.
            writeControlRaw(out, listOf(KoveControl.openingQuery()))
            log("CTRL", "BOOTSTRAP: TUC GET (opening query)")

            // Steady 1 Hz control heartbeat (log summary only to keep console readable)
            executor.execute {
                var hbCount = 0
                try {
                    while (running.get() && !s.isClosed && gen == handshakeGen) {
                        Thread.sleep(1000)
                        synchronized(controlWriteLock) { out.write(KoveControl.heartbeat()); out.flush() }
                        hbCount++
                        if (hbCount == 1 || hbCount % 15 == 0) log("CTRL", "TX heartbeat 1Hz (#$hbCount)")
                    }
                } catch (_: Exception) { }
            }

            // Fallback if the dash never answers firmware version within 3 s.
            // Socket writes must run off the main thread (NetworkOnMainThreadException).
            executor.execute {
                try { Thread.sleep(3000L) } catch (_: InterruptedException) { return@execute }
                if (running.get() && !s.isClosed && controlSocket == s && !versionSeen) {
                    log("CTRL", "no firmware reply in 3s → fallback queries: product 01 0E, mac 01 11, INSIDENAVI 2/1")
                    val f = writeControlRaw(out, KoveControl.afterFirmware())
                    log("CTRL", if (f == 0) "fallback queries sent 4/4" else "ERR fallback queries incomplete ($f/4 failed)")
                }
            }

            // Activation hint: ThinkerRide firmware with TUC marker may wait for activated dashboard.
            main.postDelayed({
                if (running.get() && !s.isClosed && controlSocket == s && versionSeen && !videoConnected &&
                    (firmwareVersion.contains("_TUC=") || firmwareVersion.contains("TUC=")) && tucsValue != 1) {
                    log("CTRL", "WARN activation not confirmed (tucs=${tucsValue ?: "?"}) — if video never connects, open the official ThinkerRide app once to activate this dashboard")
                }
            }, 12000L)

            val reader = ControlFrameReader()
            val tmp = ByteArray(4096)
            val input = s.getInputStream()
            while (running.get() && !s.isClosed) {
                val n = input.read(tmp)
                if (n < 0) break
                if (n <= 0) continue
                val chunk = tmp.copyOf(n)
                val isHeartbeat = n >= 6 && chunk[0].toInt() == 0x02 && chunk[1].toInt() == 0x01 &&
                    chunk[2].toInt() == 0 && chunk[3].toInt() == 0 && chunk[4].toInt() == 0 && chunk[5].toInt() == 0
                if (isHeartbeat && n > 6) log("CTRL", "RX heartbeat chunk ${n}b (~${n / 6} probes)")
                if (!isHeartbeat) log("CTRL", "RX RAW ${n}b ${hex(chunk, 64)}")
                if (!handshakeDone && handshakeScheduled.compareAndSet(false, true)) {
                    // Delay 120 ms after the dash's first control packet, on a worker thread — never on main.
                    executor.execute {
                        try { Thread.sleep(120L) } catch (_: InterruptedException) { return@execute }
                        if (running.get() && !s.isClosed && controlSocket == s && !handshakeDone) {
                            log("CTRL", "first dash packet → handshake in 120ms")
                            triggerHandshake(out, gen)
                        }
                    }
                }
                val frames = reader.feed(chunk)
                for (f in frames) handleControlFrame(f, out)
            }
        } catch (e: Exception) {
            if (running.get()) log("CTRL", "control loop ended: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            controlConnected = false
            if (controlSocket == s) { controlSocket = null; controlOut = null }
            try { s.close() } catch (_: Exception) { }
            log("CTRL", "control client disconnected")
            notifyUi()
        }
    }

    /** Writes packet-by-packet; returns the number of failed packets (0 = all delivered). */
    private fun writeControlRaw(out: OutputStream, packets: List<ByteArray>): Int {
        var failed = 0
        synchronized(controlWriteLock) {
            for ((i, p) in packets.withIndex()) {
                val sz = try { p.size } catch (_: Exception) { -1 }
                try {
                    out.write(p)
                    out.flush()
                } catch (e: Exception) {
                    failed++
                    log("ERR", "CTRL write pkt#$i/${packets.size} (${sz}B) failed: ${e.javaClass.name}: ${e.message}")
                }
            }
        }
        return failed
    }

    private fun handleControlFrame(f: CtrlFrame, out: OutputStream) {
        if (f.type == 0xEE && f.sub == 0xFD) {
            val text = String(f.payload, StandardCharsets.UTF_8)
            log("CTRL", "RX JSON: $text")
            KoveMedia.handle(appCtx, text) { log("BTN", it) }
            val m = KoveProtocol.parse(text)
            if (m != null) {
                KoveProtocol.describe(m)?.let { log("DATA", it) }
                if (m.msgId == 27 && m.funcName == "TUC") {
                    m.tuc?.let { if (it.isNotBlank()) tucValue = it }
                    m.tucs?.let { tucsValue = it }
                    log("CTRL", "TUC act=${m.act} tuc=${m.tuc ?: "?"} tucs=${m.tucs ?: "?"}")
                    val ts = m.tucs
                    if (ts != null && ts != 1 && !activationWarned) {
                        activationWarned = true
                        log("CTRL", "WARN activation not confirmed (tucs=$ts) — if video never connects, open the official ThinkerRide app once to activate this dashboard")
                    }
                    publishInfo()
                    notifyUi()
                }
            }
            return
        }
        if (f.type == 0x02 && f.sub == 0x01 && f.payload.isEmpty()) {
            writeControlRaw(out, listOf(KoveControl.heartbeat()))
            log("CTRL", "RX heartbeat → echoed")
            return
        }
        if (f.type == 0x01 && f.sub == 0x02) {
            val fw = KoveControl.firmwareText(f.payload)
            versionSeen = true
            firmwareVersion = fw
            log("CTRL", "FW VERSION (${f.payload.size}B): ${fw.take(240)}")
            val embedded = KoveControl.tucFromVersion(fw)
            if (!embedded.isNullOrBlank()) tucValue = embedded
            if (fw.contains("_TUC=") || fw.contains("TUC=")) {
                log("CTRL", "version carries TUC marker; embedded=${embedded ?: "?"} tucs=${tucsValue ?: "?"}")
            }
            if (!handshakeDone) {
                if (handshakeScheduled.get()) {
                    log("CTRL", "fw reply before scheduled handshake — letting the 120 ms burst send product/mac/nav queries")
                    handshakeDone = true
                } else {
                    log("CTRL", "→ product 01 0E, mac 01 11, INSIDENAVI 2/1")
                    val f = writeControlRaw(out, KoveControl.afterFirmware())
                    if (f > 0) log("ERR", "CTRL post-firmware queries incomplete ($f/4 writes failed)")
                }
            } else {
                log("CTRL", "fw reply after reference handshake — queries already sent")
            }
            publishInfo()
            notifyUi()
            return
        }
        if (f.type == 0x01 && f.sub == 0x0F) {
            val v = KoveControl.intFromPayload(f.payload)
            productForm = v
            log("CTRL", "PRODUCT FORM = $v")
            notifyUi()
            return
        }
        if (f.type == 0x01 && f.sub == 0x12) {
            val mac = KoveControl.firmwareText(f.payload)
            dashMac = mac
            log("CTRL", "DASH MAC = $mac")
            notifyUi()
            return
        }
        if (f.type == 0x01 && f.sub == 0x15) {
            log("CTRL", "STATUS 0x15 payload=${KoveControl.intFromPayload(f.payload)}")
            return
        }
        val txt = try { String(f.payload, StandardCharsets.UTF_8).filter { it.code in 32..126 } } catch (_: Exception) { "" }
        log("CTRL", "RX type=0x${f.type.toString(16).uppercase().padStart(2, '0')} sub=0x${f.sub.toString(16).uppercase().padStart(2, '0')} len=${f.payload.size} ${if (txt.isNotBlank()) "txt=${txt.take(160)}" else ""} hex=${hex(f.payload, 48)}")
    }

    private fun publishInfo() {
        val fw = firmwareVersion
        val tuc = tucValue
        val tucs = tucsValue
        main.post {
            if (fw.isNotBlank()) KoveBle.firmwareVersion = fw
            if (tuc.isNotBlank()) KoveBle.tuc = tuc
            if (tucs != null) KoveBle.tucs = tucs
        }
    }

    private fun processControlBuffer(buf: ByteArrayOutputStream, out: OutputStream, gen: Int) {
        while (buf.size() > 0) {
            val b = buf.toByteArray()
            // TFT heartbeat 02 01 00 00 00 00 — echo + handshake
            if (b.size >= 6 && b[0].toInt() == 0x02 && b[1].toInt() == 0x01 &&
                b[2].toInt() == 0 && b[3].toInt() == 0 && b[4].toInt() == 0 && b[5].toInt() == 0) {
                try { synchronized(controlWriteLock) { out.write(b, 0, 6); out.flush() } } catch (_: Exception) { }
                log("CTRL", "RX TFT heartbeat → echoed")
                triggerHandshake(out, gen)
                consume(buf, 6)
                continue
            }
            // framed JSON: EE FD len(4 BE) payload FF
            if (b.size >= 2 && b[0].toInt() == 0xEE && b[1].toInt() == 0xFD) {
                if (b.size < 6) return
                val len = ((b[2].toInt() and 0xFF) shl 24) or ((b[3].toInt() and 0xFF) shl 16) or
                    ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
                if (len < 0 || len > 65536) {
                    log("CTRL", "bad framed length=$len — resync")
                    consume(buf, 1)
                    continue
                }
                if (b.size < 6 + len + 1) return
                val payload = String(b, 6, len, StandardCharsets.UTF_8)
                log("CTRL", "RX framed JSON: $payload")
                KoveMedia.handle(appCtx, payload) { log("BTN", it) }
                triggerHandshake(out, gen)
                consume(buf, 6 + len + 1)
                continue
            }
            // raw JSON from control channel
            if (b[0].toInt() == '{'.code) {
                var depth = 0
                var end = -1
                for (i in b.indices) {
                    when (b[i].toInt()) {
                        '{'.code -> depth++
                        '}'.code -> { depth--; if (depth == 0) { end = i; break } }
                    }
                }
                if (end < 0) return
                val js = String(b, 0, end + 1, StandardCharsets.UTF_8)
                log("CTRL", "RX JSON: $js")
                KoveMedia.handle(appCtx, js) { log("BTN", it) }
                triggerHandshake(out, gen)
                consume(buf, end + 1)
                continue
            }
            // unknown binary (e.g. version/state replies) — log and try handshake
            log("CTRL", "RX binary ${b.size}b ${hex(b, 64)}")
            consume(buf, b.size)
            triggerHandshake(out, gen)
        }
    }

    private fun consume(buf: ByteArrayOutputStream, n: Int) {
        val b = buf.toByteArray()
        buf.reset()
        if (b.size > n) buf.write(b, n, b.size - n)
    }

    private fun triggerHandshake(out: OutputStream, gen: Int) {
        synchronized(controlWriteLock) {
            if (handshakeDone) return
            handshakeDone = true
        }
        try {
            log("CTRL", "handshake: 01 01 / 01 17=2 / 01 12(256B identity) / 01 0E / 01 11 + INSIDENAVI 2,1")
            val pkts = KoveControl.bootstrapInitial("rider@kovetft.app")
            val failed = writeControlRaw(out, pkts)
            if (failed == 0) {
                log("CTRL", "handshake OK ${pkts.size}/${pkts.size}")
            } else {
                log("ERR", "CTRL handshake incomplete ($failed/${pkts.size} writes failed)")
                synchronized(controlWriteLock) { handshakeDone = false }
                handshakeScheduled.set(false)
            }
        } catch (e: Exception) {
            log("ERR", "control handshake failed: ${e.message}")
            synchronized(controlWriteLock) { handshakeDone = false }
            handshakeScheduled.set(false)
        }
    }

    private fun sendFramedJson(out: OutputStream, json: String) {
        val jb = json.toByteArray(StandardCharsets.UTF_8)
        val buf = ByteArray(2 + 4 + jb.size + 1)
        buf[0] = 0xEE.toByte(); buf[1] = 0xFD.toByte()
        buf[2] = ((jb.size shr 24) and 0xFF).toByte()
        buf[3] = ((jb.size shr 16) and 0xFF).toByte()
        buf[4] = ((jb.size shr 8) and 0xFF).toByte()
        buf[5] = (jb.size and 0xFF).toByte()
        System.arraycopy(jb, 0, buf, 6, jb.size)
        buf[6 + jb.size] = 0xFF.toByte()
        synchronized(controlWriteLock) {
            out.write(buf); out.flush()
        }
    }

    // ───────────────────────── Video 15456 ─────────────────────────

    private fun videoAcceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val s = try { ss.accept() } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            try { s.tcpNoDelay = true } catch (_: Exception) { }
            log("VIDEO", "TFT connected to video 15456 from ${s.inetAddress?.hostAddress}:${s.port}")
            // close previous
            try { videoSocket?.close() } catch (_: Exception) { }
            videoSocket = s
            videoConnected = true
            frames = 0
            needCsd = true
            notifyUi()
            try {
                val out = s.getOutputStream()
                synchronized(videoWriteLock) {
                    sendVideoHeader(out)
                    videoOut = out
                }
                requestKeyFrame()
                // video heartbeat every 2s on 15456
                executor.execute {
                    val hb = byteArrayOf(0x02, 0x01, 0x00, 0x00, 0x00, 0x00)
                    try {
                        while (running.get() && !s.isClosed) {
                            Thread.sleep(2000)
                            synchronized(videoWriteLock) { if (videoOut != null) { out.write(hb); out.flush() } }
                        }
                    } catch (_: Exception) { }
                }
                // single reader thread: log any TFT bytes + detect disconnect
                executor.execute {
                    try {
                        s.soTimeout = 1200
                        val input = s.getInputStream()
                        val tmp = ByteArray(1024)
                        while (running.get() && !s.isClosed) {
                            val n = try { input.read(tmp) } catch (_: SocketTimeoutException) { continue }
                            if (n < 0) break
                            if (n > 0) log("VIDEO", "RX ${n}b ${hex(tmp.copyOf(n), 40)}")
                        }
                    } catch (_: Exception) { }
                    if (videoSocket == s) {
                        videoSocket = null
                        videoOut = null
                        videoConnected = false
                        try { s.close() } catch (_: Exception) { }
                        log("VIDEO", "video client disconnected")
                        notifyUi()
                    }
                }
            } catch (e: Exception) {
                log("ERR", "video client setup: ${e.message}")
                try { s.close() } catch (_: Exception) { }
            }
        }
    }

    private fun sendVideoHeader(out: OutputStream) {
        val buf = ByteArray(69)
        val name = "android".toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(name, 0, buf, 0, minOf(name.size, 65))
        buf[65] = ((W shr 8) and 0xFF).toByte()
        buf[66] = (W and 0xFF).toByte()
        buf[67] = ((H shr 8) and 0xFF).toByte()
        buf[68] = (H and 0xFF).toByte()
        synchronized(videoWriteLock) {
            out.write(buf); out.flush()
        }
        log("VIDEO", "TX VideoSize header 69B: name=android ${W}x${H}")
    }

    // ───────────────────────── Heartbeat 15457 ─────────────────────────

    private fun heartbeatAcceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val s = try { ss.accept() } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            try { s.tcpNoDelay = true } catch (_: Exception) { }
            log("MIRROR", "TFT connected to heartbeat 15457 from ${s.inetAddress?.hostAddress}:${s.port}")
            try { heartbeatSocket?.close() } catch (_: Exception) { }
            heartbeatSocket = s
            heartbeatConnected = true
            notifyUi()
            executor.execute {
                try {
                    val input = s.getInputStream()
                    val tmp = ByteArray(512)
                    s.soTimeout = 1200
                    while (running.get() && !s.isClosed) {
                        val n = try { input.read(tmp) } catch (_: SocketTimeoutException) { continue }
                        if (n < 0) break
                        if (n > 0) {
                            val bytes = tmp.copyOf(n)
                            val text = String(bytes, StandardCharsets.UTF_8)
                            log("MIRROR", "HEARTBEAT RX ${n}b ${hex(bytes, 120)}")
                            if (text.isNotBlank()) {
                                log("BTN", "heartbeat text: ${text.filter { it.code in 32..126 }.take(200)}")
                                KoveMedia.handle(appCtx, text) { log("BTN", it) }
                            }
                        }
                    }
                } catch (_: Exception) { }
            }
            executor.execute {
                try {
                    val out = s.getOutputStream()
                    val hb = byteArrayOf(0x02, 0x01, 0x00, 0x00, 0x00, 0x00)
                    while (running.get() && !s.isClosed) {
                        out.write(hb); out.flush()
                        Thread.sleep(450)
                    }
                } catch (_: Exception) { }
                if (heartbeatSocket == s) {
                    heartbeatSocket = null
                    heartbeatConnected = false
                    try { s.close() } catch (_: Exception) { }
                    log("MIRROR", "heartbeat client disconnected")
                    notifyUi()
                }
            }
        }
    }

    // ───────────────────────── Screen capture / H.264 ─────────────────────────

    private fun startEncoder() {
        if (codec != null) return
        val proj = projection
        if (!navMode && !aaMode && proj == null) { log("ERR", "startEncoder: projection null"); return }
        main.post {
            if (!running.get() || codec != null) return@post
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, W * H * 3)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                    if (Build.VERSION.SDK_INT >= 29) {
                        // KEY_FRAME_RATE is only a rate-control hint: the surface feeds ~60 fps unless capped,
                        // which overruns cheap TFT decoders (call overlay looked seconds late).
                        setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f)
                    }
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    // Baseline + CBR + no B-frames keeps TFT decode latency low.
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }
                val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = c.createInputSurface()
                c.start()
                codec = c
                inputSurface = surface
                if (aaMode) {
                    val cctx = appCtx
                    if (cctx == null) {
                        log("ERR", "AA: app context missing")
                        lastError = "AA context missing"
                    } else {
                        startAaReceiver(cctx, surface)
                    }
                } else if (navMode) {
                    val cctx = appCtx
                    if (cctx == null) {
                        log("ERR", "NAV: app context missing")
                        lastError = "nav context missing"
                    } else {
                        val np = KoveNavPresentation(cctx, surface, W, H, navLat, navLon) { msg -> log("NAV", msg) }
                        if (np.start()) {
                            navPresentation = np
                            np.showCall(KoveCall.state, KoveCall.number, KoveCall.name)
                            log("MIRROR", "TFT NAV virtual display + WebView started ${W}x${H} → maps.benzos.uk")
                        } else {
                            lastError = "nav presentation failed"
                            log("ERR", "NAV: presentation start failed")
                        }
                    }
                } else {
                    var usedFill = false
                    if (fillScreen && appCtx != null) {
                        val scaler = KoveFill(
                            ctx = appCtx!!,
                            projection = proj!!,
                            outSurface = surface,
                            outW = W,
                            outH = H,
                            log = { msg -> log("MIRROR", msg) },
                        )
                        if (scaler.start()) {
                            fillScaler = scaler
                            fillActive = true
                            usedFill = true
                            log("MIRROR", "FULLSCREEN fill active: phone ${W}x${H} crop → no letterbox")
                        } else {
                            scaler.release()
                            log("MIRROR", "FULLSCREEN fallback: direct projection (rotate phone landscape for FILL)")
                        }
                    } else if (fillScreen) {
                        log("MIRROR", "FULLSCREEN fallback: app context missing")
                    }
                    if (!usedFill) {
                        virtualDisplay = proj!!.createVirtualDisplay(
                            "KoveTFT", W, H, DPI,
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                            surface, null, main,
                        )
                    }
                }
                log("MIRROR", "VirtualDisplay + H.264 encoder started ${W}x${H}@30fps bitrate=${W * H * 3}")
                state("encoding ${W}x${H} · waiting TFT on 17818/15456/15457")
                encoderThread = Thread({ drainEncoder(c) }, "KoveTFT-Encoder").also {
                    it.isDaemon = true
                    it.start()
                }
            } catch (e: Exception) {
                lastError = "encoder start failed: ${e.javaClass.simpleName}: ${e.message}"
                log("ERR", lastError)
                state("encoder error: ${e.message}")
            }
        }
    }

    private fun drainEncoder(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var frameCount = 0
        var writeErrors = 0
        try {
            while (running.get()) {
                val idx = c.dequeueOutputBuffer(info, 20000)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> continue
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = c.outputFormat
                        val a = fmt.getByteBuffer("csd-0")
                        val b = fmt.getByteBuffer("csd-1")
                        if (a != null && b != null) {
                            val ab = ByteArray(a.remaining()); a.get(ab)
                            val bb = ByteArray(b.remaining()); b.get(bb)
                            csd = ab + bb
                            log("MIRROR", "encoder format: ${fmt.getString(MediaFormat.KEY_MIME)} csd=${ab.size}+${bb.size}B")
                        } else if (a != null) {
                            val ab = ByteArray(a.remaining()); a.get(ab); csd = ab
                            log("MIRROR", "encoder format: csd-0=${ab.size}B")
                        }
                        continue
                    }
                    idx >= 0 -> {
                        val outBuf = c.getOutputBuffer(idx)
                        if (outBuf != null && info.size > 0) {
                            val data = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(data)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                csd = data
                                log("MIRROR", "codec config buffer ${data.size}B")
                            } else {
                                val out = videoOut
                                if (out != null) {
                                    try {
                                        synchronized(videoWriteLock) {
                                            if (needCsd) {
                                                csd?.let { out.write(it); out.flush(); needCsd = false; log("VIDEO", "TX SPS/PPS ${it.size}B") }
                                            }
                                            out.write(data)
                                            out.flush()
                                        }
                                    } catch (e: Exception) {
                                        // One failed socket write must not kill the whole stream.
                                        writeErrors++
                                        if (writeErrors <= 3 || writeErrors % 300 == 0) {
                                            log("ERR", "video write failed #$writeErrors: ${e.javaClass.simpleName}: ${e.message}")
                                        }
                                    }
                                    frameCount++
                                    main.post { frames = frameCount }
                                    if (frameCount == 1 || frameCount % 60 == 0) {
                                        log("VIDEO", "TX frame #$frameCount ${data.size}B flags=${info.flags}")
                                        notifyUi()
                                    }
                                }
                            }
                        }
                        c.releaseOutputBuffer(idx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        } catch (e: Exception) {
            if (running.get()) log("ERR", "encoder drain error: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun requestKeyFrame() {
        try {
            codec?.setParameters(Bundle().apply {
                putInt(android.media.MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (_: Exception) { }
    }

    private fun stopEncoder() {
        try { aaReceiver?.stop() } catch (_: Exception) { }
        aaReceiver = null
        try { navPresentation?.stop() } catch (_: Exception) { }
        navPresentation = null
        try { fillScaler?.release() } catch (_: Exception) { }
        fillScaler = null
        fillActive = false
        // Join the drain thread BEFORE releasing codec/surfaces (use-after-release otherwise).
        val et = encoderThread
        encoderThread = null
        if (et != null && et !== Thread.currentThread()) {
            et.interrupt()
            try { et.join(1500) } catch (_: InterruptedException) { }
            if (et.isAlive) log("ERR", "encoder drain thread still alive after 1500 ms join")
        }
        try { virtualDisplay?.release() } catch (_: Exception) { }
        virtualDisplay = null
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        codec = null
        try { inputSurface?.release() } catch (_: Exception) { }
        inputSurface = null
        csd = null
        needCsd = true
    }

    private fun hex(b: ByteArray, max: Int): String =
        b.take(max).joinToString(" ") { String.format("%02X", it) } + if (b.size > max) " …(${b.size}B)" else ""
}
