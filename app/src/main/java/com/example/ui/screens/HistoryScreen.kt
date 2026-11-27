package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.MonitoringSessionEntity
import com.example.data.preferences.UserPreferencesState
import com.example.export.HistoryExportFormat
import com.example.model.BulgarianOperator
import com.example.model.DistanceUnit
import com.example.model.HandoverType
import com.example.model.LocationConfidence
import com.example.model.RfSpectrumCalculator
import com.example.ui.components.ConfidenceBadge
import com.example.ui.components.OperatorBadge
import com.example.ui.components.SignalStrengthBarIndicator
import com.example.ui.theme.ConfidenceEstimatedAmber
import com.example.ui.theme.ConfidenceVerifiedEmerald
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.ui.theme.SignalPoor
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TelemetryIndigo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    events: List<ConnectionEventEntity>,
    sessions: List<MonitoringSessionEntity>,
    estimatedTowers: List<EstimatedTowerLocationEntity>,
    preferences: UserPreferencesState,
    onExportHistory: (Uri, HistoryExportFormat, Long?) -> Unit,
    onClearHistory: () -> Unit,
    onStartFreshSession: () -> Unit,
    onRenameSession: (Long, String) -> Unit,
    onDeleteSession: (Long) -> Unit,
    onViewSessionRouteOnMap: (Long) -> Unit,
    onConfirmUnknownCellToStation: (EstimatedTowerLocationEntity, String, String?) -> Unit,
    onRemoveUserTowerAssociation: (String) -> Unit,
    onJumpToMapCoordinate: (Double, Double) -> Unit
) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    var pendingExportFormat by remember { mutableStateOf<HistoryExportFormat?>(null) }
    var pendingExportSessionId by remember { mutableStateOf<Long?>(null) }

    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var operatorFilterMnc by remember { mutableStateOf<String?>(null) }

    // Session dialogs
    var sessionToRename by remember { mutableStateOf<MonitoringSessionEntity?>(null) }
    var renameText by remember { mutableStateOf("") }
    var sessionToDelete by remember { mutableStateOf<MonitoringSessionEntity?>(null) }
    var sessionToExportDialog by remember { mutableStateOf<MonitoringSessionEntity?>(null) }

    // Unknown cell confirmation dialog
    var unknownCellToConfirm by remember { mutableStateOf<EstimatedTowerLocationEntity?>(null) }
    var confirmStationIdInput by remember { mutableStateOf("") }
    var confirmNotesInput by remember { mutableStateOf("") }

    val exportDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val fmt = pendingExportFormat
        if (uri != null && fmt != null) {
            onExportHistory(uri, fmt, pendingExportSessionId)
        }
        pendingExportFormat = null
        pendingExportSessionId = null
    }

    fun triggerSafExport(format: HistoryExportFormat, sessionId: Long? = null) {
        pendingExportFormat = format
        pendingExportSessionId = sessionId
        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val prefix = if (sessionId != null) "bg_cellwatch_session_${sessionId}_$ts" else "bg_cellwatch_history_$ts"
        exportDocumentLauncher.launch("$prefix.${format.extension}")
    }

    val filteredEvents = remember(events, operatorFilterMnc) {
        if (operatorFilterMnc == null) events
        else events.filter { it.operatorMnc == operatorFilterMnc }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selectedTabIndex) {
            Tab(
                selected = selectedTabIndex == 0,
                onClick = { selectedTabIndex = 0 },
                text = { Text("${stringResource(R.string.history_tab_events)} (${events.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("history_tab_connections")
            )
            Tab(
                selected = selectedTabIndex == 1,
                onClick = { selectedTabIndex = 1 },
                text = { Text("${stringResource(R.string.history_tab_sessions)} (${sessions.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("history_tab_sessions")
            )
            Tab(
                selected = selectedTabIndex == 2,
                onClick = { selectedTabIndex = 2 },
                text = { Text("${stringResource(R.string.history_tab_unknown)} (${estimatedTowers.size})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("history_tab_unknown")
            )
        }

        when (selectedTabIndex) {
            0 -> ConnectionsSubTab(
                events = filteredEvents,
                totalCount = events.size,
                operatorFilterMnc = operatorFilterMnc,
                distanceUnit = preferences.distanceUnit,
                onChangeOperatorFilter = { operatorFilterMnc = it },
                onExport = { fmt -> triggerSafExport(fmt, null) },
                onRequestClear = { showClearHistoryDialog = true },
                onJumpToMap = onJumpToMapCoordinate
            )
            1 -> SessionsSubTab(
                sessions = sessions,
                distanceUnit = preferences.distanceUnit,
                onStartFreshSession = onStartFreshSession,
                onViewRouteOnMap = onViewSessionRouteOnMap,
                onRequestRename = { sess ->
                    sessionToRename = sess
                    renameText = sess.name
                },
                onRequestExport = { sess -> sessionToExportDialog = sess },
                onRequestDelete = { sess -> sessionToDelete = sess }
            )
            2 -> UnknownCellsSubTab(
                estimates = estimatedTowers,
                distanceUnit = preferences.distanceUnit,
                onViewOnMap = onJumpToMapCoordinate,
                onRequestConfirmStation = { est ->
                    unknownCellToConfirm = est
                    confirmStationIdInput = est.userConfirmedStationId ?: est.nearbyOfficialStationId.orEmpty()
                    confirmNotesInput = ""
                },
                onRemoveConfirmation = onRemoveUserTowerAssociation
            )
        }
    }

    // Clear History Confirm Dialog
    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            title = { Text("Clear Connection History & Sessions?") },
            text = {
                Text("This permanently removes all recorded connection events and monitoring sessions from your device. Imported CRC/NCPHA/OpenCelliD tower databases are preserved.")
            },
            confirmButton = {
                Button(onClick = {
                    showClearHistoryDialog = false
                    onClearHistory()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    // Rename Session Dialog
    sessionToRename?.let { sess ->
        AlertDialog(
            onDismissRequest = { sessionToRename = null },
            title = { Text("Rename Monitoring Session") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Session Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        onRenameSession(sess.sessionId, renameText.trim())
                        sessionToRename = null
                    }
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { sessionToRename = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    // Delete Session Confirm Dialog
    sessionToDelete?.let { sess ->
        AlertDialog(
            onDismissRequest = { sessionToDelete = null },
            title = { Text("Delete Session \"${sess.name}\"?") },
            text = {
                Text("This permanently deletes this monitoring session along with its recorded GPS route points and linked connection events.")
            },
            confirmButton = {
                Button(onClick = {
                    onDeleteSession(sess.sessionId)
                    sessionToDelete = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { sessionToDelete = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    // Export Individual Session Format Picker Dialog
    sessionToExportDialog?.let { sess ->
        AlertDialog(
            onDismissRequest = { sessionToExportDialog = null },
            title = { Text("Export Session: ${sess.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Choose an export format via Android Storage Access Framework:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HistoryExportFormat.entries.forEach { fmt ->
                            OutlinedButton(
                                onClick = {
                                    val sid = sess.sessionId
                                    sessionToExportDialog = null
                                    triggerSafExport(fmt, sid)
                                }
                            ) {
                                Text(fmt.extension.uppercase())
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { sessionToExportDialog = null }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }

    // User-Confirmed Official Station Association Dialog
    unknownCellToConfirm?.let { est ->
        AlertDialog(
            onDismissRequest = { unknownCellToConfirm = null },
            title = { Text("Confirm Official Station Association") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Associate CID ${est.cellId} (${est.rat}, TAC ${est.tacOrLac ?: "?"}) with a registered physical station ID in your local database. Official CRC/NCPHA station records are never modified.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!est.nearbyOfficialStationId.isNullOrBlank()) {
                        Text(
                            text = "Suggested nearby candidate: ${est.nearbyOfficialStationId}",
                            style = MaterialTheme.typography.labelMedium,
                            color = TelemetryCyan
                        )
                    }
                    OutlinedTextField(
                        value = confirmStationIdInput,
                        onValueChange = { confirmStationIdInput = it },
                        label = { Text("Official Physical Station ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmNotesInput,
                        onValueChange = { confirmNotesInput = it },
                        label = { Text("Field Observation Notes (optional)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = confirmStationIdInput.isNotBlank(),
                    onClick = {
                        onConfirmUnknownCellToStation(
                            est,
                            confirmStationIdInput.trim(),
                            confirmNotesInput.trim().takeIf { it.isNotBlank() }
                        )
                        unknownCellToConfirm = null
                    }
                ) { Text("Confirm Link") }
            },
            dismissButton = {
                TextButton(onClick = { unknownCellToConfirm = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionsSubTab(
    events: List<ConnectionEventEntity>,
    totalCount: Int,
    operatorFilterMnc: String?,
    distanceUnit: DistanceUnit,
    onChangeOperatorFilter: (String?) -> Unit,
    onExport: (HistoryExportFormat) -> Unit,
    onRequestClear: () -> Unit,
    onJumpToMap: (Double, Double) -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("history_connections_list")
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "CONNECTION TIMELINE ($totalCount)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (totalCount > 0) {
                            TextButton(
                                onClick = onRequestClear,
                                modifier = Modifier.testTag("btn_clear_history")
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear")
                            }
                        }
                    }

                    // Operator quick filters
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = operatorFilterMnc == null,
                            onClick = { onChangeOperatorFilter(null) },
                            label = { Text("All") }
                        )
                        FilterChip(
                            selected = operatorFilterMnc == "01",
                            onClick = { onChangeOperatorFilter(if (operatorFilterMnc == "01") null else "01") },
                            label = { Text("A1") }
                        )
                        FilterChip(
                            selected = operatorFilterMnc == "03",
                            onClick = { onChangeOperatorFilter(if (operatorFilterMnc == "03") null else "03") },
                            label = { Text("Vivacom") }
                        )
                        FilterChip(
                            selected = operatorFilterMnc == "05",
                            onClick = { onChangeOperatorFilter(if (operatorFilterMnc == "05") null else "05") },
                            label = { Text("Yettel") }
                        )
                    }

                    // Export bar
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            HistoryExportFormat.CSV,
                            HistoryExportFormat.JSON,
                            HistoryExportFormat.KML,
                            HistoryExportFormat.GEOJSON,
                            HistoryExportFormat.GPX
                        ).forEach { fmt ->
                            OutlinedButton(
                                onClick = { onExport(fmt) },
                                enabled = totalCount > 0,
                                modifier = Modifier.testTag("btn_export_${fmt.extension}")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(fmt.extension.uppercase(), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }

        if (events.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Default.History,
                    title = "No Recorded Connections Yet",
                    description = "BG CellWatch automatically records every serving cell change, sector switch, physical tower handover, and 4G/5G transition into local Room storage."
                )
            }
        } else {
            items(events, key = { it.eventId }) { ev ->
                val op = BulgarianOperator.fromMccMnc(ev.operatorMcc, ev.operatorMnc, ev.operatorName)
                val hoType = HandoverType.fromCode(ev.handoverTypeCode)
                val conf = LocationConfidence.fromCode(ev.locationConfidenceCode)
                val jumpLat = ev.towerLatitude ?: ev.userLatitude
                val jumpLon = ev.towerLongitude ?: ev.userLongitude

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = jumpLat != null && jumpLon != null) {
                            if (jumpLat != null && jumpLon != null) onJumpToMap(jumpLat, jumpLon)
                        }
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                OperatorBadge(
                                    operator = op,
                                    mcc = ev.operatorMcc,
                                    mnc = ev.operatorMnc
                                )
                                HandoverTypeBadge(hoType)
                            }
                            Text(
                                text = formatDurationShort(ev.durationMillis),
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${ev.networkTechnology} • ${ev.bandLabel ?: "Band N/A"} • CID ${ev.cellId ?: "N/A"}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                                Text(
                                    text = "TAC ${ev.tacOrLac ?: "?"} • PCI ${ev.pci ?: "?"} • eNB/gNB ${ev.enbOrGnbId ?: "?"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                            SignalStrengthBarIndicator(
                                dbm = ev.signalDbm,
                                bars = signalDbmToBars(ev.signalDbm)
                            )
                        }

                        if (!ev.previousCellKey.isNullOrBlank() || !ev.previousRat.isNullOrBlank()) {
                            Text(
                                text = "From: ${ev.previousRat ?: "?"} (${ev.previousSignalDbm?.let { "$it dBm" } ?: "N/A"}) → ${ev.networkTechnology} (${ev.signalDbm?.let { "$it dBm" } ?: "N/A"})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ConfidenceBadge(confidence = conf)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ev.distanceToTowerMeters?.let { dist ->
                                    Text(
                                        text = "${formatDistanceWithUnit(dist, distanceUnit)} • ",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = dateFmt.format(Date(ev.startTimestampMillis)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (!ev.towerAddress.isNullOrBlank()) {
                            Text(
                                text = ev.towerAddress,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionsSubTab(
    sessions: List<MonitoringSessionEntity>,
    distanceUnit: DistanceUnit,
    onStartFreshSession: () -> Unit,
    onViewRouteOnMap: (Long) -> Unit,
    onRequestRename: (MonitoringSessionEntity) -> Unit,
    onRequestExport: (MonitoringSessionEntity) -> Unit,
    onRequestDelete: (MonitoringSessionEntity) -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("history_sessions_list")
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MONITORING SESSIONS",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Button(
                    onClick = onStartFreshSession,
                    modifier = Modifier.testTag("btn_new_session")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Session")
                }
            }
        }

        if (sessions.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Default.Route,
                    title = "No Monitoring Sessions",
                    description = "Sessions group connection handovers, RF observations, and optional GPS drive routes. Start a session or enable background monitoring."
                )
            }
        } else {
            items(sessions, key = { it.sessionId }) { sess ->
                val statusColor = when (sess.status.uppercase()) {
                    "ACTIVE" -> SignalExcellent
                    "INTERRUPTED" -> SignalFair
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (sess.status == "ACTIVE") SignalExcellent else MaterialTheme.colorScheme.outline
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(statusColor)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = sess.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "${dateFmt.format(Date(sess.startTimestampMillis))} • ${sess.status}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row {
                                IconButton(onClick = { onRequestRename(sess) }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Rename session", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onRequestDelete(sess) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete session", modifier = Modifier.size(18.dp))
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SessionStatPill("Duration", formatDurationShort(sess.durationMillis))
                            SessionStatPill("Obs", sess.observationCount.toString())
                            SessionStatPill("Changes", sess.servingCellChangesCount.toString())
                            SessionStatPill("Cells", sess.uniqueCellsCount.toString())
                            SessionStatPill("Stations", sess.uniqueStationsCount.toString())
                            SessionStatPill("Route", formatDistanceWithUnit(sess.gpsDistanceMeters, distanceUnit))
                            SessionStatPill(
                                "Avg Sig",
                                sess.avgSignalDbm?.let { String.format(Locale.US, "%.1f dBm", it) } ?: "N/A"
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onViewRouteOnMap(sess.sessionId) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("View Route")
                            }
                            OutlinedButton(
                                onClick = { onRequestExport(sess) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_export))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnknownCellsSubTab(
    estimates: List<EstimatedTowerLocationEntity>,
    distanceUnit: DistanceUnit,
    onViewOnMap: (Double, Double) -> Unit,
    onRequestConfirmStation: (EstimatedTowerLocationEntity) -> Unit,
    onRemoveConfirmation: (String) -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("history_unknown_cells_list")
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "UNKNOWN CELL DISCOVERY & ESTIMATION",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Cells not found in OpenCelliD or CRC/NCPHA are tracked using spatially clustered (~25m) field measurements with MAD outlier filtering. You may confirm a candidate official station link without modifying official records.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (estimates.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Default.TravelExplore,
                    title = "No Unknown Cells Discovered",
                    description = "When BG CellWatch encounters serving cells missing from local datasets, it records spatially separated GPS & RF samples here."
                )
            }
        } else {
            items(estimates, key = { it.compositeCellKey }) { est ->
                val op = BulgarianOperator.fromMccMnc(est.mcc, est.mnc)
                val isConfirmed = !est.userConfirmedStationId.isNullOrBlank()
                val badgeColor = when {
                    isConfirmed -> TelemetryCyan
                    est.isResolvedEstimate -> ConfidenceEstimatedAmber
                    else -> MaterialTheme.colorScheme.outline
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.7f))
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OperatorBadge(
                                    operator = op,
                                    mcc = est.mcc,
                                    mnc = est.mnc
                                )
                                Surface(
                                    color = badgeColor.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = if (isConfirmed) "USER CONFIRMED" else est.confidenceIndicator,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = est.rat,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = JetBrainsMonoFontFamily
                            )
                        }

                        Text(
                            text = "CID ${est.cellId} • TAC ${est.tacOrLac ?: "?"} • eNB/gNB ${est.enbOrGnbId ?: "?"} • ${est.bandLabel ?: "Band N/A"}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = JetBrainsMonoFontFamily
                        )

                        Text(
                            text = "Samples: ${est.sampleCount} raw • ${est.distinctLocationCount} distinct locs • Spread: ${formatDistanceWithUnit(est.distinctSpreadMeters, distanceUnit)} • Uncertainty: ±${est.uncertaintyRadiusMeters}m",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (est.firstObservedMillis > 0L) {
                            Text(
                                text = "Observed: ${dateFmt.format(Date(est.firstObservedMillis))} → ${dateFmt.format(Date(est.latestObservedMillis.coerceAtLeast(est.updatedAtMillis)))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (!est.userConfirmedStationId.isNullOrBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = ConfidenceVerifiedEmerald, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Confirmed Station: ${est.userConfirmedStationId}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ConfidenceVerifiedEmerald
                                )
                            }
                        } else if (!est.nearbyOfficialStationId.isNullOrBlank()) {
                            Text(
                                text = "Candidate Official Station: ${est.nearbyOfficialStationId}",
                                style = MaterialTheme.typography.labelMedium,
                                color = TelemetryCyan
                            )
                        }

                        Text(
                            text = est.algorithmSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (est.estimatedLatitude != null && est.estimatedLongitude != null) {
                                OutlinedButton(
                                    onClick = { onViewOnMap(est.estimatedLatitude, est.estimatedLongitude) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_view_on_map))
                                }
                            }
                            if (isConfirmed) {
                                OutlinedButton(
                                    onClick = { onRemoveConfirmation(est.compositeCellKey) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Unlink")
                                }
                            } else {
                                Button(
                                    onClick = { onRequestConfirmStation(est) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Confirm Station")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HandoverTypeBadge(type: HandoverType) {
    val tint = when (type) {
        HandoverType.STATION_SWITCH -> TelemetryIndigo
        HandoverType.NR_NSA_CONNECTED -> SignalExcellent
        HandoverType.NR_NSA_DISCONNECTED, HandoverType.CONNECTIVITY_LOST -> SignalPoor
        HandoverType.RAT_CHANGE, HandoverType.BAND_CHANGE -> TelemetryCyan
        HandoverType.OPERATOR_CHANGE -> SignalFair
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = tint.copy(alpha = 0.14f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = type.label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun SessionStatPill(label: String, value: String) {
    Column {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun EmptyStateCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun formatDurationShort(millis: Long): String {
    if (millis <= 0L) return "0s"
    val totalSec = millis / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return when {
        hours > 0L -> "${hours}h ${mins}m"
        mins > 0L -> "${mins}m ${secs}s"
        else -> "${secs}s"
    }
}

internal fun formatDistanceWithUnit(meters: Double, unit: DistanceUnit): String {
    return when (unit) {
        DistanceUnit.METRIC -> RfSpectrumCalculator.formatDistance(meters)
        DistanceUnit.IMPERIAL -> {
            val feet = meters * 3.28084
            if (feet < 1000.0) "${feet.toInt()} ft"
            else String.format(Locale.US, "%.2f mi", meters / 1609.344)
        }
    }
}

private fun signalDbmToBars(dbm: Int?): Int = when {
    dbm == null -> 0
    dbm >= -85 -> 4
    dbm >= -98 -> 3
    dbm >= -110 -> 2
    else -> 1
}
