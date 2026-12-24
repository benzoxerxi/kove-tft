package com.benzos.kovetft.core

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Kove 525X handlebar media buttons arrive on the 17818 control channel as
 * {"func":"MUSIC","act":"control","status":N}.
 * 0 = stop/pause, 1 = play, 2 = previous, 3 = next (captured from a Kove rider's dash).
 * Other button statuses are logged so the 525X mapping can be extended from field logs.
 */
object KoveMedia {
    private val funcMusic = Regex("\"func\"\\s*:\\s*\"MUSIC\"")
    private val actControl = Regex("\"act\"\\s*:\\s*\"control\"")
    private val statusRe = Regex("\"status\"\\s*:\\s*(-?\\d+)")
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    fun parseMusicControlStatus(json: String): Int? {
        if (!funcMusic.containsMatchIn(json) || !actControl.containsMatchIn(json)) return null
        return statusRe.find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun keyCodeFor(status: Int): Int? = when (status) {
        0, 1 -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        2 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        3 -> KeyEvent.KEYCODE_MEDIA_NEXT
        else -> null
    }

    fun handle(ctx: Context?, json: String, log: (String) -> Unit) {
        val status = parseMusicControlStatus(json) ?: return
        val c = ctx?.applicationContext
        if (c == null) {
            log("MUSIC control status=$status but app context missing")
            return
        }
        // Callbacks arrive on the TCP reader / BLE handler thread: /media keys and TelecomManager belong on main.
        handler.post {
            if (KoveCall.consumeButton(c, status)) return@post
            val code = keyCodeFor(status)
            if (code == null) {
                log("MUSIC control unknown status=$status")
                return@post
            }
            log("MUSIC control status=$status → media key $code")
            try {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val musicActive = am.isMusicActive
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                log("BTN sent media key $code (musicActive=$musicActive)")
            } catch (e: Exception) {
                log("BTN media key failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }
}
