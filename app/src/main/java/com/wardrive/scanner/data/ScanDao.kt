package com.wardrive.scanner.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanDao {
    @Query("SELECT * FROM scans ORDER BY firstSeen DESC")
    fun getAll(): Flow<List<WifiScan>>

    @Query("SELECT * FROM scans WHERE security = :security ORDER BY firstSeen DESC")
    fun getBySecurity(security: String): Flow<List<WifiScan>>

    @Query("SELECT * FROM scans WHERE ssid LIKE '%' || :query || '%' OR bssid LIKE '%' || :query || '%' OR security LIKE '%' || :query || '%' ORDER BY firstSeen DESC")
    fun search(query: String): Flow<List<WifiScan>>

    @Query("SELECT * FROM scans WHERE channel = :channel ORDER BY firstSeen DESC")
    fun getByChannel(channel: Int): Flow<List<WifiScan>>

    @Query("SELECT COUNT(*) FROM scans")
    fun getCount(): Flow<Int>

    @Query("SELECT * FROM scans WHERE bssid = :bssid LIMIT 1")
    suspend fun getByBssid(bssid: String): WifiScan?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(scan: WifiScan)

    @Update
    suspend fun update(scan: WifiScan)

    @Query("UPDATE scans SET lastSeen = :lastSeen, timesSeen = timesSeen + 1, bestRssi = MAX(bestRssi, :rssi), latitude = COALESCE(:lat, latitude), longitude = COALESCE(:lon, longitude), altitude = COALESCE(:alt, altitude), accuracy = COALESCE(:acc, accuracy) WHERE bssid = :bssid")
    suspend fun updateExisting(bssid: String, lastSeen: Long, rssi: Int, lat: Double?, lon: Double?, alt: Double?, acc: Float?)

    @Query("DELETE FROM scans")
    suspend fun clearAll()

    @Query("SELECT * FROM scans ORDER BY firstSeen DESC")
    suspend fun getAllSync(): List<WifiScan>

    @Query("SELECT * FROM scans WHERE security = :security ORDER BY firstSeen DESC")
    suspend fun getBySecuritySync(security: String): List<WifiScan>
}
