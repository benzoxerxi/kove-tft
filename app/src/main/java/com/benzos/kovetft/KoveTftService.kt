package com.benzos.kovetft

import com.benzos.kovetft.core.*

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.media.MediaMetadata
import android.media.projection.MediaProjectionManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.os.PowerManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps BLE + logging + optional TFT Wi-Fi mirroring alive while the rider uses other apps.
 * Android 14+: the service declares mediaProjection before getMediaProjection().
 */
class KoveTftService : Service() {

    private var lastNotifyAt = 0L
    private var mirrorWake: PowerManager.WakeLock? = null
    private var mirrorWakeMode = 0
    private var keyProbe: MediaSession? = null
    private var keyProbePos = 0L
    @Volatile private var aaProbeRun = true
    private val keyProbeBump = object : Runnable {
        override fun run() {
            val sess = keyProbe ?: return
            try {
                keyProbePos = (keyProbePos + 500L) % 60000L
                sess.setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(keyProbeActions())
                        .setState(PlaybackState.STATE_PLAYING, keyProbePos, 1f)
                        .build()
                )
            } catch (_: Exception) { }
            Handler(Looper.getMainLooper()).postDelayed(this, 500L)
        }
    }

    private fun keyProbeActions(): Long =
        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND

    private val keyProbeHandler by lazy { Handler(Looper.getMainLooper()) }
    private var lastMusicVol = -1
    private val volObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            try {
                val v = Settings.System.getInt(contentResolver, "volume_music", -1)
                if (v != lastMusicVol) {
                    LogStore.add("BTN", "music volume changed $lastMusicVol → $v")
                    lastMusicVol = v
                }
            } catch (_: Exception) { }
        }
    }

    /** Legacy MEDIA_BUTTON fallback path (used when the system falls back from MediaSession routing). */
    private val mediaButtonProbe = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action != Intent.ACTION_MEDIA_BUTTON) return
            val ev: KeyEvent? = if (Build.VERSION.SDK_INT >= 33) {
                i.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                i.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            }
            LogStore.add("BTN", "MEDIA_BUTTON broadcast code=${ev?.keyCode} (${keyName(ev?.keyCode)}) action=${ev?.action} repeat=${ev?.repeatCount}")
        }
    }

    /** Hidden broadcast fired on any stream volume change (intercom volume rocker, AVRCP absolute volume). */
    @Suppress("DEPRECATION")
    private val volumeProbe = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val stream = i?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ?: -1
            val v = i?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1) ?: -1
            val old = i?.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1) ?: -1
            if (v != old && old >= 0) LogStore.add("BTN", "volume changed stream=$stream $old → $v")
        }
    }

    /**
     * Bluetooth intercoms (FreedConn etc.) send their media buttons over AVRCP as ordinary media
     * keys. Hold an active MediaSession so Android routes them here and we can log exactly which
     * key each physical button produces. Consequence: while this probe owns the session, Spotify
     * does not receive the intercom's media buttons (volume still works via the system).
     */
    private fun startKeyProbe() {
        try {
            val s = MediaSession(applicationContext, "KoveTftKeys")
            s.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val ev: KeyEvent? = if (Build.VERSION.SDK_INT >= 33) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    LogStore.add("BTN", "intercom key raw code=${ev?.keyCode} (${keyName(ev?.keyCode)}) action=${ev?.action} repeat=${ev?.repeatCount}")
                    return true
                }
                override fun onPlay() { LogStore.add("BTN", "intercom transport onPlay") }
                override fun onPause() { LogStore.add("BTN", "intercom transport onPause") }
                override fun onStop() { LogStore.add("BTN", "intercom transport onStop") }
                override fun onSkipToNext() { LogStore.add("BTN", "intercom transport onSkipToNext") }
                override fun onSkipToPrevious() { LogStore.add("BTN", "intercom transport onSkipToPrevious") }
                override fun onFastForward() { LogStore.add("BTN", "intercom transport onFastForward") }
                override fun onRewind() { LogStore.add("BTN", "intercom transport onRewind") }
            })
            try {
                @Suppress("DEPRECATION")
                s.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            } catch (_: Exception) { }
            s.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Kove TFT keys")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "probe")
                    .build()
            )
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(keyProbeActions())
                    .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                    .build()
            )
            s.isActive = true
            keyProbe = s
            // Android routes Bluetooth media keys to the session at the top of its priority stack;
            // a session moves up on each playback-state update. Spotify's continuous state updates
            // would otherwise win routing, so keep refreshing ours.
            keyProbeHandler.removeCallbacks(keyProbeBump)
            keyProbeHandler.postDelayed(keyProbeBump, 500L)
            LogStore.add("BTN", "intercom/media key probe ACTIVE — press intercom buttons (Spotify won't see them while probe runs)")
            logBtState()
            try {
                lastMusicVol = Settings.System.getInt(contentResolver, "volume_music", -1)
                contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volObserver)
            } catch (_: Exception) { }
        } catch (e: Exception) {
            LogStore.add("ERR", "key probe failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun e2(e: Exception): String = "${e.javaClass.simpleName}: ${e.message}"

    @Suppress("MissingPermission")
    private fun logBtState() {
        try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
            val a = bm?.adapter
            if (a == null) { LogStore.add("BTN", "BT adapter null"); return }
            val bonded = try { a.bondedDevices?.joinToString(", ") { "${it.name}(${it.address.takeLast(8)})" } ?: "?" } catch (_: Exception) { "?" }
            val a2dp = try { a.getProfileConnectionState(android.bluetooth.BluetoothProfile.A2DP) } catch (_: Exception) { -1 }
            val hfp = try { a.getProfileConnectionState(android.bluetooth.BluetoothProfile.HEADSET) } catch (_: Exception) { -1 }
            LogStore.add("BTN", "BT bonded=[$bonded] A2DP=$a2dp HFP=$hfp (0=disconnected 2=connected)")
        } catch (e: Exception) {
            LogStore.add("BTN", "BT state log failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * Android Auto availability probe (Stage 0): is the Google Android Auto package installed and
     * is its "Start head unit server" listening on 127.0.0.1:5277? Logs only on state change.
     */
    private fun startAaProbe() {
        Thread({
            val pkg = "com.google.android.projection.gearhead"
            var aaErr = ""
            val ver = try {
                val pi = packageManager.getPackageInfo(pkg, 0)
                val en = if (pi.applicationInfo?.enabled == true) "enabled" else "disabled"
                val launch = if (packageManager.getLaunchIntentForPackage(pkg) != null) "has-launcher" else "no-launcher"
                "${pi.versionName} (${pi.versionCode}) $en $launch"
            } catch (e: Exception) {
                aaErr = "${e.javaClass.simpleName}: ${e.message}"
                null
            }
            LogStore.add("AA", if (ver != null) "Android Auto installed: $ver" else "Android Auto NOT visible ($pkg) [$aaErr]")
            var last = false
            var first = true
            var tries = 0
            while (aaProbeRun && tries < 5000) {
                var up = false
                try {
                    java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", 5277), 300); up = true }
                } catch (_: Exception) { up = false }
                if (up != last || first) {
                    LogStore.add("AA", if (up) "head-unit server UP on 127.0.0.1:5277" else "head-unit server down (5277 closed)")
                    last = up
                    first = false
                }
                tries++
                try { Thread.sleep(if (up) 30000L else 8000L) } catch (_: InterruptedException) { break }
            }
        }, "AaProbe").apply { isDaemon = true }.start()
    }

    private fun keyName(code: Int?): String = when (code) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "PLAY_PAUSE"
        KeyEvent.KEYCODE_MEDIA_PLAY -> "PLAY"
        KeyEvent.KEYCODE_MEDIA_PAUSE -> "PAUSE"
        KeyEvent.KEYCODE_MEDIA_STOP -> "STOP"
        KeyEvent.KEYCODE_MEDIA_NEXT -> "NEXT"
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "PREVIOUS"
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "FFWD"
        KeyEvent.KEYCODE_MEDIA_REWIND -> "REWIND"
        KeyEvent.KEYCODE_HEADSETHOOK -> "HEADSETHOOK"
        KeyEvent.KEYCODE_VOICE_ASSIST -> "VOICE_ASSIST"
        KeyEvent.KEYCODE_CALL -> "CALL"
        KeyEvent.KEYCODE_ENDCALL -> "ENDCALL"
        KeyEvent.KEYCODE_VOLUME_UP -> "VOL_UP"
        KeyEvent.KEYCODE_VOLUME_DOWN -> "VOL_DOWN"
        else -> "code$code"
    }

    private fun syncWakeLock() {
        if (KoveMirror.active) {
            val want = if (KoveMirror.navMode) PowerManager.PARTIAL_WAKE_LOCK else PowerManager.SCREEN_BRIGHT_WAKE_LOCK
            if (mirrorWake != null && mirrorWakeMode != want) {
                try { mirrorWake?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
                mirrorWake = null
            }
            if (mirrorWake == null) {
                val pm = getSystemService(PowerManager::class.java)
                @Suppress("DEPRECATION")
                mirrorWake = pm.newWakeLock(want, if (KoveMirror.navMode) "KoveTFT:nav" else "KoveTFT:mirror").apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60 * 1000L)
                }
                mirrorWakeMode = want
            }
        } else {
            try { mirrorWake?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
            mirrorWake = null
            mirrorWakeMode = 0
        }
    }

    private fun releaseWakeLock() {
        try { mirrorWake?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
        mirrorWake = null
    }

    override fun onCreate() {
        super.onCreate()
        KoveBle.init(applicationContext)
        KoveRemote.start(applicationContext)
        KoveCall.start(applicationContext)
        startAaProbe()
        // Intercom/AVRCP media key capture is a probe for now: keeping our MediaSession on top of the
        // media-button stack steals NEXT/PREV/PLAY from Spotify, so it is NOT started by default.
        // The bridge (startKeyProbe/keyProbeBump) stays compiled for the Android Auto input follow-up.
        try { registerReceiver(volumeProbe, IntentFilter("android.media.VOLUME_CHANGED_ACTION")) } catch (_: Exception) { }
        try {
            val f = IntentFilter(Intent.ACTION_MEDIA_BUTTON)
            f.priority = 1000
            registerReceiver(mediaButtonProbe, f)
        } catch (_: Exception) { }
        createChannel()
        KoveBle.onUpdate = { updateNotification() }
        KoveMirror.onUpdate = { updateNotification() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_MIRROR -> {
                startForegroundCompat(buildNotification(), media = true)
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (data == null || code == Activity.RESULT_CANCELED) {
                    LogStore.add("ERR", "Mirror start without valid screen-capture consent")
                    startForegroundCompat(buildNotification(), media = false)
                } else {
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    val mp = try { mpm.getMediaProjection(code, data) } catch (e: Exception) {
                        LogStore.add("ERR", "getMediaProjection failed: ${e.javaClass.simpleName}: ${e.message}")
                        null
                    }
                    if (mp != null) {
                        KoveMirror.start(
                            this, mp,
                            intent.getStringExtra(EXTRA_SSID) ?: "",
                            intent.getStringExtra(EXTRA_PASS) ?: "",
                        )
                    } else {
                        startForegroundCompat(buildNotification(), media = false)
                    }
                }
            }
            ACTION_START_NAV -> {
                startForegroundCompat(buildNotification(), media = false)
                val lat = intent.getDoubleExtra(EXTRA_LAT, 0.0)
                val lon = intent.getDoubleExtra(EXTRA_LON, 0.0)
                if (lat == 0.0 && lon == 0.0) {
                    LogStore.add("ERR", "TFT nav: destination missing")
                } else {
                    KoveMirror.startNav(
                        this,
                        intent.getStringExtra(EXTRA_SSID) ?: "",
                        intent.getStringExtra(EXTRA_PASS) ?: "",
                        lat, lon,
                    )
                }
            }
            ACTION_START_AA -> {
                startForegroundCompat(buildNotification(), media = false)
                KoveMirror.startAa(
                    this,
                    intent.getStringExtra(EXTRA_SSID) ?: "",
                    intent.getStringExtra(EXTRA_PASS) ?: "",
                )
            }
            ACTION_STOP_MIRROR -> {
                KoveMirror.stop()
                startForegroundCompat(buildNotification(), media = false)
            }
            else -> {
                startForegroundCompat(buildNotification(), media = false)
                if (intent == null && !KoveBle.connected && !KoveBle.connecting &&
                    KoveBle.hasScanPermissions(this) && KoveBle.lastDeviceAddress.isNotBlank()) {
                    KoveBle.connectLast()
                }
            }
        }
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(volumeProbe) } catch (_: Exception) { }
        try { unregisterReceiver(mediaButtonProbe) } catch (_: Exception) { }
        try { contentResolver.unregisterContentObserver(volObserver) } catch (_: Exception) { }
        aaProbeRun = false
        keyProbeHandler.removeCallbacks(keyProbeBump)
        try { keyProbe?.isActive = false; keyProbe?.release() } catch (_: Exception) { }
        keyProbe = null
        KoveMirror.stop()
        KoveWifi.release()
        if (KoveBle.onUpdate != null) KoveBle.onUpdate = null
        if (KoveMirror.onUpdate != null) KoveMirror.onUpdate = null
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                val ch = NotificationChannel(CHANNEL, "Kove TFT live link", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Live BLE telemetry, logs and TFT mirroring while using other apps"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title: String
        val text: String
        if (KoveMirror.active) {
            title = if (KoveMirror.navMode) "Kove TFT · NAV" else "Kove TFT · MIRROR"
            val c = if (KoveMirror.controlConnected) "C✓" else "C·"
            val v = if (KoveMirror.videoConnected) "V✓" else "V·"
            val h = if (KoveMirror.heartbeatConnected) "H✓" else "H·"
            val wifi = if (KoveMirror.wifiConnected) "Wi-Fi✓" else "Wi-Fi…"
            text = "$wifi $c $v $h · ${KoveMirror.frames} frames · ${KoveMirror.status}"
        } else {
            title = "Kove TFT"
            text = if (KoveBle.connected) {
                val odo = if (KoveBle.odometerKm > 0) "${KoveBle.odometerKm} km" else "— km"
                val range = if (KoveBle.enduranceKm >= 0) " · range ${KoveBle.enduranceKm} km" else ""
                "${KoveBle.status} · $odo · ${KoveBle.speed} km/h$range"
            } else {
                "${KoveBle.status} · logging continues in background"
            }
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_kove)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text + "\nTap to open live console"))
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    private fun startForegroundCompat(n: Notification, media: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (media) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                ServiceCompat.startForeground(this, NOTIF_ID, n, type)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIF_ID, n) } catch (_: Exception) {
                LogStore.add("ERR", "startForeground failed twice — stopping service")
                stopSelf()
            }
        }
    }

    private fun updateNotification() {
        syncWakeLock()
        val now = System.currentTimeMillis()
        if (now - lastNotifyAt < 400L) return
        lastNotifyAt = now
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) { }
    }

    companion object {
        const val CHANNEL = "kove_tft_live"
        const val NOTIF_ID = 1001
        const val ACTION_START_MIRROR = "com.benzos.kovetft.START_MIRROR"
        const val ACTION_START_NAV = "com.benzos.kovetft.START_NAV"
        const val ACTION_START_AA = "com.benzos.kovetft.START_AA"
        const val ACTION_STOP_MIRROR = "com.benzos.kovetft.STOP_MIRROR"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_SSID = "ssid"
        const val EXTRA_PASS = "pass"
        const val EXTRA_LAT = "dest_lat"
        const val EXTRA_LON = "dest_lon"

        fun start(ctx: Context) {
            val i = Intent(ctx, KoveTftService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, KoveTftService::class.java))
        }

        fun startMirror(ctx: Context, resultCode: Int, data: Intent, ssid: String, password: String) {
            val i = Intent(ctx, KoveTftService::class.java).apply {
                action = ACTION_START_MIRROR
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_SSID, ssid)
                putExtra(EXTRA_PASS, password)
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun startNav(ctx: Context, lat: Double, lon: Double, ssid: String, password: String) {
            val i = Intent(ctx, KoveTftService::class.java).apply {
                action = ACTION_START_NAV
                putExtra(EXTRA_LAT, lat)
                putExtra(EXTRA_LON, lon)
                putExtra(EXTRA_SSID, ssid)
                putExtra(EXTRA_PASS, password)
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun startAa(ctx: Context, ssid: String, password: String) {
            val i = Intent(ctx, KoveTftService::class.java).apply {
                action = ACTION_START_AA
                putExtra(EXTRA_SSID, ssid)
                putExtra(EXTRA_PASS, password)
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stopMirror(ctx: Context) {
            val i = Intent(ctx, KoveTftService::class.java).apply { action = ACTION_STOP_MIRROR }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
