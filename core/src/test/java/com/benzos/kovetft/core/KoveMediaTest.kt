package com.benzos.kovetft.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KoveMediaTest {
    @Test fun parsesKoveMusicControlStatuses() {
        assertEquals(1, KoveMedia.parseMusicControlStatus("{\"msg_id\":25,\"func\":\"MUSIC\",\"act\":\"control\",\"status\":1}"))
        assertEquals(0, KoveMedia.parseMusicControlStatus("{\n\t\"func\" :\t\"MUSIC\",\n\t\"act\" :\t\"control\",\n\t\"status\" :\t0\n}"))
        assertEquals(2, KoveMedia.parseMusicControlStatus("{\"func\":\"MUSIC\",\"act\":\"control\",\"status\":2}"))
        assertEquals(3, KoveMedia.parseMusicControlStatus("{\"func\":\"MUSIC\",\"act\":\"control\",\"status\":3}"))
    }
    @Test fun ignoresRepliesAndOtherFunctions() {
        assertNull(KoveMedia.parseMusicControlStatus("{\"func\":\"MUSIC\",\"ret_status\":1}"))
        assertNull(KoveMedia.parseMusicControlStatus("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}"))
    }
    @Test fun mapsStatusesToMediaKeys() {
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KoveMedia.keyCodeFor(1))
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KoveMedia.keyCodeFor(0))
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, KoveMedia.keyCodeFor(2))
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, KoveMedia.keyCodeFor(3))
        assertNull(KoveMedia.keyCodeFor(99))
    }
}
