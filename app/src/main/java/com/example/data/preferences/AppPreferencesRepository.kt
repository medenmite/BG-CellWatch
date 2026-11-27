package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppLanguageMode
import com.example.model.DistanceUnit
import com.example.model.HeatmapMetric
import com.example.model.MapLayerConfig
import com.example.model.RouteColorMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "bg_cellwatch_settings")

enum class AppThemeMode(val code: String, val label: String) {
    DARK("DARK", "Dark (Precision RF Default)"),
    LIGHT("LIGHT", "Light (Daylight Field)"),
    SYSTEM("SYSTEM", "Follow System");

    companion object {
        fun fromCode(code: String?): AppThemeMode {
            return entries.firstOrNull { it.code == code } ?: DARK
        }
    }
}

/**
 * Independent user-configurable handover & connectivity notification preferences.
 * All toggles default strictly to `false` (off by default) to prevent intrusive notifications.
 */
data class NotificationAlertPreferences(
    val notifyServingCellChange: Boolean = false,
    val notifyTowerHandover: Boolean = false,
    val notify4g5gSwitch: Boolean = false,
    val notifyUnknownCell: Boolean = false,
    val notifyConnectivityChange: Boolean = false
)

data class UserPreferencesState(
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val languageMode: AppLanguageMode = AppLanguageMode.SYSTEM,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val monitoringIntervalSeconds: Int = 5,
    val gpsUpdateIntervalSeconds: Int = 5,
    val minGpsAccuracyMeters: Int = 45,
    val routeRecordingEnabled: Boolean = false,
    val locationRecordingEnabled: Boolean = true,
    val selectedSubscriptionId: Int = -1, // -1 = Default/Active Data SIM
    val monitorDualSimSimultaneously: Boolean = false,
    val dataRetentionDays: Int = 0, // 0 = Keep indefinitely
    val openCellIdApiKey: String = "",
    val customMapStyleUrl: String = "",
    val customRegisterSyncUrl: String = "",
    val speedTestServerUrl: String = DEFAULT_SPEED_TEST_SERVER,
    val showConnectionLine: Boolean = true,
    val showOperatorA1: Boolean = true,
    val showOperatorVivacom: Boolean = true,
    val showOperatorYettel: Boolean = true,
    val enableDemoPreviewData: Boolean = false,
    val nrGnodebBitLength: Int = 24,
    val isBackgroundServiceActive: Boolean = false,
    val mapLayers: MapLayerConfig = MapLayerConfig(),
    val routeColorMode: RouteColorMode = RouteColorMode.SIGNAL_STRENGTH,
    val heatmapMetric: HeatmapMetric = HeatmapMetric.SIGNAL_STRENGTH,
    val notifications: NotificationAlertPreferences = NotificationAlertPreferences()
) {
    companion object {
        const val DEFAULT_LIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
        const val DEFAULT_DARK_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"
        const val DEFAULT_SPEED_TEST_SERVER = "https://speed.cloudflare.com"
    }

    fun resolveMapStyleUrl(isDarkTheme: Boolean): String {
        if (customMapStyleUrl.isNotBlank() &&
            (customMapStyleUrl.startsWith("https://") || customMapStyleUrl.startsWith("http://"))
        ) {
            return customMapStyleUrl.trim()
        }
        return if (isDarkTheme) DEFAULT_DARK_STYLE_URL else DEFAULT_LIGHT_STYLE_URL
    }
}

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val LANGUAGE_MODE = stringPreferencesKey("language_mode")
        val DISTANCE_UNIT = stringPreferencesKey("distance_unit")
        val MONITORING_INTERVAL_SEC = intPreferencesKey("monitoring_interval_sec")
        val GPS_INTERVAL_SEC = intPreferencesKey("gps_interval_sec")
        val MIN_GPS_ACCURACY_M = intPreferencesKey("min_gps_accuracy_m")
        val ROUTE_RECORDING_ENABLED = booleanPreferencesKey("route_recording_enabled")
        val LOCATION_RECORDING_ENABLED = booleanPreferencesKey("location_recording_enabled")
        val SELECTED_SUB_ID = intPreferencesKey("selected_sub_id")
        val DUAL_SIM_SIMULTANEOUS = booleanPreferencesKey("dual_sim_simultaneous")
        val DATA_RETENTION_DAYS = intPreferencesKey("data_retention_days")
        val OPENCELLID_API_KEY = stringPreferencesKey("opencellid_api_key")
        val CUSTOM_MAP_STYLE_URL = stringPreferencesKey("custom_map_style_url")
        val CUSTOM_REGISTER_SYNC_URL = stringPreferencesKey("custom_register_sync_url")
        val SPEED_TEST_SERVER_URL = stringPreferencesKey("speed_test_server_url")
        val SHOW_CONNECTION_LINE = booleanPreferencesKey("show_connection_line")
        val SHOW_OP_A1 = booleanPreferencesKey("show_op_a1")
        val SHOW_OP_VIVACOM = booleanPreferencesKey("show_op_vivacom")
        val SHOW_OP_YETTEL = booleanPreferencesKey("show_op_yettel")
        val ENABLE_DEMO_PREVIEW = booleanPreferencesKey("enable_demo_preview")
        val NR_GNB_BIT_LENGTH = intPreferencesKey("nr_gnb_bit_length")
        val IS_BG_SERVICE_ACTIVE = booleanPreferencesKey("is_bg_service_active")

        // Map Layers
        val LAYER_OFFICIAL = booleanPreferencesKey("layer_official")
        val LAYER_CROWDSOURCED = booleanPreferencesKey("layer_crowdsourced")
        val LAYER_ESTIMATED = booleanPreferencesKey("layer_estimated")
        val LAYER_SERVING = booleanPreferencesKey("layer_serving")
        val LAYER_NEIGHBORS = booleanPreferencesKey("layer_neighbors")
        val LAYER_VISITED = booleanPreferencesKey("layer_visited")
        val LAYER_ROUTES = booleanPreferencesKey("layer_routes")
        val LAYER_HEATMAP = booleanPreferencesKey("layer_heatmap")
        val LAYER_COVERAGE = booleanPreferencesKey("layer_coverage")
        val LAYER_SECTORS = booleanPreferencesKey("layer_sectors")
        val ROUTE_COLOR_MODE = stringPreferencesKey("route_color_mode")
        val HEATMAP_METRIC = stringPreferencesKey("heatmap_metric")

        // Optional Handover Notifications (ALL false by default)
        val NOTIFY_SERVING_CHANGE = booleanPreferencesKey("notify_serving_change")
        val NOTIFY_TOWER_HANDOVER = booleanPreferencesKey("notify_tower_handover")
        val NOTIFY_4G_5G_SWITCH = booleanPreferencesKey("notify_4g_5g_switch")
        val NOTIFY_UNKNOWN_CELL = booleanPreferencesKey("notify_unknown_cell")
        val NOTIFY_CONNECTIVITY = booleanPreferencesKey("notify_connectivity")
    }

    val preferencesFlow: Flow<UserPreferencesState> = context.dataStore.data.map { prefs ->
        val showConnLine = prefs[Keys.SHOW_CONNECTION_LINE] ?: true
        UserPreferencesState(
            themeMode = AppThemeMode.fromCode(prefs[Keys.THEME_MODE]),
            languageMode = AppLanguageMode.fromCode(prefs[Keys.LANGUAGE_MODE]),
            distanceUnit = DistanceUnit.fromCode(prefs[Keys.DISTANCE_UNIT]),
            monitoringIntervalSeconds = prefs[Keys.MONITORING_INTERVAL_SEC] ?: 5,
            gpsUpdateIntervalSeconds = prefs[Keys.GPS_INTERVAL_SEC] ?: (prefs[Keys.MONITORING_INTERVAL_SEC] ?: 5),
            minGpsAccuracyMeters = (prefs[Keys.MIN_GPS_ACCURACY_M] ?: 45).coerceIn(10, 200),
            routeRecordingEnabled = prefs[Keys.ROUTE_RECORDING_ENABLED] ?: false,
            locationRecordingEnabled = prefs[Keys.LOCATION_RECORDING_ENABLED] ?: true,
            selectedSubscriptionId = prefs[Keys.SELECTED_SUB_ID] ?: -1,
            monitorDualSimSimultaneously = prefs[Keys.DUAL_SIM_SIMULTANEOUS] ?: false,
            dataRetentionDays = prefs[Keys.DATA_RETENTION_DAYS] ?: 0,
            openCellIdApiKey = prefs[Keys.OPENCELLID_API_KEY] ?: "",
            customMapStyleUrl = prefs[Keys.CUSTOM_MAP_STYLE_URL] ?: "",
            customRegisterSyncUrl = prefs[Keys.CUSTOM_REGISTER_SYNC_URL] ?: "",
            speedTestServerUrl = prefs[Keys.SPEED_TEST_SERVER_URL]?.takeIf { it.isNotBlank() }
                ?: UserPreferencesState.DEFAULT_SPEED_TEST_SERVER,
            showConnectionLine = showConnLine,
            showOperatorA1 = prefs[Keys.SHOW_OP_A1] ?: true,
            showOperatorVivacom = prefs[Keys.SHOW_OP_VIVACOM] ?: true,
            showOperatorYettel = prefs[Keys.SHOW_OP_YETTEL] ?: true,
            enableDemoPreviewData = prefs[Keys.ENABLE_DEMO_PREVIEW] ?: false,
            nrGnodebBitLength = (prefs[Keys.NR_GNB_BIT_LENGTH] ?: 24).coerceIn(22, 32),
            isBackgroundServiceActive = prefs[Keys.IS_BG_SERVICE_ACTIVE] ?: false,
            mapLayers = MapLayerConfig(
                showOfficialStations = prefs[Keys.LAYER_OFFICIAL] ?: true,
                showCrowdsourcedCells = prefs[Keys.LAYER_CROWDSOURCED] ?: true,
                showEstimatedLocations = prefs[Keys.LAYER_ESTIMATED] ?: true,
                showServingCellsAndLines = prefs[Keys.LAYER_SERVING] ?: showConnLine,
                showNeighboringCells = prefs[Keys.LAYER_NEIGHBORS] ?: true,
                showPreviouslyConnectedCells = prefs[Keys.LAYER_VISITED] ?: true,
                showRecordedRoutes = prefs[Keys.LAYER_ROUTES] ?: true,
                showSignalHeatmap = prefs[Keys.LAYER_HEATMAP] ?: false,
                showCoverageAreas = prefs[Keys.LAYER_COVERAGE] ?: false,
                showAntennaSectors = prefs[Keys.LAYER_SECTORS] ?: true
            ),
            routeColorMode = RouteColorMode.fromCode(prefs[Keys.ROUTE_COLOR_MODE]),
            heatmapMetric = HeatmapMetric.fromCode(prefs[Keys.HEATMAP_METRIC]),
            notifications = NotificationAlertPreferences(
                notifyServingCellChange = prefs[Keys.NOTIFY_SERVING_CHANGE] ?: false,
                notifyTowerHandover = prefs[Keys.NOTIFY_TOWER_HANDOVER] ?: false,
                notify4g5gSwitch = prefs[Keys.NOTIFY_4G_5G_SWITCH] ?: false,
                notifyUnknownCell = prefs[Keys.NOTIFY_UNKNOWN_CELL] ?: false,
                notifyConnectivityChange = prefs[Keys.NOTIFY_CONNECTIVITY] ?: false
            )
        )
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.code }
    }

    suspend fun setLanguageMode(mode: AppLanguageMode) {
        context.dataStore.edit { it[Keys.LANGUAGE_MODE] = mode.code }
    }

    suspend fun setDistanceUnit(unit: DistanceUnit) {
        context.dataStore.edit { it[Keys.DISTANCE_UNIT] = unit.code }
    }

    suspend fun setMonitoringIntervalSeconds(seconds: Int) {
        context.dataStore.edit { it[Keys.MONITORING_INTERVAL_SEC] = seconds.coerceIn(2, 60) }
    }

    suspend fun setGpsUpdateIntervalSeconds(seconds: Int) {
        context.dataStore.edit { it[Keys.GPS_INTERVAL_SEC] = seconds.coerceIn(2, 60) }
    }

    suspend fun setMinGpsAccuracyMeters(meters: Int) {
        context.dataStore.edit { it[Keys.MIN_GPS_ACCURACY_M] = meters.coerceIn(10, 200) }
    }

    suspend fun setRouteRecordingEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ROUTE_RECORDING_ENABLED] = enabled }
    }

    suspend fun setLocationRecordingEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LOCATION_RECORDING_ENABLED] = enabled }
    }

    suspend fun setSelectedSubscriptionId(subId: Int) {
        context.dataStore.edit { it[Keys.SELECTED_SUB_ID] = subId }
    }

    suspend fun setMonitorDualSimSimultaneously(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DUAL_SIM_SIMULTANEOUS] = enabled }
    }

    suspend fun setDataRetentionDays(days: Int) {
        context.dataStore.edit { it[Keys.DATA_RETENTION_DAYS] = days.coerceAtLeast(0) }
    }

    suspend fun setOpenCellIdApiKey(apiKey: String) {
        context.dataStore.edit { it[Keys.OPENCELLID_API_KEY] = apiKey.trim() }
    }

    suspend fun setCustomMapStyleUrl(url: String) {
        context.dataStore.edit { it[Keys.CUSTOM_MAP_STYLE_URL] = url.trim() }
    }

    suspend fun setCustomRegisterSyncUrl(url: String) {
        context.dataStore.edit { it[Keys.CUSTOM_REGISTER_SYNC_URL] = url.trim() }
    }

    suspend fun setSpeedTestServerUrl(url: String) {
        context.dataStore.edit {
            it[Keys.SPEED_TEST_SERVER_URL] = url.trim().ifBlank { UserPreferencesState.DEFAULT_SPEED_TEST_SERVER }
        }
    }

    suspend fun setShowConnectionLine(show: Boolean) {
        context.dataStore.edit {
            it[Keys.SHOW_CONNECTION_LINE] = show
            it[Keys.LAYER_SERVING] = show
        }
    }

    suspend fun setOperatorFilter(operatorMnc: String, visible: Boolean) {
        context.dataStore.edit { prefs ->
            when (operatorMnc) {
                "01" -> prefs[Keys.SHOW_OP_A1] = visible
                "03" -> prefs[Keys.SHOW_OP_VIVACOM] = visible
                "05" -> prefs[Keys.SHOW_OP_YETTEL] = visible
            }
        }
    }

    suspend fun setEnableDemoPreviewData(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ENABLE_DEMO_PREVIEW] = enabled }
    }

    suspend fun setNrGnodebBitLength(bits: Int) {
        context.dataStore.edit { it[Keys.NR_GNB_BIT_LENGTH] = bits.coerceIn(22, 32) }
    }

    suspend fun setBackgroundServiceActive(active: Boolean) {
        context.dataStore.edit { it[Keys.IS_BG_SERVICE_ACTIVE] = active }
    }

    suspend fun updateMapLayers(config: MapLayerConfig) {
        context.dataStore.edit {
            it[Keys.LAYER_OFFICIAL] = config.showOfficialStations
            it[Keys.LAYER_CROWDSOURCED] = config.showCrowdsourcedCells
            it[Keys.LAYER_ESTIMATED] = config.showEstimatedLocations
            it[Keys.LAYER_SERVING] = config.showServingCellsAndLines
            it[Keys.SHOW_CONNECTION_LINE] = config.showServingCellsAndLines
            it[Keys.LAYER_NEIGHBORS] = config.showNeighboringCells
            it[Keys.LAYER_VISITED] = config.showPreviouslyConnectedCells
            it[Keys.LAYER_ROUTES] = config.showRecordedRoutes
            it[Keys.LAYER_HEATMAP] = config.showSignalHeatmap
            it[Keys.LAYER_COVERAGE] = config.showCoverageAreas
            it[Keys.LAYER_SECTORS] = config.showAntennaSectors
        }
    }

    suspend fun setRouteColorMode(mode: RouteColorMode) {
        context.dataStore.edit { it[Keys.ROUTE_COLOR_MODE] = mode.code }
    }

    suspend fun setHeatmapMetric(metric: HeatmapMetric) {
        context.dataStore.edit { it[Keys.HEATMAP_METRIC] = metric.code }
    }

    suspend fun updateNotificationPreferences(notif: NotificationAlertPreferences) {
        context.dataStore.edit {
            it[Keys.NOTIFY_SERVING_CHANGE] = notif.notifyServingCellChange
            it[Keys.NOTIFY_TOWER_HANDOVER] = notif.notifyTowerHandover
            it[Keys.NOTIFY_4G_5G_SWITCH] = notif.notify4g5gSwitch
            it[Keys.NOTIFY_UNKNOWN_CELL] = notif.notifyUnknownCell
            it[Keys.NOTIFY_CONNECTIVITY] = notif.notifyConnectivityChange
        }
    }
}
