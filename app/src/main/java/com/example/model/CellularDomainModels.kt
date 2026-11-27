package com.example.model

import androidx.compose.ui.graphics.Color
import com.example.ui.theme.ConfidenceCrowdsourcedBlue
import com.example.ui.theme.ConfidenceEstimatedAmber
import com.example.ui.theme.ConfidenceUnresolvedSlate
import com.example.ui.theme.ConfidenceVerifiedEmerald
import com.example.ui.theme.OperatorA1Red
import com.example.ui.theme.OperatorA1RedLight
import com.example.ui.theme.OperatorOtherSlate
import com.example.ui.theme.OperatorVivacomOrange
import com.example.ui.theme.OperatorVivacomOrangeLight
import com.example.ui.theme.OperatorYettelGreen
import com.example.ui.theme.OperatorYettelGreenLight
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.ui.theme.SignalGood
import com.example.ui.theme.SignalPoor
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TelemetryIndigo
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Supported Bulgarian Mobile Network Operators with strict leading-zero MNC preservation.
 */
enum class BulgarianOperator(
    val mcc: String,
    val mnc: String,
    val displayName: String,
    val shortName: String,
    val hexColor: String,
    val primaryColor: Color,
    val lightColor: Color
) {
    A1(
        mcc = "284",
        mnc = "01",
        displayName = "A1 Bulgaria",
        shortName = "A1 BG",
        hexColor = "#E11D48",
        primaryColor = OperatorA1Red,
        lightColor = OperatorA1RedLight
    ),
    VIVACOM(
        mcc = "284",
        mnc = "03",
        displayName = "Vivacom",
        shortName = "Vivacom",
        hexColor = "#EA580C",
        primaryColor = OperatorVivacomOrange,
        lightColor = OperatorVivacomOrangeLight
    ),
    YETTEL(
        mcc = "284",
        mnc = "05",
        displayName = "Yettel Bulgaria",
        shortName = "Yettel",
        hexColor = "#16A34A",
        primaryColor = OperatorYettelGreen,
        lightColor = OperatorYettelGreenLight
    ),
    OTHER(
        mcc = "284",
        mnc = "00",
        displayName = "Other / Unknown",
        shortName = "Unknown",
        hexColor = "#64748B",
        primaryColor = OperatorOtherSlate,
        lightColor = OperatorOtherSlate
    );

    companion object {
        fun normalizeMnc(rawMnc: String?, rawMcc: String? = "284"): String {
            if (rawMnc.isNullOrBlank()) return "Unavailable"
            val trimmed = rawMnc.trim()
            val intVal = trimmed.toIntOrNull() ?: return trimmed
            return if (intVal in 0..99 && trimmed.length <= 2) {
                String.format("%02d", intVal)
            } else {
                trimmed
            }
        }

        fun fromMccMnc(mcc: String?, mnc: String?, operatorLabel: String? = null): BulgarianOperator {
            val cleanMcc = mcc?.trim() ?: ""
            val cleanMnc = normalizeMnc(mnc, cleanMcc)
            if (cleanMcc == "284" || cleanMcc.isEmpty()) {
                when (cleanMnc) {
                    "01" -> return A1
                    "03" -> return VIVACOM
                    "05" -> return YETTEL
                }
            }
            val label = operatorLabel?.lowercase() ?: ""
            return when {
                label.contains("a1") || label.contains("mtel") || label.contains("mobiltel") -> A1
                label.contains("vivacom") || label.contains("btc") -> VIVACOM
                label.contains("yettel") || label.contains("telenor") || label.contains("globul") -> YETTEL
                else -> OTHER
            }
        }
    }
}

enum class RadioAccessTech(
    val code: String,
    val label: String,
    val generation: String,
    val hexColor: String
) {
    GSM("GSM", "GSM / 2G", "2G", "#94A3B8"),
    UMTS("UMTS", "UMTS / 3G", "3G", "#F59E0B"),
    LTE("LTE", "LTE / 4G", "4G", "#38BDF8"),
    LTE_CA("LTE_CA", "LTE-A / 4G+", "4G+", "#0284C7"),
    NR_NSA("NR_NSA", "5G NSA (LTE+NR)", "5G NSA", "#8B5CF6"),
    NR_SA("NR_SA", "5G SA (Standalone)", "5G SA", "#10B981"),
    NO_SERVICE("NO_SERVICE", "No Cellular Service", "No Svc", "#EF4444"),
    UNKNOWN("UNKNOWN", "Unavailable", "Unknown", "#64748B");

    companion object {
        fun fromCode(code: String?): RadioAccessTech {
            return entries.firstOrNull {
                it.code.equals(code, ignoreCase = true) ||
                    it.label.equals(code, ignoreCase = true) ||
                    it.generation.equals(code, ignoreCase = true)
            } ?: UNKNOWN
        }
    }
}

enum class LocationConfidence(
    val code: String,
    val label: String,
    val description: String,
    val badgeColor: Color
) {
    VERIFIED_OFFICIAL(
        code = "VERIFIED_OFFICIAL",
        label = "Verified Physical Station",
        description = "Registered physical base station location from official Bulgarian register (CRC / NCPHA).",
        badgeColor = ConfidenceVerifiedEmerald
    ),
    USER_CONFIRMED(
        code = "USER_CONFIRMED",
        label = "User-Confirmed Association",
        description = "Cellular identity manually confirmed by the user against an official registered physical base station.",
        badgeColor = TelemetryCyan
    ),
    CROWDSOURCED_ESTIMATE(
        code = "CROWDSOURCED_ESTIMATE",
        label = "Crowdsourced Cell Location",
        description = "Estimated cellular coordinate from OpenCelliD dataset; represents sector centroid rather than exact mast.",
        badgeColor = ConfidenceCrowdsourcedBlue
    ),
    APP_ESTIMATED(
        code = "APP_ESTIMATED",
        label = "App-Calculated Estimate",
        description = "Calculated locally by BG CellWatch from spatially distributed GPS, RF signal, and Timing Advance measurements.",
        badgeColor = ConfidenceEstimatedAmber
    ),
    UNRESOLVED(
        code = "UNRESOLVED",
        label = "Unresolved Location",
        description = "Cell identity is not yet in the local database and has insufficient spatially distributed measurements.",
        badgeColor = ConfidenceUnresolvedSlate
    );

    companion object {
        fun fromCode(code: String?): LocationConfidence {
            return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: UNRESOLVED
        }
    }
}

enum class TowerDataSource(val code: String, val displayName: String, val isOfficialPhysical: Boolean) {
    CRC_OFFICIAL("CRC", "CRC Official Register", true),
    NCPHA_OFFICIAL("NCPHA", "NCPHA Public EMF Register", true),
    USER_CONFIRMED("USER_CONFIRMED", "User-Confirmed Official Association", true),
    OPENCELLID("OPENCELLID", "OpenCelliD (CC BY-SA 4.0)", false),
    APP_DISCOVERY("APP_ESTIMATE", "BG CellWatch Field Discovery", false),
    PREVIEW_SANDBOX("DEMO_PREVIEW", "Debug Preview Reference", false),
    UNKNOWN("UNKNOWN", "Unresolved", false);

    companion object {
        fun fromCode(code: String?): TowerDataSource {
            return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: UNKNOWN
        }
    }
}

/**
 * Granular cellular handover / state-change taxonomy (Section 8).
 * Distinguishes physical tower handovers (only when proven distinct physical stations)
 * from serving cell changes, sector switches, band switches, 5G NSA attach/detach,
 * RAT changes, operator changes, and connectivity loss/recovery.
 */
enum class HandoverType(val code: String, val label: String) {
    INITIAL("INITIAL", "Initial Lock"),
    SECTOR_SWITCH("SECTOR_SWITCH", "Sector Switch (Same Station)"),
    STATION_SWITCH("STATION_SWITCH", "Physical Tower Handover"),
    SERVING_CELL_CHANGE("SERVING_CELL_CHANGE", "Serving Cell Change"),
    BAND_CHANGE("BAND_CHANGE", "Frequency Band Switch"),
    RAT_CHANGE("RAT_CHANGE", "Technology Handover"),
    NR_NSA_CONNECTED("NR_NSA_CONNECTED", "5G NSA Connected"),
    NR_NSA_DISCONNECTED("NR_NSA_DISCONNECTED", "5G NSA Disconnected"),
    OPERATOR_CHANGE("OPERATOR_CHANGE", "Operator Changed"),
    CONNECTIVITY_LOST("CONNECTIVITY_LOST", "Cellular Service Lost"),
    CONNECTIVITY_REGAINED("CONNECTIVITY_REGAINED", "Cellular Service Regained");

    companion object {
        fun fromCode(code: String?): HandoverType {
            return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: INITIAL
        }
    }
}

enum class ActiveNetworkTransport(val label: String) {
    CELLULAR("Cellular Data"),
    WIFI("Wi-Fi"),
    ETHERNET("Ethernet"),
    NONE("Offline (No Internet)"),
    OTHER("Other Network")
}

data class InternetConnectivityState(
    val isInternetAvailable: Boolean = false,
    val activeTransport: ActiveNetworkTransport = ActiveNetworkTransport.NONE,
    val isMetered: Boolean = false,
    val downstreamBandwidthKbps: Int? = null
)

/**
 * Active SIM / eSIM subscription descriptor.
 * Strictly omits sensitive identifiers such as IMSI, ICCID, and phone numbers.
 */
data class SimSubscriptionInfo(
    val subscriptionId: Int,
    val simSlotIndex: Int,
    val displayName: String,
    val carrierName: String,
    val mcc: String,
    val mnc: String,
    val operator: BulgarianOperator,
    val isEmbeddedEsim: Boolean,
    val isDefaultData: Boolean
)

/**
 * Composite cellular identity key used for deterministic matching without relying on PCI or nearest distance.
 */
data class CompositeCellIdentity(
    val mcc: String,
    val mnc: String,
    val rat: String, // GSM, UMTS, LTE, NR
    val tacOrLac: Int?,
    val cellId: Long?
) {
    val isValid: Boolean
        get() = mcc.isNotBlank() &&
            mcc != "Unavailable" &&
            mnc != "Unavailable" &&
            cellId != null &&
            cellId > 0L &&
            cellId != Int.MAX_VALUE.toLong() &&
            cellId != Long.MAX_VALUE

    fun toCompositeKey(): String {
        val cleanMnc = BulgarianOperator.normalizeMnc(mnc, mcc)
        val normalizedRat = normalizeRatCode(rat)
        val area = tacOrLac ?: -1
        val cid = cellId ?: -1L
        return "${mcc.trim()}-$cleanMnc-$normalizedRat-$area-$cid"
    }

    fun toGlobalCellIdentity(): String {
        val cleanMnc = BulgarianOperator.normalizeMnc(mnc, mcc)
        return "${mcc.trim()}-$cleanMnc-${cellId ?: "Unavailable"}"
    }

    companion object {
        fun normalizeRatCode(raw: String): String {
            return when (raw.uppercase()) {
                "LTE_CA", "4G", "4G+", "LTE" -> "LTE"
                "NR_NSA", "NR_SA", "5G", "5G NSA", "5G SA", "NR" -> "NR"
                "UMTS", "WCDMA", "HSPA", "3G" -> "UMTS"
                "GSM", "EDGE", "GPRS", "2G" -> "GSM"
                else -> raw.uppercase()
            }
        }
    }
}

data class FrequencyInfo(
    val bandNumber: Int?,
    val bandName: String,
    val downlinkFreqMhz: Double?,
    val uplinkFreqMhz: Double? = null,
    val arfcnValue: Int?,
    val arfcnType: String, // EARFCN, NR-ARFCN, UARFCN, ARFCN
    val bandwidthKhz: Int?,
    val duplexMode: String = "Unavailable", // FDD, TDD, Unavailable
    val frequencyRange: String = "Unavailable" // FR1 (Sub-6 GHz), FR2 (mmWave), Legacy
) {
    val formattedDownlink: String
        get() = if (downlinkFreqMhz != null) String.format("%.1f MHz", downlinkFreqMhz) else "Unavailable"

    val formattedUplink: String
        get() = if (uplinkFreqMhz != null) String.format("%.1f MHz", uplinkFreqMhz) else "Unavailable"

    val formattedFrequency: String
        get() = formattedDownlink

    val formattedBandwidth: String
        get() = when {
            bandwidthKhz == null || bandwidthKhz <= 0 || bandwidthKhz == Int.MAX_VALUE -> "Unavailable"
            bandwidthKhz >= 1000 -> "${bandwidthKhz / 1000} MHz"
            else -> "$bandwidthKhz kHz"
        }

    val shortBandCode: String
        get() = when {
            bandName.startsWith("B") -> bandName.substringBefore(" ")
            bandName.startsWith("n") -> bandName.substringBefore(" ")
            bandName.startsWith("UMTS B") -> "3G " + bandName.removePrefix("UMTS ").substringBefore(" ")
            bandName.contains("900") -> "GSM900"
            bandName.contains("1800") -> "DCS1800"
            else -> bandName
        }
}

/**
 * Represents a single decoded serving or secondary cell (e.g. LTE anchor + NR secondary in 5G NSA).
 */
data class LiveCellMeasurement(
    val subscriptionId: Int = -1,
    val isRegistered: Boolean,
    val isSecondaryServing: Boolean,
    val connectionStatusLabel: String = if (isRegistered) "Primary Serving" else "Neighbor",
    val rat: RadioAccessTech,
    val mcc: String,
    val mnc: String,
    val operatorName: String,
    val operator: BulgarianOperator,
    val cellId: Long?,
    val tacOrLac: Int?,
    val pciOrPscOrBsic: Int?,
    val derivedEnodebId: Long?,
    val derivedGnodebId: Long?,
    val gnodebBitLengthUsed: Int?,
    val sectorId: Int?,
    val arfcn: Int?,
    val frequencyInfo: FrequencyInfo,
    val signalDbm: Int?,
    val rsrp: Int?,
    val rsrq: Int?,
    val rssi: Int?,
    val sinr: Int?,
    val cqi: Int? = null,
    val csiRsrp: Int? = null,
    val csiRsrq: Int? = null,
    val csiSinr: Int? = null,
    val timingAdvance: Int?,
    val asuLevel: Int,
    val signalLevelBars: Int, // 0..4
    val timestampMillis: Long,
    val measurementAgeMillis: Long? = null,
    val measurementSource: String = "TelephonyManager.CellInfo"
) {
    val compositeIdentity: CompositeCellIdentity
        get() = CompositeCellIdentity(
            mcc = mcc,
            mnc = mnc,
            rat = when (rat) {
                RadioAccessTech.LTE, RadioAccessTech.LTE_CA -> "LTE"
                RadioAccessTech.NR_NSA, RadioAccessTech.NR_SA -> "NR"
                RadioAccessTech.UMTS -> "UMTS"
                RadioAccessTech.GSM -> "GSM"
                else -> "UNKNOWN"
            },
            tacOrLac = tacOrLac,
            cellId = cellId
        )

    val signalQualityColor: Color
        get() = RfSpectrumCalculator.signalColorFor(rat, signalDbm)
}

data class NeighborCellMeasurement(
    val rat: RadioAccessTech,
    val operatorName: String = "Unavailable",
    val operator: BulgarianOperator = BulgarianOperator.OTHER,
    val mcc: String = "Unavailable",
    val mnc: String = "Unavailable",
    val pciOrPsc: Int?,
    val arfcn: Int?,
    val bandLabel: String,
    val downlinkFreqMhz: Double? = null,
    val signalDbm: Int?,
    val rsrq: Int?,
    val tacOrLac: Int?,
    val cellId: Long?,
    val isRegistered: Boolean = false,
    val isSecondaryServing: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis(),
    val resolvedLatitude: Double? = null,
    val resolvedLongitude: Double? = null,
    val resolvedDistanceMeters: Double? = null,
    val resolvedStationId: String? = null
)

/**
 * Full snapshot of current cellular state, supporting Dual SIM and 5G NSA dual-connectivity.
 */
data class CellularSnapshot(
    val subscriptionId: Int = -1,
    val primaryServingCell: LiveCellMeasurement?,
    val secondaryNrCell: LiveCellMeasurement?,
    val effectiveTechnology: RadioAccessTech,
    val displayOverrideNote: String?,
    val is5gIconWithoutNrCellInfo: Boolean,
    val carrierAggregationStatus: String = "Unavailable",
    val neighbors: List<NeighborCellMeasurement>,
    val simOperatorName: String,
    val networkOperatorName: String,
    val isRoaming: Boolean,
    val timestampMillis: Long,
    val isPreviewDemoMode: Boolean = false,
    val serviceStateSummary: String = "IN_SERVICE",
    val dataConnectionStateLabel: String = "CONNECTED",
    val voiceNetworkTypeLabel: String = "Unavailable",
    val internetState: InternetConnectivityState = InternetConnectivityState()
)

data class UserGpsState(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val altitudeMeters: Double?,
    val speedMetersPerSec: Float?,
    val timestampMillis: Long,
    val isMockOrFallback: Boolean = false
)

data class ResolvedTowerMatch(
    val stationId: String,
    val compositeKey: String,
    val operator: BulgarianOperator,
    val rat: String,
    val latitude: Double,
    val longitude: Double,
    val address: String?,
    val city: String?,
    val cellId: Long?,
    val tacOrLac: Int?,
    val enbOrGnbId: Long?,
    val sectorId: Int?,
    val pci: Int?,
    val bandLabel: String?,
    val confidence: LocationConfidence,
    val dataSource: TowerDataSource,
    val uncertaintyRadiusMeters: Int,
    val distanceFromUserMeters: Double?,
    val samplesCount: Int,
    val technicalNotes: String?,
    val azimuthDegrees: Float? = null,
    val beamwidthDegrees: Float? = null,
    val isAzimuthEstimated: Boolean = true,
    val isDemoPreview: Boolean = false
)

// --- Real-Time Signal Graph Models (Section 10) ---

enum class SignalGraphMetric(val label: String, val unit: String) {
    SIGNAL_STRENGTH("Signal / RSRP", "dBm"),
    RSRQ("RSRQ", "dB"),
    SINR("SINR", "dB"),
    RSSI("RSSI", "dBm"),
    TIMING_ADVANCE("Timing Advance", "TA")
}

enum class SignalGraphTimeRange(val label: String, val windowMillis: Long?) {
    SEC_30("30s", 30_000L),
    MIN_1("1m", 60_000L),
    MIN_5("5m", 300_000L),
    MIN_15("15m", 900_000L),
    HOUR_1("1h", 3_600_000L),
    SESSION("Session", null)
}

data class SignalGraphPoint(
    val timestampMillis: Long,
    val lteOrPrimaryDbm: Int?,
    val nrSecondaryDbm: Int?,
    val lteRsrq: Int?,
    val nrRsrq: Int?,
    val lteSinr: Int?,
    val nrSinr: Int?,
    val rssi: Int?,
    val timingAdvance: Int?,
    val rat: RadioAccessTech,
    val bandCode: String?,
    val cellCompositeKey: String?,
    val isCellChangeMarker: Boolean = false
)

data class SignalSeriesStats(
    val current: Double?,
    val min: Double?,
    val max: Double?,
    val average: Double?,
    val median: Double?
)

// --- Map Layer & Filter Models (Sections 3, 6, 7) ---

enum class RouteColorMode(val code: String, val label: String) {
    SIGNAL_STRENGTH("SIGNAL", "Signal Strength"),
    PHYSICAL_STATION("STATION", "Physical Station"),
    CELLULAR_SECTOR("SECTOR", "Cellular Sector"),
    TECHNOLOGY("RAT", "Technology"),
    OPERATOR("OPERATOR", "Operator"),
    FREQUENCY_BAND("BAND", "Frequency Band");

    companion object {
        fun fromCode(code: String?): RouteColorMode =
            entries.firstOrNull { it.code == code } ?: SIGNAL_STRENGTH
    }
}

enum class HeatmapMetric(val code: String, val label: String, val unit: String) {
    SIGNAL_STRENGTH("RSRP", "Signal Strength (RSRP/dBm)", "dBm"),
    SIGNAL_QUALITY("RSRQ", "Signal Quality (RSRQ)", "dB"),
    SINR("SINR", "SINR", "dB"),
    DENSITY("DENSITY", "Measurement Density", "pts");

    companion object {
        fun fromCode(code: String?): HeatmapMetric =
            entries.firstOrNull { it.code == code } ?: SIGNAL_STRENGTH
    }
}

data class MapLayerConfig(
    val showOfficialStations: Boolean = true,
    val showCrowdsourcedCells: Boolean = true,
    val showEstimatedLocations: Boolean = true,
    val showServingCellsAndLines: Boolean = true,
    val showNeighboringCells: Boolean = true,
    val showPreviouslyConnectedCells: Boolean = true,
    val showRecordedRoutes: Boolean = true,
    val showSignalHeatmap: Boolean = false,
    val showCoverageAreas: Boolean = false,
    val showAntennaSectors: Boolean = true
)

data class MapFilterState(
    val showA1: Boolean = true,
    val showVivacom: Boolean = true,
    val showYettel: Boolean = true,
    val enabledRats: Set<RadioAccessTech> = setOf(
        RadioAccessTech.GSM,
        RadioAccessTech.UMTS,
        RadioAccessTech.LTE,
        RadioAccessTech.LTE_CA,
        RadioAccessTech.NR_NSA,
        RadioAccessTech.NR_SA
    ),
    val selectedBands: Set<String> = emptySet(), // empty = All bands
    val onlyVerifiedLocations: Boolean = false,
    val onlyEstimatedLocations: Boolean = false,
    val onlyPreviouslyVisited: Boolean = false,
    val heatmapMetric: HeatmapMetric = HeatmapMetric.SIGNAL_STRENGTH,
    val routeColorMode: RouteColorMode = RouteColorMode.SIGNAL_STRENGTH,
    val heatmapDateRangeDays: Int = 30 // 0 = All time
)

enum class DistanceUnit(val code: String, val label: String) {
    METRIC("METRIC", "Metric (m / km)"),
    IMPERIAL("IMPERIAL", "Imperial (ft / mi)");

    companion object {
        fun fromCode(code: String?): DistanceUnit =
            entries.firstOrNull { it.code == code } ?: METRIC
    }
}

enum class AppLanguageMode(val code: String, val label: String) {
    SYSTEM("SYSTEM", "System Default"),
    ENGLISH("en", "English"),
    BULGARIAN("bg", "Български");

    companion object {
        fun fromCode(code: String?): AppLanguageMode =
            entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

enum class NeighborSortOption(val label: String) {
    SIGNAL_DESC("Strongest Signal"),
    RAT("Technology"),
    FREQUENCY("Frequency"),
    OPERATOR("Operator")
}

/**
 * RF & Geographic calculation utilities for Bulgarian spectrum allocations (3GPP TS 36.101 & TS 38.101)
 */
object RfSpectrumCalculator {

    fun deriveLteEnodebId(eci: Long?): Long? {
        if (eci == null || eci <= 0L || eci >= Int.MAX_VALUE.toLong()) return null
        return eci shr 8
    }

    fun deriveLteSectorId(eci: Long?): Int? {
        if (eci == null || eci <= 0L || eci >= Int.MAX_VALUE.toLong()) return null
        return (eci and 0xFFL).toInt()
    }

    fun deriveNrGnodebId(nci: Long?, gnbBitLength: Int = 24): Long? {
        if (nci == null || nci <= 0L || nci == Long.MAX_VALUE) return null
        val clampedBits = gnbBitLength.coerceIn(22, 32)
        val sectorBits = 36 - clampedBits
        return nci shr sectorBits
    }

    fun deriveNrSectorId(nci: Long?, gnbBitLength: Int = 24): Int? {
        if (nci == null || nci <= 0L || nci == Long.MAX_VALUE) return null
        val clampedBits = gnbBitLength.coerceIn(22, 32)
        val sectorBits = 36 - clampedBits
        val mask = (1L shl sectorBits) - 1L
        return (nci and mask).toInt()
    }

    /**
     * Approximate distance in meters from LTE Timing Advance (1 TA = 16 * Ts ≈ 78.125 meters).
     */
    fun lteTimingAdvanceToMeters(ta: Int?): Int? {
        if (ta == null || ta < 0 || ta > 1282 || ta == Int.MAX_VALUE) return null
        return (ta * 78.125).toInt()
    }

    /**
     * Decode LTE EARFCN to 3GPP Band, Downlink Frequency, Uplink Frequency (standard duplex spacing),
     * Duplex Mode (FDD/TDD), and Frequency Range.
     */
    fun decodeLteEarfcn(earfcn: Int?, bandwidthKhz: Int?): FrequencyInfo {
        if (earfcn == null || earfcn <= 0 || earfcn == Int.MAX_VALUE) {
            return FrequencyInfo(null, "Unavailable", null, null, null, "EARFCN", bandwidthKhz)
        }
        data class LteBandSpec(
            val band: Int,
            val name: String,
            val fDlLow: Double,
            val duplexOffsetMhz: Double?, // UL = DL - offset for FDD; null/0 for TDD
            val nOffsDl: Int,
            val range: IntRange,
            val duplex: String
        )
        val specs = listOf(
            LteBandSpec(1, "B1 (2100 MHz)", 2110.0, 190.0, 0, 0..599, "FDD"),
            LteBandSpec(3, "B3 (1800 MHz)", 1805.0, 95.0, 1200, 1200..1949, "FDD"),
            LteBandSpec(7, "B7 (2600 MHz)", 2620.0, 120.0, 2750, 2750..3449, "FDD"),
            LteBandSpec(8, "B8 (900 MHz)", 925.0, 45.0, 3450, 3450..3799, "FDD"),
            LteBandSpec(20, "B20 (800 MHz DD)", 791.0, -41.0, 6150, 6150..6449, "FDD"), // B20 reverse duplex: UL 832-862 (+41 MHz)
            LteBandSpec(28, "B28 (700 MHz)", 758.0, 55.0, 9210, 9210..9659, "FDD"),
            LteBandSpec(38, "B38 (2600 TDD)", 2570.0, 0.0, 37750, 37750..38249, "TDD"),
            LteBandSpec(40, "B40 (2300 TDD)", 2300.0, 0.0, 38650, 38650..39649, "TDD")
        )
        val matched = specs.firstOrNull { earfcn in it.range }
        return if (matched != null) {
            val dlFreq = matched.fDlLow + 0.1 * (earfcn - matched.nOffsDl)
            val ulFreq = matched.duplexOffsetMhz?.let { offset ->
                if (matched.duplex == "TDD") dlFreq else dlFreq - offset
            }
            FrequencyInfo(
                bandNumber = matched.band,
                bandName = matched.name,
                downlinkFreqMhz = dlFreq,
                uplinkFreqMhz = ulFreq,
                arfcnValue = earfcn,
                arfcnType = "EARFCN",
                bandwidthKhz = bandwidthKhz,
                duplexMode = matched.duplex,
                frequencyRange = "E-UTRA Sub-6 GHz"
            )
        } else {
            FrequencyInfo(null, "LTE EARFCN $earfcn", null, null, earfcn, "EARFCN", bandwidthKhz)
        }
    }

    /**
     * Decode 5G NR-ARFCN using 3GPP TS 38.101 global frequency raster.
     */
    fun decodeNrArfcn(nrarfcn: Int?, bandwidthKhz: Int? = null): FrequencyInfo {
        if (nrarfcn == null || nrarfcn <= 0 || nrarfcn == Int.MAX_VALUE) {
            return FrequencyInfo(null, "Unavailable", null, null, null, "NR-ARFCN", bandwidthKhz)
        }
        val freqMhz = when {
            nrarfcn in 0..599999 -> 0.005 * nrarfcn
            nrarfcn in 600000..2016666 -> 3000.0 + 0.015 * (nrarfcn - 600000)
            nrarfcn in 2016667..3279165 -> 24250.08 + 0.060 * (nrarfcn - 2016667)
            else -> null
        }
        val freqRange = when {
            freqMhz == null -> "Unavailable"
            freqMhz >= 24250.0 -> "FR2 (mmWave)"
            else -> "FR1 (Sub-6 GHz)"
        }
        data class NrBandInfo(val band: Int?, val name: String, val duplex: String, val ulOffsetMhz: Double?)
        val info = when {
            nrarfcn in 620000..653333 -> NrBandInfo(78, "n78 (3500 MHz C-Band)", "TDD", 0.0)
            nrarfcn in 422000..434000 -> NrBandInfo(1, "n1 (2100 MHz DSS)", "FDD", 190.0)
            nrarfcn in 361000..376000 -> NrBandInfo(3, "n3 (1800 MHz DSS)", "FDD", 95.0)
            nrarfcn in 524000..538000 -> NrBandInfo(7, "n7 (2600 MHz)", "FDD", 120.0)
            nrarfcn in 151600..160600 -> NrBandInfo(28, "n28 (700 MHz)", "FDD", 55.0)
            nrarfcn in 185000..192000 -> NrBandInfo(8, "n8 (900 MHz)", "FDD", 45.0)
            nrarfcn in 2054166..2104165 -> NrBandInfo(258, "n258 (26 GHz mmWave)", "TDD", 0.0)
            else -> NrBandInfo(null, "NR-ARFCN $nrarfcn", "Unavailable", null)
        }
        val ulFreq = if (freqMhz != null && info.ulOffsetMhz != null) {
            if (info.duplex == "TDD") freqMhz else freqMhz - info.ulOffsetMhz
        } else {
            null
        }
        return FrequencyInfo(
            bandNumber = info.band,
            bandName = info.name,
            downlinkFreqMhz = freqMhz,
            uplinkFreqMhz = ulFreq,
            arfcnValue = nrarfcn,
            arfcnType = "NR-ARFCN",
            bandwidthKhz = bandwidthKhz,
            duplexMode = info.duplex,
            frequencyRange = freqRange
        )
    }

    /**
     * Decode 3G UARFCN (Bulgarian UMTS 900 Band VIII and UMTS 2100 Band I).
     */
    fun decodeUmtsUarfcn(uarfcn: Int?): FrequencyInfo {
        if (uarfcn == null || uarfcn <= 0 || uarfcn == Int.MAX_VALUE) {
            return FrequencyInfo(null, "Unavailable", null, null, null, "UARFCN", 5000)
        }
        return when (uarfcn) {
            in 10562..10838 -> {
                val dl = uarfcn * 0.2
                FrequencyInfo(1, "UMTS B1 (2100 MHz)", dl, dl - 190.0, uarfcn, "UARFCN", 5000, "FDD", "UTRA Sub-6 GHz")
            }
            in 2937..3088 -> {
                val dl = 340.0 + uarfcn * 0.2
                FrequencyInfo(8, "UMTS B8 (900 MHz)", dl, dl - 45.0, uarfcn, "UARFCN", 5000, "FDD", "UTRA Sub-6 GHz")
            }
            else -> FrequencyInfo(null, "UMTS UARFCN $uarfcn", null, null, uarfcn, "UARFCN", 5000, "FDD", "UTRA")
        }
    }

    /**
     * Decode 2G GSM ARFCN (900 MHz E-GSM and 1800 MHz DCS).
     */
    fun decodeGsmArfcn(arfcn: Int?): FrequencyInfo {
        if (arfcn == null || arfcn < 0 || arfcn == Int.MAX_VALUE) {
            return FrequencyInfo(null, "Unavailable", null, null, null, "ARFCN", 200)
        }
        return when (arfcn) {
            in 1..124 -> {
                val dl = 935.0 + 0.2 * arfcn
                FrequencyInfo(900, "GSM 900", dl, dl - 45.0, arfcn, "ARFCN", 200, "FDD", "GERAN")
            }
            0 -> FrequencyInfo(900, "E-GSM 900", 935.0, 890.0, arfcn, "ARFCN", 200, "FDD", "GERAN")
            in 975..1023 -> {
                val dl = 935.0 + 0.2 * (arfcn - 1024)
                FrequencyInfo(900, "E-GSM 900", dl, dl - 45.0, arfcn, "ARFCN", 200, "FDD", "GERAN")
            }
            in 512..885 -> {
                val dl = 1805.2 + 0.2 * (arfcn - 512)
                FrequencyInfo(1800, "DCS 1800", dl, dl - 95.0, arfcn, "ARFCN", 200, "FDD", "GERAN")
            }
            else -> FrequencyInfo(null, "GSM ARFCN $arfcn", null, null, arfcn, "ARFCN", 200, "FDD", "GERAN")
        }
    }

    /**
     * Technology-specific signal color scale (Section 6).
     * Never treats LTE RSRP, NR SS-RSRP, UMTS RSCP, and GSM RSSI as identical scales.
     */
    fun signalColorFor(rat: RadioAccessTech, dbm: Int?): Color {
        if (dbm == null) return ConfidenceUnresolvedSlate
        return when (rat) {
            RadioAccessTech.LTE, RadioAccessTech.LTE_CA -> when {
                dbm >= -80 -> SignalExcellent
                dbm >= -90 -> SignalGood
                dbm >= -100 -> TelemetryCyan
                dbm >= -110 -> SignalFair
                else -> SignalPoor
            }
            RadioAccessTech.NR_NSA, RadioAccessTech.NR_SA -> when {
                dbm >= -80 -> SignalExcellent
                dbm >= -92 -> SignalGood
                dbm >= -102 -> TelemetryIndigo
                dbm >= -112 -> SignalFair
                else -> SignalPoor
            }
            RadioAccessTech.UMTS -> when {
                dbm >= -75 -> SignalExcellent
                dbm >= -85 -> SignalGood
                dbm >= -95 -> SignalFair
                else -> SignalPoor
            }
            RadioAccessTech.GSM -> when {
                dbm >= -70 -> SignalExcellent
                dbm >= -85 -> SignalGood
                dbm >= -95 -> SignalFair
                else -> SignalPoor
            }
            else -> ConfidenceUnresolvedSlate
        }
    }

    fun signalHexColorFor(ratCode: String, dbm: Int?): String {
        if (dbm == null) return "#64748B"
        val rat = RadioAccessTech.fromCode(ratCode)
        return when (rat) {
            RadioAccessTech.LTE, RadioAccessTech.LTE_CA -> when {
                dbm >= -80 -> "#22C55E" // Excellent
                dbm >= -90 -> "#84CC16" // Good
                dbm >= -100 -> "#EAB308" // Moderate
                dbm >= -110 -> "#F97316" // Weak
                else -> "#EF4444" // Very weak
            }
            RadioAccessTech.NR_NSA, RadioAccessTech.NR_SA -> when {
                dbm >= -80 -> "#10B981"
                dbm >= -92 -> "#84CC16"
                dbm >= -102 -> "#EAB308"
                dbm >= -112 -> "#F97316"
                else -> "#EF4444"
            }
            RadioAccessTech.UMTS -> when {
                dbm >= -75 -> "#22C55E"
                dbm >= -85 -> "#84CC16"
                dbm >= -95 -> "#EAB308"
                dbm >= -105 -> "#F97316"
                else -> "#EF4444"
            }
            else -> when {
                dbm >= -70 -> "#22C55E"
                dbm >= -85 -> "#84CC16"
                dbm >= -95 -> "#EAB308"
                dbm >= -103 -> "#F97316"
                else -> "#EF4444"
            }
        }
    }

    fun calculateDistanceMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }

    /**
     * Computes initial compass bearing (0..360 deg) from point 1 to point 2.
     */
    fun calculateBearingDegrees(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /**
     * Destination coordinate given start point, bearing in degrees, and distance in meters.
     */
    fun destinationPoint(
        lat: Double,
        lon: Double,
        bearingDegrees: Double,
        distanceMeters: Double
    ): Pair<Double, Double> {
        val r = 6371000.0
        val delta = distanceMeters / r
        val theta = Math.toRadians(bearingDegrees)
        val phi1 = Math.toRadians(lat)
        val lambda1 = Math.toRadians(lon)
        val phi2 = kotlin.math.asin(
            sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta)
        )
        val lambda2 = lambda1 + atan2(
            sin(theta) * sin(delta) * cos(phi1),
            cos(delta) - sin(phi1) * sin(phi2)
        )
        return Math.toDegrees(phi2) to Math.toDegrees(lambda2)
    }

    fun formatDistance(meters: Double?, unit: DistanceUnit = DistanceUnit.METRIC): String {
        if (meters == null || meters.isNaN() || meters < 0) return "Unavailable"
        return when (unit) {
            DistanceUnit.METRIC -> if (meters < 1000.0) {
                "${meters.toInt()} m"
            } else {
                String.format("%.2f km", meters / 1000.0)
            }
            DistanceUnit.IMPERIAL -> {
                val feet = meters * 3.28084
                if (feet < 1000.0) {
                    "${feet.toInt()} ft"
                } else {
                    String.format("%.2f mi", meters / 1609.344)
                }
            }
        }
    }

    fun computeStats(values: List<Double>): SignalSeriesStats {
        if (values.isEmpty()) return SignalSeriesStats(null, null, null, null, null)
        val sorted = values.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        return SignalSeriesStats(
            current = values.last(),
            min = sorted.first(),
            max = sorted.last(),
            average = values.average(),
            median = median
        )
    }
}
