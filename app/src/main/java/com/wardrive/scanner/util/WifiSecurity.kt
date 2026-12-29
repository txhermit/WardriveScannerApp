package com.wardrive.scanner.util

import java.util.Locale

/**
 * Pure-Kotlin helpers shared by ScanService and the Room migration.
 * Kept free of Android types so the logic can be unit-tested on the JVM.
 */
object WifiSecurity {

    /** Canonical BSSID form used everywhere: uppercase, e.g. AA:BB:CC:DD:EE:FF. */
    fun normalizeBssid(bssid: String): String = bssid.trim().uppercase(Locale.US)

    /**
     * Classify security from the ScanResult capabilities string.
     *
     * The old parser substring-matched "WPA3"/"WPA2"/"WPA"/"WEP", so modern
     * networks reported as [RSN-SAE-CCMP] (WPA3-Personal), [RSN-OWE-CCMP]
     * (Enhanced Open) and [RSN-EAP-...] (enterprise) fell through to OPEN.
     * This parser keys off the AKM tokens Android actually emits.
     */
    fun parseSecurity(capabilities: String): String {
        val caps = capabilities.uppercase(Locale.US)
        val hasSae = caps.contains("SAE")
        val hasOwe = caps.contains("OWE")
        val hasEap = caps.contains("EAP") || caps.contains("802.1X")
        val hasPsk = caps.contains("PSK")
        val hasRsn = caps.contains("RSN")
        val hasWpa = caps.contains("WPA")
        val hasWep = caps.contains("WEP")
        val hasWapi = caps.contains("WAPI")
        val hasDpp = caps.contains("DPP")

        return when {
            // WPA3 transition mode advertises both SAE and PSK.
            hasSae && hasPsk -> "WPA2/WPA3"
            hasSae -> "WPA3"
            hasOwe -> "OWE"
            hasEap -> "ENTERPRISE"
            hasDpp -> "DPP"
            hasWapi -> "WAPI"
            // RSN-PSK is WPA2 even when the string never says "WPA2".
            hasPsk && (hasRsn || caps.contains("WPA2")) -> "WPA2"
            hasPsk && hasWpa -> "WPA"
            hasPsk -> "WPA2"
            hasWep -> "WEP"
            caps.contains("ESS") || caps.contains("IBSS") -> "OPEN"
            caps.isBlank() -> "OPEN"
            else -> "UNKNOWN"
        }
    }

    /**
     * Center frequency (MHz) to channel number.
     *
     * 6 GHz: channel 1 = 5955 MHz, then every 5 MHz of channel-number space
     * (1, 5, 9, ... at 20 MHz spacing), plus the special 5935 MHz channel 2.
     * The old formula added 1, putting every 6 GHz AP one channel high
     * (6135 MHz exported as 38 instead of 37).
     */
    fun frequencyToChannel(freqMhz: Int): Int {
        return when {
            freqMhz == 2484 -> 14
            freqMhz in 2412..2472 -> (freqMhz - 2407) / 5
            freqMhz == 5935 -> 2
            freqMhz in 5955..7115 -> (freqMhz - 5950) / 5
            freqMhz in 5180..5885 -> (freqMhz - 5000) / 5
            freqMhz == 5160 -> 32
            else -> 0
        }
    }
}
