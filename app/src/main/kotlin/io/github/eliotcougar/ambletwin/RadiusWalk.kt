package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.SplittableRandom

data class RadiusWalk(val path: GeoCircle.Arc, val startedAt: Long, val intervalMillis: Long) {
    data class Fix(val point: Place, val speed: Float, val path: GeoCircle.Arc?)

    fun pointAt(now: Long): Place = path.pointAt(walkingDistance(maxOf(0, now - startedAt)))

    fun speedAt(now: Long): Float =
        if (walkingDistance(maxOf(0, now - startedAt)) < path.meters())
            (WALK_METERS_PER_SECOND).toFloat()
        else 0f

    fun needsNewLeg(now: Long, interval: Long): Boolean =
        interval != intervalMillis || now - startedAt >= intervalMillis

    fun save(context: Context, target: MockTarget, boot: Int) {
        Place.preferences(context).edit {
            putString(AREA, key(target))
            putInt(BOOT, boot)
            putLong(TIME, startedAt)
            putLong(INTERVAL, intervalMillis)
            putLong(LATITUDE, path.start.latitude.toRawBits())
            putLong(LONGITUDE, path.start.longitude.toRawBits())
            putLong(END_LATITUDE, path.end.latitude.toRawBits())
            putLong(END_LONGITUDE, path.end.longitude.toRawBits())
        }
    }

    companion object {
        private const val WALK_METERS_PER_SECOND: Double = 1.4
        private const val AREA: String = "radius_sample_area"
        private const val BOOT: String = "radius_sample_boot"
        private const val TIME: String = "radius_sample_elapsed"
        private const val LATITUDE: String = "radius_sample_latitude"
        private const val LONGITUDE: String = "radius_sample_longitude"
        private const val END_LATITUDE: String = "radius_walk_end_latitude"
        private const val END_LONGITUDE: String = "radius_walk_end_longitude"
        private const val INTERVAL: String = "radius_walk_interval"

        fun begin(target: MockTarget, start: Place, now: Long, intervalMillis: Long): RadiusWalk {
            val center = target.center
            val radius = target.radiusMeters
            var path: GeoCircle.Arc
            for (i in 0 until 16) {
                path = cappedPath(start, GeoCircle.randomPoint(center, radius), intervalMillis)
                if (path.staysWithin(center, radius)) {
                    return RadiusWalk(path, now, intervalMillis)
                }
            }
            // A shorter arc toward the center stays inside, even for radii larger than a
            // hemisphere.
            return RadiusWalk(cappedPath(start, center, intervalMillis), now, intervalMillis)
        }

        fun cappedPath(start: Place, candidate: Place, intervalMillis: Long): GeoCircle.Arc {
            val arc = GeoCircle.between(start, candidate)
            val budget = walkingDistance(intervalMillis)
            return if (arc.meters() <= budget) arc
            else GeoCircle.between(start, arc.pointAt(budget))
        }

        // Each excursion starts and ends at the road anchor, including the last partial interval.
        fun timed(
            target: MockTarget,
            seed: Long,
            interval: Long,
            elapsed: Long,
            duration: Long,
        ): Fix {
            val center = target.center
            if (elapsed >= duration || duration <= 1) {
                return Fix(center, 0f, null)
            }
            val cycle = maxOf(0, elapsed) / interval
            val start = cycle * interval
            val cycleLength = minOf(duration - start, interval)
            val half = cycleLength / 2
            val random = SplittableRandom((seed xor cycle.rotateLeft(23)))
            val candidate =
                GeoCircle.radialPoint(
                    center,
                    target.radiusMeters,
                    random.nextDouble(),
                    random.nextDouble(2 * Math.PI),
                )
            var path: GeoCircle.Arc = cappedPath(center, candidate, half)
            var offset: Long = maxOf(0, elapsed - start)
            if (offset >= half) {
                path = GeoCircle.between(path.end, center)
                offset -= half
            }
            val distance = walkingDistance(offset)
            return Fix(
                path.pointAt(distance),
                (if (distance < path.meters()) (WALK_METERS_PER_SECOND).toFloat() else 0f),
                path,
            )
        }

        private fun walkingDistance(millis: Long): Double = millis / 1000.0 * WALK_METERS_PER_SECOND

        fun restore(
            context: Context,
            target: MockTarget,
            boot: Int,
            now: Long,
            interval: Long,
        ): RadiusWalk? {
            val prefs = Place.preferences(context)
            val time = prefs.getLong(TIME, -1)
            val area = key(target)
            val savedArea = prefs.getString(AREA, "").orEmpty()
            if (
                boot < 0 ||
                    prefs.getInt(BOOT, -1) != boot ||
                    time < 0 ||
                    time > now ||
                    (area != savedArea && !savedArea.startsWith(area + ":"))
            ) {
                return null
            }
            try {
                val start = readPoint(prefs, LATITUDE, LONGITUDE)
                val oldInterval = prefs.getLong(INTERVAL, 0)
                if (
                    oldInterval == 0L &&
                        GeoCircle.between(target.center, start).meters() <=
                            target.radiusMeters + 1e-5
                ) {
                    // Existing installs saved the last fix without a destination.
                    val migrated = begin(target, start, now, interval)
                    migrated.save(context, target, boot)
                    return migrated
                }
                val path = GeoCircle.between(start, readPoint(prefs, END_LATITUDE, END_LONGITUDE))
                if (
                    oldInterval <= 0 ||
                        path.meters() > walkingDistance(oldInterval) + 1e-5 ||
                        !path.staysWithin(target.center, target.radiusMeters)
                ) {
                    return null
                }
                return RadiusWalk(path, time, oldInterval)
            } catch (invalidSample: IllegalArgumentException) {
                return null
            }
        }

        private fun readPoint(
            prefs: SharedPreferences,
            latitude: String,
            longitude: String,
        ): Place {
            return Place(
                Double.fromBits(prefs.getLong(latitude, Long.MAX_VALUE)),
                Double.fromBits(prefs.getLong(longitude, Long.MAX_VALUE)),
                "",
            )
        }

        fun clear(editor: SharedPreferences.Editor) {
            editor
                .remove(AREA)
                .remove(BOOT)
                .remove(TIME)
                .remove(LATITUDE)
                .remove(LONGITUDE)
                .remove(END_LATITUDE)
                .remove(END_LONGITUDE)
                .remove(INTERVAL)
        }

        private fun key(target: MockTarget): String =
            target.center.latitude.toString() +
                "," +
                target.center.longitude +
                "," +
                target.radiusMeters
    }
}
