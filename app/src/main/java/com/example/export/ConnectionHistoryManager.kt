package com.example.export

import android.content.Context
import android.net.Uri
import com.example.data.local.CellWatchDao
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.MonitoringSessionEntity
import com.example.data.local.RoutePointEntity
import com.example.model.BulgarianOperator
import com.example.model.CellularSnapshot
import com.example.model.HandoverType
import com.example.model.LocationConfidence
import com.example.model.RadioAccessTech
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.TowerDataSource
import com.example.model.UserGpsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class HistoryExportFormat(val extension: String, val mimeType: String, val label: String) {
    CSV("csv", "text/csv", "CSV Spreadsheet"),
    JSON("json", "application/json", "JSON Structured Log"),
    KML("kml", "application/vnd.google-earth.kml+xml", "Google Earth KML"),
    GEOJSON("geojson", "application/geo+json", "GeoJSON FeatureCollection"),
    GPX("gpx", "application/gpx+xml", "GPX GPS Track")
}

data class HandoverDetectionResult(
    val isNewEvent: Boolean,
    val eventId: Long?,
    val handoverType: HandoverType?,
    val isUnknownCell: Boolean,
    val summaryDetail: String
)

/**
 * Automatic Connection History, Enhanced Handover Classifier, Monitoring Sessions,
 * and Optional GPS Route Recorder (Phase 2).
 *
 * Key integrity rules:
 * - Classifies `STATION_SWITCH` ONLY when both previous and current physical station IDs are proven distinct.
 *   Otherwise uses `SERVING_CELL_CHANGE`, `SECTOR_SWITCH`, `BAND_CHANGE`, `RAT_CHANGE`, `NR_NSA_CONNECTED/DISCONNECTED`,
 *   `OPERATOR_CHANGE`, or `CONNECTIVITY_LOST/REGAINED`.
 * - Recovers crashed/interrupted monitoring sessions on startup by marking them `INTERRUPTED` using their
 *   last known observation timestamp without inventing unrecorded duration.
 * - Filters GPS route points by user-configured minimum GPS accuracy and records GPS-vs-cell timing delta.
 */
class ConnectionHistoryManager(private val dao: CellWatchDao) {

    private val historyMutex = Mutex()

    @Volatile
    private var activeSessionId: Long? = null
    private var activeSessionObsCount: Int = 0
    private var activeSessionChangesCount: Int = 0
    private var activeSessionSignalSum: Double = 0.0
    private var activeSessionSignalSamples: Int = 0
    private var activeSessionDistanceMeters: Double = 0.0
    private var lastRouteLat: Double? = null
    private var lastRouteLon: Double? = null
    private var lastWasNoService: Boolean = false

    fun getActiveSessionId(): Long? = activeSessionId

    /**
     * Marks any previously orphaned `ACTIVE` sessions left behind by an OS kill or crash as `INTERRUPTED`
     * without fabricating duration past their last real event timestamp.
     */
    suspend fun recoverInterruptedSessionsOnStartup() = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            val activeSessions = dao.getActiveSessions()
            for (session in activeSessions) {
                if (session.sessionId == activeSessionId) continue
                val events = dao.getConnectionEventsForSession(session.sessionId)
                val routes = dao.getRoutePointsForSession(session.sessionId)
                val lastRealTs = listOfNotNull(
                    session.endTimestampMillis,
                    events.maxOfOrNull { it.endTimestampMillis },
                    routes.maxOfOrNull { it.timestampMillis },
                    session.startTimestampMillis
                ).maxOrNull() ?: session.startTimestampMillis

                val realDuration = (lastRealTs - session.startTimestampMillis).coerceAtLeast(0L)
                dao.updateSession(
                    session.copy(
                        endTimestampMillis = lastRealTs,
                        durationMillis = realDuration,
                        status = "INTERRUPTED"
                    )
                )
            }
        }
    }

    suspend fun startNewSession(
        subscriptionId: Int = -1,
        routeRecordingEnabled: Boolean = false,
        customName: String? = null
    ): Long = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            startNewSessionLocked(subscriptionId, routeRecordingEnabled, customName)
        }
    }

    private suspend fun startNewSessionLocked(
        subscriptionId: Int = -1,
        routeRecordingEnabled: Boolean = false,
        customName: String? = null
    ): Long {
        if (activeSessionId != null) {
            finalizeActiveSessionLocked()
        }
        val now = System.currentTimeMillis()
        val labelFmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
        val name = customName?.takeIf { it.isNotBlank() } ?: "Session ${labelFmt.format(Date(now))}"

        val id = dao.insertSession(
            MonitoringSessionEntity(
                name = name,
                startTimestampMillis = now,
                endTimestampMillis = now,
                durationMillis = 0L,
                status = "ACTIVE",
                subscriptionId = subscriptionId,
                observationCount = 0,
                servingCellChangesCount = 0,
                uniqueCellsCount = 0,
                uniqueStationsCount = 0,
                gpsDistanceMeters = 0.0,
                avgSignalDbm = null,
                routeRecordingEnabled = routeRecordingEnabled
            )
        )
        activeSessionId = id
        activeSessionObsCount = 0
        activeSessionChangesCount = 0
        activeSessionSignalSum = 0.0
        activeSessionSignalSamples = 0
        activeSessionDistanceMeters = 0.0
        lastRouteLat = null
        lastRouteLon = null
        return id
    }

    suspend fun ensureActiveSession(
        subscriptionId: Int,
        routeRecordingEnabled: Boolean
    ): Long = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            activeSessionId ?: startNewSessionLocked(
                subscriptionId = subscriptionId,
                routeRecordingEnabled = routeRecordingEnabled
            )
        }
    }

    suspend fun finalizeActiveSession() = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            finalizeActiveSessionLocked()
        }
    }

    private suspend fun finalizeActiveSessionLocked() {
        val sid = activeSessionId ?: return
        val session = dao.getSessionById(sid)
        if (session != null) {
            val now = System.currentTimeMillis()
            val events = dao.getConnectionEventsForSession(sid)
            val uniqueCells = events.map { it.compositeCellKey }.toSet().size
            val uniqueStations = events.mapNotNull { it.stationId }.toSet().size
            val avgSig = if (activeSessionSignalSamples > 0) {
                activeSessionSignalSum / activeSessionSignalSamples
            } else {
                session.avgSignalDbm
            }
            dao.updateSession(
                session.copy(
                    endTimestampMillis = now,
                    durationMillis = (now - session.startTimestampMillis).coerceAtLeast(0L),
                    status = "COMPLETED",
                    observationCount = activeSessionObsCount,
                    servingCellChangesCount = activeSessionChangesCount,
                    uniqueCellsCount = uniqueCells,
                    uniqueStationsCount = uniqueStations,
                    gpsDistanceMeters = activeSessionDistanceMeters,
                    avgSignalDbm = avgSig
                )
            )
        }
        activeSessionId = null
        lastRouteLat = null
        lastRouteLon = null
    }

    suspend fun renameSession(sessionId: Long, newName: String) = withContext(Dispatchers.IO) {
        val clean = newName.trim()
        if (clean.isNotEmpty()) {
            dao.renameSession(sessionId, clean)
        }
    }

    suspend fun deleteSessionComplete(sessionId: Long) = withContext(Dispatchers.IO) {
        if (activeSessionId == sessionId) {
            activeSessionId = null
        }
        dao.deleteRoutePointsForSession(sessionId)
        dao.deleteConnectionEventsForSession(sessionId)
        dao.deleteMeasurementsForSession(sessionId)
        dao.deleteSessionById(sessionId)
    }

    suspend fun onTelemetryUpdated(
        snapshot: CellularSnapshot?,
        resolvedTower: ResolvedTowerMatch?,
        userGps: UserGpsState?,
        routeRecordingEnabled: Boolean = false,
        locationRecordingEnabled: Boolean = true,
        minGpsAccuracyMeters: Float = 45f
    ): HandoverDetectionResult = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            onTelemetryUpdatedLocked(
                snapshot = snapshot,
                resolvedTower = resolvedTower,
                userGps = userGps,
                routeRecordingEnabled = routeRecordingEnabled,
                locationRecordingEnabled = locationRecordingEnabled,
                minGpsAccuracyMeters = minGpsAccuracyMeters
            )
        }
    }

    private suspend fun onTelemetryUpdatedLocked(
        snapshot: CellularSnapshot?,
        resolvedTower: ResolvedTowerMatch?,
        userGps: UserGpsState?,
        routeRecordingEnabled: Boolean,
        locationRecordingEnabled: Boolean,
        minGpsAccuracyMeters: Float
    ): HandoverDetectionResult {
        if (snapshot == null) {
            return HandoverDetectionResult(false, null, null, false, "")
        }

        val now = snapshot.timestampMillis
        val sessionId = activeSessionId ?: startNewSessionLocked(snapshot.subscriptionId, routeRecordingEnabled)
        activeSessionObsCount++

        val servingCell = snapshot.primaryServingCell
        val effectiveGps = if (locationRecordingEnabled) userGps else null

        // Handle cellular connectivity loss explicitly
        if (servingCell == null || !servingCell.compositeIdentity.isValid) {
            val latest = dao.getLatestConnectionEvent()
            val alreadyNoService = lastWasNoService || latest?.compositeCellKey == "NO_SERVICE"
            if (!alreadyNoService && snapshot.effectiveTechnology == RadioAccessTech.NO_SERVICE) {
                lastWasNoService = true
                if (latest != null && latest.compositeCellKey != "NO_SERVICE") {
                    val finalDur = (now - latest.startTimestampMillis).coerceAtLeast(1000L)
                    dao.updateConnectionEvent(latest.copy(endTimestampMillis = now, durationMillis = finalDur))
                }
                val lostEventId = dao.insertConnectionEvent(
                    ConnectionEventEntity(
                        startTimestampMillis = now,
                        endTimestampMillis = now,
                        durationMillis = 0L,
                        operatorMcc = "284",
                        operatorMnc = "00",
                        operatorName = "No Cellular Service",
                        networkTechnology = RadioAccessTech.NO_SERVICE.label,
                        compositeCellKey = "NO_SERVICE",
                        cellId = null,
                        tacOrLac = null,
                        pci = null,
                        enbOrGnbId = null,
                        sectorId = null,
                        arfcn = null,
                        bandLabel = null,
                        frequencyMhz = null,
                        signalDbm = null,
                        rsrp = null,
                        rsrq = null,
                        rssi = null,
                        sinr = null,
                        timingAdvance = null,
                        stationId = null,
                        towerLatitude = null,
                        towerLongitude = null,
                        towerAddress = null,
                        userLatitude = effectiveGps?.latitude,
                        userLongitude = effectiveGps?.longitude,
                        gpsAccuracyMeters = effectiveGps?.accuracyMeters,
                        distanceToTowerMeters = null,
                        locationConfidenceCode = LocationConfidence.UNRESOLVED.code,
                        locationSourceCode = TowerDataSource.UNKNOWN.code,
                        handoverTypeCode = HandoverType.CONNECTIVITY_LOST.code,
                        sessionId = sessionId,
                        subscriptionId = snapshot.subscriptionId,
                        previousCellKey = latest?.compositeCellKey,
                        previousStationId = latest?.stationId,
                        previousRat = latest?.networkTechnology,
                        previousSignalDbm = latest?.signalDbm
                    )
                )
                return HandoverDetectionResult(
                    isNewEvent = true,
                    eventId = lostEventId,
                    handoverType = HandoverType.CONNECTIVITY_LOST,
                    isUnknownCell = false,
                    summaryDetail = "Cellular service lost (${snapshot.serviceStateSummary})."
                )
            }
            return HandoverDetectionResult(false, null, null, false, "")
        }

        val regainedFromNoService = lastWasNoService
        lastWasNoService = false

        servingCell.signalDbm?.let { dbm ->
            activeSessionSignalSum += dbm
            activeSessionSignalSamples++
        }

        val composite = servingCell.compositeIdentity
        val newCompositeKey = composite.toCompositeKey()
        val latestEvent = dao.getLatestConnectionEvent()

        // Same serving cell & same effective technology -> update active event without duplicating
        if (latestEvent != null &&
            latestEvent.compositeCellKey == newCompositeKey &&
            latestEvent.networkTechnology == snapshot.effectiveTechnology.label &&
            latestEvent.sessionId == sessionId
        ) {
            val updatedDuration = (now - latestEvent.startTimestampMillis).coerceAtLeast(0L)
            val updated = latestEvent.copy(
                endTimestampMillis = now,
                durationMillis = updatedDuration,
                signalDbm = servingCell.signalDbm ?: latestEvent.signalDbm,
                rsrp = servingCell.rsrp ?: latestEvent.rsrp,
                rsrq = servingCell.rsrq ?: latestEvent.rsrq,
                rssi = servingCell.rssi ?: latestEvent.rssi,
                sinr = servingCell.sinr ?: latestEvent.sinr,
                timingAdvance = servingCell.timingAdvance ?: latestEvent.timingAdvance,
                stationId = resolvedTower?.stationId ?: latestEvent.stationId,
                towerLatitude = resolvedTower?.latitude ?: latestEvent.towerLatitude,
                towerLongitude = resolvedTower?.longitude ?: latestEvent.towerLongitude,
                towerAddress = resolvedTower?.address ?: latestEvent.towerAddress,
                userLatitude = effectiveGps?.latitude ?: latestEvent.userLatitude,
                userLongitude = effectiveGps?.longitude ?: latestEvent.userLongitude,
                gpsAccuracyMeters = effectiveGps?.accuracyMeters ?: latestEvent.gpsAccuracyMeters,
                distanceToTowerMeters = resolvedTower?.distanceFromUserMeters ?: latestEvent.distanceToTowerMeters,
                locationConfidenceCode = resolvedTower?.confidence?.code ?: latestEvent.locationConfidenceCode,
                locationSourceCode = resolvedTower?.dataSource?.code ?: latestEvent.locationSourceCode
            )
            dao.updateConnectionEvent(updated)
            recordRoutePointIfEnabled(
                sessionId = sessionId,
                snapshot = snapshot,
                resolvedTower = resolvedTower,
                gps = effectiveGps,
                routeRecordingEnabled = routeRecordingEnabled,
                minGpsAccuracyMeters = minGpsAccuracyMeters,
                isHandover = false,
                handoverEventId = null
            )
            updateActiveSessionStats(sessionId, now)
            return HandoverDetectionResult(false, latestEvent.eventId, null, resolvedTower == null, "")
        }

        // Finalize previous event cleanly (only if same session or recent within 5 min; never invent idle duration)
        if (latestEvent != null) {
            val rawGap = (now - latestEvent.endTimestampMillis).coerceAtLeast(0L)
            val finalEnd = if (rawGap <= 300_000L) now else latestEvent.endTimestampMillis
            val finalDur = (finalEnd - latestEvent.startTimestampMillis).coerceAtLeast(1000L)
            dao.updateConnectionEvent(
                latestEvent.copy(
                    endTimestampMillis = finalEnd,
                    durationMillis = finalDur
                )
            )
        }

        val currentEnbOrGnb = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId
        val currentStationId = resolvedTower?.stationId
        val cleanMnc = BulgarianOperator.normalizeMnc(servingCell.mnc, servingCell.mcc)

        val handoverType = classifyHandover(
            previous = latestEvent,
            regainedFromNoService = regainedFromNoService,
            newCompositeKey = newCompositeKey,
            newOperatorMnc = cleanMnc,
            newTechnologyLabel = snapshot.effectiveTechnology.label,
            newBandLabel = servingCell.frequencyInfo.bandName,
            newEnbOrGnbId = currentEnbOrGnb,
            newStationId = currentStationId,
            newIsProvenPhysicalStation = resolvedTower?.confidence == LocationConfidence.VERIFIED_OFFICIAL ||
                resolvedTower?.confidence == LocationConfidence.USER_CONFIRMED
        )

        val newEvent = ConnectionEventEntity(
            startTimestampMillis = now,
            endTimestampMillis = now,
            durationMillis = 0L,
            operatorMcc = servingCell.mcc,
            operatorMnc = cleanMnc,
            operatorName = servingCell.operatorName,
            networkTechnology = snapshot.effectiveTechnology.label,
            compositeCellKey = newCompositeKey,
            cellId = servingCell.cellId,
            tacOrLac = servingCell.tacOrLac,
            pci = servingCell.pciOrPscOrBsic,
            enbOrGnbId = currentEnbOrGnb,
            sectorId = servingCell.sectorId,
            arfcn = servingCell.arfcn,
            bandLabel = servingCell.frequencyInfo.bandName,
            frequencyMhz = servingCell.frequencyInfo.downlinkFreqMhz,
            signalDbm = servingCell.signalDbm,
            rsrp = servingCell.rsrp,
            rsrq = servingCell.rsrq,
            rssi = servingCell.rssi,
            sinr = servingCell.sinr,
            timingAdvance = servingCell.timingAdvance,
            stationId = currentStationId,
            towerLatitude = resolvedTower?.latitude,
            towerLongitude = resolvedTower?.longitude,
            towerAddress = resolvedTower?.address,
            userLatitude = effectiveGps?.latitude,
            userLongitude = effectiveGps?.longitude,
            gpsAccuracyMeters = effectiveGps?.accuracyMeters,
            distanceToTowerMeters = resolvedTower?.distanceFromUserMeters,
            locationConfidenceCode = resolvedTower?.confidence?.code ?: LocationConfidence.UNRESOLVED.code,
            locationSourceCode = resolvedTower?.dataSource?.code ?: TowerDataSource.UNKNOWN.code,
            handoverTypeCode = handoverType.code,
            sessionId = sessionId,
            subscriptionId = snapshot.subscriptionId,
            previousCellKey = latestEvent?.compositeCellKey,
            previousStationId = latestEvent?.stationId,
            previousRat = latestEvent?.networkTechnology,
            previousSignalDbm = latestEvent?.signalDbm
        )

        val insertedId = dao.insertConnectionEvent(newEvent)
        if (handoverType != HandoverType.INITIAL) {
            activeSessionChangesCount++
        }

        recordRoutePointIfEnabled(
            sessionId = sessionId,
            snapshot = snapshot,
            resolvedTower = resolvedTower,
            gps = effectiveGps,
            routeRecordingEnabled = routeRecordingEnabled,
            minGpsAccuracyMeters = minGpsAccuracyMeters,
            isHandover = (handoverType != HandoverType.INITIAL),
            handoverEventId = insertedId
        )
        updateActiveSessionStats(sessionId, now)

        val detail = buildString {
            append("${servingCell.operator.shortName} ${snapshot.effectiveTechnology.generation} • ")
            append("CID ${servingCell.cellId ?: "N/A"} (${servingCell.frequencyInfo.shortBandCode})")
            servingCell.signalDbm?.let { append(" • $it dBm") }
            resolvedTower?.address?.let { append(" • $it") }
        }

        return HandoverDetectionResult(
            isNewEvent = true,
            eventId = insertedId,
            handoverType = handoverType,
            isUnknownCell = resolvedTower == null,
            summaryDetail = detail
        )
    }

    private suspend fun recordRoutePointIfEnabled(
        sessionId: Long,
        snapshot: CellularSnapshot,
        resolvedTower: ResolvedTowerMatch?,
        gps: UserGpsState?,
        routeRecordingEnabled: Boolean,
        minGpsAccuracyMeters: Float,
        isHandover: Boolean,
        handoverEventId: Long?
    ) {
        if (!routeRecordingEnabled || gps == null) return
        if (gps.accuracyMeters > minGpsAccuracyMeters && !isHandover) return

        val prevLat = lastRouteLat
        val prevLon = lastRouteLon
        val distMeters = if (prevLat != null && prevLon != null) {
            RfSpectrumCalculator.calculateDistanceMeters(prevLat, prevLon, gps.latitude, gps.longitude)
        } else {
            0.0
        }

        // Skip stationary GPS drift (< 8m) unless a handover occurred
        if (prevLat != null && distMeters < 8.0 && !isHandover) return

        if (prevLat != null && distMeters < 2000.0) {
            activeSessionDistanceMeters += distMeters
        }
        lastRouteLat = gps.latitude
        lastRouteLon = gps.longitude

        val cell = snapshot.primaryServingCell
        val cleanMnc = cell?.let { BulgarianOperator.normalizeMnc(it.mnc, it.mcc) } ?: "00"
        val gpsDelta = abs(snapshot.timestampMillis - gps.timestampMillis)

        dao.insertRoutePoint(
            RoutePointEntity(
                sessionId = sessionId,
                timestampMillis = snapshot.timestampMillis,
                latitude = gps.latitude,
                longitude = gps.longitude,
                accuracyMeters = gps.accuracyMeters,
                operatorMcc = cell?.mcc ?: "284",
                operatorMnc = cleanMnc,
                rat = snapshot.effectiveTechnology.code,
                compositeCellKey = cell?.compositeIdentity?.takeIf { it.isValid }?.toCompositeKey(),
                stationId = resolvedTower?.stationId,
                bandLabel = cell?.frequencyInfo?.shortBandCode,
                signalDbm = cell?.signalDbm,
                rsrq = cell?.rsrq,
                sinr = cell?.sinr,
                isHandoverPoint = isHandover,
                handoverEventId = handoverEventId,
                gpsTimeDeltaMillis = gpsDelta
            )
        )
    }

    private suspend fun updateActiveSessionStats(sessionId: Long, now: Long) {
        // Persist session summary every 5 observations or on handovers to minimize DB writes
        if (activeSessionObsCount % 5 != 0 && activeSessionChangesCount == 0) return
        val session = dao.getSessionById(sessionId) ?: return
        val avgSig = if (activeSessionSignalSamples > 0) {
            activeSessionSignalSum / activeSessionSignalSamples
        } else {
            null
        }
        dao.updateSession(
            session.copy(
                endTimestampMillis = now,
                durationMillis = (now - session.startTimestampMillis).coerceAtLeast(0L),
                observationCount = activeSessionObsCount,
                servingCellChangesCount = activeSessionChangesCount,
                gpsDistanceMeters = activeSessionDistanceMeters,
                avgSignalDbm = avgSig
            )
        )
    }

    /**
     * Delegates to DataExportBackupManager for backward-compatible export calls.
     */
    suspend fun exportConnectionHistoryToUri(
        context: Context,
        targetUri: Uri,
        format: HistoryExportFormat
    ): Result<Int> {
        return DataExportBackupManager(dao).exportConnectionHistory(context, targetUri, format)
    }

    companion object {
        /**
         * Pure handover classifier (exposed for comprehensive unit testing).
         * Never claims a Physical Tower Handover (`STATION_SWITCH`) unless two distinct physical
         * stations (or proven distinct verified eNodeB/gNodeB sites) are confirmed.
         */
        fun classifyHandover(
            previous: ConnectionEventEntity?,
            regainedFromNoService: Boolean,
            newCompositeKey: String,
            newOperatorMnc: String,
            newTechnologyLabel: String,
            newBandLabel: String?,
            newEnbOrGnbId: Long?,
            newStationId: String?,
            newIsProvenPhysicalStation: Boolean
        ): HandoverType {
            if (previous == null) return HandoverType.INITIAL
            if (regainedFromNoService || previous.compositeCellKey == "NO_SERVICE") {
                return HandoverType.CONNECTIVITY_REGAINED
            }
            if (previous.operatorMnc != newOperatorMnc && previous.operatorMnc != "00") {
                return HandoverType.OPERATOR_CHANGE
            }

            // 5G NSA secondary attach / detach on same LTE anchor cell
            val prevWasNsa = previous.networkTechnology.contains("5G NSA", ignoreCase = true)
            val newIsNsa = newTechnologyLabel.contains("5G NSA", ignoreCase = true)
            if (previous.compositeCellKey == newCompositeKey && !prevWasNsa && newIsNsa) {
                return HandoverType.NR_NSA_CONNECTED
            }
            if (previous.compositeCellKey == newCompositeKey && prevWasNsa && !newIsNsa) {
                return HandoverType.NR_NSA_DISCONNECTED
            }
            if (previous.networkTechnology != newTechnologyLabel) {
                return HandoverType.RAT_CHANGE
            }

            val samePhysicalStation = (newStationId != null && newStationId == previous.stationId) ||
                (newEnbOrGnbId != null && newEnbOrGnbId == previous.enbOrGnbId)

            if (samePhysicalStation) {
                return if (newBandLabel != null && previous.bandLabel != null && newBandLabel != previous.bandLabel) {
                    HandoverType.BAND_CHANGE
                } else {
                    HandoverType.SECTOR_SWITCH
                }
            }

            val prevWasProvenPhysical = previous.locationConfidenceCode == LocationConfidence.VERIFIED_OFFICIAL.code ||
                previous.locationConfidenceCode == LocationConfidence.USER_CONFIRMED.code

            val distinctProvenStations = newStationId != null &&
                previous.stationId != null &&
                newStationId != previous.stationId &&
                (newIsProvenPhysicalStation || prevWasProvenPhysical ||
                    (newEnbOrGnbId != null && previous.enbOrGnbId != null && newEnbOrGnbId != previous.enbOrGnbId))

            return if (distinctProvenStations) {
                HandoverType.STATION_SWITCH
            } else {
                HandoverType.SERVING_CELL_CHANGE
            }
        }
    }
}
