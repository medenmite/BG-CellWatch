package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.RfSpectrumCalculator
import com.example.model.SignalGraphMetric
import com.example.model.SignalGraphPoint
import com.example.model.SignalGraphTimeRange
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalFair
import com.example.ui.theme.TelemetryCyan
import com.example.ui.theme.TelemetryIndigo

/**
 * Smooth Real-Time Signal Graph Card (Section 10).
 *
 * Features:
 * - Metric selector (Signal/RSRP, RSRQ, SINR, RSSI, Timing Advance)
 * - Time window selector (30s, 1m, 5m, 15m, 1h, Session)
 * - Separate LTE/Primary (Cyan) and 5G NR Secondary (Violet) lines
 * - True gaps for missing data (never fabricates interpolated lines across outages)
 * - Vertical dashed markers indicating cell/handover transitions
 * - Current, Min, Max, Average, and Median summary strip
 */
@Composable
fun SignalGraphCard(
    points: List<SignalGraphPoint>,
    modifier: Modifier = Modifier
) {
    var selectedMetric by remember { mutableStateOf(SignalGraphMetric.SIGNAL_STRENGTH) }
    var selectedRange by remember { mutableStateOf(SignalGraphTimeRange.MIN_5) }

    val nowMs = points.lastOrNull()?.timestampMillis ?: System.currentTimeMillis()
    val filteredPoints = remember(points, selectedRange, nowMs) {
        val window = selectedRange.windowMillis
        if (window == null) points else points.filter { nowMs - it.timestampMillis <= window }
    }

    val primaryValues = remember(filteredPoints, selectedMetric) {
        filteredPoints.mapNotNull { extractPrimaryValue(it, selectedMetric)?.toDouble() }
    }
    val secondaryNrValues = remember(filteredPoints, selectedMetric) {
        filteredPoints.mapNotNull { extractSecondaryNrValue(it, selectedMetric)?.toDouble() }
    }
    val stats = remember(primaryValues) {
        RfSpectrumCalculator.computeStats(primaryValues)
    }

    val (yMin, yMax) = when (selectedMetric) {
        SignalGraphMetric.SIGNAL_STRENGTH -> -135f to -55f
        SignalGraphMetric.RSRQ -> -25f to 0f
        SignalGraphMetric.SINR -> -15f to 35f
        SignalGraphMetric.RSSI -> -115f to -45f
        SignalGraphMetric.TIMING_ADVANCE -> 0f to 100f
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_signal_graph_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "REAL-TIME RF SIGNAL GRAPH",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GraphLegendPill("Primary", TelemetryCyan)
                    if (secondaryNrValues.isNotEmpty()) {
                        GraphLegendPill("5G NR", TelemetryIndigo)
                    }
                    GraphLegendPill("Handover", SignalFair)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Metric Selector
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                SignalGraphMetric.entries.forEach { metric ->
                    FilterChip(
                        selected = selectedMetric == metric,
                        onClick = { selectedMetric = metric },
                        label = { Text(metric.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            // Time Range Selector
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                SignalGraphTimeRange.entries.forEach { range ->
                    FilterChip(
                        selected = selectedRange == range,
                        onClick = { selectedRange = range },
                        label = { Text(range.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
            val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

            if (filteredPoints.size < 2 || primaryValues.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                ) {
                    Text(
                        text = "Collecting live ${selectedMetric.label} samples...",
                        style = MaterialTheme.typography.bodySmall,
                        color = labelColor
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(165.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f))
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxWidth().height(145.dp)) {
                        val w = size.width
                        val h = size.height
                        val startTs = filteredPoints.first().timestampMillis
                        val endTs = filteredPoints.last().timestampMillis
                        val spanMs = (endTs - startTs).coerceAtLeast(1000L).toFloat()

                        // Horizontal reference grid lines (4 intervals)
                        for (i in 0..4) {
                            val y = h * (i / 4f)
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, y),
                                end = Offset(w, y),
                                strokeWidth = 1f
                            )
                        }

                        fun mapX(ts: Long): Float = ((ts - startTs) / spanMs).coerceIn(0f, 1f) * w
                        fun mapY(v: Float): Float {
                            val norm = ((v - yMin) / (yMax - yMin)).coerceIn(0f, 1f)
                            return h - norm * h
                        }

                        // Vertical dashed handover markers
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                        for (pt in filteredPoints) {
                            if (pt.isCellChangeMarker) {
                                val x = mapX(pt.timestampMillis)
                                drawLine(
                                    color = SignalFair.copy(alpha = 0.75f),
                                    start = Offset(x, 0f),
                                    end = Offset(x, h),
                                    strokeWidth = 2f,
                                    pathEffect = dashEffect
                                )
                            }
                        }

                        // Helper to draw a series with true missing-data gaps
                        fun drawSeries(extractor: (SignalGraphPoint) -> Int?, lineColor: Color) {
                            var activePath: Path? = null
                            var lastTs: Long? = null
                            for (pt in filteredPoints) {
                                val value = extractor(pt)
                                val gapTooLarge = lastTs != null && (pt.timestampMillis - lastTs!!) > 20_000L
                                if (value == null || gapTooLarge) {
                                    activePath?.let { p ->
                                        drawPath(p, color = lineColor, style = Stroke(width = 3.5f, cap = StrokeCap.Round))
                                    }
                                    activePath = null
                                }
                                if (value != null) {
                                    val x = mapX(pt.timestampMillis)
                                    val y = mapY(value.toFloat())
                                    if (activePath == null) {
                                        activePath = Path().apply { moveTo(x, y) }
                                    } else {
                                        activePath!!.lineTo(x, y)
                                    }
                                    lastTs = pt.timestampMillis
                                }
                            }
                            activePath?.let { p ->
                                drawPath(p, color = lineColor, style = Stroke(width = 3.5f, cap = StrokeCap.Round))
                            }
                        }

                        drawSeries({ extractPrimaryValue(it, selectedMetric) }, TelemetryCyan)
                        drawSeries({ extractSecondaryNrValue(it, selectedMetric) }, TelemetryIndigo)
                    }

                    // Y-axis top & bottom scale annotations
                    Text(
                        text = "${yMax.toInt()} ${selectedMetric.unit}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = labelColor.copy(alpha = 0.8f),
                        modifier = Modifier.align(Alignment.TopStart)
                    )
                    Text(
                        text = "${yMin.toInt()} ${selectedMetric.unit}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = labelColor.copy(alpha = 0.8f),
                        modifier = Modifier.align(Alignment.BottomStart)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Statistics Strip: Current, Min, Max, Avg, Median
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TelemetryMetricCell(
                    label = "Current",
                    value = stats.current?.let { String.format("%.0f", it) } ?: "N/A",
                    unit = selectedMetric.unit,
                    highlightColor = TelemetryCyan,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricCell(
                    label = "Min",
                    value = stats.min?.let { String.format("%.0f", it) } ?: "N/A",
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricCell(
                    label = "Max",
                    value = stats.max?.let { String.format("%.0f", it) } ?: "N/A",
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricCell(
                    label = "Avg",
                    value = stats.average?.let { String.format("%.1f", it) } ?: "N/A",
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricCell(
                    label = "Med",
                    value = stats.median?.let { String.format("%.0f", it) } ?: "N/A",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun GraphLegendPill(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun extractPrimaryValue(point: SignalGraphPoint, metric: SignalGraphMetric): Int? {
    return when (metric) {
        SignalGraphMetric.SIGNAL_STRENGTH -> point.lteOrPrimaryDbm
        SignalGraphMetric.RSRQ -> point.lteRsrq
        SignalGraphMetric.SINR -> point.lteSinr
        SignalGraphMetric.RSSI -> point.rssi
        SignalGraphMetric.TIMING_ADVANCE -> point.timingAdvance
    }
}

private fun extractSecondaryNrValue(point: SignalGraphPoint, metric: SignalGraphMetric): Int? {
    return when (metric) {
        SignalGraphMetric.SIGNAL_STRENGTH -> point.nrSecondaryDbm
        SignalGraphMetric.RSRQ -> point.nrRsrq
        SignalGraphMetric.SINR -> point.nrSinr
        SignalGraphMetric.RSSI -> null
        SignalGraphMetric.TIMING_ADVANCE -> null
    }
}
