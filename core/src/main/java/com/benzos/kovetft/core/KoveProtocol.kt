package com.benzos.kovetft.core

import org.json.JSONObject

data class KoveMessage(
    val msgId: Int,
    val item: Int = -1,
    val msgType: Int = -1,
    val funcName: String = "",
    val act: String = "",
    val current: Int? = null,
    val max: Int? = null,
    val average: Int? = null,
    val totalRaw: Int? = null,
    val subtotalRaw: Int? = null,
    val tirePressure: Double? = null,
    val remainingOil: Int? = null,
    val endurance: Int? = null,
    val version: String? = null,
    val sysVersion: String? = null,
    val mcuVersion: String? = null,
    val btVersion: String? = null,
    val tuc: String? = null,
    val tucs: Int? = null,
    val result: Int? = null,
    val tag: Int? = null,
    val lockStatus: Int? = null,
    val needActive: Int? = null,
    val bid: String? = null,
    val altitude: Int? = null,
    val raw: String = "",
)

/** Pure Kove / ThinkerRide BLE JSON parsing — unit-testable without Android. */
object KoveProtocol {

    /** Accumulates fragmented BLE notifications and yields complete flat JSON objects. */
    fun framesFrom(buffer: StringBuilder, chunk: String): List<String> {
        buffer.append(chunk)
        val out = ArrayList<String>()
        while (true) {
            val end = buffer.indexOf("}")
            if (end < 0) {
                if (buffer.length > 32768) buffer.setLength(0)
                break
            }
            val start = buffer.lastIndexOf("{", end)
            if (start < 0) {
                buffer.delete(0, end + 1)
                continue
            }
            val piece = buffer.substring(start, end + 1)
            buffer.delete(0, end + 1)
            if (piece.isNotBlank()) out.add(piece)
        }
        return out
    }

    private fun JSONObject.intOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) try { optInt(key) } catch (_: Exception) { null } else null

    private fun JSONObject.doubleOrNull(key: String): Double? =
        if (has(key) && !isNull(key)) try { optDouble(key) } catch (_: Exception) { null } else null

    private fun JSONObject.strOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

    fun parse(text: String): KoveMessage? {
        return try {
            val o = JSONObject(text)
            val msgId = o.optInt("msg_id", -1)
            if (msgId < 0) return null
            val m = KoveMessage(
                msgId = msgId,
                item = o.optInt("item", -1),
                msgType = o.optInt("msg_type", -1),
                funcName = o.optString("func", ""),
                act = o.optString("act", ""),
                current = o.intOrNull("current"),
                max = o.intOrNull("max"),
                average = o.intOrNull("average"),
                totalRaw = o.intOrNull("total"),
                subtotalRaw = o.intOrNull("subtotal"),
                tirePressure = o.doubleOrNull("tire_pressure"),
                remainingOil = o.intOrNull("remaining_oil"),
                endurance = o.intOrNull("endurance"),
                version = o.strOrNull("version"),
                sysVersion = o.strOrNull("sysversion"),
                mcuVersion = o.strOrNull("mcuversion"),
                btVersion = o.strOrNull("btversion"),
                tuc = o.strOrNull("tuc"),
                tucs = o.intOrNull("tucs"),
                result = o.intOrNull("result"),
                tag = o.intOrNull("tag"),
                lockStatus = o.intOrNull("lock_status"),
                needActive = o.intOrNull("need_active"),
                bid = o.strOrNull("bid"),
                altitude = o.intOrNull("altitude"),
                raw = text,
            )
            // some firmware puts version string in a single "version" combined payload
            m
        } catch (_: Exception) {
            null
        }
    }

    fun odometerKm(totalRaw: Int): Int = (totalRaw + 5) / 10
    fun tripKm(subtotalRaw: Int): Double = subtotalRaw / 10.0

    fun describe(m: KoveMessage): String? {
        return when {
            m.msgId == 10 && m.item == 1 -> {
                val parts = mutableListOf<String>()
                m.current?.let { parts.add("speed=$it km/h") }
                m.max?.let { parts.add("max=$it") }
                m.average?.let { parts.add("avg=$it") }
                "DATA " + parts.joinToString(" ")
            }
            m.msgId == 10 && m.item == 2 -> {
                val total = m.totalRaw ?: -1
                val sub = m.subtotalRaw ?: -1
                if (total >= 0) "DATA odometer raw=$total (0.1 km) → ${odometerKm(total)} km, trip=${tripKm(sub)} km" else null
            }
            m.msgId == 10 && m.item == 3 ->
                "DATA tyres=${m.tirePressure} fuel=${m.remainingOil} endurance=${m.endurance} km"
            m.msgId == 10 && m.item == 4 ->
                "DATA time-sync request tag=${m.tag}"
            m.msgId == 10 && m.item == 6 ->
                "DATA firmware version=${m.version} sys=${m.sysVersion} mcu=${m.mcuVersion} bt=${m.btVersion}"
            m.msgId == 10 && m.item == 53 ->
                "DATA lock=${m.lockStatus} need_active=${m.needActive} bid=${m.bid}"
            m.msgId == 27 && m.funcName == "PAIR" ->
                "DATA PAIR act=${m.act} result=${m.result}"
            m.msgId == 27 && m.funcName == "TUC" ->
                "DATA TUC act=${m.act} tuc=${m.tuc} tucs=${m.tucs}"
            m.msgId == 25 && m.msgType == 17 ->
                "DATA altitude=${m.altitude} m"
            else -> null
        }
    }
}
