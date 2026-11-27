# BG CellWatch — Bulgarian Cellular Network Monitor for Android

**BG CellWatch** is an offline-first, native Android cellular diagnostic, RF mapping, and analytics application built specifically for Bulgaria's mobile networks (**A1 Bulgaria `284-01`**, **Vivacom `284-03`**, and **Yettel Bulgaria `284-05`**). It unifies real-time NetMonster-style radio telemetry with CellMapper-style interactive MapLibre vector mapping, real-data signal heatmaps, GPS route recording, time-weighted network analytics, and a manual transport-verified speed test—running strictly locally on-device with no root access, no user accounts, no cloud tracking, and no fabricated measurements.

---

## 1. Architecture & Core Capabilities

BG CellWatch uses **Kotlin**, **Jetpack Compose**, **Material 3**, **MapLibre Native SDK**, **OpenFreeMap** vector tiles, **Room SQLite (Schema v2 with non-destructive `MIGRATION_1_2`)**, **DataStore Preferences**, **Kotlin Coroutines & Flow**, and **Android TelephonyManager / TelephonyCallback** across **5 Primary Navigation Destinations**:

### 1. Map (`MapScreen` + `MapGeoJsonBuilder`)
- **10 Independently Toggleable MapLibre Layers**:
  1. Verified Official Physical Base Stations (CRC / NCPHA — when user-imported)
  2. Crowdsourced Cellular Locations (OpenCelliD MCC 284 — when downloaded/imported)
  3. App-Estimated Cell Locations (with uncertainty halos, derived strictly from spatially distributed field samples)
  4. Connected Serving Cells & Connection Lines (only drawn when serving cell resolves to a known/estimated tower; distinct secondary dashed purple line for **5G NSA** dual connectivity)
  5. Detected Neighboring Cells (only when Android exposes valid Cell ID and it exists in local DB)
  6. Previously Visited Stations (cyan ring highlight)
  7. Recorded GPS Travel Routes (6 color modes: Signal Strength, Physical Station, Cellular Sector, Technology, Operator, Frequency Band) + clickable **Handover Markers**
  8. Real-Data Signal Strength / RSRQ / SINR / Density **Heatmaps** + on-screen scale legend (rendered strictly from real collected measurements)
  9. Measured Coverage Footprints (derived strictly from recorded observations)
  10. Directional Antenna Sectors (rendered **only** where explicit or reliably inferred directional azimuth exists—never fabricates default 3×120° sectors)
- **Interactive Controls**: Multi-select Operator/RAT/Band/Confidence filter sheet, Follow-GPS vs Free Explore toggle, live route recording toggle, zoom clustering, and Tower / Handover Inspection bottom sheets with one-tap User-Confirmed Official Station association.

### 2. Live RF Diagnostics (`LiveScreen` + `SignalGraphCard`)
- **Dual SIM / eSIM Support**: Switch active monitored SIM or enable simultaneous secondary SIM polling (reads only privacy-safe slot/carrier/MCC/MNC metadata—never IMSI, ICCID, or phone numbers).
- **Expandable Diagnostic Cards**: Network & Carrier Aggregation / ConnectivityManager Internet Transport, Cellular Identity (MCC/MNC, CID, eNodeB/gNodeB with 22–32 bit slider, PCI/PSC/BSIC, TAC/LAC), Radio Frequency (EARFCN/NR-ARFCN, DL + UL MHz, FDD/TDD duplex, FR1/FR2, Bandwidth), and Signal Quality & Timing (RSRP, RSRQ, RSSI, SINR, CQI, NR CSI metrics, Timing Advance, Measurement Age). Unavailable Android modem values are explicitly shown as `Unavailable` and never coerced to `0`.
- **Real-Time Signal Graph**: Multi-series Canvas chart plotting live primary LTE/NR signal metrics with missing-data gaps, vertical handover markers, time window selector (1m / 5m / 15m / Session), and Current / Min / Max / Avg / Median statistics.
- **Dedicated Neighboring Cells**: Sortable by Signal, RAT, Frequency, or Operator with detail inspection dialog and DB resolution status.

### 3. History, Sessions & Unknown Cells (`HistoryScreen`)
- **Connections Tab**: Full handover timeline distinguishing `INITIAL`, `SECTOR_SWITCH`, `BAND_CHANGE`, `STATION_SWITCH` (only when two distinct physical stations are proven), `SERVING_CELL_CHANGE`, `RAT_CHANGE`, `NR_NSA_CONNECTED`, `NR_NSA_DISCONNECTED`, `OPERATOR_CHANGE`, `CONNECTIVITY_LOST`, and `CONNECTIVITY_REGAINED`, with SAF exports to **CSV, JSON, KML, GeoJSON, and GPX**.
- **Sessions Tab**: Organizes continuous monitoring sessions with crash/interruption recovery (`INTERRUPTED` using last known timestamp without inventing idle time), rename, delete, View Route on Map, and per-session export.
- **Unknown Cells Tab**: Tracks unresolved cells using ~25 m stationary spatial binning and MAD outlier filtering, displaying raw vs distinct locations, spread, confidence, candidate official station, and manual **User-Confirmed Official Station Association** (stored separately in `user_tower_associations` without mutating official CRC/NCPHA data).

### 4. Analytics & Manual Speed Test (`AnalyticsScreen` + `AnalyticsEngine` + `SpeedTestManager`)
- **Time-Weighted Analytics**: Filters by Time Range (Today, Yesterday, 7d, 30d, All), Operator, SIM, and Session; computes total monitored duration, unique cells/stations, serving cell changes vs proven physical tower handovers, weighted average signal, strongest/weakest signal, no-service duration, recorded GPS route distance, Technology & Frequency Band distribution bars, and Top Cells / Top Base Stations.
- **Integrated Manual Speed Test**: Strictly manual trigger with mobile data warning dialog, immediately cancellable OkHttp RTT/Jitter/Download/Upload measurement, Android `ConnectivityManager` verification so **Wi-Fi tests are never attributed to a cellular tower**, mid-test serving cell change detection, and saved speed test history.

### 5. Settings (`SettingsScreen`)
Organized into **6 Categories**:
1. **Monitoring** (Foreground Service, Cellular/GPS intervals, GPS accuracy filter, Route recording, Dual SIM, 5G NR gNodeB bit length, Permissions & Battery optimization)
2. **Map & Offline Cache** (OpenFreeMap Light/Dark auto-switching, custom MapLibre style URL, clear ambient tile cache)
3. **Notifications** (5 independent opt-in handover/connectivity toggles—**all OFF by default**, 12s per-category debounce)
4. **Tower Database & Backup** (Detailed DB breakdown stats by source/operator/RAT/size, OpenCelliD MCC 284 bulk download & single-cell lookup, cancelable SAF local imports for `.csv.gz`/`.csv`/`.json`/`.geojson`, custom dataset URL sync, **Full Local Backup & Restore JSON Schema v2**)
5. **Privacy & Local Data** (Location recording toggle, data retention window 7d/30d/90d/Forever, granular deletion controls)
6. **Application** (Dark/Light/System theme, **English & Bulgarian (`bg`)** language switcher, Metric/Imperial distance units, configurable Speed Test endpoint, DEBUG-build-only preview toggle, OpenFreeMap/OpenCelliD/CRC/NCPHA attributions)

---

## 2. Build & Verification Commands

### Prerequisites
- **JDK 11+**, **Android SDK 36** (`minSdk = 24`, `targetSdk = 36`, primary test target: **Samsung Galaxy S23 FE running Android 16 on Yettel BG**)

### Build Installable Debug APK
```bash
gradle :app:assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

### Run Automated Unit & Robolectric Tests
```bash
gradle :app:testDebugUnitTest
```

---

## 3. Step-by-Step Physical Device Testing Guide (Samsung Galaxy S23 FE • Android 16 • Yettel BG)

### Step 1: Install the APK
- Download `app-debug.apk` (`app/build/outputs/apk/debug/app-debug.apk`) via the AI Studio Export/APK menu (or run `adb install -r app/build/outputs/apk/debug/app-debug.apk` over USB debugging).
- Launch **BG CellWatch**. Confirm that **no simulated/mock tower or cell data is shown by default** (if no tower database is imported yet, the Map and Live screens show real device telemetry and an empty-database import prompt).

### Step 2: Grant Runtime & Background Permissions
1. On first launch, allow **Precise Location (`ACCESS_FINE_LOCATION`)**, **Phone (`READ_PHONE_STATE`)**, and **Notifications (`POST_NOTIFICATIONS`)**.
2. For screen-off background monitoring, open **Settings → Monitoring → Permissions** (or Android App Info → Permissions → Location) and set Location access to **Allow all the time (`ACCESS_BACKGROUND_LOCATION`)**.
3. Confirm in **Settings → Monitoring** that all permission status badges show **Granted**.

### Step 3: Disable Samsung One UI Battery Restrictions
1. Open **Settings → Monitoring → Battery Settings** inside BG CellWatch (or go to **Android Settings → Apps → BG CellWatch → Battery**).
2. Select **Unrestricted** (not Optimized or Restricted).
3. In **Samsung Device Care → Battery → Background usage limits**, ensure **BG CellWatch** is **not** in *Sleeping apps* or *Deep sleeping apps*.

### Step 4: Configure OpenCelliD & Import Bulgarian Tower Data
1. Register for a free personal API token at [opencellid.org](https://opencellid.org/).
2. Open **Settings → Tower Database & Backup**, paste your API token, and tap **Download OpenCelliD MCC 284**.
   - Alternatively, download `284.csv.gz` manually in your browser and tap **Import Local OpenCelliD (.csv.gz / .csv)** — GZIP streams are auto-detected by magic bytes regardless of Android SAF URI filename.
3. Optional: If you have externally prepared official Bulgarian **CRC** (`public-btswspreg.crc.bg`) or **NCPHA** (`public-emp.ncpha.government.bg`) base station datasets in CSV, JSON, or GeoJSON format, import them using their respective buttons (neither official portal exposes an open unauthenticated bulk API).
4. Force-close and reopen BG CellWatch, then check **Settings → Tower Database & Backup** to verify your imported record counts and timestamps persist cleanly.

### Step 5: Verify Live Yettel BG Radio Telemetry (4G LTE / 4G+ / 5G NSA / 5G SA)
1. Open the **Live** tab outdoors or near a window on Yettel BG (`MCC 284`, `MNC 05`).
2. Confirm the header shows **Yettel Bulgaria (284-05)** and live metrics (`RSRP`, `RSRQ`, `SINR`, `EARFCN`/`NR-ARFCN`, Band such as `B3`, `B1`, `B7`, `B20`, `n78`, `PCI`, `TAC`, `CID`/`eNodeB`).
3. Verify that any metric not exposed by the Samsung modem (e.g., `RSSI` or `Timing Advance` on certain LTE/NR bands, or `NR Cell ID` during 5G NSA) displays **Unavailable** rather than `0`.
4. Confirm the **Signal Graph** updates smoothly as you move and plots handover vertical markers when the serving cell changes.
5. Check **Neighboring Cells** for detected adjacent PCIs/EARFCNs and verify DB resolution badges only appear when Android exposes a valid neighbor Cell ID present in your local DB.

### Step 6: Verify MapLibre Rendering, Tower Resolution & Filters
1. Open the **Map** tab. Verify OpenFreeMap tiles render smoothly and switch automatically between Light (`liberty`) and Dark (`dark`) styles when changing app theme.
2. Verify your blue GPS dot tracks your location accurately and a **connection line** connects your GPS position to the resolved serving tower (only when the active serving cell exists in the imported DB or has an app estimate — unknown cells must NOT draw a false line).
3. Tap a tower marker to inspect its bottom sheet (confidence badge, operator, RAT, bands, visit stats). Test operator/RAT/confidence filters and layer toggles (e.g., toggling **OpenCelliD**, **Verified Official**, **Serving Line**, **Heatmap**, **Route**).

### Step 7: Verify Background Foreground Service (Screen Off / App Minimized)
1. Enable **Background Monitoring** in **Settings → Monitoring** (or the Map/Live control).
2. Confirm the persistent notification **BG CellWatch • Active Background Monitor** appears with live operator, RAT, band, and signal updates.
3. Press Home and turn the screen off for 5–10 minutes while walking or driving across at least one cell handover.
4. Reopen BG CellWatch → **History → Connections** and verify that handovers (`SECTOR_SWITCH`, `BAND_CHANGE`, `STATION_SWITCH`, `NR_NSA_CONNECTED`, etc.) and realistic durations were recorded while the screen was locked, with no duplicate consecutive events for the same cell.

### Step 8: Test Travel Route Recording, Handover Markers & Real-Data Heatmap
1. Enable **Route Recording** on the Map or in Settings, start a monitoring session, and travel 300–500 m outdoors.
2. Confirm the colored GPS polyline appears on the Map with clickable **Handover Markers** and switch between all 6 route color modes.
3. Enable the **Signal Heatmap** layer and confirm heat blobs render only over locations where you actually recorded real RF measurements.
4. Check **History → Sessions** and **Analytics** to verify distance, weighted average signal, RAT/band distribution bars, and top cells/stations.

### Step 9: Test Manual Speed Test, Exports & Full Local Backup / Restore
1. On **Analytics → Speed Test**, test with **Wi-Fi ON** first and confirm the warning prevents attributing Wi-Fi throughput to a cellular tower.
2. Disable Wi-Fi (use Yettel mobile data), tap **Run Speed Test**, and confirm RTT, Jitter, Download, and Upload Mbps complete and link to your active serving cell/tower. Also test tapping **Cancel** mid-test to confirm immediate abort.
3. In **History**, export logs via Android SAF to **CSV**, **JSON**, **KML**, **GeoJSON**, and **GPX** and inspect the generated files.
4. In **Settings → Tower Database & Backup**, create a **Full Local Backup (JSON v2)**, clear a test session or history, then **Restore Backup** and confirm all sessions, events, routes, measurements, estimates, associations, and speed tests are restored intact.

---

## 4. Phase 2.1 Verification Status Summary

| Category | Scope & Notes |
|---|---|
| **1. Fully Implemented & Automatically Tested** | OpenCelliD `.csv.gz` (magic-byte auto-decompression) & `.csv` parsing, MCC 284 filtering, leading-zero MNC normalization (`1`/`3`/`5` → `01`/`03`/`05`), 64-bit NR NCI + LTE ECI/eNodeB/sector derivation, duplicate/invalid row filtering, metadata persistence across restarts; CRC/NCPHA CSV & GeoJSON parsing + non-destructive refresh; offline `TowerResolutionEngine` (exact, relaxed, LTE sibling eNodeB, 64-bit NR, user-confirmed priority, unresolved-safe); `TowerEstimationEngine` (~25 m stationary binning + MAD outlier rejection); `ConnectionHistoryManager` (handover classification, duplicate suppression, duration math, crash session recovery, concurrent mutex safety); `AnalyticsEngine` time-weighted metrics; `RfSpectrumCalculator` (EARFCN/NR-ARFCN/TA); Room `MIGRATION_1_2`; `CellWatchForegroundService` Robolectric permission & start/stop lifecycle; `DataExportBackupManager` JSON v2 full backup/restore round-trip & validation; debug APK build + Android Lint. |
| **2. Implemented — Requires Physical Device Testing** | Live Samsung Galaxy S23 FE (Android 16 / Yettel BG) `TelephonyManager` & `TelephonyCallback` modem readings (4G+/CA, 5G NSA/SA, CQI, CSI, Timing Advance, Dual SIM switching); Fused/GPS live tracking and background location with screen off under Samsung One UI battery management; live MapLibre OpenFreeMap vector tile rendering, clustering, and GPU heatmap layers; live OpenCelliD HTTP API bulk/single-cell network download with a real API token; live Cloudflare cellular speed test throughput & mid-test cancellation; Android SAF interactive file pickers and runtime permission dialogs. |
| **3. Partially Implemented / Dependent on External Data** | **CRC (`public-btswspreg.crc.bg`) & NCPHA (`public-emp.ncpha.government.bg`)**: Neither portal exposes an open, unauthenticated public bulk API; BG CellWatch provides structured CSV/JSON/GeoJSON local file and custom-URL importers requiring externally prepared datasets. **OpenCelliD Bulk Download**: Requires the user's own OpenCelliD API token (subject to OpenCelliD free-tier daily download limits). **Map Offline Storage**: Uses MapLibre's automatic ambient tile cache (cached tiles viewed online remain available offline), rather than a manual bounding-box region pre-downloader. |
| **4. Not Implemented / Unsupported by Android (Non-Root)** | Direct unrooted Qualcomm/Exynos modem diagnostic logs (QCDM/Diag), full LTE/NR Carrier Aggregation secondary component carrier EARFCNs/bandwidths when hidden by Android `TelephonyManager`, NR Cell Identity on 5G NSA when masked by the modem/OS, exact physical antenna azimuth/tilt without external register metadata, and automatic silent background speed tests (intentionally prohibited to protect mobile data). |
