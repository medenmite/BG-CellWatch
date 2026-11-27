package com.example.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthWcdma
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.example.model.BulgarianOperator
import com.example.model.CellularSnapshot
import com.example.model.FrequencyInfo
import com.example.model.LiveCellMeasurement
import com.example.model.NeighborCellMeasurement
import com.example.model.RadioAccessTech
import com.example.model.RfSpectrumCalculator
import com.example.model.SignalGraphPoint
import com.example.model.SimSubscriptionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Real-time Android cellular telemetry manager using TelephonyManager and TelephonyCallback.
 *
 * Phase 2 enhancements:
 * - Supports Dual SIM selection via `TelephonyManager.createForSubscriptionId(subId)` and optional simultaneous secondary SIM reading.
 * - Decodes CQI, NR CSI metrics, CellConnectionStatus, measurement age, and Carrier Aggregation transparency.
 * - Tracks real-time ConnectivityManager state (Cellular vs Wi-Fi).
 * - Maintains a rolling SignalGraphPoint buffer for real-time RF graphing with cell-change markers.
 * - Strictly restricts any debug preview mode to `BuildConfig.DEBUG`.
 */
class TelephonyMonitorManager(private val context: Context) {

    private val baseTelephonyManager: TelephonyManager? =
        context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private val _snapshotFlow = MutableStateFlow<CellularSnapshot?>(null)
    val snapshotFlow: StateFlow<CellularSnapshot?> = _snapshotFlow.asStateFlow()

    private val _secondarySimSnapshotFlow = MutableStateFlow<CellularSnapshot?>(null)
    val secondarySimSnapshotFlow: StateFlow<CellularSnapshot?> = _secondarySimSnapshotFlow.asStateFlow()

    private val _activeSubscriptions = MutableStateFlow<List<SimSubscriptionInfo>>(emptyList())
    val activeSubscriptions: StateFlow<List<SimSubscriptionInfo>> = _activeSubscriptions.asStateFlow()

    private val _signalGraphHistory = MutableStateFlow<List<SignalGraphPoint>>(emptyList())
    val signalGraphHistory: StateFlow<List<SignalGraphPoint>> = _signalGraphHistory.asStateFlow()

    private val _isMonitoringActive = MutableStateFlow(false)
    val isMonitoringActive: StateFlow<Boolean> = _isMonitoringActive.asStateFlow()

    private val graphBuffer = ArrayDeque<SignalGraphPoint>(MAX_GRAPH_POINTS)
    private var lastGraphCellKey: String? = null

    private val telemetryLock = Any()

    private var selectedSubscriptionId: Int = -1
    private var monitorDualSimSimultaneously: Boolean = false
    @Volatile
    private var activeTelephonyManager: TelephonyManager? = baseTelephonyManager
    @Volatile
    private var registeredTelephonyManager: TelephonyManager? = null

    private var currentDisplayInfo: TelephonyDisplayInfo? = null
    private var latestSignalStrength: SignalStrength? = null
    private var latestServiceState: ServiceState? = null
    private var latestDataConnectionState: Int = TelephonyManager.DATA_DISCONNECTED
    private var latestDataNetworkType: Int = TelephonyManager.NETWORK_TYPE_UNKNOWN
    private var activeDataSubId: Int = -1
    private var latestCellInfoList: List<CellInfo> = emptyList()
    private var lastForcedModemRefreshMillis: Long = 0L
    private var gnodebBitLength: Int = 24
    private var demoPreviewModeEnabled: Boolean = false

    private var refreshJob: Job? = null
    private var modernCallback: Any? = null
    private var currentIntervalSeconds: Int = 5

    fun setGnodebBitLength(bits: Int) {
        if (gnodebBitLength == bits.coerceIn(22, 32)) return
        gnodebBitLength = bits.coerceIn(22, 32)
        processCurrentTelemetry()
    }

    fun setDemoPreviewMode(enabled: Boolean) {
        val allowed = BuildConfig.DEBUG && enabled
        if (demoPreviewModeEnabled == allowed) return
        demoPreviewModeEnabled = allowed
        processCurrentTelemetry()
    }

    fun setDualSimConfig(subscriptionId: Int, monitorSimultaneously: Boolean) {
        val changedSub = selectedSubscriptionId != subscriptionId
        selectedSubscriptionId = subscriptionId
        monitorDualSimSimultaneously = monitorSimultaneously
        if (changedSub && _isMonitoringActive.value) {
            unregisterTelephonyListeners()
            resolveActiveTelephonyManager()
            registerTelephonyListeners()
            triggerCellInfoRefreshIfPermitted(forceModemRequest = true)
        } else {
            resolveActiveTelephonyManager()
        }
    }

    fun resetGraphSession() {
        synchronized(graphBuffer) {
            graphBuffer.clear()
            lastGraphCellKey = null
            _signalGraphHistory.value = emptyList()
        }
    }

    fun refreshSubscriptions() {
        _activeSubscriptions.value = ConnectivityAndSimHelper.getActiveSimSubscriptions(context)
        resolveActiveTelephonyManager()
    }

    private fun resolveActiveTelephonyManager() {
        val base = baseTelephonyManager ?: return
        val targetSub = when {
            selectedSubscriptionId > 0 -> selectedSubscriptionId
            activeDataSubId > 0 -> activeDataSubId
            else -> ConnectivityAndSimHelper.getDefaultDataSubscriptionId()
        }
        activeTelephonyManager = if (targetSub > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                base.createForSubscriptionId(targetSub)
            } catch (_: Throwable) {
                base
            }
        } else {
            base
        }
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun startMonitoring(intervalSeconds: Int = 5) {
        currentIntervalSeconds = intervalSeconds.coerceIn(2, 60)
        refreshSubscriptions()
        if (_isMonitoringActive.value) {
            restartPeriodicRefresh(currentIntervalSeconds)
            return
        }
        _isMonitoringActive.value = true
        registerTelephonyListeners()
        restartPeriodicRefresh(currentIntervalSeconds)
    }

    fun updateMonitoringInterval(intervalSeconds: Int) {
        val clamped = intervalSeconds.coerceIn(2, 60)
        if (clamped == currentIntervalSeconds && refreshJob?.isActive == true) return
        currentIntervalSeconds = clamped
        if (_isMonitoringActive.value) {
            restartPeriodicRefresh(clamped)
        }
    }

    fun stopMonitoring() {
        _isMonitoringActive.value = false
        refreshJob?.cancel()
        refreshJob = null
        unregisterTelephonyListeners()
    }

    fun release() {
        stopMonitoring()
        scope.cancel()
        runCatching { callbackExecutor.shutdownNow() }
    }

    private fun restartPeriodicRefresh(intervalSeconds: Int) {
        refreshJob?.cancel()
        val safeIntervalMs = (intervalSeconds.coerceIn(2, 60)) * 1000L
        refreshJob = scope.launch {
            while (isActive) {
                triggerCellInfoRefreshIfPermitted()
                delay(safeIntervalMs)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun triggerCellInfoRefreshIfPermitted(forceModemRequest: Boolean = false) {
        refreshSubscriptions()
        val tm = activeTelephonyManager ?: baseTelephonyManager
        if (tm == null || !hasLocationPermission()) {
            processCurrentTelemetry()
            return
        }

        try {
            val cached = tm.allCellInfo
            synchronized(telemetryLock) {
                if (cached != null) {
                    // Explicitly clear stale cells if modem returns an empty list (e.g., coverage loss / airplane mode)
                    latestCellInfoList = cached
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    latestSignalStrength = tm.signalStrength ?: latestSignalStrength
                }
                if (hasPhoneStatePermission()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        latestServiceState = tm.serviceState ?: latestServiceState
                    }
                    latestDataConnectionState = tm.dataState
                    latestDataNetworkType = tm.dataNetworkType
                    val st = latestServiceState?.state
                    if (st == ServiceState.STATE_POWER_OFF || st == ServiceState.STATE_OUT_OF_SERVICE) {
                        latestCellInfoList = emptyList()
                    }
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Throwable) {
        }

        // Optional secondary SIM polling if dual SIM simultaneous mode is enabled
        if (monitorDualSimSimultaneously) {
            pollSecondarySimSnapshot()
        } else {
            _secondarySimSnapshotFlow.value = null
        }

        val now = System.currentTimeMillis()
        // Android 10+ rate-limits requestCellInfoUpdate (~5-10s minimum)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (forceModemRequest || now - lastForcedModemRefreshMillis >= 10_000L)
        ) {
            lastForcedModemRefreshMillis = now
            try {
                tm.requestCellInfoUpdate(
                    callbackExecutor,
                    object : TelephonyManager.CellInfoCallback() {
                        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                            synchronized(telemetryLock) {
                                latestCellInfoList = cellInfo
                            }
                            processCurrentTelemetry()
                        }

                        override fun onError(errorCode: Int, detail: Throwable?) {
                            processCurrentTelemetry()
                        }
                    }
                )
            } catch (_: SecurityException) {
                processCurrentTelemetry()
            } catch (_: Throwable) {
                processCurrentTelemetry()
            }
        } else {
            processCurrentTelemetry()
        }
    }

    @SuppressLint("MissingPermission")
    private fun pollSecondarySimSnapshot() {
        val base = baseTelephonyManager ?: return
        val subs = _activeSubscriptions.value
        if (subs.size < 2 || !hasLocationPermission()) {
            _secondarySimSnapshotFlow.value = null
            return
        }
        val primarySubId = if (selectedSubscriptionId > 0) {
            selectedSubscriptionId
        } else {
            subs.firstOrNull { it.isDefaultData }?.subscriptionId ?: subs.first().subscriptionId
        }
        val secondarySub = subs.firstOrNull { it.subscriptionId != primarySubId } ?: return

        try {
            val secTm = base.createForSubscriptionId(secondarySub.subscriptionId)
            val secCells = secTm.allCellInfo?.filter { it.isRegistered } ?: emptyList()
            val now = System.currentTimeMillis()
            val decoded = secCells.mapNotNull { cell ->
                decodeRegisteredCell(
                    cellInfo = cell,
                    subscriptionId = secondarySub.subscriptionId,
                    fallbackMcc = secondarySub.mcc,
                    fallbackMnc = secondarySub.mnc,
                    fallbackOperatorName = secondarySub.carrierName,
                    isLteCaOverride = false,
                    timestamp = now
                )
            }
            val primaryCell = decoded.firstOrNull()
            val secServiceState = if (hasPhoneStatePermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                when (secTm.serviceState?.state) {
                    ServiceState.STATE_IN_SERVICE -> "IN_SERVICE"
                    ServiceState.STATE_OUT_OF_SERVICE -> "OUT_OF_SERVICE"
                    ServiceState.STATE_EMERGENCY_ONLY -> "EMERGENCY_ONLY"
                    ServiceState.STATE_POWER_OFF -> "RADIO_OFF"
                    else -> if (primaryCell != null) "IN_SERVICE" else "UNKNOWN"
                }
            } else {
                if (primaryCell != null) "IN_SERVICE" else "UNKNOWN"
            }

            _secondarySimSnapshotFlow.value = CellularSnapshot(
                subscriptionId = secondarySub.subscriptionId,
                primaryServingCell = primaryCell,
                secondaryNrCell = null,
                effectiveTechnology = primaryCell?.rat ?: RadioAccessTech.UNKNOWN,
                displayOverrideNote = "Secondary SIM (Slot ${secondarySub.simSlotIndex + 1} • ${secondarySub.displayName})",
                is5gIconWithoutNrCellInfo = false,
                carrierAggregationStatus = "Unavailable",
                neighbors = emptyList(),
                simOperatorName = secondarySub.carrierName,
                networkOperatorName = secondarySub.carrierName,
                isRoaming = secTm.isNetworkRoaming,
                timestampMillis = now,
                isPreviewDemoMode = false,
                serviceStateSummary = secServiceState,
                dataConnectionStateLabel = if (secondarySub.isDefaultData) "DEFAULT_DATA" else "STANDBY",
                voiceNetworkTypeLabel = primaryCell?.rat?.generation ?: "Unavailable",
                internetState = ConnectivityAndSimHelper.getCurrentInternetState(context)
            )
        } catch (_: Throwable) {
            _secondarySimSnapshotFlow.value = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerTelephonyListeners() {
        val tm = activeTelephonyManager ?: baseTelephonyManager ?: return
        if (!hasLocationPermission()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val callback = object : TelephonyCallback(),
                    TelephonyCallback.CellInfoListener,
                    TelephonyCallback.SignalStrengthsListener,
                    TelephonyCallback.DisplayInfoListener,
                    TelephonyCallback.ServiceStateListener,
                    TelephonyCallback.DataConnectionStateListener,
                    TelephonyCallback.ActiveDataSubscriptionIdListener {

                    override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) {
                        synchronized(telemetryLock) { latestCellInfoList = cellInfo }
                        processCurrentTelemetry()
                    }

                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                        synchronized(telemetryLock) { latestSignalStrength = signalStrength }
                        processCurrentTelemetry()
                    }

                    override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                        synchronized(telemetryLock) { currentDisplayInfo = telephonyDisplayInfo }
                        processCurrentTelemetry()
                    }

                    override fun onServiceStateChanged(serviceState: ServiceState) {
                        synchronized(telemetryLock) {
                            latestServiceState = serviceState
                            if (serviceState.state == ServiceState.STATE_POWER_OFF ||
                                serviceState.state == ServiceState.STATE_OUT_OF_SERVICE
                            ) {
                                latestCellInfoList = emptyList()
                            }
                        }
                        processCurrentTelemetry()
                    }

                    override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                        synchronized(telemetryLock) {
                            latestDataConnectionState = state
                            latestDataNetworkType = networkType
                        }
                        processCurrentTelemetry()
                    }

                    override fun onActiveDataSubscriptionIdChanged(subId: Int) {
                        synchronized(telemetryLock) { activeDataSubId = subId }
                        processCurrentTelemetry()
                    }
                }
                modernCallback = callback
                registeredTelephonyManager = tm
                tm.registerTelephonyCallback(callbackExecutor, callback)
            } catch (_: SecurityException) {
            } catch (_: Throwable) {
            }
        } else {
            @Suppress("DEPRECATION")
            try {
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) {
                        if (cellInfo != null) {
                            synchronized(telemetryLock) { latestCellInfoList = cellInfo }
                            processCurrentTelemetry()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                        synchronized(telemetryLock) { latestSignalStrength = signalStrength }
                        processCurrentTelemetry()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onServiceStateChanged(serviceState: ServiceState?) {
                        synchronized(telemetryLock) {
                            latestServiceState = serviceState
                            if (serviceState?.state == ServiceState.STATE_POWER_OFF ||
                                serviceState?.state == ServiceState.STATE_OUT_OF_SERVICE
                            ) {
                                latestCellInfoList = emptyList()
                            }
                        }
                        processCurrentTelemetry()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                        synchronized(telemetryLock) {
                            latestDataConnectionState = state
                            latestDataNetworkType = networkType
                        }
                        processCurrentTelemetry()
                    }
                }
                modernCallback = listener
                registeredTelephonyManager = tm
                tm.listen(
                    listener,
                    PhoneStateListener.LISTEN_CELL_INFO or
                        PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or
                        PhoneStateListener.LISTEN_SERVICE_STATE or
                        PhoneStateListener.LISTEN_DATA_CONNECTION_STATE
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterTelephonyListeners() {
        val tm = registeredTelephonyManager ?: activeTelephonyManager ?: baseTelephonyManager
        val cb = modernCallback
        if (tm != null && cb != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cb is TelephonyCallback) {
                    tm.unregisterTelephonyCallback(cb)
                } else if (cb is PhoneStateListener) {
                    @Suppress("DEPRECATION")
                    tm.listen(cb, PhoneStateListener.LISTEN_NONE)
                }
            } catch (_: Throwable) {
            }
        }
        modernCallback = null
        registeredTelephonyManager = null
    }

    @SuppressLint("MissingPermission")
    private fun processCurrentTelemetry() = synchronized(telemetryLock) {
        val tm = activeTelephonyManager ?: baseTelephonyManager
        val now = System.currentTimeMillis()
        val internetState = ConnectivityAndSimHelper.getCurrentInternetState(context)

        val currentSubId = when {
            selectedSubscriptionId > 0 -> selectedSubscriptionId
            activeDataSubId > 0 -> activeDataSubId
            else -> ConnectivityAndSimHelper.getDefaultDataSubscriptionId()
        }

        val networkOperatorRaw = try {
            tm?.networkOperator?.takeIf { it.length >= 5 }
        } catch (_: Throwable) {
            null
        }
        val fallbackMcc = networkOperatorRaw?.substring(0, 3) ?: "Unavailable"
        val fallbackMnc = networkOperatorRaw?.substring(3)?.let {
            BulgarianOperator.normalizeMnc(it, fallbackMcc)
        } ?: "Unavailable"

        val networkOpName = try {
            tm?.networkOperatorName?.takeIf { it.isNotBlank() } ?: "Unavailable"
        } catch (_: Throwable) {
            "Unavailable"
        }
        val simOpName = try {
            tm?.simOperatorName?.takeIf { it.isNotBlank() } ?: networkOpName
        } catch (_: Throwable) {
            networkOpName
        }
        val isRoaming = try {
            tm?.isNetworkRoaming ?: false
        } catch (_: Throwable) {
            false
        }

        val registeredCells = latestCellInfoList.filter { it.isRegistered }
        val neighborRawCells = latestCellInfoList.filter { !it.isRegistered }

        // Strict debug-only preview sandbox (never active in release/production builds)
        if (registeredCells.isEmpty() && BuildConfig.DEBUG && demoPreviewModeEnabled) {
            val demo = buildDemoPreviewSnapshot(now, internetState)
            _snapshotFlow.value = demo
            appendGraphPoint(demo)
            return
        }

        val overrideType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            currentDisplayInfo?.overrideNetworkType ?: TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE
        } else {
            0
        }
        val isOverrideLteCa = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (overrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA ||
                overrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO)
        val isOverride5gNsa = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            overrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                overrideType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED)

        val decodedRegistered = registeredCells.mapNotNull { cellInfo ->
            decodeRegisteredCell(
                cellInfo = cellInfo,
                subscriptionId = currentSubId,
                fallbackMcc = fallbackMcc,
                fallbackMnc = fallbackMnc,
                fallbackOperatorName = networkOpName,
                isLteCaOverride = isOverrideLteCa,
                timestamp = now
            )
        }

        val primaryLteOrLegacy = decodedRegistered.firstOrNull {
            it.rat != RadioAccessTech.NR_SA && it.rat != RadioAccessTech.NR_NSA
        } ?: decodedRegistered.firstOrNull()

        var secondaryNrCell = decodedRegistered.firstOrNull {
            (it.rat == RadioAccessTech.NR_SA || it.rat == RadioAccessTech.NR_NSA) &&
                it != primaryLteOrLegacy
        }

        if (secondaryNrCell == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val candidateNrCellInfo = neighborRawCells.filterIsInstance<CellInfoNr>().firstOrNull()
            val nrSignalFromStrength = latestSignalStrength?.let { ss ->
                ss.getCellSignalStrengths(CellSignalStrengthNr::class.java).firstOrNull()
            }

            if (candidateNrCellInfo != null && (isOverride5gNsa || nrSignalFromStrength != null)) {
                secondaryNrCell = decodeNrCell(
                    cellInfoNr = candidateNrCellInfo,
                    subscriptionId = currentSubId,
                    isRegistered = false,
                    isSecondaryServing = true,
                    isNsaMode = true,
                    fallbackMcc = primaryLteOrLegacy?.mcc ?: fallbackMcc,
                    fallbackMnc = primaryLteOrLegacy?.mnc ?: fallbackMnc,
                    fallbackOperatorName = primaryLteOrLegacy?.operatorName ?: networkOpName,
                    timestamp = now
                )
            } else if (nrSignalFromStrength != null && primaryLteOrLegacy != null) {
                val ssRsrp = sanitizeMetric(nrSignalFromStrength.ssRsrp, -150..-40)
                val ssRsrq = sanitizeMetric(nrSignalFromStrength.ssRsrq, -43..20)
                val ssSinr = sanitizeMetric(nrSignalFromStrength.ssSinr, -23..40)
                val csiRsrp = sanitizeMetric(nrSignalFromStrength.csiRsrp, -150..-40)
                val csiRsrq = sanitizeMetric(nrSignalFromStrength.csiRsrq, -43..20)
                val csiSinr = sanitizeMetric(nrSignalFromStrength.csiSinr, -23..40)
                val dbm = sanitizeMetric(nrSignalFromStrength.dbm, -150..-40) ?: ssRsrp
                secondaryNrCell = LiveCellMeasurement(
                    subscriptionId = currentSubId,
                    isRegistered = true,
                    isSecondaryServing = true,
                    connectionStatusLabel = "Secondary Serving (5G NR NSA)",
                    rat = RadioAccessTech.NR_NSA,
                    mcc = primaryLteOrLegacy.mcc,
                    mnc = primaryLteOrLegacy.mnc,
                    operatorName = primaryLteOrLegacy.operatorName,
                    operator = primaryLteOrLegacy.operator,
                    cellId = null, // Explicitly Unavailable rather than fabricated
                    tacOrLac = null,
                    pciOrPscOrBsic = null,
                    derivedEnodebId = null,
                    derivedGnodebId = null,
                    gnodebBitLengthUsed = gnodebBitLength,
                    sectorId = null,
                    arfcn = null,
                    frequencyInfo = FrequencyInfo(null, "5G NR Secondary Carrier", null, null, null, "NR-ARFCN", null),
                    signalDbm = dbm,
                    rsrp = ssRsrp,
                    rsrq = ssRsrq,
                    rssi = null,
                    sinr = ssSinr,
                    csiRsrp = csiRsrp,
                    csiRsrq = csiRsrq,
                    csiSinr = csiSinr,
                    timingAdvance = null,
                    asuLevel = nrSignalFromStrength.asuLevel,
                    signalLevelBars = nrSignalFromStrength.level.coerceIn(0, 4),
                    timestampMillis = now,
                    measurementAgeMillis = 0L,
                    measurementSource = "SignalStrength.CellSignalStrengthNr"
                )
            }
        }

        val serviceSummary = when (latestServiceState?.state) {
            ServiceState.STATE_IN_SERVICE -> "IN_SERVICE"
            ServiceState.STATE_OUT_OF_SERVICE -> "OUT_OF_SERVICE"
            ServiceState.STATE_EMERGENCY_ONLY -> "EMERGENCY_ONLY"
            ServiceState.STATE_POWER_OFF -> "RADIO_OFF"
            else -> if (primaryLteOrLegacy != null) "IN_SERVICE" else "OUT_OF_SERVICE"
        }

        val hasPrimaryLte = primaryLteOrLegacy?.rat == RadioAccessTech.LTE ||
            primaryLteOrLegacy?.rat == RadioAccessTech.LTE_CA
        val hasPrimaryNrSa = primaryLteOrLegacy?.rat == RadioAccessTech.NR_SA

        val effectiveRat = when {
            serviceSummary == "OUT_OF_SERVICE" || serviceSummary == "RADIO_OFF" ->
                if (primaryLteOrLegacy == null) RadioAccessTech.NO_SERVICE else primaryLteOrLegacy.rat
            hasPrimaryNrSa -> RadioAccessTech.NR_SA
            hasPrimaryLte && (secondaryNrCell != null || isOverride5gNsa) -> RadioAccessTech.NR_NSA
            hasPrimaryLte && isOverrideLteCa -> RadioAccessTech.LTE_CA
            primaryLteOrLegacy != null -> primaryLteOrLegacy.rat
            else -> detectFallbackNetworkType(tm)
        }

        val is5gIconWithoutNrCell = isOverride5gNsa &&
            (secondaryNrCell == null || secondaryNrCell.cellId == null)

        val caStatus = when {
            isOverrideLteCa -> "Active (Reported via TelephonyDisplayInfo LTE_CA)"
            effectiveRat == RadioAccessTech.NR_NSA -> "EN-DC Dual Connectivity (LTE + 5G NR)"
            hasPrimaryLte -> "Not Reported / Single Carrier"
            else -> "Unavailable"
        }

        val displayNote = when {
            effectiveRat == RadioAccessTech.NO_SERVICE ->
                "No active cellular service detected ($serviceSummary)."
            is5gIconWithoutNrCell && secondaryNrCell?.signalDbm != null ->
                "5G NSA active (LTE Anchor + NR radio signal detected; Android modem masks secondary NR Cell Identity)."
            is5gIconWithoutNrCell ->
                "5G status indicator reported by TelephonyDisplayInfo (UPPER_LAYER_IND), but no active NR secondary serving cell is currently attached."
            effectiveRat == RadioAccessTech.NR_NSA && secondaryNrCell?.cellId != null ->
                "5G NSA EN-DC active: Connected to LTE Anchor cell and identifiable 5G NR secondary cell."
            effectiveRat == RadioAccessTech.NR_SA ->
                "5G Standalone (SA) mode active: Direct 5G NR core connection without LTE anchor."
            effectiveRat == RadioAccessTech.LTE_CA ->
                "LTE Advanced (4G+) Carrier Aggregation active."
            else -> null
        }

        val decodedNeighbors = neighborRawCells.mapNotNull {
            decodeNeighborCell(it, fallbackMcc, fallbackMnc, networkOpName, now)
        }

        val dataStateStr = when (latestDataConnectionState) {
            TelephonyManager.DATA_CONNECTED -> "CONNECTED"
            TelephonyManager.DATA_CONNECTING -> "CONNECTING"
            TelephonyManager.DATA_SUSPENDED -> "SUSPENDED"
            TelephonyManager.DATA_DISCONNECTED -> "DISCONNECTED"
            else -> "UNKNOWN"
        }

        val voiceNetLabel = when (latestDataNetworkType) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_UMTS -> "3G UMTS/HSPA"
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_GSM -> "2G GSM/EDGE"
            else -> effectiveRat.generation
        }

        val snapshot = CellularSnapshot(
            subscriptionId = currentSubId,
            primaryServingCell = primaryLteOrLegacy,
            secondaryNrCell = secondaryNrCell,
            effectiveTechnology = effectiveRat,
            displayOverrideNote = displayNote,
            is5gIconWithoutNrCellInfo = is5gIconWithoutNrCell,
            carrierAggregationStatus = caStatus,
            neighbors = decodedNeighbors,
            simOperatorName = simOpName,
            networkOperatorName = networkOpName,
            isRoaming = isRoaming,
            timestampMillis = now,
            isPreviewDemoMode = false,
            serviceStateSummary = serviceSummary,
            dataConnectionStateLabel = dataStateStr,
            voiceNetworkTypeLabel = voiceNetLabel,
            internetState = internetState
        )
        _snapshotFlow.value = snapshot
        appendGraphPoint(snapshot)
    }

    private fun appendGraphPoint(snapshot: CellularSnapshot) {
        val primary = snapshot.primaryServingCell
        val secondary = snapshot.secondaryNrCell
        val cellKey = primary?.compositeIdentity?.takeIf { it.isValid }?.toCompositeKey()
        val isCellChange = cellKey != null && lastGraphCellKey != null && cellKey != lastGraphCellKey
        if (cellKey != null) {
            lastGraphCellKey = cellKey
        }

        val point = SignalGraphPoint(
            timestampMillis = snapshot.timestampMillis,
            lteOrPrimaryDbm = primary?.signalDbm,
            nrSecondaryDbm = secondary?.signalDbm,
            lteRsrq = primary?.rsrq,
            nrRsrq = secondary?.rsrq,
            lteSinr = primary?.sinr,
            nrSinr = secondary?.sinr,
            rssi = primary?.rssi,
            timingAdvance = primary?.timingAdvance,
            rat = snapshot.effectiveTechnology,
            bandCode = primary?.frequencyInfo?.shortBandCode,
            cellCompositeKey = cellKey,
            isCellChangeMarker = isCellChange
        )

        synchronized(graphBuffer) {
            val last = graphBuffer.lastOrNull()
            // Avoid ultra-rapid duplicate points within 750ms unless a cell change occurred
            if (last != null && !isCellChange && (point.timestampMillis - last.timestampMillis) < 750L) {
                graphBuffer.removeLast()
            }
            if (graphBuffer.size >= MAX_GRAPH_POINTS) {
                graphBuffer.removeFirst()
            }
            graphBuffer.addLast(point)
            _signalGraphHistory.value = graphBuffer.toList()
        }
    }

    private fun computeMeasurementAgeMillis(cellInfo: CellInfo): Long? {
        return try {
            val elapsedNowMs = SystemClock.elapsedRealtime()
            val cellTsMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                cellInfo.timestampMillis
            } else {
                @Suppress("DEPRECATION")
                cellInfo.timeStamp / 1_000_000L
            }
            val age = elapsedNowMs - cellTsMs
            if (age in 0L..600_000L) age else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun connectionStatusString(cellInfo: CellInfo, isSecondary: Boolean): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return when (cellInfo.cellConnectionStatus) {
                CellInfo.CONNECTION_PRIMARY_SERVING -> "Primary Serving"
                CellInfo.CONNECTION_SECONDARY_SERVING -> "Secondary Serving"
                CellInfo.CONNECTION_NONE -> if (cellInfo.isRegistered) "Serving" else "Neighbor"
                else -> if (isSecondary) "Secondary Serving" else if (cellInfo.isRegistered) "Primary Serving" else "Neighbor"
            }
        }
        return if (isSecondary) "Secondary Serving" else if (cellInfo.isRegistered) "Primary Serving" else "Neighbor"
    }

    private fun decodeRegisteredCell(
        cellInfo: CellInfo,
        subscriptionId: Int,
        fallbackMcc: String,
        fallbackMnc: String,
        fallbackOperatorName: String,
        isLteCaOverride: Boolean,
        timestamp: Long
    ): LiveCellMeasurement? {
        return when {
            cellInfo is CellInfoLte -> decodeLteCell(
                cellInfo = cellInfo,
                subscriptionId = subscriptionId,
                fallbackMcc = fallbackMcc,
                fallbackMnc = fallbackMnc,
                fallbackOperatorName = fallbackOperatorName,
                isLteCaOverride = isLteCaOverride,
                timestamp = timestamp
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cellInfo is CellInfoNr -> decodeNrCell(
                cellInfoNr = cellInfo,
                subscriptionId = subscriptionId,
                isRegistered = true,
                isSecondaryServing = false,
                isNsaMode = false,
                fallbackMcc = fallbackMcc,
                fallbackMnc = fallbackMnc,
                fallbackOperatorName = fallbackOperatorName,
                timestamp = timestamp
            )
            cellInfo is CellInfoWcdma -> decodeUmtsCell(
                cellInfo = cellInfo,
                subscriptionId = subscriptionId,
                fallbackMcc = fallbackMcc,
                fallbackMnc = fallbackMnc,
                fallbackOperatorName = fallbackOperatorName,
                timestamp = timestamp
            )
            cellInfo is CellInfoGsm -> decodeGsmCell(
                cellInfo = cellInfo,
                subscriptionId = subscriptionId,
                fallbackMcc = fallbackMcc,
                fallbackMnc = fallbackMnc,
                fallbackOperatorName = fallbackOperatorName,
                timestamp = timestamp
            )
            else -> null
        }
    }

    private fun decodeLteCell(
        cellInfo: CellInfoLte,
        subscriptionId: Int,
        fallbackMcc: String,
        fallbackMnc: String,
        fallbackOperatorName: String,
        isLteCaOverride: Boolean,
        timestamp: Long
    ): LiveCellMeasurement {
        val identity: CellIdentityLte = cellInfo.cellIdentity
        val strength: CellSignalStrengthLte = cellInfo.cellSignalStrength

        val rawMcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.mccString
        } else {
            @Suppress("DEPRECATION")
            identity.mcc.takeIf { it != Int.MAX_VALUE && it > 0 }?.toString()
        }
        val rawMnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.mncString
        } else {
            @Suppress("DEPRECATION")
            identity.mnc.takeIf { it != Int.MAX_VALUE && it >= 0 }?.toString()
        }

        val mcc = rawMcc?.takeIf { it.isNotBlank() } ?: fallbackMcc
        val mnc = rawMnc?.takeIf { it.isNotBlank() }?.let {
            BulgarianOperator.normalizeMnc(it, mcc)
        } ?: fallbackMnc

        val operatorLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.operatorAlphaLong?.toString()?.takeIf { it.isNotBlank() }
                ?: identity.operatorAlphaShort?.toString()?.takeIf { it.isNotBlank() }
                ?: fallbackOperatorName
        } else {
            fallbackOperatorName
        }
        val bgOperator = BulgarianOperator.fromMccMnc(mcc, mnc, operatorLabel)
        val displayOperatorName = if (bgOperator != BulgarianOperator.OTHER) {
            bgOperator.displayName
        } else {
            operatorLabel
        }

        val ci = identity.ci.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong()
        val tac = identity.tac.takeIf { it != Int.MAX_VALUE && it > 0 }
        val pci = identity.pci.takeIf { it != Int.MAX_VALUE && it in 0..503 }
        val earfcn = identity.earfcn.takeIf { it != Int.MAX_VALUE && it > 0 }
        val bandwidthKhz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.bandwidth.takeIf { it != Int.MAX_VALUE && it > 0 }
        } else {
            null
        }

        val enodebId = RfSpectrumCalculator.deriveLteEnodebId(ci)
        val sectorId = RfSpectrumCalculator.deriveLteSectorId(ci)
        val freqInfo = RfSpectrumCalculator.decodeLteEarfcn(earfcn, bandwidthKhz)

        val rsrp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sanitizeMetric(strength.rsrp, -150..-40)
        } else {
            sanitizeMetric(strength.dbm, -150..-40)
        }
        val rsrq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sanitizeMetric(strength.rsrq, -35..20)
        } else {
            null
        }
        val rssi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            sanitizeMetric(strength.rssi, -120..-30)
        } else {
            null
        }
        val sinr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sanitizeMetric(strength.rssnr, -25..40)
        } else {
            null
        }
        val cqi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sanitizeMetric(strength.cqi, 0..15)
        } else {
            null
        }
        val ta = sanitizeMetric(strength.timingAdvance, 0..1282)
        val dbm = sanitizeMetric(strength.dbm, -150..-40) ?: rsrp

        return LiveCellMeasurement(
            subscriptionId = subscriptionId,
            isRegistered = cellInfo.isRegistered,
            isSecondaryServing = false,
            connectionStatusLabel = connectionStatusString(cellInfo, false),
            rat = if (isLteCaOverride) RadioAccessTech.LTE_CA else RadioAccessTech.LTE,
            mcc = mcc,
            mnc = mnc,
            operatorName = displayOperatorName,
            operator = bgOperator,
            cellId = ci,
            tacOrLac = tac,
            pciOrPscOrBsic = pci,
            derivedEnodebId = enodebId,
            derivedGnodebId = null,
            gnodebBitLengthUsed = null,
            sectorId = sectorId,
            arfcn = earfcn,
            frequencyInfo = freqInfo,
            signalDbm = dbm,
            rsrp = rsrp,
            rsrq = rsrq,
            rssi = rssi,
            sinr = sinr,
            cqi = cqi,
            timingAdvance = ta,
            asuLevel = strength.asuLevel,
            signalLevelBars = strength.level.coerceIn(0, 4),
            timestampMillis = timestamp,
            measurementAgeMillis = computeMeasurementAgeMillis(cellInfo),
            measurementSource = "CellInfoLte"
        )
    }

    private fun decodeNrCell(
        cellInfoNr: CellInfoNr,
        subscriptionId: Int,
        isRegistered: Boolean,
        isSecondaryServing: Boolean,
        isNsaMode: Boolean,
        fallbackMcc: String,
        fallbackMnc: String,
        fallbackOperatorName: String,
        timestamp: Long
    ): LiveCellMeasurement? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val identity = cellInfoNr.cellIdentity as? CellIdentityNr ?: return null
        val strength = cellInfoNr.cellSignalStrength as? CellSignalStrengthNr ?: return null

        val mcc = identity.mccString?.takeIf { it.isNotBlank() } ?: fallbackMcc
        val mnc = identity.mncString?.takeIf { it.isNotBlank() }?.let {
            BulgarianOperator.normalizeMnc(it, mcc)
        } ?: fallbackMnc

        val operatorLabel = identity.operatorAlphaLong?.toString()?.takeIf { it.isNotBlank() }
            ?: identity.operatorAlphaShort?.toString()?.takeIf { it.isNotBlank() }
            ?: fallbackOperatorName
        val bgOperator = BulgarianOperator.fromMccMnc(mcc, mnc, operatorLabel)
        val displayOperatorName = if (bgOperator != BulgarianOperator.OTHER) {
            bgOperator.displayName
        } else {
            operatorLabel
        }

        val nci = identity.nci.takeIf { it != Long.MAX_VALUE && it > 0L }
        val tac = identity.tac.takeIf { it != Int.MAX_VALUE && it > 0 }
        val pci = identity.pci.takeIf { it != Int.MAX_VALUE && it in 0..1007 }
        val nrarfcn = identity.nrarfcn.takeIf { it != Int.MAX_VALUE && it > 0 }

        val gnodebId = RfSpectrumCalculator.deriveNrGnodebId(nci, gnodebBitLength)
        val sectorId = RfSpectrumCalculator.deriveNrSectorId(nci, gnodebBitLength)
        val freqInfo = RfSpectrumCalculator.decodeNrArfcn(nrarfcn)

        val ssRsrp = sanitizeMetric(strength.ssRsrp, -150..-40)
        val ssRsrq = sanitizeMetric(strength.ssRsrq, -43..20)
        val ssSinr = sanitizeMetric(strength.ssSinr, -23..40)
        val csiRsrp = sanitizeMetric(strength.csiRsrp, -150..-40)
        val csiRsrq = sanitizeMetric(strength.csiRsrq, -43..20)
        val csiSinr = sanitizeMetric(strength.csiSinr, -23..40)
        val dbm = sanitizeMetric(strength.dbm, -150..-40) ?: ssRsrp

        return LiveCellMeasurement(
            subscriptionId = subscriptionId,
            isRegistered = isRegistered,
            isSecondaryServing = isSecondaryServing,
            connectionStatusLabel = connectionStatusString(cellInfoNr, isSecondaryServing),
            rat = if (isNsaMode) RadioAccessTech.NR_NSA else RadioAccessTech.NR_SA,
            mcc = mcc,
            mnc = mnc,
            operatorName = displayOperatorName,
            operator = bgOperator,
            cellId = nci,
            tacOrLac = tac,
            pciOrPscOrBsic = pci,
            derivedEnodebId = null,
            derivedGnodebId = gnodebId,
            gnodebBitLengthUsed = gnodebBitLength,
            sectorId = sectorId,
            arfcn = nrarfcn,
            frequencyInfo = freqInfo,
            signalDbm = dbm,
            rsrp = ssRsrp,
            rsrq = ssRsrq,
            rssi = null,
            sinr = ssSinr,
            csiRsrp = csiRsrp,
            csiRsrq = csiRsrq,
            csiSinr = csiSinr,
            timingAdvance = null,
            asuLevel = strength.asuLevel,
            signalLevelBars = strength.level.coerceIn(0, 4),
            timestampMillis = timestamp,
            measurementAgeMillis = computeMeasurementAgeMillis(cellInfoNr),
            measurementSource = "CellInfoNr"
        )
    }

    private fun decodeUmtsCell(
        cellInfo: CellInfoWcdma,
        subscriptionId: Int,
        fallbackMcc: String,
        fallbackMnc: String,
        fallbackOperatorName: String,
        timestamp: Long
    ): LiveCellMeasurement {
        val identity: CellIdentityWcdma = cellInfo.cellIdentity
        val strength: CellSignalStrengthWcdma = cellInfo.cellSignalStrength

        val rawMcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.mccString
        } else {
            @Suppress("DEPRECATION")
            identity.mcc.takeIf { it != Int.MAX_VALUE && it > 0 }?.toString()
        }
        val rawMnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.mncString
        } else {
            @Suppress("DEPRECATION")
            identity.mnc.takeIf { it != Int.MAX_VALUE && it >= 0 }?.toString()
        }

        val mcc = rawMcc?.takeIf { it.isNotBlank() } ?: fallbackMcc
        val mnc = rawMnc?.takeIf { it.isNotBlank() }?.let {
            BulgarianOperator.normalizeMnc(it, mcc)
        } ?: fallbackMnc

        val bgOperator = BulgarianOperator.fromMccMnc(mcc, mnc, fallbackOperatorName)
        val cid = identity.cid.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong()
        val lac = identity.lac.takeIf { it != Int.MAX_VALUE && it > 0 }
        val psc = identity.psc.takeIf { it != Int.MAX_VALUE && it in 0..511 }
        val uarfcn = identity.uarfcn.takeIf { it != Int.MAX_VALUE && it > 0 }
        val rncId = cid?.let { it shr 16 }
        val shortCid = cid?.let { (it and 0xFFFFL).toInt() }
        val dbm = sanitizeMetric(strength.dbm, -130..-40)
        val ecNo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            sanitizeMetric(strength.ecNo, -24..1)
        } else {
            null
        }

        return LiveCellMeasurement(
            subscriptionId = subscriptionId,
            isRegistered = cellInfo.isRegistered,
            isSecondaryServing = false,
            connectionStatusLabel = connectionStatusString(cellInfo, false),
            rat = RadioAccessTech.UMTS,
            mcc = mcc,
            mnc = mnc,
            operatorName = if (bgOperator != BulgarianOperator.OTHER) bgOperator.displayName else fallbackOperatorName,
            operator = bgOperator,
            cellId = cid,
            tacOrLac = lac,
            pciOrPscOrBsic = psc,
            derivedEnodebId = rncId,
            derivedGnodebId = null,
            gnodebBitLengthUsed = null,
            sectorId = shortCid,
            arfcn = uarfcn,
            frequencyInfo = RfSpectrumCalculator.decodeUmtsUarfcn(uarfcn),
            signalDbm = dbm,
            rsrp = dbm,
            rsrq = ecNo,
            rssi = dbm,
            sinr = null,
            timingAdvance = null,
            asuLevel = strength.asuLevel,
            signalLevelBars = strength.level.coerceIn(0, 4),
            timestampMillis = timestamp,
            measurementAgeMillis = computeMeasurementAgeMillis(cellInfo),
            measurementSource = "CellInfoWcdma"
        )
    }

    private fun decodeGsmCell(
        cellInfo: CellInfoGsm,
        subscriptionId: Int,
        fallbackMcc: String,
        fallbackMnc: String,
        fallbackOperatorName: String,
        timestamp: Long
    ): LiveCellMeasurement {
        val identity: CellIdentityGsm = cellInfo.cellIdentity
        val strength: CellSignalStrengthGsm = cellInfo.cellSignalStrength

        val rawMcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.mccString
        } else {
            @Suppress("DEPRECATION")
            identity.mcc.takeIf { it != Int.MAX_VALUE && it > 0 }?.toString()
        }
        val rawMnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            identity.mncString
        } else {
            @Suppress("DEPRECATION")
            identity.mnc.takeIf { it != Int.MAX_VALUE && it >= 0 }?.toString()
        }

        val mcc = rawMcc?.takeIf { it.isNotBlank() } ?: fallbackMcc
        val mnc = rawMnc?.takeIf { it.isNotBlank() }?.let {
            BulgarianOperator.normalizeMnc(it, mcc)
        } ?: fallbackMnc

        val bgOperator = BulgarianOperator.fromMccMnc(mcc, mnc, fallbackOperatorName)
        val cid = identity.cid.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong()
        val lac = identity.lac.takeIf { it != Int.MAX_VALUE && it > 0 }
        val bsic = identity.bsic.takeIf { it != Int.MAX_VALUE && it >= 0 }
        val arfcn = identity.arfcn.takeIf { it != Int.MAX_VALUE && it >= 0 }
        val dbm = sanitizeMetric(strength.dbm, -125..-40)
        val ta = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sanitizeMetric(strength.timingAdvance, 0..219)
        } else {
            null
        }

        return LiveCellMeasurement(
            subscriptionId = subscriptionId,
            isRegistered = cellInfo.isRegistered,
            isSecondaryServing = false,
            connectionStatusLabel = connectionStatusString(cellInfo, false),
            rat = RadioAccessTech.GSM,
            mcc = mcc,
            mnc = mnc,
            operatorName = if (bgOperator != BulgarianOperator.OTHER) bgOperator.displayName else fallbackOperatorName,
            operator = bgOperator,
            cellId = cid,
            tacOrLac = lac,
            pciOrPscOrBsic = bsic,
            derivedEnodebId = null,
            derivedGnodebId = null,
            gnodebBitLengthUsed = null,
            sectorId = null,
            arfcn = arfcn,
            frequencyInfo = RfSpectrumCalculator.decodeGsmArfcn(arfcn),
            signalDbm = dbm,
            rsrp = null,
            rsrq = null,
            rssi = dbm,
            sinr = null,
            timingAdvance = ta,
            asuLevel = strength.asuLevel,
            signalLevelBars = strength.level.coerceIn(0, 4),
            timestampMillis = timestamp,
            measurementAgeMillis = computeMeasurementAgeMillis(cellInfo),
            measurementSource = "CellInfoGsm"
        )
    }

    private fun decodeNeighborCell(
        cellInfo: CellInfo,
        fallbackMcc: String,
        fallbackMnc: String,
        fallbackOperatorName: String,
        timestamp: Long
    ): NeighborCellMeasurement? {
        return when {
            cellInfo is CellInfoLte -> {
                val id = cellInfo.cellIdentity
                val ss = cellInfo.cellSignalStrength
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.takeIf { it.isNotBlank() } ?: fallbackMcc else fallbackMcc
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.mncString?.takeIf { it.isNotBlank() }?.let { BulgarianOperator.normalizeMnc(it, mcc) } ?: fallbackMnc
                } else fallbackMnc
                val op = BulgarianOperator.fromMccMnc(mcc, mnc, fallbackOperatorName)
                val earfcn = id.earfcn.takeIf { it != Int.MAX_VALUE && it > 0 }
                val freq = RfSpectrumCalculator.decodeLteEarfcn(earfcn, null)
                val rsrp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    sanitizeMetric(ss.rsrp, -150..-40)
                } else {
                    sanitizeMetric(ss.dbm, -150..-40)
                }
                val rsrq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    sanitizeMetric(ss.rsrq, -35..20)
                } else {
                    null
                }
                NeighborCellMeasurement(
                    rat = RadioAccessTech.LTE,
                    operatorName = if (op != BulgarianOperator.OTHER) op.displayName else fallbackOperatorName,
                    operator = op,
                    mcc = mcc,
                    mnc = mnc,
                    pciOrPsc = id.pci.takeIf { it != Int.MAX_VALUE && it in 0..503 },
                    arfcn = earfcn,
                    bandLabel = freq.bandName,
                    downlinkFreqMhz = freq.downlinkFreqMhz,
                    signalDbm = rsrp,
                    rsrq = rsrq,
                    tacOrLac = id.tac.takeIf { it != Int.MAX_VALUE && it > 0 },
                    cellId = id.ci.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong(),
                    isRegistered = cellInfo.isRegistered,
                    timestampMillis = timestamp
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cellInfo is CellInfoNr -> {
                val id = cellInfo.cellIdentity as? CellIdentityNr ?: return null
                val ss = cellInfo.cellSignalStrength as? CellSignalStrengthNr ?: return null
                val mcc = id.mccString?.takeIf { it.isNotBlank() } ?: fallbackMcc
                val mnc = id.mncString?.takeIf { it.isNotBlank() }?.let { BulgarianOperator.normalizeMnc(it, mcc) } ?: fallbackMnc
                val op = BulgarianOperator.fromMccMnc(mcc, mnc, fallbackOperatorName)
                val nrarfcn = id.nrarfcn.takeIf { it != Int.MAX_VALUE && it > 0 }
                val freq = RfSpectrumCalculator.decodeNrArfcn(nrarfcn)
                NeighborCellMeasurement(
                    rat = RadioAccessTech.NR_SA,
                    operatorName = if (op != BulgarianOperator.OTHER) op.displayName else fallbackOperatorName,
                    operator = op,
                    mcc = mcc,
                    mnc = mnc,
                    pciOrPsc = id.pci.takeIf { it != Int.MAX_VALUE && it in 0..1007 },
                    arfcn = nrarfcn,
                    bandLabel = freq.bandName,
                    downlinkFreqMhz = freq.downlinkFreqMhz,
                    signalDbm = sanitizeMetric(ss.ssRsrp, -150..-40),
                    rsrq = sanitizeMetric(ss.ssRsrq, -43..20),
                    tacOrLac = id.tac.takeIf { it != Int.MAX_VALUE && it > 0 },
                    cellId = id.nci.takeIf { it != Long.MAX_VALUE && it > 0L },
                    isRegistered = cellInfo.isRegistered,
                    timestampMillis = timestamp
                )
            }
            cellInfo is CellInfoWcdma -> {
                val id = cellInfo.cellIdentity
                val ss = cellInfo.cellSignalStrength
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.takeIf { it.isNotBlank() } ?: fallbackMcc else fallbackMcc
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.mncString?.takeIf { it.isNotBlank() }?.let { BulgarianOperator.normalizeMnc(it, mcc) } ?: fallbackMnc
                } else fallbackMnc
                val op = BulgarianOperator.fromMccMnc(mcc, mnc, fallbackOperatorName)
                val uarfcn = id.uarfcn.takeIf { it != Int.MAX_VALUE && it > 0 }
                val freq = RfSpectrumCalculator.decodeUmtsUarfcn(uarfcn)
                NeighborCellMeasurement(
                    rat = RadioAccessTech.UMTS,
                    operatorName = if (op != BulgarianOperator.OTHER) op.displayName else fallbackOperatorName,
                    operator = op,
                    mcc = mcc,
                    mnc = mnc,
                    pciOrPsc = id.psc.takeIf { it != Int.MAX_VALUE && it in 0..511 },
                    arfcn = uarfcn,
                    bandLabel = freq.bandName,
                    downlinkFreqMhz = freq.downlinkFreqMhz,
                    signalDbm = sanitizeMetric(ss.dbm, -130..-40),
                    rsrq = null,
                    tacOrLac = id.lac.takeIf { it != Int.MAX_VALUE && it > 0 },
                    cellId = id.cid.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong(),
                    isRegistered = cellInfo.isRegistered,
                    timestampMillis = timestamp
                )
            }
            cellInfo is CellInfoGsm -> {
                val id = cellInfo.cellIdentity
                val ss = cellInfo.cellSignalStrength
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.takeIf { it.isNotBlank() } ?: fallbackMcc else fallbackMcc
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.mncString?.takeIf { it.isNotBlank() }?.let { BulgarianOperator.normalizeMnc(it, mcc) } ?: fallbackMnc
                } else fallbackMnc
                val op = BulgarianOperator.fromMccMnc(mcc, mnc, fallbackOperatorName)
                val arfcn = id.arfcn.takeIf { it != Int.MAX_VALUE && it >= 0 }
                val freq = RfSpectrumCalculator.decodeGsmArfcn(arfcn)
                NeighborCellMeasurement(
                    rat = RadioAccessTech.GSM,
                    operatorName = if (op != BulgarianOperator.OTHER) op.displayName else fallbackOperatorName,
                    operator = op,
                    mcc = mcc,
                    mnc = mnc,
                    pciOrPsc = id.bsic.takeIf { it != Int.MAX_VALUE && it >= 0 },
                    arfcn = arfcn,
                    bandLabel = freq.bandName,
                    downlinkFreqMhz = freq.downlinkFreqMhz,
                    signalDbm = sanitizeMetric(ss.dbm, -125..-40),
                    rsrq = null,
                    tacOrLac = id.lac.takeIf { it != Int.MAX_VALUE && it > 0 },
                    cellId = id.cid.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong(),
                    isRegistered = cellInfo.isRegistered,
                    timestampMillis = timestamp
                )
            }
            else -> null
        }
    }

    @SuppressLint("MissingPermission")
    private fun detectFallbackNetworkType(tm: TelephonyManager?): RadioAccessTech {
        if (tm == null || !hasPhoneStatePermission()) return RadioAccessTech.UNKNOWN
        return try {
            when (tm.dataNetworkType) {
                TelephonyManager.NETWORK_TYPE_NR -> RadioAccessTech.NR_SA
                TelephonyManager.NETWORK_TYPE_LTE -> RadioAccessTech.LTE
                TelephonyManager.NETWORK_TYPE_HSPAP,
                TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_HSDPA,
                TelephonyManager.NETWORK_TYPE_HSUPA,
                TelephonyManager.NETWORK_TYPE_UMTS -> RadioAccessTech.UMTS
                TelephonyManager.NETWORK_TYPE_EDGE,
                TelephonyManager.NETWORK_TYPE_GPRS,
                TelephonyManager.NETWORK_TYPE_GSM -> RadioAccessTech.GSM
                else -> RadioAccessTech.UNKNOWN
            }
        } catch (_: Throwable) {
            RadioAccessTech.UNKNOWN
        }
    }

    private fun sanitizeMetric(value: Int, validRange: IntRange): Int? {
        if (value == Int.MAX_VALUE || value == Int.MIN_VALUE) return null
        return value.takeIf { it in validRange }
    }

    /**
     * Strictly DEBUG-only Sandbox Preview snapshot when running on an emulator without a live SIM.
     * Never reachable in release/production builds (`BuildConfig.DEBUG` guard).
     */
    private fun buildDemoPreviewSnapshot(
        now: Long,
        internetState: com.example.model.InternetConnectivityState
    ): CellularSnapshot {
        val eci = (200105L shl 8) or 11L
        val wave = ((now / 3000L) % 5).toInt() - 2
        val anchorLte = LiveCellMeasurement(
            subscriptionId = 1,
            isRegistered = true,
            isSecondaryServing = false,
            connectionStatusLabel = "Primary Serving [DEBUG PREVIEW]",
            rat = RadioAccessTech.LTE_CA,
            mcc = "284",
            mnc = "05",
            operatorName = "Yettel Bulgaria [DEBUG PREVIEW]",
            operator = BulgarianOperator.YETTEL,
            cellId = eci,
            tacOrLac = 1201,
            pciOrPscOrBsic = 144,
            derivedEnodebId = 200105L,
            derivedGnodebId = null,
            gnodebBitLengthUsed = null,
            sectorId = 11,
            arfcn = 1600,
            frequencyInfo = RfSpectrumCalculator.decodeLteEarfcn(1600, 20000),
            signalDbm = -84 + wave,
            rsrp = -84 + wave,
            rsrq = -9,
            rssi = -59 + wave,
            sinr = 18 + wave,
            cqi = 12,
            timingAdvance = 5,
            asuLevel = 56,
            signalLevelBars = 4,
            timestampMillis = now,
            measurementAgeMillis = 120L,
            measurementSource = "DebugPreviewSandbox"
        )

        val nci = (501205L shl 12) or 1L
        val secondaryNr = LiveCellMeasurement(
            subscriptionId = 1,
            isRegistered = true,
            isSecondaryServing = true,
            connectionStatusLabel = "Secondary Serving 5G NR [DEBUG PREVIEW]",
            rat = RadioAccessTech.NR_NSA,
            mcc = "284",
            mnc = "05",
            operatorName = "Yettel Bulgaria [DEBUG PREVIEW]",
            operator = BulgarianOperator.YETTEL,
            cellId = nci,
            tacOrLac = 1201,
            pciOrPscOrBsic = 312,
            derivedEnodebId = null,
            derivedGnodebId = RfSpectrumCalculator.deriveNrGnodebId(nci, gnodebBitLength),
            gnodebBitLengthUsed = gnodebBitLength,
            sectorId = RfSpectrumCalculator.deriveNrSectorId(nci, gnodebBitLength),
            arfcn = 641280,
            frequencyInfo = RfSpectrumCalculator.decodeNrArfcn(641280, 100000),
            signalDbm = -88 + wave,
            rsrp = -88 + wave,
            rsrq = -10,
            rssi = null,
            sinr = 15 + wave,
            csiRsrp = -87 + wave,
            csiRsrq = -9,
            csiSinr = 16,
            timingAdvance = null,
            asuLevel = 52,
            signalLevelBars = 4,
            timestampMillis = now,
            measurementAgeMillis = 140L,
            measurementSource = "DebugPreviewSandbox"
        )

        val demoNeighbors = listOf(
            NeighborCellMeasurement(
                rat = RadioAccessTech.LTE,
                operatorName = "Yettel Bulgaria",
                operator = BulgarianOperator.YETTEL,
                mcc = "284",
                mnc = "05",
                pciOrPsc = 145,
                arfcn = 1600,
                bandLabel = "B3 (1800 MHz)",
                downlinkFreqMhz = 1845.0,
                signalDbm = -92,
                rsrq = -11,
                tacOrLac = 1201,
                cellId = (200105L shl 8) or 12L
            ),
            NeighborCellMeasurement(
                rat = RadioAccessTech.LTE,
                operatorName = "Yettel Bulgaria",
                operator = BulgarianOperator.YETTEL,
                mcc = "284",
                mnc = "05",
                pciOrPsc = 211,
                arfcn = 3050,
                bandLabel = "B7 (2600 MHz)",
                downlinkFreqMhz = 2650.0,
                signalDbm = -99,
                rsrq = -13,
                tacOrLac = 1201,
                cellId = null
            ),
            NeighborCellMeasurement(
                rat = RadioAccessTech.NR_SA,
                operatorName = "Yettel Bulgaria",
                operator = BulgarianOperator.YETTEL,
                mcc = "284",
                mnc = "05",
                pciOrPsc = 313,
                arfcn = 641280,
                bandLabel = "n78 (3500 MHz C-Band)",
                downlinkFreqMhz = 3619.2,
                signalDbm = -95,
                rsrq = -12,
                tacOrLac = 1201,
                cellId = null
            )
        )

        return CellularSnapshot(
            subscriptionId = 1,
            primaryServingCell = anchorLte,
            secondaryNrCell = secondaryNr,
            effectiveTechnology = RadioAccessTech.NR_NSA,
            displayOverrideNote = "DEBUG PREVIEW MODE ONLY — Simulated Yettel BG 5G NSA telemetry (not live hardware).",
            is5gIconWithoutNrCellInfo = false,
            carrierAggregationStatus = "EN-DC Dual Connectivity [DEBUG PREVIEW]",
            neighbors = demoNeighbors,
            simOperatorName = "Yettel BG [DEBUG]",
            networkOperatorName = "Yettel BG [DEBUG]",
            isRoaming = false,
            timestampMillis = now,
            isPreviewDemoMode = true,
            serviceStateSummary = "IN_SERVICE",
            dataConnectionStateLabel = "CONNECTED",
            voiceNetworkTypeLabel = "5G NSA / 4G+",
            internetState = internetState
        )
    }

    companion object {
        private const val MAX_GRAPH_POINTS = 3600
    }
}
