package io.github.eliotcougar.ambletwin

import java.util.Arrays
import java.util.Collections
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

class RoadRoute
private constructor(
    val id: String,
    val origin: Place,
    val destination: Place,
    private val geometry: String,
    durationMillis: Long,
) {
    val durationMillis: Long
    val first: Place
    val last: Place

    private data class Geometry(val points: List<Place>, val distances: DoubleArray)

    private @Volatile var decoded: Geometry? = null

    constructor(
        origin: Place,
        destination: Place,
        geometry: String,
        durationMillis: Long,
    ) : this(UUID.randomUUID().toString(), origin, destination, geometry, durationMillis) {}

    init {
        require(durationMillis > 0) { "Invalid route duration" }
        this.durationMillis = durationMillis.coerceAtLeast(1000L)
        // Validate saved polylines once, without allocating a Place and computing distances for
        // every vertex.
        val offset = intArrayOf(0)
        var latitude: Long = readDelta(geometry, offset)
        var longitude: Long = readDelta(geometry, offset)
        first = Place(latitude / 1e6, longitude / 1e6, "")
        var distinct = false
        while (offset[0] < geometry.length) {
            val dy = readDelta(geometry, offset)
            val dx = readDelta(geometry, offset)
            latitude += dy
            longitude += dx
            if (Math.abs(latitude) > 90_000_000 || Math.abs(longitude) > 180_000_000) {
                throw IllegalArgumentException("Invalid route geometry")
            }
            distinct = distinct || dy != 0L || dx != 0L
        }
        if (!distinct) throw IllegalArgumentException("Route has no usable geometry")
        last = Place(latitude / 1e6, longitude / 1e6, "")
    }

    private fun geometry(): Geometry {
        decoded?.let {
            return it
        }
        val points = decode(geometry)
        val distances = DoubleArray(points.size)
        for (i in 1 until points.size) {
            distances[i] = distances[i - 1] + distanceBetween(points[i - 1], points[i])
        }
        return Geometry(points, distances).also { decoded = it }
    }

    fun points(): List<Place> = geometry().points

    // A weekly preview needs vertices only. Avoid retaining a playback distance table for every
    // road.
    fun previewPoints(): List<Place> {
        val current = decoded
        return if (current == null) decode(geometry) else current.points
    }

    fun lengthMeters(): Double {
        val distances = geometry().distances
        return distances[distances.size - 1]
    }

    fun speedAt(elapsedMillis: Long): Float =
        if (elapsedMillis < durationMillis) ((lengthMeters() * 1000 / durationMillis)).toFloat()
        else 0f

    fun positionAt(elapsedMillis: Long): Place {
        if (elapsedMillis <= 0) {
            return first
        }
        if (elapsedMillis >= durationMillis) {
            return last
        }
        val distance = lengthMeters() * ((elapsedMillis).toDouble() / durationMillis)
        val points = points()
        val distances = geometry().distances
        var end: Int = Arrays.binarySearch(distances, distance)
        if (end >= 0) {
            return points[end]
        }
        end = -end - 1
        val start = end - 1
        val a = points[start]
        val b = points[end]
        val fraction = (distance - distances[start]) / (distances[end] - distances[start])
        val longitudeDelta = GeoCircle.wrapLongitude(b.longitude - a.longitude)
        return Place(
            a.latitude + (b.latitude - a.latitude) * fraction,
            GeoCircle.wrapLongitude(a.longitude + longitudeDelta * fraction),
            "",
        )
    }

    fun toJson(): JSONObject =
        JSONObject()
            .put("id", id)
            .put("origin", coordinates(origin))
            .put("destination", coordinates(destination))
            .put("geometry", geometry)
            .put("durationMillis", durationMillis)

    companion object {
        fun fromJson(json: JSONObject): RoadRoute {
            return RoadRoute(
                json.getString("id"),
                endpoint(json.getJSONArray("origin")),
                endpoint(json.getJSONArray("destination")),
                json.getString("geometry"),
                json.getLong("durationMillis"),
            )
        }

        private fun coordinates(place: Place): JSONArray =
            JSONArray().put(place.latitude).put(place.longitude).put(place.label)

        private fun endpoint(coordinates: JSONArray): Place =
            Place(coordinates.getDouble(0), coordinates.getDouble(1), coordinates.optString(2))

        private fun decode(geometry: String): List<Place> {
            val points = mutableListOf<Place>()
            var latitude = 0L
            var longitude = 0L
            val index = intArrayOf(0)
            while (index[0] < geometry.length) {
                latitude += readDelta(geometry, index)
                longitude += readDelta(geometry, index)
                val point = Place(latitude / 1e6, longitude / 1e6, "")
                if (points.isEmpty() || !point.sameCoordinates(points[points.size - 1])) {
                    points.add(point)
                }
            }
            if (points.size < 2) {
                throw IllegalArgumentException("Route has fewer than two distinct points")
            }
            return Collections.unmodifiableList(points)
        }

        private fun readDelta(encoded: String, index: IntArray): Long {
            var value = 0L
            for (shift in 0..30 step 5) {
                if (index[0] >= encoded.length) break

                val chunk = encoded[index[0]++].code - 63
                if (chunk < 0 || chunk > 63) {
                    break
                }
                value = value or ((((chunk and 31))).toLong() shl shift)
                if (chunk < 32) {
                    return (((value ushr 1)) xor -((value and 1)))
                }
            }
            throw IllegalArgumentException("Invalid route polyline")
        }

        private fun distanceBetween(a: Place, b: Place): Double {
            val latA = Math.toRadians(a.latitude)
            val latB = Math.toRadians(b.latitude)
            val dLon = Math.toRadians(GeoCircle.wrapLongitude(b.longitude - a.longitude))
            val sinLat = Math.sin((latB - latA) / 2)
            val sinLon = Math.sin(dLon / 2)
            val haversine = sinLat * sinLat + Math.cos(latA) * Math.cos(latB) * sinLon * sinLon
            return 2 * GeoCircle.EARTH_RADIUS_METERS * Math.asin(minOf(1.0, Math.sqrt(haversine)))
        }
    }
}
