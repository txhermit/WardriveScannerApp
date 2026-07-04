# WardriveScanner

A minimal, no-bullshit Android wardriving app. Continuously scans for WiFi networks, logs them with GPS coordinates, and exports to multiple formats.

## What It Does

- Scans all WiFi channels continuously (with throttling disabled)
- Logs every unique BSSID with: SSID, channel, frequency, security type, RSSI, GPS coordinates
- SQLite database with deduplication (increments counter, updates last seen / best RSSI)
- Exports: CSV, JSON, KML, WiGLE-compatible CSV, Markdown
- Dark, functional UI — color-coded security (OPEN=red, WEP=orange, WPA+=green)
- No tracking, no analytics, no network access required

## Requirements

- Android 8.0+ (API 26)
- WiFi enabled
- Location permission (required by Android for WiFi scanning)
- Optional: Disable Wi-Fi scan throttling in Developer Options for continuous scanning

## Build

```bash
./gradlew assembleDebug
```

Or open in Android Studio and hit Build.

## Usage

1. Install and launch
2. Grant location permission
3. Tap **Start** to begin scanning
4. Tap **Export** to save results (shares via system picker)
5. Tap **Clear DB** to wipe all data

### Disable Scan Throttling (Recommended)

Android 10+ limits WiFi scans to ~4 per 2 minutes by default.

1. Settings → About Phone → tap **Build Number** 7 times
2. Settings → System → **Developer Options**
3. Turn OFF **Wi-Fi scan throttling**

## Export Formats

| Format | Description |
|--------|-------------|
| CSV | Simple comma-separated with headers |
| JSON | Structured array of network objects |
| KML | Google Earth placemarks, color-coded by security |
| WiGLE CSV | Upload-ready format matching WiGLE spec |
| Markdown | Human-readable table |

## License

MIT or whatever you want — this is a personal tool, not a product.

## Notes

- F-Droid compatible (no Google Play Services dependency beyond optional location)
- No internet permission declared
- GPS accuracy depends on device and environment
