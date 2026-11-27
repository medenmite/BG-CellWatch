package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

data class OperatorCountTuple(
    val operatorMnc: String,
    val count: Int
)

data class RatCountTuple(
    val rat: String,
    val count: Int
)

@Dao
interface CellWatchDao {

    // --- 1. Physical Base Stations ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhysicalStations(stations: List<PhysicalStationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhysicalStation(station: PhysicalStationEntity)

    @Query(
        """
        SELECT * FROM physical_stations 
        WHERE (:includeDemo = 1 OR isDemoPreview = 0)
          AND latitude BETWEEN :minLat AND :maxLat
          AND longitude BETWEEN :minLon AND :maxLon
        LIMIT :limit
        """
    )
    suspend fun getPhysicalStationsInBounds(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        includeDemo: Int,
        limit: Int = 2000
    ): List<PhysicalStationEntity>

    @Query("SELECT * FROM physical_stations WHERE stationId = :stationId LIMIT 1")
    suspend fun getPhysicalStationById(stationId: String): PhysicalStationEntity?

    @Query(
        """
        SELECT * FROM physical_stations
        WHERE operatorMcc = :mcc AND operatorMnc = :mnc
          AND isVerifiedPhysical = 1
          AND latitude BETWEEN :minLat AND :maxLat
          AND longitude BETWEEN :minLon AND :maxLon
        """
    )
    suspend fun findNearbyVerifiedStationsForOperator(
        mcc: String,
        mnc: String,
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double
    ): List<PhysicalStationEntity>

    @Query("SELECT COUNT(*) FROM physical_stations WHERE isDemoPreview = 0")
    fun observeRealPhysicalStationsCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM physical_stations")
    fun observeTotalPhysicalStationsCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM physical_stations WHERE isDemoPreview = 0 AND isVerifiedPhysical = 1")
    suspend fun getVerifiedPhysicalStationsCount(): Int

    @Query("SELECT operatorMnc, COUNT(*) as count FROM physical_stations WHERE isDemoPreview = 0 GROUP BY operatorMnc")
    suspend fun getStationCountsByOperator(): List<OperatorCountTuple>

    @Query("DELETE FROM physical_stations WHERE isDemoPreview = 1")
    suspend fun deleteDemoPhysicalStations()

    @Query("DELETE FROM physical_stations WHERE sourceCode = :sourceCode")
    suspend fun deletePhysicalStationsBySource(sourceCode: String)

    // --- 2. Cellular Identities (Sectors) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCellularIdentities(cells: List<CellularIdentityEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCellularIdentity(cell: CellularIdentityEntity)

    @Query("SELECT * FROM cellular_identities WHERE compositeKey = :compositeKey LIMIT 1")
    suspend fun getCellByCompositeKey(compositeKey: String): CellularIdentityEntity?

    @Query(
        """
        SELECT * FROM cellular_identities
        WHERE mcc = :mcc AND mnc = :mnc AND rat = :rat AND tacOrLac = :tacOrLac AND cellId = :cellId
        LIMIT 1
        """
    )
    suspend fun findExactCellIdentity(
        mcc: String,
        mnc: String,
        rat: String,
        tacOrLac: Int,
        cellId: Long
    ): CellularIdentityEntity?

    @Query(
        """
        SELECT * FROM cellular_identities
        WHERE mcc = :mcc AND mnc = :mnc AND rat = :rat AND cellId = :cellId
        ORDER BY samplesCount DESC
        LIMIT 1
        """
    )
    suspend fun findRelaxedCellIdentityWithoutArea(
        mcc: String,
        mnc: String,
        rat: String,
        cellId: Long
    ): CellularIdentityEntity?

    @Query(
        """
        SELECT * FROM cellular_identities
        WHERE mcc = :mcc AND mnc = :mnc AND enbOrGnbId = :enbOrGnbId AND enbOrGnbId IS NOT NULL
        ORDER BY samplesCount DESC
        """
    )
    suspend fun findSiblingSectorsByEnodeb(
        mcc: String,
        mnc: String,
        enbOrGnbId: Long
    ): List<CellularIdentityEntity>

    @Query("SELECT * FROM cellular_identities WHERE linkedStationId = :stationId ORDER BY rat, sectorId")
    suspend fun getCellsForStation(stationId: String): List<CellularIdentityEntity>

    @Query(
        """
        SELECT * FROM cellular_identities
        WHERE (:includeDemo = 1 OR isDemoPreview = 0)
          AND latitude BETWEEN :minLat AND :maxLat
          AND longitude BETWEEN :minLon AND :maxLon
        LIMIT :limit
        """
    )
    suspend fun getCellsInBounds(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        includeDemo: Int,
        limit: Int = 2000
    ): List<CellularIdentityEntity>

    @Query("SELECT COUNT(*) FROM cellular_identities WHERE isDemoPreview = 0")
    fun observeRealCellularIdentitiesCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM cellular_identities")
    fun observeTotalCellularIdentitiesCount(): Flow<Int>

    @Query("SELECT mnc as operatorMnc, COUNT(*) as count FROM cellular_identities WHERE isDemoPreview = 0 GROUP BY mnc")
    suspend fun getCellCountsByOperator(): List<OperatorCountTuple>

    @Query("SELECT rat, COUNT(*) as count FROM cellular_identities WHERE isDemoPreview = 0 GROUP BY rat")
    suspend fun getCellCountsByRat(): List<RatCountTuple>

    @Query("SELECT COUNT(*) FROM cellular_identities WHERE isDemoPreview = 0 AND sourceCode = 'OPENCELLID'")
    suspend fun getCrowdsourcedCellsCount(): Int

    @Query(
        """
        UPDATE cellular_identities
        SET firstObservedMillis = CASE WHEN firstObservedMillis = 0 THEN :observedAt ELSE firstObservedMillis END,
            lastObservedMillis = :observedAt
        WHERE compositeKey = :compositeKey
        """
    )
    suspend fun touchCellObservationTimestamps(compositeKey: String, observedAt: Long)

    @Query("DELETE FROM cellular_identities WHERE isDemoPreview = 1")
    suspend fun deleteDemoCellularIdentities()

    @Query("DELETE FROM cellular_identities WHERE sourceCode = :sourceCode")
    suspend fun deleteCellsBySource(sourceCode: String)

    // --- 3. Station-Cell Relations ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStationCellRelations(relations: List<StationCellRelationEntity>)

    @Query("SELECT * FROM station_cell_relations WHERE cellCompositeKey = :cellKey LIMIT 1")
    suspend fun getRelationForCell(cellKey: String): StationCellRelationEntity?

    // --- 4. Automatic Connection History ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConnectionEvent(event: ConnectionEventEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConnectionEvents(events: List<ConnectionEventEntity>)

    @Update
    suspend fun updateConnectionEvent(event: ConnectionEventEntity)

    @Query("SELECT * FROM connection_events ORDER BY startTimestampMillis DESC LIMIT 1")
    suspend fun getLatestConnectionEvent(): ConnectionEventEntity?

    @Query("SELECT * FROM connection_events ORDER BY startTimestampMillis DESC")
    fun observeAllConnectionEvents(): Flow<List<ConnectionEventEntity>>

    @Query("SELECT * FROM connection_events ORDER BY startTimestampMillis DESC")
    suspend fun getAllConnectionEventsSnapshot(): List<ConnectionEventEntity>

    @Query("SELECT * FROM connection_events WHERE sessionId = :sessionId ORDER BY startTimestampMillis DESC")
    suspend fun getConnectionEventsForSession(sessionId: Long): List<ConnectionEventEntity>

    @Query("SELECT * FROM connection_events WHERE eventId = :eventId LIMIT 1")
    suspend fun getConnectionEventById(eventId: Long): ConnectionEventEntity?

    @Query("SELECT DISTINCT compositeCellKey FROM connection_events")
    suspend fun getAllVisitedCellKeys(): List<String>

    @Query("SELECT DISTINCT stationId FROM connection_events WHERE stationId IS NOT NULL")
    suspend fun getAllVisitedStationIds(): List<String>

    @Query("SELECT COUNT(*) FROM connection_events WHERE stationId = :stationId")
    suspend fun getVisitCountForStation(stationId: String): Int

    @Query("SELECT MIN(startTimestampMillis) FROM connection_events WHERE stationId = :stationId")
    suspend fun getFirstVisitForStation(stationId: String): Long?

    @Query("SELECT MAX(endTimestampMillis) FROM connection_events WHERE stationId = :stationId")
    suspend fun getLastVisitForStation(stationId: String): Long?

    @Query("DELETE FROM connection_events WHERE sessionId = :sessionId")
    suspend fun deleteConnectionEventsForSession(sessionId: Long)

    @Query("DELETE FROM connection_events WHERE startTimestampMillis < :cutoffMillis")
    suspend fun deleteConnectionEventsOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM connection_events")
    suspend fun clearAllConnectionHistory()

    // --- 5. Unknown Cellular Discovery & Signal Measurements (also powers real-data heatmaps) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSignalMeasurement(sample: SignalMeasurementEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSignalMeasurements(samples: List<SignalMeasurementEntity>)

    @Query("SELECT * FROM signal_measurements WHERE compositeCellKey = :compositeKey ORDER BY timestampMillis DESC LIMIT 500")
    suspend fun getMeasurementsForCell(compositeKey: String): List<SignalMeasurementEntity>

    @Query("SELECT * FROM signal_measurements ORDER BY timestampMillis DESC LIMIT :limit")
    suspend fun getAllSignalMeasurementsSnapshot(limit: Int = 10000): List<SignalMeasurementEntity>

    @Query(
        """
        SELECT * FROM signal_measurements
        WHERE userLatitude BETWEEN :minLat AND :maxLat
          AND userLongitude BETWEEN :minLon AND :maxLon
          AND timestampMillis >= :minTimestampMillis
        ORDER BY timestampMillis DESC
        LIMIT :limit
        """
    )
    suspend fun getMeasurementsInBounds(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        minTimestampMillis: Long,
        limit: Int = 4000
    ): List<SignalMeasurementEntity>

    @Query("SELECT COUNT(*) FROM signal_measurements")
    fun observeSignalMeasurementsCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEstimatedTowerLocation(estimate: EstimatedTowerLocationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEstimatedTowerLocations(estimates: List<EstimatedTowerLocationEntity>)

    @Query("SELECT * FROM estimated_tower_locations WHERE compositeCellKey = :compositeKey LIMIT 1")
    suspend fun getEstimatedTowerLocation(compositeKey: String): EstimatedTowerLocationEntity?

    @Query("SELECT * FROM estimated_tower_locations ORDER BY updatedAtMillis DESC")
    fun observeAllEstimatedTowerLocations(): Flow<List<EstimatedTowerLocationEntity>>

    @Query("SELECT * FROM estimated_tower_locations ORDER BY updatedAtMillis DESC")
    suspend fun getAllEstimatedTowerLocationsSnapshot(): List<EstimatedTowerLocationEntity>

    @Query("SELECT COUNT(*) FROM estimated_tower_locations WHERE isResolvedEstimate = 1")
    suspend fun getResolvedEstimatesCount(): Int

    @Query("SELECT COUNT(*) FROM estimated_tower_locations WHERE isResolvedEstimate = 0")
    suspend fun getUnresolvedCellsCount(): Int

    @Query(
        """
        SELECT * FROM estimated_tower_locations
        WHERE isResolvedEstimate = 1
          AND estimatedLatitude IS NOT NULL
          AND estimatedLongitude IS NOT NULL
          AND estimatedLatitude BETWEEN :minLat AND :maxLat
          AND estimatedLongitude BETWEEN :minLon AND :maxLon
        """
    )
    suspend fun getResolvedEstimatesInBounds(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double
    ): List<EstimatedTowerLocationEntity>

    @Query("DELETE FROM signal_measurements WHERE sessionId = :sessionId")
    suspend fun deleteMeasurementsForSession(sessionId: Long)

    @Query("DELETE FROM signal_measurements WHERE timestampMillis < :cutoffMillis")
    suspend fun deleteMeasurementsOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM signal_measurements")
    suspend fun clearAllMeasurements()

    @Query("DELETE FROM estimated_tower_locations")
    suspend fun clearAllEstimates()

    // --- 6. Data Source Metadata ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDataSourceMetadata(meta: DataSourceMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDataSourceMetadataIfAbsent(meta: DataSourceMetadataEntity)

    @Query("SELECT * FROM data_source_metadata WHERE sourceCode = :sourceCode LIMIT 1")
    suspend fun getDataSourceMetadataByCode(sourceCode: String): DataSourceMetadataEntity?

    @Query("SELECT * FROM data_source_metadata ORDER BY sourceCode ASC")
    fun observeDataSourceMetadata(): Flow<List<DataSourceMetadataEntity>>

    // --- 7. Monitoring Sessions (Phase 2) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: MonitoringSessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSessions(sessions: List<MonitoringSessionEntity>)

    @Update
    suspend fun updateSession(session: MonitoringSessionEntity)

    @Query("SELECT * FROM monitoring_sessions ORDER BY startTimestampMillis DESC")
    fun observeAllSessions(): Flow<List<MonitoringSessionEntity>>

    @Query("SELECT * FROM monitoring_sessions ORDER BY startTimestampMillis DESC")
    suspend fun getAllSessionsSnapshot(): List<MonitoringSessionEntity>

    @Query("SELECT * FROM monitoring_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: Long): MonitoringSessionEntity?

    @Query("SELECT * FROM monitoring_sessions WHERE status = 'ACTIVE' ORDER BY startTimestampMillis DESC")
    suspend fun getActiveSessions(): List<MonitoringSessionEntity>

    @Query("UPDATE monitoring_sessions SET name = :newName WHERE sessionId = :sessionId")
    suspend fun renameSession(sessionId: Long, newName: String)

    @Query("DELETE FROM monitoring_sessions WHERE sessionId = :sessionId")
    suspend fun deleteSessionById(sessionId: Long)

    @Query("DELETE FROM monitoring_sessions WHERE startTimestampMillis < :cutoffMillis AND status != 'ACTIVE'")
    suspend fun deleteSessionsOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM monitoring_sessions")
    suspend fun clearAllSessions()

    // --- 8. GPS Route Points (Phase 2) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutePoint(point: RoutePointEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutePoints(points: List<RoutePointEntity>)

    @Query("SELECT * FROM route_points WHERE sessionId = :sessionId ORDER BY timestampMillis ASC")
    suspend fun getRoutePointsForSession(sessionId: Long): List<RoutePointEntity>

    @Query("SELECT * FROM route_points WHERE sessionId = :sessionId ORDER BY timestampMillis ASC")
    fun observeRoutePointsForSession(sessionId: Long): Flow<List<RoutePointEntity>>

    @Query("SELECT * FROM route_points ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeRecentRoutePoints(limit: Int = 2500): Flow<List<RoutePointEntity>>

    @Query("SELECT * FROM route_points ORDER BY timestampMillis ASC")
    suspend fun getAllRoutePointsSnapshot(): List<RoutePointEntity>

    @Query("SELECT * FROM route_points WHERE sessionId = :sessionId ORDER BY timestampMillis DESC LIMIT 1")
    suspend fun getLatestRoutePointForSession(sessionId: Long): RoutePointEntity?

    @Query("DELETE FROM route_points WHERE sessionId = :sessionId")
    suspend fun deleteRoutePointsForSession(sessionId: Long)

    @Query("DELETE FROM route_points WHERE timestampMillis < :cutoffMillis")
    suspend fun deleteRoutePointsOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM route_points")
    suspend fun clearAllRoutePoints()

    // --- 9. Manual Speed Tests (Phase 2) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSpeedTestResult(result: SpeedTestResultEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSpeedTestResults(results: List<SpeedTestResultEntity>)

    @Query("SELECT * FROM speed_test_results ORDER BY timestampMillis DESC")
    fun observeAllSpeedTestResults(): Flow<List<SpeedTestResultEntity>>

    @Query("SELECT * FROM speed_test_results ORDER BY timestampMillis DESC")
    suspend fun getAllSpeedTestResultsSnapshot(): List<SpeedTestResultEntity>

    @Query("DELETE FROM speed_test_results WHERE testId = :testId")
    suspend fun deleteSpeedTestResult(testId: Long)

    @Query("DELETE FROM speed_test_results WHERE timestampMillis < :cutoffMillis")
    suspend fun deleteSpeedTestsOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM speed_test_results")
    suspend fun clearAllSpeedTests()

    // --- 10. User-Confirmed Tower Associations (Phase 2) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserTowerAssociation(association: UserTowerAssociationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserTowerAssociations(associations: List<UserTowerAssociationEntity>)

    @Query("SELECT * FROM user_tower_associations WHERE compositeCellKey = :compositeKey LIMIT 1")
    suspend fun getUserTowerAssociation(compositeKey: String): UserTowerAssociationEntity?

    @Query("SELECT * FROM user_tower_associations WHERE stationId = :stationId")
    suspend fun getUserAssociationsForStation(stationId: String): List<UserTowerAssociationEntity>

    @Query("SELECT * FROM user_tower_associations ORDER BY confirmedAtMillis DESC")
    fun observeAllUserTowerAssociations(): Flow<List<UserTowerAssociationEntity>>

    @Query("SELECT * FROM user_tower_associations ORDER BY confirmedAtMillis DESC")
    suspend fun getAllUserTowerAssociationsSnapshot(): List<UserTowerAssociationEntity>

    @Query("DELETE FROM user_tower_associations WHERE compositeCellKey = :compositeKey")
    suspend fun deleteUserTowerAssociation(compositeKey: String)

    @Query("DELETE FROM user_tower_associations")
    suspend fun clearAllUserTowerAssociations()

    @Transaction
    suspend fun restoreBackupTransaction(
        sessions: List<MonitoringSessionEntity>,
        events: List<ConnectionEventEntity>,
        routes: List<RoutePointEntity>,
        measurements: List<SignalMeasurementEntity>,
        estimates: List<EstimatedTowerLocationEntity>,
        associations: List<UserTowerAssociationEntity>,
        speedTests: List<SpeedTestResultEntity>
    ) {
        sessions.chunked(500).forEach { insertSessions(it) }
        events.chunked(500).forEach { insertConnectionEvents(it) }
        routes.chunked(500).forEach { insertRoutePoints(it) }
        measurements.chunked(500).forEach { insertSignalMeasurements(it) }
        estimates.chunked(500).forEach { upsertEstimatedTowerLocations(it) }
        associations.chunked(500).forEach { upsertUserTowerAssociations(it) }
        speedTests.chunked(500).forEach { insertSpeedTestResults(it) }
    }
}

@Database(
    entities = [
        PhysicalStationEntity::class,
        CellularIdentityEntity::class,
        StationCellRelationEntity::class,
        ConnectionEventEntity::class,
        SignalMeasurementEntity::class,
        EstimatedTowerLocationEntity::class,
        DataSourceMetadataEntity::class,
        MonitoringSessionEntity::class,
        RoutePointEntity::class,
        SpeedTestResultEntity::class,
        UserTowerAssociationEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class CellWatchDatabase : RoomDatabase() {
    abstract fun cellWatchDao(): CellWatchDao

    companion object {
        const val DB_NAME = "bg_cellwatch_rf.db"

        /**
         * Explicit non-destructive Room migration from schema v1 to v2.
         * Preserves all imported tower data, connection history, measurements, and estimates.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Alter cellular_identities
                db.execSQL("ALTER TABLE cellular_identities ADD COLUMN azimuthDegrees REAL")
                db.execSQL("ALTER TABLE cellular_identities ADD COLUMN beamwidthDegrees REAL")
                db.execSQL("ALTER TABLE cellular_identities ADD COLUMN isAzimuthEstimated INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE cellular_identities ADD COLUMN firstObservedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE cellular_identities ADD COLUMN lastObservedMillis INTEGER NOT NULL DEFAULT 0")

                // 2. Alter connection_events
                db.execSQL("ALTER TABLE connection_events ADD COLUMN sessionId INTEGER")
                db.execSQL("ALTER TABLE connection_events ADD COLUMN subscriptionId INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE connection_events ADD COLUMN previousCellKey TEXT")
                db.execSQL("ALTER TABLE connection_events ADD COLUMN previousStationId TEXT")
                db.execSQL("ALTER TABLE connection_events ADD COLUMN previousRat TEXT")
                db.execSQL("ALTER TABLE connection_events ADD COLUMN previousSignalDbm INTEGER")

                // 3. Alter signal_measurements
                db.execSQL("ALTER TABLE signal_measurements ADD COLUMN sessionId INTEGER")
                db.execSQL("ALTER TABLE signal_measurements ADD COLUMN subscriptionId INTEGER NOT NULL DEFAULT -1")

                // 4. Alter estimated_tower_locations
                db.execSQL("ALTER TABLE estimated_tower_locations ADD COLUMN distinctLocationCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE estimated_tower_locations ADD COLUMN firstObservedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE estimated_tower_locations ADD COLUMN latestObservedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE estimated_tower_locations ADD COLUMN estimatedAzimuthDegrees REAL")
                db.execSQL("ALTER TABLE estimated_tower_locations ADD COLUMN estimatedBeamwidthDegrees REAL")
                db.execSQL("ALTER TABLE estimated_tower_locations ADD COLUMN userConfirmedStationId TEXT")

                // 5. Create monitoring_sessions
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `monitoring_sessions` (
                        `sessionId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `startTimestampMillis` INTEGER NOT NULL,
                        `endTimestampMillis` INTEGER,
                        `durationMillis` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `subscriptionId` INTEGER NOT NULL,
                        `observationCount` INTEGER NOT NULL,
                        `servingCellChangesCount` INTEGER NOT NULL,
                        `uniqueCellsCount` INTEGER NOT NULL,
                        `uniqueStationsCount` INTEGER NOT NULL,
                        `gpsDistanceMeters` REAL NOT NULL,
                        `avgSignalDbm` REAL,
                        `routeRecordingEnabled` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_monitoring_sessions_startTimestampMillis` ON `monitoring_sessions` (`startTimestampMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_monitoring_sessions_status` ON `monitoring_sessions` (`status`)")

                // 6. Create route_points
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `route_points` (
                        `pointId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` INTEGER NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        `latitude` REAL NOT NULL,
                        `longitude` REAL NOT NULL,
                        `accuracyMeters` REAL NOT NULL,
                        `operatorMcc` TEXT NOT NULL,
                        `operatorMnc` TEXT NOT NULL,
                        `rat` TEXT NOT NULL,
                        `compositeCellKey` TEXT,
                        `stationId` TEXT,
                        `bandLabel` TEXT,
                        `signalDbm` INTEGER,
                        `rsrq` INTEGER,
                        `sinr` INTEGER,
                        `isHandoverPoint` INTEGER NOT NULL,
                        `handoverEventId` INTEGER,
                        `gpsTimeDeltaMillis` INTEGER
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_route_points_sessionId_timestampMillis` ON `route_points` (`sessionId`, `timestampMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_route_points_timestampMillis` ON `route_points` (`timestampMillis`)")

                // 7. Create speed_test_results
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `speed_test_results` (
                        `testId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` INTEGER,
                        `timestampMillis` INTEGER NOT NULL,
                        `serverUrl` TEXT NOT NULL,
                        `activeTransport` TEXT NOT NULL,
                        `isCellularVerified` INTEGER NOT NULL,
                        `downloadMbps` REAL,
                        `uploadMbps` REAL,
                        `latencyMs` REAL,
                        `jitterMs` REAL,
                        `packetLossPercent` REAL,
                        `subscriptionId` INTEGER NOT NULL,
                        `operatorMcc` TEXT,
                        `operatorMnc` TEXT,
                        `operatorName` TEXT,
                        `networkTechnology` TEXT,
                        `compositeCellKey` TEXT,
                        `stationId` TEXT,
                        `bandLabel` TEXT,
                        `signalDbm` INTEGER,
                        `rsrq` INTEGER,
                        `sinr` INTEGER,
                        `latitude` REAL,
                        `longitude` REAL,
                        `cellChangedDuringTest` INTEGER NOT NULL,
                        `endCompositeCellKey` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_speed_test_results_timestampMillis` ON `speed_test_results` (`timestampMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_speed_test_results_compositeCellKey` ON `speed_test_results` (`compositeCellKey`)")

                // 8. Create user_tower_associations
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_tower_associations` (
                        `compositeCellKey` TEXT NOT NULL,
                        `stationId` TEXT NOT NULL,
                        `operatorMcc` TEXT NOT NULL,
                        `operatorMnc` TEXT NOT NULL,
                        `rat` TEXT NOT NULL,
                        `cellId` INTEGER NOT NULL,
                        `tacOrLac` INTEGER,
                        `confirmedAtMillis` INTEGER NOT NULL,
                        `notes` TEXT,
                        PRIMARY KEY(`compositeCellKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_tower_associations_stationId` ON `user_tower_associations` (`stationId`)")
            }
        }

        @Volatile
        private var INSTANCE: CellWatchDatabase? = null

        fun getInstance(context: Context): CellWatchDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CellWatchDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
