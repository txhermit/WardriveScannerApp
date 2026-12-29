package com.wardrive.scanner.export

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.wardrive.scanner.data.WifiScan
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Exports to Download/WardriveScanner/ so files survive uninstall.
 *
 * Phase 1 changes:
 *  - MediaStore on API 29+ (scoped storage), legacy public Downloads below
 *  - proper CSV quoting (SSIDs with commas/quotes no longer corrupt rows)
 *  - WiGLE rows without GPS are skipped instead of exported as 0.0, 0.0
 *  - WiGLE timestamp/RSSI/position all describe the last located sighting
 *    (lastSeen + lastRssi + lat/lon), not firstSeen + bestRssi + latest fix
 *  - call from a background dispatcher; this does file I/O
 */
class ExportManager {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    enum class ExportFormat {
        CSV, JSON, KML, WIGLE_CSV, MARKDOWN
    }

    /** Writes the export and returns a human-readable location for the toast. */
    fun export(context: Context, scans: List<WifiScan>, format: ExportFormat): String {
        val timestamp = System.currentTimeMillis()
        val stamp = fileDateFormat.format(Date(timestamp))
        val filename = when (format) {
            ExportFormat.CSV -> "wardrive_$stamp.csv"
            ExportFormat.JSON -> "wardrive_$stamp.json"
            ExportFormat.KML -> "wardrive_$stamp.kml"
            ExportFormat.WIGLE_CSV -> "wigle_$stamp.csv"
            ExportFormat.MARKDOWN -> "wardrive_$stamp.md"
        }
        val mimeType = when (format) {
            ExportFormat.JSON -> "application/json"
            ExportFormat.KML -> "application/vnd.google-earth.kml+xml"
            ExportFormat.MARKDOWN -> "text/markdown"
            else -> "text/csv"
        }
        val content = when (format) {
            ExportFormat.CSV -> toCsv(scans)
            ExportFormat.JSON -> toJson(scans)
            ExportFormat.KML -> toKml(scans)
            ExportFormat.WIGLE_CSV -> toWigleCsv(scans)
            ExportFormat.MARKDOWN -> toMarkdown(scans)
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeViaMediaStore(context, filename, mimeType, content)
        } else {
            writeLegacy(filename, content)
        }
    }

    private fun writeViaMediaStore(
        context: Context,
        filename: String,
        mimeType: String,
        content: String
    ): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/WardriveScanner"
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed for $filename")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: error("Could not open output stream for $filename")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return "Downloads/WardriveScanner/$filename"
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(filename: String, content: String): String {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "WardriveScanner"
        ).apply { mkdirs() }
        val file = File(dir, filename)
        file.writeText(content, Charsets.UTF_8)
        return "Downloads/WardriveScanner/$filename"
    }

    // ------------------------------------------------------------ serializers

    private fun csvField(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }

    private fun toCsv(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine(
            "BSSID,SSID,Channel,Frequency,Security,RSSI,BestRSSI,LastRSSI," +
                "Latitude,Longitude,Altitude,Accuracy,FirstSeen,LastSeen,TimesSeen"
        )
        for (scan in scans) {
            sb.appendLine(
                listOf(
                    scan.bssid,
                    csvField(scan.ssid),
                    scan.channel.toString(),
                    scan.frequency.toString(),
                    scan.security,
                    scan.signalLevel.toString(),
                    scan.bestRssi.toString(),
                    scan.lastRssi.toString(),
                    scan.latitude?.toString() ?: "",
                    scan.longitude?.toString() ?: "",
                    scan.altitude?.toString() ?: "",
                    scan.accuracy?.toString() ?: "",
                    dateFormat.format(Date(scan.firstSeen)),
                    dateFormat.format(Date(scan.lastSeen)),
                    scan.timesSeen.toString()
                ).joinToString(",")
            )
        }
        return sb.toString()
    }

    private fun toJson(scans: List<WifiScan>): String {
        val arr = JSONArray()
        for (scan in scans) {
            val obj = JSONObject().apply {
                put("bssid", scan.bssid)
                put("ssid", scan.ssid)
                put("channel", scan.channel)
                put("frequency", scan.frequency)
                put("security", scan.security)
                put("capabilities", scan.capabilities)
                put("rssi", scan.signalLevel)
                put("bestRssi", scan.bestRssi)
                put("lastRssi", scan.lastRssi)
                put("latitude", scan.latitude ?: JSONObject.NULL)
                put("longitude", scan.longitude ?: JSONObject.NULL)
                put("altitude", scan.altitude ?: JSONObject.NULL)
                put("accuracy", scan.accuracy ?: JSONObject.NULL)
                put("firstSeen", scan.firstSeen)
                put("lastSeen", scan.lastSeen)
                put("timesSeen", scan.timesSeen)
            }
            arr.put(obj)
        }
        return JSONObject()
            .put("networks", arr)
            .put("exportedAt", System.currentTimeMillis())
            .toString(2)
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun toKml(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        sb.appendLine("<kml xmlns=\"http://www.opengis.net/kml/2.2\">")
        sb.appendLine("<Document>")
        sb.appendLine("  <name>Wardrive Scan Results</name>")

        for (scan in scans) {
            val lat = scan.latitude ?: continue
            val lon = scan.longitude ?: continue
            val color = when (scan.security) {
                "OPEN" -> "ff0000ff"
                "WEP", "OWE" -> "ff00a5ff"
                "UNKNOWN" -> "ffffffff"
                else -> "ff00ff00"
            }
            sb.appendLine("  <Placemark>")
            sb.appendLine("    <name>${xmlEscape(scan.ssid.ifEmpty { "<hidden>" })}</name>")
            sb.appendLine("    <description>")
            sb.appendLine("      BSSID: ${xmlEscape(scan.bssid)}&lt;br/&gt;")
            sb.appendLine("      Channel: ${scan.channel}&lt;br/&gt;")
            sb.appendLine("      Security: ${xmlEscape(scan.security)}&lt;br/&gt;")
            sb.appendLine("      RSSI: ${scan.lastRssi} dBm (best ${scan.bestRssi})&lt;br/&gt;")
            sb.appendLine("      Seen: ${scan.timesSeen} times")
            sb.appendLine("    </description>")
            sb.appendLine(
                "    <Style><IconStyle><color>$color</color>" +
                    "<scale>0.8</scale></IconStyle></Style>"
            )
            sb.appendLine(
                "    <Point><coordinates>$lon,$lat,${scan.altitude ?: 0.0}" +
                    "</coordinates></Point>"
            )
            sb.appendLine("  </Placemark>")
        }
        sb.appendLine("</Document>")
        sb.appendLine("</kml>")
        return sb.toString()
    }

    private fun toWigleCsv(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine(
            "WigleWifi-1.4,appRelease=1.1,model=${csvField(Build.MODEL)}," +
                "release=${Build.VERSION.RELEASE},device=${Build.DEVICE}," +
                "display=${csvField(Build.DISPLAY)},board=${Build.BOARD}," +
                "brand=${csvField(Build.BRAND)}"
        )
        sb.appendLine(
            "MAC,SSID,AuthMode,FirstSeen,Channel,RSSI," +
                "CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,Type"
        )

        for (scan in scans) {
            // No position, no WiGLE row. Never export 0.0, 0.0.
            val lat = scan.latitude ?: continue
            val lon = scan.longitude ?: continue
            sb.appendLine(
                listOf(
                    scan.bssid,
                    csvField(scan.ssid),
                    csvField(scan.capabilities),
                    dateFormat.format(Date(scan.lastSeen)),
                    scan.channel.toString(),
                    scan.lastRssi.toString(),
                    lat.toString(),
                    lon.toString(),
                    (scan.altitude ?: 0.0).toInt().toString(),
                    (scan.accuracy ?: 0.0f).toString(),
                    "WIFI"
                ).joinToString(",")
            )
        }
        return sb.toString()
    }

    private fun toMarkdown(scans: List<WifiScan>): String {
        val sb = StringBuilder()
        sb.appendLine("# Wardrive Scan Results")
        sb.appendLine("Generated: ${dateFormat.format(Date())} UTC")
        sb.appendLine()
        sb.appendLine("| SSID | BSSID | CH | Security | RSSI | Lat | Lon | Seen |")
        sb.appendLine("|------|-------|----|----------|------|-----|-----|------|")
        for (scan in scans) {
            val ssid = scan.ssid.ifEmpty { "<hidden>" }
                .replace("|", "\\|")
                .replace("\n", " ")
            val lat = scan.latitude?.let { "%.6f".format(it) } ?: "-"
            val lon = scan.longitude?.let { "%.6f".format(it) } ?: "-"
            sb.appendLine(
                "| $ssid | ${scan.bssid} | ${scan.channel} | ${scan.security} " +
                    "| ${scan.lastRssi} | $lat | $lon | ${scan.timesSeen} |"
            )
        }
        return sb.toString()
    }
}
