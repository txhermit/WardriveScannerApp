package com.wardrive.scanner

import com.wardrive.scanner.util.WifiSecurity
import org.junit.Assert.assertEquals
import org.junit.Test

class WifiSecurityTest {

    @Test
    fun securityClassification() {
        // The v1 bug: these all used to classify as OPEN.
        assertEquals("WPA3", WifiSecurity.parseSecurity("[RSN-SAE-CCMP][ESS]"))
        assertEquals("OWE", WifiSecurity.parseSecurity("[RSN-OWE-CCMP][ESS]"))
        assertEquals(
            "ENTERPRISE",
            WifiSecurity.parseSecurity("[RSN-EAP-CCMP][ESS]")
        )
        assertEquals(
            "WPA2/WPA3",
            WifiSecurity.parseSecurity("[RSN-PSK-CCMP][RSN-SAE-CCMP][ESS]")
        )
        assertEquals("WPA2", WifiSecurity.parseSecurity("[WPA2-PSK-CCMP][ESS]"))
        assertEquals("WPA2", WifiSecurity.parseSecurity("[RSN-PSK-CCMP][ESS]"))
        assertEquals("WPA", WifiSecurity.parseSecurity("[WPA-PSK-TKIP][ESS]"))
        assertEquals("WEP", WifiSecurity.parseSecurity("[WEP][ESS]"))
        assertEquals("OPEN", WifiSecurity.parseSecurity("[ESS]"))
    }

    @Test
    fun channelConversion() {
        assertEquals(1, WifiSecurity.frequencyToChannel(2412))
        assertEquals(6, WifiSecurity.frequencyToChannel(2437))
        assertEquals(11, WifiSecurity.frequencyToChannel(2462))
        assertEquals(14, WifiSecurity.frequencyToChannel(2484))
        assertEquals(36, WifiSecurity.frequencyToChannel(5180))
        assertEquals(149, WifiSecurity.frequencyToChannel(5745))
        // 6 GHz: v1 was off by one here.
        assertEquals(2, WifiSecurity.frequencyToChannel(5935))
        assertEquals(1, WifiSecurity.frequencyToChannel(5955))
        assertEquals(5, WifiSecurity.frequencyToChannel(5975))
        assertEquals(37, WifiSecurity.frequencyToChannel(6135))
        assertEquals(133, WifiSecurity.frequencyToChannel(6615))
    }

    @Test
    fun bssidNormalization() {
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            WifiSecurity.normalizeBssid("aa:bb:cc:dd:ee:ff")
        )
        assertEquals(
            "88:33:74:85:33:53",
            WifiSecurity.normalizeBssid("88:33:74:85:33:53")
        )
    }
}
