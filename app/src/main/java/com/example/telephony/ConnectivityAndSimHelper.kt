package com.example.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.example.model.ActiveNetworkTransport
import com.example.model.BulgarianOperator
import com.example.model.InternetConnectivityState
import com.example.model.SimSubscriptionInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Helper for real Android ConnectivityManager state (Cellular vs Wi-Fi transport verification)
 * and Dual SIM / eSIM SubscriptionManager inspection.
 *
 * Strictly privacy-preserving: NEVER reads or stores IMSI, ICCID, or phone numbers.
 */
object ConnectivityAndSimHelper {

    fun getCurrentInternetState(context: Context): InternetConnectivityState {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return InternetConnectivityState()
        return try {
            val activeNetwork = cm.activeNetwork ?: return InternetConnectivityState(
                isInternetAvailable = false,
                activeTransport = ActiveNetworkTransport.NONE
            )
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return InternetConnectivityState(
                isInternetAvailable = false,
                activeTransport = ActiveNetworkTransport.NONE
            )
            buildConnectivityState(caps)
        } catch (_: Throwable) {
            InternetConnectivityState()
        }
    }

    fun observeInternetState(context: Context): Flow<InternetConnectivityState> = callbackFlow {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        trySend(getCurrentInternetState(context))
        if (cm == null) {
            close()
            return@callbackFlow
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(getCurrentInternetState(context))
            }

            override fun onLost(network: Network) {
                trySend(getCurrentInternetState(context))
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(buildConnectivityState(networkCapabilities))
            }
        }

        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (_: Throwable) {
        }

        awaitClose {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (_: Throwable) {
            }
        }
    }

    private fun buildConnectivityState(caps: NetworkCapabilities): InternetConnectivityState {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) || Build.VERSION.SDK_INT < Build.VERSION_CODES.M)

        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> ActiveNetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ActiveNetworkTransport.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ActiveNetworkTransport.ETHERNET
            hasInternet -> ActiveNetworkTransport.OTHER
            else -> ActiveNetworkTransport.NONE
        }
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val downstream = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }
        return InternetConnectivityState(
            isInternetAvailable = hasInternet,
            activeTransport = transport,
            isMetered = isMetered,
            downstreamBandwidthKbps = downstream
        )
    }

    @SuppressLint("MissingPermission")
    fun getDefaultDataSubscriptionId(): Int {
        return try {
            val id = SubscriptionManager.getDefaultDataSubscriptionId()
            if (id == SubscriptionManager.INVALID_SUBSCRIPTION_ID) -1 else id
        } catch (_: Throwable) {
            -1
        }
    }

    /**
     * Reads active SIM/eSIM subscriptions safely without touching IMSI, ICCID, or phone numbers.
     */
    @SuppressLint("MissingPermission")
    fun getActiveSimSubscriptions(context: Context): List<SimSubscriptionInfo> {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhonePerm) return emptyList()

        val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            ?: return emptyList()
        val defaultDataSubId = getDefaultDataSubscriptionId()

        return try {
            val activeList = subManager.activeSubscriptionInfoList ?: emptyList()
            activeList.map { info ->
                val rawMcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.mccString ?: "Unavailable"
                } else {
                    @Suppress("DEPRECATION")
                    info.mcc.takeIf { it > 0 }?.toString() ?: "Unavailable"
                }
                val rawMnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.mncString?.let { BulgarianOperator.normalizeMnc(it, rawMcc) } ?: "Unavailable"
                } else {
                    @Suppress("DEPRECATION")
                    info.mnc.takeIf { it >= 0 }?.toString()?.let { BulgarianOperator.normalizeMnc(it, rawMcc) } ?: "Unavailable"
                }
                val carrierStr = info.carrierName?.toString()?.takeIf { it.isNotBlank() } ?: "Unavailable"
                val displayStr = info.displayName?.toString()?.takeIf { it.isNotBlank() } ?: carrierStr
                val operator = BulgarianOperator.fromMccMnc(rawMcc, rawMnc, carrierStr)
                val isEsim = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.isEmbedded else false

                SimSubscriptionInfo(
                    subscriptionId = info.subscriptionId,
                    simSlotIndex = info.simSlotIndex,
                    displayName = displayStr,
                    carrierName = carrierStr,
                    mcc = rawMcc,
                    mnc = rawMnc,
                    operator = operator,
                    isEmbeddedEsim = isEsim,
                    isDefaultData = (info.subscriptionId == defaultDataSubId)
                )
            }.sortedBy { it.simSlotIndex }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
