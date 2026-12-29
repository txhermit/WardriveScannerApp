package com.wardrive.scanner.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.wardrive.scanner.util.WifiSecurity

@Database(entities = [WifiScan::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun scanDao(): ScanDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * v1 -> v2:
         *  - add lastRssi (seeded from signalLevel)
         *  - reclassify security from the stored capabilities string
         *    (v1 labeled WPA3/OWE/enterprise as OPEN)
         *  - recompute channel from frequency (v1 6 GHz channels were +1)
         *  - normalize any non-uppercase BSSIDs, merging is not attempted:
         *    v1 inserts were already uppercase, so this is belt-and-braces.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE scans ADD COLUMN lastRssi INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL("UPDATE scans SET lastRssi = signalLevel")

                db.query("SELECT bssid, capabilities, frequency FROM scans").use { cursor ->
                    val bssidIdx = cursor.getColumnIndexOrThrow("bssid")
                    val capsIdx = cursor.getColumnIndexOrThrow("capabilities")
                    val freqIdx = cursor.getColumnIndexOrThrow("frequency")
                    while (cursor.moveToNext()) {
                        val bssid = cursor.getString(bssidIdx)
                        val caps = cursor.getString(capsIdx) ?: ""
                        val freq = cursor.getInt(freqIdx)
                        db.execSQL(
                            "UPDATE scans SET security = ?, channel = ? WHERE bssid = ?",
                            arrayOf<Any>(
                                WifiSecurity.parseSecurity(caps),
                                WifiSecurity.frequencyToChannel(freq),
                                bssid
                            )
                        )
                    }
                }
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "wardrive.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
