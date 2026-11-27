package com.example.viewmodel

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.analytics.AnalyticsEngine
import com.example.analytics.AnalyticsFilter
import com.example.analytics.AnalyticsSummary
import com.example.data.local.CellWatchDatabase
import com.example.data.local.CellularIdentityEntity
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.DataSourceMetadataEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.MonitoringSessionEntity
import com.example.data.local.PhysicalStationEntity
import com.example.data.local.RoutePointEntity
import com.example.data.local.SignalMeasurementEntity
import com.example.data.local.SpeedTestResultEntity
import com.example.data.local.UserTowerAssociationEntity
import com.example.data.preferences.AppPreferencesRepository
import com.example.data.preferences.AppThemeMode
import com.example.data.preferences.NotificationAlertPreferences
import com.example.data.preferences.UserPreferencesState
import com.example.data.remote.BulgarianTowerDataProvider
import com.example.data.remote.DatabaseBreakdownStats
import com.example.export.ConnectionHistoryManager
import com.example.export.DataExportBackupManager
import com.example.export.HistoryExportFormat
import com.example.location.GpsLocationManager
import com.example.model.AppLanguageMode
import com.example.model.BulgarianOperator
import com.example.model.CellularSnapshot
import com.example.model.DistanceUnit
import com.example.model.HeatmapMetric
import com.example.model.LocationConfidence
import com.example.model.MapFilterState
import com.example.model.MapLayerConfig
import com.example.model.NeighborCellMeasurement
import com.example.model.RadioAccessTech
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.RouteColorMode
import com.example.model.SignalGraphPoint
import com.example.model.SimSubscriptionInfo
import com.example.model.TowerDataSource
import com.example.model.UserGpsState
import com.example.network.SpeedTestManager
import com.example.network.SpeedTestUiState
import com.example.resolution.TowerEstimationEngine
import com.example.resolution.TowerResolutionEngine
import com.example.service.CellWatchForegroundService
import com.example.service.HandoverNotificationManager
import com.example.telephony.TelephonyMonitorManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.maplibre.android.offline.OfflineManager

data class MapViewportBounds(
    val minLat: Double = 41.2,
    val maxLat: Double = 44.3,
    val minLon: Double = 22.3,
    val maxLon: Double = 28.7,
    val zoomLevel: Double = 7.2
)

data class MapTowerMarkerItem(
    val stationId: String,
    val operator: BulgarianOperator,
    val latitude: Double,
    val longitude: Double,
    val title: String,
    val address: String?,
    val city: String?,
    val supportedRats: String,
    val confidence: LocationConfidence,
    val dataSource: TowerDataSource,
    val enbOrGnbId: String?,
    val uncertaintyRadiusMeters: Int,
    val technicalInfo: String?,
    val isServingStation: Boolean,
    val isSecondaryNrServing: Boolean = false,
    val isPreviouslyVisited: Boolean = false,
    val isDemoPreview: Boolean = false
)

data class MapSectorWedgeItem(
    val compositeKey: String,
    val stationId: String,
    val latitude: Double,
    val longitude: Double,
    val azimuthDegrees: Float,
    val beamwidthDegrees: Float,
    val rangeMeters: Int,
    val operatorHexColor: String,
    val isServingSector: Boolean,
    val isEstimatedAzimuth: Boolean
)

data class SelectedTowerInspection(
    val marker: MapTowerMarkerItem,
    val associatedSectors: List<CellularIdentityEntity>,
    val userAssociations: List<UserTowerAssociationEntity>,
    val distanceFromUserMeters: Double?,
    val visitCount: Int,
    val firstVisitedMillis: Long?,
    val lastVisitedMillis: Long?,
    val isOfficialPhysicalStation: Boolean
)

data class PermissionStatusState(
    val hasFineLocation: Boolean = false,
    val hasCoarseLocation: Boolean = false,
    val hasPhoneState: Boolean = false,
    val hasBackgroundLocation: Boolean = false,
    val hasPostNotifications: Boolean = false,
    val isIgnoringBatteryOptimizations: Boolean = false
) {
    val hasCorePermissions: Boolean
        get() = (hasFineLocation || hasCoarseLocation) && hasPhoneState
}

/**
 * Central Phase 2 ViewModel coordinating real-time Dual SIM cellular telemetry, GPS positioning,
 * non-duplicate Foreground Service handoff, advanced MapLibre layers/filters/heatmaps/routes,
 * time-weighted Analytics, Manual Speed Test, Monitoring Sessions, Unknown Cell confirmation,
 * and SAF Export/Backup/Restore.
 */
class CellWatchViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val database = CellWatchDatabase.getInstance(appContext)
    private val dao = database.cellWatchDao()

    val preferencesRepository = AppPreferencesRepository(appContext)
    private val estimationEngine = TowerEstimationEngine(dao)
    private val resolutionEngine = TowerResolutionEngine(dao, estimationEngine)
    private val historyManager = ConnectionHistoryManager(dao)
    private val exportBackupManager = DataExportBackupManager(dao)
    private val towerDataProvider = BulgarianTowerDataProvider(appContext, dao)
    private val speedTestManager = SpeedTestManager(appContext, dao)
    private val handoverNotificationManager = HandoverNotificationManager(appContext)

    private val telephonyMonitor = TelephonyMonitorManager(appContext)
    private val gpsManager = GpsLocationManager(appContext)

    private var activeImportJob: Job? = null
    private var activeSpeedTestJob: Job? = null
    private var lastSyncedDemoPreviewState: Boolean? = null
    private var lastAppliedRetentionDays: Int? = null
    private var lastProcessedForegroundSnapshotTs: Long = -1L

    // --- Preferences & Permissions ---
    val preferencesState: StateFlow<UserPreferencesState> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = UserPreferencesState()
        )

    private val _permissionStatus = MutableStateFlow(checkCurrentPermissions())
    val permissionStatus: StateFlow<PermissionStatusState> = _permissionStatus.asStateFlow()

    // --- Live Telemetry, Dual SIM, Signal Graph & GPS ---
    val backgroundServiceState = CellWatchForegroundService.liveServiceState

    val activeSimSubscriptions: StateFlow<List<SimSubscriptionInfo>> = telephonyMonitor.activeSubscriptions

    val cellularSnapshot: StateFlow<CellularSnapshot?> = combine(
        telephonyMonitor.snapshotFlow,
        CellWatchForegroundService.liveServiceState
    ) { fgSnapshot, serviceState ->
        if (serviceState.isRunning && serviceState.latestSnapshot != null) {
            serviceState.latestSnapshot
        } else {
            fgSnapshot
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val secondarySimSnapshot: StateFlow<CellularSnapshot?> = combine(
        telephonyMonitor.secondarySimSnapshotFlow,
        CellWatchForegroundService.liveServiceState
    ) { fgSec, serviceState ->
        if (serviceState.isRunning) serviceState.secondarySimSnapshot else fgSec
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val signalGraphHistory: StateFlow<List<SignalGraphPoint>> = combine(
        telephonyMonitor.signalGraphHistory,
        CellWatchForegroundService.liveServiceState
    ) { fgGraph, serviceState ->
        if (serviceState.isRunning && serviceState.signalGraphHistory.isNotEmpty()) {
            serviceState.signalGraphHistory
        } else {
            fgGraph
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userGpsState: StateFlow<UserGpsState?> = combine(
        gpsManager.gpsState,
        CellWatchForegroundService.liveServiceState
    ) { fgGps, serviceState ->
        if (serviceState.isRunning && serviceState.latestGps != null) {
            serviceState.latestGps
        } else {
            fgGps
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _resolvedServingTower = MutableStateFlow<ResolvedTowerMatch?>(null)
    val resolvedServingTower: StateFlow<ResolvedTowerMatch?> = _resolvedServingTower.asStateFlow()

    private val _resolvedSecondaryNrTower = MutableStateFlow<ResolvedTowerMatch?>(null)
    val resolvedSecondaryNrTower: StateFlow<ResolvedTowerMatch?> = _resolvedSecondaryNrTower.asStateFlow()

    private val _resolvedNeighbors = MutableStateFlow<List<NeighborCellMeasurement>>(emptyList())
    val resolvedNeighbors: StateFlow<List<NeighborCellMeasurement>> = _resolvedNeighbors.asStateFlow()

    // --- Map Viewport, Layers, Filters, Overlays & Bottom Sheets ---
    private val _viewportBounds = MutableStateFlow(MapViewportBounds())
    val viewportBounds: StateFlow<MapViewportBounds> = _viewportBounds.asStateFlow()

    private val _mapFilterState = MutableStateFlow(MapFilterState())
    val mapFilterState: StateFlow<MapFilterState> = _mapFilterState.asStateFlow()

    private val _isFollowGpsEnabled = MutableStateFlow(true)
    val isFollowGpsEnabled: StateFlow<Boolean> = _isFollowGpsEnabled.asStateFlow()

    private val _focusedRouteSessionId = MutableStateFlow<Long?>(null)
    val focusedRouteSessionId: StateFlow<Long?> = _focusedRouteSessionId.asStateFlow()

    private val _visibleMapMarkers = MutableStateFlow<List<MapTowerMarkerItem>>(emptyList())
    val visibleMapMarkers: StateFlow<List<MapTowerMarkerItem>> = _visibleMapMarkers.asStateFlow()

    private val _visibleSectorWedges = MutableStateFlow<List<MapSectorWedgeItem>>(emptyList())
    val visibleSectorWedges: StateFlow<List<MapSectorWedgeItem>> = _visibleSectorWedges.asStateFlow()

    private val _visibleHeatmapMeasurements = MutableStateFlow<List<SignalMeasurementEntity>>(emptyList())
    val visibleHeatmapMeasurements: StateFlow<List<SignalMeasurementEntity>> = _visibleHeatmapMeasurements.asStateFlow()

    private val _selectedTowerInspection = MutableStateFlow<SelectedTowerInspection?>(null)
    val selectedTowerInspection: StateFlow<SelectedTowerInspection?> = _selectedTowerInspection.asStateFlow()

    private val _selectedHandoverInspection = MutableStateFlow<ConnectionEventEntity?>(null)
    val selectedHandoverInspection: StateFlow<ConnectionEventEntity?> = _selectedHandoverInspection.asStateFlow()

    private val _mapCameraFocusTarget = MutableStateFlow<Pair<Double, Double>?>(null)
    val mapCameraFocusTarget: StateFlow<Pair<Double, Double>?> = _mapCameraFocusTarget.asStateFlow()

    // --- History, Sessions, Routes, Estimates, Speed Tests & DB Stats ---
    val connectionHistory: StateFlow<List<ConnectionEventEntity>> = dao.observeAllConnectionEvents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val monitoringSessions: StateFlow<List<MonitoringSessionEntity>> = dao.observeAllSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentRoutePoints: StateFlow<List<RoutePointEntity>> = dao.observeRecentRoutePoints(3000)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val visibleRoutePoints: StateFlow<List<RoutePointEntity>> = combine(
        recentRoutePoints,
        _focusedRouteSessionId
    ) { allPts, focusedSession ->
        val filtered = if (focusedSession != null) {
            allPts.filter { it.sessionId == focusedSession }
        } else {
            // Default to latest session's route if any
            val latestSid = allPts.firstOrNull()?.sessionId
            if (latestSid != null) allPts.filter { it.sessionId == latestSid } else emptyList()
        }
        filtered.sortedBy { it.timestampMillis }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val estimatedTowers: StateFlow<List<EstimatedTowerLocationEntity>> = dao.observeAllEstimatedTowerLocations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userTowerAssociations: StateFlow<List<UserTowerAssociationEntity>> = dao.observeAllUserTowerAssociations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val speedTestHistory: StateFlow<List<SpeedTestResultEntity>> = dao.observeAllSpeedTestResults()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val speedTestUiState: StateFlow<SpeedTestUiState> = speedTestManager.uiState

    val dataSourceMetadata: StateFlow<List<DataSourceMetadataEntity>> = dao.observeDataSourceMetadata()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val totalPhysicalStationsCount: StateFlow<Int> = dao.observeTotalPhysicalStationsCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val totalCellularSectorsCount: StateFlow<Int> = dao.observeTotalCellularIdentitiesCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val totalSignalMeasurementsCount: StateFlow<Int> = dao.observeSignalMeasurementsCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _databaseBreakdownStats = MutableStateFlow(DatabaseBreakdownStats())
    val databaseBreakdownStats: StateFlow<DatabaseBreakdownStats> = _databaseBreakdownStats.asStateFlow()

    // --- Analytics ---
    private val _analyticsFilter = MutableStateFlow(AnalyticsFilter())
    val analyticsFilter: StateFlow<AnalyticsFilter> = _analyticsFilter.asStateFlow()

    val analyticsSummary: StateFlow<AnalyticsSummary> = combine(
        connectionHistory,
        recentRoutePoints,
        estimatedTowers,
        _analyticsFilter
    ) { events, routes, estimates, filter ->
        AnalyticsEngine.compute(events, routes, estimates, filter)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AnalyticsEngine.compute(emptyList(), emptyList(), emptyList(), AnalyticsFilter())
    )

    // --- Status & Busy Indicators ---
    private val _isBusyImportingOrExporting = MutableStateFlow(false)
    val isBusyImportingOrExporting: StateFlow<Boolean> = _isBusyImportingOrExporting.asStateFlow()

    private val _canCancelImport = MutableStateFlow(false)
    val canCancelImport: StateFlow<Boolean> = _canCancelImport.asStateFlow()

    private val _statusBannerMessage = MutableStateFlow<String?>(null)
    val statusBannerMessage: StateFlow<String?> = _statusBannerMessage.asStateFlow()

    init {
        viewModelScope.launch {
            towerDataProvider.initializeDefaultMetadataIfEmpty()
            historyManager.recoverInterruptedSessionsOnStartup()
            refreshDatabaseBreakdownStats()
        }

        // Audit fix: Pause local ViewModel pollers whenever the Foreground Service is running to prevent duplicate polling!
        viewModelScope.launch {
            CellWatchForegroundService.liveServiceState.collect { svc ->
                if (svc.isRunning) {
                    telephonyMonitor.stopMonitoring()
                    gpsManager.stopLocationUpdates()
                } else {
                    val perms = checkCurrentPermissions()
                    val prefs = preferencesState.value
                    telephonyMonitor.startMonitoring(prefs.monitoringIntervalSeconds)
                    if (prefs.locationRecordingEnabled && (perms.hasFineLocation || perms.hasCoarseLocation)) {
                        gpsManager.startLocationUpdates(prefs.gpsUpdateIntervalSeconds)
                    }
                }
            }
        }

        // Observe preference changes
        viewModelScope.launch {
            preferencesState.collect { prefs ->
                telephonyMonitor.setGnodebBitLength(prefs.nrGnodebBitLength)
                telephonyMonitor.setDemoPreviewMode(BuildConfig.DEBUG && prefs.enableDemoPreviewData)
                telephonyMonitor.setDualSimConfig(prefs.selectedSubscriptionId, prefs.monitorDualSimSimultaneously)
                if (!CellWatchForegroundService.liveServiceState.value.isRunning) {
                    telephonyMonitor.updateMonitoringInterval(prefs.monitoringIntervalSeconds)
                    if (!prefs.locationRecordingEnabled) {
                        gpsManager.stopLocationUpdates()
                    }
                }
                _mapFilterState.value = _mapFilterState.value.copy(
                    showA1 = prefs.showOperatorA1,
                    showVivacom = prefs.showOperatorVivacom,
                    showYettel = prefs.showOperatorYettel,
                    routeColorMode = prefs.routeColorMode,
                    heatmapMetric = prefs.heatmapMetric
                )
                val allowDemo = BuildConfig.DEBUG && prefs.enableDemoPreviewData
                if (lastSyncedDemoPreviewState != allowDemo) {
                    lastSyncedDemoPreviewState = allowDemo
                    towerDataProvider.syncDemoPreviewReferenceState(allowDemo)
                }
                if (prefs.dataRetentionDays > 0 && lastAppliedRetentionDays != prefs.dataRetentionDays) {
                    lastAppliedRetentionDays = prefs.dataRetentionDays
                    applyDataRetentionPolicy(prefs.dataRetentionDays)
                }
                if (prefs.isBackgroundServiceActive && !CellWatchForegroundService.liveServiceState.value.isRunning) {
                    val perms = checkCurrentPermissions()
                    if (perms.hasFineLocation || perms.hasCoarseLocation) {
                        CellWatchForegroundService.startService(appContext)
                    }
                }
                refreshVisibleMarkersInViewport()
                refreshDatabaseBreakdownStats()
            }
        }

        refreshPermissionsAndStartMonitoring()

        // Reactively resolve primary + secondary 5G NR tower, neighbors, and log history when FGS is off
        viewModelScope.launch {
            combine(
                cellularSnapshot,
                userGpsState,
                preferencesState,
                CellWatchForegroundService.liveServiceState
            ) { snapshot, gps, prefs, serviceState ->
                val effectiveGps = if (prefs.locationRecordingEnabled) gps else null
                val includeDemo = BuildConfig.DEBUG && prefs.enableDemoPreviewData

                if (serviceState.isRunning) {
                    _resolvedServingTower.value = serviceState.latestResolvedTower
                    _resolvedSecondaryNrTower.value = serviceState.latestSecondaryNrTower
                } else {
                    val isNewSnapshot = snapshot != null && snapshot.timestampMillis != lastProcessedForegroundSnapshotTs
                    if (isNewSnapshot && snapshot != null) {
                        lastProcessedForegroundSnapshotTs = snapshot.timestampMillis
                    }

                    val resolved = resolutionEngine.resolveServingTower(
                        servingCell = snapshot?.primaryServingCell,
                        userGps = effectiveGps,
                        includeDemoPreview = includeDemo,
                        recordMeasurementsForHeatmap = prefs.locationRecordingEnabled && isNewSnapshot,
                        minGpsAccuracyMeters = prefs.minGpsAccuracyMeters.toFloat(),
                        sessionId = historyManager.getActiveSessionId()
                    )
                    _resolvedServingTower.value = resolved

                    val resolvedNr = snapshot?.secondaryNrCell?.let { nr ->
                        resolutionEngine.resolveServingTower(
                            servingCell = nr,
                            userGps = effectiveGps,
                            includeDemoPreview = includeDemo,
                            recordMeasurementsForHeatmap = false,
                            minGpsAccuracyMeters = prefs.minGpsAccuracyMeters.toFloat(),
                            sessionId = historyManager.getActiveSessionId()
                        )
                    }
                    _resolvedSecondaryNrTower.value = resolvedNr

                    if (snapshot != null && (isNewSnapshot || effectiveGps != null)) {
                        val hoRes = historyManager.onTelemetryUpdated(
                            snapshot = snapshot,
                            resolvedTower = resolved,
                            userGps = effectiveGps,
                            routeRecordingEnabled = prefs.routeRecordingEnabled,
                            locationRecordingEnabled = prefs.locationRecordingEnabled,
                            minGpsAccuracyMeters = prefs.minGpsAccuracyMeters.toFloat()
                        )
                        if (hoRes.isNewEvent && hoRes.handoverType != null) {
                            handoverNotificationManager.dispatchHandoverAlertIfEnabled(
                                handoverType = hoRes.handoverType,
                                isUnknownCell = hoRes.isUnknownCell,
                                operatorShortName = snapshot.primaryServingCell?.operator?.shortName ?: "Cellular",
                                technologyLabel = snapshot.effectiveTechnology.label,
                                detailText = hoRes.summaryDetail,
                                prefs = prefs.notifications
                            )
                        }
                    }
                }

                // Resolve neighbors if any expose real cell IDs in local DB
                _resolvedNeighbors.value = resolutionEngine.resolveNeighborCells(
                    neighbors = snapshot?.neighbors ?: emptyList(),
                    userGps = effectiveGps,
                    includeDemoPreview = includeDemo
                )

                refreshVisibleMarkersInViewport()
            }.collect {}
        }
    }

    fun refreshPermissionsAndStartMonitoring() {
        val currentPerms = checkCurrentPermissions()
        _permissionStatus.value = currentPerms
        telephonyMonitor.refreshSubscriptions()
        if (!CellWatchForegroundService.liveServiceState.value.isRunning) {
            val prefs = preferencesState.value
            telephonyMonitor.startMonitoring(prefs.monitoringIntervalSeconds)
            if (prefs.locationRecordingEnabled && (currentPerms.hasFineLocation || currentPerms.hasCoarseLocation)) {
                gpsManager.startLocationUpdates(prefs.gpsUpdateIntervalSeconds)
            }
            telephonyMonitor.triggerCellInfoRefreshIfPermitted(forceModemRequest = true)
        }
    }

    fun forceManualTelemetryRefresh() {
        refreshPermissionsAndStartMonitoring()
        if (CellWatchForegroundService.liveServiceState.value.isRunning) {
            CellWatchForegroundService.triggerImmediatePoll(appContext)
        }
        _statusBannerMessage.value = "Refreshed cellular & GPS telemetry from modem."
    }

    fun dismissStatusBanner() {
        _statusBannerMessage.value = null
    }

    fun refreshDatabaseBreakdownStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _databaseBreakdownStats.value = towerDataProvider.getDatabaseBreakdownStats()
        }
    }

    // --- Map Viewport, Layer Config, Filters, Selection ---

    fun onMapViewportChanged(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        zoomLevel: Double
    ) {
        _viewportBounds.value = MapViewportBounds(
            minLat = minLat.coerceIn(40.0, 45.5),
            maxLat = maxLat.coerceIn(40.0, 45.5),
            minLon = minLon.coerceIn(21.0, 30.0),
            maxLon = maxLon.coerceIn(21.0, 30.0),
            zoomLevel = zoomLevel
        )
        refreshVisibleMarkersInViewport()
    }

    fun setFollowGpsEnabled(enabled: Boolean) {
        _isFollowGpsEnabled.value = enabled
    }

    fun updateMapLayers(config: MapLayerConfig) {
        viewModelScope.launch {
            preferencesRepository.updateMapLayers(config)
            refreshVisibleMarkersInViewport()
        }
    }

    fun updateMapFilterState(newFilter: MapFilterState) {
        _mapFilterState.value = newFilter
        viewModelScope.launch {
            preferencesRepository.setOperatorFilter("01", newFilter.showA1)
            preferencesRepository.setOperatorFilter("03", newFilter.showVivacom)
            preferencesRepository.setOperatorFilter("05", newFilter.showYettel)
            preferencesRepository.setRouteColorMode(newFilter.routeColorMode)
            preferencesRepository.setHeatmapMetric(newFilter.heatmapMetric)
            refreshVisibleMarkersInViewport()
        }
    }

    fun refreshVisibleMarkersInViewport() {
        viewModelScope.launch(Dispatchers.IO) {
            val bounds = _viewportBounds.value
            val prefs = preferencesState.value
            val layers = prefs.mapLayers
            val filter = _mapFilterState.value
            val servingStationId = _resolvedServingTower.value?.stationId
            val secondaryNrStationId = _resolvedSecondaryNrTower.value?.stationId
            val includeDemoInt = if (BuildConfig.DEBUG && prefs.enableDemoPreviewData) 1 else 0

            val visitedStationIds = dao.getAllVisitedStationIds().toSet()

            val stations: List<PhysicalStationEntity> = dao.getPhysicalStationsInBounds(
                minLat = bounds.minLat,
                maxLat = bounds.maxLat,
                minLon = bounds.minLon,
                maxLon = bounds.maxLon,
                includeDemo = includeDemoInt,
                limit = 2200
            )

            val estimates: List<EstimatedTowerLocationEntity> = if (layers.showEstimatedLocations) {
                dao.getResolvedEstimatesInBounds(
                    minLat = bounds.minLat,
                    maxLat = bounds.maxLat,
                    minLon = bounds.minLon,
                    maxLon = bounds.maxLon
                )
            } else {
                emptyList()
            }

            val allowedMncs = buildSet {
                if (filter.showA1) add("01")
                if (filter.showVivacom) add("03")
                if (filter.showYettel) add("05")
            }

            val enabledRatCodes = filter.enabledRats.map {
                when (it) {
                    RadioAccessTech.LTE, RadioAccessTech.LTE_CA -> "LTE"
                    RadioAccessTech.NR_NSA, RadioAccessTech.NR_SA -> "NR"
                    RadioAccessTech.UMTS -> "UMTS"
                    RadioAccessTech.GSM -> "GSM"
                    else -> it.code
                }
            }.toSet()

            val items = ArrayList<MapTowerMarkerItem>(stations.size + estimates.size + 2)

            for (st in stations) {
                val cleanMnc = BulgarianOperator.normalizeMnc(st.operatorMnc, st.operatorMcc)
                if (cleanMnc in listOf("01", "03", "05") && cleanMnc !in allowedMncs) continue

                val isOfficial = st.isVerifiedPhysical
                val isServing = st.stationId == servingStationId
                val isSecNr = st.stationId == secondaryNrStationId
                val isVisited = st.stationId in visitedStationIds

                // Layer visibility gating
                if (!isServing && !isSecNr) {
                    if (isOfficial && !layers.showOfficialStations) continue
                    if (!isOfficial && !layers.showCrowdsourcedCells) continue
                    if (filter.onlyVerifiedLocations && !isOfficial) continue
                    if (filter.onlyEstimatedLocations && isOfficial) continue
                    if (filter.onlyPreviouslyVisited && !isVisited) continue
                }

                // RAT filter
                val stRats = st.supportedRats.uppercase().split(",", "/", " ").filter { it.isNotBlank() }
                if (!isServing && !isSecNr && enabledRatCodes.isNotEmpty() && stRats.isNotEmpty()) {
                    if (stRats.none { r -> enabledRatCodes.any { r.contains(it) } }) continue
                }

                val op = BulgarianOperator.fromMccMnc(st.operatorMcc, cleanMnc, st.operatorName)
                val conf = LocationConfidence.fromCode(st.confidenceCode)
                val src = TowerDataSource.fromCode(st.sourceCode)

                items.add(
                    MapTowerMarkerItem(
                        stationId = st.stationId,
                        operator = op,
                        latitude = st.latitude,
                        longitude = st.longitude,
                        title = "${op.displayName} • ${st.externalStationCode ?: st.stationId}",
                        address = st.address,
                        city = st.city,
                        supportedRats = st.supportedRats,
                        confidence = conf,
                        dataSource = src,
                        enbOrGnbId = st.externalStationCode,
                        uncertaintyRadiusMeters = if (st.isVerifiedPhysical) 25 else 500,
                        technicalInfo = st.technicalInfo,
                        isServingStation = isServing,
                        isSecondaryNrServing = isSecNr,
                        isPreviouslyVisited = isVisited,
                        isDemoPreview = st.isDemoPreview
                    )
                )
            }

            // App-Calculated Estimated Towers
            for (est in estimates) {
                val lat = est.estimatedLatitude ?: continue
                val lon = est.estimatedLongitude ?: continue
                val cleanMnc = BulgarianOperator.normalizeMnc(est.mnc, est.mcc)
                if (cleanMnc in listOf("01", "03", "05") && cleanMnc !in allowedMncs) continue
                if (filter.onlyVerifiedLocations && est.userConfirmedStationId == null) continue
                if (enabledRatCodes.isNotEmpty() && est.rat.uppercase() !in enabledRatCodes) continue

                val op = BulgarianOperator.fromMccMnc(est.mcc, cleanMnc)
                val estStationId = est.userConfirmedStationId ?: est.nearbyOfficialStationId ?: "EST-${est.compositeCellKey}"

                items.add(
                    MapTowerMarkerItem(
                        stationId = estStationId,
                        operator = op,
                        latitude = lat,
                        longitude = lon,
                        title = "${op.displayName} • Estimated Cell ${est.cellId}",
                        address = "Estimated (${est.confidenceIndicator} • ${est.distinctLocationCount} locs • ±${est.uncertaintyRadiusMeters}m)",
                        city = null,
                        supportedRats = est.rat,
                        confidence = if (est.userConfirmedStationId != null) LocationConfidence.USER_CONFIRMED else LocationConfidence.APP_ESTIMATED,
                        dataSource = if (est.userConfirmedStationId != null) TowerDataSource.USER_CONFIRMED else TowerDataSource.APP_DISCOVERY,
                        enbOrGnbId = est.enbOrGnbId?.toString(),
                        uncertaintyRadiusMeters = est.uncertaintyRadiusMeters,
                        technicalInfo = est.algorithmSummary,
                        isServingStation = (estStationId == servingStationId),
                        isPreviouslyVisited = true,
                        isDemoPreview = false
                    )
                )
            }

            // Guarantee active primary & secondary serving towers appear when Serving layer is enabled
            if (layers.showServingCellsAndLines) {
                val serving = _resolvedServingTower.value
                if (serving != null && items.none { it.stationId == serving.stationId }) {
                    items.add(
                        MapTowerMarkerItem(
                            stationId = serving.stationId,
                            operator = serving.operator,
                            latitude = serving.latitude,
                            longitude = serving.longitude,
                            title = "${serving.operator.displayName} • Connected Tower",
                            address = serving.address,
                            city = serving.city,
                            supportedRats = serving.rat,
                            confidence = serving.confidence,
                            dataSource = serving.dataSource,
                            enbOrGnbId = serving.enbOrGnbId?.toString(),
                            uncertaintyRadiusMeters = serving.uncertaintyRadiusMeters,
                            technicalInfo = serving.technicalNotes,
                            isServingStation = true,
                            isPreviouslyVisited = true,
                            isDemoPreview = serving.isDemoPreview
                        )
                    )
                }
                val secNr = _resolvedSecondaryNrTower.value
                if (secNr != null && items.none { it.stationId == secNr.stationId }) {
                    items.add(
                        MapTowerMarkerItem(
                            stationId = secNr.stationId,
                            operator = secNr.operator,
                            latitude = secNr.latitude,
                            longitude = secNr.longitude,
                            title = "${secNr.operator.displayName} • 5G NR Secondary",
                            address = secNr.address,
                            city = secNr.city,
                            supportedRats = secNr.rat,
                            confidence = secNr.confidence,
                            dataSource = secNr.dataSource,
                            enbOrGnbId = secNr.enbOrGnbId?.toString(),
                            uncertaintyRadiusMeters = secNr.uncertaintyRadiusMeters,
                            technicalInfo = secNr.technicalNotes,
                            isServingStation = false,
                            isSecondaryNrServing = true,
                            isPreviouslyVisited = true,
                            isDemoPreview = secNr.isDemoPreview
                        )
                    )
                }
            }

            _visibleMapMarkers.value = items

            // Directional antenna sectors: ONLY render sectors with explicit or reliably inferred azimuth!
            if (layers.showAntennaSectors && bounds.zoomLevel >= 11.5) {
                val cellsInBounds = dao.getCellsInBounds(
                    minLat = bounds.minLat,
                    maxLat = bounds.maxLat,
                    minLon = bounds.minLon,
                    maxLon = bounds.maxLon,
                    includeDemo = includeDemoInt,
                    limit = 800
                )
                val activeCellKey = cellularSnapshot.value?.primaryServingCell?.compositeIdentity?.toCompositeKey()
                val wedges = ArrayList<MapSectorWedgeItem>()
                for (c in cellsInBounds) {
                    val az = c.azimuthDegrees ?: continue
                    val cleanMnc = BulgarianOperator.normalizeMnc(c.mnc, c.mcc)
                    if (cleanMnc in listOf("01", "03", "05") && cleanMnc !in allowedMncs) continue
                    val op = BulgarianOperator.fromMccMnc(c.mcc, cleanMnc)
                    wedges.add(
                        MapSectorWedgeItem(
                            compositeKey = c.compositeKey,
                            stationId = c.linkedStationId ?: c.compositeKey,
                            latitude = c.latitude,
                            longitude = c.longitude,
                            azimuthDegrees = az,
                            beamwidthDegrees = c.beamwidthDegrees ?: 65f,
                            rangeMeters = c.rangeMeters.coerceIn(180, 900),
                            operatorHexColor = op.hexColor,
                            isServingSector = (c.compositeKey == activeCellKey),
                            isEstimatedAzimuth = c.isAzimuthEstimated
                        )
                    )
                }
                for (est in estimates) {
                    val az = est.estimatedAzimuthDegrees ?: continue
                    val lat = est.estimatedLatitude ?: continue
                    val lon = est.estimatedLongitude ?: continue
                    val op = BulgarianOperator.fromMccMnc(est.mcc, est.mnc)
                    wedges.add(
                        MapSectorWedgeItem(
                            compositeKey = est.compositeCellKey,
                            stationId = est.nearbyOfficialStationId ?: "EST-${est.compositeCellKey}",
                            latitude = lat,
                            longitude = lon,
                            azimuthDegrees = az,
                            beamwidthDegrees = est.estimatedBeamwidthDegrees ?: 65f,
                            rangeMeters = est.uncertaintyRadiusMeters.coerceIn(180, 750),
                            operatorHexColor = op.hexColor,
                            isServingSector = (est.compositeCellKey == activeCellKey),
                            isEstimatedAzimuth = true
                        )
                    )
                }
                _visibleSectorWedges.value = wedges
            } else {
                _visibleSectorWedges.value = emptyList()
            }

            // Real-data Heatmap & Coverage measurements
            if (layers.showSignalHeatmap || layers.showCoverageAreas) {
                val minTs = if (filter.heatmapDateRangeDays > 0) {
                    System.currentTimeMillis() - filter.heatmapDateRangeDays * 86_400_000L
                } else {
                    0L
                }
                val rawMeasures = dao.getMeasurementsInBounds(
                    minLat = bounds.minLat,
                    maxLat = bounds.maxLat,
                    minLon = bounds.minLon,
                    maxLon = bounds.maxLon,
                    minTimestampMillis = minTs,
                    limit = 3500
                )
                val filteredMeasures = rawMeasures.filter { m ->
                    val cleanMnc = BulgarianOperator.normalizeMnc(m.mnc, m.mcc)
                    val opOk = cleanMnc !in listOf("01", "03", "05") || cleanMnc in allowedMncs
                    val ratOk = enabledRatCodes.isEmpty() || m.rat.uppercase() in enabledRatCodes
                    val bandOk = filter.selectedBands.isEmpty() ||
                        (m.bandLabel != null && filter.selectedBands.any { m.bandLabel.contains(it, ignoreCase = true) })
                    opOk && ratOk && bandOk
                }
                _visibleHeatmapMeasurements.value = filteredMeasures
            } else {
                _visibleHeatmapMeasurements.value = emptyList()
            }
        }
    }

    fun selectTowerMarkerById(stationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val marker = _visibleMapMarkers.value.firstOrNull { it.stationId == stationId }
                ?: dao.getPhysicalStationById(stationId)?.let { st ->
                    val op = BulgarianOperator.fromMccMnc(st.operatorMcc, st.operatorMnc, st.operatorName)
                    MapTowerMarkerItem(
                        stationId = st.stationId,
                        operator = op,
                        latitude = st.latitude,
                        longitude = st.longitude,
                        title = "${op.displayName} • ${st.externalStationCode ?: st.stationId}",
                        address = st.address,
                        city = st.city,
                        supportedRats = st.supportedRats,
                        confidence = LocationConfidence.fromCode(st.confidenceCode),
                        dataSource = TowerDataSource.fromCode(st.sourceCode),
                        enbOrGnbId = st.externalStationCode,
                        uncertaintyRadiusMeters = if (st.isVerifiedPhysical) 25 else 500,
                        technicalInfo = st.technicalInfo,
                        isServingStation = (st.stationId == _resolvedServingTower.value?.stationId),
                        isDemoPreview = st.isDemoPreview
                    )
                } ?: return@launch

            val sectors = dao.getCellsForStation(stationId)
            val userAssocs = dao.getUserAssociationsForStation(stationId)
            val visits = dao.getVisitCountForStation(stationId)
            val firstVisit = dao.getFirstVisitForStation(stationId)
            val lastVisit = dao.getLastVisitForStation(stationId)
            val phys = dao.getPhysicalStationById(stationId)
            val userGps = userGpsState.value
            val distance = userGps?.let {
                RfSpectrumCalculator.calculateDistanceMeters(
                    it.latitude, it.longitude, marker.latitude, marker.longitude
                )
            }
            _selectedTowerInspection.value = SelectedTowerInspection(
                marker = marker,
                associatedSectors = sectors,
                userAssociations = userAssocs,
                distanceFromUserMeters = distance,
                visitCount = visits,
                firstVisitedMillis = firstVisit,
                lastVisitedMillis = lastVisit,
                isOfficialPhysicalStation = phys?.isVerifiedPhysical == true
            )
        }
    }

    fun clearSelectedTowerInspection() {
        _selectedTowerInspection.value = null
    }

    fun selectHandoverEventById(eventId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            _selectedHandoverInspection.value = dao.getConnectionEventById(eventId)
        }
    }

    fun clearSelectedHandoverInspection() {
        _selectedHandoverInspection.value = null
    }

    fun focusMapOnCoordinate(latitude: Double, longitude: Double) {
        _isFollowGpsEnabled.value = false
        _mapCameraFocusTarget.value = latitude to longitude
    }

    fun focusMapOnSessionRoute(sessionId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            _focusedRouteSessionId.value = sessionId
            val pts = dao.getRoutePointsForSession(sessionId)
            if (pts.isNotEmpty()) {
                val mid = pts[pts.size / 2]
                _isFollowGpsEnabled.value = false
                _mapCameraFocusTarget.value = mid.latitude to mid.longitude
                val currentLayers = preferencesState.value.mapLayers
                if (!currentLayers.showRecordedRoutes) {
                    preferencesRepository.updateMapLayers(currentLayers.copy(showRecordedRoutes = true))
                }
            } else {
                _statusBannerMessage.value = "No GPS route points were recorded for this session."
            }
        }
    }

    fun consumeMapCameraFocusTarget() {
        _mapCameraFocusTarget.value = null
    }

    // --- User-Confirmed Official Station Association for Unknown Cells ---

    fun confirmUnknownCellToStation(estimate: EstimatedTowerLocationEntity, stationId: String, notes: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val station = dao.getPhysicalStationById(stationId)
            if (station == null) {
                _statusBannerMessage.value = "Target official station $stationId not found in local database."
                return@launch
            }
            estimationEngine.confirmUserAssociation(estimate, station, notes)
            _statusBannerMessage.value = "Confirmed association: CID ${estimate.cellId} → ${station.stationId}."
            refreshVisibleMarkersInViewport()
            refreshDatabaseBreakdownStats()
        }
    }

    fun removeUserTowerAssociation(compositeCellKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            estimationEngine.removeUserAssociation(compositeCellKey)
            _statusBannerMessage.value = "Removed user-confirmed association for $compositeCellKey."
            refreshVisibleMarkersInViewport()
        }
    }

    // --- Monitoring Sessions Management ---

    fun startFreshMonitoringSession() {
        viewModelScope.launch {
            val prefs = preferencesState.value
            val id = historyManager.startNewSession(
                subscriptionId = prefs.selectedSubscriptionId,
                routeRecordingEnabled = prefs.routeRecordingEnabled
            )
            telephonyMonitor.resetGraphSession()
            _focusedRouteSessionId.value = id
            _statusBannerMessage.value = "Started new monitoring session #$id."
        }
    }

    fun renameMonitoringSession(sessionId: Long, newName: String) {
        viewModelScope.launch {
            historyManager.renameSession(sessionId, newName)
            _statusBannerMessage.value = "Renamed session to \"$newName\"."
        }
    }

    fun deleteMonitoringSession(sessionId: Long) {
        viewModelScope.launch {
            historyManager.deleteSessionComplete(sessionId)
            if (_focusedRouteSessionId.value == sessionId) {
                _focusedRouteSessionId.value = null
            }
            _statusBannerMessage.value = "Deleted monitoring session and associated route/events."
            refreshDatabaseBreakdownStats()
        }
    }

    // --- Analytics & Manual Speed Test ---

    fun updateAnalyticsFilter(filter: AnalyticsFilter) {
        _analyticsFilter.value = filter
    }

    fun startManualSpeedTest() {
        if (speedTestUiState.value.isRunning) return
        activeSpeedTestJob = viewModelScope.launch {
            val serverUrl = preferencesState.value.speedTestServerUrl
            val sessionId = CellWatchForegroundService.liveServiceState.value.activeSessionId
                ?: historyManager.getActiveSessionId()
            speedTestManager.runManualSpeedTest(
                serverBaseUrl = serverUrl,
                sessionId = sessionId,
                currentSnapshotProvider = { cellularSnapshot.value },
                currentTowerProvider = { resolvedServingTower.value },
                currentGpsProvider = { userGpsState.value }
            )
        }
    }

    fun cancelManualSpeedTest() {
        speedTestManager.cancelActiveTest()
        activeSpeedTestJob?.cancel()
        activeSpeedTestJob = null
    }

    fun deleteSpeedTestResult(testId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteSpeedTestResult(testId)
        }
    }

    // --- Background Monitoring Service Control ---

    fun toggleBackgroundMonitoringService(enable: Boolean) {
        val perms = checkCurrentPermissions()
        if (enable && !(perms.hasFineLocation || perms.hasCoarseLocation)) {
            _statusBannerMessage.value = "Grant Location permission before starting background monitoring."
            return
        }
        viewModelScope.launch {
            preferencesRepository.setBackgroundServiceActive(enable)
            if (enable) {
                CellWatchForegroundService.startService(appContext)
                _statusBannerMessage.value = "Background cellular monitoring service started."
            } else {
                CellWatchForegroundService.stopService(appContext)
                _statusBannerMessage.value = "Background monitoring service stopped."
            }
        }
    }

    // --- Preferences Mutators ---

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { preferencesRepository.setThemeMode(mode) }
    }

    fun setLanguageMode(mode: AppLanguageMode) {
        viewModelScope.launch { preferencesRepository.setLanguageMode(mode) }
    }

    fun setDistanceUnit(unit: DistanceUnit) {
        viewModelScope.launch { preferencesRepository.setDistanceUnit(unit) }
    }

    fun setMonitoringIntervalSeconds(seconds: Int) {
        viewModelScope.launch { preferencesRepository.setMonitoringIntervalSeconds(seconds) }
    }

    fun setGpsUpdateIntervalSeconds(seconds: Int) {
        viewModelScope.launch { preferencesRepository.setGpsUpdateIntervalSeconds(seconds) }
    }

    fun setMinGpsAccuracyMeters(meters: Int) {
        viewModelScope.launch { preferencesRepository.setMinGpsAccuracyMeters(meters) }
    }

    fun setRouteRecordingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setRouteRecordingEnabled(enabled)
            _statusBannerMessage.value = if (enabled) {
                "GPS travel route recording enabled."
            } else {
                "GPS travel route recording paused."
            }
        }
    }

    fun setLocationRecordingEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setLocationRecordingEnabled(enabled) }
    }

    fun setSelectedSubscriptionId(subId: Int) {
        viewModelScope.launch { preferencesRepository.setSelectedSubscriptionId(subId) }
    }

    fun setMonitorDualSimSimultaneously(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setMonitorDualSimSimultaneously(enabled) }
    }

    fun setDataRetentionDays(days: Int) {
        viewModelScope.launch {
            preferencesRepository.setDataRetentionDays(days)
            if (days > 0) applyDataRetentionPolicy(days)
        }
    }

    fun setOpenCellIdApiKey(apiKey: String) {
        viewModelScope.launch {
            preferencesRepository.setOpenCellIdApiKey(apiKey)
            _statusBannerMessage.value = "Saved OpenCelliD API token."
        }
    }

    fun setCustomMapStyleUrl(url: String) {
        viewModelScope.launch {
            preferencesRepository.setCustomMapStyleUrl(url)
            _statusBannerMessage.value = if (url.isBlank()) {
                "Reset to OpenFreeMap default vector styles."
            } else {
                "Updated custom MapLibre style URL."
            }
        }
    }

    fun setCustomRegisterSyncUrl(url: String) {
        viewModelScope.launch { preferencesRepository.setCustomRegisterSyncUrl(url) }
    }

    fun setSpeedTestServerUrl(url: String) {
        viewModelScope.launch {
            preferencesRepository.setSpeedTestServerUrl(url)
            _statusBannerMessage.value = "Updated speed test server endpoint."
        }
    }

    fun setShowConnectionLine(show: Boolean) {
        viewModelScope.launch { preferencesRepository.setShowConnectionLine(show) }
    }

    fun setOperatorFilter(mnc: String, visible: Boolean) {
        viewModelScope.launch { preferencesRepository.setOperatorFilter(mnc, visible) }
    }

    fun setEnableDemoPreviewData(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch {
            preferencesRepository.setEnableDemoPreviewData(enabled)
            _statusBannerMessage.value = if (enabled) {
                "Enabled Debug Preview Mode (clearly labeled [DEBUG PREVIEW])."
            } else {
                "Disabled Debug Preview Mode; displaying only real cellular & imported data."
            }
        }
    }

    fun setNrGnodebBitLength(bits: Int) {
        viewModelScope.launch { preferencesRepository.setNrGnodebBitLength(bits) }
    }

    fun updateNotificationPreferences(notif: NotificationAlertPreferences) {
        viewModelScope.launch { preferencesRepository.updateNotificationPreferences(notif) }
    }

    fun clearMapLibreTileCache() {
        viewModelScope.launch(Dispatchers.Main) {
            try {
                OfflineManager.getInstance(appContext).clearAmbientCache(object : OfflineManager.FileSourceCallback {
                    override fun onSuccess() {
                        _statusBannerMessage.value = "Cleared local MapLibre vector tile cache."
                    }

                    override fun onError(message: String) {
                        _statusBannerMessage.value = "Cache clear notice: $message"
                    }
                })
            } catch (e: Throwable) {
                _statusBannerMessage.value = "Unable to clear map cache: ${e.localizedMessage ?: "Error"}"
            }
        }
    }

    // --- Cancelable Database Imports (OpenCelliD, CRC, NCPHA) ---

    fun cancelActiveImport() {
        activeImportJob?.cancel()
        activeImportJob = null
        _isBusyImportingOrExporting.value = false
        _canCancelImport.value = false
        _statusBannerMessage.value = "Import cancelled by user."
    }

    fun downloadOpenCellIdBulgaria() {
        if (_isBusyImportingOrExporting.value) return
        activeImportJob = viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            _canCancelImport.value = true
            try {
                val apiKey = preferencesState.value.openCellIdApiKey
                val currentCell = cellularSnapshot.value?.primaryServingCell
                val result = towerDataProvider.downloadOpenCellIdBulgariaDataset(
                    apiKey = apiKey,
                    currentServingCell = currentCell,
                    nrGnodebBitLength = preferencesState.value.nrGnodebBitLength,
                    onProgress = { progressMsg -> _statusBannerMessage.value = progressMsg }
                )
                _statusBannerMessage.value = result.message
            } catch (_: CancellationException) {
                _statusBannerMessage.value = "OpenCelliD import cancelled."
            } finally {
                _isBusyImportingOrExporting.value = false
                _canCancelImport.value = false
                refreshVisibleMarkersInViewport()
                refreshDatabaseBreakdownStats()
            }
        }
    }

    fun lookupCurrentCellViaOpenCellId() {
        val apiKey = preferencesState.value.openCellIdApiKey
        val servingCell = cellularSnapshot.value?.primaryServingCell
        if (apiKey.isBlank()) {
            _statusBannerMessage.value = "Configure your OpenCelliD API key in Settings first."
            return
        }
        if (servingCell == null || !servingCell.compositeIdentity.isValid) {
            _statusBannerMessage.value = "No valid serving cell identity to query."
            return
        }
        viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            val res = towerDataProvider.queryAndCacheSingleOpenCellId(apiKey, servingCell)
            _statusBannerMessage.value = res.message
            _isBusyImportingOrExporting.value = false
            val resolved = resolutionEngine.resolveServingTower(
                servingCell = servingCell,
                userGps = userGpsState.value,
                includeDemoPreview = BuildConfig.DEBUG && preferencesState.value.enableDemoPreviewData
            )
            _resolvedServingTower.value = resolved
            refreshVisibleMarkersInViewport()
            refreshDatabaseBreakdownStats()
        }
    }

    fun importLocalDatasetFile(uri: Uri, targetSource: TowerDataSource, fileNameHint: String? = null) {
        if (_isBusyImportingOrExporting.value) return
        activeImportJob = viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            _canCancelImport.value = true
            _statusBannerMessage.value = "Importing ${targetSource.displayName} dataset..."
            try {
                val result = towerDataProvider.importLocalDatasetUri(
                    uri = uri,
                    targetSource = targetSource,
                    fileNameHint = fileNameHint,
                    nrGnodebBitLength = preferencesState.value.nrGnodebBitLength,
                    onProgress = { msg -> _statusBannerMessage.value = msg }
                )
                _statusBannerMessage.value = result.message
            } catch (_: CancellationException) {
                _statusBannerMessage.value = "Dataset import cancelled."
            } finally {
                _isBusyImportingOrExporting.value = false
                _canCancelImport.value = false
                refreshVisibleMarkersInViewport()
                refreshDatabaseBreakdownStats()
            }
        }
    }

    fun syncCustomRegisterEndpoint(targetSource: TowerDataSource) {
        if (_isBusyImportingOrExporting.value) return
        val url = preferencesState.value.customRegisterSyncUrl
        activeImportJob = viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            _canCancelImport.value = true
            try {
                val result = towerDataProvider.syncFromCustomEndpointUrl(
                    endpointUrl = url,
                    targetSource = targetSource,
                    nrGnodebBitLength = preferencesState.value.nrGnodebBitLength,
                    onProgress = { msg -> _statusBannerMessage.value = msg }
                )
                _statusBannerMessage.value = result.message
            } catch (_: CancellationException) {
                _statusBannerMessage.value = "Endpoint sync cancelled."
            } finally {
                _isBusyImportingOrExporting.value = false
                _canCancelImport.value = false
                refreshVisibleMarkersInViewport()
                refreshDatabaseBreakdownStats()
            }
        }
    }

    // --- Export, Backup & Restore ---

    fun exportConnectionHistory(uri: Uri, format: HistoryExportFormat, sessionId: Long? = null) {
        viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            val res = exportBackupManager.exportConnectionHistory(appContext, uri, format, sessionId)
            _statusBannerMessage.value = res.fold(
                onSuccess = { count -> "Exported $count records to ${format.label}." },
                onFailure = { err -> "Export failed: ${err.localizedMessage ?: "Error"}" }
            )
            _isBusyImportingOrExporting.value = false
        }
    }

    fun createFullLocalBackup(uri: Uri) {
        viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            val res = exportBackupManager.createFullLocalBackup(appContext, uri)
            _statusBannerMessage.value = res.fold(
                onSuccess = { s ->
                    "Backup saved: ${s.sessionsRestored} sessions, ${s.eventsRestored} events, ${s.routePointsRestored} route pts, ${s.speedTestsRestored} speed tests."
                },
                onFailure = { err -> "Backup failed: ${err.localizedMessage ?: "Error"}" }
            )
            _isBusyImportingOrExporting.value = false
        }
    }

    fun restoreFullLocalBackup(uri: Uri) {
        viewModelScope.launch {
            _isBusyImportingOrExporting.value = true
            val res = exportBackupManager.restoreFullLocalBackup(appContext, uri)
            _statusBannerMessage.value = res.fold(
                onSuccess = { s ->
                    "Backup restored: ${s.sessionsRestored} sessions, ${s.eventsRestored} events, ${s.routePointsRestored} route pts, ${s.associationsRestored} associations."
                },
                onFailure = { err -> "Restore failed: ${err.localizedMessage ?: "Invalid backup"}" }
            )
            _isBusyImportingOrExporting.value = false
            refreshVisibleMarkersInViewport()
            refreshDatabaseBreakdownStats()
        }
    }

    // --- Local Privacy & Data Retention Controls ---

    private suspend fun applyDataRetentionPolicy(days: Int) {
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * 86_400_000L
        dao.deleteConnectionEventsOlderThan(cutoff)
        dao.deleteMeasurementsOlderThan(cutoff)
        dao.deleteRoutePointsOlderThan(cutoff)
        dao.deleteSpeedTestsOlderThan(cutoff)
        dao.deleteSessionsOlderThan(cutoff)
    }

    fun clearConnectionHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearAllConnectionHistory()
            dao.clearAllSessions()
            _statusBannerMessage.value = "Cleared all local connection history & sessions."
            refreshDatabaseBreakdownStats()
        }
    }

    fun clearRecordedRoutes() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearAllRoutePoints()
            _statusBannerMessage.value = "Cleared all recorded GPS routes."
            refreshDatabaseBreakdownStats()
        }
    }

    fun clearSpeedTestHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearAllSpeedTests()
            _statusBannerMessage.value = "Cleared all speed test history."
        }
    }

    fun clearDiscoveredMeasurementsAndEstimates() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearAllMeasurements()
            dao.clearAllEstimates()
            _statusBannerMessage.value = "Cleared all collected RF measurements and estimated cell locations."
            refreshVisibleMarkersInViewport()
            refreshDatabaseBreakdownStats()
        }
    }

    fun deleteImportedTowersBySource(source: TowerDataSource) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deletePhysicalStationsBySource(source.code)
            dao.deleteCellsBySource(source.code)
            val existingMeta = dao.getDataSourceMetadataByCode(source.code)
            if (existingMeta != null) {
                dao.upsertDataSourceMetadata(
                    existingMeta.copy(
                        recordCount = 0,
                        lastImportTimestampMillis = null,
                        statusNote = "Purged local records (ready for re-import)"
                    )
                )
            }
            _statusBannerMessage.value = "Deleted local ${source.displayName} records (user observations preserved)."
            refreshVisibleMarkersInViewport()
            refreshDatabaseBreakdownStats()
        }
    }

    private fun checkCurrentPermissions(): PermissionStatusState {
        val fine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val phone = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val bgLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false

        return PermissionStatusState(
            hasFineLocation = fine,
            hasCoarseLocation = coarse,
            hasPhoneState = phone,
            hasBackgroundLocation = bgLocation,
            hasPostNotifications = notif,
            isIgnoringBatteryOptimizations = ignoringBattery
        )
    }

    override fun onCleared() {
        activeImportJob?.cancel()
        speedTestManager.cancelActiveTest()
        activeSpeedTestJob?.cancel()
        telephonyMonitor.release()
        gpsManager.stopLocationUpdates()
        super.onCleared()
    }
}
