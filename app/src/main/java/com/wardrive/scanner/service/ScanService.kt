package com.wardrive.scanner.service

import android.annotation.SuppressLint
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.*
import com.wardrive.scanner.MainActivity
import com.wardrive.scanner.R
import com.wardrive.scanner.data.AppDatabase
import com.wardrive.scanner.data.WifiScan
import kotlinx.coroutines.*

class ScanService : Service() {

    companion object {
        const val ACTION_START = "START"
        const val ACTION_STOP = "STOP"
        private const val TAG = "ScanService"
        private const val NOTIF_ID = 1
        private const val CHANNEL_ID = "scan_channel"
        private const val SCAN_INTERVAL_MS = 3000L  // 3s when throttling disabled
    }

    private lateinit var wifiManager: WifiManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private lateinit var db: AppDatabase
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentLocation: Location? = null
    private var isScanning = false
    private var scanReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        wifiManager = getSystemService(Context.WIFI_SERVICE) as WifiManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        db = AppDatabase.getInstance(this)
        createNotificationChannel()
        setupLocationUpdates()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startScanning()
            ACTION_STOP -> stopScanning()
        }
        return START_STICKY
    }

    private fun startScanning() {
        if (isScanning) return
        isScanning = true
        startForeground(NOTIF_ID, buildNotification("Scanning...", 0))
        requestLocationUpdates()
        registerScanReceiver()
        triggerNextScan()
    }

    private fun stopScanning() {
        isScanning = false
        fusedLocationClient.removeLocationUpdates(locationCallback)
        unregisterScanReceiver()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun registerScanReceiver() {
        scanReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                    val success = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
                    if (success) {
                        processScanResults()
                    }
                    // Schedule next scan
                    if (isScanning) {
                        serviceScope.launch {
                            delay(SCAN_INTERVAL_MS)
                            triggerNextScan()
                        }
                    }
                }
            }
        }
        registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
    }

    private fun unregisterScanReceiver() {
        scanReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: IllegalArgumentException) {
                // Already unregistered
            }
            scanReceiver = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun triggerNextScan() {
        if (!isScanning) return
        try {
            val success = wifiManager.startScan()
            if (!success) {
                Log.w(TAG, "startScan() returned false - throttled or WiFi disabled")
                // Retry after delay
                serviceScope.launch {
                    delay(SCAN_INTERVAL_MS)
                    triggerNextScan()
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Scan permission denied", e)
        }
    }

    private fun processScanResults() {
        try {
            val results = wifiManager.scanResults
            val timestamp = System.currentTimeMillis()
            val loc = currentLocation

            serviceScope.launch {
                var newCount = 0
                results.forEach { result ->
                    val existing = db.scanDao().getByBssid(result.BSSID)
                    if (existing != null) {
                        db.scanDao().updateExisting(
                            bssid = result.BSSID,
                            lastSeen = timestamp,
                            rssi = result.level,
                            lat = loc?.latitude,
                            lon = loc?.longitude,
                            alt = loc?.altitude?.toDouble(),
                            acc = loc?.accuracy
                        )
                    } else {
                        val security = parseSecurity(result.capabilities)
                        val channel = frequencyToChannel(result.frequency)
                        db.scanDao().insert(
                            WifiScan(
                                bssid = result.BSSID.uppercase(),
                                ssid = result.SSID ?: "<hidden>",
                                frequency = result.frequency,
                                channel = channel,
                                capabilities = result.capabilities,
                                security = security,
                                signalLevel = result.level,
                                latitude = loc?.latitude,
                                longitude = loc?.longitude,
                                altitude = loc?.altitude?.toDouble(),
                                accuracy = loc?.accuracy,
                                firstSeen = timestamp,
                                lastSeen = timestamp
                            )
                        )
                        newCount++
                    }
                }
                updateNotification(results.size, newCount)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Failed to read scan results", e)
        }
    }

    private fun setupLocationUpdates() {
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                currentLocation = result.lastLocation
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestLocationUpdates() {
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            5000L
        ).apply {
            setWaitForAccurateLocation(true)
            setMinUpdateIntervalMillis(2000L)
        }.build()

        fusedLocationClient.requestLocationUpdates(
            request,
            locationCallback,
            Looper.getMainLooper()
        )
    }

    private fun parseSecurity(capabilities: String): String {
        return when {
            capabilities.contains("WPA3", ignoreCase = true) -> "WPA3"
            capabilities.contains("WPA2", ignoreCase = true) -> "WPA2"
            capabilities.contains("WPA", ignoreCase = true) && !capabilities.contains("WPA2") -> "WPA"
            capabilities.contains("WEP", ignoreCase = true) -> "WEP"
            capabilities.isEmpty() || (capabilities.contains("[ESS]") && !capabilities.contains("WPA") && !capabilities.contains("WEP")) -> "OPEN"
            else -> "UNKNOWN"
        }
    }

    private fun frequencyToChannel(freq: Int): Int {
        return when {
            freq == 2484 -> 14
            freq in 2412..2484 -> (freq - 2407) / 5
            freq == 5160 -> 32
            freq in 5180..5825 -> (freq - 5000) / 5
            freq in 5925..7115 -> (freq - 5950) / 5 + 1
            else -> 0
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply { setShowBadge(false) }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(content: String, discovered: Int): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification(totalInScan: Int, newDiscovered: Int) {
        val notif = buildNotification(
            "Scan: $totalInScan networks | New: $newDiscovered",
            newDiscovered
        )
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, notif)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        unregisterScanReceiver()
        serviceScope.cancel()
    }
}