package com.benzos.kovetft.core

/** Parses the Kove / ThinkerRide dashboard SoftAP QR. */
object KoveQr {
    private val passRe = Regex("^[A-Za-z0-9]{8,63}$")

    fun parse(text: String): Pair<String, String>? {
        val t = text.trim()
        val q = if (t.contains("?")) t.substringAfterLast("?") else t
        if (q.isBlank()) return null
        val parts = q.split('&').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        // Kove positional format: http://g.thinkerride.com?CQKY_5e1c6cb10&81316044&ap=1
        if (parts[0].startsWith("CQKY_", ignoreCase = true) || parts[0].startsWith("CQKY", ignoreCase = true)) {
            val ssid = parts[0]
            val second = parts.getOrNull(1) ?: ""
            val pwd = if (second.isNotBlank() && !second.contains("=") && passRe.matches(second)) second else ""
            return ssid to pwd
        }

        // generic key=value QR (allow prefixes like wifi:ssid=...)
        val map = HashMap<String, String>()
        for (p in parts) {
            val i = p.indexOf('=')
            if (i > 0) {
                val k = p.substring(0, i).lowercase().substringAfterLast(':')
                map[k] = p.substring(i + 1)
            }
        }
        val ssid = map["ssid"] ?: map["wifi"] ?: map["ssidname"]
            ?: Regex("(?:^|[?&:])ssid=([^&]+)").find(t)?.groupValues?.getOrNull(1)
            ?: return null
        if (!ssid.startsWith("CQKY", ignoreCase = true)) return null
        val pwd = map["pwd"] ?: map["password"] ?: map["pass"]
            ?: Regex("(?:^|[?&:])(?:pwd|password|pass)=([^&]+)").find(t)?.groupValues?.getOrNull(1)
            ?: ""
        return ssid to pwd
    }
}
