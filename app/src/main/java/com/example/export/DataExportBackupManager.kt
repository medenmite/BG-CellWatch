package com.example.export

import android.content.Context
import android.net.Uri
import com.example.data.local.CellWatchDao
import com.example.data.local.ConnectionEventEntity
import com.example.data.local.EstimatedTowerLocationEntity
import com.example.data.local.MonitoringSessionEntity
import com.example.data.local.RoutePointEntity
import com.example.data.local.SignalMeasurementEntity
import com.example.data.local.SpeedTestResultEntity
import com.example.data.local.UserTowerAssociationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class BackupRestoreSummary(
    val sessionsRestored: Int,
    val eventsRestored: Int,
    val routePointsRestored: Int,
    val measurementsRestored: Int,
    val estimatesRestored: Int,
    val associationsRestored: Int,
    val speedTestsRestored: Int
)

/**
 * Comprehensive Local Data Exporter & Versioned Backup/Restore Engine (Section 17).
 *
 * Supports:
 * - CSV, JSON, KML, GeoJSON, and GPX exports via Android Storage Access Framework (SAF).
 * - Individual session exports, GPS route exports, connection history, speed tests, and unknown cells.
 * - Full versioned local Backup & Restore JSON (`backupSchemaVersion = 2`) that safely preserves
 *   existing official CRC/NCPHA tower tables while restoring user history, sessions, routes, estimates,
 *   user-confirmed associations, and speed tests.
 */
class DataExportBackupManager(private val dao: CellWatchDao) {

    suspend fun exportConnectionHistory(
        context: Context,
        targetUri: Uri,
        format: HistoryExportFormat,
        sessionId: Long? = null
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val events = if (sessionId != null) {
                dao.getConnectionEventsForSession(sessionId)
            } else {
                dao.getAllConnectionEventsSnapshot()
            }
            val routes = if (sessionId != null) {
                dao.getRoutePointsForSession(sessionId)
            } else {
                dao.getAllRoutePointsSnapshot()
            }

            val outStream = context.contentResolver.openOutputStream(targetUri)
                ?: return@withContext Result.failure(IllegalStateException("Unable to open output stream."))

            outStream.use { stream ->
                OutputStreamWriter(stream, Charsets.UTF_8).use { writer ->
                    when (format) {
                        HistoryExportFormat.CSV -> writeEventsCsv(writer, events)
                        HistoryExportFormat.JSON -> writeEventsJson(writer, events, routes)
                        HistoryExportFormat.KML -> writeEventsAndRouteKml(writer, events, routes)
                        HistoryExportFormat.GEOJSON -> writeEventsAndRouteGeoJson(writer, events, routes)
                        HistoryExportFormat.GPX -> writeRouteGpx(writer, routes, events)
                    }
                    writer.flush()
                }
            }
            Result.success(if (format == HistoryExportFormat.GPX) routes.size else events.size)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun exportSpeedTestsJson(context: Context, targetUri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val tests = dao.getAllSpeedTestResultsSnapshot()
            val root = JSONObject().apply {
                put("application", "BG CellWatch")
                put("exportType", "speed_tests")
                put("exportedAtMillis", System.currentTimeMillis())
                put("results", serializeSpeedTests(tests))
            }
            writeStringToUri(context, targetUri, root.toString(2))
            Result.success(tests.size)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun exportUnknownCellsGeoJson(context: Context, targetUri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val estimates = dao.getAllEstimatedTowerLocationsSnapshot()
            val features = JSONArray()
            for (est in estimates) {
                val lat = est.estimatedLatitude ?: continue
                val lon = est.estimatedLongitude ?: continue
                val feature = JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(lon).put(lat))
                    })
                    put("properties", JSONObject().apply {
                        put("compositeCellKey", est.compositeCellKey)
                        put("mcc", est.mcc)
                        put("mnc", est.mnc)
                        put("rat", est.rat)
                        put("cellId", est.cellId)
                        put("tacOrLac", est.tacOrLac)
                        put("enbOrGnbId", est.enbOrGnbId)
                        put("confidence", est.confidenceIndicator)
                        put("uncertaintyRadiusMeters", est.uncertaintyRadiusMeters)
                        put("sampleCount", est.sampleCount)
                        put("distinctLocations", est.distinctLocationCount)
                        put("spreadMeters", est.distinctSpreadMeters)
                        put("userConfirmedStationId", est.userConfirmedStationId)
                    })
                }
                features.put(feature)
            }
            val fc = JSONObject().apply {
                put("type", "FeatureCollection")
                put("features", features)
            }
            writeStringToUri(context, targetUri, fc.toString(2))
            Result.success(features.length())
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /**
     * Creates a complete versioned JSON backup of all user-generated monitoring data.
     */
    suspend fun createFullLocalBackup(context: Context, targetUri: Uri): Result<BackupRestoreSummary> =
        withContext(Dispatchers.IO) {
            try {
                val (jsonString, summary) = serializeFullBackupJson()
                writeStringToUri(context, targetUri, jsonString)
                Result.success(summary)
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }

    internal suspend fun serializeFullBackupJson(): Pair<String, BackupRestoreSummary> {
        val sessions = dao.getAllSessionsSnapshot()
        val events = dao.getAllConnectionEventsSnapshot()
        val routes = dao.getAllRoutePointsSnapshot()
        val measurements = dao.getAllSignalMeasurementsSnapshot(limit = 25000)
        val estimates = dao.getAllEstimatedTowerLocationsSnapshot()
        val associations = dao.getAllUserTowerAssociationsSnapshot()
        val speedTests = dao.getAllSpeedTestResultsSnapshot()

        val root = JSONObject().apply {
            put("application", "BG CellWatch")
            put("backupSchemaVersion", BACKUP_SCHEMA_VERSION)
            put("exportedAtMillis", System.currentTimeMillis())
            put("sessions", serializeSessions(sessions))
            put("connectionEvents", serializeEvents(events))
            put("routePoints", serializeRoutePoints(routes))
            put("signalMeasurements", serializeMeasurements(measurements))
            put("estimatedTowerLocations", serializeEstimates(estimates))
            put("userTowerAssociations", serializeAssociations(associations))
            put("speedTestResults", serializeSpeedTests(speedTests))
        }

        val summary = BackupRestoreSummary(
            sessionsRestored = sessions.size,
            eventsRestored = events.size,
            routePointsRestored = routes.size,
            measurementsRestored = measurements.size,
            estimatesRestored = estimates.size,
            associationsRestored = associations.size,
            speedTestsRestored = speedTests.size
        )
        return root.toString(2) to summary
    }

    /**
     * Restores a versioned local BG CellWatch JSON backup atomically & non-destructively inside a Room transaction.
     */
    suspend fun restoreFullLocalBackup(context: Context, sourceUri: Uri): Result<BackupRestoreSummary> =
        withContext(Dispatchers.IO) {
            try {
                val raw = context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
                } ?: return@withContext Result.failure(IllegalStateException("Unable to read backup file."))
                restoreFullBackupFromJsonString(raw)
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }

    internal suspend fun restoreFullBackupFromJsonString(raw: String): Result<BackupRestoreSummary> {
        return try {
            val root = JSONObject(raw)
            val appName = root.optString("application", "")
            if (appName.isNotBlank() && appName != "BG CellWatch") {
                return Result.failure(
                    IllegalArgumentException("Unrecognized backup application identifier: \"$appName\".")
                )
            }
            val version = root.optInt("backupSchemaVersion", -1)
            if (version !in 1..BACKUP_SCHEMA_VERSION) {
                return Result.failure(
                    IllegalArgumentException("Unsupported backup schema version ($version).")
                )
            }

            val sessions = parseSessions(root.optJSONArray("sessions"))
            val events = parseEvents(root.optJSONArray("connectionEvents"))
            val routes = parseRoutePoints(root.optJSONArray("routePoints"))
            val measurements = parseMeasurements(root.optJSONArray("signalMeasurements"))
            val estimates = parseEstimates(root.optJSONArray("estimatedTowerLocations"))
            val associations = parseAssociations(root.optJSONArray("userTowerAssociations"))
            val speedTests = parseSpeedTests(root.optJSONArray("speedTestResults"))

            dao.restoreBackupTransaction(
                sessions = sessions,
                events = events,
                routes = routes,
                measurements = measurements,
                estimates = estimates,
                associations = associations,
                speedTests = speedTests
            )

            Result.success(
                BackupRestoreSummary(
                    sessionsRestored = sessions.size,
                    eventsRestored = events.size,
                    routePointsRestored = routes.size,
                    measurementsRestored = measurements.size,
                    estimatesRestored = estimates.size,
                    associationsRestored = associations.size,
                    speedTestsRestored = speedTests.size
                )
            )
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun writeStringToUri(context: Context, uri: Uri, content: String) {
        val stream = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("Unable to open output stream.")
        stream.use { s ->
            OutputStreamWriter(s, Charsets.UTF_8).use { w ->
                w.write(content)
                w.flush()
            }
        }
    }

    private fun writeEventsCsv(writer: OutputStreamWriter, events: List<ConnectionEventEntity>) {
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
        writer.write(
            "event_id,session_id,sub_id,start_time,end_time,duration_sec,operator_mcc,operator_mnc,operator_name," +
                "network_technology,handover_type,cell_id,tac_or_lac,enb_or_gnb_id,sector_id,pci," +
                "arfcn,band,frequency_mhz,signal_dbm,rsrp,rsrq,rssi,sinr,timing_advance," +
                "station_id,tower_lat,tower_lon,tower_address,user_lat,user_lon,gps_accuracy_m," +
                "distance_to_tower_m,location_confidence,location_source,previous_cell_key\n"
        )
        for (e in events) {
            val startIso = isoFormat.format(Date(e.startTimestampMillis))
            val endIso = isoFormat.format(Date(e.endTimestampMillis))
            val durSec = e.durationMillis / 1000
            val safeAddr = (e.towerAddress ?: "").replace("\"", "\"\"")
            val safeOp = e.operatorName.replace("\"", "\"\"")
            writer.write(
                "${e.eventId},${e.sessionId ?: ""},${e.subscriptionId},$startIso,$endIso,$durSec,${e.operatorMcc},${e.operatorMnc},\"$safeOp\"," +
                    "\"${e.networkTechnology}\",${e.handoverTypeCode},${e.cellId ?: ""},${e.tacOrLac ?: ""}," +
                    "${e.enbOrGnbId ?: ""},${e.sectorId ?: ""},${e.pci ?: ""},${e.arfcn ?: ""}," +
                    "\"${e.bandLabel ?: ""}\",${e.frequencyMhz ?: ""},${e.signalDbm ?: ""},${e.rsrp ?: ""}," +
                    "${e.rsrq ?: ""},${e.rssi ?: ""},${e.sinr ?: ""},${e.timingAdvance ?: ""}," +
                    "\"${e.stationId ?: ""}\",${e.towerLatitude ?: ""},${e.towerLongitude ?: ""},\"$safeAddr\"," +
                    "${e.userLatitude ?: ""},${e.userLongitude ?: ""},${e.gpsAccuracyMeters ?: ""}," +
                    "${e.distanceToTowerMeters?.toInt() ?: ""},${e.locationConfidenceCode},${e.locationSourceCode},\"${e.previousCellKey ?: ""}\"\n"
            )
        }
    }

    private fun writeEventsJson(
        writer: OutputStreamWriter,
        events: List<ConnectionEventEntity>,
        routes: List<RoutePointEntity>
    ) {
        val root = JSONObject().apply {
            put("application", "BG CellWatch")
            put("exportedAtMillis", System.currentTimeMillis())
            put("totalEvents", events.size)
            put("totalRoutePoints", routes.size)
            put("events", serializeEvents(events))
            put("routePoints", serializeRoutePoints(routes))
        }
        writer.write(root.toString(2))
    }

    private fun writeEventsAndRouteGeoJson(
        writer: OutputStreamWriter,
        events: List<ConnectionEventEntity>,
        routes: List<RoutePointEntity>
    ) {
        val features = JSONArray()

        // Route LineString(s) grouped by session
        val groupedRoutes = routes.groupBy { it.sessionId }
        for ((sid, pts) in groupedRoutes) {
            val sorted = pts.sortedBy { it.timestampMillis }
            if (sorted.size >= 2) {
                val coords = JSONArray()
                sorted.forEach { p -> coords.put(JSONArray().put(p.longitude).put(p.latitude)) }
                features.put(JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "LineString")
                        put("coordinates", coords)
                    })
                    put("properties", JSONObject().apply {
                        put("featureType", "recorded_route")
                        put("sessionId", sid)
                        put("pointCount", sorted.size)
                    })
                })
            }
        }

        // Connection Event Points
        for (e in events) {
            val lat = e.userLatitude ?: e.towerLatitude ?: continue
            val lon = e.userLongitude ?: e.towerLongitude ?: continue
            features.put(JSONObject().apply {
                put("type", "Feature")
                put("geometry", JSONObject().apply {
                    put("type", "Point")
                    put("coordinates", JSONArray().put(lon).put(lat))
                })
                put("properties", JSONObject().apply {
                    put("featureType", "connection_event")
                    put("eventId", e.eventId)
                    put("operator", e.operatorName)
                    put("mcc", e.operatorMcc)
                    put("mnc", e.operatorMnc)
                    put("technology", e.networkTechnology)
                    put("handoverType", e.handoverTypeCode)
                    put("cellId", e.cellId)
                    put("band", e.bandLabel)
                    put("signalDbm", e.signalDbm)
                    put("durationSec", e.durationMillis / 1000)
                    put("stationId", e.stationId)
                    put("confidence", e.locationConfidenceCode)
                })
            })
        }

        val root = JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }
        writer.write(root.toString(2))
    }

    private fun writeEventsAndRouteKml(
        writer: OutputStreamWriter,
        events: List<ConnectionEventEntity>,
        routes: List<RoutePointEntity>
    ) {
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        writer.write("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n")
        writer.write("  <Document>\n")
        writer.write("    <name>BG CellWatch Cellular Log &amp; Route</name>\n")

        val groupedRoutes = routes.groupBy { it.sessionId }
        for ((sid, pts) in groupedRoutes) {
            val sorted = pts.sortedBy { it.timestampMillis }
            if (sorted.size >= 2) {
                writer.write("    <Placemark>\n")
                writer.write("      <name>Recorded Route Session #$sid</name>\n")
                writer.write("      <LineString>\n")
                writer.write("        <coordinates>\n")
                for (p in sorted) {
                    writer.write("          ${p.longitude},${p.latitude},0\n")
                }
                writer.write("        </coordinates>\n")
                writer.write("      </LineString>\n")
                writer.write("    </Placemark>\n")
            }
        }

        for (e in events) {
            val lat = e.towerLatitude ?: e.userLatitude ?: continue
            val lon = e.towerLongitude ?: e.userLongitude ?: continue
            val startStr = isoFormat.format(Date(e.startTimestampMillis))
            val title = escapeXml("${e.operatorName} (${e.operatorMcc}-${e.operatorMnc}) • ${e.networkTechnology}")
            val desc = escapeXml(
                "Handover: ${e.handoverTypeCode} | Cell ID: ${e.cellId ?: "Unavailable"} | " +
                    "TAC/LAC: ${e.tacOrLac ?: "Unavailable"} | eNB/gNB: ${e.enbOrGnbId ?: "Unavailable"}\n" +
                    "Signal: ${e.signalDbm ?: "N/A"} dBm | Band: ${e.bandLabel ?: "N/A"}\n" +
                    "Confidence: ${e.locationConfidenceCode} (${e.locationSourceCode}) | Duration: ${e.durationMillis / 1000}s | Start: $startStr"
            )
            writer.write("    <Placemark>\n")
            writer.write("      <name>$title</name>\n")
            writer.write("      <description>$desc</description>\n")
            writer.write("      <Point>\n")
            writer.write("        <coordinates>$lon,$lat,0</coordinates>\n")
            writer.write("      </Point>\n")
            writer.write("    </Placemark>\n")
        }
        writer.write("  </Document>\n")
        writer.write("</kml>\n")
    }

    internal fun writeRouteGpx(
        writer: OutputStreamWriter,
        routes: List<RoutePointEntity>,
        events: List<ConnectionEventEntity>
    ) {
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        writer.write("<gpx version=\"1.1\" creator=\"BG CellWatch\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        writer.write("  <metadata><name>BG CellWatch Cellular Drive Track</name></metadata>\n")

        // Handover waypoints
        for (ev in events.filter { it.userLatitude != null && it.userLongitude != null }) {
            val name = escapeXml("${ev.handoverTypeCode}: ${ev.operatorName} ${ev.networkTechnology}")
            val desc = escapeXml("CID ${ev.cellId ?: "N/A"} | ${ev.bandLabel ?: ""} | ${ev.signalDbm ?: "N/A"} dBm")
            writer.write("  <wpt lat=\"${ev.userLatitude}\" lon=\"${ev.userLongitude}\">\n")
            writer.write("    <time>${isoFormat.format(Date(ev.startTimestampMillis))}</time>\n")
            writer.write("    <name>$name</name>\n")
            writer.write("    <desc>$desc</desc>\n")
            writer.write("  </wpt>\n")
        }

        // Route tracks by session
        val bySession = routes.groupBy { it.sessionId }
        for ((sid, pts) in bySession) {
            val sorted = pts.sortedBy { it.timestampMillis }
            if (sorted.isEmpty()) continue
            writer.write("  <trk>\n")
            writer.write("    <name>Session #$sid</name>\n")
            writer.write("    <trkseg>\n")
            for (p in sorted) {
                writer.write("      <trkpt lat=\"${p.latitude}\" lon=\"${p.longitude}\">\n")
                writer.write("        <time>${isoFormat.format(Date(p.timestampMillis))}</time>\n")
                val cmt = escapeXml("RAT=${p.rat};MNC=${p.operatorMnc};Band=${p.bandLabel ?: ""};dBm=${p.signalDbm ?: ""};Cell=${p.compositeCellKey ?: ""}")
                writer.write("        <cmt>$cmt</cmt>\n")
                writer.write("      </trkpt>\n")
            }
            writer.write("    </trkseg>\n")
            writer.write("  </trk>\n")
        }
        writer.write("</gpx>\n")
    }

    // --- JSON Serializers & Deserializers for Backup/Restore ---

    private fun serializeSessions(items: List<MonitoringSessionEntity>): JSONArray = JSONArray().apply {
        items.forEach { s ->
            put(JSONObject().apply {
                put("sessionId", s.sessionId)
                put("name", s.name)
                put("startTimestampMillis", s.startTimestampMillis)
                put("endTimestampMillis", s.endTimestampMillis)
                put("durationMillis", s.durationMillis)
                put("status", s.status)
                put("subscriptionId", s.subscriptionId)
                put("observationCount", s.observationCount)
                put("servingCellChangesCount", s.servingCellChangesCount)
                put("uniqueCellsCount", s.uniqueCellsCount)
                put("uniqueStationsCount", s.uniqueStationsCount)
                put("gpsDistanceMeters", s.gpsDistanceMeters)
                put("avgSignalDbm", s.avgSignalDbm)
                put("routeRecordingEnabled", s.routeRecordingEnabled)
            })
        }
    }

    private fun parseSessions(arr: JSONArray?): List<MonitoringSessionEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            MonitoringSessionEntity(
                sessionId = o.optLong("sessionId", 0L),
                name = o.optString("name", "Restored Session"),
                startTimestampMillis = o.optLong("startTimestampMillis", 0L),
                endTimestampMillis = if (o.isNull("endTimestampMillis")) null else o.optLong("endTimestampMillis"),
                durationMillis = o.optLong("durationMillis", 0L),
                status = o.optString("status", "COMPLETED"),
                subscriptionId = o.optInt("subscriptionId", -1),
                observationCount = o.optInt("observationCount", 0),
                servingCellChangesCount = o.optInt("servingCellChangesCount", 0),
                uniqueCellsCount = o.optInt("uniqueCellsCount", 0),
                uniqueStationsCount = o.optInt("uniqueStationsCount", 0),
                gpsDistanceMeters = o.optDouble("gpsDistanceMeters", 0.0),
                avgSignalDbm = if (o.isNull("avgSignalDbm")) null else o.optDouble("avgSignalDbm"),
                routeRecordingEnabled = o.optBoolean("routeRecordingEnabled", false)
            )
        }
    }

    private fun serializeEvents(items: List<ConnectionEventEntity>): JSONArray = JSONArray().apply {
        items.forEach { e ->
            put(JSONObject().apply {
                put("eventId", e.eventId)
                put("startTimestampMillis", e.startTimestampMillis)
                put("endTimestampMillis", e.endTimestampMillis)
                put("durationMillis", e.durationMillis)
                put("operatorMcc", e.operatorMcc)
                put("operatorMnc", e.operatorMnc)
                put("operatorName", e.operatorName)
                put("networkTechnology", e.networkTechnology)
                put("compositeCellKey", e.compositeCellKey)
                put("cellId", e.cellId)
                put("tacOrLac", e.tacOrLac)
                put("pci", e.pci)
                put("enbOrGnbId", e.enbOrGnbId)
                put("sectorId", e.sectorId)
                put("arfcn", e.arfcn)
                put("bandLabel", e.bandLabel)
                put("frequencyMhz", e.frequencyMhz)
                put("signalDbm", e.signalDbm)
                put("rsrp", e.rsrp)
                put("rsrq", e.rsrq)
                put("rssi", e.rssi)
                put("sinr", e.sinr)
                put("timingAdvance", e.timingAdvance)
                put("stationId", e.stationId)
                put("towerLatitude", e.towerLatitude)
                put("towerLongitude", e.towerLongitude)
                put("towerAddress", e.towerAddress)
                put("userLatitude", e.userLatitude)
                put("userLongitude", e.userLongitude)
                put("gpsAccuracyMeters", e.gpsAccuracyMeters)
                put("distanceToTowerMeters", e.distanceToTowerMeters)
                put("locationConfidenceCode", e.locationConfidenceCode)
                put("locationSourceCode", e.locationSourceCode)
                put("handoverTypeCode", e.handoverTypeCode)
                put("sessionId", e.sessionId)
                put("subscriptionId", e.subscriptionId)
                put("previousCellKey", e.previousCellKey)
                put("previousStationId", e.previousStationId)
                put("previousRat", e.previousRat)
                put("previousSignalDbm", e.previousSignalDbm)
            })
        }
    }

    private fun parseEvents(arr: JSONArray?): List<ConnectionEventEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ConnectionEventEntity(
                eventId = o.optLong("eventId", 0L),
                startTimestampMillis = o.optLong("startTimestampMillis", 0L),
                endTimestampMillis = o.optLong("endTimestampMillis", 0L),
                durationMillis = o.optLong("durationMillis", 0L),
                operatorMcc = o.optString("operatorMcc", "284"),
                operatorMnc = o.optString("operatorMnc", "05"),
                operatorName = o.optString("operatorName", "Unknown"),
                networkTechnology = o.optString("networkTechnology", "Unavailable"),
                compositeCellKey = o.optString("compositeCellKey", ""),
                cellId = o.optNullableLong("cellId"),
                tacOrLac = o.optNullableInt("tacOrLac"),
                pci = o.optNullableInt("pci"),
                enbOrGnbId = o.optNullableLong("enbOrGnbId"),
                sectorId = o.optNullableInt("sectorId"),
                arfcn = o.optNullableInt("arfcn"),
                bandLabel = o.optNullableString("bandLabel"),
                frequencyMhz = o.optNullableDouble("frequencyMhz"),
                signalDbm = o.optNullableInt("signalDbm"),
                rsrp = o.optNullableInt("rsrp"),
                rsrq = o.optNullableInt("rsrq"),
                rssi = o.optNullableInt("rssi"),
                sinr = o.optNullableInt("sinr"),
                timingAdvance = o.optNullableInt("timingAdvance"),
                stationId = o.optNullableString("stationId"),
                towerLatitude = o.optNullableDouble("towerLatitude"),
                towerLongitude = o.optNullableDouble("towerLongitude"),
                towerAddress = o.optNullableString("towerAddress"),
                userLatitude = o.optNullableDouble("userLatitude"),
                userLongitude = o.optNullableDouble("userLongitude"),
                gpsAccuracyMeters = o.optNullableDouble("gpsAccuracyMeters")?.toFloat(),
                distanceToTowerMeters = o.optNullableDouble("distanceToTowerMeters"),
                locationConfidenceCode = o.optString("locationConfidenceCode", "UNRESOLVED"),
                locationSourceCode = o.optString("locationSourceCode", "UNKNOWN"),
                handoverTypeCode = o.optString("handoverTypeCode", "INITIAL"),
                sessionId = o.optNullableLong("sessionId"),
                subscriptionId = o.optInt("subscriptionId", -1),
                previousCellKey = o.optNullableString("previousCellKey"),
                previousStationId = o.optNullableString("previousStationId"),
                previousRat = o.optNullableString("previousRat"),
                previousSignalDbm = o.optNullableInt("previousSignalDbm")
            )
        }
    }

    private fun serializeRoutePoints(items: List<RoutePointEntity>): JSONArray = JSONArray().apply {
        items.forEach { p ->
            put(JSONObject().apply {
                put("pointId", p.pointId)
                put("sessionId", p.sessionId)
                put("timestampMillis", p.timestampMillis)
                put("latitude", p.latitude)
                put("longitude", p.longitude)
                put("accuracyMeters", p.accuracyMeters)
                put("operatorMcc", p.operatorMcc)
                put("operatorMnc", p.operatorMnc)
                put("rat", p.rat)
                put("compositeCellKey", p.compositeCellKey)
                put("stationId", p.stationId)
                put("bandLabel", p.bandLabel)
                put("signalDbm", p.signalDbm)
                put("rsrq", p.rsrq)
                put("sinr", p.sinr)
                put("isHandoverPoint", p.isHandoverPoint)
                put("handoverEventId", p.handoverEventId)
                put("gpsTimeDeltaMillis", p.gpsTimeDeltaMillis)
            })
        }
    }

    private fun parseRoutePoints(arr: JSONArray?): List<RoutePointEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val lat = o.optDouble("latitude", Double.NaN)
            val lon = o.optDouble("longitude", Double.NaN)
            if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                return@mapNotNull null
            }
            RoutePointEntity(
                pointId = o.optLong("pointId", 0L),
                sessionId = o.optLong("sessionId", 0L),
                timestampMillis = o.optLong("timestampMillis", 0L),
                latitude = lat,
                longitude = lon,
                accuracyMeters = o.optDouble("accuracyMeters", 15.0).toFloat(),
                operatorMcc = o.optString("operatorMcc", "284"),
                operatorMnc = o.optString("operatorMnc", "05"),
                rat = o.optString("rat", "LTE"),
                compositeCellKey = o.optNullableString("compositeCellKey"),
                stationId = o.optNullableString("stationId"),
                bandLabel = o.optNullableString("bandLabel"),
                signalDbm = o.optNullableInt("signalDbm"),
                rsrq = o.optNullableInt("rsrq"),
                sinr = o.optNullableInt("sinr"),
                isHandoverPoint = o.optBoolean("isHandoverPoint", false),
                handoverEventId = o.optNullableLong("handoverEventId"),
                gpsTimeDeltaMillis = o.optNullableLong("gpsTimeDeltaMillis")
            )
        }
    }

    private fun serializeMeasurements(items: List<SignalMeasurementEntity>): JSONArray = JSONArray().apply {
        items.forEach { m ->
            put(JSONObject().apply {
                put("measurementId", m.measurementId)
                put("compositeCellKey", m.compositeCellKey)
                put("mcc", m.mcc)
                put("mnc", m.mnc)
                put("rat", m.rat)
                put("tacOrLac", m.tacOrLac)
                put("cellId", m.cellId)
                put("enbOrGnbId", m.enbOrGnbId)
                put("pci", m.pci)
                put("arfcn", m.arfcn)
                put("bandLabel", m.bandLabel)
                put("userLatitude", m.userLatitude)
                put("userLongitude", m.userLongitude)
                put("gpsAccuracyMeters", m.gpsAccuracyMeters)
                put("signalDbm", m.signalDbm)
                put("rsrp", m.rsrp)
                put("rsrq", m.rsrq)
                put("sinr", m.sinr)
                put("timingAdvance", m.timingAdvance)
                put("timestampMillis", m.timestampMillis)
                put("sessionId", m.sessionId)
                put("subscriptionId", m.subscriptionId)
            })
        }
    }

    private fun parseMeasurements(arr: JSONArray?): List<SignalMeasurementEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val lat = o.optDouble("userLatitude", Double.NaN)
            val lon = o.optDouble("userLongitude", Double.NaN)
            if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                return@mapNotNull null
            }
            SignalMeasurementEntity(
                measurementId = o.optLong("measurementId", 0L),
                compositeCellKey = o.optString("compositeCellKey"),
                mcc = o.optString("mcc", "284"),
                mnc = o.optString("mnc", "05"),
                rat = o.optString("rat", "LTE"),
                tacOrLac = o.optNullableInt("tacOrLac"),
                cellId = o.optLong("cellId", 0L),
                enbOrGnbId = o.optNullableLong("enbOrGnbId"),
                pci = o.optNullableInt("pci"),
                arfcn = o.optNullableInt("arfcn"),
                bandLabel = o.optNullableString("bandLabel"),
                userLatitude = lat,
                userLongitude = lon,
                gpsAccuracyMeters = o.optDouble("gpsAccuracyMeters", 15.0).toFloat(),
                signalDbm = o.optInt("signalDbm", -100),
                rsrp = o.optNullableInt("rsrp"),
                rsrq = o.optNullableInt("rsrq"),
                sinr = o.optNullableInt("sinr"),
                timingAdvance = o.optNullableInt("timingAdvance"),
                timestampMillis = o.optLong("timestampMillis", 0L),
                sessionId = o.optNullableLong("sessionId"),
                subscriptionId = o.optInt("subscriptionId", -1)
            )
        }
    }

    private fun serializeEstimates(items: List<EstimatedTowerLocationEntity>): JSONArray = JSONArray().apply {
        items.forEach { e ->
            put(JSONObject().apply {
                put("compositeCellKey", e.compositeCellKey)
                put("mcc", e.mcc)
                put("mnc", e.mnc)
                put("rat", e.rat)
                put("tacOrLac", e.tacOrLac)
                put("cellId", e.cellId)
                put("enbOrGnbId", e.enbOrGnbId)
                put("pci", e.pci)
                put("bandLabel", e.bandLabel)
                put("estimatedLatitude", e.estimatedLatitude)
                put("estimatedLongitude", e.estimatedLongitude)
                put("uncertaintyRadiusMeters", e.uncertaintyRadiusMeters)
                put("confidenceIndicator", e.confidenceIndicator)
                put("sampleCount", e.sampleCount)
                put("distinctSpreadMeters", e.distinctSpreadMeters)
                put("maxSignalDbm", e.maxSignalDbm)
                put("minTimingAdvance", e.minTimingAdvance)
                put("nearbyOfficialStationId", e.nearbyOfficialStationId)
                put("algorithmSummary", e.algorithmSummary)
                put("isResolvedEstimate", e.isResolvedEstimate)
                put("updatedAtMillis", e.updatedAtMillis)
                put("distinctLocationCount", e.distinctLocationCount)
                put("firstObservedMillis", e.firstObservedMillis)
                put("latestObservedMillis", e.latestObservedMillis)
                put("estimatedAzimuthDegrees", e.estimatedAzimuthDegrees)
                put("estimatedBeamwidthDegrees", e.estimatedBeamwidthDegrees)
                put("userConfirmedStationId", e.userConfirmedStationId)
            })
        }
    }

    private fun parseEstimates(arr: JSONArray?): List<EstimatedTowerLocationEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            EstimatedTowerLocationEntity(
                compositeCellKey = o.optString("compositeCellKey"),
                mcc = o.optString("mcc", "284"),
                mnc = o.optString("mnc", "05"),
                rat = o.optString("rat", "LTE"),
                tacOrLac = o.optNullableInt("tacOrLac"),
                cellId = o.optLong("cellId", 0L),
                enbOrGnbId = o.optNullableLong("enbOrGnbId"),
                pci = o.optNullableInt("pci"),
                bandLabel = o.optNullableString("bandLabel"),
                estimatedLatitude = o.optNullableDouble("estimatedLatitude"),
                estimatedLongitude = o.optNullableDouble("estimatedLongitude"),
                uncertaintyRadiusMeters = o.optInt("uncertaintyRadiusMeters", 500),
                confidenceIndicator = o.optString("confidenceIndicator", "UNRESOLVED"),
                sampleCount = o.optInt("sampleCount", 0),
                distinctSpreadMeters = o.optDouble("distinctSpreadMeters", 0.0),
                maxSignalDbm = o.optInt("maxSignalDbm", -100),
                minTimingAdvance = o.optNullableInt("minTimingAdvance"),
                nearbyOfficialStationId = o.optNullableString("nearbyOfficialStationId"),
                algorithmSummary = o.optString("algorithmSummary", ""),
                isResolvedEstimate = o.optBoolean("isResolvedEstimate", false),
                updatedAtMillis = o.optLong("updatedAtMillis", System.currentTimeMillis()),
                distinctLocationCount = o.optInt("distinctLocationCount", 0),
                firstObservedMillis = o.optLong("firstObservedMillis", 0L),
                latestObservedMillis = o.optLong("latestObservedMillis", 0L),
                estimatedAzimuthDegrees = o.optNullableDouble("estimatedAzimuthDegrees")?.toFloat(),
                estimatedBeamwidthDegrees = o.optNullableDouble("estimatedBeamwidthDegrees")?.toFloat(),
                userConfirmedStationId = o.optNullableString("userConfirmedStationId")
            )
        }
    }

    private fun serializeAssociations(items: List<UserTowerAssociationEntity>): JSONArray = JSONArray().apply {
        items.forEach { a ->
            put(JSONObject().apply {
                put("compositeCellKey", a.compositeCellKey)
                put("stationId", a.stationId)
                put("operatorMcc", a.operatorMcc)
                put("operatorMnc", a.operatorMnc)
                put("rat", a.rat)
                put("cellId", a.cellId)
                put("tacOrLac", a.tacOrLac)
                put("confirmedAtMillis", a.confirmedAtMillis)
                put("notes", a.notes)
            })
        }
    }

    private fun parseAssociations(arr: JSONArray?): List<UserTowerAssociationEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            UserTowerAssociationEntity(
                compositeCellKey = o.optString("compositeCellKey"),
                stationId = o.optString("stationId"),
                operatorMcc = o.optString("operatorMcc", "284"),
                operatorMnc = o.optString("operatorMnc", "05"),
                rat = o.optString("rat", "LTE"),
                cellId = o.optLong("cellId", 0L),
                tacOrLac = o.optNullableInt("tacOrLac"),
                confirmedAtMillis = o.optLong("confirmedAtMillis", System.currentTimeMillis()),
                notes = o.optNullableString("notes")
            )
        }
    }

    private fun serializeSpeedTests(items: List<SpeedTestResultEntity>): JSONArray = JSONArray().apply {
        items.forEach { t ->
            put(JSONObject().apply {
                put("testId", t.testId)
                put("sessionId", t.sessionId)
                put("timestampMillis", t.timestampMillis)
                put("serverUrl", t.serverUrl)
                put("activeTransport", t.activeTransport)
                put("isCellularVerified", t.isCellularVerified)
                put("downloadMbps", t.downloadMbps)
                put("uploadMbps", t.uploadMbps)
                put("latencyMs", t.latencyMs)
                put("jitterMs", t.jitterMs)
                put("packetLossPercent", t.packetLossPercent)
                put("subscriptionId", t.subscriptionId)
                put("operatorMcc", t.operatorMcc)
                put("operatorMnc", t.operatorMnc)
                put("operatorName", t.operatorName)
                put("networkTechnology", t.networkTechnology)
                put("compositeCellKey", t.compositeCellKey)
                put("stationId", t.stationId)
                put("bandLabel", t.bandLabel)
                put("signalDbm", t.signalDbm)
                put("rsrq", t.rsrq)
                put("sinr", t.sinr)
                put("latitude", t.latitude)
                put("longitude", t.longitude)
                put("cellChangedDuringTest", t.cellChangedDuringTest)
                put("endCompositeCellKey", t.endCompositeCellKey)
            })
        }
    }

    private fun parseSpeedTests(arr: JSONArray?): List<SpeedTestResultEntity> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            SpeedTestResultEntity(
                testId = o.optLong("testId", 0L),
                sessionId = o.optNullableLong("sessionId"),
                timestampMillis = o.optLong("timestampMillis", 0L),
                serverUrl = o.optString("serverUrl", ""),
                activeTransport = o.optString("activeTransport", "CELLULAR"),
                isCellularVerified = o.optBoolean("isCellularVerified", false),
                downloadMbps = o.optNullableDouble("downloadMbps"),
                uploadMbps = o.optNullableDouble("uploadMbps"),
                latencyMs = o.optNullableDouble("latencyMs"),
                jitterMs = o.optNullableDouble("jitterMs"),
                packetLossPercent = o.optNullableDouble("packetLossPercent"),
                subscriptionId = o.optInt("subscriptionId", -1),
                operatorMcc = o.optNullableString("operatorMcc"),
                operatorMnc = o.optNullableString("operatorMnc"),
                operatorName = o.optNullableString("operatorName"),
                networkTechnology = o.optNullableString("networkTechnology"),
                compositeCellKey = o.optNullableString("compositeCellKey"),
                stationId = o.optNullableString("stationId"),
                bandLabel = o.optNullableString("bandLabel"),
                signalDbm = o.optNullableInt("signalDbm"),
                rsrq = o.optNullableInt("rsrq"),
                sinr = o.optNullableInt("sinr"),
                latitude = o.optNullableDouble("latitude"),
                longitude = o.optNullableDouble("longitude"),
                cellChangedDuringTest = o.optBoolean("cellChangedDuringTest", false),
                endCompositeCellKey = o.optNullableString("endCompositeCellKey")
            )
        }
    }

    private fun JSONObject.optNullableInt(key: String): Int? = if (isNull(key) || !has(key)) null else optInt(key)
    private fun JSONObject.optNullableLong(key: String): Long? = if (isNull(key) || !has(key)) null else optLong(key)
    private fun JSONObject.optNullableDouble(key: String): Double? =
        if (isNull(key) || !has(key)) null else optDouble(key).takeIf { !it.isNaN() }
    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key) || !has(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun escapeXml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    companion object {
        const val BACKUP_SCHEMA_VERSION = 2
    }
}
