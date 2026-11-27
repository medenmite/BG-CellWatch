package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.data.local.CellWatchDatabase
import com.example.data.preferences.AppPreferencesRepository
import com.example.export.ConnectionHistoryManager
import com.example.location.GpsLocationManager
import com.example.model.CellularSnapshot
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.SignalGraphPoint
import com.example.model.UserGpsState
import com.example.resolution.TowerEstimationEngine
import com.example.resolution.TowerResolutionEngine
import com.example.telephony.TelephonyMonitorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class BackgroundServiceTelemetryState(
    val isRunning: Boolean = false,
    val activeSessionId: Long? = null,
    val startedAtMillis: Long? = null,
    val handoversCapturedCount: Int = 0,
    val signalUpdatesCount: Int = 0,
    val latestSnapshot: CellularSnapshot? = null,
    val secondarySimSnapshot: CellularSnapshot? = null,
    val latestResolvedTower: ResolvedTowerMatch? = null,
    val latestSecondaryNrTower: ResolvedTowerMatch? = null,
    val latestGps: UserGpsState? = null,
    val signalGraphHistory: List<SignalGraphPoint> = emptyList()
)

/**
 * Android 16-compliant Location Foreground Service using TelephonyManager and TelephonyCallback
 * to capture real-time cell signal info (2G/3G/4G/5G NSA/5G SA), optional GPS routes,
 * monitoring sessions, and opt-in handover alerts while the application is in the background.
 *
 * Phase 2 audit fix: Guards `collectionJob` against duplicate coroutines when `onStartCommand`
 * is invoked repeatedly.
 */
class CellWatchForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var telephonyManager: TelephonyMonitorManager
    private lateinit var gpsManager: GpsLocationManager
    private lateinit var prefsRepository: AppPreferencesRepository
    private lateinit var resolutionEngine: TowerResolutionEngine
    private lateinit var historyManager: ConnectionHistoryManager
    private lateinit var handoverNotificationManager: HandoverNotificationManager

    private var collectionJob: Job? = null
    private var serviceStartTimestamp: Long = 0L
    private var sessionHandoversCount: Int = 0
    private var sessionSignalUpdatesCount: Int = 0
    private var lastGpsIntervalSeconds: Int = -1
    private var lastProcessedSnapshotTs: Long = -1L
    private var lastNotificationPostMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val db = CellWatchDatabase.getInstance(applicationContext)
        val dao = db.cellWatchDao()
        val estimationEngine = TowerEstimationEngine(dao)

        telephonyManager = TelephonyMonitorManager(applicationContext)
        gpsManager = GpsLocationManager(applicationContext)
        prefsRepository = AppPreferencesRepository(applicationContext)
        resolutionEngine = TowerResolutionEngine(dao, estimationEngine)
        historyManager = ConnectionHistoryManager(dao)
        handoverNotificationManager = HandoverNotificationManager(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_MONITORING -> {
                stopMonitoringService()
                return START_NOT_STICKY
            }
            ACTION_FORCE_POLL_NOW -> {
                if (_liveServiceState.value.isRunning) {
                    telephonyManager.triggerCellInfoRefreshIfPermitted(forceModemRequest = true)
                    return START_STICKY
                }
            }
        }

        val hasLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

        if (!hasLocation) {
            // Satisfy Android 12+/16 foreground-service start contract cleanly before self-stopping if launched via startForegroundService
            if (intent?.action == ACTION_START_MONITORING) {
                runCatching {
                    val notice = buildMonitoringNotification(
                        title = "BG CellWatch • Permission Required",
                        shortBody = "Location permission is required for background cellular monitoring.",
                        expandedBody = "Grant Location permission in BG CellWatch Settings to resume background monitoring."
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(NOTIFICATION_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    } else {
                        startForeground(NOTIFICATION_ID, notice)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (serviceStartTimestamp == 0L) {
            serviceStartTimestamp = System.currentTimeMillis()
        }

        val initialNotification = buildMonitoringNotification(
            title = "BG CellWatch • Active Background Monitor",
            shortBody = "Capturing real-time 2G/3G/4G/5G cell signal & state updates...",
            expandedBody = "Listening to TelephonyManager & TelephonyCallback (CellInfo, SignalStrengths, ServiceState, DisplayInfo) in background."
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    initialNotification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, initialNotification)
            }
        } catch (_: Throwable) {
            stopSelf()
            return START_NOT_STICKY
        }

        startBackgroundCollectionIfNotActive()
        return START_STICKY
    }

    private fun startBackgroundCollectionIfNotActive() {
        // Audit fix: prevent duplicate collectors if onStartCommand fires more than once
        if (collectionJob?.isActive == true) return

        _liveServiceState.value = _liveServiceState.value.copy(
            isRunning = true,
            startedAtMillis = serviceStartTimestamp
        )

        collectionJob = serviceScope.launch {
            historyManager.recoverInterruptedSessionsOnStartup()
            prefsRepository.setBackgroundServiceActive(true)
            val currentPrefs = prefsRepository.preferencesFlow.first()

            val sessionId = historyManager.startNewSession(
                subscriptionId = currentPrefs.selectedSubscriptionId,
                routeRecordingEnabled = currentPrefs.routeRecordingEnabled
            )

            telephonyManager.setGnodebBitLength(currentPrefs.nrGnodebBitLength)
            telephonyManager.setDemoPreviewMode(BuildConfig.DEBUG && currentPrefs.enableDemoPreviewData)
            telephonyManager.setDualSimConfig(
                currentPrefs.selectedSubscriptionId,
                currentPrefs.monitorDualSimSimultaneously
            )
            telephonyManager.startMonitoring(currentPrefs.monitoringIntervalSeconds)

            lastGpsIntervalSeconds = currentPrefs.gpsUpdateIntervalSeconds
            if (currentPrefs.locationRecordingEnabled) {
                gpsManager.startLocationUpdates(currentPrefs.gpsUpdateIntervalSeconds)
            }

            _liveServiceState.value = _liveServiceState.value.copy(
                isRunning = true,
                activeSessionId = sessionId,
                startedAtMillis = serviceStartTimestamp
            )

            combine(
                telephonyManager.snapshotFlow,
                telephonyManager.secondarySimSnapshotFlow,
                gpsManager.gpsState,
                prefsRepository.preferencesFlow
            ) { snapshot, secSnapshot, gps, prefs ->
                Quad(snapshot, secSnapshot, gps, prefs)
            }.collect { (snapshot, secSnapshot, gps, prefs) ->
                val allowDemo = BuildConfig.DEBUG && prefs.enableDemoPreviewData
                telephonyManager.updateMonitoringInterval(prefs.monitoringIntervalSeconds)
                telephonyManager.setGnodebBitLength(prefs.nrGnodebBitLength)
                telephonyManager.setDemoPreviewMode(allowDemo)
                telephonyManager.setDualSimConfig(
                    prefs.selectedSubscriptionId,
                    prefs.monitorDualSimSimultaneously
                )

                if (prefs.locationRecordingEnabled) {
                    if (lastGpsIntervalSeconds != prefs.gpsUpdateIntervalSeconds) {
                        lastGpsIntervalSeconds = prefs.gpsUpdateIntervalSeconds
                        gpsManager.startLocationUpdates(prefs.gpsUpdateIntervalSeconds)
                    }
                } else {
                    gpsManager.stopLocationUpdates()
                }

                if (snapshot != null) {
                    val isNewSnapshot = snapshot.timestampMillis != lastProcessedSnapshotTs
                    if (isNewSnapshot) {
                        lastProcessedSnapshotTs = snapshot.timestampMillis
                        sessionSignalUpdatesCount++
                    }
                    val effectiveGps = if (prefs.locationRecordingEnabled) gps else null

                    val resolvedPrimary = resolutionEngine.resolveServingTower(
                        servingCell = snapshot.primaryServingCell,
                        userGps = effectiveGps,
                        includeDemoPreview = allowDemo,
                        recordMeasurementsForHeatmap = prefs.locationRecordingEnabled && isNewSnapshot,
                        minGpsAccuracyMeters = prefs.minGpsAccuracyMeters.toFloat(),
                        sessionId = historyManager.getActiveSessionId()
                    )

                    val resolvedSecondaryNr = snapshot.secondaryNrCell?.let { nrCell ->
                        resolutionEngine.resolveServingTower(
                            servingCell = nrCell,
                            userGps = effectiveGps,
                            includeDemoPreview = allowDemo,
                            recordMeasurementsForHeatmap = false,
                            minGpsAccuracyMeters = prefs.minGpsAccuracyMeters.toFloat(),
                            sessionId = historyManager.getActiveSessionId()
                        )
                    }

                    val handoverResult = if (isNewSnapshot || effectiveGps != null) {
                        historyManager.onTelemetryUpdated(
                            snapshot = snapshot,
                            resolvedTower = resolvedPrimary,
                            userGps = effectiveGps,
                            routeRecordingEnabled = prefs.routeRecordingEnabled,
                            locationRecordingEnabled = prefs.locationRecordingEnabled,
                            minGpsAccuracyMeters = prefs.minGpsAccuracyMeters.toFloat()
                        )
                    } else {
                        null
                    }

                    if (handoverResult != null && handoverResult.isNewEvent && handoverResult.handoverType != null) {
                        if (handoverResult.handoverType != com.example.model.HandoverType.INITIAL) {
                            sessionHandoversCount++
                        }
                        handoverNotificationManager.dispatchHandoverAlertIfEnabled(
                            handoverType = handoverResult.handoverType,
                            isUnknownCell = handoverResult.isUnknownCell,
                            operatorShortName = snapshot.primaryServingCell?.operator?.shortName ?: "Cellular",
                            technologyLabel = snapshot.effectiveTechnology.label,
                            detailText = handoverResult.summaryDetail,
                            prefs = prefs.notifications
                        )
                    }

                    _liveServiceState.value = BackgroundServiceTelemetryState(
                        isRunning = true,
                        activeSessionId = historyManager.getActiveSessionId(),
                        startedAtMillis = serviceStartTimestamp,
                        handoversCapturedCount = sessionHandoversCount,
                        signalUpdatesCount = sessionSignalUpdatesCount,
                        latestSnapshot = snapshot,
                        secondarySimSnapshot = secSnapshot,
                        latestResolvedTower = resolvedPrimary,
                        latestSecondaryNrTower = resolvedSecondaryNr,
                        latestGps = effectiveGps,
                        signalGraphHistory = telephonyManager.signalGraphHistory.value
                    )

                    val nowMs = System.currentTimeMillis()
                    if (isNewSnapshot || (handoverResult?.isNewEvent == true) || (nowMs - lastNotificationPostMs >= 3000L)) {
                        lastNotificationPostMs = nowMs
                        updateNotificationWithSnapshot(snapshot, resolvedPrimary, prefs.distanceUnit)
                    }
                }
            }
        }
    }

    private fun updateNotificationWithSnapshot(
        snapshot: CellularSnapshot,
        resolved: ResolvedTowerMatch?,
        distanceUnit: com.example.model.DistanceUnit
    ) {
        val cell = snapshot.primaryServingCell
        val secondaryNr = snapshot.secondaryNrCell
        val distanceMeters = resolved?.distanceFromUserMeters

        val title = if (cell != null) {
            "${cell.operator.shortName} (${cell.mcc}-${cell.mnc}) • ${snapshot.effectiveTechnology.generation} • ${snapshot.serviceStateSummary}"
        } else {
            "BG CellWatch • ${snapshot.serviceStateSummary} (${snapshot.dataConnectionStateLabel})"
        }

        val shortBody = if (cell != null) {
            val dbmStr = cell.signalDbm?.let { "$it dBm" } ?: "N/A"
            val cidStr = cell.cellId?.toString() ?: "Unavailable"
            val distStr = distanceMeters?.let { " • ${RfSpectrumCalculator.formatDistance(it, distanceUnit)}" } ?: ""
            "CID: $cidStr • $dbmStr • ${cell.frequencyInfo.shortBandCode}$distStr"
        } else {
            "Waiting for serving cellular identity..."
        }

        val expandedBody = if (cell != null) {
            buildString {
                append("RAT: ${snapshot.effectiveTechnology.label} | Data: ${snapshot.dataConnectionStateLabel}\n")
                append("Serving CID: ${cell.cellId ?: "N/A"} | TAC/LAC: ${cell.tacOrLac ?: "N/A"} | PCI: ${cell.pciOrPscOrBsic ?: "N/A"}\n")
                val enbOrGnb = cell.derivedEnodebId ?: cell.derivedGnodebId
                if (enbOrGnb != null) {
                    append("eNB/gNB: $enbOrGnb (Sec ${cell.sectorId ?: "?"}) | ")
                }
                append("Band: ${cell.frequencyInfo.bandName} (${cell.frequencyInfo.formattedDownlink})\n")
                append("Signal: ${cell.signalDbm ?: "N/A"} dBm | RSRP: ${cell.rsrp ?: "N/A"} | RSRQ: ${cell.rsrq ?: "N/A"} dB | SINR: ${cell.sinr ?: "N/A"} dB")
                if (secondaryNr != null) {
                    append("\n5G NR Sec: ${secondaryNr.frequencyInfo.shortBandCode} • SS-RSRP ${secondaryNr.rsrp ?: "N/A"} dBm • SINR ${secondaryNr.sinr ?: "N/A"} dB")
                }
                append("\nSession: $sessionSignalUpdatesCount updates • $sessionHandoversCount handovers")
            }
        } else {
            shortBody
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIFICATION_ID, buildMonitoringNotification(title, shortBody, expandedBody))
    }

    private fun buildMonitoringNotification(
        title: String,
        shortBody: String,
        expandedBody: String
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pollNowIntent = Intent(this, CellWatchForegroundService::class.java).apply {
            action = ACTION_FORCE_POLL_NOW
        }
        val pollNowPendingIntent = PendingIntent.getService(
            this,
            2,
            pollNowIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CellWatchForegroundService::class.java).apply {
            action = ACTION_STOP_MONITORING
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(shortBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPendingIntent)
            .addAction(
                android.R.drawable.ic_popup_sync,
                "Poll Now",
                pollNowPendingIntent
            )
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notif_action_stop),
                stopPendingIntent
            )
            .build()
    }

    private fun stopMonitoringService() {
        collectionJob?.cancel()
        collectionJob = null
        telephonyManager.stopMonitoring()
        gpsManager.stopLocationUpdates()
        _liveServiceState.value = BackgroundServiceTelemetryState(isRunning = false)
        serviceScope.launch {
            try {
                historyManager.finalizeActiveSession()
                prefsRepository.setBackgroundServiceActive(false)
            } finally {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        collectionJob?.cancel()
        if (::telephonyManager.isInitialized) {
            telephonyManager.release()
        }
        if (::gpsManager.isInitialized) {
            gpsManager.stopLocationUpdates()
        }
        _liveServiceState.value = BackgroundServiceTelemetryState(isRunning = false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    companion object {
        const val CHANNEL_ID = "bg_cellwatch_monitoring_channel"
        const val NOTIFICATION_ID = 28405
        const val ACTION_START_MONITORING = "com.example.service.START_MONITORING"
        const val ACTION_STOP_MONITORING = "com.example.service.STOP_MONITORING"
        const val ACTION_FORCE_POLL_NOW = "com.example.service.FORCE_POLL_NOW"

        private val _liveServiceState = MutableStateFlow(BackgroundServiceTelemetryState())
        val liveServiceState: StateFlow<BackgroundServiceTelemetryState> = _liveServiceState.asStateFlow()

        fun startService(context: Context) {
            val intent = Intent(context, CellWatchForegroundService::class.java).apply {
                action = ACTION_START_MONITORING
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
            }
        }

        fun triggerImmediatePoll(context: Context) {
            val intent = Intent(context, CellWatchForegroundService::class.java).apply {
                action = ACTION_FORCE_POLL_NOW
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, CellWatchForegroundService::class.java).apply {
                action = ACTION_STOP_MONITORING
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
                context.stopService(Intent(context, CellWatchForegroundService::class.java))
            }
        }
    }
}
