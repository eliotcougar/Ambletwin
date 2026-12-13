package io.github.eliotcougar.ambletwin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.createBitmap
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Projection
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

class SavedLocationOverlay : View {
    private enum class Symbol {
        POINT,
        RADIUS,
        ROUTE,
    }

    private data class Marker(val id: String, val coordinate: LatLng, val symbol: Symbol)

    private val white: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val background: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density: Float
    private val iconRadius: Float
    private var markers: List<Marker> = emptyList()
    private var selectedId: String? = null
    private var source: GeoJsonSource? = null
    private var layer: SymbolLayer? = null
    private var projection: Projection? = null
    private var worldWidth = 0f

    constructor(context: Context) : super(context) {

        density = getResources().getDisplayMetrics().density
        iconRadius = 12 * density
        white.color = 0xFFFFFFFF.toInt()
        background.color = 0xFF465A61.toInt()
        stroke.color = 0xFFFFFFFF.toInt()
        stroke.setStyle(Paint.Style.STROKE)
        stroke.setStrokeCap(Paint.Cap.ROUND)
        stroke.setStrokeWidth(1.5f * density)
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
    }

    fun setLocations(locations: List<LocationLibrary.Entry>) {
        val updated: MutableList<Marker> = ArrayList(locations.size)
        for (entry in locations) {
            val target = entry.target
            if (target == null) {
                continue
            }
            val symbol =
                (if (target.route != null) Symbol.ROUTE
                else (if (target.isRadius()) Symbol.RADIUS else Symbol.POINT))
            updated.add(Marker(entry.id, MapPicker.mapPoint(target.center), symbol))
        }
        if (updated != markers) {
            markers = updated
            publish()
        }
    }

    fun setSelectedId(id: String?) {
        if (id != selectedId) {
            selectedId = id
            filter()
        }
    }

    fun resetStyle() {
        source = null
        layer = null
        setVisibility(VISIBLE)
    }

    fun install(style: Style) {
        for (symbol in Symbol.entries) {
            val size = Math.round(iconRadius * 2)
            val bitmap = createBitmap(size, size)
            bitmap.density = resources.displayMetrics.densityDpi
            drawIcon(Canvas(bitmap), iconRadius, iconRadius, symbol)
            style.addImage(SOURCE + symbol, bitmap)
        }
        source = GeoJsonSource(SOURCE)
        style.addSource(requireNotNull(source))
        layer =
            SymbolLayer(LAYER, SOURCE)
                .withProperties(
                    PropertyFactory.iconImage(Expression.get("icon")),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                )
        style.addLayer(requireNotNull(layer))
        publish()
        filter()
        setVisibility(INVISIBLE)
    }

    private fun publish() {
        if (source == null) {
            invalidate()
            return
        }
        val features: MutableList<Feature> = ArrayList(markers.size)
        for (marker in markers) {
            val location = marker.coordinate
            val feature =
                Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude))
            feature.addStringProperty("key", marker.id)
            feature.addStringProperty("icon", SOURCE + marker.symbol)
            features.add(feature)
        }
        source?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun filter() {
        if (layer == null) {
            invalidate()
        } else {
            layer?.setFilter(
                Expression.neq(Expression.get("key"), Expression.literal((selectedId.orEmpty())))
            )
        }
    }

    fun at(map: MapLibreMap, coordinate: LatLng): List<String> {
        val projection = this.projection
        val tap = map.getProjection().toScreenLocation(coordinate)
        val hits = mutableListOf<String>()
        if (layer != null) {
            val edge = 8 * density
            val area = RectF(tap.x - edge, tap.y - edge, tap.x + edge, tap.y + edge)
            for (feature in map.queryRenderedFeatures(area, LAYER)) {
                val id = feature.getStringProperty("key")
                if (!hits.contains(id) && id != selectedId) hits.add(id)
            }
        } else if (projection != null && worldWidth > 0) {
            // Keep the icons usable when the base style is offline.
            for (marker in markers) {
                if ((marker.id == selectedId)) continue
                val point = projection.toScreenLocation(marker.coordinate)
                val x = Math.IEEEremainder((point.x - tap.x).toDouble(), worldWidth.toDouble())
                if (Math.hypot(x, (point.y - tap.y).toDouble()) <= 20 * density) hits.add(marker.id)
            }
        }
        return hits
    }

    fun align(projection: Projection, worldWidth: Float) {
        if (layer != null) return
        this.projection = projection
        this.worldWidth = worldWidth
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val projection = this.projection
        if (projection == null || worldWidth <= 0) {
            return
        }
        val right = getWidth() + iconRadius
        val bottom = getHeight() + iconRadius
        for (marker in markers) {
            if ((marker.id == selectedId)) {
                continue
            }
            val point = projection.toScreenLocation(marker.coordinate)
            if (point.y < -iconRadius || point.y >= bottom) {
                continue
            }
            // The map can show multiple world copies with rotation and tilt disabled.
            var x = point.x - kotlin.math.floor((point.x + iconRadius) / worldWidth) * worldWidth
            while (x < right) {
                drawIcon(canvas, x, point.y, marker.symbol)

                x += worldWidth
            }
        }
    }

    private fun drawIcon(canvas: Canvas, x: Float, y: Float, symbol: Symbol) {
        canvas.drawCircle(x, y, iconRadius, white)
        canvas.drawCircle(x, y, iconRadius - 1.5f * density, background)
        when (symbol) {
            Symbol.POINT -> canvas.drawCircle(x, y, 3 * density, white)
            Symbol.RADIUS -> {
                canvas.drawCircle(x, y, 5 * density, stroke)
                canvas.drawCircle(x, y, 1.5f * density, white)
            }
            Symbol.ROUTE -> {
                val startX = x - 4 * density
                val startY = y + 4 * density
                val endX = x + 4 * density
                val endY = y - 4 * density
                canvas.drawLine(startX, startY, x, endY, stroke)
                canvas.drawLine(x, endY, endX, endY, stroke)
                canvas.drawCircle(startX, startY, 2 * density, white)
                canvas.drawCircle(endX, endY, 2 * density, white)
            }
        }
    }

    companion object {
        private const val SOURCE: String = "ambletwin-saved"
        private const val LAYER: String = "ambletwin-markers"
    }
}
