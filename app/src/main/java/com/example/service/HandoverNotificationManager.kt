package com.example.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.preferences.NotificationAlertPreferences
import com.example.model.HandoverType
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional, debounced, grouped handover & connectivity notification dispatcher (Section 8).
 *
 * Strictly obeys user preferences: EVERY alert category defaults to OFF (`false`), and
 * notifications are debounced per category (12s cooldown) to prevent notification spam
 * during rapid cell reselection or signal oscillation.
 */
class HandoverNotificationManager(private val context: Context) {

    private val lastAlertTimestampByCategory = ConcurrentHashMap<String, Long>()

    init {
        createHandoverAlertChannel()
    }

    fun dispatchHandoverAlertIfEnabled(
        handoverType: HandoverType,
        isUnknownCell: Boolean,
        operatorShortName: String,
        technologyLabel: String,
        detailText: String,
        prefs: NotificationAlertPreferences
    ) {
        if (!hasNotificationPermission()) return

        val (categoryKey, title, notifId) = when {
            handoverType == HandoverType.CONNECTIVITY_LOST || handoverType == HandoverType.CONNECTIVITY_REGAINED -> {
                if (!prefs.notifyConnectivityChange) return
                Triple("CONNECTIVITY", "$operatorShortName • ${handoverType.label}", NOTIF_ID_CONNECTIVITY)
            }
            handoverType == HandoverType.NR_NSA_CONNECTED ||
                handoverType == HandoverType.NR_NSA_DISCONNECTED ||
                handoverType == HandoverType.RAT_CHANGE -> {
                if (!prefs.notify4g5gSwitch) return
                Triple("RAT_SWITCH", "$operatorShortName • $technologyLabel", NOTIF_ID_RAT_SWITCH)
            }
            handoverType == HandoverType.STATION_SWITCH -> {
                if (!prefs.notifyTowerHandover && !prefs.notifyServingCellChange) return
                Triple("TOWER_HANDOVER", "$operatorShortName • Physical Tower Handover", NOTIF_ID_HANDOVER)
            }
            isUnknownCell && prefs.notifyUnknownCell -> {
                Triple("UNKNOWN_CELL", "$operatorShortName • Unresolved Cell Detected", NOTIF_ID_UNKNOWN)
            }
            handoverType == HandoverType.SECTOR_SWITCH ||
                handoverType == HandoverType.SERVING_CELL_CHANGE ||
                handoverType == HandoverType.BAND_CHANGE ||
                handoverType == HandoverType.OPERATOR_CHANGE -> {
                if (!prefs.notifyServingCellChange) return
                Triple("SERVING_CHANGE", "$operatorShortName • ${handoverType.label}", NOTIF_ID_SERVING)
            }
            else -> return
        }

        val now = System.currentTimeMillis()
        val lastSent = lastAlertTimestampByCategory[categoryKey] ?: 0L
        if (now - lastSent < DEBOUNCE_MILLIS) return
        lastAlertTimestampByCategory[categoryKey] = now

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(detailText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detailText))
            .setGroup(NOTIFICATION_GROUP_KEY)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(notifId, notification)
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun createHandoverAlertChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                context.getString(R.string.notif_handover_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_handover_channel_desc)
                enableVibration(false)
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ALERT_CHANNEL_ID = "bg_cellwatch_handover_channel"
        private const val NOTIFICATION_GROUP_KEY = "com.example.bgcellwatch.HANDOVER_ALERTS"
        private const val DEBOUNCE_MILLIS = 12_000L

        private const val NOTIF_ID_SERVING = 28411
        private const val NOTIF_ID_HANDOVER = 28412
        private const val NOTIF_ID_RAT_SWITCH = 28413
        private const val NOTIF_ID_UNKNOWN = 28414
        private const val NOTIF_ID_CONNECTIVITY = 28415
    }
}
