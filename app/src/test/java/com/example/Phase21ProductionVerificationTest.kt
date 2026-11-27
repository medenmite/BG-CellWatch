package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CellWatchDatabase
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.MonitoringSessionEntity
import com.example.data.local.PhysicalStationEntity
import com.example.data.local.RoutePointEntity
import com.example.data.local.SignalMeasurementEntity
import com.example.data.local.SpeedTestResultEntity
import com.example.data.local.UserTowerAssociationEntity
import com.example.data.remote.BulgarianTowerDataProvider
import com.example.export.ConnectionHistoryManager
import com.example.export.DataExportBackupManager
import com.example.model.AppLanguageMode
import com.example.model.BulgarianOperator
import com.example.model.CellularSnapshot
import com.example.model.FrequencyInfo
import com.example.model.HandoverType
import com.example.model.LiveCellMeasurement
import com.example.model.LocationConfidence
import com.example.model.RadioAccessTech
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.TowerDataSource
import com.example.model.UserGpsState
import com.example.resolution.TowerEstimationEngine
import com.example.resolution.TowerResolutionEngine
import com.example.service.CellWatchForegroundService
import com.example.telephony.TelephonyMonitorManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.GZIPOutputStream

/**
 * Phase 2.1 Production Readiness & Final Verification Automated Test Suite.
 *
 * Verifies:
 * 1. OpenCelliD GZIP magic-byte auto-decompression, MCC 284 filtering, leading-zero MNC normalization,
 *    duplicate/invalid row handling, 64-bit NR NCI parsing, and metadata preservation on startup.
 * 2. CRC/NCPHA CSV & GeoJSON import + non-destructive refresh preserving all user tables.
 * 3. Offline cellular identity resolution (exact, relaxed, sibling eNodeB, 64-bit NR, user-confirmed, unresolved).
 * 4. Missing/invalid telephony metric handling (no 0 coercion) & TelephonyMonitorManager Dual SIM + release lifecycle.
 * 5. ConnectionHistoryManager duplicate suppression, handover classification, duration math, startup recovery,
 *    and concurrent mutex safety.
 * 6. CellWatchForegroundService permission guard, start/stop lifecycle, and clean teardown.
 * 7. DataExportBackupManager JSON v2 full backup/restore round-trip and validation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase21ProductionVerificationTest {

    private fun buildTestDb(context: Context): CellWatchDatabase {
        return Room.inMemoryDatabaseBuilder(context, CellWatchDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private fun gzipBytes(text: String): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            gz.write(text.toByteArray(Charsets.UTF_8))
        }
        return baos.toByteArray()
    }

    private fun makeLiveCell(
        rat: RadioAccessTech = RadioAccessTech.LTE,
        mcc: String = "284",
        mnc: String = "05",
        cellId: Long? = 51200011L,
        tacOrLac: Int? = 1500,
        pci: Int? = 123,
        arfcn: Int? = 1600,
        signalDbm: Int? = -84,
        rsrp: Int? = -84,
        rsrq: Int? = -9,
        sinr: Int? = 14,
        timingAdvance: Int? = 3,
        gnodebBits: Int = 24,
        timestampMillis: Long = 1_760_000_000_000L
    ): LiveCellMeasurement {
        val op = BulgarianOperator.fromMccMnc(mcc, mnc)
        val freqInfo = when (rat) {
            RadioAccessTech.LTE, RadioAccessTech.LTE_CA ->
                if (arfcn != null) RfSpectrumCalculator.decodeLteEarfcn(arfcn, 20000)
                else FrequencyInfo(null, "Unavailable", null, null, null, "EARFCN", null)
            RadioAccessTech.NR_SA, RadioAccessTech.NR_NSA ->
                if (arfcn != null) RfSpectrumCalculator.decodeNrArfcn(arfcn)
                else FrequencyInfo(null, "Unavailable", null, null, null, "NR-ARFCN", null)
            else -> FrequencyInfo(null, "Unavailable", null, null, null, "ARFCN", null)
        }
        val enb = if (rat == RadioAccessTech.LTE || rat == RadioAccessTech.LTE_CA) {
            cellId?.let { RfSpectrumCalculator.deriveLteEnodebId(it) }
        } else null
        val gnb = if (rat == RadioAccessTech.NR_SA || rat == RadioAccessTech.NR_NSA) {
            cellId?.let { RfSpectrumCalculator.deriveNrGnodebId(it, gnodebBits) }
        } else null
        val sector = when {
            rat == RadioAccessTech.LTE || rat == RadioAccessTech.LTE_CA ->
                cellId?.let { RfSpectrumCalculator.deriveLteSectorId(it) }
            rat == RadioAccessTech.NR_SA || rat == RadioAccessTech.NR_NSA ->
                cellId?.let { RfSpectrumCalculator.deriveNrSectorId(it, gnodebBits) }
            else -> null
        }
        return LiveCellMeasurement(
            subscriptionId = 1,
            isRegistered = true,
            isSecondaryServing = false,
            rat = rat,
            mcc = mcc,
            mnc = mnc,
            operatorName = op.displayName,
            operator = op,
            cellId = cellId,
            tacOrLac = tacOrLac,
            pciOrPscOrBsic = pci,
            derivedEnodebId = enb,
            derivedGnodebId = gnb,
            gnodebBitLengthUsed = if (gnb != null) gnodebBits else null,
            sectorId = sector,
            arfcn = arfcn,
            frequencyInfo = freqInfo,
            signalDbm = signalDbm,
            rsrp = rsrp,
            rsrq = rsrq,
            rssi = null,
            sinr = sinr,
            timingAdvance = timingAdvance,
            asuLevel = 55,
            signalLevelBars = 3,
            timestampMillis = timestampMillis
        )
    }

    private fun makeSnapshot(
        primary: LiveCellMeasurement?,
        effectiveTech: RadioAccessTech = primary?.rat ?: RadioAccessTech.NO_SERVICE,
        timestampMillis: Long = primary?.timestampMillis ?: 1_760_000_000_000L,
        serviceStateSummary: String = if (primary != null) "IN_SERVICE" else "OUT_OF_SERVICE"
    ): CellularSnapshot {
        return CellularSnapshot(
            subscriptionId = 1,
            primaryServingCell = primary,
            secondaryNrCell = null,
            effectiveTechnology = effectiveTech,
            displayOverrideNote = null,
            is5gIconWithoutNrCellInfo = false,
            carrierAggregationStatus = "Single Carrier",
            neighbors = emptyList(),
            simOperatorName = primary?.operatorName ?: "Yettel Bulgaria",
            networkOperatorName = primary?.operatorName ?: "Unavailable",
            isRoaming = false,
            timestampMillis = timestampMillis,
            isPreviewDemoMode = false,
            serviceStateSummary = serviceStateSummary
        )
    }

    @Test
    fun openCellIdGzipImport_normalizesMnc_parses64BitNr_filtersInvalidAndPreservesMetadata() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = buildTestDb(context)
        try {
            val dao = db.cellWatchDao()
            val provider = BulgarianTowerDataProvider(context, dao)

            // 64-bit 36-bit NR NCI exceeding Int.MAX_VALUE: gNodeB = 6_501_205, sector = 3 (24-bit gNB => shift 12)
            val nrNci64 = (6_501_205L shl 12) or 3L
            assertTrue("Test NCI must exceed 32-bit Int.MAX_VALUE", nrNci64 > Int.MAX_VALUE.toLong())

            val csvContent = """
                radio,mcc,net,area,cell,unit,lon,lat,range,samples,changeable,created,updated,averageSignal
                LTE,284,5,1500,51200011,120,23.3219,42.6977,850,42,1,1700000000,1700001000,-85
                LTE,284,05,1500,51200011,120,23.3219,42.6977,850,42,1,1700000000,1700001000,-85
                LTE,284,5,1500,51200012,121,23.3220,42.6978,800,30,1,1700000000,1700001000,-88
                NR,284,1,2100,$nrNci64,305,23.3300,42.6900,600,15,1,1700000000,1700001000,-79
                UMTS,284,3,310,196609,44,24.7453,42.1354,1200,20,1,1700000000,1700001000,-91
                LTE,262,1,100,999999,10,13.4050,52.5200,500,10,1,1700000000,1700001000,-80
                LTE,284,5,1500,bad_cid,10,23.3219,42.6977,500,5,1,1700000000,1700001000,-80
                LTE,284,5,1500,51200099,10,10.0000,10.0000,500,5,1,1700000000,1700001000,-80
                MALFORMED_SHORT_ROW,284
            """.trimIndent()

            // Feed GZIP-compressed bytes with NO filename hint — verifies 0x1F 0x8B magic-byte auto-decompression
            val gzBytes = gzipBytes(csvContent)
            val result = provider.parseAndStoreOpenCellIdCsvStream(
                inputStream = ByteArrayInputStream(gzBytes),
                sourceLabel = "content://com.android.providers.downloads/document/42",
                nrGnodebBitLength = 24,
                onProgress = {}
            )

            assertTrue(result.success)
            assertEquals("Expected 4 unique valid BG cells (2 LTE sectors + 1 NR + 1 UMTS)", 4, result.cellularSectorsImported)
            assertEquals("Expected 3 unique sites (2 LTE sectors share 1 eNodeB site)", 3, result.physicalStationsImported)
            assertEquals("Duplicate LTE row (5 vs 05) must be skipped", 1, result.duplicatesSkipped)
            assertEquals("3 invalid BG rows (bad CID, out-of-BG coords, short row)", 3, result.invalidRowsSkipped)

            val lteCell = dao.getCellByCompositeKey("284-05-LTE-1500-51200011")
            assertNotNull("Leading-zero MNC 5 must normalize to 05", lteCell)
            assertEquals(51200011L shr 8, lteCell!!.enbOrGnbId)
            assertEquals(11, lteCell.sectorId)

            val nrCell = dao.getCellByCompositeKey("284-01-NR-2100-$nrNci64")
            assertNotNull("64-bit NR NCI must be stored verbatim", nrCell)
            assertEquals(nrNci64, nrCell!!.cellId)
            assertEquals(6_501_205L, nrCell.enbOrGnbId)
            assertEquals(3, nrCell.sectorId)

            val umtsCell = dao.getCellByCompositeKey("284-03-UMTS-310-196609")
            assertNotNull("MNC 3 must normalize to 03", umtsCell)
            assertEquals(3L, umtsCell!!.enbOrGnbId) // 196609 shr 16 == 3
            assertEquals(1, umtsCell.sectorId)

            // Restart check: initializeDefaultMetadataIfEmpty() must NOT clobber imported counts/timestamps
            provider.initializeDefaultMetadataIfEmpty()
            val ocidMeta = dao.getDataSourceMetadataByCode(TowerDataSource.OPENCELLID.code)
            assertNotNull(ocidMeta)
            assertEquals(4, ocidMeta!!.recordCount)
            assertNotNull("Import timestamp must survive restart metadata initialization", ocidMeta.lastImportTimestampMillis)
        } finally {
            db.close()
        }
    }

    @Test
    fun officialRegisterImport_supportsCsvAndGeoJsonAndPreservesUserHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = buildTestDb(context)
        try {
            val dao = db.cellWatchDao()
            val provider = BulgarianTowerDataProvider(context, dao)

            // Seed user data before importing/deleting official towers
            val sid = dao.insertSession(
                MonitoringSessionEntity(
                    name = "User Drive",
                    startTimestampMillis = 1_760_000_000_000L,
                    endTimestampMillis = 1_760_000_060_000L,
                    durationMillis = 60_000L,
                    status = "COMPLETED"
                )
            )
            dao.insertConnectionEvent(
                ConnectionEventEntity(
                    startTimestampMillis = 1_760_000_000_000L,
                    endTimestampMillis = 1_760_000_060_000L,
                    durationMillis = 60_000L,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    operatorName = "Yettel Bulgaria",
                    networkTechnology = "4G LTE",
                    compositeCellKey = "284-05-LTE-1500-51200011",
                    cellId = 51200011L,
                    tacOrLac = 1500,
                    pci = 120,
                    enbOrGnbId = 200000L,
                    sectorId = 11,
                    arfcn = 1600,
                    bandLabel = "B3 (1800 MHz)",
                    frequencyMhz = 1845.0,
                    signalDbm = -82,
                    rsrp = -82,
                    rsrq = -8,
                    rssi = null,
                    sinr = 15,
                    timingAdvance = 2,
                    stationId = null,
                    towerLatitude = null,
                    towerLongitude = null,
                    towerAddress = null,
                    userLatitude = 42.6977,
                    userLongitude = 23.3219,
                    gpsAccuracyMeters = 8f,
                    distanceToTowerMeters = null,
                    locationConfidenceCode = LocationConfidence.UNRESOLVED.code,
                    locationSourceCode = TowerDataSource.UNKNOWN.code,
                    handoverTypeCode = HandoverType.INITIAL.code,
                    sessionId = sid
                )
            )
            dao.insertRoutePoint(
                RoutePointEntity(
                    sessionId = sid,
                    timestampMillis = 1_760_000_010_000L,
                    latitude = 42.6977,
                    longitude = 23.3219,
                    accuracyMeters = 8f,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    rat = "LTE",
                    compositeCellKey = "284-05-LTE-1500-51200011",
                    stationId = null,
                    bandLabel = "B3",
                    signalDbm = -82,
                    rsrq = -8,
                    sinr = 15
                )
            )

            val nrNci64 = (610_100L shl 12) or 7L
            val crcCsv = """
                station_id,operator,mnc,lat,lon,address,city,rat,cell_id,tac,azimuth,beamwidth
                SOF-101,Yettel Bulgaria,05,42.6975,23.3215,Blvd Vitosha 10,Sofia,NR,$nrNci64,1500,120,65
                SOF-101,Yettel Bulgaria,05,42.6975,23.3215,Blvd Vitosha 10,Sofia,NR,$nrNci64,1500,120,65
                BAD-OUT,Yettel Bulgaria,05,55.0000,10.0000,Outside BG,Berlin,LTE,12345,100,0,65
            """.trimIndent()

            val crcRes = provider.parseAndStoreOfficialRegisterCsvReader(
                reader = BufferedReader(StringReader(crcCsv)),
                targetSource = TowerDataSource.CRC_OFFICIAL,
                sourceLabel = "crc_sofia.csv",
                nrGnodebBitLength = 24,
                onProgress = {}
            )
            assertTrue(crcRes.success)
            assertEquals(1, crcRes.physicalStationsImported)
            assertEquals(1, crcRes.cellularSectorsImported)
            assertEquals(1, crcRes.duplicatesSkipped)
            assertEquals(1, crcRes.invalidRowsSkipped)

            val crcStation = dao.getPhysicalStationById("CRC-SOF-101")
            assertNotNull(crcStation)
            assertTrue(crcStation!!.isVerifiedPhysical)
            assertEquals("Sofia", crcStation.city)

            val crcNrCell = dao.getCellByCompositeKey("284-05-NR-1500-$nrNci64")
            assertNotNull(crcNrCell)
            assertEquals(610_100L, crcNrCell!!.enbOrGnbId)
            assertEquals(7, crcNrCell.sectorId)
            assertEquals(120f, crcNrCell.azimuthDegrees)

            val ncphaGeoJson = """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [27.9147, 43.2141] },
                      "properties": {
                        "stationId": "VAR-202",
                        "operator": "A1 Bulgaria",
                        "mnc": "01",
                        "address": "Blvd Slivnitsa 25",
                        "city": "Varna",
                        "rat": "LTE",
                        "cellId": 40960021,
                        "tac": 4100,
                        "azimuth": 240
                      }
                    }
                  ]
                }
            """.trimIndent()

            val ncphaRes = provider.parseAndStoreJsonOrGeoJson(
                reader = BufferedReader(StringReader(ncphaGeoJson)),
                targetSource = TowerDataSource.NCPHA_OFFICIAL,
                sourceLabel = "ncpha_varna.geojson",
                nrGnodebBitLength = 24,
                onProgress = {}
            )
            assertTrue(ncphaRes.success)
            assertEquals(1, ncphaRes.physicalStationsImported)
            assertEquals(1, ncphaRes.cellularSectorsImported)

            // Deleting imported CRC towers must never erase user sessions, events, or routes
            dao.deleteCellsBySource(TowerDataSource.CRC_OFFICIAL.code)
            dao.deletePhysicalStationsBySource(TowerDataSource.CRC_OFFICIAL.code)
            assertEquals(1, dao.getAllSessionsSnapshot().size)
            assertEquals(1, dao.getAllConnectionEventsSnapshot().size)
            assertEquals(1, dao.getAllRoutePointsSnapshot().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun offlineTowerResolution_handlesExactRelaxedSibling64BitNrUserConfirmedAndUnknown() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = buildTestDb(context)
        try {
            val dao = db.cellWatchDao()
            val provider = BulgarianTowerDataProvider(context, dao)
            val estimator = TowerEstimationEngine(dao)
            val resolver = TowerResolutionEngine(dao, estimator)

            val nrNci64 = (501_205L shl 12) or 5L
            val ocidCsv = """
                radio,mcc,net,area,cell,unit,lon,lat,range,samples,changeable
                LTE,284,5,1500,51200011,120,23.3219,42.6977,800,50,1
                NR,284,5,2500,$nrNci64,333,23.3250,42.6990,500,25,1
            """.trimIndent()
            provider.parseAndStoreOpenCellIdCsvReader(BufferedReader(StringReader(ocidCsv)), "test.csv", 24) {}

            val userGps = UserGpsState(42.6970, 23.3210, 10f, null, null, 1_760_000_000_000L)

            // 1. Exact LTE match
            val exactLte = resolver.resolveServingTower(
                servingCell = makeLiveCell(rat = RadioAccessTech.LTE, mnc = "05", cellId = 51200011L, tacOrLac = 1500),
                userGps = userGps,
                includeDemoPreview = false,
                recordMeasurementsForHeatmap = false
            )
            assertNotNull(exactLte)
            assertEquals(LocationConfidence.CROWDSOURCED_ESTIMATE, exactLte!!.confidence)
            assertEquals(42.6977, exactLte.latitude, 0.0001)

            // 2. Relaxed LTE match when TAC differs or is null
            val relaxedLte = resolver.resolveServingTower(
                servingCell = makeLiveCell(rat = RadioAccessTech.LTE, mnc = "05", cellId = 51200011L, tacOrLac = null),
                userGps = userGps,
                includeDemoPreview = false,
                recordMeasurementsForHeatmap = false
            )
            assertNotNull("Relaxed match without TAC must resolve", relaxedLte)
            assertEquals(42.6977, relaxedLte!!.latitude, 0.0001)

            // 3. Sibling LTE sector match on the same eNodeB (sector 13 shares eNodeB 200000 with sector 11)
            val siblingSectorCid = (51200011L and 0xFFFFFF00L) or 13L
            val siblingMatch = resolver.resolveServingTower(
                servingCell = makeLiveCell(rat = RadioAccessTech.LTE, mnc = "05", cellId = siblingSectorCid, tacOrLac = 1500),
                userGps = userGps,
                includeDemoPreview = false,
                recordMeasurementsForHeatmap = false
            )
            assertNotNull("Sibling sector on same eNodeB must resolve", siblingMatch)
            assertTrue(siblingMatch!!.technicalNotes.orEmpty().contains("sibling sector", ignoreCase = true))

            // 4. 64-bit NR SA match
            val nrMatch = resolver.resolveServingTower(
                servingCell = makeLiveCell(rat = RadioAccessTech.NR_SA, mnc = "05", cellId = nrNci64, tacOrLac = 2500, arfcn = 640000),
                userGps = userGps,
                includeDemoPreview = false,
                recordMeasurementsForHeatmap = false
            )
            assertNotNull("64-bit NR NCI must resolve offline", nrMatch)
            assertEquals(nrNci64, nrMatch!!.cellId)
            assertEquals(42.6990, nrMatch.latitude, 0.0001)

            // 5. Unknown cell with SAME PCI (120) and right next to the known tower MUST return null (never PCI/GPS guessed)
            val unknownSamePci = resolver.resolveServingTower(
                servingCell = makeLiveCell(rat = RadioAccessTech.LTE, mnc = "05", cellId = 99999901L, tacOrLac = 1500, pci = 120),
                userGps = UserGpsState(42.6977, 23.3219, 5f, null, null, 1_760_000_000_000L),
                includeDemoPreview = false,
                recordMeasurementsForHeatmap = false
            )
            assertNull("Unknown cell must NEVER falsely match by PCI or GPS proximity", unknownSamePci)

            // 6. User-confirmed association overrides crowdsourced OpenCelliD coordinates
            val officialStation = PhysicalStationEntity(
                stationId = "CRC-SOF-REAL",
                externalStationCode = "SOF-REAL",
                operatorMcc = "284",
                operatorMnc = "05",
                operatorName = "Yettel Bulgaria",
                latitude = 42.6981,
                longitude = 23.3225,
                address = "Verified Rooftop Mast",
                city = "Sofia",
                supportedRats = "LTE,NR",
                sourceCode = TowerDataSource.CRC_OFFICIAL.code,
                confidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
                technicalInfo = "Official CRC",
                isVerifiedPhysical = true,
                isDemoPreview = false
            )
            dao.insertPhysicalStation(officialStation)
            dao.upsertUserTowerAssociation(
                UserTowerAssociationEntity(
                    compositeCellKey = "284-05-LTE-1500-51200011",
                    stationId = "CRC-SOF-REAL",
                    operatorMcc = "284",
                    operatorMnc = "05",
                    rat = "LTE",
                    cellId = 51200011L,
                    tacOrLac = 1500,
                    confirmedAtMillis = 1_760_000_000_000L,
                    notes = "Field verified"
                )
            )
            val userConfirmed = resolver.resolveServingTower(
                servingCell = makeLiveCell(rat = RadioAccessTech.LTE, mnc = "05", cellId = 51200011L, tacOrLac = 1500),
                userGps = userGps,
                includeDemoPreview = false,
                recordMeasurementsForHeatmap = false
            )
            assertNotNull(userConfirmed)
            assertEquals(LocationConfidence.USER_CONFIRMED, userConfirmed!!.confidence)
            assertEquals("CRC-SOF-REAL", userConfirmed.stationId)
            assertEquals(42.6981, userConfirmed.latitude, 0.0001)
        } finally {
            db.close()
        }
    }

    @Test
    fun missingTelephonyValues_stayNull_andTelephonyMonitorLifecycleCleansUpSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Unavailable radio metrics must remain null, never coerced to 0
        val sparseCell = makeLiveCell(
            cellId = null,
            tacOrLac = null,
            pci = null,
            arfcn = null,
            signalDbm = null,
            rsrp = null,
            rsrq = null,
            sinr = null,
            timingAdvance = null
        )
        assertNull(sparseCell.rsrp)
        assertNull(sparseCell.rsrq)
        assertNull(sparseCell.sinr)
        assertNull(sparseCell.timingAdvance)
        assertNull(sparseCell.pciOrPscOrBsic)
        assertNull(sparseCell.arfcn)
        assertFalse("Missing Cell ID must fail compositeIdentity.isValid", sparseCell.compositeIdentity.isValid)

        val zeroCidCell = makeLiveCell(cellId = 0L)
        assertFalse("Zero Cell ID must fail compositeIdentity.isValid", zeroCidCell.compositeIdentity.isValid)

        val unavailableSentinelCell = makeLiveCell(cellId = Int.MAX_VALUE.toLong())
        assertFalse("Int.MAX_VALUE sentinel Cell ID must fail compositeIdentity.isValid", unavailableSentinelCell.compositeIdentity.isValid)

        val manager = TelephonyMonitorManager(context)
        try {
            manager.setDemoPreviewMode(false)
            manager.setDualSimConfig(subscriptionId = 2, monitorSimultaneously = true)
            manager.setDualSimConfig(subscriptionId = -1, monitorSimultaneously = false)
            manager.setGnodebBitLength(28)
            assertFalse(manager.isMonitoringActive.value)
        } finally {
            manager.release()
        }
        assertFalse(manager.isMonitoringActive.value)
    }

    @Test
    fun connectionHistoryManager_deduplicates_tracksHandoversDurations_recoversSessions_andSerializesConcurrency() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = buildTestDb(context)
        try {
            val dao = db.cellWatchDao()
            val history = ConnectionHistoryManager(dao)

            // 1. Seed an orphaned ACTIVE session from a prior crash/OS kill and confirm startup recovery
            val orphanId = dao.insertSession(
                MonitoringSessionEntity(
                    name = "Crashed Session",
                    startTimestampMillis = 1_750_000_000_000L,
                    endTimestampMillis = null,
                    durationMillis = 0L,
                    status = "ACTIVE"
                )
            )
            dao.insertConnectionEvent(
                ConnectionEventEntity(
                    startTimestampMillis = 1_750_000_000_000L,
                    endTimestampMillis = 1_750_000_045_000L,
                    durationMillis = 45_000L,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    operatorName = "Yettel Bulgaria",
                    networkTechnology = "4G LTE",
                    compositeCellKey = "284-05-LTE-1500-51200011",
                    cellId = 51200011L,
                    tacOrLac = 1500,
                    pci = 120,
                    enbOrGnbId = 200000L,
                    sectorId = 11,
                    arfcn = 1600,
                    bandLabel = "B3 (1800 MHz)",
                    frequencyMhz = 1845.0,
                    signalDbm = -85,
                    rsrp = -85,
                    rsrq = -9,
                    rssi = null,
                    sinr = 12,
                    timingAdvance = 2,
                    stationId = "CRC-A",
                    towerLatitude = 42.6977,
                    towerLongitude = 23.3219,
                    towerAddress = "Site A",
                    userLatitude = 42.6970,
                    userLongitude = 23.3210,
                    gpsAccuracyMeters = 8f,
                    distanceToTowerMeters = 100.0,
                    locationConfidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
                    locationSourceCode = TowerDataSource.CRC_OFFICIAL.code,
                    handoverTypeCode = HandoverType.INITIAL.code,
                    sessionId = orphanId
                )
            )

            history.recoverInterruptedSessionsOnStartup()
            val recovered = dao.getSessionById(orphanId)
            assertNotNull(recovered)
            assertEquals("INTERRUPTED", recovered!!.status)
            assertEquals(45_000L, recovered.durationMillis)
            assertEquals(1_750_000_045_000L, recovered.endTimestampMillis)

            // Clear old event so our fresh session starts cleanly
            dao.clearAllConnectionHistory()

            val towerA = ResolvedTowerMatch(
                stationId = "CRC-SITE-A",
                compositeKey = "284-05-LTE-1500-51200011",
                operator = BulgarianOperator.YETTEL,
                rat = "LTE",
                latitude = 42.6977,
                longitude = 23.3219,
                address = "Site A",
                city = "Sofia",
                cellId = 51200011L,
                tacOrLac = 1500,
                enbOrGnbId = 200000L,
                sectorId = 11,
                pci = 120,
                bandLabel = "B3 (1800 MHz)",
                confidence = LocationConfidence.VERIFIED_OFFICIAL,
                dataSource = TowerDataSource.CRC_OFFICIAL,
                uncertaintyRadiusMeters = 25,
                distanceFromUserMeters = 120.0,
                samplesCount = 100,
                technicalNotes = "Official"
            )
            val towerB = towerA.copy(
                stationId = "CRC-SITE-B",
                compositeKey = "284-05-LTE-1500-52000021",
                latitude = 42.7050,
                longitude = 23.3300,
                address = "Site B",
                cellId = 52000021L,
                enbOrGnbId = 203125L,
                sectorId = 21
            )

            val t0 = 1_760_000_000_000L
            val gps = UserGpsState(42.6975, 23.3215, 10f, null, null, t0)

            // 2. Initial lock + same-cell signal fluctuations must NOT create duplicate events
            val r1 = history.onTelemetryUpdated(
                makeSnapshot(makeLiveCell(cellId = 51200011L, signalDbm = -84, timestampMillis = t0)),
                towerA, gps
            )
            assertTrue(r1.isNewEvent)
            assertEquals(HandoverType.INITIAL, r1.handoverType)

            val r1Dup = history.onTelemetryUpdated(
                makeSnapshot(makeLiveCell(cellId = 51200011L, signalDbm = -81, timestampMillis = t0 + 10_000L)),
                towerA, gps.copy(timestampMillis = t0 + 10_000L)
            )
            assertFalse("Same serving cell + RAT must update duration without inserting a duplicate row", r1Dup.isNewEvent)

            // 3. 5G NSA attach on same LTE anchor cell
            val rNsa = history.onTelemetryUpdated(
                makeSnapshot(
                    primary = makeLiveCell(cellId = 51200011L, signalDbm = -80, timestampMillis = t0 + 20_000L),
                    effectiveTech = RadioAccessTech.NR_NSA,
                    timestampMillis = t0 + 20_000L
                ),
                towerA, gps.copy(timestampMillis = t0 + 20_000L)
            )
            assertTrue(rNsa.isNewEvent)
            assertEquals(HandoverType.NR_NSA_CONNECTED, rNsa.handoverType)

            // 4. Physical tower handover to distinct verified CRC-SITE-B
            val rStationSwitch = history.onTelemetryUpdated(
                makeSnapshot(
                    primary = makeLiveCell(cellId = 52000021L, signalDbm = -86, timestampMillis = t0 + 50_000L),
                    effectiveTech = RadioAccessTech.NR_NSA,
                    timestampMillis = t0 + 50_000L
                ),
                towerB, gps.copy(timestampMillis = t0 + 50_000L)
            )
            assertTrue(rStationSwitch.isNewEvent)
            assertEquals(HandoverType.STATION_SWITCH, rStationSwitch.handoverType)

            // 5. Connectivity lost & regained
            val rLost = history.onTelemetryUpdated(
                makeSnapshot(primary = null, effectiveTech = RadioAccessTech.NO_SERVICE, timestampMillis = t0 + 70_000L),
                null, gps.copy(timestampMillis = t0 + 70_000L)
            )
            assertTrue(rLost.isNewEvent)
            assertEquals(HandoverType.CONNECTIVITY_LOST, rLost.handoverType)

            // Repeated NO_SERVICE ticks must NOT create duplicate CONNECTIVITY_LOST rows
            val rLostDup = history.onTelemetryUpdated(
                makeSnapshot(primary = null, effectiveTech = RadioAccessTech.NO_SERVICE, timestampMillis = t0 + 75_000L),
                null, gps.copy(timestampMillis = t0 + 75_000L)
            )
            assertFalse(rLostDup.isNewEvent)

            val rRegained = history.onTelemetryUpdated(
                makeSnapshot(
                    primary = makeLiveCell(cellId = 52000021L, signalDbm = -83, timestampMillis = t0 + 90_000L),
                    effectiveTech = RadioAccessTech.LTE,
                    timestampMillis = t0 + 90_000L
                ),
                towerB, gps.copy(timestampMillis = t0 + 90_000L)
            )
            assertTrue(rRegained.isNewEvent)
            assertEquals(HandoverType.CONNECTIVITY_REGAINED, rRegained.handoverType)

            // 6. Concurrent updates for the exact same cell must serialize cleanly without duplicate inserts
            val concurrentResults = (1..8).map { i ->
                async(Dispatchers.Default) {
                    history.onTelemetryUpdated(
                        makeSnapshot(
                            primary = makeLiveCell(cellId = 52000021L, signalDbm = -83 - (i % 3), timestampMillis = t0 + 90_000L + i * 1000L),
                            effectiveTech = RadioAccessTech.LTE,
                            timestampMillis = t0 + 90_000L + i * 1000L
                        ),
                        towerB, gps.copy(timestampMillis = t0 + 90_000L + i * 1000L)
                    )
                }
            }.awaitAll()
            assertTrue("Concurrent updates on the same cell must not create duplicate events", concurrentResults.none { it.isNewEvent })

            val allEvents = dao.getAllConnectionEventsSnapshot().sortedBy { it.startTimestampMillis }
            assertEquals(5, allEvents.size)
            assertEquals(20_000L, allEvents[0].durationMillis) // t0 -> t0+20s
            assertEquals(30_000L, allEvents[1].durationMillis) // t0+20s -> t0+50s
            assertEquals(20_000L, allEvents[2].durationMillis) // t0+50s -> t0+70s
            assertEquals(HandoverType.CONNECTIVITY_LOST.code, allEvents[3].handoverTypeCode)
            assertEquals(HandoverType.CONNECTIVITY_REGAINED.code, allEvents[4].handoverTypeCode)

            history.finalizeActiveSession()
            assertNull(history.getActiveSessionId())
        } finally {
            db.close()
        }
    }

    @Test
    fun foregroundService_handlesPermissionGuardAndStartStopLifecycleCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        // 1. Without Location permission, ACTION_START_MONITORING must stop itself cleanly without marking running
        shadowApp.denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val deniedController = Robolectric.buildService(CellWatchForegroundService::class.java).create()
        val deniedService = deniedController.get()
        val startIntent = Intent(app, CellWatchForegroundService::class.java).apply {
            action = CellWatchForegroundService.ACTION_START_MONITORING
        }
        val deniedSticky = deniedService.onStartCommand(startIntent, 0, 1)
        assertEquals(android.app.Service.START_NOT_STICKY, deniedSticky)
        assertFalse(CellWatchForegroundService.liveServiceState.value.isRunning)
        deniedController.destroy()

        // 2. With Location permission granted, start -> active -> stop -> destroy cleanly
        shadowApp.grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE
        )
        val grantedController = Robolectric.buildService(CellWatchForegroundService::class.java).create()
        val grantedService = grantedController.get()
        val grantedSticky = grantedService.onStartCommand(startIntent, 0, 2)
        assertEquals(android.app.Service.START_STICKY, grantedSticky)
        assertTrue("Foreground service must report active state after start", CellWatchForegroundService.liveServiceState.value.isRunning)

        val stopIntent = Intent(app, CellWatchForegroundService::class.java).apply {
            action = CellWatchForegroundService.ACTION_STOP_MONITORING
        }
        val stopSticky = grantedService.onStartCommand(stopIntent, 0, 3)
        assertEquals(android.app.Service.START_NOT_STICKY, stopSticky)
        assertFalse("Foreground service must clear running state on stop", CellWatchForegroundService.liveServiceState.value.isRunning)
        grantedController.destroy()
    }

    @Test
    fun backupAndRestore_roundTripsAll7TablesAndValidatesSchema() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = buildTestDb(context)
        try {
            val dao = db.cellWatchDao()
            val backupManager = DataExportBackupManager(dao)
            val nrNci64 = (512_345L shl 12) or 9L

            // Populate all 7 user tables
            val sid = dao.insertSession(
                MonitoringSessionEntity(
                    name = "Sofia to Plovdiv",
                    startTimestampMillis = 1_760_000_000_000L,
                    endTimestampMillis = 1_760_003_600_000L,
                    durationMillis = 3_600_000L,
                    status = "COMPLETED",
                    subscriptionId = 1,
                    observationCount = 42,
                    servingCellChangesCount = 6,
                    uniqueCellsCount = 5,
                    uniqueStationsCount = 4,
                    gpsDistanceMeters = 12_500.5,
                    avgSignalDbm = -86.5,
                    routeRecordingEnabled = true
                )
            )
            dao.insertConnectionEvent(
                ConnectionEventEntity(
                    startTimestampMillis = 1_760_000_000_000L,
                    endTimestampMillis = 1_760_000_120_000L,
                    durationMillis = 120_000L,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    operatorName = "Yettel Bulgaria",
                    networkTechnology = "5G SA",
                    compositeCellKey = "284-05-NR-2500-$nrNci64",
                    cellId = nrNci64,
                    tacOrLac = 2500,
                    pci = 412,
                    enbOrGnbId = 512_345L,
                    sectorId = 9,
                    arfcn = 640000,
                    bandLabel = "n78 (3500 MHz)",
                    frequencyMhz = 3600.0,
                    signalDbm = -79,
                    rsrp = -79,
                    rsrq = null, // verify nullable preserved
                    rssi = null,
                    sinr = 21,
                    timingAdvance = null,
                    stationId = "CRC-SOF-5G",
                    towerLatitude = 42.6977,
                    towerLongitude = 23.3219,
                    towerAddress = "Sofia Center",
                    userLatitude = 42.6970,
                    userLongitude = 23.3210,
                    gpsAccuracyMeters = 7.5f,
                    distanceToTowerMeters = 110.0,
                    locationConfidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
                    locationSourceCode = TowerDataSource.CRC_OFFICIAL.code,
                    handoverTypeCode = HandoverType.INITIAL.code,
                    sessionId = sid,
                    subscriptionId = 1
                )
            )
            dao.insertRoutePoint(
                RoutePointEntity(
                    sessionId = sid,
                    timestampMillis = 1_760_000_010_000L,
                    latitude = 42.6970,
                    longitude = 23.3210,
                    accuracyMeters = 7.5f,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    rat = "NR_SA",
                    compositeCellKey = "284-05-NR-2500-$nrNci64",
                    stationId = "CRC-SOF-5G",
                    bandLabel = "n78",
                    signalDbm = -79,
                    rsrq = null,
                    sinr = 21,
                    isHandoverPoint = true,
                    handoverEventId = 1L,
                    gpsTimeDeltaMillis = 250L
                )
            )
            dao.insertSignalMeasurement(
                SignalMeasurementEntity(
                    compositeCellKey = "284-05-NR-2500-$nrNci64",
                    mcc = "284",
                    mnc = "05",
                    rat = "NR",
                    tacOrLac = 2500,
                    cellId = nrNci64,
                    enbOrGnbId = 512_345L,
                    pci = 412,
                    arfcn = 640000,
                    bandLabel = "n78 (3500 MHz)",
                    userLatitude = 42.6970,
                    userLongitude = 23.3210,
                    gpsAccuracyMeters = 7.5f,
                    signalDbm = -79,
                    rsrp = -79,
                    rsrq = null,
                    sinr = 21,
                    timingAdvance = null,
                    timestampMillis = 1_760_000_010_000L,
                    sessionId = sid,
                    subscriptionId = 1
                )
            )
            dao.upsertEstimatedTowerLocation(
                EstimatedTowerLocationEntity(
                    compositeCellKey = "284-05-NR-2500-$nrNci64",
                    mcc = "284",
                    mnc = "05",
                    rat = "NR",
                    tacOrLac = 2500,
                    cellId = nrNci64,
                    enbOrGnbId = 512_345L,
                    pci = 412,
                    bandLabel = "n78",
                    estimatedLatitude = 42.6978,
                    estimatedLongitude = 23.3220,
                    uncertaintyRadiusMeters = 240,
                    confidenceIndicator = "MEDIUM",
                    sampleCount = 12,
                    distinctSpreadMeters = 210.0,
                    maxSignalDbm = -76,
                    minTimingAdvance = 2,
                    nearbyOfficialStationId = "CRC-SOF-5G",
                    algorithmSummary = "Clustered estimate",
                    isResolvedEstimate = true,
                    updatedAtMillis = 1_760_000_120_000L,
                    distinctLocationCount = 6,
                    firstObservedMillis = 1_760_000_000_000L,
                    latestObservedMillis = 1_760_000_120_000L,
                    estimatedAzimuthDegrees = 135f,
                    estimatedBeamwidthDegrees = 65f,
                    userConfirmedStationId = "CRC-SOF-5G"
                )
            )
            dao.upsertUserTowerAssociation(
                UserTowerAssociationEntity(
                    compositeCellKey = "284-05-NR-2500-$nrNci64",
                    stationId = "CRC-SOF-5G",
                    operatorMcc = "284",
                    operatorMnc = "05",
                    rat = "NR",
                    cellId = nrNci64,
                    tacOrLac = 2500,
                    confirmedAtMillis = 1_760_000_120_000L,
                    notes = "Confirmed rooftop 5G site"
                )
            )
            dao.insertSpeedTestResult(
                SpeedTestResultEntity(
                    sessionId = sid,
                    timestampMillis = 1_760_000_050_000L,
                    serverUrl = "https://speed.cloudflare.com",
                    activeTransport = "CELLULAR",
                    isCellularVerified = true,
                    downloadMbps = 412.6,
                    uploadMbps = 68.4,
                    latencyMs = 14.2,
                    jitterMs = 1.9,
                    packetLossPercent = 0.0,
                    subscriptionId = 1,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    operatorName = "Yettel Bulgaria",
                    networkTechnology = "5G SA",
                    compositeCellKey = "284-05-NR-2500-$nrNci64",
                    stationId = "CRC-SOF-5G",
                    bandLabel = "n78",
                    signalDbm = -79,
                    rsrq = null,
                    sinr = 21,
                    latitude = 42.6970,
                    longitude = 23.3210,
                    cellChangedDuringTest = false,
                    endCompositeCellKey = "284-05-NR-2500-$nrNci64"
                )
            )

            val (backupJson, exportSummary) = backupManager.serializeFullBackupJson()
            assertEquals(1, exportSummary.sessionsRestored)
            assertEquals(1, exportSummary.eventsRestored)
            assertEquals(1, exportSummary.routePointsRestored)
            assertEquals(1, exportSummary.measurementsRestored)
            assertEquals(1, exportSummary.estimatesRestored)
            assertEquals(1, exportSummary.associationsRestored)
            assertEquals(1, exportSummary.speedTestsRestored)

            // Wipe all 7 tables
            dao.clearAllSessions()
            dao.clearAllConnectionHistory()
            dao.clearAllRoutePoints()
            dao.clearAllMeasurements()
            dao.clearAllEstimates()
            dao.clearAllUserTowerAssociations()
            dao.clearAllSpeedTests()
            assertEquals(0, dao.getAllSessionsSnapshot().size)
            assertEquals(0, dao.getAllConnectionEventsSnapshot().size)

            // Restore from backup JSON
            val restoreResult = backupManager.restoreFullBackupFromJsonString(backupJson)
            assertTrue(restoreResult.isSuccess)
            val restoredEvent = dao.getAllConnectionEventsSnapshot().single()
            assertEquals(nrNci64, restoredEvent.cellId)
            assertNull("Nullable rsrq must stay null across backup/restore", restoredEvent.rsrq)
            assertEquals(1, dao.getAllSessionsSnapshot().size)
            assertEquals(1, dao.getAllRoutePointsSnapshot().size)
            assertEquals(1, dao.getAllSignalMeasurementsSnapshot().size)
            assertEquals(1, dao.getAllEstimatedTowerLocationsSnapshot().size)
            assertEquals(1, dao.getAllUserTowerAssociationsSnapshot().size)
            assertEquals(1, dao.getAllSpeedTestResultsSnapshot().size)

            // Validation failures: unsupported schema version, wrong app name, malformed JSON, NaN coordinates filtered
            assertTrue(backupManager.restoreFullBackupFromJsonString("""{"application":"BG CellWatch","backupSchemaVersion":99}""").isFailure)
            assertTrue(backupManager.restoreFullBackupFromJsonString("""{"application":"OtherApp","backupSchemaVersion":2}""").isFailure)
            assertTrue(backupManager.restoreFullBackupFromJsonString("not-valid-json").isFailure)

            val badCoordBackup = """
                {
                  "application": "BG CellWatch",
                  "backupSchemaVersion": 2,
                  "routePoints": [
                    { "pointId": 999, "sessionId": 1, "timestampMillis": 1000, "latitude": 120.0, "longitude": 23.0 }
                  ]
                }
            """.trimIndent()
            val badCoordRes = backupManager.restoreFullBackupFromJsonString(badCoordBackup)
            assertTrue(badCoordRes.isSuccess)
            assertEquals("Out-of-range latitude must be skipped", 0, badCoordRes.getOrThrow().routePointsRestored)
        } finally {
            db.close()
        }
    }

    @Test
    fun languageOverride_preservesActivityContextChainAndResolvesLocalizedStrings() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = activityController.get()
            val baseConfig = activity.resources.configuration

            // 1. Bulgarian override resolves BG strings AND keeps Activity in ContextWrapper chain
            val (bgCtx, bgConfig) = applyLanguageOverride(activity, baseConfig, AppLanguageMode.BULGARIAN)
            assertEquals("bg", bgConfig.locales[0].language)
            assertEquals("Карта", bgCtx.getString(R.string.nav_map))
            assertEquals("Настройки", bgCtx.getString(R.string.nav_settings))

            var cursor: Context? = bgCtx
            var foundRegistryOwner: ActivityResultRegistryOwner? = null
            var foundBackOwner: OnBackPressedDispatcherOwner? = null
            while (cursor != null) {
                if (cursor is ActivityResultRegistryOwner) foundRegistryOwner = cursor
                if (cursor is OnBackPressedDispatcherOwner) foundBackOwner = cursor
                cursor = if (cursor is ContextWrapper) cursor.baseContext else null
            }
            assertNotNull("Localized context MUST preserve ActivityResultRegistryOwner chain", foundRegistryOwner)
            assertNotNull("Localized context MUST preserve OnBackPressedDispatcherOwner chain", foundBackOwner)

            // 2. English override resolves EN strings AND keeps Activity chain
            val (enCtx, enConfig) = applyLanguageOverride(activity, baseConfig, AppLanguageMode.ENGLISH)
            assertEquals("en", enConfig.locales[0].language)
            assertEquals("Map", enCtx.getString(R.string.nav_map))
            assertEquals("Settings", enCtx.getString(R.string.nav_settings))
            assertTrue(enCtx is ContextWrapper && enCtx.baseContext === activity)

            // 3. System default returns the original Activity context directly
            val (sysCtx, _) = applyLanguageOverride(activity, baseConfig, AppLanguageMode.SYSTEM)
            assertTrue(sysCtx === activity)
        } finally {
            activityController.destroy()
        }
    }
}
