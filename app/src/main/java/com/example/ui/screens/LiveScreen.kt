package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.preferences.UserPreferencesState
import com.example.model.CellularSnapshot
import com.example.model.LiveCellMeasurement
import com.example.model.LocationConfidence
import com.example.model.NeighborCellMeasurement
import com.example.model.NeighborSortOption
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.SignalGraphPoint
import com.example.model.SimSubscriptionInfo
import com.example.model.UserGpsState
import com.example.service.BackgroundServiceTelemetryState
import com.example.ui.components.ConfidenceBadge
import com.example.ui.components.OperatorBadge
import com.example.ui.components.SignalGraphCard
import com.example.ui.components.SignalStrengthBarIndicator
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.ui.theme.TelemetryIndigo

@Composable
fun LiveScreen(
    snapshot: CellularSnapshot?,
    secondarySimSnapshot: CellularSnapshot?,
    activeSubscriptions: List<SimSubscriptionInfo>,
    signalGraphHistory: List<SignalGraphPoint>,
    userGps: UserGpsState?,
    resolvedTower: ResolvedTowerMatch?,
    resolvedNeighbors: List<NeighborCellMeasurement>,
    estimatedTowers: List<EstimatedTowerLocationEntity>,
    backgroundServiceState: BackgroundServiceTelemetryState,
    preferences: UserPreferencesState,
    onSelectSubscription: (Int) -> Unit,
    onToggleBackgroundService: (Boolean) -> Unit,
    onStartFreshSession: () -> Unit,
    onForceRefresh: () -> Unit,
    onViewTowerOnMap: (Double, Double) -> Unit,
    onLookupCellOnline: () -> Unit
) {
    val primaryCell = snapshot?.primaryServingCell
    val secondaryNr = snapshot?.secondaryNrCell

    var expandNetworkInfo by remember { mutableStateOf(true) }
    var expandCellIdentity by remember { mutableStateOf(true) }
    var expandRadioFreq by remember { mutableStateOf(true) }
    var expandSignalTiming by remember { mutableStateOf(true) }
    var neighborSort by remember { mutableStateOf(NeighborSortOption.SIGNAL_DESC) }
    var inspectedNeighbor by remember { mutableStateOf<NeighborCellMeasurement?>(null) }

    val sortedNeighbors = remember(resolvedNeighbors, neighborSort) {
        when (neighborSort) {
            NeighborSortOption.SIGNAL_DESC -> resolvedNeighbors.sortedByDescending { it.signalDbm ?: -200 }
            NeighborSortOption.RAT -> resolvedNeighbors.sortedBy { it.rat.generation }
            NeighborSortOption.FREQUENCY -> resolvedNeighbors.sortedBy { it.downlinkFreqMhz ?: Double.MAX_VALUE }
            NeighborSortOption.OPERATOR -> resolvedNeighbors.sortedBy { it.operator.displayName }
        }
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("live_diagnostics_list")
    ) {
        // 1. Background Service & Session Control Card
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (backgroundServiceState.isRunning) SignalExcellent else MaterialTheme.colorScheme.outline
                )
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (backgroundServiceState.isRunning) "Foreground Monitor ACTIVE" else "Live Foreground Monitoring",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (backgroundServiceState.isRunning) SignalExcellent else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (backgroundServiceState.isRunning) {
                                    "Session #${backgroundServiceState.activeSessionId ?: "-"} • ${backgroundServiceState.signalUpdatesCount} updates • ${backgroundServiceState.handoversCapturedCount} handovers"
                                } else {
                                    "Active while app is open. Start BG Service to record when screen is off."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { onToggleBackgroundService(!backgroundServiceState.isRunning) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (backgroundServiceState.isRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.testTag("btn_live_toggle_service")
                        ) {
                            Icon(
                                imageVector = if (backgroundServiceState.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (backgroundServiceState.isRunning) "Stop" else "Start BG")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onForceRefresh, modifier = Modifier.testTag("btn_live_force_poll")) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Poll Modem")
                        }
                        OutlinedButton(onClick = onStartFreshSession, modifier = Modifier.testTag("btn_live_new_session")) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("New Session")
                        }
                    }
                }
            }
        }

        // 2. Dual SIM Subscription Selector (when 2+ SIMs detected)
        if (activeSubscriptions.isNotEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.SimCard, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "SIM SUBSCRIPTIONS (${activeSubscriptions.size} Active • No IMSI/ICCID/Number Collected)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            FilterChip(
                                selected = preferences.selectedSubscriptionId <= 0,
                                onClick = { onSelectSubscription(-1) },
                                label = { Text("Auto (Default Data SIM)") }
                            )
                            activeSubscriptions.forEach { sim ->
                                val label = buildString {
                                    append("SIM ${sim.simSlotIndex + 1}: ${sim.operator.shortName} (${sim.mcc}-${sim.mnc})")
                                    if (sim.isEmbeddedEsim) append(" eSIM")
                                    if (sim.isDefaultData) append(" ★")
                                }
                                FilterChip(
                                    selected = preferences.selectedSubscriptionId == sim.subscriptionId,
                                    onClick = { onSelectSubscription(sim.subscriptionId) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        if (secondarySimSnapshot?.primaryServingCell != null) {
                            val sec = secondarySimSnapshot.primaryServingCell
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Secondary SIM: ${sec.operator.shortName} • ${secondarySimSnapshot.effectiveTechnology.generation} • CID ${sec.cellId ?: "N/A"} • ${sec.signalDbm?.let { "$it dBm" } ?: "N/A"} • ${sec.frequencyInfo.shortBandCode}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 3. Primary Serving Cell Summary Header
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    primaryCell?.operator?.primaryColor?.copy(alpha = 0.7f) ?: MaterialTheme.colorScheme.outline
                )
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    if (primaryCell == null) {
                        Text("Waiting for Active Serving Cell...", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Status: ${snapshot?.serviceStateSummary ?: "Unavailable"} • Transport: ${snapshot?.internetState?.activeTransport?.label ?: "Offline"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OperatorBadge(primaryCell.operator, primaryCell.mcc, primaryCell.mnc)
                                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                                    Text(
                                        text = snapshot.effectiveTechnology.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            SignalStrengthBarIndicator(primaryCell.signalDbm, primaryCell.signalLevelBars)
                        }

                        if (!snapshot.displayOverrideNote.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                color = if (snapshot.is5gIconWithoutNrCellInfo) SignalFair.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = snapshot.displayOverrideNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Expandable Section A: Network & Connectivity
                        ExpandableDiagnosticSection(
                            title = "NETWORK & REGISTRATION",
                            expanded = expandNetworkInfo,
                            onToggle = { expandNetworkInfo = !expandNetworkInfo }
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("Service State", snapshot.serviceStateSummary, modifier = Modifier.weight(1f))
                                TelemetryMetricCell("Data State", snapshot.dataConnectionStateLabel, modifier = Modifier.weight(1f))
                                TelemetryMetricCell("Roaming", if (snapshot.isRoaming) "Yes" else "No", modifier = Modifier.weight(0.75f))
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("Internet Transport", snapshot.internetState.activeTransport.label, modifier = Modifier.weight(1.1f))
                                TelemetryMetricCell("Carrier Aggregation", snapshot.carrierAggregationStatus, modifier = Modifier.weight(1.3f))
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Expandable Section B: Cellular Identity
                        ExpandableDiagnosticSection(
                            title = "CELLULAR IDENTITY",
                            expanded = expandCellIdentity,
                            onToggle = { expandCellIdentity = !expandCellIdentity }
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("Cell ID (ECI/NCI)", primaryCell.cellId?.toString() ?: "Unavailable", modifier = Modifier.weight(1.2f))
                                TelemetryMetricCell("TAC / LAC", primaryCell.tacOrLac?.toString() ?: "Unavailable", modifier = Modifier.weight(0.9f))
                                TelemetryMetricCell("PCI / PSC", primaryCell.pciOrPscOrBsic?.toString() ?: "Unavailable", modifier = Modifier.weight(0.8f))
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell(
                                    label = if (primaryCell.derivedGnodebId != null) "gNodeB (${primaryCell.gnodebBitLengthUsed}b)" else "eNodeB / RNC",
                                    value = (primaryCell.derivedGnodebId ?: primaryCell.derivedEnodebId)?.toString() ?: "Unavailable",
                                    modifier = Modifier.weight(1f)
                                )
                                TelemetryMetricCell("Sector ID", primaryCell.sectorId?.toString() ?: "Unavailable", modifier = Modifier.weight(0.8f))
                                TelemetryMetricCell("Status", primaryCell.connectionStatusLabel, modifier = Modifier.weight(1.1f))
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Expandable Section C: Radio Frequency (DL/UL/Duplex/FR)
                        ExpandableDiagnosticSection(
                            title = "RADIO FREQUENCY & SPECTRUM",
                            expanded = expandRadioFreq,
                            onToggle = { expandRadioFreq = !expandRadioFreq }
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("Band", primaryCell.frequencyInfo.bandName, modifier = Modifier.weight(1.25f))
                                TelemetryMetricCell(primaryCell.frequencyInfo.arfcnType, primaryCell.arfcn?.toString() ?: "Unavailable", modifier = Modifier.weight(0.9f))
                                TelemetryMetricCell("Bandwidth", primaryCell.frequencyInfo.formattedBandwidth, modifier = Modifier.weight(0.85f))
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("Downlink (DL)", primaryCell.frequencyInfo.formattedDownlink, modifier = Modifier.weight(1f))
                                TelemetryMetricCell("Uplink (UL)", primaryCell.frequencyInfo.formattedUplink, modifier = Modifier.weight(1f))
                                TelemetryMetricCell("Duplex / Range", "${primaryCell.frequencyInfo.duplexMode} • ${primaryCell.frequencyInfo.frequencyRange.substringBefore(" ")}", modifier = Modifier.weight(1.1f))
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Expandable Section D: Signal Quality, Timing & Measurement Age
                        ExpandableDiagnosticSection(
                            title = "SIGNAL QUALITY & TIMING",
                            expanded = expandSignalTiming,
                            onToggle = { expandSignalTiming = !expandSignalTiming }
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("RSRP", primaryCell.rsrp?.toString() ?: "Unavailable", "dBm", primaryCell.signalQualityColor, Modifier.weight(1f))
                                TelemetryMetricCell("RSRQ", primaryCell.rsrq?.toString() ?: "Unavailable", "dB", modifier = Modifier.weight(1f))
                                TelemetryMetricCell("SINR", primaryCell.sinr?.toString() ?: "Unavailable", "dB", modifier = Modifier.weight(1f))
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("RSSI", primaryCell.rssi?.toString() ?: "Unavailable", "dBm", modifier = Modifier.weight(1f))
                                TelemetryMetricCell("CQI", primaryCell.cqi?.toString() ?: "Unavailable", modifier = Modifier.weight(0.75f))
                                val taMeters = RfSpectrumCalculator.lteTimingAdvanceToMeters(primaryCell.timingAdvance)
                                TelemetryMetricCell(
                                    label = "Timing Adv",
                                    value = primaryCell.timingAdvance?.let { "$it${taMeters?.let { m -> " (~${m}m)" } ?: ""}" } ?: "Unavailable",
                                    modifier = Modifier.weight(1.25f)
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                TelemetryMetricCell("ASU / Bars", "${primaryCell.asuLevel} / ${primaryCell.signalLevelBars}/4", modifier = Modifier.weight(1f))
                                TelemetryMetricCell(
                                    label = "Sample Age",
                                    value = primaryCell.measurementAgeMillis?.let { "${it} ms" } ?: "Unavailable",
                                    modifier = Modifier.weight(1f)
                                )
                                TelemetryMetricCell("API Source", primaryCell.measurementSource, modifier = Modifier.weight(1.1f))
                            }
                        }
                    }
                }
            }
        }

        // 4. Secondary 5G NR Carrier Card (when in 5G NSA EN-DC)
        if (secondaryNr != null) {
            item {
                SecondaryNrDiagnosticCard(secondaryNr)
            }
        }

        // 5. Real-Time Signal Graph (Section 10)
        item {
            SignalGraphCard(points = signalGraphHistory)
        }

        // 6. Resolved Physical Tower & GPS Card
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("TOWER LOCATION & GPS POSITION", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(8.dp))
                    if (resolvedTower != null) {
                        ConfidenceBadge(resolvedTower.confidence, resolvedTower.dataSource, resolvedTower.isDemoPreview)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = resolvedTower.address ?: resolvedTower.stationId,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            TelemetryMetricCell("Station ID", resolvedTower.stationId, modifier = Modifier.weight(1.2f))
                            TelemetryMetricCell(
                                "Distance",
                                RfSpectrumCalculator.formatDistance(resolvedTower.distanceFromUserMeters, preferences.distanceUnit),
                                highlightColor = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(0.9f)
                            )
                            TelemetryMetricCell("Accuracy", "±${resolvedTower.uncertaintyRadiusMeters}m", modifier = Modifier.weight(0.8f))
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onViewTowerOnMap(resolvedTower.latitude, resolvedTower.longitude) },
                            modifier = Modifier.testTag("btn_live_view_tower_map")
                        ) {
                            Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("View Connected Tower on Map")
                        }
                    } else {
                        ConfidenceBadge(LocationConfidence.UNRESOLVED)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Current cell is not matched in local tower tables. Collecting spatially distinct GPS + RF samples for estimation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = onLookupCellOnline) {
                            Text("Query OpenCelliD API (Single Cell)")
                        }
                    }

                    if (userGps != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Device GPS: ${String.format("%.5f, %.5f", userGps.latitude, userGps.longitude)} • ±${userGps.accuracyMeters.toInt()}m" +
                                (userGps.speedMetersPerSec?.let { " • ${String.format("%.1f", it * 3.6)} km/h" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 7. Dedicated Sortable Neighboring Cells Section (Section 11)
        item {
            Column {
                Text(
                    text = "DETECTED NEIGHBORING CELLS (${sortedNeighbors.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    NeighborSortOption.entries.forEach { opt ->
                        FilterChip(
                            selected = neighborSort == opt,
                            onClick = { neighborSort = opt },
                            label = { Text(opt.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }
        }

        if (sortedNeighbors.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No neighboring cells currently exposed by Android TelephonyManager.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        } else {
            items(sortedNeighbors) { neighbor ->
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { inspectedNeighbor = neighbor }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(11.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${neighbor.rat.generation} • PCI/PSC ${neighbor.pciOrPsc ?: "N/A"} • ${neighbor.bandLabel}",
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = JetBrainsMonoFontFamily
                            )
                            Text(
                                text = "${neighbor.operator.shortName} • ARFCN ${neighbor.arfcn ?: "N/A"} • CID ${neighbor.cellId ?: "Masked"}" +
                                    (neighbor.resolvedDistanceMeters?.let { " • ${RfSpectrumCalculator.formatDistance(it, preferences.distanceUnit)}" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = neighbor.signalDbm?.let { "$it dBm" } ?: "N/A",
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                color = RfSpectrumCalculator.signalColorFor(neighbor.rat, neighbor.signalDbm)
                            )
                            if (neighbor.rsrq != null) {
                                Text(
                                    text = "RSRQ ${neighbor.rsrq} dB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    // Neighbor Cell Detail Dialog
    inspectedNeighbor?.let { n ->
        AlertDialog(
            onDismissRequest = { inspectedNeighbor = null },
            title = { Text("Neighbor Cell • ${n.rat.label}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Operator: ${n.operatorName} (${n.mcc}-${n.mnc})")
                    Text("PCI / PSC / BSIC: ${n.pciOrPsc ?: "Unavailable"}")
                    Text("Cell ID: ${n.cellId ?: "Unavailable (masked by modem)"}")
                    Text("TAC / LAC: ${n.tacOrLac ?: "Unavailable"}")
                    Text("Band: ${n.bandLabel} (ARFCN ${n.arfcn ?: "N/A"})")
                    Text("Downlink: ${n.downlinkFreqMhz?.let { String.format("%.1f MHz", it) } ?: "Unavailable"}")
                    Text("Signal: ${n.signalDbm?.let { "$it dBm" } ?: "Unavailable"} • RSRQ: ${n.rsrq?.let { "$it dB" } ?: "Unavailable"}")
                    if (n.resolvedStationId != null) {
                        Text("Matched Local DB Station: ${n.resolvedStationId}")
                    }
                }
            },
            confirmButton = {
                if (n.resolvedLatitude != null && n.resolvedLongitude != null) {
                    TextButton(onClick = {
                        onViewTowerOnMap(n.resolvedLatitude, n.resolvedLongitude)
                        inspectedNeighbor = null
                    }) {
                        Text("View on Map")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { inspectedNeighbor = null }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun ExpandableDiagnosticSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 4.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.padding(top = 4.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun SecondaryNrDiagnosticCard(nr: LiveCellMeasurement) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, TelemetryIndigo.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "5G NR SECONDARY CARRIER (EN-DC NSA)",
                    style = MaterialTheme.typography.labelLarge,
                    color = TelemetryIndigo
                )
                SignalStrengthBarIndicator(nr.signalDbm, nr.signalLevelBars)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricCell("NR Band", nr.frequencyInfo.bandName, modifier = Modifier.weight(1.2f))
                TelemetryMetricCell("NR-ARFCN", nr.arfcn?.toString() ?: "Unavailable", modifier = Modifier.weight(0.9f))
                TelemetryMetricCell("PCI", nr.pciOrPscOrBsic?.toString() ?: "Unavailable", modifier = Modifier.weight(0.75f))
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricCell("SS-RSRP", nr.rsrp?.toString() ?: "Unavailable", "dBm", modifier = Modifier.weight(1f))
                TelemetryMetricCell("SS-RSRQ", nr.rsrq?.toString() ?: "Unavailable", "dB", modifier = Modifier.weight(1f))
                TelemetryMetricCell("SS-SINR", nr.sinr?.toString() ?: "Unavailable", "dB", modifier = Modifier.weight(1f))
            }
            if (nr.csiRsrp != null || nr.csiSinr != null || nr.cellId != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    TelemetryMetricCell("NCI", nr.cellId?.toString() ?: "Unavailable", modifier = Modifier.weight(1.2f))
                    TelemetryMetricCell("CSI-RSRP", nr.csiRsrp?.toString() ?: "Unavailable", "dBm", modifier = Modifier.weight(0.9f))
                    TelemetryMetricCell("CSI-SINR", nr.csiSinr?.toString() ?: "Unavailable", "dB", modifier = Modifier.weight(0.9f))
                }
            }
        }
    }
}
