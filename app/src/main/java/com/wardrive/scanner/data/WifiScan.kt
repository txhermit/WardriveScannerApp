package com.wardrive.scanner.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "scans")
data class WifiScan(
    /** Canonical uppercase BSSID. Always normalize at ingestion. */
    @PrimaryKey
    val bssid: String,
    val ssid: String,
    val frequency: Int,
    val channel: Int,
    val capabilities: String,
    /** OPEN, OWE, WEP, WPA, WPA2, WPA3, WPA2/WPA3, ENTERPRISE, DPP, WAPI, UNKNOWN */
    val security: String,
    /** RSSI (dBm) at first observation. Kept for compatibility. */
    val signalLevel: Int,
    val latitude: Double?,
    val longitude: Double?,
    val altitude: Double?,
    val accuracy: Float?,
    val firstSeen: Long,            // epoch millis
    val lastSeen: Long,             // epoch millis
    val timesSeen: Int = 1,
    val bestRssi: Int = signalLevel,
    /**
     * RSSI (dBm) at the most recent observation. latitude/longitude/accuracy
     * always describe that same most-recent observation, so
     * lastSeen + lastRssi + lat/lon form one coherent sighting for export.
     */
    val lastRssi: Int = signalLevel
)
