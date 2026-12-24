package com.benzos.kovetft.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class KoveProtocolTest {

    @Test fun odometerAndTripUseDecikm() {
        val m = KoveProtocol.parse("{\"msg_id\":10,\"item\":2,\"total\":97120,\"subtotal\":2165}")
        assertNotNull(m)
        assertEquals(10, m!!.msgId)
        assertEquals(2, m.item)
        assertEquals(97120, m.totalRaw)
        assertEquals(9712, KoveProtocol.odometerKm(m.totalRaw!!))
        assertEquals(216.5, KoveProtocol.tripKm(m.subtotalRaw!!), 0.001)
        assertEquals(0, KoveProtocol.odometerKm(0))
    }

    @Test fun speedMessage() {
        val m = KoveProtocol.parse("{\n\t\"msg_id\":\t10,\n\t\"item\":\t1,\n\t\"current\":\t42,\n\t\"max\":\t80,\n\t\"average\":\t31\n}")
        assertNotNull(m)
        assertEquals(42, m!!.current)
        assertEquals(80, m.max)
        assertEquals(31, m.average)
        assertEquals("DATA speed=42 km/h max=80 avg=31", KoveProtocol.describe(m))
    }

    @Test fun fuelRangeTireMessage() {
        val m = KoveProtocol.parse("{\"msg_id\":10,\"item\":3,\"tire_pressure\":0,\"remaining_oil\":4,\"endurance\":205}")
        assertNotNull(m)
        assertEquals(4, m!!.remainingOil)
        assertEquals(205, m.endurance)
        assertEquals(0.0, m.tirePressure!!, 0.001)
    }

    @Test fun pairAndTucAndVersion() {
        val p = KoveProtocol.parse("{\"msg_id\":27,\"func\":\"PAIR\",\"act\":\"send_pairresult\",\"result\":1}")
        assertEquals("PAIR", p!!.funcName)
        assertEquals(1, p.result)
        val t = KoveProtocol.parse("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"SEND\",\"tuc\":\"ABCDEF0123456789\",\"tucs\":1}")
        assertEquals("ABCDEF0123456789", t!!.tuc)
        assertEquals(1, t.tucs)
        val v = KoveProtocol.parse("{\"msg_id\":10,\"item\":6,\"version\":\"UC=1.2_SV=3.0.4_TUC=1.2.3_CV=1\",\"sysversion\":\"s\",\"mcuversion\":\"m\",\"btversion\":\"b\"}")
        assertEquals("UC=1.2_SV=3.0.4_TUC=1.2.3_CV=1", v!!.version)
        assertEquals("s", v.sysVersion)
    }

    @Test fun timeSyncRequestAndAltitude() {
        val t = KoveProtocol.parse("{\"msg_id\":10,\"item\":4,\"tag\":7}")
        assertEquals(7, t!!.tag)
        val a = KoveProtocol.parse("{\"msg_id\":25,\"msg_type\":17,\"altitude\":640}")
        assertEquals(640, a!!.altitude)
    }

    @Test fun framesHandleFragmentsAndConcatenation() {
        val buf = StringBuilder()
        assertEquals(emptyList<String>(), KoveProtocol.framesFrom(buf, "{\"msg_id\":10,\"item\":"))
        val a = KoveProtocol.framesFrom(buf, "1,\"current\":5,\"max\":5,\"average\":1}")
        assertEquals(1, a.size)
        assertEquals(5, KoveProtocol.parse(a[0])!!.current)
        val b = KoveProtocol.framesFrom(buf, "garbage{\"msg_id\":27,\"func\":\"PAIR\",\"result\":1}{\"msg_id\":25,\"msg_type\":17,\"altitude\":12}")
        assertEquals(2, b.size)
        assertEquals("PAIR", KoveProtocol.parse(b[0])!!.funcName)
        assertEquals(12, KoveProtocol.parse(b[1])!!.altitude)
    }

    @Test fun invalidPayloadIsIgnored() {
        assertNull(KoveProtocol.parse("not json"))
        assertNull(KoveProtocol.parse("{\"hello\":1}"))
    }
}
