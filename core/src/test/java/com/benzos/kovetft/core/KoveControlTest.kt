package com.benzos.kovetft.core
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KoveControlTest {
    @Test fun binaryHeaderLayout() {
        val p = KoveControl.binary(0x01, 0x17, byteArrayOf(0, 0, 0, 2))
        assertArrayEquals(
            byteArrayOf(0x01, 0x17, 0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x02),
            p,
        )
    }

    @Test fun jsonEnvelopeLayout() {
        val json = "{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}"
        val p = KoveControl.jsonEnvelope(json)
        assertEquals(0xEE, p[0].toInt() and 0xFF)
        assertEquals(0xFD, p[1].toInt() and 0xFF)
        val len = ((p[2].toInt() and 0xFF) shl 24) or ((p[3].toInt() and 0xFF) shl 16) or
            ((p[4].toInt() and 0xFF) shl 8) or (p[5].toInt() and 0xFF)
        assertEquals(json.toByteArray().size, len)
        assertEquals(0xFF, p[p.size - 1].toInt() and 0xFF)
    }

    @Test fun bootstrapHasOemOrder() {
        val frames = KoveControl.bootstrapInitial("KoveTFT")
        assertEquals(4, frames.size)
        assertEquals(0xEE, frames[0][0].toInt() and 0xFF)
        assertArrayEquals(byteArrayOf(0x01, 0x01, 0, 0, 0, 0), frames[1])
        assertEquals(0x17, frames[2][1].toInt() and 0xFF)
        assertEquals(0x0C, frames[3][1].toInt() and 0xFF)
        assertEquals(262, frames[3].size)
    }

    @Test fun readerHandlesFragmentedFirmwareAndJson() {
        val fw = "UC=1.2_PL=3_DA=2023_TUC=ABCDEF0123456789_SV=3.0.4".toByteArray()
        val fwFrame = KoveControl.binary(0x01, 0x02, fw)
        val json = KoveControl.jsonEnvelope("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"SEND\",\"tuc\":\"ABCDEF0123456789\",\"tucs\":1}")
        val r = ControlFrameReader()
        assertEquals(emptyList<CtrlFrame>(), r.feed(fwFrame.copyOfRange(0, 10)))
        val out = r.feed(fwFrame.copyOfRange(10, fwFrame.size) + json.copyOfRange(0, 5))
        assertEquals(1, out.size)
        assertEquals(0x01, out[0].type)
        assertEquals(0x02, out[0].sub)
        assertEquals("UC=1.2_PL=3_DA=2023_TUC=ABCDEF0123456789_SV=3.0.4", KoveControl.firmwareText(out[0].payload))
        val out2 = r.feed(json.copyOfRange(5, json.size))
        assertEquals(1, out2.size)
        assertEquals(0xEE, out2[0].type)
        assertEquals("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"SEND\",\"tuc\":\"ABCDEF0123456789\",\"tucs\":1}", String(out2[0].payload))
    }

    @Test fun tucExtraction() {
        assertEquals("ABCDEF0123456789", KoveControl.tucFromVersion("UC=1_SV=3.0.4_TUC=ABCDEF0123456789_CV=2"))
        assertNull(KoveControl.tucFromVersion("UC=1_SV=3.0.4"))
        assertEquals(3, KoveControl.intFromPayload(byteArrayOf(0, 0, 0, 3)))
    }
}
