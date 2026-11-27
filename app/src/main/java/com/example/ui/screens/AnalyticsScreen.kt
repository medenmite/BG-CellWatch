package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.analytics.AnalyticsFilter
import com.example.analytics.AnalyticsSummary
import com.example.analytics.AnalyticsTimeRange
import com.example.data.local.MonitoringSessionEntity
import com.example.data.local.SpeedTestResultEntity
import com.example.data.preferences.UserPreferencesState
import com.example.model.ActiveNetworkTransport
import com.example.model.SimSubscriptionInfo
import com.example.network.SpeedTestPhase
import com.example.network.SpeedTestUiState
import com.example.ui.components.OperatorBadge
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.ui.theme.SignalPoor
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TelemetryIndigo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnalyticsScreen(
    summary: AnalyticsSummary,
    filter: AnalyticsFilter,
    sessions: List<MonitoringSessionEntity>,
    activeSubscriptions: List<SimSubscriptionInfo>,
    speedTestUiState: SpeedTestUiState,
    speedTestHistory: List<SpeedTestResultEntity>,
    preferences: UserPreferencesState,
    onUpdateFilter: (AnalyticsFilter) -> Unit,
    onStartSpeedTest: () -> Unit,
    onCancelSpeedTest: () -> Unit,
    onDeleteSpeedTestResult: (Long) -> Unit
) {
    var showSpeedTestWarningDialog by remember { mutableStateOf(false) }
    val dateFmt = remember { SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("analytics_screen_list")
    ) {
        // 1. Filter Bar (Time Range, Operator, SIM, Session)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.BarChart, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.analytics_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AnalyticsTimeRange.entries.forEach { range ->
                            FilterChip(
                                selected = filter.timeRange == range,
                                onClick = { onUpdateFilter(filter.copy(timeRange = range)) },
                                label = { Text(range.label) },
                                modifier = Modifier.testTag("analytics_range_${range.name.lowercase()}")
                            )
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = filter.operatorMnc == null,
                            onClick = { onUpdateFilter(filter.copy(operatorMnc = null)) },
                            label = { Text("All Operators") }
                        )
                        FilterChip(
                            selected = filter.operatorMnc == "01",
                            onClick = { onUpdateFilter(filter.copy(operatorMnc = if (filter.operatorMnc == "01") null else "01")) },
                            label = { Text("A1") }
                        )
                        FilterChip(
                            selected = filter.operatorMnc == "03",
                            onClick = { onUpdateFilter(filter.copy(operatorMnc = if (filter.operatorMnc == "03") null else "03")) },
                            label = { Text("Vivacom") }
                        )
                        FilterChip(
                            selected = filter.operatorMnc == "05",
                            onClick = { onUpdateFilter(filter.copy(operatorMnc = if (filter.operatorMnc == "05") null else "05")) },
                            label = { Text("Yettel") }
                        )
                    }

                    if (activeSubscriptions.size > 1) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = filter.subscriptionId == null,
                                onClick = { onUpdateFilter(filter.copy(subscriptionId = null)) },
                                label = { Text("All SIMs") }
                            )
                            activeSubscriptions.forEach { sim ->
                                FilterChip(
                                    selected = filter.subscriptionId == sim.subscriptionId,
                                    onClick = {
                                        onUpdateFilter(
                                            filter.copy(
                                                subscriptionId = if (filter.subscriptionId == sim.subscriptionId) null else sim.subscriptionId
                                            )
                                        )
                                    },
                                    label = { Text("SIM ${sim.simSlotIndex + 1} (${sim.operator.shortName})") }
                                )
                            }
                        }
                    }

                    if (sessions.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = filter.sessionId == null,
                                onClick = { onUpdateFilter(filter.copy(sessionId = null)) },
                                label = { Text("All Sessions") }
                            )
                            sessions.take(4).forEach { sess ->
                                FilterChip(
                                    selected = filter.sessionId == sess.sessionId,
                                    onClick = {
                                        onUpdateFilter(
                                            filter.copy(
                                                sessionId = if (filter.sessionId == sess.sessionId) null else sess.sessionId
                                            )
                                        )
                                    },
                                    label = { Text(sess.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. KPI Telemetry Summary Grid
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "TIME-WEIGHTED RF SUMMARY",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryMetricCell(
                            label = "Monitored Time",
                            value = formatDurationShort(summary.totalMonitoredDurationMillis),
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMetricCell(
                            label = "Unique Cells / Sites",
                            value = "${summary.uniqueCellsCount} / ${summary.uniqueStationsCount}",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryMetricCell(
                            label = "Cell Changes / Tower HO",
                            value = "${summary.servingCellChangesCount} / ${summary.physicalTowerHandoversCount}",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMetricCell(
                            label = "Avg Signal (Weighted)",
                            value = summary.avgSignalDbm?.let { String.format(Locale.US, "%.1f dBm", it) } ?: "Unavailable",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryMetricCell(
                            label = "Strongest / Weakest",
                            value = if (summary.strongestSignalDbm != null && summary.weakestSignalDbm != null) {
                                "${summary.strongestSignalDbm} / ${summary.weakestSignalDbm} dBm"
                            } else {
                                "Unavailable"
                            },
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMetricCell(
                            label = "Route Distance",
                            value = formatDistanceWithUnit(summary.recordedDistanceMeters, preferences.distanceUnit),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryMetricCell(
                            label = "No-Service Time",
                            value = formatDurationShort(summary.noServiceDurationMillis),
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMetricCell(
                            label = "Unresolved Cells",
                            value = summary.unknownCellsCount.toString(),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 3. Technology Usage Distribution (Time-Weighted)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "NETWORK TECHNOLOGY USAGE",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (summary.techUsage.isEmpty()) {
                        Text(
                            text = "No recorded observations in the selected filter window.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        summary.techUsage.forEach { stat ->
                            val barColor = parseHexColorSafe(stat.hexColor, TelemetryCyan)
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${stat.techLabel} (${stat.eventCount})",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${String.format(Locale.US, "%.1f", stat.percentage)}% • ${formatDurationShort(stat.durationMillis)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth((stat.percentage / 100f).coerceIn(0.02f, 1f))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(barColor)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Frequency Band Usage Distribution
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "FREQUENCY BAND DISTRIBUTION",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (summary.bandUsage.isEmpty()) {
                        Text(
                            text = "No decoded EARFCN/NR-ARFCN band measurements in this range.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        summary.bandUsage.forEach { band ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = band.bandLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${String.format(Locale.US, "%.1f", band.percentage)}% • ${
                                            band.avgSignalDbm?.let { String.format(Locale.US, "%.0f dBm", it) } ?: "N/A"
                                        }",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(7.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth((band.percentage / 100f).coerceIn(0.02f, 1f))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(TelemetryIndigo)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Top Connected Cells & Top Physical Stations
        if (summary.topCells.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "MOST CONNECTED CELLS",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        summary.topCells.take(5).forEach { cell ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cell.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = cell.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = formatDurationShort(cell.totalDurationMillis),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "${cell.connectionCount}x • ${cell.avgSignalDbm?.let { String.format(Locale.US, "%.0f dBm", it) } ?: "N/A"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }

        if (summary.topStations.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "MOST VISITED BASE STATIONS",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        summary.topStations.take(5).forEach { st ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    OperatorBadge(
                                        operator = st.operator,
                                        mcc = st.operator.mcc,
                                        mnc = st.operator.mnc
                                    )
                                    Column {
                                        Text(
                                            text = st.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = st.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Text(
                                    text = formatDurationShort(st.totalDurationMillis),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }

        // 6. Integrated Manual Speed Test Card (Section 14)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.analytics_speed_test_title),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        TransportVerificationBadge(
                            transport = speedTestUiState.activeTransport,
                            isCellularVerified = speedTestUiState.isCellularVerified
                        )
                    }

                    Text(
                        text = "Manual only (never runs in background). Active internet transport is checked via Android ConnectivityManager so Wi-Fi speeds are never attributed to a cellular base station.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (speedTestUiState.isRunning || speedTestUiState.phase != SpeedTestPhase.IDLE) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = speedTestUiState.phase.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (speedTestUiState.isRunning) {
                                LinearProgressIndicator(
                                    progress = { speedTestUiState.progressFraction.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    speedTestUiState.warningMessage?.let { warn ->
                        Surface(
                            color = SignalFair.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, SignalFair),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp)
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = SignalFair, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = warn, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryMetricCell(
                            label = "Download",
                            value = speedTestUiState.liveDownloadMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMetricCell(
                            label = "Upload",
                            value = speedTestUiState.liveUploadMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TelemetryMetricCell(
                            label = "Latency (RTT)",
                            value = speedTestUiState.liveLatencyMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMetricCell(
                            label = "Jitter",
                            value = speedTestUiState.liveJitterMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (speedTestUiState.isRunning) {
                            OutlinedButton(
                                onClick = onCancelSpeedTest,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("btn_cancel_speed_test")
                            ) {
                                Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.speed_test_cancel))
                            }
                        } else {
                            Button(
                                onClick = { showSpeedTestWarningDialog = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("btn_run_speed_test")
                            ) {
                                Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.speed_test_start))
                            }
                        }
                    }

                    if (speedTestHistory.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = "RECENT SPEED TESTS (${speedTestHistory.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        speedTestHistory.take(8).forEach { test ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "↓ ${test.downloadMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "—"} / ↑ ${test.uploadMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "—"} Mbps • ${test.latencyMs?.let { String.format(Locale.US, "%.0f ms", it) } ?: "—"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = JetBrainsMonoFontFamily
                                    )
                                    val meta = buildString {
                                        append(dateFmt.format(Date(test.timestampMillis)))
                                        append(" • ")
                                        if (test.isCellularVerified) {
                                            append("${test.operatorName ?: "Cellular"} ${test.networkTechnology ?: ""} ${test.bandLabel ?: ""}")
                                            test.signalDbm?.let { append(" ($it dBm)") }
                                        } else {
                                            append("${test.activeTransport} (Not Tower-Attributed)")
                                        }
                                        if (test.cellChangedDuringTest) {
                                            append(" • Cell Changed Mid-Test")
                                        }
                                    }
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (test.cellChangedDuringTest) SignalFair else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { onDeleteSpeedTestResult(test.testId) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete speed test", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSpeedTestWarningDialog) {
        AlertDialog(
            onDismissRequest = { showSpeedTestWarningDialog = false },
            title = { Text(stringResource(R.string.speed_test_warning_title)) },
            text = { Text(stringResource(R.string.speed_test_warning_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showSpeedTestWarningDialog = false
                        onStartSpeedTest()
                    },
                    modifier = Modifier.testTag("btn_confirm_speed_test")
                ) {
                    Text(stringResource(R.string.speed_test_start))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSpeedTestWarningDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun TransportVerificationBadge(
    transport: ActiveNetworkTransport,
    isCellularVerified: Boolean
) {
    val (color, icon, label) = when {
        isCellularVerified -> Triple(SignalExcellent, Icons.Default.CellTower, "Cellular")
        transport == ActiveNetworkTransport.WIFI -> Triple(SignalFair, Icons.Default.Wifi, "Wi-Fi")
        transport == ActiveNetworkTransport.NONE -> Triple(SignalPoor, Icons.Default.Warning, "Offline")
        else -> Triple(TelemetryCyan, Icons.Default.Speed, transport.label)
    }
    Surface(
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color),
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}

private fun parseHexColorSafe(hex: String, fallback: Color): Color {
    return try {
        Color(android.graphics.Color.parseColor(hex))
    } catch (_: Throwable) {
        fallback
    }
}
