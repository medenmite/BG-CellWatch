package com.example

import com.example.analytics.AnalyticsEngine
import com.example.analytics.AnalyticsFilter
import com.example.analytics.AnalyticsTimeRange
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.RoutePointEntity
import com.example.data.preferences.NotificationAlertPreferences
import com.example.data.preferences.UserPreferencesState
import com.example.export.ConnectionHistoryManager
import com.example.model.BulgarianOperator
import com.example.model.HandoverType
import com.example.model.LocationConfidence
import com.example.model.RadioAccessTech
import com.example.model.RfSpectrumCalculator
import com.example.model.TowerDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM Unit Tests for BG CellWatch Phase 2 Core Engines:
 * - LTE/NR/UMTS/GSM RF spectrum, DL/UL/reverse-duplex B20, and configurable gNodeB bit lengths
 * - Granular handover classifier (proven physical station switch vs serving cell change vs sector/band/NSA/RAT)
 * - Time-weighted AnalyticsEngine calculations & GPS route distance
 * - Geodesic bearing/destination math for directional antenna wedges
 * - Privacy & opt-in notification defaults
 */
class Phase2UnitTest {

    @Test
    fun rfSpectrum_decodesLteB20ReverseDuplexAndNrN78Tdd() {
        // LTE Band 20 (800 MHz) EARFCN 6300: DL = 806.0 MHz, UL = 847.0 MHz (reverse duplex)
        val b20 = RfSpectrumCalculator.decodeLteEarfcn(6300, 10000)
        assertEquals(20, b20.bandNumber)
        assertEquals("FDD", b20.duplexMode)
        assertNotNull(b20.downlinkFreqMhz)
        assertNotNull(b20.uplinkFreqMhz)
        assertEquals(806.0, b20.downlinkFreqMhz!!, 0.2)
        assertEquals(847.0, b20.uplinkFreqMhz!!, 0.2)

        // 5G NR n78 TDD (3500 MHz)
        val n78 = RfSpectrumCalculator.decodeNrArfcn(640000, 100000)
        assertEquals(78, n78.bandNumber)
        assertEquals("TDD", n78.duplexMode)
        assertTrue(n78.frequencyRange.contains("FR1"))
        assertEquals(n78.downlinkFreqMhz, n78.uplinkFreqMhz)

        // Configurable 5G NR gNodeB bit length (22 bits vs 28 bits)
        val nci = (123456L shl 14) or 7L
        assertEquals(123456L, RfSpectrumCalculator.deriveNrGnodebId(nci, 22))
        assertEquals(7, RfSpectrumCalculator.deriveNrSectorId(nci, 22))
    }

    @Test
    fun handoverClassifier_distinguishesPhysicalStationSwitchFromUnverifiedCellChange() {
        val baseEvent = ConnectionEventEntity(
            eventId = 1L,
            startTimestampMillis = 1000L,
            endTimestampMillis = 5000L,
            durationMillis = 4000L,
            operatorMcc = "284",
            operatorMnc = "05",
            operatorName = "Yettel Bulgaria",
            networkTechnology = RadioAccessTech.LTE.label,
            compositeCellKey = "284-05-LTE-1200-51200011",
            cellId = 51200011L,
            tacOrLac = 1200,
            pci = 101,
            enbOrGnbId = 200000L,
            sectorId = 11,
            arfcn = 1600,
            bandLabel = "B3 (1800 MHz)",
            frequencyMhz = 1845.0,
            signalDbm = -88,
            rsrp = -88,
            rsrq = -9,
            rssi = null,
            sinr = 12,
            timingAdvance = 2,
            stationId = "CRC-SOF-001",
            towerLatitude = 42.6977,
            towerLongitude = 23.3219,
            towerAddress = "Sofia Center",
            userLatitude = 42.6970,
            userLongitude = 23.3210,
            gpsAccuracyMeters = 10f,
            distanceToTowerMeters = 100.0,
            locationConfidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
            locationSourceCode = TowerDataSource.CRC_OFFICIAL.code,
            handoverTypeCode = HandoverType.INITIAL.code
        )

        // Initial lock when no previous event exists
        assertEquals(
            HandoverType.INITIAL,
            ConnectionHistoryManager.classifyHandover(
                previous = null,
                regainedFromNoService = false,
                newCompositeKey = baseEvent.compositeCellKey,
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200000L,
                newStationId = "CRC-SOF-001",
                newIsProvenPhysicalStation = true
            )
        )

        // Same station, same band, different sector -> SECTOR_SWITCH
        assertEquals(
            HandoverType.SECTOR_SWITCH,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent,
                regainedFromNoService = false,
                newCompositeKey = "284-05-LTE-1200-51200012",
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200000L,
                newStationId = "CRC-SOF-001",
                newIsProvenPhysicalStation = true
            )
        )

        // Same station, different band -> BAND_CHANGE
        assertEquals(
            HandoverType.BAND_CHANGE,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent,
                regainedFromNoService = false,
                newCompositeKey = "284-05-LTE-1200-51200021",
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B7 (2600 MHz)",
                newEnbOrGnbId = 200000L,
                newStationId = "CRC-SOF-001",
                newIsProvenPhysicalStation = true
            )
        )

        // Proven distinct physical station -> STATION_SWITCH
        assertEquals(
            HandoverType.STATION_SWITCH,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent,
                regainedFromNoService = false,
                newCompositeKey = "284-05-LTE-1200-51200511",
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200002L,
                newStationId = "CRC-SOF-002",
                newIsProvenPhysicalStation = true
            )
        )

        // Unresolved new cell -> SERVING_CELL_CHANGE (never falsely claims STATION_SWITCH)
        assertEquals(
            HandoverType.SERVING_CELL_CHANGE,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent.copy(stationId = null, locationConfidenceCode = LocationConfidence.UNRESOLVED.code),
                regainedFromNoService = false,
                newCompositeKey = "284-05-LTE-1200-51200999",
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200009L,
                newStationId = null,
                newIsProvenPhysicalStation = false
            )
        )

        // 5G NSA attached on same LTE anchor -> NR_NSA_CONNECTED
        assertEquals(
            HandoverType.NR_NSA_CONNECTED,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent,
                regainedFromNoService = false,
                newCompositeKey = baseEvent.compositeCellKey,
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.NR_NSA.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200000L,
                newStationId = "CRC-SOF-001",
                newIsProvenPhysicalStation = true
            )
        )

        // 5G NSA detached back to LTE -> NR_NSA_DISCONNECTED
        assertEquals(
            HandoverType.NR_NSA_DISCONNECTED,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent.copy(networkTechnology = RadioAccessTech.NR_NSA.label),
                regainedFromNoService = false,
                newCompositeKey = baseEvent.compositeCellKey,
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200000L,
                newStationId = "CRC-SOF-001",
                newIsProvenPhysicalStation = true
            )
        )

        // Operator switch -> OPERATOR_CHANGE
        assertEquals(
            HandoverType.OPERATOR_CHANGE,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent,
                regainedFromNoService = false,
                newCompositeKey = "284-01-LTE-1100-100001",
                newOperatorMnc = "01",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 10000L,
                newStationId = "CRC-A1-01",
                newIsProvenPhysicalStation = true
            )
        )

        // Recovery after service loss -> CONNECTIVITY_REGAINED
        assertEquals(
            HandoverType.CONNECTIVITY_REGAINED,
            ConnectionHistoryManager.classifyHandover(
                previous = baseEvent.copy(compositeCellKey = "NO_SERVICE"),
                regainedFromNoService = true,
                newCompositeKey = baseEvent.compositeCellKey,
                newOperatorMnc = "05",
                newTechnologyLabel = RadioAccessTech.LTE.label,
                newBandLabel = "B3 (1800 MHz)",
                newEnbOrGnbId = 200000L,
                newStationId = "CRC-SOF-001",
                newIsProvenPhysicalStation = true
            )
        )
    }

    @Test
    fun analyticsEngine_computesTimeWeightedPercentagesAndRouteDistance() {
        val now = 1_750_000_000_000L
        val e1 = ConnectionEventEntity(
            eventId = 1, startTimestampMillis = now - 100_000L, endTimestampMillis = now - 40_000L, durationMillis = 60_000L,
            operatorMcc = "284", operatorMnc = "05", operatorName = "Yettel", networkTechnology = RadioAccessTech.LTE.label,
            compositeCellKey = "284-05-LTE-100-1001", cellId = 1001, tacOrLac = 100, pci = 10, enbOrGnbId = 4, sectorId = 1,
            arfcn = 1600, bandLabel = "B3 (1800 MHz)", frequencyMhz = 1845.0, signalDbm = -80, rsrp = -80, rsrq = -8, rssi = null,
            sinr = 15, timingAdvance = 1, stationId = "ST-1", towerLatitude = 42.7, towerLongitude = 23.3, towerAddress = "Sofia 1",
            userLatitude = 42.7, userLongitude = 23.3, gpsAccuracyMeters = 8f, distanceToTowerMeters = 50.0,
            locationConfidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code, locationSourceCode = TowerDataSource.CRC_OFFICIAL.code,
            handoverTypeCode = HandoverType.INITIAL.code
        )
        val e2 = e1.copy(
            eventId = 2, startTimestampMillis = now - 40_000L, endTimestampMillis = now, durationMillis = 40_000L,
            networkTechnology = RadioAccessTech.NR_NSA.label, compositeCellKey = "284-05-LTE-100-1002", cellId = 1002,
            bandLabel = "n78 (3500 MHz)", signalDbm = -90, stationId = "ST-2",
            handoverTypeCode = HandoverType.STATION_SWITCH.code
        )
        val routes = listOf(
            RoutePointEntity(1, 1L, now - 50_000L, 42.6977, 23.3219, 8f, "284", "05", "LTE", "284-05-LTE-100-1001", "ST-1", "B3", -80, null, null, false, null, null),
            RoutePointEntity(2, 1L, now - 30_000L, 42.6987, 23.3219, 8f, "284", "05", "NR", "284-05-LTE-100-1002", "ST-2", "n78", -90, null, null, true, 2L, null)
        )

        val summary = AnalyticsEngine.compute(
            allEvents = listOf(e1, e2),
            allRoutePoints = routes,
            allEstimates = emptyList(),
            filter = AnalyticsFilter(timeRange = AnalyticsTimeRange.ALL_TIME),
            nowMillis = now
        )

        assertEquals(100_000L, summary.totalMonitoredDurationMillis)
        assertEquals(2, summary.uniqueCellsCount)
        assertEquals(2, summary.uniqueStationsCount)
        assertEquals(1, summary.physicalTowerHandoversCount)
        assertEquals(-84.0, summary.avgSignalDbm!!, 0.01) // (60*-80 + 40*-90)/100 = -84.0
        assertEquals(-80, summary.strongestSignalDbm)
        assertEquals(-90, summary.weakestSignalDbm)
        assertTrue(summary.recordedDistanceMeters in 100.0..120.0)
        assertEquals(60f, summary.techUsage.first().percentage, 0.5f)
        assertEquals(2, summary.topCells.size)
        assertEquals(2, summary.topStations.size)
    }

    @Test
    fun preferencesAndGeodesicDefaults_areAccurateAndNonIntrusive() {
        val notifDefaults = NotificationAlertPreferences()
        assertFalse(notifDefaults.notifyServingCellChange)
        assertFalse(notifDefaults.notifyTowerHandover)
        assertFalse(notifDefaults.notify4g5gSwitch)
        assertFalse(notifDefaults.notifyUnknownCell)
        assertFalse(notifDefaults.notifyConnectivityChange)

        val prefs = UserPreferencesState()
        assertEquals(UserPreferencesState.DEFAULT_DARK_STYLE_URL, prefs.resolveMapStyleUrl(isDarkTheme = true))
        assertEquals(UserPreferencesState.DEFAULT_LIGHT_STYLE_URL, prefs.resolveMapStyleUrl(isDarkTheme = false))
        assertFalse(prefs.enableDemoPreviewData)

        // Bearing & destination round-trip (500m due East from Sofia center)
        val (destLat, destLon) = RfSpectrumCalculator.destinationPoint(42.6977, 23.3219, 90.0, 500.0)
        val dist = RfSpectrumCalculator.calculateDistanceMeters(42.6977, 23.3219, destLat, destLon)
        val bearing = RfSpectrumCalculator.calculateBearingDegrees(42.6977, 23.3219, destLat, destLon)
        assertEquals(500.0, dist, 2.0)
        assertEquals(90.0, bearing, 1.0)
    }
}
