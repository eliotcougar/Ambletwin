package io.github.eliotcougar.ambletwin
object TerrainTile {
    const val ZOOM: Int = 13
    const val SIZE: Int = 256
    private const val TILES: Int = (1 shl ZOOM)
    private const val MAX_LATITUDE: Double = 85.05112878

    data class Key(val x: Int, val y: Int)

    data class Pixel(val tile: Key, val x: Double, val y: Double)

    fun pixelAt(point: Place): Pixel? {
        if (Math.abs(point.latitude) > MAX_LATITUDE) {
            return null
        }
        val latitude = Math.toRadians(point.latitude)
        val x = (GeoCircle.wrapLongitude(point.longitude) + 180) / 360 * TILES
        val mercator = Math.log(Math.tan(latitude) + 1 / Math.cos(latitude))
        val y = (1 - mercator / Math.PI) / 2 * TILES
        val tileX = minOf(TILES - 1, (x).toInt())
        val tileY = minOf(TILES - 1, maxOf(0, (y).toInt()))
        // Account for pixel centers and use the nearest edge pixel at tile boundaries.
        return Pixel(
            Key(tileX, tileY),
            limitPixel((x - tileX) * SIZE - 0.5),
            limitPixel((y - tileY) * SIZE - 0.5),
        )
    }

    fun metersAt(colors: IntArray, pixel: Pixel): Double {
        val left = (pixel.x).toInt()
        val top = (pixel.y).toInt()
        val right = minOf(left + 1, SIZE - 1)
        val bottom = minOf(top + 1, SIZE - 1)
        val dx = pixel.x - left
        val dy = pixel.y - top
        val north =
            GeoidGrid.interpolate(
                meters(colors[top * SIZE + left]),
                meters(colors[top * SIZE + right]),
                dx,
            )
        val south =
            GeoidGrid.interpolate(
                meters(colors[bottom * SIZE + left]),
                meters(colors[bottom * SIZE + right]),
                dx,
            )
        return GeoidGrid.interpolate(north, south, dy)
    }

    private fun limitPixel(pixel: Double): Double = pixel.coerceIn(0.0, (SIZE - 1).toDouble())

    private fun meters(color: Int): Double {
        val value = ((color and 0x00ffffff)) / 256.0 - 32768
        return if (((color ushr 24)) == 0 || value < -11_100 || value > 9000) Double.NaN else value
    }
}
