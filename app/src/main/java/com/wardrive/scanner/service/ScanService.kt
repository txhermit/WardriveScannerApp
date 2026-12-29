package com.wardrive.scanner.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.wardrive.scanner.MainActivity
import com.wardrive.scanner.R
import com.wardrive.scanner.data.AppDatabase
import com.wardrive.scanner.data.WifiScan
import com.wardrive.scanner.util.WifiSecurity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max

/**
 * Foreground scanning service.
 *
 * Phase 1 changes vs. the original:
 *  - BSSIDs normalized at ingestion (the dedup bug)
 *  - single outstanding scan schedule + watchdog (no overlapping retries)
 *  - throttle-aware pacing: 3 s cadence with throttling off, ~30 s with it on
 *  - GPS: lastLocation seed with staleness gate, rolling fix buffer, and
 *    per-AP correlation against ScanResult.timestamp with interpolation
 *  - batch upsert in one Room transaction, honest new-AP count
 */
class ScanService : Service() {

    companion object {
        const val ACTION_START = "com.wardrive.scanner.action.START"
        const val ACTION_STOP = "com.wardrive.scanner.action.STOP"
        private const val TAG = "ScanService"
        private const val NOTIF_ID = 1
        private const val CHANNEL_ID = "scan_channel"

        /** Cadence when Wi-Fi scan throttling is disabled in Developer Options. */
        private const val FAST_INTERVAL_MS = 3_000L

        /** Android allows ~4 foreground scans / 2 min when throttling is on. */
        private const val THROTTLED_INTERVAL_MS = 30_000L

        /** If startScan() succeeds but no broadcast arrives, retry anyway. */
        private const val WATCHDOG_MS = 20_000L

        private const val MAX_LOCATION_FIXES = 60

        /** A fix older than this is not assigned to a sighting. */
        private const val MAX_FIX_AGE_NS = 10_000_000_000L // 10 s

        /** Seed from lastLocation only if it is at most this old. */
        private const val MAX_SEED_AGE_NS = 120_000_000_000L // 120 s
    }

    private lateinit var wifiManager: WifiManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var db: AppDatabase

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var isScanning = false

    @Volatile
    private var awaitingResults = false

    private var consecutiveFailures = 0
    private var scheduleJob: Job? = null
    private var watchdogJob: Job? = null
    private var scanReceiver: BroadcastReceiver? = null

    /** Rolling buffer of location fixes, oldest first. Guarded by itself. */
    private val locationBuffer = ArrayDeque<Location>()

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (fix in result.locations) addFix(fix)
        }
    }

    override fun onCreate() {
        super.onCreate()
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        db = AppDatabase.getInstance(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startScanning()
            ACTION_STOP -> stopScanning()
            // START_STICKY restart with a null intent: do not pretend to scan.
            else -> if (!isScanning) stopSelf()
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ setup

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    private fun startScanning() {
        if (isScanning) return
        if (!hasFineLocation()) {
            Log.w(TAG, "Fine location not granted; not starting")
            stopSelf()
            return
        }
        isScanning = true
        consecutiveFailures = 0

        val notification = buildNotification("Scanning…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        seedLastLocation()
        requestLocationUpdates()
        registerScanReceiver()
        triggerScan()
    }

    private fun stopScanning() {
        isScanning = false
        awaitingResults = false
        scheduleJob?.cancel()
        watchdogJob?.cancel()
        fusedLocationClient.removeLocationUpdates(locationCallback)
        unregisterScanReceiver()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isScanning = false
        scheduleJob?.cancel()
        watchdogJob?.cancel()
        fusedLocationClient.removeLocationUpdates(locationCallback)
        unregisterScanReceiver()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------- scan loop

    private fun registerScanReceiver() {
        if (scanReceiver != null) return
        scanReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
                val updated = intent.getBooleanExtra(
                    WifiManager.EXTRA_RESULTS_UPDATED, false
                )
                awaitingResults = false
                watchdogJob?.cancel()
                if (updated) {
                    consecutiveFailures = 0
                    processScanResults()
                }
                if (isScanning) scheduleNext(scanIntervalMs())
            }
        }
        registerReceiver(
            scanReceiver,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        )
    }

    private fun unregisterScanReceiver() {
        scanReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: IllegalArgumentException) {
                // Already unregistered.
            }
            scanReceiver = null
        }
    }

    /** Exactly one delayed trigger exists at any time. */
    private fun scheduleNext(delayMs: Long) {
        scheduleJob?.cancel()
        scheduleJob = serviceScope.launch {
            delay(delayMs)
            triggerScan()
        }
    }

    private fun armWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            delay(WATCHDOG_MS)
            if (isScanning && awaitingResults) {
                Log.w(TAG, "No scan results broadcast; watchdog retry")
                awaitingResults = false
                triggerScan()
            }
        }
    }

    private fun isThrottlingEnabled(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            wifiManager.isScanThrottleEnabled

    private fun scanIntervalMs(): Long =
        if (isThrottlingEnabled()) THROTTLED_INTERVAL_MS else FAST_INTERVAL_MS

    @SuppressLint("MissingPermission")
    private fun triggerScan() {
        if (!isScanning) return
        scheduleJob?.cancel()
        val started = try {
            wifiManager.startScan()
        } catch (e: SecurityException) {
            Log.e(TAG, "Scan permission denied", e)
            false
        }
        if (started) {
            awaitingResults = true
            armWatchdog()
        } else {
            awaitingResults = false
            consecutiveFailures++
            val backoffMs = if (isThrottlingEnabled()) {
                THROTTLED_INTERVAL_MS
            } else {
                // 3 s, 6 s, 12 s, 24 s, then cap at 30 s.
                val shift = (consecutiveFailures - 1).coerceIn(0, 3)
                minOf(30_000L, FAST_INTERVAL_MS shl shift)
            }
            Log.w(
                TAG,
                "startScan() returned false (failure #$consecutiveFailures); " +
                    "retry in ${backoffMs}ms"
            )
            scheduleNext(backoffMs)
        }
    }

    @SuppressLint("MissingPermission")
    private fun processScanResults() {
        val results = try {
            wifiManager.scanResults ?: return
        } catch (e: SecurityException) {
            Log.e(TAG, "Failed to read scan results", e)
            return
        }

        serviceScope.launch {
            val nowElapsedMs = SystemClock.elapsedRealtime()
            val nowWallMs = System.currentTimeMillis()

            val observations = results
                .filter { !it.BSSID.isNullOrBlank() }
                // Same BSSID twice in one batch: keep the strongest sighting.
                .sortedByDescending { it.level }
                .distinctBy { WifiSecurity.normalizeBssid(it.BSSID) }
                .map { result ->
                    // ScanResult.timestamp is microseconds since boot.
                    val seenElapsedNs = result.timestamp * 1_000L
                    val seenWallMs = if (result.timestamp > 0) {
                        nowWallMs - (nowElapsedMs - result.timestamp / 1_000L)
                    } else {
                        nowWallMs
                    }
                    val located = correlateLocation(seenElapsedNs)
                    @Suppress("DEPRECATION")
                    val ssid = result.SSID ?: ""
                    WifiScan(
                        bssid = WifiSecurity.normalizeBssid(result.BSSID),
                        ssid = ssid,
                        frequency = result.frequency,
                        channel = WifiSecurity.frequencyToChannel(result.frequency),
                        capabilities = result.capabilities ?: "",
                        security = WifiSecurity.parseSecurity(result.capabilities ?: ""),
                        signalLevel = result.level,
                        latitude = located?.latitude,
                        longitude = located?.longitude,
                        altitude = located?.altitude,
                        accuracy = located?.accuracy,
                        firstSeen = seenWallMs,
                        lastSeen = seenWallMs,
                        timesSeen = 1,
                        bestRssi = result.level,
                        lastRssi = result.level
                    )
                }

            val newCount = db.scanDao().upsertBatch(observations)
            val throttleNote = if (isThrottlingEnabled()) " • throttled" else ""
            updateNotification(
                "Last scan: ${observations.size} networks • New: $newCount$throttleNote"
            )
        }
    }

    // ------------------------------------------------------------------- GPS

    private fun addFix(fix: Location) {
        synchronized(locationBuffer) {
            // Ignore out-of-order or duplicate fixes.
            val last = locationBuffer.peekLast()
            if (last != null &&
                fix.elapsedRealtimeNanos <= last.elapsedRealtimeNanos
            ) {
                return
            }
            locationBuffer.addLast(fix)
            while (locationBuffer.size > MAX_LOCATION_FIXES) {
                locationBuffer.removeFirst()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun seedLastLocation() {
        fusedLocationClient.lastLocation.addOnSuccessListener { fix ->
            if (fix == null) return@addOnSuccessListener
            val ageNs = SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos
            if (ageNs in 0..MAX_SEED_AGE_NS) {
                addFix(fix)
            } else {
                Log.i(TAG, "Ignoring stale lastLocation seed (age ${ageNs / 1_000_000_000}s)")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestLocationUpdates() {
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            1_000L
        )
            .setMinUpdateIntervalMillis(500L)
            .setWaitForAccurateLocation(false)
            .build()

        fusedLocationClient.requestLocationUpdates(
            request,
            locationCallback,
            Looper.getMainLooper()
        )
    }

    private data class Located(
        val latitude: Double,
        val longitude: Double,
        val altitude: Double?,
        val accuracy: Float?
    )

    /**
     * Position at [seenElapsedNs] (elapsed-realtime nanos), interpolated
     * between the bracketing fixes when both are close, else the nearest fix
     * within [MAX_FIX_AGE_NS]. Returns null rather than fabricating a
     * position from a stale fix.
     */
    private fun correlateLocation(seenElapsedNs: Long): Located? {
        val fixes: List<Location> = synchronized(locationBuffer) {
            locationBuffer.toList()
        }
        if (fixes.isEmpty()) return null

        var before: Location? = null
        var after: Location? = null
        for (fix in fixes) {
            if (fix.elapsedRealtimeNanos <= seenElapsedNs) {
                before = fix
            } else {
                after = fix
                break
            }
        }

        if (before != null && after != null) {
            val spanNs = after.elapsedRealtimeNanos - before.elapsedRealtimeNanos
            if (spanNs in 1..MAX_FIX_AGE_NS * 2) {
                val fraction =
                    (seenElapsedNs - before.elapsedRealtimeNanos).toDouble() / spanNs
                return Located(
                    latitude = before.latitude +
                        (after.latitude - before.latitude) * fraction,
                    longitude = before.longitude +
                        (after.longitude - before.longitude) * fraction,
                    altitude = if (before.hasAltitude() && after.hasAltitude()) {
                        before.altitude + (after.altitude - before.altitude) * fraction
                    } else {
                        null
                    },
                    accuracy = max(
                        if (before.hasAccuracy()) before.accuracy else 0f,
                        if (after.hasAccuracy()) after.accuracy else 0f
                    ).takeIf { it > 0f }
                )
            }
        }

        val nearest = listOfNotNull(before, after)
            .minByOrNull { abs(it.elapsedRealtimeNanos - seenElapsedNs) }
            ?: return null
        if (abs(nearest.elapsedRealtimeNanos - seenElapsedNs) > MAX_FIX_AGE_NS) {
            return null
        }
        return Located(
            latitude = nearest.latitude,
            longitude = nearest.longitude,
            altitude = if (nearest.hasAltitude()) nearest.altitude else null,
            accuracy = if (nearest.hasAccuracy()) nearest.accuracy else null
        )
    }

    // ------------------------------------------------------------ notification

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

    private fun buildNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ScanService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification(content: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, buildNotification(content))
    }
}
