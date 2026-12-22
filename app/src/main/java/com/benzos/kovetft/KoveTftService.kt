package com.benzos.kovetft

import com.benzos.kovetft.core.*

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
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

    private fun syncWakeLock() {
        if (KoveMirror.active) {
            if (mirrorWake == null) {
                val pm = getSystemService(PowerManager::class.java)
                @Suppress("DEPRECATION")
                mirrorWake = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "KoveTFT:mirror").apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60 * 1000L)
                }
            }
        } else {
            try { mirrorWake?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
            mirrorWake = null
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
            ACTION_STOP_MIRROR -> {
                KoveMirror.stop()
                startForegroundCompat(buildNotification(), media = false)
            }
            else -> startForegroundCompat(buildNotification(), media = false)
        }
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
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
            title = "Kove TFT · MIRROR"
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
            try { startForeground(NOTIF_ID, n) } catch (_: Exception) { }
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
        const val ACTION_STOP_MIRROR = "com.benzos.kovetft.STOP_MIRROR"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_SSID = "ssid"
        const val EXTRA_PASS = "pass"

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

        fun stopMirror(ctx: Context) {
            val i = Intent(ctx, KoveTftService::class.java).apply { action = ACTION_STOP_MIRROR }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
