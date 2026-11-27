package com.example.analytics

import com.example.data.local.ConnectionEventEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.RoutePointEntity
import com.example.model.BulgarianOperator
import com.example.model.HandoverType
import com.example.model.RadioAccessTech
import com.example.model.RfSpectrumCalculator
import java.util.Calendar
import kotlin.math.max

enum class AnalyticsTimeRange(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    LAST_7_DAYS("7 Days"),
    LAST_30_DAYS("30 Days"),
    ALL_TIME("All Time")
}

data class AnalyticsFilter(
    val timeRange: AnalyticsTimeRange = AnalyticsTimeRange.LAST_7_DAYS,
    val operatorMnc: String? = null, // null = All operators
    val subscriptionId: Int? = null, // null = All SIMs
    val sessionId: Long? = null // null = All sessions
)

data class TechUsageStat(
    val techLabel: String,
    val generation: String,
    val hexColor: String,
    val durationMillis: Long,
    val percentage: Float,
    val eventCount: Int
)

data class BandUsageStat(
    val bandLabel: String,
    val durationMillis: Long,
    val percentage: Float,
    val avgSignalDbm: Double?,
    val eventCount: Int
)

data class TopConnectedEntityStat(
    val id: String,
    val title: String,
    val subtitle: String,
    val operator: BulgarianOperator,
    val totalDurationMillis: Long,
    val connectionCount: Int,
    val avgSignalDbm: Double?
)

data class AnalyticsSummary(
    val totalMonitoredDurationMillis: Long,
    val totalEventsCount: Int,
    val uniqueCellsCount: Int,
    val uniqueStationsCount: Int,
    val servingCellChangesCount: Int,
    val physicalTowerHandoversCount: Int,
    val avgConnectionDurationMillis: Long,
    val avgSignalDbm: Double?,
    val strongestSignalDbm: Int?,
    val weakestSignalDbm: Int?,
    val noServiceDurationMillis: Long,
    val unknownCellsCount: Int,
    val recordedDistanceMeters: Double,
    val techUsage: List<TechUsageStat>,
    val bandUsage: List<BandUsageStat>,
    val topCells: List<TopConnectedEntityStat>,
    val topStations: List<TopConnectedEntityStat>
)

/**
 * Time-weighted Cellular Analytics Engine (Section 13).
 *
 * Strictly computes all statistics from real recorded Room observations.
 * Never invents monitoring time across unmonitored/inactive gaps.
 */
object AnalyticsEngine {

    fun compute(
        allEvents: List<ConnectionEventEntity>,
        allRoutePoints: List<RoutePointEntity>,
        allEstimates: List<EstimatedTowerLocationEntity>,
        filter: AnalyticsFilter,
        nowMillis: Long = System.currentTimeMillis()
    ): AnalyticsSummary {
        val (windowStart, windowEnd) = resolveTimeWindow(filter.timeRange, nowMillis)

        val filteredEvents = allEvents.filter { ev ->
            val inWindow = ev.startTimestampMillis in windowStart..windowEnd
            val matchesOp = filter.operatorMnc == null || ev.operatorMnc == filter.operatorMnc
            val matchesSim = filter.subscriptionId == null || ev.subscriptionId == filter.subscriptionId
            val matchesSession = filter.sessionId == null || ev.sessionId == filter.sessionId
            inWindow && matchesOp && matchesSim && matchesSession
        }

        val filteredRoutes = allRoutePoints.filter { pt ->
            val inWindow = pt.timestampMillis in windowStart..windowEnd
            val matchesOp = filter.operatorMnc == null || pt.operatorMnc == filter.operatorMnc
            val matchesSession = filter.sessionId == null || pt.sessionId == filter.sessionId
            inWindow && matchesOp && matchesSession
        }

        if (filteredEvents.isEmpty()) {
            return AnalyticsSummary(
                totalMonitoredDurationMillis = 0L,
                totalEventsCount = 0,
                uniqueCellsCount = 0,
                uniqueStationsCount = 0,
                servingCellChangesCount = 0,
                physicalTowerHandoversCount = 0,
                avgConnectionDurationMillis = 0L,
                avgSignalDbm = null,
                strongestSignalDbm = null,
                weakestSignalDbm = null,
                noServiceDurationMillis = 0L,
                unknownCellsCount = allEstimates.count { !it.isResolvedEstimate && it.userConfirmedStationId == null },
                recordedDistanceMeters = computeRouteDistanceMeters(filteredRoutes),
                techUsage = emptyList(),
                bandUsage = emptyList(),
                topCells = emptyList(),
                topStations = emptyList()
            )
        }

        // Effective duration of each event (at least 1s for momentary recorded events so weight > 0)
        fun effectiveDur(ev: ConnectionEventEntity): Long = max(ev.durationMillis, 1000L)

        val totalMonitoredDur = filteredEvents.sumOf { effectiveDur(it) }
        val nonNoServiceEvents = filteredEvents.filter { it.compositeCellKey != "NO_SERVICE" }
        val noServiceDur = filteredEvents
            .filter { it.compositeCellKey == "NO_SERVICE" || it.networkTechnology == RadioAccessTech.NO_SERVICE.label }
            .sumOf { effectiveDur(it) }

        val uniqueCells = nonNoServiceEvents.map { it.compositeCellKey }.toSet().size
        val uniqueStations = nonNoServiceEvents.mapNotNull { it.stationId }.toSet().size

        val cellChanges = filteredEvents.count {
            it.handoverTypeCode != HandoverType.INITIAL.code &&
                it.handoverTypeCode != HandoverType.CONNECTIVITY_LOST.code
        }
        val physicalHandovers = filteredEvents.count {
            it.handoverTypeCode == HandoverType.STATION_SWITCH.code
        }

        val avgConnDur = if (nonNoServiceEvents.isNotEmpty()) {
            nonNoServiceEvents.sumOf { effectiveDur(it) } / nonNoServiceEvents.size
        } else {
            0L
        }

        val signals = nonNoServiceEvents.mapNotNull { it.signalDbm }
        val weightedSigNum = nonNoServiceEvents
            .filter { it.signalDbm != null }
            .sumOf { (it.signalDbm ?: 0) * effectiveDur(it).toDouble() }
        val weightedSigDen = nonNoServiceEvents
            .filter { it.signalDbm != null }
            .sumOf { effectiveDur(it).toDouble() }

        val avgSig = if (weightedSigDen > 0.0) weightedSigNum / weightedSigDen else null
        val strongestSig = signals.maxOrNull()
        val weakestSig = signals.minOrNull()

        // Technology usage (time-weighted)
        val techGroups = filteredEvents.groupBy { ev ->
            RadioAccessTech.fromCode(ev.networkTechnology)
        }
        val techUsage = techGroups.map { (rat, list) ->
            val dur = list.sumOf { effectiveDur(it) }
            TechUsageStat(
                techLabel = rat.label,
                generation = rat.generation,
                hexColor = rat.hexColor,
                durationMillis = dur,
                percentage = if (totalMonitoredDur > 0L) (dur * 100f / totalMonitoredDur) else 0f,
                eventCount = list.size
            )
        }.sortedByDescending { it.durationMillis }

        // Band usage (time-weighted)
        val bandEvents = nonNoServiceEvents.filter { !it.bandLabel.isNullOrBlank() && it.bandLabel != "Unavailable" }
        val totalBandDur = bandEvents.sumOf { effectiveDur(it) }
        val bandUsage = bandEvents.groupBy { it.bandLabel!! }.map { (band, list) ->
            val dur = list.sumOf { effectiveDur(it) }
            val sigs = list.mapNotNull { it.signalDbm }
            BandUsageStat(
                bandLabel = band,
                durationMillis = dur,
                percentage = if (totalBandDur > 0L) (dur * 100f / totalBandDur) else 0f,
                avgSignalDbm = if (sigs.isNotEmpty()) sigs.average() else null,
                eventCount = list.size
            )
        }.sortedByDescending { it.durationMillis }

        // Top connected cells
        val topCells = nonNoServiceEvents.groupBy { it.compositeCellKey }.map { (key, list) ->
            val sample = list.first()
            val dur = list.sumOf { effectiveDur(it) }
            val sigs = list.mapNotNull { it.signalDbm }
            val op = BulgarianOperator.fromMccMnc(sample.operatorMcc, sample.operatorMnc, sample.operatorName)
            TopConnectedEntityStat(
                id = key,
                title = "CID ${sample.cellId ?: "N/A"} • ${sample.bandLabel ?: sample.networkTechnology}",
                subtitle = "${op.shortName} • TAC ${sample.tacOrLac ?: "?"} • eNB/gNB ${sample.enbOrGnbId ?: "?"}",
                operator = op,
                totalDurationMillis = dur,
                connectionCount = list.size,
                avgSignalDbm = if (sigs.isNotEmpty()) sigs.average() else null
            )
        }.sortedByDescending { it.totalDurationMillis }.take(8)

        // Top physical stations
        val topStations = nonNoServiceEvents
            .filter { !it.stationId.isNullOrBlank() }
            .groupBy { it.stationId!! }
            .map { (stId, list) ->
                val sample = list.first()
                val dur = list.sumOf { effectiveDur(it) }
                val sigs = list.mapNotNull { it.signalDbm }
                val op = BulgarianOperator.fromMccMnc(sample.operatorMcc, sample.operatorMnc, sample.operatorName)
                TopConnectedEntityStat(
                    id = stId,
                    title = sample.towerAddress?.takeIf { it.isNotBlank() } ?: stId,
                    subtitle = "${op.shortName} • Station $stId • ${sample.locationConfidenceCode}",
                    operator = op,
                    totalDurationMillis = dur,
                    connectionCount = list.size,
                    avgSignalDbm = if (sigs.isNotEmpty()) sigs.average() else null
                )
            }.sortedByDescending { it.totalDurationMillis }.take(8)

        val unknownCount = allEstimates.count { est ->
            val matchesOp = filter.operatorMnc == null || est.mnc == filter.operatorMnc
            matchesOp && !est.isResolvedEstimate && est.userConfirmedStationId == null
        }

        return AnalyticsSummary(
            totalMonitoredDurationMillis = totalMonitoredDur,
            totalEventsCount = filteredEvents.size,
            uniqueCellsCount = uniqueCells,
            uniqueStationsCount = uniqueStations,
            servingCellChangesCount = cellChanges,
            physicalTowerHandoversCount = physicalHandovers,
            avgConnectionDurationMillis = avgConnDur,
            avgSignalDbm = avgSig,
            strongestSignalDbm = strongestSig,
            weakestSignalDbm = weakestSig,
            noServiceDurationMillis = noServiceDur,
            unknownCellsCount = unknownCount,
            recordedDistanceMeters = computeRouteDistanceMeters(filteredRoutes),
            techUsage = techUsage,
            bandUsage = bandUsage,
            topCells = topCells,
            topStations = topStations
        )
    }

    private fun computeRouteDistanceMeters(points: List<RoutePointEntity>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        val bySession = points.groupBy { it.sessionId }
        for ((_, sessionPts) in bySession) {
            val sorted = sessionPts.sortedBy { it.timestampMillis }
            for (i in 1 until sorted.size) {
                val d = RfSpectrumCalculator.calculateDistanceMeters(
                    sorted[i - 1].latitude, sorted[i - 1].longitude,
                    sorted[i].latitude, sorted[i].longitude
                )
                // Guard against teleportation jumps > 3km between consecutive GPS points
                if (d in 1.0..3000.0) {
                    total += d
                }
            }
        }
        return total
    }

    private fun resolveTimeWindow(range: AnalyticsTimeRange, nowMillis: Long): Pair<Long, Long> {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfToday = cal.timeInMillis
        return when (range) {
            AnalyticsTimeRange.TODAY -> startOfToday to nowMillis
            AnalyticsTimeRange.YESTERDAY -> {
                val startYesterday = startOfToday - 86_400_000L
                startYesterday to (startOfToday - 1L)
            }
            AnalyticsTimeRange.LAST_7_DAYS -> (nowMillis - 7L * 86_400_000L) to nowMillis
            AnalyticsTimeRange.LAST_30_DAYS -> (nowMillis - 30L * 86_400_000L) to nowMillis
            AnalyticsTimeRange.ALL_TIME -> 0L to nowMillis
        }
    }
}
