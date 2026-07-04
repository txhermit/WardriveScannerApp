package com.wardrive.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.wardrive.scanner.data.AppDatabase
import com.wardrive.scanner.databinding.ActivityMainBinding
import com.wardrive.scanner.export.ExportManager
import com.wardrive.scanner.service.ScanService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ScanAdapter
    private lateinit var db: AppDatabase
    private lateinit var exportManager: ExportManager
    private var isScanning = false
    private var currentScans = listOf<com.wardrive.scanner.data.WifiScan>()

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        when {
            perms[Manifest.permission.ACCESS_FINE_LOCATION] == true -> checkWifiEnabled()
            perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true -> checkWifiEnabled()
            else -> Toast.makeText(this, "Location permission required", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = AppDatabase.getInstance(this)
        exportManager = ExportManager(this)

        setupRecyclerView()
        setupButtons()
        observeData()
        showFirstLaunchDialogIfNeeded()
    }

    private fun setupRecyclerView() {
        adapter = ScanAdapter()
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
    }

    private fun setupButtons() {
        binding.btnScan.setOnClickListener {
            if (isScanning) stopScan() else startScan()
        }

        binding.btnExport.setOnClickListener {
            showExportDialog()
        }

        binding.btnClear.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Database")
                .setMessage("Delete all scan data?")
                .setPositiveButton("Clear") { _, _ ->
                    lifecycleScope.launch { db.scanDao().clearAll() }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun observeData() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                db.scanDao().getAll().collectLatest { scans ->
                    currentScans = scans
                    adapter.submitList(scans)
                    binding.tvCount.text = getString(R.string.total_discovered, scans.size)
                    binding.tvEmpty.visibility = if (scans.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                }
            }
        }
    }

    private fun startScan() {
        when {
            !hasLocationPermission() -> requestLocationPermission()
            else -> {
                checkWifiEnabled()
                startService(Intent(this, ScanService::class.java).apply {
                    action = ScanService.ACTION_START
                })
                isScanning = true
                updateScanButton()
            }
        }
    }

    private fun stopScan() {
        startService(Intent(this, ScanService::class.java).apply {
            action = ScanService.ACTION_STOP
        })
        isScanning = false
        updateScanButton()
    }

    private fun updateScanButton() {
        binding.btnScan.text = getString(if (isScanning) R.string.stop_scan else R.string.start_scan)
        binding.btnScan.setBackgroundColor(
            ContextCompat.getColor(
                this,
                if (isScanning) R.color.accent_red else R.color.accent_green
            )
        )
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun requestLocationPermission() {
        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun checkWifiEnabled() {
        val wifiManager = getSystemService(WIFI_SERVICE) as WifiManager
        if (!wifiManager.isWifiEnabled) {
            Toast.makeText(this, R.string.wifi_disabled, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
    }

    private fun showExportDialog() {
        val formats = ExportManager.ExportFormat.values()
        AlertDialog.Builder(this)
            .setTitle("Export Format")
            .setItems(formats.map { it.name }.toTypedArray()) { _, which ->
                export(formats[which])
            }
            .show()
    }

    private fun export(format: ExportManager.ExportFormat) {
        if (currentScans.isEmpty()) {
            Toast.makeText(this, "No data to export", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val uri = exportManager.export(currentScans, format)
            uri?.let { exportManager.shareFile(it) }
        }
    }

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
                "The app works without this, just slower."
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
