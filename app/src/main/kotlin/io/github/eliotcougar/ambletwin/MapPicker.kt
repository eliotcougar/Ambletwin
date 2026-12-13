package io.github.eliotcougar.ambletwin

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

// Constructed by AndroidView only. MapLibre projects relative to the physical left edge in every
// locale.
@SuppressLint("ViewConstructor", "RtlHardcoded")
class MapPicker : FrameLayout {
    val view: MapView
    private val radiusOverlay: RadiusOverlay
    private val savedLocations: SavedLocationOverlay
    private val marker: ImageView
    private val endMarker: TextView
    private val currentPoint: View
    private lateinit var map: MapLibreMap
    private var selected: MockTarget? = null
    private var mockPoint: Place? = null
    private var radiusPath: GeoCircle.Arc? = null
    private var radiusLine: MutableList<Place>? = null
    private var centerWhenReady = false
    private var editingRoute = false
    private var previewStart: Place? = null
    private var previewEnd: Place? = null
    private var previewRoute: RoadRoute? = null
    private var weekPaths: WeekPaths? = null
    private var fitWeekWhenReady = false

    constructor(
        context: Context,
        state: Bundle?,
        initialSelection: MockTarget?,
        onPick: (Place) -> Unit,
        onMarker: (List<String>) -> Boolean,
        onError: (Boolean) -> Unit,
    ) : super(context) {

        MapLibre.getInstance(context)
        selected = initialSelection
        centerWhenReady = initialSelection != null && initialSelection.route != null
        val options =
            MapLibreMapOptions.createFromAttributes(context)
                .textureMode(true)
                .logoEnabled(false)
                .attributionEnabled(false)
                .compassEnabled(false)
                .rotateGesturesEnabled(false)
                .tiltGesturesEnabled(false)
                .camera(
                    CameraPosition.Builder()
                        .target(
                            (if (initialSelection == null) LatLng(25.0, 0.0)
                            else mapPoint(initialSelection.center))
                        )
                        .zoom(
                            (if (initialSelection == null) 1.5 else selectionZoom(initialSelection))
                        )
                        .build()
                )
        view = MapView(context, options)
        view.setId(R.id.map)
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.onCreate(state)

        radiusOverlay = RadiusOverlay(context)
        radiusOverlay.select(initialSelection)
        addView(radiusOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        savedLocations = SavedLocationOverlay(context)
        addView(savedLocations, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        marker = ImageView(context)
        marker.setImageResource(R.drawable.ic_pin)
        marker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(marker, LayoutParams(dp(38), dp(46), (Gravity.TOP or Gravity.LEFT)))
        marker.setVisibility(INVISIBLE)

        endMarker = TextView(context)
        endMarker.setText(R.string.route_destination_marker)
        endMarker.setGravity(Gravity.CENTER)
        endMarker.setTextColor(0xFFFFFFFF.toInt())
        endMarker.setTextSize(14f)
        val endDot = GradientDrawable()
        endDot.setShape(GradientDrawable.OVAL)
        endDot.setColor(0xFF16664E.toInt())
        endDot.setStroke(dp(2), 0xFFFFFFFF.toInt())
        endMarker.setBackground(endDot)
        endMarker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        endMarker.setVisibility(INVISIBLE)
        addView(endMarker, LayoutParams(dp(28), dp(28), (Gravity.TOP or Gravity.LEFT)))

        currentPoint = View(context)
        val dot = GradientDrawable()
        dot.setShape(GradientDrawable.OVAL)
        dot.setColor(0xFFCF570E.toInt())
        dot.setStroke(dp(2), 0xFFFFFFFF.toInt())
        currentPoint.setBackground(dot)
        currentPoint.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        currentPoint.setVisibility(INVISIBLE)
        addView(currentPoint, LayoutParams(dp(16), dp(16), (Gravity.TOP or Gravity.LEFT)))

        view.addOnDidFailLoadingMapListener({ error -> onError(true) })
        view.getMapAsync({ readyMap ->
            map = readyMap
            map.addOnCameraMoveListener(this::positionMapOverlays)
            map.addOnCameraIdleListener(this::positionMapOverlays)
            map.addOnMapClickListener({ point ->
                val hits = savedLocations.at(map, point)
                if (hits.isNotEmpty() && onMarker(hits)) return@addOnMapClickListener true
                onPick(Place(point.latitude, point.wrap().longitude, ""))
                return@addOnMapClickListener true
            })
            if (centerWhenReady) {
                centerWhenReady = false
                recenter()
            }
            positionMapOverlays()
            loadStyle(onError)
        })
        addOnLayoutChangeListener({ v, l, t, r, b, ol, ot, or, ob -> positionMapOverlays() })
    }

    fun loadStyle(onError: (Boolean) -> Unit) {
        if (::map.isInitialized) {
            onError(false)
            savedLocations.resetStyle()
            map.setStyle(
                Style.Builder().fromUri(MAP_STYLE),
                { style ->
                    addPathLayers(style, WEEK_SOURCE, WEEK_COLOR, 3.5f)
                    addPathLayers(style, ROUTE_SOURCE, 0xFF16664E.toInt(), 5f)
                    addPathLayers(style, WALK_SOURCE, 0xFFCF570E.toInt(), 3.5f)
                    savedLocations.install(style)
                    drawWeek()
                    drawRoute()
                    drawRadiusPath()
                    positionMapOverlays()
                },
            )
        }
    }

    fun showSavedLocations(locations: List<LocationLibrary.Entry>) {
        savedLocations.setLocations(locations)
    }

    fun setDisplayedLocationId(id: String?) {
        savedLocations.setSelectedId(id)
    }

    fun select(target: MockTarget?, center: Boolean) {
        val before = shownRoute()
        if ((if (target == null) selected != null else !target.sameArea(selected))) {
            radiusOverlay.select(target)
            mockPoint = null
            setRadiusPath(null)
        }
        selected = target
        if (shownRoute() != before) {
            drawRoute()
        }
        if (!::map.isInitialized) {
            centerWhenReady = center && target != null
        } else if (center && target != null) {
            if (target.route != null) {
                fitRoute(target.route)
            } else {
                centerOnSelection(selectionZoom(target))
            }
        }
        positionMarker()
    }

    fun previewRoute(start: Place?, end: Place?, route: RoadRoute?, focus: Place?) {
        val before = shownRoute()
        val hideRadiusLine = !editingRoute && radiusLine != null
        editingRoute = true
        if (hideRadiusLine) {
            drawRadiusPath()
        }
        previewStart = start
        previewEnd = end
        previewRoute = route
        radiusOverlay.select(null)
        if (before != route) {
            drawRoute()
        }
        if (!::map.isInitialized) {
            centerWhenReady = true
        } else if (route != null) {
            fitRoute(route)
        } else if (focus != null) {
            map.easeCamera(CameraUpdateFactory.newLatLngZoom(mapPoint(focus), PLACE_ZOOM))
        }
        positionMarker()
    }

    fun showMockPoint(point: Place?, path: GeoCircle.Arc?) {
        mockPoint = point
        setRadiusPath(path)
        positionMarker()
    }

    private fun setRadiusPath(path: GeoCircle.Arc?) {
        if (radiusPath == path) {
            return
        }
        radiusPath = path
        radiusLine = null
        if (path != null && path.meters() > 0) {
            // Subdivide geodesics to keep long walking segments aligned with the projected path.
            val segments = maxOf(1, (Math.ceil(path.meters() / 100_000)).toInt())
            val radiusLine = ArrayList<Place>(segments + 1)
            this.radiusLine = radiusLine
            radiusLine.add(path.start)
            for (i in 1 until segments) {
                radiusLine.add(path.pointAt(path.meters() * i / segments))
            }
            radiusLine.add(path.end)
        }
        drawRadiusPath()
    }

    fun recenter() {
        val selected = this.selected
        if (!::map.isInitialized) {
            return
        }
        val route = shownRoute()
        if (route != null) {
            fitRoute(route)
        } else if (editingRoute) {
            val point = previewStart ?: previewEnd
            if (point != null) {
                map.easeCamera(CameraUpdateFactory.newLatLngZoom(mapPoint(point), PLACE_ZOOM))
            }
        } else if (radiusLine != null) {
            fitPath(requireNotNull(radiusLine))
        } else if (selected != null) {
            centerOnSelection(
                (if (selected.isRadius()) selectionZoom(selected)
                else maxOf(map.getCameraPosition().zoom, 11.0))
            )
        }
    }

    private fun shownRoute(): RoadRoute? = if (editingRoute) previewRoute else selected?.route

    private fun drawRoute() {
        val route = shownRoute()
        drawPath(ROUTE_SOURCE, route?.points())
    }

    private fun drawRadiusPath() {
        drawPath(WALK_SOURCE, (if (editingRoute) null else radiusLine))
    }

    data class WeekPaths(val lines: MultiLineString?, val bounds: LatLngBounds) {
        companion object {
            // Decode each distinct road on the preview worker. Never join separate drives.
            fun build(routes: List<RoadRoute>): WeekPaths? {
                if (routes.isEmpty()) return null
                val lines = mutableListOf<List<Point>>()
                val paths = mutableListOf<List<Place>>()
                for (route in routes) {
                    if (Thread.currentThread().isInterrupted()) return null
                    val path = route.previewPoints()
                    paths.add(path)
                    appendPath(lines, path)
                }
                return WeekPaths(MultiLineString.fromLngLats(lines), pathBounds(paths))
            }
        }
    }

    fun showWeek(paths: WeekPaths?, fit: Boolean) {
        weekPaths = paths
        fitWeekWhenReady = paths != null && fit
        drawWeek()
    }

    private fun drawWeek() {
        setLines(WEEK_SOURCE, weekPaths?.lines)
        if (fitWeekWhenReady) fitWeek()
    }

    fun fitWeek() {
        val weekPaths = this.weekPaths ?: return
        fitWeekWhenReady = !::map.isInitialized || map.getStyle() == null
        if (!fitWeekWhenReady) fitBounds(weekPaths.bounds, true)
    }

    private fun drawPath(sourceId: String, path: List<Place>?) {
        if (!::map.isInitialized || map.getStyle() == null) return
        val lines = mutableListOf<List<Point>>()
        if (path != null) appendPath(lines, path)
        setLines(sourceId, (if (path == null) null else MultiLineString.fromLngLats(lines)))
    }

    private fun setLines(sourceId: String, lines: MultiLineString?) {
        if (!::map.isInitialized || map.getStyle() == null) return
        val source = map.style?.getSourceAs<GeoJsonSource>(sourceId)
        if (source == null) return
        if (lines == null) source.setGeoJson(FeatureCollection.fromFeatures(emptyArray<Feature>()))
        else source.setGeoJson(lines)
    }

    private fun fitRoute(route: RoadRoute) {
        fitPath(route.points())
    }

    private fun fitPath(path: List<Place>) {
        fitBounds(pathBounds(listOf(path)), false)
    }

    private fun fitBounds(bounds: LatLngBounds, week: Boolean) {
        val side = minOf(dp(68), getWidth() / 5)
        val top = (if (week) minOf(dp(256), getHeight() / 3) else minOf(dp(160), getHeight() / 4))
        val bottom = minOf(dp(285), getHeight() / 3)
        map.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom))
    }

    fun zoom(closer: Boolean) {
        if (::map.isInitialized) {
            map.easeCamera(
                (if (closer) CameraUpdateFactory.zoomIn() else CameraUpdateFactory.zoomOut())
            )
        }
    }

    private fun centerOnSelection(zoom: Double) {
        val selected = this.selected
        if (::map.isInitialized && selected != null) {
            map.easeCamera(CameraUpdateFactory.newLatLngZoom(mapPoint(selected.center), zoom))
        }
    }

    private fun selectionZoom(target: MockTarget): Double {
        if (!target.isRadius()) {
            return PLACE_ZOOM
        }
        val metrics = getResources().getDisplayMetrics()
        val width = (if (getWidth() > 0) getWidth() else metrics.widthPixels)
        val height = (if (getHeight() > 0) getHeight() else metrics.heightPixels)
        val span = minOf(width * 0.80, height * 0.48) / metrics.density
        val circumference =
            2 *
                GeoCircle.HALF_CIRCUMFERENCE_METERS *
                Math.cos(Math.toRadians(mapPoint(target.center).latitude))
        val zoom =
            Math.log(span * circumference / (TILE_PIXELS * 2.0 * target.radiusMeters)) /
                Math.log(2.0)
        return zoom.coerceIn(0.0, 19.0)
    }

    private fun positionMapOverlays() {
        positionMarker()
        if (::map.isInitialized) {
            savedLocations.align(map.getProjection(), worldPixels())
        }
    }

    private fun worldPixels(): Float =
        ((TILE_PIXELS * view.getPixelRatio() * Math.pow(2.0, map.getCameraPosition().zoom)))
            .toFloat()

    private fun positionMarker() {
        val mockPoint = this.mockPoint
        if (!::map.isInitialized) {
            marker.setVisibility(INVISIBLE)
            endMarker.setVisibility(INVISIBLE)
            currentPoint.setVisibility(INVISIBLE)
            return
        }
        val projection = map.getProjection()
        val route = shownRoute()
        val start =
            (if (route != null) route.first
            else (if (editingRoute) previewStart else selected?.center))
        val end = (if (route != null) route.last else (if (editingRoute) previewEnd else null))
        marker.setVisibility((if (start == null) INVISIBLE else VISIBLE))
        if (start != null) {
            val point = projection.toScreenLocation(mapPoint(start))
            marker.setTranslationX(point.x - dp(19))
            marker.setTranslationY(point.y - dp(44))
        }
        endMarker.setVisibility((if (end == null) INVISIBLE else VISIBLE))
        if (end != null) {
            val point = projection.toScreenLocation(mapPoint(end))
            endMarker.setTranslationX(point.x - dp(14))
            endMarker.setTranslationY(point.y - dp(14))
        }
        val anchor = radiusOverlay.anchor()
        if (anchor != null) {
            radiusOverlay.align(projection.toScreenLocation(mapPoint(anchor)), worldPixels())
        }
        currentPoint.setVisibility((if (mockPoint == null || editingRoute) INVISIBLE else VISIBLE))
        if (mockPoint != null && !editingRoute) {
            val active = projection.toScreenLocation(mapPoint(mockPoint))
            currentPoint.setTranslationX(active.x - dp(8))
            currentPoint.setTranslationY(active.y - dp(8))
        }
    }

    private fun dp(size: Int): Int = Math.round(size * getResources().getDisplayMetrics().density)

    companion object {
        private const val MAP_STYLE: String = "https://tiles.openfreemap.org/styles/liberty"
        private const val MAX_MAP_LATITUDE: Double = 85.05112878
        private const val PLACE_ZOOM: Double = 15.0
        private const val TILE_PIXELS: Int = 512
        const val WEEK_COLOR: Int = 0xFF5345C2.toInt()
        private const val WEEK_SOURCE: String = "ambletwin-week"
        private const val ROUTE_SOURCE: String = "ambletwin-route"
        private const val WALK_SOURCE: String = "ambletwin-radius-walk"

        private fun addPathLayers(style: Style, source: String, color: Int, width: Float) {
            style.addSource(GeoJsonSource(source))
            style.addLayer(
                LineLayer(source + "-outline", source)
                    .withProperties(
                        PropertyFactory.lineColor(0xFFFFFFFF.toInt()),
                        PropertyFactory.lineWidth(width + 3),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
            style.addLayer(
                LineLayer(source + "-line", source)
                    .withProperties(
                        PropertyFactory.lineColor(color),
                        PropertyFactory.lineWidth(width),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
        }

        private fun appendPath(lines: MutableList<List<Point>>, path: List<Place>) {
            var line: MutableList<Point> = ArrayList()
            lines.add(line)
            var previous: Place = path[0]
            line.add(Point.fromLngLat(previous.longitude, previous.latitude))
            for (point in path.subList(1, path.size)) {
                val delta = point.longitude - previous.longitude
                if (Math.abs(delta) > 180) {
                    val meridian = (if (delta < 0) 180.0 else -180.0)
                    val longitudeDelta = GeoCircle.wrapLongitude(delta)
                    val fraction =
                        (if (longitudeDelta == 0.0) 0.0
                        else (meridian - previous.longitude) / longitudeDelta)
                    val latitude =
                        previous.latitude + (point.latitude - previous.latitude) * fraction
                    line.add(Point.fromLngLat(meridian, latitude))
                    line = ArrayList()
                    lines.add(line)
                    line.add(Point.fromLngLat(-meridian, latitude))
                }
                line.add(Point.fromLngLat(point.longitude, point.latitude))
                previous = point
            }
        }

        private fun pathBounds(paths: List<List<Place>>): LatLngBounds {
            val first = mapPoint(paths[0][0])
            var north: Double = first.latitude
            var south = north
            var west: Double = first.longitude
            var east = west
            for (path in paths) {
                // Unwrap each independent road near the current bounds, including date line
                // crossings.
                var longitude: Double = (west + east) / 2
                for (point in path) {
                    val latitude = minOf(MAX_MAP_LATITUDE, maxOf(-MAX_MAP_LATITUDE, point.latitude))
                    north = maxOf(north, latitude)
                    south = minOf(south, latitude)
                    longitude += GeoCircle.wrapLongitude(point.longitude - longitude)
                    west = minOf(west, longitude)
                    east = maxOf(east, longitude)
                }
            }
            return LatLngBounds.from(north, east, south, west)
        }

        fun mapPoint(place: Place): LatLng {
            val latitude = minOf(MAX_MAP_LATITUDE, maxOf(-MAX_MAP_LATITUDE, place.latitude))
            return LatLng(latitude, place.longitude)
        }
    }
}
