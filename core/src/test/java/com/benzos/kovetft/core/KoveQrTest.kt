package com.benzos.kovetft.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KoveQrTest {
    @Test fun kovePositionalQr() {
        val p = KoveQr.parse("http://g.thinkerride.com?CQKY_5e1c6cb10&81316044&ap=1")
        assertEquals("CQKY_5e1c6cb10", p!!.first)
        assertEquals("81316044", p.second)
    }

    @Test fun positionalWithoutPassword() {
        val p = KoveQr.parse("http://g.thinkerride.com?CQKY_5e1c6cb10&ap=1")
        assertEquals("CQKY_5e1c6cb10", p!!.first)
        assertEquals("", p.second)
    }

    @Test fun keyValueQr() {
        val p = KoveQr.parse("wifi:ssid=CQKY_e964ad955&pwd=12345678")
        assertEquals("CQKY_e964ad955", p!!.first)
        assertEquals("12345678", p.second)
    }

    @Test fun unrelatedQrRejected() {
        assertNull(KoveQr.parse("https://play.google.com/store/apps/details?id=example"))
        assertNull(KoveQr.parse("hello world"))
    }
}
