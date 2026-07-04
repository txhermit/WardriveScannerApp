package com.wardrive.scanner.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "scans")
data class WifiScan(
    @PrimaryKey
    val bssid: String,
    val ssid: String,
    val frequency: Int,
    val channel: Int,
    val capabilities: String,
    val security: String,           // Simplified: OPEN, WEP, WPA, WPA2, WPA3, ENTERPRISE
    val signalLevel: Int,           // dBm
    val latitude: Double?,
    val longitude: Double?,
    val altitude: Double?,
    val accuracy: Float?,
    val firstSeen: Long,            // epoch millis
    val lastSeen: Long,             // epoch millis
    val timesSeen: Int = 1,
    val bestRssi: Int = signalLevel
)