package com.example.ui.screens

import com.example.data.local.RoutePointEntity
import com.example.data.local.SignalMeasurementEntity
import com.example.model.BulgarianOperator
import com.example.model.HeatmapMetric
import com.example.model.LocationConfidence
import com.example.model.NeighborCellMeasurement
import com.example.model.RadioAccessTech
import com.example.model.ResolvedTowerMatch
import com.example.model.RfSpectrumCalculator
import com.example.model.RouteColorMode
import com.example.model.UserGpsState
import com.example.viewmodel.MapSectorWedgeItem
import com.example.viewmodel.MapTowerMarkerItem
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.abs

internal const val SOURCE_TOWERS = "bg-towers-source"
internal const val SOURCE_CONNECTION = "bg-serving-connection-source"
internal const val SOURCE_NEIGHBORS = "bg-neighbors-source"
internal const val SOURCE_SECTORS = "bg-sectors-source"
internal const val SOURCE_ROUTES = "bg-routes-source"
internal const val SOURCE_HANDOVERS = "bg-handovers-source"
internal const val SOURCE_HEATMAP = "bg-heatmap-source"
internal const val SOURCE_USER_GPS = "bg-user-gps-source"

internal const val LAYER_HEATMAP = "bg-rf-heatmap-layer"
internal const val LAYER_COVERAGE_CIRCLES = "bg-rf-coverage-layer"
internal const val LAYER_SECTORS_FILL = "bg-sectors-fill-layer"
internal const val LAYER_SECTORS_OUTLINE = "bg-sectors-outline-layer"
internal const val LAYER_ROUTE_LINES = "bg-route-lines-layer"
internal const val LAYER_HANDOVER_MARKERS = "bg-handover-markers-layer"
internal const val LAYER_CONNECTION_PRIMARY = "bg-serving-connection-primary"
internal const val LAYER_CONNECTION_NR = "bg-serving-connection-nr"
internal const val LAYER_NEIGHBORS_CIRCLES = "bg-neighbors-circles"
internal const val LAYER_ESTIMATE_RADIUS = "bg-towers-estimate-radius"
internal const val LAYER_CLUSTER_CIRCLES = "bg-towers-cluster-circles"
internal const val LAYER_CLUSTER_COUNT = "bg-towers-cluster-count"
internal const val LAYER_VISITED_RING = "bg-towers-visited-ring"
internal const val LAYER_SERVING_HALO = "bg-towers-serving-halo"
internal const val LAYER_UNCLUSTERED_TOWERS = "bg-towers-unclustered"
internal const val LAYER_USER_GPS_HALO = "bg-user-gps-halo"
internal const val LAYER_USER_GPS_DOT = "bg-user-gps-dot"

private val DISTINCT_ROUTE_PALETTE = listOf(
    "#38BDF8", "#22C55E", "#F59E0B", "#EC4899", "#A855F7",
    "#14B8A6", "#F97316", "#EAB308", "#6366F1", "#EF4444"
)

/**
 * Sets up all Phase 2 MapLibre GeoJSON sources and layered vector overlays once per style load.
 */
internal fun setupPhase2MapSourcesAndLayers(style: Style) {
    fun ensureSource(id: String, options: GeoJsonOptions? = null) {
        if (style.getSource(id) == null) {
            if (options != null) style.addSource(GeoJsonSource(id, options))
            else style.addSource(GeoJsonSource(id))
        }
    }

    ensureSource(SOURCE_HEATMAP)
    ensureSource(SOURCE_SECTORS)
    ensureSource(SOURCE_ROUTES)
    ensureSource(SOURCE_HANDOVERS)
    ensureSource(SOURCE_CONNECTION)
    ensureSource(SOURCE_NEIGHBORS)
    ensureSource(
        SOURCE_TOWERS,
        GeoJsonOptions().withCluster(true).withClusterMaxZoom(12).withClusterRadius(48)
    )
    ensureSource(SOURCE_USER_GPS)

    // 1. Real-data Signal Heatmap Layer
    if (style.getLayer(LAYER_HEATMAP) == null) {
        style.addLayer(
            HeatmapLayer(LAYER_HEATMAP, SOURCE_HEATMAP).withProperties(
                PropertyFactory.heatmapWeight(Expression.get("weight")),
                PropertyFactory.heatmapIntensity(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(7, 0.7f),
                        Expression.stop(15, 1.8f)
                    )
                ),
                PropertyFactory.heatmapRadius(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(7, 10f),
                        Expression.stop(13, 22f),
                        Expression.stop(16, 36f)
                    )
                ),
                PropertyFactory.heatmapOpacity(0.72f),
                PropertyFactory.heatmapColor(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.heatmapDensity(),
                        Expression.stop(0.0, Expression.rgba(0, 0, 0, 0)),
                        Expression.stop(0.2, Expression.rgb(239, 68, 68)),   // Weak / Red
                        Expression.stop(0.45, Expression.rgb(249, 115, 22)), // Fair / Orange
                        Expression.stop(0.68, Expression.rgb(234, 179, 8)),  // Moderate / Yellow
                        Expression.stop(0.85, Expression.rgb(132, 204, 22)), // Good / Lime
                        Expression.stop(1.0, Expression.rgb(34, 197, 94))    // Excellent / Emerald
                    )
                )
            )
        )
    }

    // 2. Real-measurement Coverage Footprint Circles (only around real measured points)
    if (style.getLayer(LAYER_COVERAGE_CIRCLES) == null) {
        style.addLayer(
            CircleLayer(LAYER_COVERAGE_CIRCLES, SOURCE_HEATMAP).withProperties(
                PropertyFactory.circleColor(Expression.get("sigColor")),
                PropertyFactory.circleRadius(
                    Expression.interpolate(
                        Expression.linear(),
                        Expression.zoom(),
                        Expression.stop(8, 3f),
                        Expression.stop(13, 9f),
                        Expression.stop(16, 18f)
                    )
                ),
                PropertyFactory.circleOpacity(0.24f),
                PropertyFactory.circleStrokeWidth(0.5f),
                PropertyFactory.circleStrokeColor(Expression.get("sigColor"))
            )
        )
    }

    // 3. Directional Antenna Sector Wedges (ONLY rendered where azimuth data exists)
    if (style.getLayer(LAYER_SECTORS_FILL) == null) {
        style.addLayer(
            FillLayer(LAYER_SECTORS_FILL, SOURCE_SECTORS).withProperties(
                PropertyFactory.fillColor(Expression.get("color")),
                PropertyFactory.fillOpacity(
                    Expression.switchCase(
                        Expression.eq(Expression.get("isServing"), Expression.literal(true)),
                        Expression.literal(0.32f),
                        Expression.literal(0.14f)
                    )
                )
            )
        )
    }
    if (style.getLayer(LAYER_SECTORS_OUTLINE) == null) {
        style.addLayer(
            LineLayer(LAYER_SECTORS_OUTLINE, SOURCE_SECTORS).withProperties(
                PropertyFactory.lineColor(Expression.get("color")),
                PropertyFactory.lineWidth(
                    Expression.switchCase(
                        Expression.eq(Expression.get("isServing"), Expression.literal(true)),
                        Expression.literal(2.2f),
                        Expression.literal(1.0f)
                    )
                ),
                PropertyFactory.lineOpacity(0.75f)
            )
        )
    }

    // 4. Recorded GPS Travel Route Segments
    if (style.getLayer(LAYER_ROUTE_LINES) == null) {
        style.addLayer(
            LineLayer(LAYER_ROUTE_LINES, SOURCE_ROUTES).withProperties(
                PropertyFactory.lineColor(Expression.get("color")),
                PropertyFactory.lineWidth(4.2f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineOpacity(0.9f)
            )
        )
    }

    // 5. Clickable Handover Markers along GPS Route
    if (style.getLayer(LAYER_HANDOVER_MARKERS) == null) {
        style.addLayer(
            CircleLayer(LAYER_HANDOVER_MARKERS, SOURCE_HANDOVERS).withProperties(
                PropertyFactory.circleColor("#F59E0B"),
                PropertyFactory.circleRadius(6.5f),
                PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor("#0F172A")
            )
        )
    }

    // 6. Serving Connection Lines (Distinct primary LTE/serving vs 5G NR secondary dashed line)
    if (style.getLayer(LAYER_CONNECTION_PRIMARY) == null) {
        style.addLayer(
            LineLayer(LAYER_CONNECTION_PRIMARY, SOURCE_CONNECTION)
                .withFilter(Expression.eq(Expression.get("lineKind"), Expression.literal("PRIMARY")))
                .withProperties(
                    PropertyFactory.lineColor(Expression.get("color")),
                    PropertyFactory.lineWidth(3.2f),
                    PropertyFactory.lineDasharray(arrayOf(3f, 2f)),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
                )
        )
    }
    if (style.getLayer(LAYER_CONNECTION_NR) == null) {
        style.addLayer(
            LineLayer(LAYER_CONNECTION_NR, SOURCE_CONNECTION)
                .withFilter(Expression.eq(Expression.get("lineKind"), Expression.literal("NR_SECONDARY")))
                .withProperties(
                    PropertyFactory.lineColor("#8B5CF6"),
                    PropertyFactory.lineWidth(3.0f),
                    PropertyFactory.lineDasharray(arrayOf(1.5f, 1.5f)),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
                )
        )
    }

    // 7. Resolved Neighboring Cells
    if (style.getLayer(LAYER_NEIGHBORS_CIRCLES) == null) {
        style.addLayer(
            CircleLayer(LAYER_NEIGHBORS_CIRCLES, SOURCE_NEIGHBORS).withProperties(
                PropertyFactory.circleColor("#0EA5E9"),
                PropertyFactory.circleRadius(5.5f),
                PropertyFactory.circleOpacity(0.75f),
                PropertyFactory.circleStrokeWidth(1.5f),
                PropertyFactory.circleStrokeColor("#FFFFFF")
            )
        )
    }

    // 8. Tower Uncertainty Halo for Estimated / Crowdsourced Locations
    if (style.getLayer(LAYER_ESTIMATE_RADIUS) == null) {
        style.addLayer(
            CircleLayer(LAYER_ESTIMATE_RADIUS, SOURCE_TOWERS)
                .withFilter(
                    Expression.all(
                        Expression.not(Expression.has("point_count")),
                        Expression.eq(Expression.get("isEstimated"), Expression.literal(true))
                    )
                )
                .withProperties(
                    PropertyFactory.circleColor(Expression.get("color")),
                    PropertyFactory.circleOpacity(0.16f),
                    PropertyFactory.circleRadius(19f),
                    PropertyFactory.circleStrokeWidth(1.2f),
                    PropertyFactory.circleStrokeColor(Expression.get("color")),
                    PropertyFactory.circleStrokeOpacity(0.45f)
                )
        )
    }

    // 9. Previously Visited Ring
    if (style.getLayer(LAYER_VISITED_RING) == null) {
        style.addLayer(
            CircleLayer(LAYER_VISITED_RING, SOURCE_TOWERS)
                .withFilter(
                    Expression.all(
                        Expression.not(Expression.has("point_count")),
                        Expression.eq(Expression.get("isVisited"), Expression.literal(true))
                    )
                )
                .withProperties(
                    PropertyFactory.circleColor("#38BDF8"),
                    PropertyFactory.circleOpacity(0f),
                    PropertyFactory.circleRadius(10.5f),
                    PropertyFactory.circleStrokeWidth(2.0f),
                    PropertyFactory.circleStrokeColor("#38BDF8")
                )
        )
    }

    // 10. Serving Tower Active Halo
    if (style.getLayer(LAYER_SERVING_HALO) == null) {
        style.addLayer(
            CircleLayer(LAYER_SERVING_HALO, SOURCE_TOWERS)
                .withFilter(
                    Expression.all(
                        Expression.not(Expression.has("point_count")),
                        Expression.any(
                            Expression.eq(Expression.get("isServing"), Expression.literal(true)),
                            Expression.eq(Expression.get("isSecNr"), Expression.literal(true))
                        )
                    )
                )
                .withProperties(
                    PropertyFactory.circleColor(
                        Expression.switchCase(
                            Expression.eq(Expression.get("isSecNr"), Expression.literal(true)),
                            Expression.literal("#8B5CF6"),
                            Expression.get("color")
                        )
                    ),
                    PropertyFactory.circleOpacity(0.32f),
                    PropertyFactory.circleRadius(18f),
                    PropertyFactory.circleStrokeWidth(2.4f),
                    PropertyFactory.circleStrokeColor("#FFFFFF")
                )
        )
    }

    // 11. Clustered Tower Circles + Count Labels
    if (style.getLayer(LAYER_CLUSTER_CIRCLES) == null) {
        style.addLayer(
            CircleLayer(LAYER_CLUSTER_CIRCLES, SOURCE_TOWERS)
                .withFilter(Expression.has("point_count"))
                .withProperties(
                    PropertyFactory.circleColor("#0EA5E9"),
                    PropertyFactory.circleRadius(
                        Expression.step(
                            Expression.get("point_count"),
                            Expression.literal(15f),
                            Expression.stop(25, 20f),
                            Expression.stop(100, 25f)
                        )
                    ),
                    PropertyFactory.circleOpacity(0.86f),
                    PropertyFactory.circleStrokeWidth(2f),
                    PropertyFactory.circleStrokeColor("#0F172A")
                )
        )
    }
    if (style.getLayer(LAYER_CLUSTER_COUNT) == null) {
        style.addLayer(
            SymbolLayer(LAYER_CLUSTER_COUNT, SOURCE_TOWERS)
                .withFilter(Expression.has("point_count"))
                .withProperties(
                    PropertyFactory.textField(Expression.toString(Expression.get("point_count"))),
                    PropertyFactory.textSize(12f),
                    PropertyFactory.textColor("#FFFFFF"),
                    PropertyFactory.textIgnorePlacement(true),
                    PropertyFactory.textAllowOverlap(true)
                )
        )
    }

    // 12. Unclustered Tower Markers
    if (style.getLayer(LAYER_UNCLUSTERED_TOWERS) == null) {
        style.addLayer(
            CircleLayer(LAYER_UNCLUSTERED_TOWERS, SOURCE_TOWERS)
                .withFilter(Expression.not(Expression.has("point_count")))
                .withProperties(
                    PropertyFactory.circleColor(Expression.get("color")),
                    PropertyFactory.circleRadius(
                        Expression.switchCase(
                            Expression.eq(Expression.get("isServing"), Expression.literal(true)),
                            Expression.literal(9.5f),
                            Expression.literal(6.8f)
                        )
                    ),
                    PropertyFactory.circleStrokeWidth(2.0f),
                    PropertyFactory.circleStrokeColor(
                        Expression.switchCase(
                            Expression.eq(Expression.get("isVerified"), Expression.literal(true)),
                            Expression.literal("#10B981"),
                            Expression.literal("#FFFFFF")
                        )
                    )
                )
        )
    }

    // 13. User Live GPS Position Dot + Accuracy Halo
    if (style.getLayer(LAYER_USER_GPS_HALO) == null) {
        style.addLayer(
            CircleLayer(LAYER_USER_GPS_HALO, SOURCE_USER_GPS).withProperties(
                PropertyFactory.circleColor("#38BDF8"),
                PropertyFactory.circleOpacity(0.22f),
                PropertyFactory.circleRadius(16f)
            )
        )
    }
    if (style.getLayer(LAYER_USER_GPS_DOT) == null) {
        style.addLayer(
            CircleLayer(LAYER_USER_GPS_DOT, SOURCE_USER_GPS).withProperties(
                PropertyFactory.circleColor("#38BDF8"),
                PropertyFactory.circleRadius(6.5f),
                PropertyFactory.circleStrokeWidth(2.5f),
                PropertyFactory.circleStrokeColor("#FFFFFF")
            )
        )
    }
}

/**
 * Pushes updated GeoJSON data into all MapLibre sources efficiently without recreating MapView or Style.
 */
internal fun updatePhase2MapGeoJson(
    style: Style,
    markers: List<MapTowerMarkerItem>,
    sectorWedges: List<MapSectorWedgeItem>,
    heatmapMeasurements: List<SignalMeasurementEntity>,
    heatmapMetric: HeatmapMetric,
    showHeatmap: Boolean,
    showCoverageAreas: Boolean,
    routePoints: List<RoutePointEntity>,
    routeColorMode: RouteColorMode,
    showRoutes: Boolean,
    resolvedNeighbors: List<NeighborCellMeasurement>,
    showNeighbors: Boolean,
    userGps: UserGpsState?,
    resolvedPrimaryTower: ResolvedTowerMatch?,
    resolvedSecondaryNrTower: ResolvedTowerMatch?,
    showServingLines: Boolean,
    showVisitedRing: Boolean
) {
    // Toggle layer visibility cleanly
    style.getLayer(LAYER_HEATMAP)?.setProperties(
        PropertyFactory.visibility(if (showHeatmap) Property.VISIBLE else Property.NONE)
    )
    style.getLayer(LAYER_COVERAGE_CIRCLES)?.setProperties(
        PropertyFactory.visibility(if (showCoverageAreas) Property.VISIBLE else Property.NONE)
    )
    style.getLayer(LAYER_VISITED_RING)?.setProperties(
        PropertyFactory.visibility(if (showVisitedRing) Property.VISIBLE else Property.NONE)
    )

    // 1. Towers GeoJSON
    val towerFeatures = JSONArray()
    for (m in markers) {
        towerFeatures.put(
            JSONObject().apply {
                put("type", "Feature")
                put("geometry", JSONObject().apply {
                    put("type", "Point")
                    put("coordinates", JSONArray().put(m.longitude).put(m.latitude))
                })
                put("properties", JSONObject().apply {
                    put("stationId", m.stationId)
                    put("color", m.operator.hexColor)
                    put("isServing", m.isServingStation)
                    put("isSecNr", m.isSecondaryNrServing)
                    put("isVisited", m.isPreviouslyVisited)
                    put("isVerified", m.confidence == LocationConfidence.VERIFIED_OFFICIAL || m.confidence == LocationConfidence.USER_CONFIRMED)
                    put("isEstimated", m.confidence == LocationConfidence.APP_ESTIMATED)
                })
            }
        )
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_TOWERS))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", towerFeatures).toString()
    )

    // 2. Serving Connection Lines (Primary LTE/Serving + Secondary 5G NR NSA)
    val connFeatures = JSONArray()
    if (showServingLines && userGps != null) {
        if (resolvedPrimaryTower != null) {
            connFeatures.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "LineString")
                        put("coordinates", JSONArray()
                            .put(JSONArray().put(userGps.longitude).put(userGps.latitude))
                            .put(JSONArray().put(resolvedPrimaryTower.longitude).put(resolvedPrimaryTower.latitude))
                        )
                    })
                    put("properties", JSONObject().apply {
                        put("lineKind", "PRIMARY")
                        put("color", resolvedPrimaryTower.operator.hexColor)
                    })
                }
            )
        }
        if (resolvedSecondaryNrTower != null &&
            (resolvedPrimaryTower == null || resolvedSecondaryNrTower.stationId != resolvedPrimaryTower.stationId)
        ) {
            connFeatures.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "LineString")
                        put("coordinates", JSONArray()
                            .put(JSONArray().put(userGps.longitude).put(userGps.latitude))
                            .put(JSONArray().put(resolvedSecondaryNrTower.longitude).put(resolvedSecondaryNrTower.latitude))
                        )
                    })
                    put("properties", JSONObject().apply {
                        put("lineKind", "NR_SECONDARY")
                    })
                }
            )
        }
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_CONNECTION))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", connFeatures).toString()
    )

    // 3. Resolved Neighboring Cells
    val neighborFeatures = JSONArray()
    if (showNeighbors) {
        for (n in resolvedNeighbors) {
            val lat = n.resolvedLatitude ?: continue
            val lon = n.resolvedLongitude ?: continue
            neighborFeatures.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(lon).put(lat))
                    })
                    put("properties", JSONObject().apply {
                        put("stationId", n.resolvedStationId ?: "")
                    })
                }
            )
        }
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_NEIGHBORS))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", neighborFeatures).toString()
    )

    // 4. Directional Antenna Sector Wedges (ONLY rendered where explicit/inferred azimuth exists)
    val sectorFeatures = JSONArray()
    for (w in sectorWedges) {
        val ring = JSONArray()
        ring.put(JSONArray().put(w.longitude).put(w.latitude))
        val halfBeam = w.beamwidthDegrees / 2.0
        val steps = 8
        for (i in 0..steps) {
            val bearing = (w.azimuthDegrees - halfBeam + (w.beamwidthDegrees * i / steps.toDouble()) + 360.0) % 360.0
            val (pLat, pLon) = RfSpectrumCalculator.destinationPoint(
                w.latitude, w.longitude, bearing, w.rangeMeters.toDouble()
            )
            ring.put(JSONArray().put(pLon).put(pLat))
        }
        ring.put(JSONArray().put(w.longitude).put(w.latitude))
        sectorFeatures.put(
            JSONObject().apply {
                put("type", "Feature")
                put("geometry", JSONObject().apply {
                    put("type", "Polygon")
                    put("coordinates", JSONArray().put(ring))
                })
                put("properties", JSONObject().apply {
                    put("color", w.operatorHexColor)
                    put("isServing", w.isServingSector)
                })
            }
        )
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_SECTORS))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", sectorFeatures).toString()
    )

    // 5. Recorded GPS Travel Route Segments & Clickable Handover Markers
    val routeFeatures = JSONArray()
    val handoverFeatures = JSONArray()
    if (showRoutes && routePoints.isNotEmpty()) {
        for (i in 1 until routePoints.size) {
            val a = routePoints[i - 1]
            val b = routePoints[i]
            if (a.sessionId != b.sessionId) continue
            val segColor = resolveRouteSegmentColor(b, routeColorMode)
            routeFeatures.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "LineString")
                        put("coordinates", JSONArray()
                            .put(JSONArray().put(a.longitude).put(a.latitude))
                            .put(JSONArray().put(b.longitude).put(b.latitude))
                        )
                    })
                    put("properties", JSONObject().apply {
                        put("color", segColor)
                    })
                }
            )
        }
        for (pt in routePoints) {
            if (pt.isHandoverPoint && pt.handoverEventId != null) {
                handoverFeatures.put(
                    JSONObject().apply {
                        put("type", "Feature")
                        put("geometry", JSONObject().apply {
                            put("type", "Point")
                            put("coordinates", JSONArray().put(pt.longitude).put(pt.latitude))
                        })
                        put("properties", JSONObject().apply {
                            put("eventId", pt.handoverEventId)
                        })
                    }
                )
            }
        }
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_ROUTES))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", routeFeatures).toString()
    )
    (style.getSourceAs<GeoJsonSource>(SOURCE_HANDOVERS))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", handoverFeatures).toString()
    )

    // 6. Real-Data Heatmap & Measured Coverage Points
    val heatFeatures = JSONArray()
    if (showHeatmap || showCoverageAreas) {
        for (m in heatmapMeasurements) {
            val weight = when (heatmapMetric) {
                HeatmapMetric.SIGNAL_STRENGTH -> ((m.signalDbm + 130).coerceIn(0, 75) / 75.0)
                HeatmapMetric.SIGNAL_QUALITY -> (((m.rsrq ?: -15) + 25).coerceIn(0, 25) / 25.0)
                HeatmapMetric.SINR -> (((m.sinr ?: 0) + 10).coerceIn(0, 40) / 40.0)
                HeatmapMetric.DENSITY -> 0.75
            }
            heatFeatures.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", JSONObject().apply {
                        put("type", "Point")
                        put("coordinates", JSONArray().put(m.userLongitude).put(m.userLatitude))
                    })
                    put("properties", JSONObject().apply {
                        put("weight", weight)
                        put("sigColor", RfSpectrumCalculator.signalHexColorFor(m.rat, m.signalDbm))
                    })
                }
            )
        }
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_HEATMAP))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", heatFeatures).toString()
    )

    // 7. User GPS Point
    val gpsFeatures = JSONArray()
    if (userGps != null) {
        gpsFeatures.put(
            JSONObject().apply {
                put("type", "Feature")
                put("geometry", JSONObject().apply {
                    put("type", "Point")
                    put("coordinates", JSONArray().put(userGps.longitude).put(userGps.latitude))
                })
            }
        )
    }
    (style.getSourceAs<GeoJsonSource>(SOURCE_USER_GPS))?.setGeoJson(
        JSONObject().put("type", "FeatureCollection").put("features", gpsFeatures).toString()
    )
}

private fun resolveRouteSegmentColor(point: RoutePointEntity, mode: RouteColorMode): String {
    return when (mode) {
        RouteColorMode.SIGNAL_STRENGTH -> RfSpectrumCalculator.signalHexColorFor(point.rat, point.signalDbm)
        RouteColorMode.TECHNOLOGY -> RadioAccessTech.fromCode(point.rat).hexColor
        RouteColorMode.OPERATOR -> BulgarianOperator.fromMccMnc(point.operatorMcc, point.operatorMnc).hexColor
        RouteColorMode.PHYSICAL_STATION -> {
            val key = point.stationId ?: point.compositeCellKey ?: "unknown"
            DISTINCT_ROUTE_PALETTE[abs(key.hashCode()) % DISTINCT_ROUTE_PALETTE.size]
        }
        RouteColorMode.CELLULAR_SECTOR -> {
            val key = point.compositeCellKey ?: "unknown"
            DISTINCT_ROUTE_PALETTE[abs(key.hashCode()) % DISTINCT_ROUTE_PALETTE.size]
        }
        RouteColorMode.FREQUENCY_BAND -> {
            val key = point.bandLabel ?: "unknown"
            DISTINCT_ROUTE_PALETTE[abs(key.hashCode()) % DISTINCT_ROUTE_PALETTE.size]
        }
    }
}
