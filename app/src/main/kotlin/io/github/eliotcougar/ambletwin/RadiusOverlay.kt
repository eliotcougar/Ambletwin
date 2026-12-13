package io.github.eliotcougar.ambletwin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.view.View

class RadiusOverlay : View {
    private val fillPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boundary: Path = Path()
    private val copies: Path = Path()
    private val filledArea: Path = Path()
    private val screenTransform: Matrix = Matrix()
    private var anchor: Place? = null
    private var screenAnchor: PointF? = null
    private var worldPixels = 0f
    private var complement = false

    constructor(context: Context) : super(context) {

        fillPaint.setColor(0x2E16664E)
        outlinePaint.color = 0xFF16664E.toInt()
        outlinePaint.setStyle(Paint.Style.STROKE)
        outlinePaint.setStrokeWidth(2 * getResources().getDisplayMetrics().density)
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
    }

    fun select(target: MockTarget?) {
        boundary.reset()
        screenAnchor = null
        if (target == null || !target.isRadius()) {
            anchor = null
            invalidate()
            return
        }
        val center = target.center
        val angle = target.radiusMeters / GeoCircle.EARTH_RADIUS_METERS
        // A cap larger than a hemisphere is the complement of a smaller one at the antipode.
        complement = angle > Math.PI / 2
        val anchor =
            (if (complement)
                Place(-center.latitude, GeoCircle.wrapLongitude(center.longitude + 180), "")
            else center)
        this.anchor = anchor
        val boundaryAngle = (if (complement) Math.PI - angle else angle)
        val anchorY = mercatorY(anchor.latitude)
        var previousLongitude: Double = anchor.longitude
        var firstX = 0f
        var lastX = 0f
        for (i in 0..SEGMENTS) {
            val point = GeoCircle.destination(anchor, boundaryAngle, i * (2 * Math.PI / SEGMENTS))
            previousLongitude += GeoCircle.wrapLongitude(point.longitude - previousLongitude)
            lastX = (((previousLongitude - anchor.longitude) / 360)).toFloat()
            val y = ((mercatorY(point.latitude) - anchorY)).toFloat()
            if (i == 0) {
                firstX = lastX
                boundary.moveTo(lastX, y)
            } else {
                boundary.lineTo(lastX, y)
            }
        }
        // A ring around a pole spans a full map width. Close it at that edge of the map.
        if (Math.abs(lastX - firstX) > 0.5) {
            val edgeY = ((((if (anchor.latitude >= 0) 0 else 1)) - anchorY)).toFloat()
            boundary.lineTo(lastX, edgeY)
            boundary.lineTo(firstX, edgeY)
        }
        boundary.close()
    }

    fun anchor(): Place? = anchor

    fun align(screenAnchor: PointF?, worldPixels: Float) {
        this.screenAnchor = screenAnchor
        this.worldPixels = worldPixels
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val screenAnchor = this.screenAnchor
        if (screenAnchor == null || worldPixels <= 0) {
            return
        }
        copies.rewind()
        val first = (kotlin.math.floor(-screenAnchor.x / worldPixels)).toInt() - 1
        val last = (kotlin.math.ceil((getWidth() - screenAnchor.x) / worldPixels)).toInt() + 1
        for (copy in first..last) {
            screenTransform.setScale(worldPixels, worldPixels)
            screenTransform.postTranslate(screenAnchor.x + copy * worldPixels, screenAnchor.y)
            copies.addPath(boundary, screenTransform)
        }
        if (complement) {
            filledArea.rewind()
            filledArea.setFillType(Path.FillType.EVEN_ODD)
            filledArea.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            filledArea.addPath(copies)
            canvas.drawPath(filledArea, fillPaint)
        } else {
            canvas.drawPath(copies, fillPaint)
        }
        canvas.drawPath(copies, outlinePaint)
    }

    companion object {
        private const val SEGMENTS: Int = 120
        private const val MAX_MAP_LATITUDE: Double = 85.05112878

        private fun mercatorY(latitude: Double): Double {
            val clamped = maxOf(-MAX_MAP_LATITUDE, minOf(MAX_MAP_LATITUDE, latitude))
            val angle = Math.toRadians(clamped)
            return 0.5 - Math.log(Math.tan(Math.PI / 4 + angle / 2)) / (2 * Math.PI)
        }
    }
}
