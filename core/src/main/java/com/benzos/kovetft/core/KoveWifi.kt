package com.benzos.kovetft.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.net.Inet4Address

/**
 * Local-only Wi-Fi link to the Kove TFT access point.
 * Uses WifiNetworkSpecifier (requestNetwork) so the bike AP never becomes the phone's
 * default internet route; only sockets bound to this Network / its local IP use it.
 */
object KoveWifi {
    private val main = Handler(Looper.getMainLooper())
    private var cm: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    var status by mutableStateOf("idle")
    var connected by mutableStateOf(false)
    var ssid by mutableStateOf("")
    var ip by mutableStateOf("")
    var lastError by mutableStateOf("")
    var usingSystemWifi by mutableStateOf(false)
    private var network: Network? = null
    private var onLostCb: (() -> Unit)? = null
    private var onErrorCb: ((String) -> Unit)? = null
    private var requestGen = 0

    fun hasPermissions(ctx: Context): Boolean {
        val nearby = if (Build.VERSION.SDK_INT >= 33) {
            granted(ctx, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else true
        val loc = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        return nearby && loc
    }

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun currentNetwork(): Network? = network

    private fun setState(st: String) {
        status = st
        LogStore.add("WIFI", st)
    }

    @SuppressLint("MissingPermission")
    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    fun connectLocal(
        ctx: Context,
        rawSsid: String,
        password: String,
        onReady: (Network, String) -> Unit,
        onLost: () -> Unit,
        onError: (String) -> Unit = {},
    ) {
        val app = ctx.applicationContext
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        this.cm = cm
        release(keepLog = true)
        onLostCb = onLost
        onErrorCb = onError
        val targetSsid = rawSsid.trim()
        ssid = targetSsid
        lastError = ""
        usingSystemWifi = false
        if (targetSsid.isBlank()) {
            fail("Wi-Fi SSID is empty")
            return
        }
        if (!hasPermissions(app)) {
            fail("Wi-Fi permission required (NEARBY_WIFI_DEVICES / location)")
            return
        }
        setState("requesting local-only Wi-Fi '$targetSsid' (no internet route change)")

        if (Build.VERSION.SDK_INT < 29) {
            setState("Android 10+ required for local-only Wi-Fi; trying current system Wi-Fi if already connected")
            if (!useActiveWifi(app, cm, targetSsid, onReady)) {
                fail("Local-only Wi-Fi needs Android 10+; connect manually or update Android")
            }
            return
        }

        val builder = WifiNetworkSpecifier.Builder().setSsid(targetSsid)
        if (password.isNotBlank()) {
            if (password.length !in 8..63) {
                fail("Wi-Fi password must be 8–63 chars (leave empty if the bike AP is open)")
                return
            }
            builder.setWpa2Passphrase(password)
        }
        val specifier = try { builder.build() } catch (e: Exception) {
            fail("Wi-Fi specifier error: ${e.message}")
            return
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .setNetworkSpecifier(specifier)
            .build()

        val gen = ++requestGen
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                val ipv4 = ipv4Of(cm.getLinkProperties(n))
                main.post {
                    if (gen != requestGen) return@post
                    network = n
                    connected = true
                    ip = ipv4
                    usingSystemWifi = false
                    setState("local Wi-Fi READY · $targetSsid · $ip (cellular default kept)")
                    if (ipv4.isBlank()) {
                        fail("Wi-Fi connected but no IPv4 address")
                    } else {
                        onReady(n, ipv4)
                    }
                }
            }

            override fun onUnavailable() {
                main.post {
                    if (gen != requestGen) return@post
                    log("local-only Wi-Fi request unavailable (dashboard did not accept in time)")
                    if (useActiveWifi(app, cm, targetSsid, onReady)) return@post
                    fail("Wi-Fi connection failed — check SSID/password (or bike Wi-Fi).")
                }
            }

            override fun onLost(n: Network) {
                main.post {
                    if (gen != requestGen) return@post
                    if (network == n || network == null) {
                        network = null
                        connected = false
                        ip = ""
                        setState("local Wi-Fi lost")
                        onLostCb?.invoke()
                    }
                }
            }
        }
        callback = cb
        try {
            cm.requestNetwork(request, cb)
        } catch (e: Exception) {
            fail("requestNetwork failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Fallback for tests where the rider already joined the bike Wi-Fi in system settings. */
    @SuppressLint("MissingPermission")
    private fun useActiveWifi(
        ctx: Context,
        cm: ConnectivityManager,
        targetSsid: String,
        onReady: (Network, String) -> Unit,
    ): Boolean {
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val current = try {
            wm?.connectionInfo?.ssid?.trim('"')
        } catch (_: Exception) { null }
        if (!current.isNullOrBlank() && current != targetSsid && !current.contains("unknown", true)) {
            log("active Wi-Fi is '$current', not '$targetSsid' — not using it")
            return false
        }
        val ipv4 = ipv4Of(cm.getLinkProperties(active))
        if (ipv4.isBlank()) return false
        network = active
        connected = true
        ip = ipv4
        usingSystemWifi = true
        setState("USING SYSTEM WI-FI '$current' · $ip — internet may pause while joined; prefer local-only")
        onReady(active, ipv4)
        return true
    }

    private fun ipv4Of(lp: LinkProperties?): String {
        val v4 = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
        return v4 ?: ""
    }

    private fun fail(msg: String) {
        lastError = msg
        status = "error: $msg"
        LogStore.add("ERR", "Wi-Fi: $msg")
        onErrorCb?.invoke(msg)
    }

    private fun log(msg: String) = LogStore.add("WIFI", msg)

    fun release(keepLog: Boolean = false) {
        requestGen++
        val cb = callback
        callback = null
        if (cb != null) {
            try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) { }
        }
        network = null
        val wasConnected = connected
        connected = false
        ip = ""
        usingSystemWifi = false
        if (!keepLog) {
            status = "idle"
            if (wasConnected) LogStore.add("WIFI", "released")
            onErrorCb = null
            onLostCb = null
        }
    }
}
