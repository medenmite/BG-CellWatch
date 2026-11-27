package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Physical Base Station entity (CRC / NCPHA verified physical masts or grouped multi-sector sites).
 * Kept strictly separate from individual cellular coverage sector estimates.
 */
@Entity(
    tableName = "physical_stations",
    indices = [
        Index(value = ["latitude", "longitude"]),
        Index(value = ["operatorMcc", "operatorMnc"]),
        Index(value = ["sourceCode"]),
        Index(value = ["externalStationCode"])
    ]
)
data class PhysicalStationEntity(
    @PrimaryKey
    val stationId: String,
    val externalStationCode: String?,
    val operatorMcc: String, // "284"
    val operatorMnc: String, // "01", "03", "05" (leading zero preserved)
    val operatorName: String,
    val latitude: Double,
    val longitude: Double,
    val address: String?,
    val city: String?,
    val supportedRats: String, // e.g., "LTE,NR" or "GSM,UMTS,LTE,NR"
    val sourceCode: String, // CRC, NCPHA, OPENCELLID, APP_ESTIMATE, DEMO_PREVIEW
    val confidenceCode: String, // VERIFIED_OFFICIAL, CROWDSOURCED_ESTIMATE, APP_ESTIMATED
    val technicalInfo: String?,
    val isVerifiedPhysical: Boolean,
    val isDemoPreview: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Individual Cellular Sector Identity entity (OpenCelliD / imported cell sector records).
 * Multiple cells can belong to the same physical station.
 */
@Entity(
    tableName = "cellular_identities",
    indices = [
        Index(value = ["mcc", "mnc", "rat", "tacOrLac", "cellId"]),
        Index(value = ["mcc", "mnc", "rat", "cellId"]),
        Index(value = ["mcc", "mnc", "enbOrGnbId"]),
        Index(value = ["latitude", "longitude"]),
        Index(value = ["linkedStationId"])
    ]
)
data class CellularIdentityEntity(
    @PrimaryKey
    val compositeKey: String, // "284-05-LTE-1201-51200257"
    val mcc: String,
    val mnc: String, // "01", "03", "05"
    val rat: String, // GSM, UMTS, LTE, NR
    val tacOrLac: Int,
    val cellId: Long,
    val enbOrGnbId: Long?,
    val sectorId: Int?,
    val pci: Int?,
    val arfcn: Int?,
    val bandLabel: String?,
    val latitude: Double,
    val longitude: Double,
    val rangeMeters: Int,
    val samplesCount: Int,
    val changeable: Int,
    val sourceCode: String, // OPENCELLID, CRC, NCPHA, APP_ESTIMATE, DEMO_PREVIEW
    val confidenceCode: String,
    val linkedStationId: String?,
    val isDemoPreview: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis(),
    // Phase 2 fields: directional sector metadata & observation timestamps
    val azimuthDegrees: Float? = null,
    val beamwidthDegrees: Float? = null,
    val isAzimuthEstimated: Boolean = true,
    val firstObservedMillis: Long = 0L,
    val lastObservedMillis: Long = 0L
)

/**
 * Explicit relationship table mapping individual Cellular Sectors to Physical Base Stations
 * along with association evidence and confidence.
 */
@Entity(
    tableName = "station_cell_relations",
    primaryKeys = ["stationId", "cellCompositeKey"],
    indices = [
        Index(value = ["stationId"]),
        Index(value = ["cellCompositeKey"])
    ]
)
data class StationCellRelationEntity(
    val stationId: String,
    val cellCompositeKey: String,
    val relationEvidence: String, // "EXACT_STATION_CODE", "ENB_SECTOR_GROUP", "PROXIMITY_OPERATOR_MATCH", "USER_CONFIRMED"
    val confidenceScore: Float,
    val createdAtMillis: Long = System.currentTimeMillis()
)

/**
 * Automatic Connection History event recorded whenever the serving cellular identity or state changes.
 */
@Entity(
    tableName = "connection_events",
    indices = [
        Index(value = ["startTimestampMillis"]),
        Index(value = ["compositeCellKey"]),
        Index(value = ["operatorMnc", "networkTechnology"])
    ]
)
data class ConnectionEventEntity(
    @PrimaryKey(autoGenerate = true)
    val eventId: Long = 0L,
    val startTimestampMillis: Long,
    val endTimestampMillis: Long,
    val durationMillis: Long,
    val operatorMcc: String,
    val operatorMnc: String,
    val operatorName: String,
    val networkTechnology: String, // GSM / 2G, UMTS / 3G, LTE / 4G, LTE-A / 4G+, 5G NSA (LTE+NR), 5G SA (Standalone), No Cellular Service
    val compositeCellKey: String,
    val cellId: Long?,
    val tacOrLac: Int?,
    val pci: Int?,
    val enbOrGnbId: Long?,
    val sectorId: Int?,
    val arfcn: Int?,
    val bandLabel: String?,
    val frequencyMhz: Double?,
    val signalDbm: Int?,
    val rsrp: Int?,
    val rsrq: Int?,
    val rssi: Int?,
    val sinr: Int?,
    val timingAdvance: Int?,
    val stationId: String?,
    val towerLatitude: Double?,
    val towerLongitude: Double?,
    val towerAddress: String?,
    val userLatitude: Double?,
    val userLongitude: Double?,
    val gpsAccuracyMeters: Float?,
    val distanceToTowerMeters: Double?,
    val locationConfidenceCode: String,
    val locationSourceCode: String,
    val handoverTypeCode: String, // INITIAL, SECTOR_SWITCH, STATION_SWITCH, SERVING_CELL_CHANGE, BAND_CHANGE, RAT_CHANGE, NR_NSA_CONNECTED, NR_NSA_DISCONNECTED, OPERATOR_CHANGE, CONNECTIVITY_LOST, CONNECTIVITY_REGAINED
    // Phase 2 fields: session linkage, Dual SIM subscription, and before/after handover comparison
    val sessionId: Long? = null,
    val subscriptionId: Int = -1,
    val previousCellKey: String? = null,
    val previousStationId: String? = null,
    val previousRat: String? = null,
    val previousSignalDbm: Int? = null
)

/**
 * Individual geo-referenced RF signal measurement collected for discovering unknown cellular locations
 * and rendering real-data signal strength heatmaps.
 */
@Entity(
    tableName = "signal_measurements",
    indices = [
        Index(value = ["compositeCellKey"]),
        Index(value = ["timestampMillis"])
    ]
)
data class SignalMeasurementEntity(
    @PrimaryKey(autoGenerate = true)
    val measurementId: Long = 0L,
    val compositeCellKey: String,
    val mcc: String,
    val mnc: String,
    val rat: String,
    val tacOrLac: Int?,
    val cellId: Long,
    val enbOrGnbId: Long?,
    val pci: Int?,
    val arfcn: Int?,
    val bandLabel: String?,
    val userLatitude: Double,
    val userLongitude: Double,
    val gpsAccuracyMeters: Float,
    val signalDbm: Int,
    val rsrp: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val timingAdvance: Int?,
    val timestampMillis: Long,
    // Phase 2 fields
    val sessionId: Long? = null,
    val subscriptionId: Int = -1
)

/**
 * Estimated tower location computed by BG CellWatch from spatially distributed signal measurements.
 * Never overwrites a verified official station location.
 */
@Entity(
    tableName = "estimated_tower_locations",
    indices = [
        Index(value = ["mcc", "mnc"]),
        Index(value = ["enbOrGnbId"]),
        Index(value = ["isResolvedEstimate"])
    ]
)
data class EstimatedTowerLocationEntity(
    @PrimaryKey
    val compositeCellKey: String,
    val mcc: String,
    val mnc: String,
    val rat: String,
    val tacOrLac: Int?,
    val cellId: Long,
    val enbOrGnbId: Long?,
    val pci: Int?,
    val bandLabel: String?,
    val estimatedLatitude: Double?,
    val estimatedLongitude: Double?,
    val uncertaintyRadiusMeters: Int,
    val confidenceIndicator: String, // UNRESOLVED, LOW, MEDIUM, HIGH
    val sampleCount: Int,
    val distinctSpreadMeters: Double,
    val maxSignalDbm: Int,
    val minTimingAdvance: Int?,
    val nearbyOfficialStationId: String?,
    val algorithmSummary: String,
    val isResolvedEstimate: Boolean,
    val updatedAtMillis: Long = System.currentTimeMillis(),
    // Phase 2 fields: stationary-clustered distinct locations, observation window, estimated azimuth, user confirmation
    val distinctLocationCount: Int = 0,
    val firstObservedMillis: Long = 0L,
    val latestObservedMillis: Long = 0L,
    val estimatedAzimuthDegrees: Float? = null,
    val estimatedBeamwidthDegrees: Float? = null,
    val userConfirmedStationId: String? = null
)

/**
 * Metadata tracking external data sources, last sync/import timestamps, record counts, and attribution.
 */
@Entity(tableName = "data_source_metadata")
data class DataSourceMetadataEntity(
    @PrimaryKey
    val sourceCode: String, // OPENCELLID, CRC, NCPHA, APP_ESTIMATE, DEMO_PREVIEW
    val displayName: String,
    val recordCount: Int,
    val lastImportTimestampMillis: Long?,
    val sourceUrlOrFileName: String?,
    val licenseAttribution: String,
    val statusNote: String
)

// --- Phase 2 New Entities ---

/**
 * Monitoring session grouping connection events, route points, and RF observations.
 * Supports graceful crash/interruption recovery (`INTERRUPTED`) without inventing duration.
 */
@Entity(
    tableName = "monitoring_sessions",
    indices = [
        Index(value = ["startTimestampMillis"]),
        Index(value = ["status"])
    ]
)
data class MonitoringSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val sessionId: Long = 0L,
    val name: String,
    val startTimestampMillis: Long,
    val endTimestampMillis: Long?,
    val durationMillis: Long,
    val status: String, // ACTIVE, COMPLETED, INTERRUPTED
    val subscriptionId: Int = -1,
    val observationCount: Int = 0,
    val servingCellChangesCount: Int = 0,
    val uniqueCellsCount: Int = 0,
    val uniqueStationsCount: Int = 0,
    val gpsDistanceMeters: Double = 0.0,
    val avgSignalDbm: Double? = null,
    val routeRecordingEnabled: Boolean = false
)

/**
 * Optional recorded GPS travel route point tagged with serving RF metadata and handover markers.
 */
@Entity(
    tableName = "route_points",
    indices = [
        Index(value = ["sessionId", "timestampMillis"]),
        Index(value = ["timestampMillis"])
    ]
)
data class RoutePointEntity(
    @PrimaryKey(autoGenerate = true)
    val pointId: Long = 0L,
    val sessionId: Long,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val operatorMcc: String,
    val operatorMnc: String,
    val rat: String,
    val compositeCellKey: String?,
    val stationId: String?,
    val bandLabel: String?,
    val signalDbm: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val isHandoverPoint: Boolean = false,
    val handoverEventId: Long? = null,
    val gpsTimeDeltaMillis: Long? = null
)

/**
 * Manual user-initiated network speed test result tagged with verified transport (Cellular vs Wi-Fi)
 * and serving cellular context.
 */
@Entity(
    tableName = "speed_test_results",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["compositeCellKey"])
    ]
)
data class SpeedTestResultEntity(
    @PrimaryKey(autoGenerate = true)
    val testId: Long = 0L,
    val sessionId: Long? = null,
    val timestampMillis: Long,
    val serverUrl: String,
    val activeTransport: String, // CELLULAR, WIFI, ETHERNET, OTHER
    val isCellularVerified: Boolean,
    val downloadMbps: Double?,
    val uploadMbps: Double?,
    val latencyMs: Double?,
    val jitterMs: Double?,
    val packetLossPercent: Double?,
    val subscriptionId: Int = -1,
    val operatorMcc: String?,
    val operatorMnc: String?,
    val operatorName: String?,
    val networkTechnology: String?,
    val compositeCellKey: String?,
    val stationId: String?,
    val bandLabel: String?,
    val signalDbm: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val latitude: Double?,
    val longitude: Double?,
    val cellChangedDuringTest: Boolean = false,
    val endCompositeCellKey: String? = null
)

/**
 * User-confirmed association linking an unresolved/discovered cellular identity to an official
 * registered physical base station without mutating official station coordinates.
 */
@Entity(
    tableName = "user_tower_associations",
    indices = [
        Index(value = ["stationId"])
    ]
)
data class UserTowerAssociationEntity(
    @PrimaryKey
    val compositeCellKey: String,
    val stationId: String,
    val operatorMcc: String,
    val operatorMnc: String,
    val rat: String,
    val cellId: Long,
    val tacOrLac: Int?,
    val confirmedAtMillis: Long = System.currentTimeMillis(),
    val notes: String? = null
)
