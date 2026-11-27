package com.example.resolution

import com.example.data.local.CellWatchDao
import com.example.data.local.CellularIdentityEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.PhysicalStationEntity
import com.example.data.local.SignalMeasurementEntity
import com.example.data.local.StationCellRelationEntity
import com.example.data.local.UserTowerAssociationEntity
import com.example.model.BulgarianOperator
import com.example.model.CompositeCellIdentity
import com.example.model.LiveCellMeasurement
import com.example.model.LocationConfidence
import com.example.model.NeighborCellMeasurement
import com.example.model.RadioAccessTech
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.TowerDataSource
import com.example.model.UserGpsState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dedicated Tower Resolution System (Phase 1 & Phase 2).
 * Matching priority (never matches by PCI alone or nearest GPS distance):
 * 1. User-Confirmed Association (`user_tower_associations`) linked to an official station.
 * 2. Exact composite match (`MCC + MNC + RAT + TAC/LAC + CellID/NCI`) in `cellular_identities`.
 * 3. Relaxed composite match (`MCC + MNC + RAT + CellID/NCI`) when TAC/LAC differs or is 0.
 * 4. Sibling sector match on the exact same LTE eNodeB ID (`MCC + MNC + eNodeB`).
 * 5. Local BG CellWatch spatially-clustered `EstimatedTowerLocationEntity`.
 */
class TowerResolutionEngine(
    private val dao: CellWatchDao,
    private val estimationEngine: TowerEstimationEngine
) {

    suspend fun resolveServingTower(
        servingCell: LiveCellMeasurement?,
        userGps: UserGpsState?,
        includeDemoPreview: Boolean,
        recordMeasurementsForHeatmap: Boolean = true,
        minGpsAccuracyMeters: Float = 55f,
        sessionId: Long? = null
    ): ResolvedTowerMatch? {
        if (servingCell == null) return null
        val composite = servingCell.compositeIdentity
        if (!composite.isValid) return null

        val cleanMcc = composite.mcc.trim()
        val cleanMnc = BulgarianOperator.normalizeMnc(composite.mnc, cleanMcc)
        val normalizedRat = CompositeCellIdentity.normalizeRatCode(composite.rat)
        val cellId = composite.cellId ?: return null
        val tacOrLac = composite.tacOrLac ?: -1
        val compositeKey = composite.toCompositeKey()

        // Record geo-referenced RF signal sample for real-data heatmaps & unknown discovery when permitted
        if (recordMeasurementsForHeatmap && userGps != null && userGps.accuracyMeters <= minGpsAccuracyMeters) {
            estimationEngine.recordSignalSampleOnly(
                servingCell = servingCell,
                userGps = userGps,
                minGpsAccuracyMeters = minGpsAccuracyMeters,
                sessionId = sessionId
            )
        }

        // Step 0: User-Confirmed Association to an official station (highest priority without mutating official records)
        val userAssoc = dao.getUserTowerAssociation(compositeKey)
        if (userAssoc != null) {
            val station = dao.getPhysicalStationById(userAssoc.stationId)
            if (station != null) {
                val dist = userGps?.let {
                    RfSpectrumCalculator.calculateDistanceMeters(
                        it.latitude, it.longitude, station.latitude, station.longitude
                    )
                }
                val est = dao.getEstimatedTowerLocation(compositeKey)
                return ResolvedTowerMatch(
                    stationId = station.stationId,
                    compositeKey = compositeKey,
                    operator = BulgarianOperator.fromMccMnc(station.operatorMcc, station.operatorMnc, station.operatorName),
                    rat = normalizedRat,
                    latitude = station.latitude,
                    longitude = station.longitude,
                    address = station.address,
                    city = station.city,
                    cellId = cellId,
                    tacOrLac = servingCell.tacOrLac,
                    enbOrGnbId = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId,
                    sectorId = servingCell.sectorId,
                    pci = servingCell.pciOrPscOrBsic,
                    bandLabel = servingCell.frequencyInfo.bandName.takeIf { it != "Unavailable" },
                    confidence = LocationConfidence.USER_CONFIRMED,
                    dataSource = TowerDataSource.USER_CONFIRMED,
                    uncertaintyRadiusMeters = 25,
                    distanceFromUserMeters = dist,
                    samplesCount = est?.sampleCount ?: 1,
                    technicalNotes = userAssoc.notes?.takeIf { it.isNotBlank() }
                        ?: "User-confirmed association with ${station.stationId}. Official station coordinates preserved.",
                    azimuthDegrees = est?.estimatedAzimuthDegrees,
                    beamwidthDegrees = est?.estimatedBeamwidthDegrees,
                    isAzimuthEstimated = true,
                    isDemoPreview = station.isDemoPreview
                )
            }
        }

        // Step 1: Exact composite lookup in cellular_identities
        var matchedCell: CellularIdentityEntity? = dao.getCellByCompositeKey(compositeKey)
            ?: if (tacOrLac > 0) {
                dao.findExactCellIdentity(cleanMcc, cleanMnc, normalizedRat, tacOrLac, cellId)
            } else {
                null
            }

        // Step 2: Relaxed composite lookup without TAC/LAC
        if (matchedCell == null) {
            matchedCell = dao.findRelaxedCellIdentityWithoutArea(cleanMcc, cleanMnc, normalizedRat, cellId)
        }

        if (matchedCell != null && (!matchedCell.isDemoPreview || includeDemoPreview)) {
            dao.touchCellObservationTimestamps(matchedCell.compositeKey, servingCell.timestampMillis)
            return buildResolvedMatchFromCellEntity(
                cellEntity = matchedCell,
                servingCell = servingCell,
                userGps = userGps,
                isSiblingSectorMatch = false
            )
        }

        // Step 3: For LTE, check if a sibling sector of the exact same eNodeB ID (MCC + MNC + eNodeB) exists
        val enbId = servingCell.derivedEnodebId
        if (normalizedRat == "LTE" && enbId != null && enbId > 0L) {
            val siblings = dao.findSiblingSectorsByEnodeb(cleanMcc, cleanMnc, enbId)
                .filter { !it.isDemoPreview || includeDemoPreview }
            if (siblings.isNotEmpty()) {
                return buildResolvedMatchFromCellEntity(
                    cellEntity = siblings.first(),
                    servingCell = servingCell,
                    userGps = userGps,
                    isSiblingSectorMatch = true
                )
            }
        }

        // Step 4: Unknown cell — run spatially-clustered estimation from collected measurements
        val estimate = estimationEngine.recomputeEstimateForCell(
            servingCell = servingCell
        )

        if (estimate != null && estimate.isResolvedEstimate &&
            estimate.estimatedLatitude != null && estimate.estimatedLongitude != null
        ) {
            val dist = userGps?.let {
                RfSpectrumCalculator.calculateDistanceMeters(
                    it.latitude,
                    it.longitude,
                    estimate.estimatedLatitude,
                    estimate.estimatedLongitude
                )
            }
            return ResolvedTowerMatch(
                stationId = estimate.userConfirmedStationId ?: estimate.nearbyOfficialStationId ?: "EST-${estimate.compositeCellKey}",
                compositeKey = estimate.compositeCellKey,
                operator = servingCell.operator,
                rat = normalizedRat,
                latitude = estimate.estimatedLatitude,
                longitude = estimate.estimatedLongitude,
                address = "Estimated Area (${estimate.confidenceIndicator} Confidence • ±${estimate.uncertaintyRadiusMeters}m)",
                city = null,
                cellId = servingCell.cellId,
                tacOrLac = servingCell.tacOrLac,
                enbOrGnbId = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId,
                sectorId = servingCell.sectorId,
                pci = servingCell.pciOrPscOrBsic,
                bandLabel = servingCell.frequencyInfo.bandName,
                confidence = LocationConfidence.APP_ESTIMATED,
                dataSource = TowerDataSource.APP_DISCOVERY,
                uncertaintyRadiusMeters = estimate.uncertaintyRadiusMeters,
                distanceFromUserMeters = dist,
                samplesCount = estimate.sampleCount,
                technicalNotes = estimate.algorithmSummary,
                azimuthDegrees = estimate.estimatedAzimuthDegrees,
                beamwidthDegrees = estimate.estimatedBeamwidthDegrees,
                isAzimuthEstimated = true,
                isDemoPreview = false
            )
        }

        return null
    }

    /**
     * Resolves detected neighboring cells against the local DB ONLY when valid cellular identity (Cell ID)
     * is exposed by Android. Never guesses neighbor location from PCI alone.
     */
    suspend fun resolveNeighborCells(
        neighbors: List<NeighborCellMeasurement>,
        userGps: UserGpsState?,
        includeDemoPreview: Boolean
    ): List<NeighborCellMeasurement> {
        if (neighbors.isEmpty()) return emptyList()
        return neighbors.map { neighbor ->
            val cid = neighbor.cellId
            if (cid == null || cid <= 0L || neighbor.mcc == "Unavailable" || neighbor.mnc == "Unavailable") {
                neighbor
            } else {
                val ratCode = CompositeCellIdentity.normalizeRatCode(neighbor.rat.code)
                val cleanMnc = BulgarianOperator.normalizeMnc(neighbor.mnc, neighbor.mcc)
                val matched = (neighbor.tacOrLac?.takeIf { it > 0 }?.let { tac ->
                    dao.findExactCellIdentity(neighbor.mcc, cleanMnc, ratCode, tac, cid)
                } ?: dao.findRelaxedCellIdentityWithoutArea(neighbor.mcc, cleanMnc, ratCode, cid))
                    ?.takeIf { !it.isDemoPreview || includeDemoPreview }

                if (matched != null) {
                    val linkedStation = matched.linkedStationId?.let { dao.getPhysicalStationById(it) }
                    val lat = linkedStation?.latitude ?: matched.latitude
                    val lon = linkedStation?.longitude ?: matched.longitude
                    val dist = userGps?.let {
                        RfSpectrumCalculator.calculateDistanceMeters(it.latitude, it.longitude, lat, lon)
                    }
                    neighbor.copy(
                        resolvedLatitude = lat,
                        resolvedLongitude = lon,
                        resolvedDistanceMeters = dist,
                        resolvedStationId = linkedStation?.stationId ?: "CELL-${matched.compositeKey}"
                    )
                } else {
                    neighbor
                }
            }
        }
    }

    private suspend fun buildResolvedMatchFromCellEntity(
        cellEntity: CellularIdentityEntity,
        servingCell: LiveCellMeasurement,
        userGps: UserGpsState?,
        isSiblingSectorMatch: Boolean
    ): ResolvedTowerMatch {
        val linkedStationId = cellEntity.linkedStationId
            ?: dao.getRelationForCell(cellEntity.compositeKey)?.stationId
        val physicalStation: PhysicalStationEntity? = linkedStationId?.let {
            dao.getPhysicalStationById(it)
        }

        val finalLat = physicalStation?.latitude ?: cellEntity.latitude
        val finalLon = physicalStation?.longitude ?: cellEntity.longitude
        val isVerifiedOfficial = physicalStation?.isVerifiedPhysical == true ||
            cellEntity.sourceCode == TowerDataSource.CRC_OFFICIAL.code ||
            cellEntity.sourceCode == TowerDataSource.NCPHA_OFFICIAL.code

        val confidence = when {
            isVerifiedOfficial -> LocationConfidence.VERIFIED_OFFICIAL
            cellEntity.sourceCode == TowerDataSource.APP_DISCOVERY.code -> LocationConfidence.APP_ESTIMATED
            else -> LocationConfidence.CROWDSOURCED_ESTIMATE
        }

        val source = TowerDataSource.fromCode(
            physicalStation?.sourceCode ?: cellEntity.sourceCode
        )

        val distance = userGps?.let {
            RfSpectrumCalculator.calculateDistanceMeters(
                it.latitude,
                it.longitude,
                finalLat,
                finalLon
            )
        }

        val notes = buildString {
            if (isSiblingSectorMatch) {
                append("Matched via sibling sector on eNodeB ${cellEntity.enbOrGnbId} (active sector ${servingCell.sectorId ?: "?"}). ")
            }
            if (physicalStation?.technicalInfo != null) {
                append(physicalStation.technicalInfo)
            } else {
                append("Samples: ${cellEntity.samplesCount} • Range: ${cellEntity.rangeMeters}m")
            }
        }

        return ResolvedTowerMatch(
            stationId = physicalStation?.stationId ?: "CELL-${cellEntity.compositeKey}",
            compositeKey = servingCell.compositeIdentity.toCompositeKey(),
            operator = BulgarianOperator.fromMccMnc(cellEntity.mcc, cellEntity.mnc),
            rat = cellEntity.rat,
            latitude = finalLat,
            longitude = finalLon,
            address = physicalStation?.address ?: "Sector Centroid (${cellEntity.rat} CID ${cellEntity.cellId})",
            city = physicalStation?.city,
            cellId = servingCell.cellId ?: cellEntity.cellId,
            tacOrLac = servingCell.tacOrLac ?: cellEntity.tacOrLac,
            enbOrGnbId = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId ?: cellEntity.enbOrGnbId,
            sectorId = servingCell.sectorId ?: cellEntity.sectorId,
            pci = servingCell.pciOrPscOrBsic ?: cellEntity.pci,
            bandLabel = servingCell.frequencyInfo.bandName.takeIf { it != "Unavailable" } ?: cellEntity.bandLabel,
            confidence = confidence,
            dataSource = source,
            uncertaintyRadiusMeters = if (isVerifiedOfficial) 25 else cellEntity.rangeMeters.coerceIn(100, 2500),
            distanceFromUserMeters = distance,
            samplesCount = cellEntity.samplesCount,
            technicalNotes = notes,
            azimuthDegrees = cellEntity.azimuthDegrees,
            beamwidthDegrees = cellEntity.beamwidthDegrees,
            isAzimuthEstimated = cellEntity.isAzimuthEstimated,
            isDemoPreview = cellEntity.isDemoPreview || (physicalStation?.isDemoPreview == true)
        )
    }
}

/**
 * Improved Unknown Cellular Discovery & Spatial Estimation Engine (Phase 2, Section 16).
 *
 * Key guarantees:
 * - Spatial stationary binning (~25m grid cells) ensures 100 stationary readings count as 1 geographically
 *   distinct observation and never artificially inflate confidence or pull the centroid.
 * - MAD-based outlier rejection discards erroneous GPS jumps or multipath reflections.
 * - Requires >= 3 geographically distinct spatial bins AND >= 50m spread before estimating a location.
 * - Infers directional sector azimuth ONLY when spatially distributed measurements exist around a nearby
 *   candidate official station and have coherent angular clustering (never fabricates 3x120° sectors).
 * - Never overwrites official CRC/NCPHA station coordinates; user confirmations live in `user_tower_associations`.
 */
class TowerEstimationEngine(private val dao: CellWatchDao) {

    suspend fun recordSignalSampleOnly(
        servingCell: LiveCellMeasurement,
        userGps: UserGpsState,
        minGpsAccuracyMeters: Float = 55f,
        sessionId: Long? = null
    ) {
        val composite = servingCell.compositeIdentity
        if (!composite.isValid) return
        val cellId = composite.cellId ?: return
        val signalDbm = servingCell.signalDbm ?: return
        if (userGps.accuracyMeters > minGpsAccuracyMeters) return

        val compositeKey = composite.toCompositeKey()
        val recentSamples = dao.getMeasurementsForCell(compositeKey)
        val shouldInsert = if (recentSamples.isEmpty()) {
            true
        } else {
            val latest = recentSamples.first()
            val dist = RfSpectrumCalculator.calculateDistanceMeters(
                userGps.latitude, userGps.longitude, latest.userLatitude, latest.userLongitude
            )
            val elapsed = System.currentTimeMillis() - latest.timestampMillis
            dist >= 15.0 || (elapsed >= 20_000L && abs(signalDbm - latest.signalDbm) >= 3)
        }

        if (shouldInsert) {
            dao.insertSignalMeasurement(
                SignalMeasurementEntity(
                    compositeCellKey = compositeKey,
                    mcc = servingCell.mcc,
                    mnc = BulgarianOperator.normalizeMnc(servingCell.mnc, servingCell.mcc),
                    rat = composite.rat,
                    tacOrLac = servingCell.tacOrLac,
                    cellId = cellId,
                    enbOrGnbId = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId,
                    pci = servingCell.pciOrPscOrBsic,
                    arfcn = servingCell.arfcn,
                    bandLabel = servingCell.frequencyInfo.bandName,
                    userLatitude = userGps.latitude,
                    userLongitude = userGps.longitude,
                    gpsAccuracyMeters = userGps.accuracyMeters,
                    signalDbm = signalDbm,
                    rsrp = servingCell.rsrp,
                    rsrq = servingCell.rsrq,
                    sinr = servingCell.sinr,
                    timingAdvance = servingCell.timingAdvance,
                    timestampMillis = System.currentTimeMillis(),
                    sessionId = sessionId,
                    subscriptionId = servingCell.subscriptionId
                )
            )
        }
    }

    suspend fun recordMeasurementAndEstimate(
        servingCell: LiveCellMeasurement,
        userGps: UserGpsState?,
        minGpsAccuracyMeters: Float = 55f,
        sessionId: Long? = null
    ): EstimatedTowerLocationEntity? {
        if (userGps != null) {
            recordSignalSampleOnly(servingCell, userGps, minGpsAccuracyMeters, sessionId)
        }
        return recomputeEstimateForCell(servingCell)
    }

    suspend fun recomputeEstimateForCell(
        servingCell: LiveCellMeasurement
    ): EstimatedTowerLocationEntity? {
        val composite = servingCell.compositeIdentity
        if (!composite.isValid) return null
        val compositeKey = composite.toCompositeKey()
        val existingEstimate = dao.getEstimatedTowerLocation(compositeKey)
        val allSamples = dao.getMeasurementsForCell(compositeKey)
        if (allSamples.isEmpty()) return existingEstimate
        return computeLocationEstimate(servingCell, compositeKey, allSamples, existingEstimate)
    }

    /**
     * User-confirmed association linking an unknown/estimated cell to an official physical base station.
     * Official station coordinates remain untouched.
     */
    suspend fun confirmUserAssociation(
        estimate: EstimatedTowerLocationEntity,
        officialStation: PhysicalStationEntity,
        notes: String? = null
    ) {
        val assoc = UserTowerAssociationEntity(
            compositeCellKey = estimate.compositeCellKey,
            stationId = officialStation.stationId,
            operatorMcc = estimate.mcc,
            operatorMnc = estimate.mnc,
            rat = estimate.rat,
            cellId = estimate.cellId,
            tacOrLac = estimate.tacOrLac,
            confirmedAtMillis = System.currentTimeMillis(),
            notes = notes
        )
        dao.upsertUserTowerAssociation(assoc)
        dao.insertStationCellRelations(
            listOf(
                StationCellRelationEntity(
                    stationId = officialStation.stationId,
                    cellCompositeKey = estimate.compositeCellKey,
                    relationEvidence = "USER_CONFIRMED",
                    confidenceScore = 1.0f
                )
            )
        )
        dao.upsertEstimatedTowerLocation(
            estimate.copy(
                userConfirmedStationId = officialStation.stationId,
                nearbyOfficialStationId = officialStation.stationId,
                updatedAtMillis = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeUserAssociation(compositeCellKey: String) {
        dao.deleteUserTowerAssociation(compositeCellKey)
        val existing = dao.getEstimatedTowerLocation(compositeCellKey)
        if (existing != null) {
            dao.upsertEstimatedTowerLocation(
                existing.copy(
                    userConfirmedStationId = null,
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    /**
     * Pure computation helper exposed internally for unit testing of stationary binning & outlier rejection.
     */
    internal fun clusterStationarySamples(samples: List<SignalMeasurementEntity>): List<SignalMeasurementEntity> {
        if (samples.isEmpty()) return emptyList()
        // ~25m spatial grid binning (~0.00023 deg lat, ~0.00031 deg lon at Bulgaria's 42.7°N latitude)
        val bins = LinkedHashMap<Pair<Int, Int>, MutableList<SignalMeasurementEntity>>()
        for (s in samples) {
            val latBin = (s.userLatitude / 0.00023).toInt()
            val lonBin = (s.userLongitude / 0.00031).toInt()
            bins.getOrPut(latBin to lonBin) { ArrayList() }.add(s)
        }
        // Collapse each stationary bin into a single representative sample (median/average coords, median signal)
        return bins.values.map { bin ->
            if (bin.size == 1) {
                bin.first()
            } else {
                val avgLat = bin.map { it.userLatitude }.average()
                val avgLon = bin.map { it.userLongitude }.average()
                val sortedSig = bin.map { it.signalDbm }.sorted()
                val medianSig = sortedSig[sortedSig.size / 2]
                val bestAcc = bin.minOf { it.gpsAccuracyMeters }
                val minTa = bin.mapNotNull { it.timingAdvance?.takeIf { ta -> ta in 0..200 } }.minOrNull()
                bin.first().copy(
                    userLatitude = avgLat,
                    userLongitude = avgLon,
                    gpsAccuracyMeters = bestAcc,
                    signalDbm = medianSig,
                    timingAdvance = minTa
                )
            }
        }
    }

    internal fun rejectSpatialOutliers(binned: List<SignalMeasurementEntity>): List<SignalMeasurementEntity> {
        if (binned.size < 5) return binned
        val sortedLats = binned.map { it.userLatitude }.sorted()
        val sortedLons = binned.map { it.userLongitude }.sorted()
        val medLat = sortedLats[sortedLats.size / 2]
        val medLon = sortedLons[sortedLons.size / 2]

        val distances = binned.map {
            RfSpectrumCalculator.calculateDistanceMeters(medLat, medLon, it.userLatitude, it.userLongitude)
        }
        val sortedDists = distances.sorted()
        val medianDist = sortedDists[sortedDists.size / 2]
        val threshold = max(medianDist * 2.5, 400.0)
        val filtered = binned.zip(distances).filter { it.second <= threshold }.map { it.first }
        return if (filtered.size >= 3) filtered else binned
    }

    private suspend fun computeLocationEstimate(
        servingCell: LiveCellMeasurement,
        compositeKey: String,
        samples: List<SignalMeasurementEntity>,
        existing: EstimatedTowerLocationEntity?
    ): EstimatedTowerLocationEntity {
        val validSamples = samples.filter { it.gpsAccuracyMeters <= 60f }.ifEmpty { samples }
        val firstTs = validSamples.minOf { it.timestampMillis }
        val latestTs = validSamples.maxOf { it.timestampMillis }

        // 1. Spatial stationary clustering (prevents stationary measurement inflation)
        val distinctBins = clusterStationarySamples(validSamples)
        // 2. Spatial outlier rejection
        val cleanBins = rejectSpatialOutliers(distinctBins)

        var maxSpreadMeters = 0.0
        for (i in cleanBins.indices) {
            for (j in i + 1 until min(cleanBins.size, 50)) {
                val d = RfSpectrumCalculator.calculateDistanceMeters(
                    cleanBins[i].userLatitude,
                    cleanBins[i].userLongitude,
                    cleanBins[j].userLatitude,
                    cleanBins[j].userLongitude
                )
                if (d > maxSpreadMeters) maxSpreadMeters = d
            }
        }

        val maxDbm = cleanBins.maxOf { it.signalDbm }
        val minDbm = cleanBins.minOf { it.signalDbm }
        val minTa = cleanBins.mapNotNull { it.timingAdvance?.takeIf { ta -> ta in 0..200 } }.minOrNull()
        val cleanMnc = BulgarianOperator.normalizeMnc(servingCell.mnc, servingCell.mcc)

        // Require >= 3 geographically distinct locations and >= 50m spread
        val hasSufficientDistribution = cleanBins.size >= 3 && maxSpreadMeters >= 50.0

        if (!hasSufficientDistribution) {
            val unresolved = EstimatedTowerLocationEntity(
                compositeCellKey = compositeKey,
                mcc = servingCell.mcc,
                mnc = cleanMnc,
                rat = servingCell.compositeIdentity.rat,
                tacOrLac = servingCell.tacOrLac,
                cellId = servingCell.cellId ?: -1L,
                enbOrGnbId = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId,
                pci = servingCell.pciOrPscOrBsic,
                bandLabel = servingCell.frequencyInfo.bandName,
                estimatedLatitude = null,
                estimatedLongitude = null,
                uncertaintyRadiusMeters = 1500,
                confidenceIndicator = "UNRESOLVED",
                sampleCount = validSamples.size,
                distinctSpreadMeters = maxSpreadMeters,
                maxSignalDbm = maxDbm,
                minTimingAdvance = minTa,
                nearbyOfficialStationId = existing?.nearbyOfficialStationId,
                algorithmSummary = "Collecting spatially distinct locations (${cleanBins.size}/3 locations, ${maxSpreadMeters.toInt()}m/50m spread; ${validSamples.size} raw samples).",
                isResolvedEstimate = false,
                updatedAtMillis = System.currentTimeMillis(),
                distinctLocationCount = cleanBins.size,
                firstObservedMillis = firstTs,
                latestObservedMillis = latestTs,
                estimatedAzimuthDegrees = null,
                estimatedBeamwidthDegrees = null,
                userConfirmedStationId = existing?.userConfirmedStationId
            )
            dao.upsertEstimatedTowerLocation(unresolved)
            return unresolved
        }

        // 3. Weighted RF centroid over spatially distinct bins (damped 20dB logarithmic scale + GPS accuracy + TA weight)
        var weightedLatSum = 0.0
        var weightedLonSum = 0.0
        var totalWeight = 0.0

        for (s in cleanBins) {
            val clampedDeltaDb = (s.signalDbm - minDbm).coerceIn(0, 28)
            val signalWeight = 10.0.pow(clampedDeltaDb / 20.0)
            val gpsWeight = 1.0 / max(s.gpsAccuracyMeters.toDouble(), 6.0)
            val taWeight = when (val ta = s.timingAdvance) {
                null -> 1.0
                in 0..3 -> 1.45
                in 4..12 -> 1.15
                else -> 0.85
            }
            val w = signalWeight * gpsWeight * taWeight
            weightedLatSum += s.userLatitude * w
            weightedLonSum += s.userLongitude * w
            totalWeight += w
        }

        val centroidLat = weightedLatSum / totalWeight
        val centroidLon = weightedLonSum / totalWeight

        // 4. Find nearby official physical station for the same operator (never overwriting verified data)
        val deltaDeg = 0.015 // ~1.5 km search window
        val nearbyOfficial = dao.findNearbyVerifiedStationsForOperator(
            mcc = servingCell.mcc,
            mnc = cleanMnc,
            minLat = centroidLat - deltaDeg,
            maxLat = centroidLat + deltaDeg,
            minLon = centroidLon - deltaDeg,
            maxLon = centroidLon + deltaDeg
        )

        val expectedTaDistanceMeters = minTa?.let { RfSpectrumCalculator.lteTimingAdvanceToMeters(it) }
        val candidateOfficial = nearbyOfficial.minByOrNull { station ->
            val d = RfSpectrumCalculator.calculateDistanceMeters(
                centroidLat, centroidLon, station.latitude, station.longitude
            )
            if (expectedTaDistanceMeters != null) abs(d - expectedTaDistanceMeters) else d
        }

        // 5. Infer estimated antenna sector azimuth ONLY if we have >= 5 distinct bins with coherent bearing from candidate station
        var inferredAzimuth: Float? = null
        var inferredBeamwidth: Float? = null
        if (candidateOfficial != null && cleanBins.size >= 5) {
            var sinSum = 0.0
            var cosSum = 0.0
            for (s in cleanBins) {
                val bearing = RfSpectrumCalculator.calculateBearingDegrees(
                    candidateOfficial.latitude, candidateOfficial.longitude, s.userLatitude, s.userLongitude
                )
                val rad = Math.toRadians(bearing)
                sinSum += sin(rad)
                cosSum += cos(rad)
            }
            val meanVectorLen = sqrt(sinSum * sinSum + cosSum * cosSum) / cleanBins.size
            // Only infer directional beam when resultant vector length R >= 0.65 (genuinely directional footprint, not omnidirectional)
            if (meanVectorLen >= 0.65) {
                val meanAzimuth = (Math.toDegrees(atan2(sinSum, cosSum)) + 360.0) % 360.0
                inferredAzimuth = meanAzimuth.toFloat()
                // Angular dispersion estimate mapped to plausible directional sector width (45..110 deg)
                inferredBeamwidth = ((1.0 - meanVectorLen) * 180.0).coerceIn(45.0, 110.0).toFloat()
            }
        }

        val baseRadius = when {
            cleanBins.size >= 12 && maxSpreadMeters >= 300.0 -> 170
            cleanBins.size >= 6 && maxSpreadMeters >= 150.0 -> 340
            else -> 620
        }
        val taAdjustedRadius = if (expectedTaDistanceMeters != null) {
            min(baseRadius, max(140, expectedTaDistanceMeters + 160))
        } else {
            baseRadius
        }

        val confidenceLabel = when {
            cleanBins.size >= 12 && maxSpreadMeters >= 300.0 -> "HIGH"
            cleanBins.size >= 6 && maxSpreadMeters >= 120.0 -> "MEDIUM"
            else -> "LOW"
        }

        val summary = buildString {
            append("Spatially clustered RF centroid from ${cleanBins.size} distinct locations (${validSamples.size} raw samples, spread ${maxSpreadMeters.toInt()}m, peak $maxDbm dBm")
            if (minTa != null) {
                append(", min TA=$minTa (~${RfSpectrumCalculator.lteTimingAdvanceToMeters(minTa)}m)")
            }
            append(").")
            if (candidateOfficial != null) {
                append(" Candidate official ${servingCell.operator.shortName} site: ${candidateOfficial.stationId}.")
            }
            if (inferredAzimuth != null) {
                append(" Est. sector azimuth ${inferredAzimuth.toInt()}° (±${(inferredBeamwidth ?: 65f).toInt() / 2}°).")
            }
        }

        val resolvedEstimate = EstimatedTowerLocationEntity(
            compositeCellKey = compositeKey,
            mcc = servingCell.mcc,
            mnc = cleanMnc,
            rat = servingCell.compositeIdentity.rat,
            tacOrLac = servingCell.tacOrLac,
            cellId = servingCell.cellId ?: -1L,
            enbOrGnbId = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId,
            pci = servingCell.pciOrPscOrBsic,
            bandLabel = servingCell.frequencyInfo.bandName,
            estimatedLatitude = centroidLat,
            estimatedLongitude = centroidLon,
            uncertaintyRadiusMeters = taAdjustedRadius,
            confidenceIndicator = confidenceLabel,
            sampleCount = validSamples.size,
            distinctSpreadMeters = maxSpreadMeters,
            maxSignalDbm = maxDbm,
            minTimingAdvance = minTa,
            nearbyOfficialStationId = existing?.userConfirmedStationId ?: candidateOfficial?.stationId,
            algorithmSummary = summary,
            isResolvedEstimate = true,
            updatedAtMillis = System.currentTimeMillis(),
            distinctLocationCount = cleanBins.size,
            firstObservedMillis = firstTs,
            latestObservedMillis = latestTs,
            estimatedAzimuthDegrees = inferredAzimuth,
            estimatedBeamwidthDegrees = inferredBeamwidth,
            userConfirmedStationId = existing?.userConfirmedStationId
        )

        dao.upsertEstimatedTowerLocation(resolvedEstimate)
        return resolvedEstimate
    }
}
