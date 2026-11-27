package com.example.network

import android.content.Context
import com.example.data.local.CellWatchDao
import com.example.data.local.SpeedTestResultEntity
import com.example.model.ActiveNetworkTransport
import com.example.model.CellularSnapshot
import com.example.model.ResolvedTowerMatch
import com.example.model.UserGpsState
import com.example.telephony.ConnectivityAndSimHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

enum class SpeedTestPhase(val label: String) {
    IDLE("Ready"),
    CHECKING_NETWORK("Verifying network transport..."),
    PING("Measuring latency & jitter..."),
    DOWNLOAD("Measuring download throughput..."),
    UPLOAD("Measuring upload throughput..."),
    COMPLETED("Completed"),
    CANCELLED("Cancelled"),
    FAILED("Failed")
}

data class SpeedTestUiState(
    val isRunning: Boolean = false,
    val phase: SpeedTestPhase = SpeedTestPhase.IDLE,
    val progressFraction: Float = 0f,
    val activeTransport: ActiveNetworkTransport = ActiveNetworkTransport.NONE,
    val isCellularVerified: Boolean = false,
    val liveLatencyMs: Double? = null,
    val liveJitterMs: Double? = null,
    val liveDownloadMbps: Double? = null,
    val liveUploadMbps: Double? = null,
    val warningMessage: String? = null,
    val lastResult: SpeedTestResultEntity? = null
)

/**
 * Manual, cancellable Network Speed Test Manager integrated into Analytics (Section 14).
 *
 * Strictly obeys:
 * - Manual user trigger only (never automatic/background).
 * - Verifies active network transport via ConnectivityManager (Cellular vs Wi-Fi) so Wi-Fi speeds
 *   are NEVER attributed to a cellular base station.
 * - Detects and flags if serving cell changes mid-test.
 * - Configurable server endpoint (defaults to Cloudflare's public speed test endpoints).
 */
class SpeedTestManager(
    private val context: Context,
    private val dao: CellWatchDao
) {
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    private val _uiState = MutableStateFlow(SpeedTestUiState())
    val uiState: StateFlow<SpeedTestUiState> = _uiState.asStateFlow()

    private val activeCall = AtomicReference<Call?>(null)
    private val userCancelled = AtomicBoolean(false)

    fun cancelActiveTest() {
        userCancelled.set(true)
        activeCall.getAndSet(null)?.cancel()
    }

    suspend fun runManualSpeedTest(
        serverBaseUrl: String,
        sessionId: Long?,
        currentSnapshotProvider: () -> CellularSnapshot?,
        currentTowerProvider: () -> ResolvedTowerMatch?,
        currentGpsProvider: () -> UserGpsState?
    ): SpeedTestResultEntity? = withContext(Dispatchers.IO) {
        userCancelled.set(false)
        val cleanBase = serverBaseUrl.trim().trimEnd('/')
        if (!cleanBase.startsWith("https://") && !cleanBase.startsWith("http://")) {
            _uiState.value = SpeedTestUiState(
                isRunning = false,
                phase = SpeedTestPhase.FAILED,
                warningMessage = "Invalid speed test server URL. Configure a valid HTTPS endpoint in Settings."
            )
            return@withContext null
        }

        val initialNet = ConnectivityAndSimHelper.getCurrentInternetState(context)
        if (!initialNet.isInternetAvailable || initialNet.activeTransport == ActiveNetworkTransport.NONE) {
            _uiState.value = SpeedTestUiState(
                isRunning = false,
                phase = SpeedTestPhase.FAILED,
                activeTransport = ActiveNetworkTransport.NONE,
                warningMessage = "No active internet connectivity detected."
            )
            return@withContext null
        }

        val startSnapshot = currentSnapshotProvider()
        val startTower = currentTowerProvider()
        val startGps = currentGpsProvider()
        val startCell = startSnapshot?.primaryServingCell
        val startCellKey = startCell?.compositeIdentity?.takeIf { it.isValid }?.toCompositeKey()
        val isCellularStart = initialNet.activeTransport == ActiveNetworkTransport.CELLULAR

        val transportNotice = if (!isCellularStart) {
            "Active transport is ${initialNet.activeTransport.label}. Result will be recorded as non-cellular and NOT attributed to a cellular tower."
        } else {
            null
        }

        _uiState.value = SpeedTestUiState(
            isRunning = true,
            phase = SpeedTestPhase.PING,
            progressFraction = 0.08f,
            activeTransport = initialNet.activeTransport,
            isCellularVerified = isCellularStart,
            warningMessage = transportNotice
        )

        var avgLatencyMs: Double? = null
        var jitterMs: Double? = null
        var packetLossPct: Double? = null
        var downloadMbps: Double? = null
        var uploadMbps: Double? = null

        try {
            // --- Phase 1: Latency & Jitter (5 probes) ---
            val probeUrl = if (cleanBase.contains("speed.cloudflare.com")) {
                "$cleanBase/__down?bytes=0"
            } else {
                cleanBase
            }
            val rttSamples = mutableListOf<Double>()
            val probeCount = 5
            var failedProbes = 0

            for (i in 0 until probeCount) {
                coroutineContext.ensureActive()
                if (userCancelled.get()) throw CancellationException("Cancelled by user")
                val req = Request.Builder()
                    .url("$probeUrl${if (probeUrl.contains("?")) "&" else "?"}t=${System.nanoTime()}")
                    .header("Cache-Control", "no-store")
                    .header("User-Agent", "BGCellWatch-SpeedTest/2.0")
                    .get()
                    .build()
                val t0 = System.nanoTime()
                val call = client.newCall(req)
                activeCall.set(call)
                try {
                    call.execute().use { resp ->
                        resp.body?.bytes()
                        if (resp.isSuccessful) {
                            val rttMs = (System.nanoTime() - t0) / 1_000_000.0
                            rttSamples.add(rttMs)
                        } else {
                            failedProbes++
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (userCancelled.get() || call.isCanceled()) throw CancellationException("Cancelled by user")
                    failedProbes++
                } finally {
                    activeCall.compareAndSet(call, null)
                }
                val currentAvg = rttSamples.takeIf { it.isNotEmpty() }?.average()
                val currentJitter = computeJitter(rttSamples)
                _uiState.value = _uiState.value.copy(
                    progressFraction = 0.10f + (i + 1) * 0.04f,
                    liveLatencyMs = currentAvg,
                    liveJitterMs = currentJitter
                )
            }

            avgLatencyMs = rttSamples.takeIf { it.isNotEmpty() }?.average()
            jitterMs = computeJitter(rttSamples)
            packetLossPct = (failedProbes.toDouble() / probeCount.toDouble()) * 100.0

            // --- Phase 2: Download Throughput (up to 10 MB or 6.5s) ---
            coroutineContext.ensureActive()
            _uiState.value = _uiState.value.copy(
                phase = SpeedTestPhase.DOWNLOAD,
                progressFraction = 0.32f
            )

            val downloadUrl = if (cleanBase.contains("speed.cloudflare.com")) {
                "$cleanBase/__down?bytes=10000000"
            } else {
                cleanBase
            }
            val dlReq = Request.Builder()
                .url(downloadUrl)
                .header("Cache-Control", "no-store")
                .header("User-Agent", "BGCellWatch-SpeedTest/2.0")
                .get()
                .build()

            val dlStartNs = System.nanoTime()
            var dlBytes = 0L
            val maxDlDurationNs = 6_500_000_000L

            val dlCall = client.newCall(dlReq)
            activeCall.set(dlCall)
            try {
                dlCall.execute().use { resp ->
                    if (!resp.isSuccessful || resp.body == null) {
                        throw IllegalStateException("Download endpoint returned HTTP ${resp.code}")
                    }
                    val source = resp.body!!.byteStream()
                    val buf = ByteArray(32 * 1024)
                    var lastUiEmitNs = dlStartNs
                    while (true) {
                        coroutineContext.ensureActive()
                        if (userCancelled.get() || dlCall.isCanceled()) throw CancellationException("Cancelled by user")
                        val read = source.read(buf)
                        if (read == -1) break
                        dlBytes += read
                        val nowNs = System.nanoTime()
                        val elapsedNs = nowNs - dlStartNs
                        if (nowNs - lastUiEmitNs >= 250_000_000L && elapsedNs > 100_000_000L) {
                            val mbps = (dlBytes * 8.0) / (elapsedNs / 1_000_000_000.0) / 1_000_000.0
                            val frac = 0.32f + 0.33f * (elapsedNs.toFloat() / maxDlDurationNs.toFloat()).coerceIn(0f, 1f)
                            _uiState.value = _uiState.value.copy(
                                progressFraction = frac,
                                liveDownloadMbps = mbps
                            )
                            lastUiEmitNs = nowNs
                        }
                        if (elapsedNs >= maxDlDurationNs) {
                            dlCall.cancel()
                            break
                        }
                    }
                }
            } catch (e: IOException) {
                if (userCancelled.get()) throw CancellationException("Cancelled by user")
                // Ignore deliberate socket abort when maxDlDurationNs was reached
                if ((System.nanoTime() - dlStartNs) < maxDlDurationNs) throw e
            } finally {
                activeCall.compareAndSet(dlCall, null)
            }
            val dlTotalSec = (System.nanoTime() - dlStartNs) / 1_000_000_000.0
            if (dlBytes > 0L && dlTotalSec > 0.05) {
                downloadMbps = (dlBytes * 8.0) / dlTotalSec / 1_000_000.0
            }

            // --- Phase 3: Upload Throughput (2.5 MB payload, max 5.5s) ---
            coroutineContext.ensureActive()
            if (userCancelled.get()) throw CancellationException("Cancelled by user")
            _uiState.value = _uiState.value.copy(
                phase = SpeedTestPhase.UPLOAD,
                progressFraction = 0.68f,
                liveDownloadMbps = downloadMbps
            )

            val uploadUrl = if (cleanBase.contains("speed.cloudflare.com")) {
                "$cleanBase/__up"
            } else {
                cleanBase
            }
            val totalUploadTargetBytes = 2_500_000L
            val ulStartNs = System.nanoTime()
            var ulBytesSent = 0L

            val uploadBody = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = totalUploadTargetBytes
                override fun writeTo(sink: BufferedSink) {
                    val chunk = ByteArray(32 * 1024) { 0x5A }
                    var remaining = totalUploadTargetBytes
                    var lastEmit = System.nanoTime()
                    while (remaining > 0L) {
                        if (userCancelled.get() || Thread.currentThread().isInterrupted) {
                            throw IOException("Upload cancelled by user")
                        }
                        val toWrite = minOf(chunk.size.toLong(), remaining).toInt()
                        sink.write(chunk, 0, toWrite)
                        ulBytesSent += toWrite
                        remaining -= toWrite
                        val nowNs = System.nanoTime()
                        val elapsedNs = nowNs - ulStartNs
                        if (nowNs - lastEmit >= 250_000_000L && elapsedNs > 100_000_000L) {
                            val mbps = (ulBytesSent * 8.0) / (elapsedNs / 1_000_000_000.0) / 1_000_000.0
                            val frac = 0.68f + 0.28f * (ulBytesSent.toFloat() / totalUploadTargetBytes.toFloat()).coerceIn(0f, 1f)
                            _uiState.value = _uiState.value.copy(
                                progressFraction = frac,
                                liveUploadMbps = mbps
                            )
                            lastEmit = nowNs
                        }
                    }
                    sink.flush()
                }
            }

            val ulReq = Request.Builder()
                .url(uploadUrl)
                .header("Cache-Control", "no-store")
                .header("User-Agent", "BGCellWatch-SpeedTest/2.0")
                .post(uploadBody)
                .build()

            val ulCall = client.newCall(ulReq)
            activeCall.set(ulCall)
            try {
                ulCall.execute().use { resp ->
                    resp.body?.close()
                    val ulTotalSec = (System.nanoTime() - ulStartNs) / 1_000_000_000.0
                    if (resp.isSuccessful && ulBytesSent > 0L && ulTotalSec > 0.05) {
                        uploadMbps = (ulBytesSent * 8.0) / ulTotalSec / 1_000_000.0
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (userCancelled.get() || ulCall.isCanceled()) throw CancellationException("Cancelled by user")
                // Keep uploadMbps as null if endpoint rejects POST
            } finally {
                activeCall.compareAndSet(ulCall, null)
            }

            // Re-verify transport & serving cell at completion
            val endNet = ConnectivityAndSimHelper.getCurrentInternetState(context)
            val endSnapshot = currentSnapshotProvider()
            val endCellKey = endSnapshot?.primaryServingCell?.compositeIdentity?.takeIf { it.isValid }?.toCompositeKey()
            val verifiedCellular = isCellularStart && endNet.activeTransport == ActiveNetworkTransport.CELLULAR
            val changedDuringTest = startCellKey != null && endCellKey != null && startCellKey != endCellKey

            val entity = SpeedTestResultEntity(
                sessionId = sessionId,
                timestampMillis = System.currentTimeMillis(),
                serverUrl = cleanBase,
                activeTransport = if (verifiedCellular) ActiveNetworkTransport.CELLULAR.name else endNet.activeTransport.name,
                isCellularVerified = verifiedCellular,
                downloadMbps = downloadMbps,
                uploadMbps = uploadMbps,
                latencyMs = avgLatencyMs,
                jitterMs = jitterMs,
                packetLossPercent = packetLossPct,
                subscriptionId = startSnapshot?.subscriptionId ?: -1,
                operatorMcc = if (verifiedCellular) startCell?.mcc else null,
                operatorMnc = if (verifiedCellular) startCell?.mnc else null,
                operatorName = if (verifiedCellular) startCell?.operatorName else endNet.activeTransport.label,
                networkTechnology = if (verifiedCellular) startSnapshot?.effectiveTechnology?.label else endNet.activeTransport.label,
                compositeCellKey = if (verifiedCellular) startCellKey else null,
                stationId = if (verifiedCellular) startTower?.stationId else null,
                bandLabel = if (verifiedCellular) startCell?.frequencyInfo?.bandName else null,
                signalDbm = if (verifiedCellular) startCell?.signalDbm else null,
                rsrq = if (verifiedCellular) startCell?.rsrq else null,
                sinr = if (verifiedCellular) startCell?.sinr else null,
                latitude = startGps?.latitude,
                longitude = startGps?.longitude,
                cellChangedDuringTest = changedDuringTest,
                endCompositeCellKey = if (verifiedCellular) endCellKey else null
            )

            val insertedId = dao.insertSpeedTestResult(entity)
            val saved = entity.copy(testId = insertedId)

            val finalWarning = buildString {
                if (!verifiedCellular) {
                    append("Measured over ${endNet.activeTransport.label} (not attributed to a cellular tower). ")
                }
                if (changedDuringTest) {
                    append("Serving cell changed during the speed test.")
                }
            }.takeIf { it.isNotBlank() }

            _uiState.value = SpeedTestUiState(
                isRunning = false,
                phase = SpeedTestPhase.COMPLETED,
                progressFraction = 1f,
                activeTransport = endNet.activeTransport,
                isCellularVerified = verifiedCellular,
                liveLatencyMs = avgLatencyMs,
                liveJitterMs = jitterMs,
                liveDownloadMbps = downloadMbps,
                liveUploadMbps = uploadMbps,
                warningMessage = finalWarning,
                lastResult = saved
            )
            saved
        } catch (e: CancellationException) {
            activeCall.getAndSet(null)?.cancel()
            _uiState.value = _uiState.value.copy(
                isRunning = false,
                phase = SpeedTestPhase.CANCELLED,
                warningMessage = "Speed test cancelled by user."
            )
            null
        } catch (e: Throwable) {
            activeCall.getAndSet(null)?.cancel()
            _uiState.value = _uiState.value.copy(
                isRunning = false,
                phase = SpeedTestPhase.FAILED,
                warningMessage = "Speed test failed: ${e.localizedMessage ?: "Network error"}"
            )
            null
        } finally {
            activeCall.set(null)
        }
    }

    private fun computeJitter(samples: List<Double>): Double? {
        if (samples.size < 2) return null
        var diffSum = 0.0
        for (i in 1 until samples.size) {
            diffSum += abs(samples[i] - samples[i - 1])
        }
        return diffSum / (samples.size - 1)
    }
}
