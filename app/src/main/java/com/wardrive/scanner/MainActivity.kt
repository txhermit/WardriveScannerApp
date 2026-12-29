package com.wardrive.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.wardrive.scanner.data.AppDatabase
import com.wardrive.scanner.data.WifiScan
import com.wardrive.scanner.databinding.ActivityMainBinding
import com.wardrive.scanner.export.ExportManager
import com.wardrive.scanner.service.ScanService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ScanAdapter
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var db: AppDatabase
    private lateinit var exportManager: ExportManager

    private var isScanning = false

    /** User pressed Start but a permission/Wi-Fi gate is still in the way. */
    private var pendingStart = false

    private var currentScans = listOf<WifiScan>()

    /**
     * Live-list follow mode. While true the list stays pinned to the newest
     * discoveries at the top. Scrolling away pauses following (the app stops
     * fighting the user) and shows a resume button with the pending count;
     * scrolling back to the top or tapping resume re-engages it.
     */
    private var followLive = true
    private var knownBssids = emptySet<String>()
    private var pendingNewCount = 0

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        when {
            perms[Manifest.permission.ACCESS_FINE_LOCATION] == true -> {
                if (pendingStart) startScan()
            }
            perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true -> {
                pendingStart = false
                Toast.makeText(
                    this,
                    "Precise location is required for Wi-Fi scanning",
                    Toast.LENGTH_LONG
                ).show()
            }
            else -> {
                pendingStart = false
                Toast.makeText(this, R.string.permission_required, Toast.LENGTH_LONG)
                    .show()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Optional: scanning works either way, notification may be hidden. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getInstance(this)
        exportManager = ExportManager()

        setupRecyclerView()
        setupButtons()
        observeData()
        showFirstLaunchDialogIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        // Resume a Start that was blocked on Wi-Fi being off.
        if (pendingStart && hasFineLocation() && isWifiEnabled()) {
            startScan()
        }
    }

    // -------------------------------------------------------------------- UI

    private fun setupRecyclerView() {
        adapter = ScanAdapter()
        layoutManager = LinearLayoutManager(this)
        binding.recyclerView.layoutManager = layoutManager
        binding.recyclerView.adapter = adapter
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val firstVisible = layoutManager.findFirstVisibleItemPosition()
                if (dy > 0 && firstVisible > 0 && followLive) {
                    followLive = false
                    updateResumeButton()
                } else if (firstVisible == 0 && !followLive) {
                    followLive = true
                    pendingNewCount = 0
                    updateResumeButton()
                }
            }
        })
    }

    private fun setupButtons() {
        binding.btnScan.setOnClickListener {
            if (isScanning) stopScan() else {
                pendingStart = true
                startScan()
            }
        }
        binding.btnExport.setOnClickListener { showExportDialog() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnResumeLive.setOnClickListener {
            followLive = true
            pendingNewCount = 0
            updateResumeButton()
            binding.recyclerView.scrollToPosition(0)
        }
    }

    private fun updateResumeButton() {
        if (followLive || pendingNewCount == 0) {
            binding.btnResumeLive.visibility = View.GONE
        } else {
            binding.btnResumeLive.visibility = View.VISIBLE
            binding.btnResumeLive.text =
                getString(R.string.resume_live, pendingNewCount)
        }
    }

    private fun observeData() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                db.scanDao().getAll().collectLatest { scans ->
                    val newBssids = scans.mapTo(HashSet()) { it.bssid }
                    val arrived = newBssids.count { it !in knownBssids }
                    // First emission is the existing database, not arrivals.
                    if (knownBssids.isNotEmpty() && !followLive) {
                        pendingNewCount += arrived
                    }
                    knownBssids = newBssids
                    currentScans = scans
                    binding.tvCount.text =
                        getString(R.string.total_discovered, scans.size)
                    binding.tvEmpty.visibility =
                        if (scans.isEmpty()) View.VISIBLE else View.GONE
                    adapter.submitList(scans) {
                        if (followLive && scans.isNotEmpty()) {
                            binding.recyclerView.scrollToPosition(0)
                        }
                        updateResumeButton()
                    }
                }
            }
        }
    }

    // --------------------------------------------------------------- scanning

    private fun startScan() {
        if (!hasFineLocation()) {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        if (!isWifiEnabled()) {
            Toast.makeText(this, R.string.wifi_disabled, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            return // pendingStart stays true; onResume retries.
        }
        pendingStart = false
        requestNotificationPermissionIfNeeded()
        ContextCompat.startForegroundService(
            this,
            Intent(this, ScanService::class.java).setAction(ScanService.ACTION_START)
        )
        isScanning = true
        updateScanButton()
    }

    private fun stopScan() {
        pendingStart = false
        startService(
            Intent(this, ScanService::class.java).setAction(ScanService.ACTION_STOP)
        )
        isScanning = false
        updateScanButton()
    }

    private fun updateScanButton() {
        binding.btnScan.text =
            getString(if (isScanning) R.string.stop_scan else R.string.start_scan)
        binding.btnScan.setBackgroundColor(
            ContextCompat.getColor(
                this,
                if (isScanning) R.color.accent_red else R.color.accent_green
            )
        )
    }

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    private fun isWifiEnabled(): Boolean {
        val wifiManager =
            applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        return wifiManager.isWifiEnabled
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ----------------------------------------------------------------- export

    /**
     * Multi-format export picker. Selection is remembered across runs, so
     * the usual case is: tap Export, tap "Export & Clear", done.
     */
    private fun showExportDialog() {
        val formats = ExportManager.ExportFormat.values()
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val saved = prefs.getStringSet(
            "export_formats",
            setOf(
                ExportManager.ExportFormat.CSV.name,
                ExportManager.ExportFormat.WIGLE_CSV.name,
                ExportManager.ExportFormat.KML.name
            )
        ) ?: emptySet()
        val checked = BooleanArray(formats.size) { formats[it].name in saved }
        val labels = formats.map { format ->
            when (format) {
                ExportManager.ExportFormat.WIGLE_CSV -> "WiGLE CSV"
                else -> format.name
            }
        }.toTypedArray()

        val dialog = AlertDialog.Builder(this)
            .setTitle("Export Formats")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Export") { _, _ ->
                export(selectedFormats(formats, checked), clearAfter = false)
            }
            .setNeutralButton("Export & Clear") { _, _ ->
                export(selectedFormats(formats, checked), clearAfter = true)
            }
            .setNegativeButton("Cancel", null)
            .create()

        // Neither export action is available with zero formats selected.
        dialog.setOnShowListener {
            fun refreshButtons() {
                val anyChecked = checked.any { it }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = anyChecked
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = anyChecked
            }
            refreshButtons()
            dialog.listView.setOnItemClickListener { _, _, position, _ ->
                // AlertDialog already toggled the row; sync our array.
                checked[position] = dialog.listView.isItemChecked(position)
                refreshButtons()
            }
        }
        dialog.show()
    }

    private fun selectedFormats(
        formats: Array<ExportManager.ExportFormat>,
        checked: BooleanArray
    ): List<ExportManager.ExportFormat> {
        val selected = formats.filterIndexed { index, _ -> checked[index] }
        getSharedPreferences("app_prefs", MODE_PRIVATE)
            .edit()
            .putStringSet("export_formats", selected.map { it.name }.toSet())
            .apply()
        return selected
    }

    private fun export(
        formats: List<ExportManager.ExportFormat>,
        clearAfter: Boolean
    ) {
        if (formats.isEmpty()) {
            Toast.makeText(this, "Select at least one format", Toast.LENGTH_SHORT)
                .show()
            return
        }
        if (currentScans.isEmpty()) {
            Toast.makeText(this, "No data to export", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            try {
                val locations = withContext(Dispatchers.IO) {
                    val scans = if (clearAfter) {
                        // Stop first, let any in-flight batch land, then
                        // snapshot from the DB so nothing unexported is
                        // cleared and nothing exported is missed.
                        withContext(Dispatchers.Main) { stopScan() }
                        kotlinx.coroutines.delay(750)
                        db.scanDao().getAllSync()
                    } else {
                        currentScans
                    }
                    val written = formats.map { format ->
                        exportManager.export(applicationContext, scans, format)
                    }
                    // Clear only after every selected format wrote OK.
                    if (clearAfter) db.scanDao().clearAll()
                    written
                }
                Toast.makeText(
                    this@MainActivity,
                    buildString {
                        append("Saved:\n")
                        append(locations.joinToString("\n"))
                        if (clearAfter) append("\nDatabase cleared")
                    },
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@MainActivity,
                    "Export failed: ${e.message}" +
                        if (clearAfter) " (database NOT cleared)" else "",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ------------------------------------------------------------------ misc

    private fun showFirstLaunchDialogIfNeeded() {
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("shown_first_launch", false)) return

        AlertDialog.Builder(this)
            .setTitle("Continuous Scanning")
            .setMessage(
                "Android limits WiFi scans to 4 per 2 minutes by default.\n\n" +
                    "For continuous wardriving:\n" +
                    "1. Settings → About Phone → tap Build Number 7 times\n" +
                    "2. Settings → System → Developer Options\n" +
                    "3. Turn OFF 'Wi-Fi scan throttling'\n\n" +
                    "The app works without this, just slower — it paces itself " +
                    "to the throttled rate automatically."
            )
            .setPositiveButton("Got it") { _, _ ->
                prefs.edit().putBoolean("shown_first_launch", true).apply()
            }
            .setCancelable(false)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && isScanning) {
            stopScan()
        }
    }
}
