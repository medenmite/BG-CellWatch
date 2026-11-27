package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.BulgarianOperator
import com.example.model.LocationConfidence
import com.example.model.TowerDataSource
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalExcellent
import com.example.ui.theme.SignalFair
import com.example.ui.theme.SignalGood
import com.example.ui.theme.SignalPoor

@Composable
fun OperatorBadge(
    operator: BulgarianOperator,
    mcc: String,
    mnc: String,
    modifier: Modifier = Modifier
) {
    val cleanMnc = BulgarianOperator.normalizeMnc(mnc, mcc)
    Surface(
        color = operator.primaryColor.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, operator.primaryColor.copy(alpha = 0.65f)),
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(operator.lightColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${operator.shortName} ($mcc-$cleanMnc)",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun ConfidenceBadge(
    confidence: LocationConfidence,
    dataSource: TowerDataSource? = null,
    isDemoPreview: Boolean = false,
    modifier: Modifier = Modifier
) {
    val labelText = buildString {
        if (isDemoPreview) append("[DEMO] ")
        append(confidence.label)
        if (dataSource != null && dataSource != TowerDataSource.UNKNOWN) {
            append(" • ${dataSource.code}")
        }
    }
    Surface(
        color = confidence.badgeColor.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, confidence.badgeColor.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(confidence.badgeColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = labelText,
                style = MaterialTheme.typography.labelMedium,
                color = confidence.badgeColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun SignalStrengthBarIndicator(
    dbm: Int?,
    bars: Int,
    modifier: Modifier = Modifier
) {
    val barColor = when {
        dbm == null -> MaterialTheme.colorScheme.outline
        dbm >= -85 -> SignalExcellent
        dbm >= -98 -> SignalGood
        dbm >= -110 -> SignalFair
        else -> SignalPoor
    }
    val inactiveColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    val clampedBars = bars.coerceIn(0, 4)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
    ) {
        Canvas(modifier = Modifier.size(width = 24.dp, height = 16.dp)) {
            val barCount = 4
            val spacing = 3.dp.toPx()
            val barWidth = (size.width - spacing * (barCount - 1)) / barCount
            for (i in 0 until barCount) {
                val heightFraction = 0.35f + (i * 0.21f)
                val barHeight = size.height * heightFraction
                val x = i * (barWidth + spacing)
                val y = size.height - barHeight
                drawRoundRect(
                    color = if (i < clampedBars && dbm != null) barColor else inactiveColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(2f, 2f)
                )
            }
        }
        Text(
            text = if (dbm != null) "$dbm dBm" else "Unavailable",
            style = MaterialTheme.typography.labelLarge,
            fontFamily = JetBrainsMonoFontFamily,
            color = if (dbm != null) barColor else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun TelemetryMetricCell(
    label: String,
    value: String,
    unit: String? = null,
    highlightColor: Color? = null,
    modifier: Modifier = Modifier
) {
    val isUnavailable = value.equals("Unavailable", ignoreCase = true)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = if (isUnavailable) FontWeight.Normal else FontWeight.Bold,
                color = when {
                    highlightColor != null && !isUnavailable -> highlightColor
                    isUnavailable -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    else -> MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!unit.isNullOrBlank() && !isUnavailable) {
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
