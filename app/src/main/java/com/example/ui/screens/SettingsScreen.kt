package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.data.local.DataSourceMetadataEntity
import com.example.data.preferences.AppThemeMode
import com.example.data.preferences.NotificationAlertPreferences
import com.example.data.preferences.UserPreferencesState
import com.example.data.remote.DatabaseBreakdownStats
import com.example.model.AppLanguageMode
import com.example.model.DistanceUnit
import com.example.model.TowerDataSource
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.viewmodel.PermissionStatusState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: UserPreferencesState,
    permissionStatus: PermissionStatusState,
    dataSources: List<DataSourceMetadataEntity>,
    databaseStats: DatabaseBreakdownStats,
    totalMeasurements: Int,
    totalHistoryEvents: Int,
    isBusy: Boolean,
    canCancelImport: Boolean,
    onRequestPermissions: () -> Unit,
    onToggleBackgroundService: (Boolean) -> Unit,
    onChangeMonitoringInterval: (Int) -> Unit,
    onChangeGpsInterval: (Int) -> Unit,
    onChangeMinGpsAccuracy: (Int) -> Unit,
    onToggleRouteRecording: (Boolean) -> Unit,
    onToggleLocationRecording: (Boolean) -> Unit,
    onToggleDualSimSimultaneous: (Boolean) -> Unit,
    onChangeNrGnodebBits: (Int) -> Unit,
    onSaveCustomMapStyleUrl: (String) -> Unit,
    onClearMapTileCache: () -> Unit,
    onUpdateNotifications: (NotificationAlertPreferences) -> Unit,
    onSaveOpenCellIdApiKey: (String) -> Unit,
    onDownloadOpenCellIdBulgaria: () -> Unit,
    onCancelActiveImport: () -> Unit,
    onImportLocalDatasetFile: (Uri, TowerDataSource) -> Unit,
    onSaveCustomRegisterSyncUrl: (String) -> Unit,
    onSyncCustomRegisterEndpoint: (TowerDataSource) -> Unit,
    onCreateFullLocalBackup: (Uri) -> Unit,
    onRestoreFullLocalBackup: (Uri) -> Unit,
    onDeleteTowersBySource: (TowerDataSource) -> Unit,
    onChangeDataRetentionDays: (Int) -> Unit,
    onClearHistory: () -> Unit,
    onClearRoutes: () -> Unit,
    onClearSpeedTests: () -> Unit,
    onClearMeasurementsAndEstimates: () -> Unit,
    onChangeThemeMode: (AppThemeMode) -> Unit,
    onChangeLanguageMode: (AppLanguageMode) -> Unit,
    onChangeDistanceUnit: (DistanceUnit) -> Unit,
    onSaveSpeedTestServerUrl: (String) -> Unit,
    onToggleDemoPreviewData: (Boolean) -> Unit
) {
    val context = LocalContext.current

    var apiKeyText by remember(preferences.openCellIdApiKey) { mutableStateOf(preferences.openCellIdApiKey) }
    var customStyleUrlText by remember(preferences.customMapStyleUrl) { mutableStateOf(preferences.customMapStyleUrl) }
    var customRegisterUrlText by remember(preferences.customRegisterSyncUrl) { mutableStateOf(preferences.customRegisterSyncUrl) }
    var speedTestUrlText by remember(preferences.speedTestServerUrl) { mutableStateOf(preferences.speedTestServerUrl) }

    var monitoringIntervalSlider by remember(preferences.monitoringIntervalSeconds) {
        mutableFloatStateOf(preferences.monitoringIntervalSeconds.toFloat())
    }
    var gpsIntervalSlider by remember(preferences.gpsUpdateIntervalSeconds) {
        mutableFloatStateOf(preferences.gpsUpdateIntervalSeconds.toFloat())
    }
    var minAccuracySlider by remember(preferences.minGpsAccuracyMeters) {
        mutableFloatStateOf(preferences.minGpsAccuracyMeters.toFloat())
    }
    var nrBitsSlider by remember(preferences.nrGnodebBitLength) {
        mutableFloatStateOf(preferences.nrGnodebBitLength.toFloat())
    }

    var pendingImportSource by remember { mutableStateOf(TowerDataSource.CRC_OFFICIAL) }
    var confirmDangerAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    val openDatasetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportLocalDatasetFile(uri, pendingImportSource)
        }
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) onCreateFullLocalBackup(uri)
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onRestoreFullLocalBackup(uri)
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("settings_screen_list")
    ) {
        // ============================================================
        // 1. MONITORING
        // ============================================================
        item {
            SettingsCategoryCard(title = stringResource(R.string.settings_cat_monitoring)) {
                SettingsSwitchRow(
                    title = "Background Foreground Service",
                    subtitle = "Keeps cellular & GPS telemetry active when app is minimized or screen is off.",
                    checked = preferences.isBackgroundServiceActive,
                    onCheckedChange = onToggleBackgroundService,
                    testTagId = "switch_bg_service"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsSwitchRow(
                    title = "Record GPS Travel Routes",
                    subtitle = "Logs GPS track segments tagged with RF signal, band, RAT, and handovers.",
                    checked = preferences.routeRecordingEnabled,
                    onCheckedChange = onToggleRouteRecording,
                    testTagId = "switch_route_recording"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsSwitchRow(
                    title = "Simultaneous Dual SIM Polling",
                    subtitle = "Polls secondary active SIM/eSIM when Android exposes both subscriptions.",
                    checked = preferences.monitorDualSimSimultaneously,
                    onCheckedChange = onToggleDualSimSimultaneous,
                    testTagId = "switch_dual_sim"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Cellular Interval
                Column {
                    Text(
                        text = "Cellular Polling Interval: ${monitoringIntervalSlider.roundToInt()}s",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = monitoringIntervalSlider,
                        onValueChange = { monitoringIntervalSlider = it },
                        onValueChangeFinished = { onChangeMonitoringInterval(monitoringIntervalSlider.roundToInt()) },
                        valueRange = 2f..60f,
                        steps = 28
                    )
                }

                // GPS Interval
                Column {
                    Text(
                        text = "GPS Update Interval: ${gpsIntervalSlider.roundToInt()}s",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = gpsIntervalSlider,
                        onValueChange = { gpsIntervalSlider = it },
                        onValueChangeFinished = { onChangeGpsInterval(gpsIntervalSlider.roundToInt()) },
                        valueRange = 2f..60f,
                        steps = 28
                    )
                }

                // Minimum GPS Accuracy Filter
                Column {
                    Text(
                        text = "Minimum GPS Accuracy Filter: ≤ ${minAccuracySlider.roundToInt()} m",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = minAccuracySlider,
                        onValueChange = { minAccuracySlider = it },
                        onValueChangeFinished = { onChangeMinGpsAccuracy(minAccuracySlider.roundToInt()) },
                        valueRange = 15f..100f,
                        steps = 16
                    )
                }

                // 5G NR gNodeB Bit Length
                Column {
                    Text(
                        text = "5G NR gNodeB Bit Length: ${nrBitsSlider.roundToInt()} bits (3GPP range 22–32)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = nrBitsSlider,
                        onValueChange = { nrBitsSlider = it },
                        onValueChangeFinished = { onChangeNrGnodebBits(nrBitsSlider.roundToInt()) },
                        valueRange = 22f..32f,
                        steps = 9
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Permissions & Battery Status
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Android Permissions & Battery", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Fine Loc: ${yesNo(permissionStatus.hasFineLocation)} • Phone: ${yesNo(permissionStatus.hasPhoneState)} • BG Loc: ${yesNo(permissionStatus.hasBackgroundLocation)} • Battery Unrestricted: ${yesNo(permissionStatus.isIgnoringBatteryOptimizations)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (permissionStatus.hasCorePermissions) SignalExcellent else SignalFair
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRequestPermissions, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Permissions")
                    }
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Battery Settings")
                    }
                }
            }
        }

        // ============================================================
        // 2. MAP & OFFLINE CACHE
        // ============================================================
        item {
            SettingsCategoryCard(title = stringResource(R.string.settings_cat_map)) {
                Text(
                    text = "Default vector styles: OpenFreeMap Liberty (Light) and Dark (Dark). Optional custom MapLibre JSON style URL:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = customStyleUrlText,
                    onValueChange = { customStyleUrlText = it },
                    label = { Text("Custom MapLibre Style URL (optional)") },
                    placeholder = { Text("https://tiles.openfreemap.org/styles/dark") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSaveCustomMapStyleUrl(customStyleUrlText.trim()) },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.action_save)) }
                    OutlinedButton(
                        onClick = {
                            customStyleUrlText = ""
                            onSaveCustomMapStyleUrl("")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Reset Default") }
                }
                Text(
                    text = "MapLibre automatically caches recently viewed OpenFreeMap vector tiles locally (ambient cache). Manual bounding-box offline region downloads are not included.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onClearMapTileCache,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear MapLibre Ambient Tile Cache")
                }
            }
        }

        // ============================================================
        // 3. NOTIFICATIONS (ALL OPT-IN, OFF BY DEFAULT)
        // ============================================================
        item {
            val n = preferences.notifications
            SettingsCategoryCard(title = stringResource(R.string.settings_cat_notifications)) {
                Text(
                    text = "All handover alerts are OFF by default and rate-limited (12s cooldown per category) to prevent notification spam.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SettingsSwitchRow(
                    title = "Serving Cell Change",
                    subtitle = "Notify on sector or serving cell transitions.",
                    checked = n.notifyServingCellChange,
                    onCheckedChange = { onUpdateNotifications(n.copy(notifyServingCellChange = it)) },
                    testTagId = "switch_notif_cell"
                )
                SettingsSwitchRow(
                    title = "Physical Tower Handover",
                    subtitle = "Notify when switching between two distinct physical base stations.",
                    checked = n.notifyTowerHandover,
                    onCheckedChange = { onUpdateNotifications(n.copy(notifyTowerHandover = it)) },
                    testTagId = "switch_notif_tower"
                )
                SettingsSwitchRow(
                    title = "4G / 5G Technology Switch",
                    subtitle = "Notify on RAT changes or 5G NSA attach/detach.",
                    checked = n.notify4g5gSwitch,
                    onCheckedChange = { onUpdateNotifications(n.copy(notify4g5gSwitch = it)) },
                    testTagId = "switch_notif_rat"
                )
                SettingsSwitchRow(
                    title = "Unknown Cell Discovered",
                    subtitle = "Notify when connecting to a cell absent from local datasets.",
                    checked = n.notifyUnknownCell,
                    onCheckedChange = { onUpdateNotifications(n.copy(notifyUnknownCell = it)) },
                    testTagId = "switch_notif_unknown"
                )
                SettingsSwitchRow(
                    title = "Connectivity Lost / Regained",
                    subtitle = "Notify when cellular service drops or recovers.",
                    checked = n.notifyConnectivityChange,
                    onCheckedChange = { onUpdateNotifications(n.copy(notifyConnectivityChange = it)) },
                    testTagId = "switch_notif_connectivity"
                )
            }
        }

        // ============================================================
        // 4. TOWER DATABASE, IMPORTS & VERSIONED BACKUP / RESTORE
        // ============================================================
        item {
            SettingsCategoryCard(title = stringResource(R.string.settings_cat_database)) {
                if (isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (canCancelImport) {
                        OutlinedButton(
                            onClick = onCancelActiveImport,
                            modifier = Modifier.fillMaxWidth().testTag("btn_cancel_import")
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel Active Import")
                        }
                    }
                }

                // Detailed Breakdown Stats
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetryMetricCell(label = "Verified Official", value = databaseStats.verifiedOfficialStations.toString(), modifier = Modifier.weight(1f))
                    TelemetryMetricCell(label = "Crowdsourced Cells", value = databaseStats.crowdsourcedCells.toString(), modifier = Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TelemetryMetricCell(label = "Estimated / Unknown", value = "${databaseStats.estimatedLocations} / ${databaseStats.unresolvedCells}", modifier = Modifier.weight(1f))
                    TelemetryMetricCell(label = "Local DB Size", value = formatBytesReadable(databaseStats.databaseSizeBytes), modifier = Modifier.weight(1f))
                }
                Text(
                    text = "Operators — A1: ${databaseStats.a1Count} • Vivacom: ${databaseStats.vivacomCount} • Yettel: ${databaseStats.yettelCount}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Technologies — 2G: ${databaseStats.gsmCount} • 3G: ${databaseStats.umtsCount} • 4G: ${databaseStats.lteCount} • 5G: ${databaseStats.nrCount}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // OpenCelliD MCC 284 Download
                Text("OpenCelliD Bulgaria (MCC 284)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = apiKeyText,
                    onValueChange = { apiKeyText = it },
                    label = { Text("OpenCelliD API Key (Token)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onSaveOpenCellIdApiKey(apiKeyText.trim()) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Save Key") }
                    Button(
                        onClick = {
                            onSaveOpenCellIdApiKey(apiKeyText.trim())
                            onDownloadOpenCellIdBulgaria()
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f).testTag("btn_download_opencellid")
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Download BG")
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Local File Imports (CRC, NCPHA, OpenCelliD CSV/JSON/GeoJSON)
                Text("Import Local Tower Files (CSV / JSON / GeoJSON / .csv.gz)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "CRC (public-btswspreg.crc.bg) and NCPHA (public-emp.ncpha.government.bg) do not expose open public bulk APIs. Import user-prepared CSV/JSON/GeoJSON exports or an OpenCelliD 284.csv.gz file below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            pendingImportSource = TowerDataSource.CRC_OFFICIAL
                            openDatasetLauncher.launch(arrayOf("*/*"))
                        }
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Import CRC")
                    }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            pendingImportSource = TowerDataSource.NCPHA_OFFICIAL
                            openDatasetLauncher.launch(arrayOf("*/*"))
                        }
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Import NCPHA")
                    }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            pendingImportSource = TowerDataSource.OPENCELLID
                            openDatasetLauncher.launch(arrayOf("*/*"))
                        }
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Import OpenCelliD File")
                    }
                }

                // Optional Custom Register Sync Endpoint
                OutlinedTextField(
                    value = customRegisterUrlText,
                    onValueChange = { customRegisterUrlText = it },
                    label = { Text("Optional Official Register JSON/GeoJSON/CSV URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !isBusy && customRegisterUrlText.isNotBlank(),
                        onClick = {
                            onSaveCustomRegisterSyncUrl(customRegisterUrlText.trim())
                            onSyncCustomRegisterEndpoint(TowerDataSource.CRC_OFFICIAL)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Sync as CRC")
                    }
                    OutlinedButton(
                        enabled = !isBusy && customRegisterUrlText.isNotBlank(),
                        onClick = {
                            onSaveCustomRegisterSyncUrl(customRegisterUrlText.trim())
                            onSyncCustomRegisterEndpoint(TowerDataSource.NCPHA_OFFICIAL)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Sync as NCPHA")
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Versioned Local Backup & Restore
                Text("Full Local Backup & Restore (Schema v2 JSON)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Backs up and restores sessions, connection history, GPS routes, RF measurements, unknown cell estimates, user-confirmed associations, and speed tests locally via SAF.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !isBusy,
                        onClick = {
                            val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                            createBackupLauncher.launch("bg_cellwatch_backup_v2_$ts.json")
                        },
                        modifier = Modifier.weight(1f).testTag("btn_create_backup")
                    ) {
                        Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Backup")
                    }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = { restoreBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier.weight(1f).testTag("btn_restore_backup")
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Restore")
                    }
                }

                if (dataSources.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("Imported Source Metadata", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    dataSources.forEach { ds ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${ds.displayName} (${ds.recordCount})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text(ds.statusNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (ds.recordCount > 0 && ds.sourceCode in listOf("CRC", "NCPHA", "OPENCELLID")) {
                                TextButton(onClick = {
                                    val src = TowerDataSource.fromCode(ds.sourceCode)
                                    confirmDangerAction = "Delete ${ds.displayName} imported towers?" to { onDeleteTowersBySource(src) }
                                }) {
                                    Text("Purge")
                                }
                            }
                        }
                    }
                }
            }
        }

        // ============================================================
        // 5. PRIVACY & LOCAL DATA
        // ============================================================
        item {
            SettingsCategoryCard(title = stringResource(R.string.settings_cat_privacy)) {
                Text(
                    text = "Strictly offline-first & local-only: no user accounts, no cloud sync, no ads, no analytics trackers, and IMSI/ICCID/phone numbers are never collected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                SettingsSwitchRow(
                    title = "Record GPS Location With Observations",
                    subtitle = "Disable to monitor cellular telemetry without writing GPS coordinates to Room.",
                    checked = preferences.locationRecordingEnabled,
                    onCheckedChange = onToggleLocationRecording,
                    testTagId = "switch_location_recording"
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Automatic Local Data Retention Window", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to "Keep Forever", 7 to "7 Days", 30 to "30 Days", 90 to "90 Days").forEach { (days, label) ->
                            FilterChip(
                                selected = preferences.dataRetentionDays == days,
                                onClick = { onChangeDataRetentionDays(days) },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = {
                        confirmDangerAction = "Delete all $totalHistoryEvents history events and sessions?" to onClearHistory
                    }) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear History")
                    }
                    OutlinedButton(onClick = {
                        confirmDangerAction = "Delete all recorded GPS travel routes?" to onClearRoutes
                    }) {
                        Text("Clear Routes")
                    }
                    OutlinedButton(onClick = {
                        confirmDangerAction = "Delete all $totalMeasurements heatmap samples & unknown cell estimates?" to onClearMeasurementsAndEstimates
                    }) {
                        Text("Clear RF Samples")
                    }
                    OutlinedButton(onClick = {
                        confirmDangerAction = "Delete all saved speed test results?" to onClearSpeedTests
                    }) {
                        Text("Clear Speed Tests")
                    }
                }
            }
        }

        // ============================================================
        // 6. APPLICATION
        // ============================================================
        item {
            SettingsCategoryCard(title = stringResource(R.string.settings_cat_application)) {
                Text("Theme", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = preferences.themeMode == mode,
                            onClick = { onChangeThemeMode(mode) },
                            label = { Text(mode.code) }
                        )
                    }
                }

                Text("Language / Език", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppLanguageMode.entries.forEach { lang ->
                        FilterChip(
                            selected = preferences.languageMode == lang,
                            onClick = { onChangeLanguageMode(lang) },
                            label = { Text(lang.label) },
                            modifier = Modifier.testTag("lang_chip_${lang.code}")
                        )
                    }
                }

                Text("Distance Units", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DistanceUnit.entries.forEach { unit ->
                        FilterChip(
                            selected = preferences.distanceUnit == unit,
                            onClick = { onChangeDistanceUnit(unit) },
                            label = { Text(unit.label) }
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                OutlinedTextField(
                    value = speedTestUrlText,
                    onValueChange = { speedTestUrlText = it },
                    label = { Text("Manual Speed Test Endpoint URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onSaveSpeedTestServerUrl(speedTestUrlText.trim()) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Speed Test Endpoint")
                }

                // Strictly Debug-Build Only Preview Mode (never visible in Release APKs)
                if (BuildConfig.DEBUG) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsSwitchRow(
                        title = "Debug Preview Reference Mode (DEBUG build only)",
                        subtitle = "Displays clearly labeled [DEBUG PREVIEW] sample Bulgarian telemetry when no physical modem is present.",
                        checked = preferences.enableDemoPreviewData,
                        onCheckedChange = onToggleDemoPreviewData,
                        testTagId = "switch_debug_preview"
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "BG CellWatch v${BuildConfig.VERSION_NAME} (Schema v2)",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                Text(
                    text = stringResource(R.string.attribution_openfreemap),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.attribution_opencellid),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    confirmDangerAction?.let { (message, action) ->
        AlertDialog(
            onDismissRequest = { confirmDangerAction = null },
            title = { Text("Confirm Local Deletion") },
            text = { Text(message) },
            confirmButton = {
                Button(onClick = {
                    confirmDangerAction = null
                    action()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDangerAction = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@Composable
private fun SettingsCategoryCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTagId: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTagId)
        )
    }
}

private fun yesNo(flag: Boolean): String = if (flag) "OK" else "Missing"

private fun formatBytesReadable(bytes: Long): String {
    return when {
        bytes <= 0L -> "0 KB"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
