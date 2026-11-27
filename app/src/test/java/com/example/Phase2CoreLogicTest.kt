package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CellWatchDatabase
import com.example.data.local.MonitoringSessionEntity
import com.example.data.local.PhysicalStationEntity
import com.example.data.local.SpeedTestResultEntity
import com.example.model.BulgarianOperator
import com.example.model.LiveCellMeasurement
import com.example.model.LocationConfidence
import com.example.model.RadioAccessTech
import com.example.model.RfSpectrumCalculator
import com.example.model.TowerDataSource
import com.example.model.UserGpsState
import com.example.resolution.TowerEstimationEngine
import com.example.resolution.TowerResolutionEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Android DB & Engine Tests for BG CellWatch Phase 2:
 * - TowerEstimationEngine stationary ~25m clustering, MAD outlier rejection, and user-confirmed station lookup
 * - Non-destructive Room schema MIGRATION_1_2 preserving v1 records and validating v2 tables
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase2CoreLogicTest {

    @Test
    fun towerEstimationEngine_clustersStationarySamplesAndRejectsOutliers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CellWatchDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.cellWatchDao()
            val estimator = TowerEstimationEngine(dao)

            val unknownCell = LiveCellMeasurement(
                isRegistered = true,
                isSecondaryServing = false,
                rat = RadioAccessTech.LTE,
                mcc = "284",
                mnc = "05",
                operatorName = "Yettel Bulgaria",
                operator = BulgarianOperator.YETTEL,
                cellId = 51299911L,
                tacOrLac = 1500,
                pciOrPscOrBsic = 222,
                arfcn = 1600,
                frequencyInfo = RfSpectrumCalculator.decodeLteEarfcn(1600, 20000),
                derivedEnodebId = RfSpectrumCalculator.deriveLteEnodebId(51299911L),
                derivedGnodebId = null,
                gnodebBitLengthUsed = null,
                sectorId = 11,
                signalDbm = -78,
                rsrp = -78,
                rsrq = -8,
                rssi = null,
                sinr = 16,
                timingAdvance = 2,
                asuLevel = 62,
                signalLevelBars = 4,
                timestampMillis = System.currentTimeMillis()
            )

            // 1. Feed 5 stationary samples at the same point -> must stay UNRESOLVED (1 spatial bin)
            var lastEst = estimator.recordMeasurementAndEstimate(
                unknownCell,
                UserGpsState(42.69770, 23.32190, 8f, null, null, 1000L)
            )
            repeat(4) { idx ->
                lastEst = estimator.recordMeasurementAndEstimate(
                    unknownCell,
                    UserGpsState(42.69771 + idx * 0.00001, 23.32191, 8f, null, null, 2000L + idx * 1000L)
                )
            }
            val stationaryEst = requireNotNull(lastEst)
            assertFalse("Stationary samples must NOT falsely resolve an estimate", stationaryEst.isResolvedEstimate)
            assertEquals("UNRESOLVED", stationaryEst.confidenceIndicator)

            // 2. Add 3 spatially separated field readings (>150m apart) plus 1 extreme GPS jump outlier
            val spreadPoints = listOf(
                Triple(42.6995, 23.3219, -76),
                Triple(42.6977, 23.3245, -82),
                Triple(42.6960, 23.3200, -85),
                Triple(42.8500, 23.5000, -110)
            )
            for ((lat, lon, dbm) in spreadPoints) {
                lastEst = estimator.recordMeasurementAndEstimate(
                    unknownCell.copy(signalDbm = dbm, rsrp = dbm),
                    UserGpsState(lat, lon, 10f, null, null, System.currentTimeMillis())
                )
            }

            val resolvedEst = requireNotNull(lastEst)
            assertTrue("Spatially distributed samples must produce an estimate", resolvedEst.isResolvedEstimate)
            assertNotNull(resolvedEst.estimatedLatitude)
            assertNotNull(resolvedEst.estimatedLongitude)
            assertTrue(resolvedEst.estimatedLatitude!! in 42.694..42.702)
            assertTrue(resolvedEst.estimatedLongitude!! in 23.318..23.327)

            // 3. Confirm user association against an official station without mutating the station
            val official = PhysicalStationEntity(
                stationId = "CRC-SOF-999",
                operatorMcc = "284",
                operatorMnc = "05",
                operatorName = "Yettel Bulgaria",
                latitude = 42.6980,
                longitude = 23.3222,
                address = "Blvd Vitosha 1",
                city = "Sofia",
                supportedRats = "LTE,NR",
                sourceCode = TowerDataSource.CRC_OFFICIAL.code,
                confidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
                isVerifiedPhysical = true,
                externalStationCode = "SOF999",
                technicalInfo = "Official CRC site",
                isDemoPreview = false
            )
            dao.insertPhysicalStations(listOf(official))
            estimator.confirmUserAssociation(resolvedEst, official, "Visual rooftop mast check")

            val resolver = TowerResolutionEngine(dao, estimator)
            val resolved = resolver.resolveServingTower(unknownCell, null, includeDemoPreview = false)
            assertNotNull(resolved)
            assertEquals("CRC-SOF-999", resolved!!.stationId)
            assertEquals(LocationConfidence.USER_CONFIRMED, resolved.confidence)
        } finally {
            db.close()
        }
    }

    @Test
    fun roomMigration_1_to_2_preservesExistingDataAndEnablesPhase2Tables() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_v1_to_v2.db"
        context.deleteDatabase(dbName)

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("""CREATE TABLE `physical_stations` (`stationId` TEXT NOT NULL, `externalStationCode` TEXT, `operatorMcc` TEXT NOT NULL, `operatorMnc` TEXT NOT NULL, `operatorName` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `address` TEXT, `city` TEXT, `supportedRats` TEXT NOT NULL, `sourceCode` TEXT NOT NULL, `confidenceCode` TEXT NOT NULL, `technicalInfo` TEXT, `isVerifiedPhysical` INTEGER NOT NULL, `isDemoPreview` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`stationId`))""")
                    db.execSQL("""CREATE INDEX `index_physical_stations_latitude_longitude` ON `physical_stations` (`latitude`, `longitude`)""")
                    db.execSQL("""CREATE INDEX `index_physical_stations_operatorMcc_operatorMnc` ON `physical_stations` (`operatorMcc`, `operatorMnc`)""")
                    db.execSQL("""CREATE INDEX `index_physical_stations_sourceCode` ON `physical_stations` (`sourceCode`)""")
                    db.execSQL("""CREATE INDEX `index_physical_stations_externalStationCode` ON `physical_stations` (`externalStationCode`)""")

                    db.execSQL("""CREATE TABLE `cellular_identities` (`compositeKey` TEXT NOT NULL, `mcc` TEXT NOT NULL, `mnc` TEXT NOT NULL, `rat` TEXT NOT NULL, `tacOrLac` INTEGER NOT NULL, `cellId` INTEGER NOT NULL, `enbOrGnbId` INTEGER, `sectorId` INTEGER, `pci` INTEGER, `arfcn` INTEGER, `bandLabel` TEXT, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `rangeMeters` INTEGER NOT NULL, `samplesCount` INTEGER NOT NULL, `changeable` INTEGER NOT NULL, `sourceCode` TEXT NOT NULL, `confidenceCode` TEXT NOT NULL, `linkedStationId` TEXT, `isDemoPreview` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`compositeKey`))""")
                    db.execSQL("""CREATE INDEX `index_cellular_identities_mcc_mnc_rat_tacOrLac_cellId` ON `cellular_identities` (`mcc`, `mnc`, `rat`, `tacOrLac`, `cellId`)""")
                    db.execSQL("""CREATE INDEX `index_cellular_identities_mcc_mnc_rat_cellId` ON `cellular_identities` (`mcc`, `mnc`, `rat`, `cellId`)""")
                    db.execSQL("""CREATE INDEX `index_cellular_identities_mcc_mnc_enbOrGnbId` ON `cellular_identities` (`mcc`, `mnc`, `enbOrGnbId`)""")
                    db.execSQL("""CREATE INDEX `index_cellular_identities_latitude_longitude` ON `cellular_identities` (`latitude`, `longitude`)""")
                    db.execSQL("""CREATE INDEX `index_cellular_identities_linkedStationId` ON `cellular_identities` (`linkedStationId`)""")

                    db.execSQL("""CREATE TABLE `station_cell_relations` (`stationId` TEXT NOT NULL, `cellCompositeKey` TEXT NOT NULL, `relationEvidence` TEXT NOT NULL, `confidenceScore` REAL NOT NULL, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`stationId`, `cellCompositeKey`))""")
                    db.execSQL("""CREATE INDEX `index_station_cell_relations_stationId` ON `station_cell_relations` (`stationId`)""")
                    db.execSQL("""CREATE INDEX `index_station_cell_relations_cellCompositeKey` ON `station_cell_relations` (`cellCompositeKey`)""")

                    db.execSQL("""CREATE TABLE `connection_events` (`eventId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `startTimestampMillis` INTEGER NOT NULL, `endTimestampMillis` INTEGER NOT NULL, `durationMillis` INTEGER NOT NULL, `operatorMcc` TEXT NOT NULL, `operatorMnc` TEXT NOT NULL, `operatorName` TEXT NOT NULL, `networkTechnology` TEXT NOT NULL, `compositeCellKey` TEXT NOT NULL, `cellId` INTEGER, `tacOrLac` INTEGER, `pci` INTEGER, `enbOrGnbId` INTEGER, `sectorId` INTEGER, `arfcn` INTEGER, `bandLabel` TEXT, `frequencyMhz` REAL, `signalDbm` INTEGER, `rsrp` INTEGER, `rsrq` INTEGER, `rssi` INTEGER, `sinr` INTEGER, `timingAdvance` INTEGER, `stationId` TEXT, `towerLatitude` REAL, `towerLongitude` REAL, `towerAddress` TEXT, `userLatitude` REAL, `userLongitude` REAL, `gpsAccuracyMeters` REAL, `distanceToTowerMeters` REAL, `locationConfidenceCode` TEXT NOT NULL, `locationSourceCode` TEXT NOT NULL, `handoverTypeCode` TEXT NOT NULL)""")
                    db.execSQL("""CREATE INDEX `index_connection_events_startTimestampMillis` ON `connection_events` (`startTimestampMillis`)""")
                    db.execSQL("""CREATE INDEX `index_connection_events_compositeCellKey` ON `connection_events` (`compositeCellKey`)""")
                    db.execSQL("""CREATE INDEX `index_connection_events_operatorMnc_networkTechnology` ON `connection_events` (`operatorMnc`, `networkTechnology`)""")

                    db.execSQL("""CREATE TABLE `signal_measurements` (`measurementId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `compositeCellKey` TEXT NOT NULL, `mcc` TEXT NOT NULL, `mnc` TEXT NOT NULL, `rat` TEXT NOT NULL, `tacOrLac` INTEGER, `cellId` INTEGER NOT NULL, `enbOrGnbId` INTEGER, `pci` INTEGER, `arfcn` INTEGER, `bandLabel` TEXT, `userLatitude` REAL NOT NULL, `userLongitude` REAL NOT NULL, `gpsAccuracyMeters` REAL NOT NULL, `signalDbm` INTEGER NOT NULL, `rsrp` INTEGER, `rsrq` INTEGER, `sinr` INTEGER, `timingAdvance` INTEGER, `timestampMillis` INTEGER NOT NULL)""")
                    db.execSQL("""CREATE INDEX `index_signal_measurements_compositeCellKey` ON `signal_measurements` (`compositeCellKey`)""")
                    db.execSQL("""CREATE INDEX `index_signal_measurements_timestampMillis` ON `signal_measurements` (`timestampMillis`)""")

                    db.execSQL("""CREATE TABLE `estimated_tower_locations` (`compositeCellKey` TEXT NOT NULL, `mcc` TEXT NOT NULL, `mnc` TEXT NOT NULL, `rat` TEXT NOT NULL, `tacOrLac` INTEGER, `cellId` INTEGER NOT NULL, `enbOrGnbId` INTEGER, `pci` INTEGER, `bandLabel` TEXT, `estimatedLatitude` REAL, `estimatedLongitude` REAL, `uncertaintyRadiusMeters` INTEGER NOT NULL, `confidenceIndicator` TEXT NOT NULL, `sampleCount` INTEGER NOT NULL, `distinctSpreadMeters` REAL NOT NULL, `maxSignalDbm` INTEGER NOT NULL, `minTimingAdvance` INTEGER, `nearbyOfficialStationId` TEXT, `algorithmSummary` TEXT NOT NULL, `isResolvedEstimate` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`compositeCellKey`))""")
                    db.execSQL("""CREATE INDEX `index_estimated_tower_locations_mcc_mnc` ON `estimated_tower_locations` (`mcc`, `mnc`)""")
                    db.execSQL("""CREATE INDEX `index_estimated_tower_locations_enbOrGnbId` ON `estimated_tower_locations` (`enbOrGnbId`)""")
                    db.execSQL("""CREATE INDEX `index_estimated_tower_locations_isResolvedEstimate` ON `estimated_tower_locations` (`isResolvedEstimate`)""")

                    db.execSQL("""CREATE TABLE `data_source_metadata` (`sourceCode` TEXT NOT NULL, `displayName` TEXT NOT NULL, `recordCount` INTEGER NOT NULL, `lastImportTimestampMillis` INTEGER, `sourceUrlOrFileName` TEXT, `licenseAttribution` TEXT NOT NULL, `statusNote` TEXT NOT NULL, PRIMARY KEY(`sourceCode`))""")

                    db.execSQL("""INSERT INTO `physical_stations` VALUES ('CRC-V1-001', 'V1', '284', '05', 'Yettel', 42.6977, 23.3219, 'Sofia V1', 'Sofia', 'LTE', 'CRC', 'VERIFIED_OFFICIAL', 'Legacy v1 row', 1, 0, 1700000000000)""")
                    db.execSQL("""INSERT INTO `connection_events` VALUES (1, 1700000000000, 1700000010000, 10000, '284', '05', 'Yettel', '4G LTE', '284-05-LTE-100-5001', 5001, 100, 12, 19, 1, 1600, 'B3', 1845.0, -85, -85, -8, NULL, 12, 1, 'CRC-V1-001', 42.6977, 23.3219, 'Sofia V1', 42.6970, 23.3210, 10.0, 95.0, 'VERIFIED_OFFICIAL', 'CRC', 'INITIAL')""")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.close()

        val migratedDb = Room.databaseBuilder(context, CellWatchDatabase::class.java, dbName)
            .addMigrations(CellWatchDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migratedDb.cellWatchDao()
            val preservedStation = dao.getPhysicalStationById("CRC-V1-001")
            assertNotNull("v1 physical station must survive MIGRATION_1_2", preservedStation)
            assertEquals("Sofia V1", preservedStation!!.address)

            val preservedEvents = dao.getAllConnectionEventsSnapshot()
            assertEquals(1, preservedEvents.size)
            assertEquals("284-05-LTE-100-5001", preservedEvents.first().compositeCellKey)
            assertNull(preservedEvents.first().sessionId)

            val sid = dao.insertSession(
                MonitoringSessionEntity(
                    name = "Post-Migration Test",
                    startTimestampMillis = 1750000000000L,
                    endTimestampMillis = null,
                    durationMillis = 0L,
                    status = "ACTIVE"
                )
            )
            assertTrue(sid > 0L)

            val tid = dao.insertSpeedTestResult(
                SpeedTestResultEntity(
                    sessionId = sid,
                    timestampMillis = 1750000005000L,
                    serverUrl = "https://speed.cloudflare.com",
                    activeTransport = "CELLULAR",
                    isCellularVerified = true,
                    downloadMbps = 145.2,
                    uploadMbps = 32.8,
                    latencyMs = 19.4,
                    jitterMs = 2.1,
                    packetLossPercent = 0.0,
                    operatorMcc = "284",
                    operatorMnc = "05",
                    operatorName = "Yettel Bulgaria",
                    networkTechnology = "5G NSA",
                    compositeCellKey = "284-05-LTE-100-5001",
                    stationId = "CRC-V1-001",
                    bandLabel = "n78",
                    signalDbm = -82,
                    rsrq = -8,
                    sinr = 18,
                    latitude = 42.6977,
                    longitude = 23.3219
                )
            )
            assertTrue(tid > 0L)
            assertEquals(1, dao.getAllSpeedTestResultsSnapshot().size)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
