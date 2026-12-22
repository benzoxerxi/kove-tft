package com.benzos.kovetft.core
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Optional HTTP telemetry/log sink for remote diagnostics.
 *
 * Disabled by default. Call [configure] with an endpoint that accepts `POST` JSON and
 * expects the key in the `X-Kove-Key` header. Uploads use the phone's default network,
 * so they keep working while the local-only TFT Wi-Fi link is active.
 */
object KoveRemote {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private var endpoint = ""
    private var apiKey = ""
    private var appVersion = "dev"

    val configured: Boolean get() = endpoint.isNotBlank() && apiKey.isNotBlank()

    /** Must be called before [start]. */
    fun configure(url: String, key: String, version: String) {
        endpoint = url.trim()
        apiKey = key.trim()
        appVersion = version.trim().ifBlank { "dev" }
    }

    private var started = false
    private var sending = false
    private var lastLogTs = 0L
    private var lastErrLogAt = 0L
    var deviceId: String = ""
        private set

    var lastOkAt by mutableStateOf(0L)
    var lastError by mutableStateOf("")
    var lastHttpCode by mutableStateOf(0)
    var sentLogs by mutableStateOf(0)

    private val ticker = object : Runnable {
        override fun run() {
            if (!started) return
            tick()
            main.postDelayed(this, 1500L)
        }
    }

    fun start(ctx: Context) {
        if (started || !configured) return
        started = true
        val prefs = ctx.applicationContext.getSharedPreferences("kove_tft", Context.MODE_PRIVATE)
        var id = prefs.getString("device_id", null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().replace("-", "").take(16)
            prefs.edit().putString("device_id", id).apply()
        }
        deviceId = id
        lastError = ""
        main.postDelayed(ticker, 900L)
    }

    private fun tick() {
        if (sending) return
        val logs = LogStore.entries.filter { it.ts > lastLogTs }.take(140)
        val advanceTo = logs.lastOrNull()?.ts ?: lastLogTs
        val payload = buildPayload(logs)
        sending = true
        io.execute {
            val result = post(payload.toString())
            main.post {
                sending = false
                if (result.first) {
                    lastOkAt = System.currentTimeMillis()
                    lastHttpCode = result.second
                    lastError = ""
                    sentLogs += logs.size
                    if (advanceTo > lastLogTs) lastLogTs = advanceTo
                } else {
                    lastHttpCode = result.second
                    lastError = result.third
                    val now = System.currentTimeMillis()
                    if (now - lastErrLogAt > 30000L) {
                        lastErrLogAt = now
                        LogStore.add("NET", "cloud live upload failed: ${result.third}")
                    }
                }
            }
        }
    }

    private fun buildPayload(logs: List<LogEntry>): JSONObject {
        val o = JSONObject()
        o.put("deviceId", deviceId)
        o.put("appVersion", appVersion)
        o.put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
        o.put("android", Build.VERSION.RELEASE)
        o.put("sentAt", System.currentTimeMillis())
        o.put("logsTotal", sentLogs + logs.size)

        val t = JSONObject()
        t.put("connected", KoveBle.connected)
        t.put("connecting", KoveBle.connecting)
        t.put("status", KoveBle.status)
        t.put("deviceName", KoveBle.deviceName)
        t.put("deviceAddress", KoveBle.deviceAddress)
        t.put("speed", KoveBle.speed)
        t.put("maxSpeed", KoveBle.maxSpeed)
        t.put("avgSpeed", KoveBle.averageSpeed)
        t.put("odometerKm", KoveBle.odometerKm)
        t.put("tripKm", KoveBle.tripKm)
        t.put("tirePressure", KoveBle.tirePressure)
        t.put("remainingOil", KoveBle.remainingOil)
        t.put("enduranceKm", KoveBle.enduranceKm)
        t.put("altitude", KoveBle.altitude ?: JSONObject.NULL)
        t.put("firmwareVersion", KoveBle.firmwareVersion)
        t.put("sysVersion", KoveBle.sysVersion)
        t.put("mcuVersion", KoveBle.mcuVersion)
        t.put("btVersion", KoveBle.btVersion)
        t.put("tuc", KoveBle.tuc)
        t.put("tucs", KoveBle.tucs ?: JSONObject.NULL)
        t.put("lockStatus", KoveBle.lockStatus ?: JSONObject.NULL)
        t.put("needActive", KoveBle.needActive ?: JSONObject.NULL)
        t.put("bid", KoveBle.bid)
        t.put("mtu", KoveBle.mtu)
        t.put("rxCount", KoveBle.rxCount)
        t.put("lastRxAt", KoveBle.lastRxAt)
        t.put("autoPoll", KoveBle.autoPoll)
        t.put("pollMs", KoveBle.pollMs)
        t.put("lastError", KoveBle.lastError)
        o.put("telemetry", t)

        val w = JSONObject()
        w.put("status", KoveWifi.status)
        w.put("connected", KoveWifi.connected)
        w.put("ssid", KoveWifi.ssid)
        w.put("ip", KoveWifi.ip)
        w.put("usingSystemWifi", KoveWifi.usingSystemWifi)
        w.put("lastError", KoveWifi.lastError)
        o.put("wifi", w)

        val m = JSONObject()
        m.put("active", KoveMirror.active)
        m.put("status", KoveMirror.status)
        m.put("wifiConnected", KoveMirror.wifiConnected)
        m.put("controlConnected", KoveMirror.controlConnected)
        m.put("videoConnected", KoveMirror.videoConnected)
        m.put("heartbeatConnected", KoveMirror.heartbeatConnected)
        m.put("frames", KoveMirror.frames)
        m.put("lastError", KoveMirror.lastError)
        m.put("firmwareVersion", KoveMirror.firmwareVersion)
        m.put("tuc", KoveMirror.tucValue)
        m.put("tucs", KoveMirror.tucsValue ?: JSONObject.NULL)
        m.put("productForm", KoveMirror.productForm ?: JSONObject.NULL)
        m.put("dashMac", KoveMirror.dashMac)
        m.put("fillScreen", KoveMirror.fillScreen)
        m.put("fillActive", KoveMirror.fillActive)
        o.put("mirror", m)

        val arr = JSONArray()
        for (e in logs) {
            arr.put(JSONObject().put("ts", e.ts).put("dir", e.dir).put("text", e.text))
        }
        o.put("logs", arr)
        return o
    }

    /** returns Triple(ok, httpCode, errorText) */
    private fun post(body: String): Triple<Boolean, Int, String> {
        val key = apiKey
        if (!configured) return Triple(false, 0, "remote sink not configured")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 7000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Kove-Key", key)
                setRequestProperty("User-Agent", "KoveTFT/$appVersion")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
                Triple(true, code, "")
            } else {
                val err = try {
                    conn.errorStream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                } catch (_: Exception) { "" }
                Triple(false, code, "HTTP $code ${err.take(160)}")
            }
        } catch (e: Exception) {
            Triple(false, 0, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) { }
        }
    }
}
