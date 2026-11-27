package com.example.ui.screens

import android.os.Bundle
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
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.RoutePointEntity
import com.example.data.local.SignalMeasurementEntity
import com.example.data.preferences.UserPreferencesState
import com.example.model.BulgarianOperator
import com.example.model.CellularSnapshot
import com.example.model.HeatmapMetric
import com.example.model.LocationConfidence
import com.example.model.MapFilterState
import com.example.model.MapLayerConfig
import com.example.model.NeighborCellMeasurement
import com.example.model.RadioAccessTech
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.RouteColorMode
import com.example.model.UserGpsState
import com.example.ui.components.ConfidenceBadge
import com.example.ui.components.OperatorBadge
import com.example.ui.components.SignalStrengthBarIndicator
import com.example.ui.components.TelemetryMetricCell
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.ui.theme.SignalGood
import com.example.ui.theme.SignalPoor
import com.example.viewmodel.MapSectorWedgeItem
import com.example.viewmodel.MapTowerMarkerItem
import com.example.viewmodel.SelectedTowerInspection
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MapScreen(
    snapshot: CellularSnapshot?,
    userGps: UserGpsState?,
    resolvedTower: ResolvedTowerMatch?,
    resolvedSecondaryNrTower: ResolvedTowerMatch?,
    resolvedNeighbors: List<NeighborCellMeasurement>,
    visibleMarkers: List<MapTowerMarkerItem>,
    visibleSectorWedges: List<MapSectorWedgeItem>,
    visibleHeatmapMeasurements: List<SignalMeasurementEntity>,
    visibleRoutePoints: List<RoutePointEntity>,
    estimatedTowers: List<EstimatedTowerLocationEntity>,
    selectedInspection: SelectedTowerInspection?,
    selectedHandoverEvent: ConnectionEventEntity?,
    preferences: UserPreferencesState,
    mapFilterState: MapFilterState,
    isFollowGpsEnabled: Boolean,
    isDarkTheme: Boolean,
    cameraFocusTarget: Pair<Double, Double>?,
    onConsumeCameraFocus: () -> Unit,
    onViewportChanged: (minLat: Double, maxLat: Double, minLon: Double, maxLon: Double, zoom: Double) -> Unit,
    onSelectTowerById: (String) -> Unit,
    onDismissTowerSheet: () -> Unit,
    onSelectHandoverById: (Long) -> Unit,
    onDismissHandoverSheet: () -> Unit,
    onSetFollowGps: (Boolean) -> Unit,
    onUpdateMapLayers: (MapLayerConfig) -> Unit,
    onUpdateMapFilters: (MapFilterState) -> Unit,
    onToggleRouteRecording: (Boolean) -> Unit,
    onConfirmUnknownCellToStation: (EstimatedTowerLocationEntity, String) -> Unit,
    onLookupServingCellOnline: () -> Unit,
    onNavigateToSettingsImport: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val appContext = context.applicationContext
    remember(appContext) { MapLibre.getInstance(appContext) }

    val mapView = remember {
        MapView(context).apply { onCreate(Bundle()) }
    }

    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var activeStyleUrl by remember { mutableStateOf<String?>(null) }
    var isStyleReady by remember { mutableStateOf(false) }
    var showLayersAndFiltersSheet by remember { mutableStateOf(false) }

    val targetStyleUrl = preferences.resolveMapStyleUrl(isDarkTheme)

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(mapInstance, targetStyleUrl) {
        val map = mapInstance ?: return@LaunchedEffect
        if (activeStyleUrl != targetStyleUrl) {
            isStyleReady = false
            activeStyleUrl = targetStyleUrl
            map.setStyle(Style.Builder().fromUri(targetStyleUrl)) { style ->
                setupPhase2MapSourcesAndLayers(style)
                isStyleReady = true
            }
        }
    }

    LaunchedEffect(
        isStyleReady,
        visibleMarkers,
        visibleSectorWedges,
        visibleHeatmapMeasurements,
        visibleRoutePoints,
        resolvedNeighbors,
        userGps,
        resolvedTower,
        resolvedSecondaryNrTower,
        preferences.mapLayers,
        mapFilterState
    ) {
        val style = mapInstance?.style ?: return@LaunchedEffect
        if (isStyleReady && style.isFullyLoaded) {
            updatePhase2MapGeoJson(
                style = style,
                markers = visibleMarkers,
                sectorWedges = visibleSectorWedges,
                heatmapMeasurements = visibleHeatmapMeasurements,
                heatmapMetric = mapFilterState.heatmapMetric,
                showHeatmap = preferences.mapLayers.showSignalHeatmap,
                showCoverageAreas = preferences.mapLayers.showCoverageAreas,
                routePoints = visibleRoutePoints,
                routeColorMode = mapFilterState.routeColorMode,
                showRoutes = preferences.mapLayers.showRecordedRoutes,
                resolvedNeighbors = resolvedNeighbors,
                showNeighbors = preferences.mapLayers.showNeighboringCells,
                userGps = userGps,
                resolvedPrimaryTower = resolvedTower,
                resolvedSecondaryNrTower = resolvedSecondaryNrTower,
                showServingLines = preferences.mapLayers.showServingCellsAndLines,
                showVisitedRing = preferences.mapLayers.showPreviouslyConnectedCells
            )
        }
    }

    // Follow-GPS camera tracking when enabled
    LaunchedEffect(mapInstance, userGps, isFollowGpsEnabled) {
        val map = mapInstance ?: return@LaunchedEffect
        val gps = userGps ?: return@LaunchedEffect
        if (isFollowGpsEnabled && gps.latitude in 41.0..44.5 && gps.longitude in 22.0..29.0) {
            val currentZoom = map.cameraPosition.zoom
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(
                    LatLng(gps.latitude, gps.longitude),
                    if (currentZoom < 12.5) 13.8 else currentZoom
                ),
                650
            )
        }
    }

    LaunchedEffect(mapInstance, cameraFocusTarget) {
        val map = mapInstance ?: return@LaunchedEffect
        val target = cameraFocusTarget ?: return@LaunchedEffect
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(LatLng(target.first, target.second), 14.8),
            850
        )
        onConsumeCameraFocus()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                mapView.apply {
                    getMapAsync { map ->
                        mapInstance = map
                        map.uiSettings.isCompassEnabled = true
                        map.uiSettings.isAttributionEnabled = true
                        map.uiSettings.isLogoEnabled = false

                        map.cameraPosition = CameraPosition.Builder()
                            .target(LatLng(42.7339, 25.4858))
                            .zoom(6.6)
                            .build()

                        map.addOnCameraMoveStartedListener { reason ->
                            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                                onSetFollowGps(false)
                            }
                        }

                        map.addOnCameraIdleListener {
                            val bounds = map.projection.visibleRegion.latLngBounds
                            onViewportChanged(
                                bounds.latitudeSouth,
                                bounds.latitudeNorth,
                                bounds.longitudeWest,
                                bounds.longitudeEast,
                                map.cameraPosition.zoom
                            )
                        }

                        map.addOnMapClickListener { clickLatLng ->
                            val pt = map.projection.toScreenLocation(clickLatLng)

                            // 1. Check clickable Handover Markers first
                            val hoFeatures = map.queryRenderedFeatures(pt, LAYER_HANDOVER_MARKERS)
                            val hoId = hoFeatures.firstOrNull()?.getNumberProperty("eventId")?.toLong()
                            if (hoId != null && hoId > 0L) {
                                onSelectHandoverById(hoId)
                                return@addOnMapClickListener true
                            }

                            // 2. Check Tower or Neighbor markers
                            val features = map.queryRenderedFeatures(
                                pt,
                                LAYER_UNCLUSTERED_TOWERS,
                                LAYER_SERVING_HALO,
                                LAYER_NEIGHBORS_CIRCLES
                            )
                            val clickedStationId = features.firstOrNull()?.getStringProperty("stationId")
                            if (!clickedStationId.isNullOrBlank()) {
                                onSelectTowerById(clickedStationId)
                                return@addOnMapClickListener true
                            }

                            // 3. Zoom into cluster
                            val clusters = map.queryRenderedFeatures(pt, LAYER_CLUSTER_CIRCLES)
                            if (clusters.isNotEmpty()) {
                                map.animateCamera(
                                    CameraUpdateFactory.newLatLngZoom(
                                        clickLatLng,
                                        (map.cameraPosition.zoom + 2.2).coerceAtMost(16.0)
                                    ),
                                    450
                                )
                                return@addOnMapClickListener true
                            }
                            false
                        }
                    }
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("maplibre_interactive_view")
        )

        // Top Overlay: Operator Filter Bar + Route Record Chip + Layers/Filters Sheet Button
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.93f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        OperatorPill(BulgarianOperator.A1, mapFilterState.showA1) {
                            onUpdateMapFilters(mapFilterState.copy(showA1 = !mapFilterState.showA1))
                        }
                        OperatorPill(BulgarianOperator.VIVACOM, mapFilterState.showVivacom) {
                            onUpdateMapFilters(mapFilterState.copy(showVivacom = !mapFilterState.showVivacom))
                        }
                        OperatorPill(BulgarianOperator.YETTEL, mapFilterState.showYettel) {
                            onUpdateMapFilters(mapFilterState.copy(showYettel = !mapFilterState.showYettel))
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Quick GPS Route Recording toggle
                    Surface(
                        onClick = { onToggleRouteRecording(!preferences.routeRecordingEnabled) },
                        color = if (preferences.routeRecordingEnabled) {
                            SignalExcellent.copy(alpha = 0.22f)
                        } else {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.93f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (preferences.routeRecordingEnabled) SignalExcellent else MaterialTheme.colorScheme.outline
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("map_route_record_toggle")
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Default.Route,
                                contentDescription = "Toggle GPS Route Recording",
                                tint = if (preferences.routeRecordingEnabled) SignalExcellent else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Layers & Filters Sheet Button
                    Surface(
                        onClick = { showLayersAndFiltersSheet = true },
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.93f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("map_layers_toggle_button")
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Default.Layers,
                                contentDescription = "Map Layers & Filters",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // On-screen Heatmap Legend when Signal Heatmap or Coverage Areas is active
            if (preferences.mapLayers.showSignalHeatmap || preferences.mapLayers.showCoverageAreas) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.93f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(
                            text = "Real-Data ${mapFilterState.heatmapMetric.label} (${visibleHeatmapMeasurements.size} pts)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LegendItem("≥-80", SignalExcellent)
                            LegendItem("-90", SignalGood)
                            LegendItem("-100", Color(0xFFEAB308))
                            LegendItem("-110", SignalFair)
                            LegendItem("<-110", SignalPoor)
                        }
                    }
                }
            }

            // Empty DB guidance card
            if (visibleMarkers.isEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "No Towers in Current Viewport",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Import OpenCelliD (MCC 284) or CRC/NCPHA files in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        OutlinedButton(
                            onClick = onNavigateToSettingsImport,
                            modifier = Modifier.testTag("map_import_db_button")
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Import", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        // Right-side Map Controls: Follow-GPS Toggle, Focus Serving Tower, Reset Bulgaria Bounds
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 10.dp)
        ) {
            FloatingActionButton(
                onClick = {
                    val nextFollow = !isFollowGpsEnabled
                    onSetFollowGps(nextFollow)
                    val gps = userGps
                    if (nextFollow && gps != null) {
                        mapInstance?.animateCamera(
                            CameraUpdateFactory.newLatLngZoom(LatLng(gps.latitude, gps.longitude), 14.5),
                            650
                        )
                    }
                },
                containerColor = if (isFollowGpsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                contentColor = if (isFollowGpsEnabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("fab_center_user_gps")
            ) {
                Icon(
                    imageVector = if (isFollowGpsEnabled) Icons.Default.GpsFixed else Icons.Default.GpsNotFixed,
                    contentDescription = if (isFollowGpsEnabled) "Following GPS (Tap for Free Explore)" else "Enable Follow GPS"
                )
            }

            if (resolvedTower != null) {
                FloatingActionButton(
                    onClick = {
                        onSetFollowGps(false)
                        mapInstance?.animateCamera(
                            CameraUpdateFactory.newLatLngZoom(
                                LatLng(resolvedTower.latitude, resolvedTower.longitude),
                                15.0
                            ),
                            650
                        )
                        onSelectTowerById(resolvedTower.stationId)
                    },
                    containerColor = resolvedTower.operator.primaryColor,
                    contentColor = Color.White,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("fab_center_serving_tower")
                ) {
                    Icon(Icons.Default.CellTower, contentDescription = "Focus Connected Serving Tower")
                }
            }

            FloatingActionButton(
                onClick = {
                    onSetFollowGps(false)
                    mapInstance?.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(LatLng(42.7339, 25.4858), 6.6),
                        650
                    )
                },
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("fab_reset_bulgaria_bounds")
            ) {
                Icon(Icons.Default.Public, contentDescription = "Reset Map to Bulgaria Overview")
            }
        }

        // Bottom Serving HUD Card
        CompactServingHudCard(
            snapshot = snapshot,
            resolvedTower = resolvedTower,
            preferences = preferences,
            onInspectServingTower = {
                if (resolvedTower != null) onSelectTowerById(resolvedTower.stationId)
            },
            onLookupOnline = onLookupServingCellOnline,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp)
        )
    }

    // Modal Bottom Sheet 1: All 10 Map Layers & Multi-Select Filters
    if (showLayersAndFiltersSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLayersAndFiltersSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            MapLayersAndFiltersSheet(
                layers = preferences.mapLayers,
                filters = mapFilterState,
                visibleCount = visibleMarkers.size,
                heatmapCount = visibleHeatmapMeasurements.size,
                routePointCount = visibleRoutePoints.size,
                onUpdateLayers = onUpdateMapLayers,
                onUpdateFilters = onUpdateMapFilters,
                onClose = { showLayersAndFiltersSheet = false }
            )
        }
    }

    // Modal Bottom Sheet 2: Detailed Tower & Sector Inspection + User Association
    if (selectedInspection != null) {
        ModalBottomSheet(
            onDismissRequest = onDismissTowerSheet,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            TowerInspectionSheet(
                inspection = selectedInspection,
                preferences = preferences,
                unresolvedEstimates = estimatedTowers.filter {
                    it.userConfirmedStationId == null && it.mnc == selectedInspection.marker.operator.mnc
                },
                onConfirmUnknownCell = { est ->
                    onConfirmUnknownCellToStation(est, selectedInspection.marker.stationId)
                },
                onClose = onDismissTowerSheet
            )
        }
    }

    // Modal Bottom Sheet 3: Clickable Handover Marker Details
    if (selectedHandoverEvent != null) {
        ModalBottomSheet(
            onDismissRequest = onDismissHandoverSheet,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            HandoverMarkerDetailSheet(
                event = selectedHandoverEvent,
                onClose = onDismissHandoverSheet
            )
        }
    }
}

@Composable
private fun OperatorPill(operator: BulgarianOperator, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) operator.primaryColor.copy(alpha = 0.2f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (selected) operator.lightColor else MaterialTheme.colorScheme.outline)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = operator.shortName,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LegendItem(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(modifier = Modifier.width(3.dp))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CompactServingHudCard(
    snapshot: CellularSnapshot?,
    resolvedTower: ResolvedTowerMatch?,
    preferences: UserPreferencesState,
    onInspectServingTower: () -> Unit,
    onLookupOnline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cell = snapshot?.primaryServingCell
    val nrSecondary = snapshot?.secondaryNrCell

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
        border = BorderStroke(
            1.dp,
            cell?.operator?.primaryColor?.copy(alpha = 0.65f) ?: MaterialTheme.colorScheme.outline
        ),
        modifier = modifier
            .clickable(enabled = resolvedTower != null, onClick = onInspectServingTower)
            .testTag("map_bottom_serving_hud")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (cell == null) {
                Text(
                    text = "No Active Serving Cell Telemetry",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "Grant Location & Phone permissions to monitor real cellular radio info.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OperatorBadge(cell.operator, cell.mcc, cell.mnc)
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = snapshot.effectiveTechnology.generation,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                    SignalStrengthBarIndicator(dbm = cell.signalDbm, bars = cell.signalLevelBars)
                }

                Spacer(modifier = Modifier.height(7.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    TelemetryMetricCell(
                        label = if (cell.derivedEnodebId != null) "eNodeB/Sec" else "Cell ID",
                        value = if (cell.derivedEnodebId != null) "${cell.derivedEnodebId}-${cell.sectorId ?: "?"}" else cell.cellId?.toString() ?: "Unavailable",
                        modifier = Modifier.weight(1.1f)
                    )
                    TelemetryMetricCell(
                        label = "PCI / TAC",
                        value = "${cell.pciOrPscOrBsic ?: "?"} / ${cell.tacOrLac ?: "?"}",
                        modifier = Modifier.weight(0.95f)
                    )
                    TelemetryMetricCell(
                        label = "Band",
                        value = cell.frequencyInfo.shortBandCode,
                        modifier = Modifier.weight(0.9f)
                    )
                    TelemetryMetricCell(
                        label = "Tower Dist",
                        value = RfSpectrumCalculator.formatDistance(resolvedTower?.distanceFromUserMeters, preferences.distanceUnit),
                        highlightColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(0.95f)
                    )
                }

                if (nrSecondary != null) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = "5G NR Sec: ${nrSecondary.frequencyInfo.shortBandCode} • SS-RSRP ${nrSecondary.rsrp?.let { "$it dBm" } ?: "N/A"} • SINR ${nrSecondary.sinr?.let { "$it dB" } ?: "N/A"}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (resolvedTower != null) {
                        Column(modifier = Modifier.weight(1f)) {
                            ConfidenceBadge(resolvedTower.confidence, resolvedTower.dataSource, resolvedTower.isDemoPreview)
                            Text(
                                text = resolvedTower.address ?: String.format("%.4f, %.4f", resolvedTower.latitude, resolvedTower.longitude),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Column(modifier = Modifier.weight(1f)) {
                            ConfidenceBadge(LocationConfidence.UNRESOLVED)
                            Text(
                                text = "Not in local DB; collecting spatial RF samples (no false link drawn).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        OutlinedButton(
                            onClick = onLookupOnline,
                            modifier = Modifier.testTag("btn_lookup_opencellid_online")
                        ) {
                            Text("Lookup", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MapLayersAndFiltersSheet(
    layers: MapLayerConfig,
    filters: MapFilterState,
    visibleCount: Int,
    heatmapCount: Int,
    routePointCount: Int,
    onUpdateLayers: (MapLayerConfig) -> Unit,
    onUpdateFilters: (MapFilterState) -> Unit,
    onClose: () -> Unit
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Text("Map Layers & Multi-Select Filters", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "$visibleCount stations • $heatmapCount heatmap pts • $routePointCount route pts",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close Layers Sheet")
                }
            }
        }

        item {
            Text("INDEPENDENT MAP LAYERS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            LayerToggleRow("Official Physical Stations (CRC/NCPHA)", layers.showOfficialStations) {
                onUpdateLayers(layers.copy(showOfficialStations = it))
            }
            LayerToggleRow("Crowdsourced Cellular Locations (OpenCelliD)", layers.showCrowdsourcedCells) {
                onUpdateLayers(layers.copy(showCrowdsourcedCells = it))
            }
            LayerToggleRow("App-Estimated Unknown Cell Locations", layers.showEstimatedLocations) {
                onUpdateLayers(layers.copy(showEstimatedLocations = it))
            }
            LayerToggleRow("Active Serving Cells & Connection Lines", layers.showServingCellsAndLines) {
                onUpdateLayers(layers.copy(showServingCellsAndLines = it))
            }
            LayerToggleRow("Known Neighboring Cells", layers.showNeighboringCells) {
                onUpdateLayers(layers.copy(showNeighboringCells = it))
            }
            LayerToggleRow("Previously Connected Cell Ring", layers.showPreviouslyConnectedCells) {
                onUpdateLayers(layers.copy(showPreviouslyConnectedCells = it))
            }
            LayerToggleRow("Recorded GPS Travel Routes & Handovers", layers.showRecordedRoutes) {
                onUpdateLayers(layers.copy(showRecordedRoutes = it))
            }
            LayerToggleRow("Real-Data Signal Strength Heatmap", layers.showSignalHeatmap) {
                onUpdateLayers(layers.copy(showSignalHeatmap = it))
            }
            LayerToggleRow("Measured Coverage Footprints (No Fabrication)", layers.showCoverageAreas) {
                onUpdateLayers(layers.copy(showCoverageAreas = it))
            }
            LayerToggleRow("Directional Antenna Sectors (Where Known/Inferred)", layers.showAntennaSectors) {
                onUpdateLayers(layers.copy(showAntennaSectors = it))
            }
        }

        item {
            HorizontalDivider()
            Spacer(modifier = Modifier.height(4.dp))
            Text("TECHNOLOGIES (RAT)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    RadioAccessTech.GSM,
                    RadioAccessTech.UMTS,
                    RadioAccessTech.LTE,
                    RadioAccessTech.LTE_CA,
                    RadioAccessTech.NR_NSA,
                    RadioAccessTech.NR_SA
                ).forEach { rat ->
                    val enabled = rat in filters.enabledRats
                    FilterChip(
                        selected = enabled,
                        onClick = {
                            val next = if (enabled) filters.enabledRats - rat else filters.enabledRats + rat
                            onUpdateFilters(filters.copy(enabledRats = next))
                        },
                        label = { Text(rat.generation) }
                    )
                }
            }
        }

        item {
            Text("LOCATION CONFIDENCE & HISTORY FILTERS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = filters.onlyVerifiedLocations,
                    onClick = {
                        onUpdateFilters(filters.copy(onlyVerifiedLocations = !filters.onlyVerifiedLocations, onlyEstimatedLocations = false))
                    },
                    label = { Text("Verified Official Only") }
                )
                FilterChip(
                    selected = filters.onlyEstimatedLocations,
                    onClick = {
                        onUpdateFilters(filters.copy(onlyEstimatedLocations = !filters.onlyEstimatedLocations, onlyVerifiedLocations = false))
                    },
                    label = { Text("Estimated Only") }
                )
                FilterChip(
                    selected = filters.onlyPreviouslyVisited,
                    onClick = {
                        onUpdateFilters(filters.copy(onlyPreviouslyVisited = !filters.onlyPreviouslyVisited))
                    },
                    label = { Text("Previously Visited") }
                )
            }
        }

        item {
            Text("ROUTE COLOR MODE", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RouteColorMode.entries.forEach { mode ->
                    FilterChip(
                        selected = filters.routeColorMode == mode,
                        onClick = { onUpdateFilters(filters.copy(routeColorMode = mode)) },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        item {
            Text("HEATMAP METRIC & TIME WINDOW", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HeatmapMetric.entries.forEach { metric ->
                    FilterChip(
                        selected = filters.heatmapMetric == metric,
                        onClick = { onUpdateFilters(filters.copy(heatmapMetric = metric)) },
                        label = { Text(metric.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1 to "24h", 7 to "7d", 30 to "30d", 0 to "All Time").forEach { (days, label) ->
                    FilterChip(
                        selected = filters.heatmapDateRangeDays == days,
                        onClick = { onUpdateFilters(filters.copy(heatmapDateRangeDays = days)) },
                        label = { Text(label) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun LayerToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TowerInspectionSheet(
    inspection: SelectedTowerInspection,
    preferences: UserPreferencesState,
    unresolvedEstimates: List<EstimatedTowerLocationEntity>,
    onConfirmUnknownCell: (EstimatedTowerLocationEntity) -> Unit,
    onClose: () -> Unit
) {
    val marker = inspection.marker
    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy HH:mm", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OperatorBadge(marker.operator, marker.operator.mcc, marker.operator.mnc)
                    if (marker.isServingStation) {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                            Text(
                                text = "SERVING SITE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close Tower Details")
                }
            }
        }

        item {
            Text(text = marker.title, style = MaterialTheme.typography.titleLarge)
            if (!marker.address.isNullOrBlank()) {
                Text(
                    text = listOfNotNull(marker.address, marker.city).joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            ConfidenceBadge(marker.confidence, marker.dataSource, marker.isDemoPreview)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = marker.confidence.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricCell(
                    label = "Coordinates",
                    value = String.format("%.5f, %.5f", marker.latitude, marker.longitude),
                    modifier = Modifier.weight(1.3f)
                )
                TelemetryMetricCell(
                    label = "Distance",
                    value = RfSpectrumCalculator.formatDistance(inspection.distanceFromUserMeters, preferences.distanceUnit),
                    highlightColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(0.8f)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TelemetryMetricCell("Station / eNB", marker.enbOrGnbId ?: marker.stationId, modifier = Modifier.weight(1f))
                TelemetryMetricCell("Technologies", marker.supportedRats, modifier = Modifier.weight(1f))
                TelemetryMetricCell("Visits", "${inspection.visitCount}", modifier = Modifier.weight(0.65f))
            }
            if (inspection.firstVisitedMillis != null && inspection.lastVisitedMillis != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Visited: First ${dateFmt.format(Date(inspection.firstVisitedMillis))} • Last ${dateFmt.format(Date(inspection.lastVisitedMillis))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (!marker.technicalInfo.isNullOrBlank()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = marker.technicalInfo,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        if (inspection.associatedSectors.isNotEmpty()) {
            item {
                HorizontalDivider()
                Text(
                    text = "ASSOCIATED CELLULAR SECTORS (${inspection.associatedSectors.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(inspection.associatedSectors, key = { it.compositeKey }) { sector ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "${sector.rat} • CID ${sector.cellId} ${sector.sectorId?.let { "(Sector $it)" } ?: ""}",
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = JetBrainsMonoFontFamily
                        )
                        Text(
                            text = "TAC/LAC: ${sector.tacOrLac} • PCI: ${sector.pci ?: "N/A"} • Band: ${sector.bandLabel ?: "N/A"} • Samples: ${sector.samplesCount}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (sector.azimuthDegrees != null) {
                            Text(
                                text = "Azimuth: ${sector.azimuthDegrees.toInt()}° (${if (sector.isAzimuthEstimated) "Estimated" else "Registered"} • Beam ${(sector.beamwidthDegrees ?: 65f).toInt()}°)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        if (inspection.userAssociations.isNotEmpty()) {
            item {
                Text(
                    text = "USER-CONFIRMED CELL ASSOCIATIONS (${inspection.userAssociations.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(inspection.userAssociations, key = { it.compositeCellKey }) { assoc ->
                Text(
                    text = "• ${assoc.rat} CID ${assoc.cellId} (TAC ${assoc.tacOrLac ?: "?"}) — Confirmed ${dateFmt.format(Date(assoc.confirmedAtMillis))}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = JetBrainsMonoFontFamily
                )
            }
        }

        // Allow linking an unresolved/discovered cell of the same operator to an official physical station
        if (inspection.isOfficialPhysicalStation && unresolvedEstimates.isNotEmpty()) {
            item {
                HorizontalDivider()
                Text(
                    text = "ASSOCIATE UNRESOLVED ${marker.operator.shortName} CELL TO THIS OFFICIAL SITE",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "User confirmation stores a separate link without modifying official register coordinates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(unresolvedEstimates.take(5), key = { it.compositeCellKey }) { est ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${est.rat} CID ${est.cellId} (TAC ${est.tacOrLac ?: "?"})",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = JetBrainsMonoFontFamily
                        )
                        Text(
                            text = "${est.distinctLocationCount} distinct locs • Peak ${est.maxSignalDbm} dBm",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(onClick = { onConfirmUnknownCell(est) }) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Confirm")
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(20.dp)) }
    }
}

@Composable
private fun HandoverMarkerDetailSheet(
    event: ConnectionEventEntity,
    onClose: () -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy HH:mm:ss", Locale.getDefault()) }
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(text = "Handover Event • ${event.handoverTypeCode}", style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close Handover Details")
            }
        }

        Text(
            text = "Recorded at ${dateFmt.format(Date(event.startTimestampMillis))}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TelemetryMetricCell("Previous Cell", event.previousCellKey ?: "None / Initial", modifier = Modifier.weight(1f))
            TelemetryMetricCell("New Cell", event.compositeCellKey, highlightColor = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TelemetryMetricCell("Previous RAT / Sig", "${event.previousRat ?: "N/A"} (${event.previousSignalDbm?.let { "$it dBm" } ?: "N/A"})", modifier = Modifier.weight(1f))
            TelemetryMetricCell("New RAT / Sig", "${event.networkTechnology} (${event.signalDbm?.let { "$it dBm" } ?: "N/A"})", modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TelemetryMetricCell("Previous Station", event.previousStationId ?: "Unresolved", modifier = Modifier.weight(1f))
            TelemetryMetricCell("New Station", event.stationId ?: "Unresolved", modifier = Modifier.weight(1f))
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Timing transparency: GPS coordinates and Android TelephonyManager cell transitions are sampled asynchronously; the plotted handover marker reflects the nearest valid GPS fix at event detection.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(10.dp)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
