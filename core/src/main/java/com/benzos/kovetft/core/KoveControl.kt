package com.benzos.kovetft.core

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

data class CtrlFrame(val type: Int, val sub: Int, val payload: ByteArray)

/**
 * 17818 control wire formats from the ThinkerRide/OEM trace:
 *  - Format A: type(1) sub(1) length(u32 BE) payload
 *  - Format B: EE FD length(u32 BE) UTF-8 JSON FF
 */
class ControlFrameReader {
    private val buf = ByteArrayOutputStream()

    fun reset() = buf.reset()

    fun feed(bytes: ByteArray): List<CtrlFrame> {
        if (bytes.isNotEmpty()) buf.write(bytes)
        val out = ArrayList<CtrlFrame>()
        while (true) {
            val b = buf.toByteArray()
            if (b.size < 1) break
            if ((b[0].toInt() and 0xFF) == '{'.code) {
                var depth = 0
                var end = -1
                for (i in b.indices) {
                    val c = b[i].toInt() and 0xFF
                    if (c == '{'.code) depth++
                    else if (c == '}'.code) { depth--; if (depth == 0) { end = i; break } }
                }
                if (end < 0) break
                out.add(CtrlFrame(0xEE, 0xFD, b.copyOfRange(0, end + 1)))
                consume(end + 1)
                continue
            }
            if (b.size < 2) break
            if ((b[0].toInt() and 0xFF) == 0xEE && (b[1].toInt() and 0xFF) == 0xFD) {
                if (b.size < 6) break
                val len = be32(b, 2)
                if (len < 0 || len > MAX_LEN) { consume(1); continue }
                val total = 6 + len + 1
                if (b.size < total) break
                out.add(CtrlFrame(0xEE, 0xFD, b.copyOfRange(6, 6 + len)))
                consume(total)
                continue
            }
            if (b.size < 6) break
            val len = be32(b, 2)
            if (len < 0 || len > MAX_LEN) { consume(1); continue }
            val total = 6 + len
            if (b.size < total) break
            out.add(CtrlFrame(b[0].toInt() and 0xFF, b[1].toInt() and 0xFF, b.copyOfRange(6, total)))
            consume(total)
        }
        return out
    }

    private fun consume(n: Int) {
        val b = buf.toByteArray()
        buf.reset()
        if (b.size > n) buf.write(b, n, b.size - n)
    }

    private fun be32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    companion object { private const val MAX_LEN = 131072 }
}

object KoveControl {
    const val HEARTBEAT_TYPE = 2
    const val HEARTBEAT_SUB = 1

    fun binary(type: Int, sub: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val n = payload.size
        val out = ByteArray(6 + n)
        out[0] = (type and 0xFF).toByte()
        out[1] = (sub and 0xFF).toByte()
        out[2] = ((n ushr 24) and 0xFF).toByte()
        out[3] = ((n ushr 16) and 0xFF).toByte()
        out[4] = ((n ushr 8) and 0xFF).toByte()
        out[5] = (n and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 6, n)
        return out
    }

    fun jsonEnvelope(json: String): ByteArray {
        val p = json.toByteArray(StandardCharsets.UTF_8)
        val n = p.size
        val out = ByteArray(6 + n + 1)
        out[0] = 0xEE.toByte(); out[1] = 0xFD.toByte()
        out[2] = ((n ushr 24) and 0xFF).toByte()
        out[3] = ((n ushr 16) and 0xFF).toByte()
        out[4] = ((n ushr 8) and 0xFF).toByte()
        out[5] = (n and 0xFF).toByte()
        System.arraycopy(p, 0, out, 6, n)
        out[6 + n] = 0xFF.toByte()
        return out
    }

    fun heartbeat(): ByteArray = byteArrayOf(0x02, 0x01, 0x00, 0x00, 0x00, 0x00)

    fun linkInfo(name: String): ByteArray {
        val payload = ByteArray(256)
        val nb = name.toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(nb, 0, payload, 0, minOf(nb.size, 256))
        return binary(0x01, 0x0C, payload)
    }

    /** Opening query sent immediately when the dash connects to 17818. */
    fun openingQuery(): ByteArray = jsonEnvelope("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}")

    /**
     * Reference ThinkerRide control handshake (MOTO-HUB / KoveMirror capture): sent ~100 ms
     * after the dash's first control packet. Byte-for-byte layout:
     * 01 01 (fw) + 01 17 deviceType=2 + 01 12 identity(256B) + 01 0E (product) + 01 11 (mac),
     * followed by the two INSIDENAVI queries.
     */
    fun bootstrapInitial(name: String = "rider@kovetft.app"): List<ByteArray> {
        val identity = name.toByteArray(StandardCharsets.UTF_8).copyOf(256)
        return listOf(
            binary(0x01, 0x01),
            binary(0x01, 0x17, byteArrayOf(0x00, 0x00, 0x00, 0x02)),
            binary(0x01, 0x12, identity),
            binary(0x01, 0x0E),
            binary(0x01, 0x11),
            jsonEnvelope("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":2}"),
            jsonEnvelope("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":1}"),
        )
    }

    /** Sent after firmware version reply (or fallback): product type, MAC, nav status queries. */
    fun afterFirmware(): List<ByteArray> = listOf(
        binary(0x01, 0x0E),                 // requestProductType
        binary(0x01, 0x11),                 // requestMac
        jsonEnvelope("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":2}"),
        jsonEnvelope("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":1}"),
    )

    fun firmwareText(payload: ByteArray): String =
        String(payload, StandardCharsets.US_ASCII).trim { it <= ' ' || it == '\u0000' }

    /** Extract TUC from version string markers like ..._TUC=<value>_... */
    fun tucFromVersion(version: String): String? {
        val i = version.indexOf("_TUC=")
        if (i < 0) return null
        val rest = version.substring(i + 5)
        val end = rest.indexOf('_')
        val v = if (end >= 0) rest.substring(0, end) else rest
        return v.trim().takeIf { it.isNotEmpty() && it.uppercase() != "F" }
    }

    fun intFromPayload(payload: ByteArray): Int? {
        if (payload.size < 4) return null
        return ((payload[0].toInt() and 0xFF) shl 24) or ((payload[1].toInt() and 0xFF) shl 16) or
            ((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)
    }
}
