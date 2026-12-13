package io.github.eliotcougar.ambletwin

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

class GeoidGrid {
    private val offsets: ShortArray

    private constructor(offsets: ShortArray) {
        this.offsets = offsets
    }

    fun offsetMeters(point: Place): Double {
        // The public grid starts at 90°S, 180°W, with a node every 0.25°.
        val x = (GeoCircle.wrapLongitude(point.longitude) + 180) * 4
        val y = (point.latitude + 90) * 4
        val left = minOf((x).toInt(), COLUMNS - 1)
        val right = (left + 1) % COLUMNS
        val south = (y).toInt()
        val north = minOf(south + 1, ROWS - 1)
        val lower =
            interpolate(
                offsets[south * COLUMNS + left].toDouble(),
                offsets[south * COLUMNS + right].toDouble(),
                x - left,
            )
        val upper =
            interpolate(
                offsets[north * COLUMNS + left].toDouble(),
                offsets[north * COLUMNS + right].toDouble(),
                x - left,
            )
        return interpolate(lower, upper, y - south) / 100
    }

    companion object {
        const val ASSET: String = "elevation/egm96-centimeters.bin"
        private const val COLUMNS: Int = 1440
        private const val ROWS: Int = 721

        fun read(stream: InputStream): GeoidGrid {
            DataInputStream(BufferedInputStream(stream)).use { input ->
                val offsets = ShortArray(ROWS * COLUMNS)
                for (i in offsets.indices) {
                    offsets[i] = input.readShort()
                }
                if (input.read() != -1) {
                    throw IOException("Unexpected EGM96 grid size")
                }
                return GeoidGrid(offsets)
            }
        }

        fun interpolate(a: Double, b: Double, fraction: Double): Double = a + (b - a) * fraction
    }
}
