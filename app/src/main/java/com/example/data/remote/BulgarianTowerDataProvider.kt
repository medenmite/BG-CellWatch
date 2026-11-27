package com.example.data.remote

import android.content.Context
import android.net.Uri
import com.example.BuildConfig
import com.example.data.local.CellWatchDao
import com.example.data.local.CellWatchDatabase
import com.example.data.local.CellularIdentityEntity
import com.example.data.local.DataSourceMetadataEntity
import com.example.data.local.PhysicalStationEntity
import com.example.data.local.StationCellRelationEntity
import com.example.model.BulgarianOperator
import com.example.model.LiveCellMeasurement
import com.example.model.LocationConfidence
import com.example.model.RfSpectrumCalculator
import com.example.model.TowerDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext

data class ImportSummaryResult(
    val success: Boolean,
    val source: TowerDataSource,
    val physicalStationsImported: Int,
    val cellularSectorsImported: Int,
    val duplicatesSkipped: Int = 0,
    val invalidRowsSkipped: Int = 0,
    val message: String
)

data class DatabaseBreakdownStats(
    val verifiedOfficialStations: Int = 0,
    val crowdsourcedCells: Int = 0,
    val estimatedLocations: Int = 0,
    val unresolvedCells: Int = 0,
    val a1Count: Int = 0,
    val vivacomCount: Int = 0,
    val yettelCount: Int = 0,
    val gsmCount: Int = 0,
    val umtsCount: Int = 0,
    val lteCount: Int = 0,
    val nrCount: Int = 0,
    val databaseSizeBytes: Long = 0L
)

/**
 * Modular Data Source Provider & Importer (Phase 1 & Phase 2):
 * - OpenCelliD MCC 284 bulk `.csv.gz` / `.csv` downloader and parser, plus single-cell lookup cache.
 * - Official Bulgarian CRC and NCPHA CSV/JSON/GeoJSON importer with duplicate detection, validation,
 *   and coroutine cancellation support.
 * - Non-destructive refresh: never deletes user observations (`connection_events`, `route_points`,
 *   `signal_measurements`, `monitoring_sessions`, `user_tower_associations`, `speed_test_results`).
 * - Database breakdown statistics (operator, RAT, verified/crowdsourced/estimated/unresolved, DB size).
 */
class BulgarianTowerDataProvider(
    private val context: Context,
    private val dao: CellWatchDao
) {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    suspend fun getDatabaseBreakdownStats(): DatabaseBreakdownStats = withContext(Dispatchers.IO) {
        val verified = dao.getVerifiedPhysicalStationsCount()
        val crowdsourced = dao.getCrowdsourcedCellsCount()
        val estimated = dao.getResolvedEstimatesCount()
        val unresolved = dao.getUnresolvedCellsCount()

        val opCells = dao.getCellCountsByOperator().associate { it.operatorMnc to it.count }
        val opStations = dao.getStationCountsByOperator().associate { it.operatorMnc to it.count }
        val ratCounts = dao.getCellCountsByRat().associate { it.rat.uppercase() to it.count }

        val dbFile = context.getDatabasePath(CellWatchDatabase.DB_NAME)
        val dbBytes = if (dbFile != null && dbFile.exists()) dbFile.length() else 0L

        DatabaseBreakdownStats(
            verifiedOfficialStations = verified,
            crowdsourcedCells = crowdsourced,
            estimatedLocations = estimated,
            unresolvedCells = unresolved,
            a1Count = maxOf(opCells["01"] ?: 0, opStations["01"] ?: 0),
            vivacomCount = maxOf(opCells["03"] ?: 0, opStations["03"] ?: 0),
            yettelCount = maxOf(opCells["05"] ?: 0, opStations["05"] ?: 0),
            gsmCount = ratCounts["GSM"] ?: 0,
            umtsCount = ratCounts["UMTS"] ?: 0,
            lteCount = ratCounts["LTE"] ?: 0,
            nrCount = ratCounts["NR"] ?: 0,
            databaseSizeBytes = dbBytes
        )
    }

    suspend fun initializeDefaultMetadataIfEmpty() = withContext(Dispatchers.IO) {
        dao.insertDataSourceMetadataIfAbsent(
            DataSourceMetadataEntity(
                sourceCode = TowerDataSource.CRC_OFFICIAL.code,
                displayName = "Bulgarian CRC Official BTS Register",
                recordCount = 0,
                lastImportTimestampMillis = null,
                sourceUrlOrFileName = "https://public-btswspreg.crc.bg",
                licenseAttribution = "Bulgarian Communications Regulation Commission (No open public bulk API)",
                statusNote = "Local CSV / JSON / GeoJSON importer (requires externally prepared CRC dataset)"
            )
        )
        dao.insertDataSourceMetadataIfAbsent(
            DataSourceMetadataEntity(
                sourceCode = TowerDataSource.NCPHA_OFFICIAL.code,
                displayName = "Bulgarian NCPHA EMF Public Register",
                recordCount = 0,
                lastImportTimestampMillis = null,
                sourceUrlOrFileName = "https://public-emp.ncpha.government.bg",
                licenseAttribution = "National Center of Public Health and Analyses (No open public bulk API)",
                statusNote = "Local CSV / JSON / GeoJSON importer (requires externally prepared NCPHA dataset)"
            )
        )
        dao.insertDataSourceMetadataIfAbsent(
            DataSourceMetadataEntity(
                sourceCode = TowerDataSource.OPENCELLID.code,
                displayName = "OpenCelliD Bulgaria (MCC 284)",
                recordCount = 0,
                lastImportTimestampMillis = null,
                sourceUrlOrFileName = "https://www.opencellid.org",
                licenseAttribution = "OpenCelliD.org Project licensed under CC BY-SA 4.0",
                statusNote = "Enter API token to download MCC 284 or import local 284.csv.gz / .csv"
            )
        )
    }

    /**
     * Wraps an InputStream with GZIPInputStream automatically when the GZIP magic header (0x1F 0x8B)
     * is detected, avoiding reliance on HTTP Content-Type or Android SAF URI extensions.
     */
    internal fun openAutoDecompressStream(rawStream: InputStream): InputStream {
        val pushback = PushbackInputStream(rawStream, 2)
        val header = ByteArray(2)
        val readCount = pushback.read(header, 0, 2)
        if (readCount > 0) {
            pushback.unread(header, 0, readCount)
        }
        val isGzip = readCount == 2 &&
            (header[0].toInt() and 0xFF) == 0x1F &&
            (header[1].toInt() and 0xFF) == 0x8B
        return if (isGzip) GZIPInputStream(pushback) else pushback
    }

    suspend fun downloadOpenCellIdBulgariaDataset(
        apiKey: String,
        currentServingCell: LiveCellMeasurement?,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext ImportSummaryResult(
                success = false,
                source = TowerDataSource.OPENCELLID,
                physicalStationsImported = 0,
                cellularSectorsImported = 0,
                message = "Please enter your OpenCelliD API Token in Settings first, or import a local 284.csv.gz / CSV file."
            )
        }

        onProgress("Connecting to OpenCelliD MCC 284 feed...")

        val candidateUrls = listOf(
            "https://opencellid.org/ocid/downloads?token=$cleanKey&type=mcc&file=284.csv.gz",
            "https://download.unwiredlabs.com/ocid/downloads?token=$cleanKey&file=284.csv.gz"
        )
        var lastErrorDetail: String? = null

        for (bulkUrl in candidateUrls) {
            try {
                coroutineContext.ensureActive()
                val request = Request.Builder()
                    .url(bulkUrl)
                    .header("User-Agent", "BGCellWatch-Android/2.0")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    val contentType = response.header("Content-Type")?.lowercase() ?: ""
                    if (response.isSuccessful && response.body != null && !contentType.contains("text/html")) {
                        onProgress("Streaming & parsing OpenCelliD 284.csv.gz into local Room DB...")
                        val decodedStream = openAutoDecompressStream(response.body!!.byteStream())
                        val result = parseAndStoreOpenCellIdCsvStream(
                            inputStream = decodedStream,
                            sourceLabel = "OpenCelliD API (284.csv.gz)",
                            nrGnodebBitLength = nrGnodebBitLength,
                            onProgress = onProgress
                        )
                        if (result.cellularSectorsImported > 0) {
                            return@withContext result
                        }
                        lastErrorDetail = "Feed responded HTTP $code but contained no MCC 284 rows (token or rate limit error)."
                    } else {
                        lastErrorDetail = when (code) {
                            401, 403 -> "HTTP $code (Invalid or unauthorized OpenCelliD API token)."
                            429 -> "HTTP 429 (OpenCelliD daily download limit reached)."
                            else -> "HTTP $code ($contentType)."
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastErrorDetail = e.localizedMessage ?: e.javaClass.simpleName
            }
        }

        if (currentServingCell != null && currentServingCell.cellId != null && currentServingCell.tacOrLac != null) {
            onProgress("Bulk feed unavailable ($lastErrorDetail); querying active serving cell via OpenCelliD API...")
            val singleCellResult = queryAndCacheSingleOpenCellId(cleanKey, currentServingCell)
            if (singleCellResult.success) {
                return@withContext singleCellResult
            }
        }

        return@withContext ImportSummaryResult(
            success = false,
            source = TowerDataSource.OPENCELLID,
            physicalStationsImported = 0,
            cellularSectorsImported = 0,
            message = "OpenCelliD bulk download failed: ${lastErrorDetail ?: "Unknown error"}. Verify your token or download 284.csv.gz from opencellid.org and import via Local File Import."
        )
    }

    suspend fun queryAndCacheSingleOpenCellId(
        apiKey: String,
        servingCell: LiveCellMeasurement
    ): ImportSummaryResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val cellId = servingCell.cellId ?: return@withContext ImportSummaryResult(
            false, TowerDataSource.OPENCELLID, 0, 0, message = "Serving Cell ID is unavailable."
        )
        val lacOrTac = servingCell.tacOrLac ?: return@withContext ImportSummaryResult(
            false, TowerDataSource.OPENCELLID, 0, 0, message = "Serving TAC/LAC is unavailable."
        )
        val mncInt = servingCell.mnc.toIntOrNull() ?: 5
        val radioParam = servingCell.compositeIdentity.rat

        val url = "https://opencellid.org/cell/get?key=$cleanKey&mcc=284&mnc=$mncInt&lac=$lacOrTac&cellid=$cellId&radio=$radioParam&format=json"
        return@withContext try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "BGCellWatch-Android/2.0")
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string() ?: ""
                if (!response.isSuccessful || bodyStr.contains("\"error\"")) {
                    return@use ImportSummaryResult(
                        false,
                        TowerDataSource.OPENCELLID,
                        0,
                        0,
                        message = "OpenCelliD cell lookup returned no match or error for CID $cellId."
                    )
                }

                val json = JSONObject(bodyStr)
                if (!json.has("lat") || !json.has("lon")) {
                    return@use ImportSummaryResult(
                        false,
                        TowerDataSource.OPENCELLID,
                        0,
                        0,
                        message = "Cell not found in OpenCelliD database."
                    )
                }

                val lat = json.getDouble("lat")
                val lon = json.getDouble("lon")
                val range = json.optInt("range", 800)
                val samples = json.optInt("samples", 1)
                val cleanMnc = BulgarianOperator.normalizeMnc(servingCell.mnc, "284")
                val enb = servingCell.derivedEnodebId ?: servingCell.derivedGnodebId
                val stationId = "OCID-284-$cleanMnc-${enb ?: cellId}"
                val compositeKey = "284-$cleanMnc-$radioParam-$lacOrTac-$cellId"

                val cellEntity = CellularIdentityEntity(
                    compositeKey = compositeKey,
                    mcc = "284",
                    mnc = cleanMnc,
                    rat = radioParam,
                    tacOrLac = lacOrTac,
                    cellId = cellId,
                    enbOrGnbId = enb,
                    sectorId = servingCell.sectorId,
                    pci = servingCell.pciOrPscOrBsic,
                    arfcn = servingCell.arfcn,
                    bandLabel = servingCell.frequencyInfo.bandName,
                    latitude = lat,
                    longitude = lon,
                    rangeMeters = range,
                    samplesCount = samples,
                    changeable = 1,
                    sourceCode = TowerDataSource.OPENCELLID.code,
                    confidenceCode = LocationConfidence.CROWDSOURCED_ESTIMATE.code,
                    linkedStationId = stationId,
                    isDemoPreview = false
                )

                val groupedStation = PhysicalStationEntity(
                    stationId = stationId,
                    externalStationCode = enb?.toString(),
                    operatorMcc = "284",
                    operatorMnc = cleanMnc,
                    operatorName = servingCell.operator.displayName,
                    latitude = lat,
                    longitude = lon,
                    address = "OpenCelliD Estimated Sector ($radioParam CID $cellId)",
                    city = null,
                    supportedRats = radioParam,
                    sourceCode = TowerDataSource.OPENCELLID.code,
                    confidenceCode = LocationConfidence.CROWDSOURCED_ESTIMATE.code,
                    technicalInfo = "Samples: $samples • Range: ${range}m",
                    isVerifiedPhysical = false,
                    isDemoPreview = false
                )

                dao.insertPhysicalStation(groupedStation)
                dao.insertCellularIdentity(cellEntity)

                ImportSummaryResult(
                    success = true,
                    source = TowerDataSource.OPENCELLID,
                    physicalStationsImported = 1,
                    cellularSectorsImported = 1,
                    message = "Resolved & cached active cell ($compositeKey) from OpenCelliD into local offline DB."
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ImportSummaryResult(
                false,
                TowerDataSource.OPENCELLID,
                0,
                0,
                message = "Network error querying OpenCelliD: ${e.localizedMessage ?: "Unknown error"}"
            )
        }
    }

    suspend fun importLocalDatasetUri(
        uri: Uri,
        targetSource: TowerDataSource,
        fileNameHint: String?,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult = withContext(Dispatchers.IO) {
        try {
            val rawStream = context.contentResolver.openInputStream(uri)
                ?: return@withContext ImportSummaryResult(
                    false, targetSource, 0, 0, message = "Unable to open selected file stream."
                )

            val inputStream = openAutoDecompressStream(rawStream)

            inputStream.use { stream ->
                val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                reader.mark(4096)
                var firstChar: Char? = null
                var c = reader.read()
                while (c != -1) {
                    val ch = c.toChar()
                    if (!ch.isWhitespace() && ch != '\uFEFF') {
                        firstChar = ch
                        break
                    }
                    c = reader.read()
                }
                reader.reset()

                return@withContext if (firstChar == '{' || firstChar == '[') {
                    parseAndStoreJsonOrGeoJson(
                        reader = reader,
                        targetSource = targetSource,
                        sourceLabel = fileNameHint ?: "Local JSON/GeoJSON Import",
                        nrGnodebBitLength = nrGnodebBitLength,
                        onProgress = onProgress
                    )
                } else {
                    if (targetSource == TowerDataSource.OPENCELLID) {
                        parseAndStoreOpenCellIdCsvReader(
                            reader = reader,
                            sourceLabel = fileNameHint ?: "Local OpenCelliD CSV",
                            nrGnodebBitLength = nrGnodebBitLength,
                            onProgress = onProgress
                        )
                    } else {
                        parseAndStoreOfficialRegisterCsvReader(
                            reader = reader,
                            targetSource = targetSource,
                            sourceLabel = fileNameHint ?: "Local ${targetSource.displayName} CSV",
                            nrGnodebBitLength = nrGnodebBitLength,
                            onProgress = onProgress
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ImportSummaryResult(
                success = false,
                source = targetSource,
                physicalStationsImported = 0,
                cellularSectorsImported = 0,
                message = "Import failed: ${e.localizedMessage ?: "Invalid file format"}"
            )
        }
    }

    suspend fun syncFromCustomEndpointUrl(
        endpointUrl: String,
        targetSource: TowerDataSource,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult = withContext(Dispatchers.IO) {
        val cleanUrl = endpointUrl.trim()
        if (!cleanUrl.startsWith("https://") && !cleanUrl.startsWith("http://")) {
            return@withContext ImportSummaryResult(
                false, targetSource, 0, 0, message = "Please provide a valid HTTP/HTTPS dataset URL."
            )
        }
        return@withContext try {
            onProgress("Downloading dataset from $cleanUrl...")
            val request = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "BGCellWatch-Android/2.0")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful || response.body == null) {
                    return@use ImportSummaryResult(
                        false, targetSource, 0, 0, message = "Endpoint returned HTTP ${response.code}."
                    )
                }
                val stream = openAutoDecompressStream(response.body!!.byteStream())
                val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                reader.mark(4096)
                val firstLine = reader.readLine()?.trim() ?: ""
                reader.reset()

                if (firstLine.startsWith("{") || firstLine.startsWith("[")) {
                    parseAndStoreJsonOrGeoJson(reader, targetSource, cleanUrl, nrGnodebBitLength, onProgress)
                } else if (targetSource == TowerDataSource.OPENCELLID) {
                    parseAndStoreOpenCellIdCsvReader(reader, cleanUrl, nrGnodebBitLength, onProgress)
                } else {
                    parseAndStoreOfficialRegisterCsvReader(reader, targetSource, cleanUrl, nrGnodebBitLength, onProgress)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ImportSummaryResult(
                false, targetSource, 0, 0, message = "Sync error: ${e.localizedMessage ?: "Connection failed"}"
            )
        }
    }

    internal suspend fun parseAndStoreOpenCellIdCsvStream(
        inputStream: InputStream,
        sourceLabel: String,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult {
        val decoded = openAutoDecompressStream(inputStream)
        val reader = BufferedReader(InputStreamReader(decoded, Charsets.UTF_8))
        return parseAndStoreOpenCellIdCsvReader(reader, sourceLabel, nrGnodebBitLength, onProgress)
    }

    internal suspend fun parseAndStoreOpenCellIdCsvReader(
        reader: BufferedReader,
        sourceLabel: String,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult {
        val cellBatch = ArrayList<CellularIdentityEntity>(1000)
        val stationMap = HashMap<String, PhysicalStationEntity>(1000)
        val relationBatch = ArrayList<StationCellRelationEntity>(1000)
        val seenKeys = HashSet<String>(4096)
        val seenStationIds = HashSet<String>(2048)

        var totalCellsImported = 0
        var duplicatesSkipped = 0
        var invalidRowsSkipped = 0

        reader.useLines { lines ->
            for (rawLine in lines) {
                coroutineContext.ensureActive()
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#") || line.lowercase().startsWith("radio,")) continue

                val parts = line.split(",")
                if (parts.size < 8) {
                    invalidRowsSkipped++
                    continue
                }

                val radioRaw = parts[0].trim().uppercase()
                val mcc = parts[1].trim()
                if (mcc != "284") continue

                val mnc = BulgarianOperator.normalizeMnc(parts[2].trim(), mcc)
                val tacOrLac = parts[3].trim().toIntOrNull() ?: 0
                val cellId = parts[4].trim().toLongOrNull() ?: run {
                    invalidRowsSkipped++
                    continue
                }
                val pciOrUnit = parts[5].trim().toIntOrNull()?.takeIf { it >= 0 }
                val lon = parts[6].trim().toDoubleOrNull() ?: run {
                    invalidRowsSkipped++
                    continue
                }
                val lat = parts[7].trim().toDoubleOrNull() ?: run {
                    invalidRowsSkipped++
                    continue
                }

                if (lat !in 41.0..44.5 || lon !in 22.0..29.0) {
                    invalidRowsSkipped++
                    continue
                }

                val range = parts.getOrNull(8)?.trim()?.toIntOrNull() ?: 800
                val samples = parts.getOrNull(9)?.trim()?.toIntOrNull() ?: 1
                val changeable = parts.getOrNull(10)?.trim()?.toIntOrNull() ?: 1

                val normalizedRat = when (radioRaw) {
                    "LTE", "4G" -> "LTE"
                    "NR", "5G" -> "NR"
                    "UMTS", "WCDMA", "3G" -> "UMTS"
                    "GSM", "2G" -> "GSM"
                    else -> radioRaw
                }

                val compositeKey = "284-$mnc-$normalizedRat-$tacOrLac-$cellId"
                if (!seenKeys.add(compositeKey)) {
                    duplicatesSkipped++
                    continue
                }

                val enbOrGnb = when (normalizedRat) {
                    "LTE" -> RfSpectrumCalculator.deriveLteEnodebId(cellId)
                    "NR" -> RfSpectrumCalculator.deriveNrGnodebId(cellId, nrGnodebBitLength)
                    "UMTS" -> cellId shr 16
                    else -> null
                }
                val sectorId = when (normalizedRat) {
                    "LTE" -> RfSpectrumCalculator.deriveLteSectorId(cellId)
                    "NR" -> RfSpectrumCalculator.deriveNrSectorId(cellId, nrGnodebBitLength)
                    "UMTS" -> (cellId and 0xFFFFL).toInt()
                    else -> null
                }

                val groupKey = if (enbOrGnb != null && enbOrGnb > 0) {
                    "OCID-284-$mnc-$normalizedRat-$enbOrGnb"
                } else {
                    "OCID-284-$mnc-$normalizedRat-$tacOrLac-${cellId / 10}"
                }

                val operator = BulgarianOperator.fromMccMnc(mcc, mnc)

                cellBatch.add(
                    CellularIdentityEntity(
                        compositeKey = compositeKey,
                        mcc = "284",
                        mnc = mnc,
                        rat = normalizedRat,
                        tacOrLac = tacOrLac,
                        cellId = cellId,
                        enbOrGnbId = enbOrGnb,
                        sectorId = sectorId,
                        pci = pciOrUnit,
                        arfcn = null,
                        bandLabel = null,
                        latitude = lat,
                        longitude = lon,
                        rangeMeters = range,
                        samplesCount = samples,
                        changeable = changeable,
                        sourceCode = TowerDataSource.OPENCELLID.code,
                        confidenceCode = LocationConfidence.CROWDSOURCED_ESTIMATE.code,
                        linkedStationId = groupKey,
                        isDemoPreview = false
                    )
                )

                if (seenStationIds.add(groupKey)) {
                    stationMap[groupKey] = PhysicalStationEntity(
                        stationId = groupKey,
                        externalStationCode = enbOrGnb?.toString(),
                        operatorMcc = "284",
                        operatorMnc = mnc,
                        operatorName = operator.displayName,
                        latitude = lat,
                        longitude = lon,
                        address = "OpenCelliD Estimated Site ($normalizedRat ${if (enbOrGnb != null) "eNB/gNB $enbOrGnb" else "LAC $tacOrLac"})",
                        city = null,
                        supportedRats = normalizedRat,
                        sourceCode = TowerDataSource.OPENCELLID.code,
                        confidenceCode = LocationConfidence.CROWDSOURCED_ESTIMATE.code,
                        technicalInfo = "Crowdsourced OpenCelliD estimate • Range ±${range}m",
                        isVerifiedPhysical = false,
                        isDemoPreview = false
                    )
                }

                relationBatch.add(
                    StationCellRelationEntity(
                        stationId = groupKey,
                        cellCompositeKey = compositeKey,
                        relationEvidence = "ENB_SECTOR_GROUP",
                        confidenceScore = 0.75f
                    )
                )

                if (cellBatch.size >= 1000) {
                    if (stationMap.isNotEmpty()) dao.insertPhysicalStations(stationMap.values.toList())
                    dao.insertCellularIdentities(cellBatch)
                    dao.insertStationCellRelations(relationBatch)
                    totalCellsImported += cellBatch.size
                    cellBatch.clear()
                    stationMap.clear()
                    relationBatch.clear()
                    onProgress("Imported $totalCellsImported Bulgarian cells...")
                }
            }
        }

        if (cellBatch.isNotEmpty()) {
            if (stationMap.isNotEmpty()) dao.insertPhysicalStations(stationMap.values.toList())
            dao.insertCellularIdentities(cellBatch)
            dao.insertStationCellRelations(relationBatch)
            totalCellsImported += cellBatch.size
        }
        val totalStationsCreated = seenStationIds.size

        dao.upsertDataSourceMetadata(
            DataSourceMetadataEntity(
                sourceCode = TowerDataSource.OPENCELLID.code,
                displayName = "OpenCelliD Bulgaria (MCC 284)",
                recordCount = totalCellsImported,
                lastImportTimestampMillis = System.currentTimeMillis(),
                sourceUrlOrFileName = sourceLabel,
                licenseAttribution = "OpenCelliD.org Project licensed under CC BY-SA 4.0",
                statusNote = "Imported $totalCellsImported cells ($duplicatesSkipped dupes skipped)"
            )
        )

        return ImportSummaryResult(
            success = totalCellsImported > 0,
            source = TowerDataSource.OPENCELLID,
            physicalStationsImported = totalStationsCreated,
            cellularSectorsImported = totalCellsImported,
            duplicatesSkipped = duplicatesSkipped,
            invalidRowsSkipped = invalidRowsSkipped,
            message = if (totalCellsImported > 0) {
                "Imported $totalCellsImported Bulgarian cells across $totalStationsCreated sites ($duplicatesSkipped duplicates skipped)."
            } else {
                "No valid Bulgarian (MCC 284) cell records found in CSV."
            }
        )
    }

    internal suspend fun parseAndStoreOfficialRegisterCsvReader(
        reader: BufferedReader,
        targetSource: TowerDataSource,
        sourceLabel: String,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult {
        val stations = ArrayList<PhysicalStationEntity>()
        val cells = ArrayList<CellularIdentityEntity>()
        val seenStationIds = HashSet<String>()
        var headerMap: Map<String, Int>? = null
        var importedCount = 0
        var totalCellsImported = 0
        var duplicatesSkipped = 0
        var invalidSkipped = 0

        reader.useLines { lines ->
            for (rawLine in lines) {
                coroutineContext.ensureActive()
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue

                val delimiter = if (line.contains(";") && !line.contains(",")) ';' else ','
                val cols = splitCsvLine(line, delimiter)

                if (headerMap == null) {
                    val lowerCols = cols.mapIndexed { idx, name -> name.trim().lowercase() to idx }.toMap()
                    if (lowerCols.keys.any { it.contains("lat") || it.contains("lon") || it.contains("operator") || it.contains("адрес") }) {
                        headerMap = lowerCols
                        continue
                    }
                }

                val h = headerMap
                val lat: Double = findColumnValue(cols, h, listOf("lat", "latitude", "ширина", "y"))?.toDoubleOrNull()
                    ?: cols.mapNotNull { it.toDoubleOrNull() }.firstOrNull { it in 41.0..44.5 }
                    ?: run { invalidSkipped++; continue }
                val lon: Double = findColumnValue(cols, h, listOf("lon", "lng", "longitude", "дължина", "x"))?.toDoubleOrNull()
                    ?: cols.mapNotNull { it.toDoubleOrNull() }.firstOrNull { it in 22.0..29.0 }
                    ?: run { invalidSkipped++; continue }

                if (lat !in 41.0..44.5 || lon !in 22.0..29.0) {
                    invalidSkipped++
                    continue
                }

                val opRaw = findColumnValue(cols, h, listOf("operator", "mnc", "network", "оператор")) ?: ""
                val mncRaw = findColumnValue(cols, h, listOf("mnc", "net"))
                val operator = BulgarianOperator.fromMccMnc("284", mncRaw, opRaw.ifEmpty { line })
                val cleanMnc = if (operator != BulgarianOperator.OTHER) operator.mnc else BulgarianOperator.normalizeMnc(mncRaw ?: "01")

                val stationCode = findColumnValue(cols, h, listOf("station_id", "id", "code", "bts_id", "номер"))
                    ?: "${targetSource.code}-284-$cleanMnc-${importedCount + 1}"
                val stationId = "${targetSource.code}-$stationCode"
                if (!seenStationIds.add(stationId)) {
                    duplicatesSkipped++
                    continue
                }

                val address = findColumnValue(cols, h, listOf("address", "адрес", "location", "street"))
                    ?: "Registered Physical Base Station (${targetSource.displayName})"
                val city = findColumnValue(cols, h, listOf("city", "town", "град", "населено място", "municipality"))
                val rat = findColumnValue(cols, h, listOf("rat", "tech", "technology", "технология")) ?: "LTE,NR"
                val techNotes = findColumnValue(cols, h, listOf("notes", "power", "band", "frequency", "информация"))
                    ?: "Verified physical installation from ${targetSource.displayName}"

                stations.add(
                    PhysicalStationEntity(
                        stationId = stationId,
                        externalStationCode = stationCode,
                        operatorMcc = "284",
                        operatorMnc = cleanMnc,
                        operatorName = operator.displayName,
                        latitude = lat,
                        longitude = lon,
                        address = address,
                        city = city,
                        supportedRats = rat,
                        sourceCode = targetSource.code,
                        confidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
                        technicalInfo = techNotes,
                        isVerifiedPhysical = true,
                        isDemoPreview = false
                    )
                )

                val cellIdVal = findColumnValue(cols, h, listOf("cell_id", "cellid", "cid", "nci", "eci"))?.toLongOrNull()
                if (cellIdVal != null && cellIdVal > 0L) {
                    val tacVal = findColumnValue(cols, h, listOf("tac", "lac", "area"))?.toIntOrNull() ?: 0
                    val primaryRat = rat.split(",", "/").firstOrNull()?.trim()?.uppercase() ?: "LTE"
                    val compKey = "284-$cleanMnc-$primaryRat-$tacVal-$cellIdVal"
                    val azimuth = findColumnValue(cols, h, listOf("azimuth", "azim", "азимут"))?.toFloatOrNull()
                    val beamwidth = findColumnValue(cols, h, listOf("beamwidth", "beam"))?.toFloatOrNull()
                    cells.add(
                        CellularIdentityEntity(
                            compositeKey = compKey,
                            mcc = "284",
                            mnc = cleanMnc,
                            rat = primaryRat,
                            tacOrLac = tacVal,
                            cellId = cellIdVal,
                            enbOrGnbId = when (primaryRat) {
                                "LTE" -> RfSpectrumCalculator.deriveLteEnodebId(cellIdVal)
                                "NR" -> RfSpectrumCalculator.deriveNrGnodebId(cellIdVal, nrGnodebBitLength)
                                "UMTS" -> cellIdVal shr 16
                                else -> null
                            },
                            sectorId = when (primaryRat) {
                                "LTE" -> RfSpectrumCalculator.deriveLteSectorId(cellIdVal)
                                "NR" -> RfSpectrumCalculator.deriveNrSectorId(cellIdVal, nrGnodebBitLength)
                                "UMTS" -> (cellIdVal and 0xFFFFL).toInt()
                                else -> null
                            },
                            pci = findColumnValue(cols, h, listOf("pci", "psc"))?.toIntOrNull(),
                            arfcn = findColumnValue(cols, h, listOf("earfcn", "arfcn", "nrarfcn"))?.toIntOrNull(),
                            bandLabel = findColumnValue(cols, h, listOf("band")),
                            latitude = lat,
                            longitude = lon,
                            rangeMeters = 50,
                            samplesCount = 100,
                            changeable = 0,
                            sourceCode = targetSource.code,
                            confidenceCode = LocationConfidence.VERIFIED_OFFICIAL.code,
                            linkedStationId = stationId,
                            isDemoPreview = false,
                            azimuthDegrees = azimuth,
                            beamwidthDegrees = beamwidth ?: if (azimuth != null) 65f else null,
                            isAzimuthEstimated = false
                        )
                    )
                    totalCellsImported++
                }

                importedCount++
                if (stations.size >= 500) {
                    dao.insertPhysicalStations(stations)
                    if (cells.isNotEmpty()) dao.insertCellularIdentities(cells)
                    stations.clear()
                    cells.clear()
                    onProgress("Imported $importedCount official stations...")
                }
            }
        }

        if (stations.isNotEmpty()) dao.insertPhysicalStations(stations)
        if (cells.isNotEmpty()) dao.insertCellularIdentities(cells)

        dao.upsertDataSourceMetadata(
            DataSourceMetadataEntity(
                sourceCode = targetSource.code,
                displayName = targetSource.displayName,
                recordCount = importedCount,
                lastImportTimestampMillis = System.currentTimeMillis(),
                sourceUrlOrFileName = sourceLabel,
                licenseAttribution = "${targetSource.displayName} Official Public Dataset",
                statusNote = "Imported $importedCount verified stations ($duplicatesSkipped dupes skipped)"
            )
        )

        return ImportSummaryResult(
            success = importedCount > 0,
            source = targetSource,
            physicalStationsImported = importedCount,
            cellularSectorsImported = totalCellsImported,
            duplicatesSkipped = duplicatesSkipped,
            invalidRowsSkipped = invalidSkipped,
            message = if (importedCount > 0) {
                "Imported $importedCount verified physical stations from ${targetSource.displayName}."
            } else {
                "No valid Bulgarian coordinates (41°–44.5°N, 22°–29°E) found in CSV."
            }
        )
    }

    internal suspend fun parseAndStoreJsonOrGeoJson(
        reader: BufferedReader,
        targetSource: TowerDataSource,
        sourceLabel: String,
        nrGnodebBitLength: Int = 24,
        onProgress: (String) -> Unit
    ): ImportSummaryResult {
        val rawText = reader.readText().trim()
        val stations = ArrayList<PhysicalStationEntity>(500)
        val cells = ArrayList<CellularIdentityEntity>(500)
        val relations = ArrayList<StationCellRelationEntity>(500)
        val seenIds = HashSet<String>()
        var totalStationsImported = 0
        var totalCellsImported = 0
        var duplicatesSkipped = 0
        var invalidSkipped = 0

        val itemsArray: JSONArray = if (rawText.startsWith("[")) {
            JSONArray(rawText)
        } else {
            val root = JSONObject(rawText)
            when {
                root.has("features") -> root.getJSONArray("features")
                root.has("stations") -> root.getJSONArray("stations")
                root.has("cells") -> root.getJSONArray("cells")
                root.has("data") -> root.getJSONArray("data")
                else -> JSONArray().put(root)
            }
        }

        onProgress("Parsing ${itemsArray.length()} JSON/GeoJSON records...")

        for (i in 0 until itemsArray.length()) {
            coroutineContext.ensureActive()
            val item = itemsArray.optJSONObject(i) ?: continue
            val props = item.optJSONObject("properties") ?: item
            val geom = item.optJSONObject("geometry")

            var lat: Double? = null
            var lon: Double? = null

            if (geom != null && geom.optString("type").equals("Point", ignoreCase = true)) {
                val coords = geom.optJSONArray("coordinates")
                if (coords != null && coords.length() >= 2) {
                    lon = coords.optDouble(0)
                    lat = coords.optDouble(1)
                }
            }
            if (lat == null || lat.isNaN()) {
                lat = props.optDouble("latitude", props.optDouble("lat", Double.NaN))
            }
            if (lon == null || lon.isNaN()) {
                lon = props.optDouble("longitude", props.optDouble("lon", props.optDouble("lng", Double.NaN)))
            }
            if (lat.isNaN() || lon.isNaN()) {
                invalidSkipped++
                continue
            }
            if (lat !in 41.0..44.5 || lon !in 22.0..29.0) {
                invalidSkipped++
                continue
            }

            val opStr = props.optString("operator", props.optString("operatorName", ""))
            val mncStr = props.optString("mnc", props.optString("net", ""))
            val operator = BulgarianOperator.fromMccMnc("284", mncStr, opStr)
            val cleanMnc = if (operator != BulgarianOperator.OTHER) operator.mnc else BulgarianOperator.normalizeMnc(mncStr.ifEmpty { "05" })

            val rawStationCode = props.optString("stationId", props.optString("id", props.optString("code", "${i + 1}")))
            val stationId = "${targetSource.code}-$rawStationCode"
            if (!seenIds.add(stationId)) {
                duplicatesSkipped++
                continue
            }

            val address = props.optString("address", props.optString("location", "Base Station $rawStationCode"))
            val city = props.optString("city", props.optString("municipality", "")).takeIf { it.isNotBlank() }
            val rat = props.optString("rat", props.optString("technology", "LTE")).uppercase()
            val isOfficial = targetSource.isOfficialPhysical
            val confidence = if (isOfficial) LocationConfidence.VERIFIED_OFFICIAL else LocationConfidence.CROWDSOURCED_ESTIMATE

            stations.add(
                PhysicalStationEntity(
                    stationId = stationId,
                    externalStationCode = rawStationCode,
                    operatorMcc = "284",
                    operatorMnc = cleanMnc,
                    operatorName = operator.displayName,
                    latitude = lat,
                    longitude = lon,
                    address = address,
                    city = city,
                    supportedRats = rat,
                    sourceCode = targetSource.code,
                    confidenceCode = confidence.code,
                    technicalInfo = props.optString("technicalInfo", props.optString("notes", "Imported from $sourceLabel")),
                    isVerifiedPhysical = isOfficial,
                    isDemoPreview = false
                )
            )

            val cellIdVal = props.optLong("cellId", props.optLong("cid", props.optLong("nci", -1L)))
            if (cellIdVal > 0L) {
                val tacVal = props.optInt("tac", props.optInt("lac", props.optInt("area", 0)))
                val primaryRat = rat.split(",", "/").firstOrNull()?.trim()?.uppercase() ?: "LTE"
                val compKey = "284-$cleanMnc-$primaryRat-$tacVal-$cellIdVal"
                val enb = when (primaryRat) {
                    "LTE" -> RfSpectrumCalculator.deriveLteEnodebId(cellIdVal)
                    "NR" -> RfSpectrumCalculator.deriveNrGnodebId(cellIdVal, nrGnodebBitLength)
                    "UMTS" -> cellIdVal shr 16
                    else -> null
                }
                val sec = when (primaryRat) {
                    "LTE" -> RfSpectrumCalculator.deriveLteSectorId(cellIdVal)
                    "NR" -> RfSpectrumCalculator.deriveNrSectorId(cellIdVal, nrGnodebBitLength)
                    "UMTS" -> (cellIdVal and 0xFFFFL).toInt()
                    else -> null
                }
                val az = props.optDouble("azimuth", Double.NaN).takeIf { !it.isNaN() }?.toFloat()
                val bw = props.optDouble("beamwidth", Double.NaN).takeIf { !it.isNaN() }?.toFloat()

                cells.add(
                    CellularIdentityEntity(
                        compositeKey = compKey,
                        mcc = "284",
                        mnc = cleanMnc,
                        rat = primaryRat,
                        tacOrLac = tacVal,
                        cellId = cellIdVal,
                        enbOrGnbId = enb,
                        sectorId = sec,
                        pci = props.optInt("pci", -1).takeIf { it >= 0 },
                        arfcn = props.optInt("earfcn", props.optInt("arfcn", -1)).takeIf { it >= 0 },
                        bandLabel = props.optString("band", "").takeIf { it.isNotBlank() },
                        latitude = lat,
                        longitude = lon,
                        rangeMeters = props.optInt("range", if (isOfficial) 50 else 600),
                        samplesCount = props.optInt("samples", 10),
                        changeable = if (isOfficial) 0 else 1,
                        sourceCode = targetSource.code,
                        confidenceCode = confidence.code,
                        linkedStationId = stationId,
                        isDemoPreview = false,
                        azimuthDegrees = az,
                        beamwidthDegrees = bw ?: if (az != null) 65f else null,
                        isAzimuthEstimated = false
                    )
                )
                relations.add(
                    StationCellRelationEntity(
                        stationId = stationId,
                        cellCompositeKey = compKey,
                        relationEvidence = "EXACT_STATION_CODE",
                        confidenceScore = if (isOfficial) 1.0f else 0.8f
                    )
                )
            }

            if (stations.size >= 500) {
                dao.insertPhysicalStations(stations)
                if (cells.isNotEmpty()) dao.insertCellularIdentities(cells)
                if (relations.isNotEmpty()) dao.insertStationCellRelations(relations)
                totalStationsImported += stations.size
                totalCellsImported += cells.size
                stations.clear()
                cells.clear()
                relations.clear()
                onProgress("Imported $totalStationsImported JSON/GeoJSON stations...")
            }
        }

        if (stations.isNotEmpty()) {
            dao.insertPhysicalStations(stations)
            totalStationsImported += stations.size
        }
        if (cells.isNotEmpty()) {
            dao.insertCellularIdentities(cells)
            totalCellsImported += cells.size
        }
        if (relations.isNotEmpty()) dao.insertStationCellRelations(relations)

        dao.upsertDataSourceMetadata(
            DataSourceMetadataEntity(
                sourceCode = targetSource.code,
                displayName = targetSource.displayName,
                recordCount = maxOf(totalStationsImported, totalCellsImported),
                lastImportTimestampMillis = System.currentTimeMillis(),
                sourceUrlOrFileName = sourceLabel,
                licenseAttribution = "${targetSource.displayName} Import",
                statusNote = "Imported $totalStationsImported stations and $totalCellsImported cells ($duplicatesSkipped dupes skipped)"
            )
        )

        return ImportSummaryResult(
            success = totalStationsImported > 0 || totalCellsImported > 0,
            source = targetSource,
            physicalStationsImported = totalStationsImported,
            cellularSectorsImported = totalCellsImported,
            duplicatesSkipped = duplicatesSkipped,
            invalidRowsSkipped = invalidSkipped,
            message = "Imported $totalStationsImported physical stations and $totalCellsImported cellular identities from JSON/GeoJSON."
        )
    }

    /**
     * Strictly DEBUG-only Sandbox Preview reference stations.
     * In release builds, always deletes any demo preview rows and exits immediately.
     */
    suspend fun syncDemoPreviewReferenceState(enabled: Boolean) = withContext(Dispatchers.IO) {
        dao.deleteDemoPhysicalStations()
        dao.deleteDemoCellularIdentities()

        if (!BuildConfig.DEBUG || !enabled) {
            return@withContext
        }

        data class DemoTowerSeed(
            val id: String,
            val mnc: String,
            val city: String,
            val areaName: String,
            val lat: Double,
            val lon: Double,
            val tac: Int,
            val enb: Long,
            val earfcn: Int,
            val band: String,
            val pciBase: Int
        )

        val seeds = listOf(
            DemoTowerSeed("DEMO-SOF-YET-1", "05", "Sofia", "[DEBUG PREVIEW] Sofia Tech Park Site", 42.6658, 23.3738, 1201, 200105L, 1600, "B3 (1800 MHz)", 144),
            DemoTowerSeed("DEMO-SOF-A1-1", "01", "Sofia", "[DEBUG PREVIEW] NDK Center Site", 42.6853, 23.3190, 1101, 100210L, 3050, "B7 (2600 MHz)", 72),
            DemoTowerSeed("DEMO-SOF-VIV-1", "03", "Sofia", "[DEBUG PREVIEW] Tsarigradsko Shose Site", 42.6512, 23.3910, 1301, 300140L, 1600, "B3 (1800 MHz)", 210),
            DemoTowerSeed("DEMO-PLD-YET-1", "05", "Plovdiv", "[DEBUG PREVIEW] Plovdiv Central Site", 42.1440, 24.7495, 2201, 204010L, 1600, "B3 (1800 MHz)", 180),
            DemoTowerSeed("DEMO-PLD-A1-1", "01", "Plovdiv", "[DEBUG PREVIEW] Trakia District Site", 42.1325, 24.7890, 2101, 104112L, 3050, "B7 (2600 MHz)", 95),
            DemoTowerSeed("DEMO-VAR-VIV-1", "03", "Varna", "[DEBUG PREVIEW] Varna Port Area Site", 43.2045, 27.9150, 3301, 308050L, 1600, "B3 (1800 MHz)", 240),
            DemoTowerSeed("DEMO-VAR-YET-1", "05", "Varna", "[DEBUG PREVIEW] Sea Garden Site", 43.2110, 27.9320, 3201, 208120L, 1600, "B3 (1800 MHz)", 118),
            DemoTowerSeed("DEMO-BUR-A1-1", "01", "Burgas", "[DEBUG PREVIEW] Burgas Center Site", 42.4975, 27.4700, 4101, 109200L, 3050, "B7 (2600 MHz)", 64)
        )

        val stations = ArrayList<PhysicalStationEntity>()
        val cells = ArrayList<CellularIdentityEntity>()
        val relations = ArrayList<StationCellRelationEntity>()

        for (seed in seeds) {
            val op = BulgarianOperator.fromMccMnc("284", seed.mnc)
            stations.add(
                PhysicalStationEntity(
                    stationId = seed.id,
                    externalStationCode = seed.enb.toString(),
                    operatorMcc = "284",
                    operatorMnc = seed.mnc,
                    operatorName = op.displayName,
                    latitude = seed.lat,
                    longitude = seed.lon,
                    address = seed.areaName,
                    city = seed.city,
                    supportedRats = "LTE,NR",
                    sourceCode = TowerDataSource.PREVIEW_SANDBOX.code,
                    confidenceCode = LocationConfidence.CROWDSOURCED_ESTIMATE.code,
                    technicalInfo = "DEBUG PREVIEW ONLY • Not a live official CRC/NCPHA register entry.",
                    isVerifiedPhysical = false,
                    isDemoPreview = true
                )
            )
            // Only populate sectors with explicit azimuths for debug visualization
            val sectorAzimuths = listOf(11 to 30f, 12 to 150f, 13 to 270f)
            for ((idx, pair) in sectorAzimuths.withIndex()) {
                val (sec, az) = pair
                val eci = (seed.enb shl 8) or sec.toLong()
                val compKey = "284-${seed.mnc}-LTE-${seed.tac}-$eci"
                cells.add(
                    CellularIdentityEntity(
                        compositeKey = compKey,
                        mcc = "284",
                        mnc = seed.mnc,
                        rat = "LTE",
                        tacOrLac = seed.tac,
                        cellId = eci,
                        enbOrGnbId = seed.enb,
                        sectorId = sec,
                        pci = seed.pciBase + idx,
                        arfcn = seed.earfcn,
                        bandLabel = seed.band,
                        latitude = seed.lat,
                        longitude = seed.lon,
                        rangeMeters = 450,
                        samplesCount = 12,
                        changeable = 1,
                        sourceCode = TowerDataSource.PREVIEW_SANDBOX.code,
                        confidenceCode = LocationConfidence.CROWDSOURCED_ESTIMATE.code,
                        linkedStationId = seed.id,
                        isDemoPreview = true,
                        azimuthDegrees = az,
                        beamwidthDegrees = 65f,
                        isAzimuthEstimated = true
                    )
                )
                relations.add(
                    StationCellRelationEntity(
                        stationId = seed.id,
                        cellCompositeKey = compKey,
                        relationEvidence = "DEBUG_PREVIEW_SEED",
                        confidenceScore = 0.5f
                    )
                )
            }
        }

        dao.insertPhysicalStations(stations)
        dao.insertCellularIdentities(cells)
        dao.insertStationCellRelations(relations)
    }

    private fun findColumnValue(cols: List<String>, headerMap: Map<String, Int>?, candidates: List<String>): String? {
        if (headerMap == null) return null
        // 1. Exact header name match first (prevents e.g. "operator" matching "rat" or "station_id" matching "id")
        for (candidate in candidates) {
            val exactIdx = headerMap.entries.firstOrNull { it.key.equals(candidate, ignoreCase = true) }?.value
            if (exactIdx != null && exactIdx in cols.indices) {
                val v = cols[exactIdx].trim().trim('"')
                if (v.isNotEmpty()) return v
            }
        }
        // 2. Substring fallback only for specific header tokens (>= 4 chars)
        for (candidate in candidates) {
            if (candidate.length < 4) continue
            val idx = headerMap.entries.firstOrNull { it.key.contains(candidate, ignoreCase = true) }?.value
            if (idx != null && idx in cols.indices) {
                val v = cols[idx].trim().trim('"')
                if (v.isNotEmpty()) return v
            }
        }
        return null
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val result = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == delimiter && !inQuotes -> {
                    result.add(sb.toString())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
        }
        result.add(sb.toString())
        return result
    }
}
