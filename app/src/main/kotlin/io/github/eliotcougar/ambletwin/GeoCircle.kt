package io.github.eliotcougar.ambletwin

import java.util.concurrent.ThreadLocalRandom

object GeoCircle {
    const val EARTH_RADIUS_METERS: Double = 6_371_008.8
    const val HALF_CIRCUMFERENCE_METERS: Double = Math.PI * EARTH_RADIUS_METERS

    data class Arc(val start: Place, val end: Place, val angle: Double, val bearing: Double) {
        fun meters(): Double = angle * EARTH_RADIUS_METERS

        fun pointAt(meters: Double): Place {
            if (meters <= 0) {
                return start
            }
            return if (meters >= meters()) end
            else destination(start, meters / EARTH_RADIUS_METERS, bearing)
        }

        fun staysWithin(center: Place, radiusMeters: Int): Boolean {
            val toCenter = between(start, center)
            if (
                toCenter.meters() > radiusMeters + 1e-5 ||
                    between(end, center).meters() > radiusMeters + 1e-5
            ) {
                return false
            }
            if (radiusMeters <= HALF_CIRCUMFERENCE_METERS / 2) {
                return true // A cap no larger than a hemisphere contains the shorter arc.
            }
            // For larger caps, also check the most distant interior point on the arc.
            val bearingDifference = toCenter.bearing - bearing
            val centerSine = Math.sin(toCenter.angle)
            val alongArc =
                Math.PI +
                    Math.atan2(centerSine * Math.cos(bearingDifference), Math.cos(toCenter.angle))
            val crossTrack = Math.abs(centerSine * Math.sin(bearingDifference))
            val farthestMeters = (Math.PI - Math.asin(minOf(1.0, crossTrack))) * EARTH_RADIUS_METERS
            return alongArc <= 0 || alongArc >= angle || farthestMeters <= radiusMeters + 1e-5
        }
    }

    fun between(start: Place, end: Place): Arc {
        val from = Math.toRadians(start.latitude)
        val to = Math.toRadians(end.latitude)
        val longitude = Math.toRadians(wrapLongitude(end.longitude - start.longitude))
        val east = Math.cos(to) * Math.sin(longitude)
        val north =
            Math.cos(from) * Math.sin(to) - Math.sin(from) * Math.cos(to) * Math.cos(longitude)
        val dot =
            Math.sin(from) * Math.sin(to) + Math.cos(from) * Math.cos(to) * Math.cos(longitude)
        return Arc(start, end, Math.atan2(Math.hypot(east, north), dot), Math.atan2(east, north))
    }

    fun randomPoint(center: Place, radiusMeters: Int): Place {
        val random = ThreadLocalRandom.current()
        return radialPoint(
            center,
            radiusMeters,
            random.nextDouble(),
            random.nextDouble(2 * Math.PI),
        )
    }

    fun radialPoint(
        center: Place,
        radiusMeters: Int,
        areaFraction: Double,
        bearing: Double,
    ): Place {
        // The area of a spherical cap is proportional to sin²(angular radius / 2).
        val halfAngleSine = Math.sin(radiusMeters / EARTH_RADIUS_METERS / 2)
        val angle = 2 * Math.asin(Math.sqrt(areaFraction) * halfAngleSine)
        return destination(center, angle, bearing)
    }

    fun destination(center: Place, angle: Double, bearing: Double): Place {
        val latitude = Math.toRadians(center.latitude)
        val longitude = Math.toRadians(center.longitude)
        val horizontal =
            Math.cos(latitude) * Math.cos(angle) -
                Math.sin(latitude) * Math.cos(bearing) * Math.sin(angle)
        val east = Math.sin(bearing) * Math.sin(angle)
        val north =
            Math.sin(latitude) * Math.cos(angle) +
                Math.cos(latitude) * Math.cos(bearing) * Math.sin(angle)
        val targetLatitude = Math.atan2(north, Math.hypot(horizontal, east))
        return Place(
            Math.toDegrees(targetLatitude),
            wrapLongitude(Math.toDegrees(longitude + Math.atan2(east, horizontal))),
            "",
        )
    }

    fun wrapLongitude(degrees: Double): Double = degrees - 360 * Math.floor((degrees + 180) / 360)
}
