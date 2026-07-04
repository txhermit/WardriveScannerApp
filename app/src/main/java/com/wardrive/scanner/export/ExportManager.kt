package com.wardrive.scanner.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.wardrive.scanner.data.WifiScan
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class ExportManager(private val context: Context) {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    enum class ExportFormat {
        CSV, JSON, KML, WIGLE_CSV, MARKDOWN
    }

    fun export(scans: List<WifiScan>, format: ExportFormat): Uri? {
        val timestamp = System.currentTimeMillis()
        val filename = when (format) {
            ExportFormat.CSV -> "wardrive_${fileDateFormat.format(Date(timestamp))}.csv"
            ExportFormat.JSON -> "wardrive_${fileDateFormat.format(Date(timestamp))}.json"
            ExportFormat.KML -> "wardrive_${fileDateFormat.format(Date(timestamp))}.kml"
            ExportFormat.WIGLE_CSV -> "wigle_${fileDateFormat.format(Date(timestamp))}.csv"
            ExportFormat.MARKDOWN -> "wardrive_${fileDateFormat.format(Date(timestamp))}.md"
        }

        val dir = File(context.getExternalFilesDir(null), "exports").apply { mkdirs() }
        val file = File(dir, filename)

        file.writeText(when (format) {
            ExportFormat.CSV -> toCsv(scans)
            ExportFormat.JSON -> toJson(scans)
            ExportFormat.KML -> toKml(scans)
            ExportFormat.WIGLE_CSV -> toWigleCsv(scans)
            ExportFormat.MARKDOWN -> toMarkdown(scans)
        })

        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun toCsv(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine("BSSID,SSID,Channel,Frequency,Security,RSSI,Latitude,Longitude,Altitude,Accuracy,FirstSeen,LastSeen,TimesSeen")
        scans.forEach {
            val ssidEscaped = it.ssid.replace(""", """")
            sb.appendLine("${it.bssid},"$ssidEscaped",${it.channel},${it.frequency},${it.security},${it.signalLevel},${it.latitude ?: ""},${it.longitude ?: ""},${it.altitude ?: ""},${it.accuracy ?: ""},${dateFormat.format(Date(it.firstSeen))},${dateFormat.format(Date(it.lastSeen))},${it.timesSeen}")
        }
        return sb.toString()
    }

    private fun toJson(scans: List<WifiScan>): String {
        val arr = JSONArray()
        scans.forEach {
            val obj = JSONObject().apply {
                put("bssid", it.bssid)
                put("ssid", it.ssid)
                put("channel", it.channel)
                put("frequency", it.frequency)
                put("security", it.security)
                put("capabilities", it.capabilities)
                put("rssi", it.signalLevel)
                put("bestRssi", it.bestRssi)
                put("latitude", it.latitude ?: JSONObject.NULL)
                put("longitude", it.longitude ?: JSONObject.NULL)
                put("altitude", it.altitude ?: JSONObject.NULL)
                put("accuracy", it.accuracy ?: JSONObject.NULL)
                put("firstSeen", it.firstSeen)
                put("lastSeen", it.lastSeen)
                put("timesSeen", it.timesSeen)
            }
            arr.put(obj)
        }
        return JSONObject().put("networks", arr).put("exportedAt", System.currentTimeMillis()).toString(2)
    }

    private fun toKml(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version="1.0" encoding="UTF-8"?>")
        sb.appendLine("<kml xmlns="http://www.opengis.net/kml/2.2">")
        sb.appendLine("<Document>")
        sb.appendLine("  <name>Wardrive Scan Results</name>")

        scans.filter { it.latitude != null && it.longitude != null }.forEach {
            val color = when (it.security) {
                "OPEN" -> "ff0000ff"
                "WEP" -> "ff00a5ff"
                "WPA" -> "ff00ff00"
                "WPA2" -> "ff00ff00"
                "WPA3" -> "ff00ff00"
                else -> "ffffffff"
            }
            sb.appendLine("  <Placemark>")
            sb.appendLine("    <name>${it.ssid.replace("&", "&amp;").replace("<", "&lt;")}</name>")
            sb.appendLine("    <description>")
            sb.appendLine("      BSSID: ${it.bssid}&lt;br/&gt;")
            sb.appendLine("      Channel: ${it.channel}&lt;br/&gt;")
            sb.appendLine("      Security: ${it.security}&lt;br/&gt;")
            sb.appendLine("      RSSI: ${it.signalLevel} dBm&lt;br/&gt;")
            sb.appendLine("      Seen: ${it.timesSeen} times")
            sb.appendLine("    </description>")
            sb.appendLine("    <Style><IconStyle><color>$color</color><scale>0.8</scale></IconStyle></Style>")
            sb.appendLine("    <Point><coordinates>${it.longitude},${it.latitude},${it.altitude ?: 0}</coordinates></Point>")
            sb.appendLine("  </Placemark>")
        }
        sb.appendLine("</Document>")
        sb.appendLine("</kml>")
        return sb.toString()
    }

    private fun toWigleCsv(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        val device = android.os.Build.MODEL
        val release = android.os.Build.VERSION.RELEASE
        val board = android.os.Build.BOARD
        val brand = android.os.Build.BRAND
        sb.appendLine("WigleWifi-1.4,appRelease=1.0,model=$device,release=$release,device=${android.os.Build.DEVICE},display=${android.os.Build.DISPLAY},board=$board,brand=$brand")
        sb.appendLine("MAC,SSID,AuthMode,FirstSeen,Channel,RSSI,CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,Type")

        scans.forEach {
            val lat = it.latitude ?: 0.0
            val lon = it.longitude ?: 0.0
            val alt = it.altitude ?: 0.0
            val acc = it.accuracy ?: 0.0f
            sb.appendLine("${it.bssid},${it.ssid},${it.capabilities},${dateFormat.format(Date(it.firstSeen))},${it.channel},${it.bestRssi},$lat,$lon,${alt.toInt()},$acc,WIFI")
        }
        return sb.toString()
    }

    private fun toMarkdown(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine("# Wardrive Scan Results")
        sb.appendLine("Generated: ${dateFormat.format(Date())}")
        sb.appendLine()
        sb.appendLine("| SSID | BSSID | CH | Security | RSSI | Lat | Lon | Seen |")
        sb.appendLine("|------|-------|----|----------|------|-----|-----|------|")
        scans.forEach {
            val lat = it.latitude?.let { l -> "%.6f".format(l) } ?: "-"
            val lon = it.longitude?.let { l -> "%.6f".format(l) } ?: "-"
            sb.appendLine("| ${it.ssid} | ${it.bssid} | ${it.channel} | ${it.security} | ${it.signalLevel} | $lat | $lon | ${it.timesSeen} |")
        }
        return sb.toString()
    }

    fun shareFile(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share Export"))
    }
}
