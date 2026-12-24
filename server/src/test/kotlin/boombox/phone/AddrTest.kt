package boombox.phone

import kotlin.test.Test
import kotlin.test.assertEquals

// The address the phone shows for the head unit (the tester 2026-12-21: three addresses, "не понятно какой вводить").
class AddrTest {
    @Test fun hotspotFirstMobileAndVpnOut() {
        val ifs = listOf("rmnet_data2" to "10.114.116.70", "tun0" to "10.10.10.10", "ap0" to "10.125.81.28")
        assertEquals(listOf("10.125.81.28"), headUnitAddresses(ifs))
    }

    @Test fun wifiAndHotspotBothKeptHotspotFirst() {
        val ifs = listOf("wlan0" to "192.168.1.5", "swlan0" to "192.168.43.1", "ccmni1" to "10.1.2.3")
        assertEquals(listOf("192.168.43.1", "192.168.1.5"), headUnitAddresses(ifs))
    }

    @Test fun unknownNamesKeptAfterKnownOnes() {
        assertEquals(listOf("10.0.0.2", "10.0.0.1"), headUnitAddresses(listOf("xyz0" to "10.0.0.1", "wlan1" to "10.0.0.2")))
    }

    @Test fun onlyMobileLeftAllShown() {   // (better than nothing: a phone naming its interfaces its own way)
        assertEquals(listOf("10.1.2.3"), headUnitAddresses(listOf("rmnet0" to "10.1.2.3")))
    }
}
