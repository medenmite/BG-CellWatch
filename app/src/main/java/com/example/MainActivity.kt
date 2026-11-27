package com.example

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.preferences.AppThemeMode
import com.example.model.AppLanguageMode
import com.example.ui.screens.AnalyticsScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.LiveScreen
import com.example.ui.screens.MapScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.SignalExcellent
import com.example.viewmodel.CellWatchViewModel
import java.util.Locale

enum class PrimaryDestination(
    val route: String,
    val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTagId: String
) {
    MAP("map", R.string.nav_map, Icons.Filled.Map, Icons.Outlined.Map, "nav_tab_map"),
    LIVE("live", R.string.nav_live, Icons.Filled.Radar, Icons.Outlined.Radar, "nav_tab_live"),
    HISTORY("history", R.string.nav_history, Icons.Filled.History, Icons.Outlined.History, "nav_tab_history"),
    ANALYTICS("analytics", R.string.nav_analytics, Icons.Filled.BarChart, Icons.Outlined.BarChart, "nav_tab_analytics"),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_tab_settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: CellWatchViewModel = viewModel()
            val preferences by viewModel.preferencesState.collectAsStateWithLifecycle()

            val isDark = when (preferences.themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            val baseContext = LocalContext.current
            val baseConfiguration = LocalConfiguration.current
            val (localizedContext, localizedConfiguration) = remember(
                baseContext,
                baseConfiguration,
                preferences.languageMode
            ) {
                applyLanguageOverride(baseContext, baseConfiguration, preferences.languageMode)
            }

            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedConfiguration,
                LocalActivityResultRegistryOwner provides this@MainActivity,
                LocalOnBackPressedDispatcherOwner provides this@MainActivity
            ) {
                MyApplicationTheme(darkTheme = isDark) {
                    BgCellWatchRootApp(
                        viewModel = viewModel,
                        isDarkTheme = isDark
                    )
                }
            }
        }
    }
}

/**
 * Wraps the host Activity context so Activity/Window/Theme/startActivity/ActivityResultRegistryOwner
 * lookup chains remain intact while overriding only [Resources] for the chosen in-app language.
 */
private class LocalizedActivityContextWrapper(
    base: Context,
    private val localizedResources: Resources
) : ContextWrapper(base) {
    override fun getResources(): Resources = localizedResources
}

internal fun applyLanguageOverride(
    base: Context,
    baseConfig: Configuration,
    mode: AppLanguageMode
): Pair<Context, Configuration> {
    if (mode == AppLanguageMode.SYSTEM) return base to baseConfig
    val locale = Locale.forLanguageTag(mode.code)
    val config = Configuration(baseConfig).apply {
        setLocale(locale)
    }
    val localizedResources = base.createConfigurationContext(config).resources
    return LocalizedActivityContextWrapper(base, localizedResources) to config
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BgCellWatchRootApp(
    viewModel: CellWatchViewModel,
    isDarkTheme: Boolean
) {
    val preferences by viewModel.preferencesState.collectAsStateWithLifecycle()
    val permissionStatus by viewModel.permissionStatus.collectAsStateWithLifecycle()
    val snapshot by viewModel.cellularSnapshot.collectAsStateWithLifecycle()
    val secondarySimSnapshot by viewModel.secondarySimSnapshot.collectAsStateWithLifecycle()
    val activeSubscriptions by viewModel.activeSimSubscriptions.collectAsStateWithLifecycle()
    val signalGraphHistory by viewModel.signalGraphHistory.collectAsStateWithLifecycle()
    val userGps by viewModel.userGpsState.collectAsStateWithLifecycle()
    val resolvedTower by viewModel.resolvedServingTower.collectAsStateWithLifecycle()
    val resolvedSecondaryNrTower by viewModel.resolvedSecondaryNrTower.collectAsStateWithLifecycle()
    val resolvedNeighbors by viewModel.resolvedNeighbors.collectAsStateWithLifecycle()

    val visibleMarkers by viewModel.visibleMapMarkers.collectAsStateWithLifecycle()
    val visibleSectorWedges by viewModel.visibleSectorWedges.collectAsStateWithLifecycle()
    val visibleHeatmapMeasurements by viewModel.visibleHeatmapMeasurements.collectAsStateWithLifecycle()
    val visibleRoutePoints by viewModel.visibleRoutePoints.collectAsStateWithLifecycle()
    val mapFilterState by viewModel.mapFilterState.collectAsStateWithLifecycle()
    val isFollowGpsEnabled by viewModel.isFollowGpsEnabled.collectAsStateWithLifecycle()
    val selectedInspection by viewModel.selectedTowerInspection.collectAsStateWithLifecycle()
    val selectedHandoverEvent by viewModel.selectedHandoverInspection.collectAsStateWithLifecycle()
    val cameraFocusTarget by viewModel.mapCameraFocusTarget.collectAsStateWithLifecycle()

    val historyEvents by viewModel.connectionHistory.collectAsStateWithLifecycle()
    val monitoringSessions by viewModel.monitoringSessions.collectAsStateWithLifecycle()
    val estimatedTowers by viewModel.estimatedTowers.collectAsStateWithLifecycle()
    val analyticsFilter by viewModel.analyticsFilter.collectAsStateWithLifecycle()
    val analyticsSummary by viewModel.analyticsSummary.collectAsStateWithLifecycle()
    val speedTestUiState by viewModel.speedTestUiState.collectAsStateWithLifecycle()
    val speedTestHistory by viewModel.speedTestHistory.collectAsStateWithLifecycle()

    val dataSources by viewModel.dataSourceMetadata.collectAsStateWithLifecycle()
    val databaseBreakdownStats by viewModel.databaseBreakdownStats.collectAsStateWithLifecycle()
    val totalMeasurements by viewModel.totalSignalMeasurementsCount.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusyImportingOrExporting.collectAsStateWithLifecycle()
    val canCancelImport by viewModel.canCancelImport.collectAsStateWithLifecycle()
    val statusBannerMessage by viewModel.statusBannerMessage.collectAsStateWithLifecycle()
    val backgroundServiceState by viewModel.backgroundServiceState.collectAsStateWithLifecycle()

    var currentDestination by rememberSaveable { mutableStateOf(PrimaryDestination.MAP) }

    if (currentDestination != PrimaryDestination.MAP) {
        BackHandler {
            currentDestination = PrimaryDestination.MAP
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissionsAndStartMonitoring()
    }

    val requestCorePermissions = {
        val permsToRequest = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionLauncher.launch(permsToRequest)
    }

    LaunchedEffect(Unit) {
        if (!permissionStatus.hasCorePermissions) {
            requestCorePermissions()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedScreen = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.CellTower,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                val subLabel = snapshot?.primaryServingCell?.let { cell ->
                                    "${cell.operator.shortName} (${cell.mcc}-${cell.mnc}) • ${snapshot?.effectiveTechnology?.label ?: ""}"
                                } ?: stringResource(R.string.app_subtitle)
                                Text(
                                    text = subLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        Surface(
                            onClick = {
                                viewModel.toggleBackgroundMonitoringService(!preferences.isBackgroundServiceActive)
                            },
                            color = if (preferences.isBackgroundServiceActive) {
                                SignalExcellent.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            border = BorderStroke(
                                1.dp,
                                if (preferences.isBackgroundServiceActive) SignalExcellent
                                else MaterialTheme.colorScheme.outline
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .testTag("topbar_service_toggle_chip")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (preferences.isBackgroundServiceActive) SignalExcellent
                                            else MaterialTheme.colorScheme.outline
                                        )
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(
                                        if (preferences.isBackgroundServiceActive) R.string.status_monitoring_active
                                        else R.string.status_monitoring_paused
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (!isExpandedScreen) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        PrimaryDestination.entries.forEach { dest ->
                            val selected = currentDestination == dest
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentDestination = dest },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.titleRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.titleRes),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(dest.testTagId)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpandedScreen) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        PrimaryDestination.entries.forEach { dest ->
                            val selected = currentDestination == dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentDestination = dest },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.titleRes)
                                    )
                                },
                                label = { Text(stringResource(dest.titleRes)) },
                                modifier = Modifier.testTag(dest.testTagId)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    // Permission Guidance Banner
                    AnimatedVisibility(visible = !permissionStatus.hasCorePermissions) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Security,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = stringResource(R.string.permission_banner_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        Text(
                                            text = stringResource(R.string.permission_banner_desc),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = requestCorePermissions,
                                    modifier = Modifier.testTag("btn_banner_grant_permissions")
                                ) {
                                    Text(stringResource(R.string.action_grant_permissions))
                                }
                            }
                        }
                    }

                    // Transient Status Feedback Banner (with Cancel button during active imports)
                    AnimatedVisibility(visible = statusBannerMessage != null) {
                        statusBannerMessage?.let { msg ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (canCancelImport) {
                                        TextButton(onClick = { viewModel.cancelActiveImport() }) {
                                            Text(stringResource(R.string.action_cancel))
                                        }
                                    }
                                    IconButton(
                                        onClick = { viewModel.dismissStatusBanner() },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Dismiss notification",
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Active Destination Content (5 Primary Screens)
                    Box(modifier = Modifier.fillMaxSize()) {
                        when (currentDestination) {
                            PrimaryDestination.MAP -> MapScreen(
                                snapshot = snapshot,
                                userGps = userGps,
                                resolvedTower = resolvedTower,
                                resolvedSecondaryNrTower = resolvedSecondaryNrTower,
                                resolvedNeighbors = resolvedNeighbors,
                                visibleMarkers = visibleMarkers,
                                visibleSectorWedges = visibleSectorWedges,
                                visibleHeatmapMeasurements = visibleHeatmapMeasurements,
                                visibleRoutePoints = visibleRoutePoints,
                                estimatedTowers = estimatedTowers,
                                selectedInspection = selectedInspection,
                                selectedHandoverEvent = selectedHandoverEvent,
                                preferences = preferences,
                                mapFilterState = mapFilterState,
                                isFollowGpsEnabled = isFollowGpsEnabled,
                                isDarkTheme = isDarkTheme,
                                cameraFocusTarget = cameraFocusTarget,
                                onConsumeCameraFocus = { viewModel.consumeMapCameraFocusTarget() },
                                onViewportChanged = { minLat, maxLat, minLon, maxLon, zoom ->
                                    viewModel.onMapViewportChanged(minLat, maxLat, minLon, maxLon, zoom)
                                },
                                onSelectTowerById = { viewModel.selectTowerMarkerById(it) },
                                onDismissTowerSheet = { viewModel.clearSelectedTowerInspection() },
                                onSelectHandoverById = { viewModel.selectHandoverEventById(it) },
                                onDismissHandoverSheet = { viewModel.clearSelectedHandoverInspection() },
                                onSetFollowGps = { viewModel.setFollowGpsEnabled(it) },
                                onUpdateMapLayers = { viewModel.updateMapLayers(it) },
                                onUpdateMapFilters = { viewModel.updateMapFilterState(it) },
                                onToggleRouteRecording = { viewModel.setRouteRecordingEnabled(it) },
                                onConfirmUnknownCellToStation = { est, stationId ->
                                    viewModel.confirmUnknownCellToStation(est, stationId)
                                },
                                onLookupServingCellOnline = { viewModel.lookupCurrentCellViaOpenCellId() },
                                onNavigateToSettingsImport = { currentDestination = PrimaryDestination.SETTINGS }
                            )

                            PrimaryDestination.LIVE -> LiveScreen(
                                snapshot = snapshot,
                                secondarySimSnapshot = secondarySimSnapshot,
                                activeSubscriptions = activeSubscriptions,
                                signalGraphHistory = signalGraphHistory,
                                userGps = userGps,
                                resolvedTower = resolvedTower,
                                resolvedNeighbors = resolvedNeighbors,
                                estimatedTowers = estimatedTowers,
                                backgroundServiceState = backgroundServiceState,
                                preferences = preferences,
                                onSelectSubscription = { viewModel.setSelectedSubscriptionId(it) },
                                onToggleBackgroundService = { viewModel.toggleBackgroundMonitoringService(it) },
                                onStartFreshSession = { viewModel.startFreshMonitoringSession() },
                                onForceRefresh = { viewModel.forceManualTelemetryRefresh() },
                                onViewTowerOnMap = { lat, lon ->
                                    viewModel.focusMapOnCoordinate(lat, lon)
                                    currentDestination = PrimaryDestination.MAP
                                },
                                onLookupCellOnline = { viewModel.lookupCurrentCellViaOpenCellId() }
                            )

                            PrimaryDestination.HISTORY -> HistoryScreen(
                                events = historyEvents,
                                sessions = monitoringSessions,
                                estimatedTowers = estimatedTowers,
                                preferences = preferences,
                                onExportHistory = { uri, format, sessionId ->
                                    viewModel.exportConnectionHistory(uri, format, sessionId)
                                },
                                onClearHistory = { viewModel.clearConnectionHistory() },
                                onStartFreshSession = { viewModel.startFreshMonitoringSession() },
                                onRenameSession = { id, name -> viewModel.renameMonitoringSession(id, name) },
                                onDeleteSession = { id -> viewModel.deleteMonitoringSession(id) },
                                onViewSessionRouteOnMap = { sessionId ->
                                    viewModel.focusMapOnSessionRoute(sessionId)
                                    currentDestination = PrimaryDestination.MAP
                                },
                                onConfirmUnknownCellToStation = { est, stId, notes ->
                                    viewModel.confirmUnknownCellToStation(est, stId, notes)
                                },
                                onRemoveUserTowerAssociation = { key ->
                                    viewModel.removeUserTowerAssociation(key)
                                },
                                onJumpToMapCoordinate = { lat, lon ->
                                    viewModel.focusMapOnCoordinate(lat, lon)
                                    currentDestination = PrimaryDestination.MAP
                                }
                            )

                            PrimaryDestination.ANALYTICS -> AnalyticsScreen(
                                summary = analyticsSummary,
                                filter = analyticsFilter,
                                sessions = monitoringSessions,
                                activeSubscriptions = activeSubscriptions,
                                speedTestUiState = speedTestUiState,
                                speedTestHistory = speedTestHistory,
                                preferences = preferences,
                                onUpdateFilter = { viewModel.updateAnalyticsFilter(it) },
                                onStartSpeedTest = { viewModel.startManualSpeedTest() },
                                onCancelSpeedTest = { viewModel.cancelManualSpeedTest() },
                                onDeleteSpeedTestResult = { viewModel.deleteSpeedTestResult(it) }
                            )

                            PrimaryDestination.SETTINGS -> SettingsScreen(
                                preferences = preferences,
                                permissionStatus = permissionStatus,
                                dataSources = dataSources,
                                databaseStats = databaseBreakdownStats,
                                totalMeasurements = totalMeasurements,
                                totalHistoryEvents = historyEvents.size,
                                isBusy = isBusy,
                                canCancelImport = canCancelImport,
                                onRequestPermissions = requestCorePermissions,
                                onToggleBackgroundService = { viewModel.toggleBackgroundMonitoringService(it) },
                                onChangeMonitoringInterval = { viewModel.setMonitoringIntervalSeconds(it) },
                                onChangeGpsInterval = { viewModel.setGpsUpdateIntervalSeconds(it) },
                                onChangeMinGpsAccuracy = { viewModel.setMinGpsAccuracyMeters(it) },
                                onToggleRouteRecording = { viewModel.setRouteRecordingEnabled(it) },
                                onToggleLocationRecording = { viewModel.setLocationRecordingEnabled(it) },
                                onToggleDualSimSimultaneous = { viewModel.setMonitorDualSimSimultaneously(it) },
                                onChangeNrGnodebBits = { viewModel.setNrGnodebBitLength(it) },
                                onSaveCustomMapStyleUrl = { viewModel.setCustomMapStyleUrl(it) },
                                onClearMapTileCache = { viewModel.clearMapLibreTileCache() },
                                onUpdateNotifications = { viewModel.updateNotificationPreferences(it) },
                                onSaveOpenCellIdApiKey = { viewModel.setOpenCellIdApiKey(it) },
                                onDownloadOpenCellIdBulgaria = { viewModel.downloadOpenCellIdBulgaria() },
                                onCancelActiveImport = { viewModel.cancelActiveImport() },
                                onImportLocalDatasetFile = { uri, source ->
                                    viewModel.importLocalDatasetFile(uri, source)
                                },
                                onSaveCustomRegisterSyncUrl = { viewModel.setCustomRegisterSyncUrl(it) },
                                onSyncCustomRegisterEndpoint = { viewModel.syncCustomRegisterEndpoint(it) },
                                onCreateFullLocalBackup = { viewModel.createFullLocalBackup(it) },
                                onRestoreFullLocalBackup = { viewModel.restoreFullLocalBackup(it) },
                                onDeleteTowersBySource = { viewModel.deleteImportedTowersBySource(it) },
                                onChangeDataRetentionDays = { viewModel.setDataRetentionDays(it) },
                                onClearHistory = { viewModel.clearConnectionHistory() },
                                onClearRoutes = { viewModel.clearRecordedRoutes() },
                                onClearSpeedTests = { viewModel.clearSpeedTestHistory() },
                                onClearMeasurementsAndEstimates = { viewModel.clearDiscoveredMeasurementsAndEstimates() },
                                onChangeThemeMode = { viewModel.setThemeMode(it) },
                                onChangeLanguageMode = { viewModel.setLanguageMode(it) },
                                onChangeDistanceUnit = { viewModel.setDistanceUnit(it) },
                                onSaveSpeedTestServerUrl = { viewModel.setSpeedTestServerUrl(it) },
                                onToggleDemoPreviewData = { viewModel.setEnableDemoPreviewData(it) }
                            )
                        }
                    }
                }
            }
        }
    }
}
