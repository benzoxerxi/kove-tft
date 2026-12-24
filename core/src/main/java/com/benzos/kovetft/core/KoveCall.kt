package com.benzos.kovetft.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * Incoming/active phone call state for the Kove TFT call overlay.
 * The phone stays locked; answer/decline are driven by the cluster buttons (mapping unverified).
 */
object KoveCall {
    var state by mutableStateOf("idle")       // idle | ringing | active
        private set
    var number by mutableStateOf("")
        private set
    var name by mutableStateOf("")
        private set

    private var listener: PhoneStateListener? = null
    private var tm: TelephonyManager? = null
    private val main = Handler(Looper.getMainLooper())

    fun hasBasePermissions(ctx: Context): Boolean =
        granted(ctx, Manifest.permission.READ_PHONE_STATE) &&
            granted(ctx, Manifest.permission.ANSWER_PHONE_CALLS)

    fun hasFullPermissions(ctx: Context): Boolean =
        hasBasePermissions(ctx) &&
            granted(ctx, Manifest.permission.READ_CALL_LOG) &&
            granted(ctx, Manifest.permission.READ_CONTACTS)

    fun permissionSummary(ctx: Context): String {
        val p = listOf(
            "PHONE_STATE" to Manifest.permission.READ_PHONE_STATE,
            "ANSWER_CALLS" to Manifest.permission.ANSWER_PHONE_CALLS,
            "CALL_LOG" to Manifest.permission.READ_CALL_LOG,
            "CONTACTS" to Manifest.permission.READ_CONTACTS,
        )
        return p.joinToString(", ") { (n, perm) -> "$n=${if (granted(ctx, perm)) "ok" else "no"}" }
    }

    private fun granted(ctx: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun start(ctx: Context) {
        if (listener != null) return
        if (!hasBasePermissions(ctx)) {
            LogStore.add("CALL", "listener not started: ${permissionSummary(ctx)}")
            return
        }
        try {
            val app = ctx.applicationContext
            val telephony = app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            tm = telephony
            val l = object : PhoneStateListener() {
                override fun onCallStateChanged(s: Int, phoneNumber: String?) {
                    handleState(app, s, phoneNumber ?: "")
                }
            }
            telephony.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            listener = l
            LogStore.add("CALL", "call listener started (${permissionSummary(ctx)})")
            // pick up a call that was already ringing when the service started
            handleState(app, telephony.callState, "")
        } catch (e: Exception) {
            LogStore.add("ERR", "CALL listener failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun stop() {
        try { tm?.listen(listener, PhoneStateListener.LISTEN_NONE) } catch (_: Exception) { }
        listener = null
        tm = null
    }

    private fun handleState(ctx: Context, s: Int, phone: String) {
        when (s) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (state != "ringing") {
                    number = phone.trim()
                    name = ""
                    LogStore.add("CALL", "RINGING number='${maskedNumber(number)}'")
                    if (number.isNotBlank()) lookupContact(ctx, number)
                }
                state = "ringing"
                KoveMirror.refreshCallOverlay()
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                if (state != "active") {
                    if (state == "ringing" || state == "active") LogStore.add("CALL", "OFFHOOK (answered)")
                    else LogStore.add("CALL", "OFFHOOK (outgoing/answered)")
                    state = "active"
                    KoveMirror.refreshCallOverlay()
                }
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                if (state != "idle") {
                    LogStore.add("CALL", "IDLE (call ended)")
                    state = "idle"
                    number = ""
                    name = ""
                    KoveMirror.refreshCallOverlay()
                }
            }
        }
    }

    fun answer(ctx: Context): Boolean {
        if (!granted(ctx, Manifest.permission.ANSWER_PHONE_CALLS)) {
            LogStore.add("ERR", "CALL answer denied: ANSWER_PHONE_CALLS missing")
            return false
        }
        return try {
            val telecom = ctx.applicationContext.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            telecom.acceptRingingCall()
            LogStore.add("CALL", "ANSWER via TelecomManager")
            true
        } catch (e: Exception) {
            LogStore.add("ERR", "CALL answer failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    fun end(ctx: Context): Boolean {
        if (!granted(ctx, Manifest.permission.ANSWER_PHONE_CALLS)) {
            LogStore.add("ERR", "CALL end denied: ANSWER_PHONE_CALLS missing")
            return false
        }
        if (Build.VERSION.SDK_INT < 28) {
            LogStore.add("ERR", "CALL end needs Android 9+")
            return false
        }
        return try {
            val telecom = ctx.applicationContext.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            val ok = telecom.endCall()
            LogStore.add("CALL", "END via TelecomManager ok=$ok")
            ok
        } catch (e: Exception) {
            LogStore.add("ERR", "CALL end failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    /**
     * Kove handlebar media-button statuses while a call is on the screen:
     * 0/1 = answer ringing or end active; 2/3 = decline ringing. The physical cluster is ESC/ENT/UP/DOWN; mapping unverified.
     */
    fun consumeButton(ctx: Context, status: Int): Boolean {
        if (state == "idle") return false
        if (state == "ringing") {
            if (status == 0 || status == 1) {
                LogStore.add("CALL", "handlebar status=$status → ANSWER")
                answer(ctx)
                return true
            }
            if (status == 2 || status == 3) {
                LogStore.add("CALL", "handlebar status=$status → DECLINE")
                end(ctx)
                return true
            }
        } else if (state == "active") {
            if (status in 0..3) {
                LogStore.add("CALL", "handlebar status=$status → END CALL")
                end(ctx)
                return true
            }
        }
        LogStore.add("CALL", "handlebar status=$status ignored in call state=$state")
        return false
    }

    /** Never write a full caller number to the uploaded log. */
    private fun maskedNumber(n: String): String {
        val digits = n.filter { it.isDigit() }
        return if (digits.length < 4) "?" else "***" + digits.takeLast(4)
    }

    private fun lookupContact(ctx: Context, phone: String) {
        if (!granted(ctx, Manifest.permission.READ_CONTACTS)) return
        Thread {
            var found = ""
            try {
                val uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(phone),
                )
                ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) found = c.getString(0) ?: "" }
            } catch (_: Exception) { }
            if (found.isNotBlank()) {
                main.post {
                    if (state == "ringing" && number == phone) {
                        name = found
                        LogStore.add("CALL", "caller contact matched (${found.length} chars)")
                        KoveMirror.refreshCallOverlay()
                    }
                }
            }
        }.start()
    }
}
