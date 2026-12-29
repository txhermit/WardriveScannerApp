package com.wardrive.scanner

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.wardrive.scanner.data.AppDatabase
import com.wardrive.scanner.service.ScanService
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val db = AppDatabase.getInstance(this)
        findViewById<Button>(R.id.btnClearDb).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Database")
                .setMessage(
                    "Delete all scan data? Scanning will be stopped first " +
                        "so the database does not immediately repopulate."
                )
                .setPositiveButton("Clear") { _, _ ->
                    // Stop the scanner before clearing, otherwise the next
                    // scan batch refills the table seconds later.
                    startService(
                        Intent(this, ScanService::class.java)
                            .setAction(ScanService.ACTION_STOP)
                    )
                    lifecycleScope.launch {
                        db.scanDao().clearAll()
                        Toast.makeText(
                            this@SettingsActivity,
                            "Database cleared",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
