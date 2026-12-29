package com.wardrive.scanner.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
abstract class ScanDao {

    @Query("SELECT * FROM scans ORDER BY firstSeen DESC")
    abstract fun getAll(): Flow<List<WifiScan>>

    @Query("SELECT * FROM scans WHERE security = :security ORDER BY firstSeen DESC")
    abstract fun getBySecurity(security: String): Flow<List<WifiScan>>

    @Query(
        "SELECT * FROM scans WHERE ssid LIKE '%' || :query || '%' " +
            "OR bssid LIKE '%' || :query || '%' " +
            "OR security LIKE '%' || :query || '%' ORDER BY firstSeen DESC"
    )
    abstract fun search(query: String): Flow<List<WifiScan>>

    @Query("SELECT * FROM scans WHERE channel = :channel ORDER BY firstSeen DESC")
    abstract fun getByChannel(channel: Int): Flow<List<WifiScan>>

    @Query("SELECT COUNT(*) FROM scans")
    abstract fun getCount(): Flow<Int>

    /** [bssid] must already be normalized (uppercase). */
    @Query("SELECT * FROM scans WHERE bssid = :bssid LIMIT 1")
    abstract suspend fun getByBssid(bssid: String): WifiScan?

    /** Returns the new rowId, or -1 when the insert was ignored as a duplicate. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(scan: WifiScan): Long

    @Update
    abstract suspend fun update(scan: WifiScan)

    /**
     * Fold one re-observation into an existing row. Location, accuracy and
     * lastRssi move together so they always describe the same sighting;
     * a sighting without GPS never erases a known position.
     * Returns the number of rows updated (0 or 1).
     */
    @Query(
        "UPDATE scans SET " +
            "ssid = :ssid, frequency = :frequency, channel = :channel, " +
            "capabilities = :capabilities, security = :security, " +
            "lastSeen = :lastSeen, timesSeen = timesSeen + 1, " +
            "bestRssi = MAX(bestRssi, :rssi), " +
            // Keep lastRssi paired with the stored position: a GPS-less
            // sighting updates counters but not the located observation.
            "lastRssi = CASE WHEN :lat IS NOT NULL THEN :rssi ELSE lastRssi END, " +
            "latitude = COALESCE(:lat, latitude), " +
            "longitude = COALESCE(:lon, longitude), " +
            "altitude = COALESCE(:alt, altitude), " +
            "accuracy = COALESCE(:acc, accuracy) " +
            "WHERE bssid = :bssid"
    )
    abstract suspend fun updateExisting(
        bssid: String,
        ssid: String,
        frequency: Int,
        channel: Int,
        capabilities: String,
        security: String,
        lastSeen: Long,
        rssi: Int,
        lat: Double?,
        lon: Double?,
        alt: Double?,
        acc: Float?
    ): Int

    /**
     * Apply one scan batch atomically and return how many APs were genuinely
     * new. One transaction per batch also means the UI Flow emits once per
     * scan instead of once per AP.
     *
     * Every [WifiScan] in [observations] must carry a normalized BSSID and
     * firstSeen == lastSeen == observation time.
     */
    @Transaction
    open suspend fun upsertBatch(observations: List<WifiScan>): Int {
        var newCount = 0
        for (obs in observations) {
            val updated = updateExisting(
                bssid = obs.bssid,
                ssid = obs.ssid,
                frequency = obs.frequency,
                channel = obs.channel,
                capabilities = obs.capabilities,
                security = obs.security,
                lastSeen = obs.lastSeen,
                rssi = obs.lastRssi,
                lat = obs.latitude,
                lon = obs.longitude,
                alt = obs.altitude,
                acc = obs.accuracy
            )
            if (updated == 0) {
                if (insert(obs) != -1L) newCount++
            }
        }
        return newCount
    }

    @Query("DELETE FROM scans")
    abstract suspend fun clearAll()

    @Query("SELECT * FROM scans ORDER BY firstSeen DESC")
    abstract suspend fun getAllSync(): List<WifiScan>

    @Query("SELECT * FROM scans WHERE security = :security ORDER BY firstSeen DESC")
    abstract suspend fun getBySecuritySync(security: String): List<WifiScan>
}
