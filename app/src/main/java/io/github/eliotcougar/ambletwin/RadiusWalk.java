package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.SplittableRandom;

record RadiusWalk(GeoCircle.Arc path, long startedAt, long intervalMillis) {
    record Fix(Place point, float speed, GeoCircle.Arc path) {}
    private static final double WALK_METERS_PER_SECOND = 1.4;
    private static final String AREA = "radius_sample_area";
    private static final String BOOT = "radius_sample_boot";
    private static final String TIME = "radius_sample_elapsed";
    private static final String LATITUDE = "radius_sample_latitude";
    private static final String LONGITUDE = "radius_sample_longitude";
    private static final String END_LATITUDE = "radius_walk_end_latitude";
    private static final String END_LONGITUDE = "radius_walk_end_longitude";
    private static final String INTERVAL = "radius_walk_interval";

    static RadiusWalk begin(MockTarget target, Place start, long now, long intervalMillis) {
        Place center = target.center();
        int radius = target.radiusMeters();
        GeoCircle.Arc path;
        for (int i = 0; i < 16; i++) {
            path = cappedPath(start, GeoCircle.randomPoint(center, radius), intervalMillis);
            if (path.staysWithin(center, radius)) {
                return new RadiusWalk(path, now, intervalMillis);
            }
        }
        // A shorter arc toward the center stays inside, even for radii larger than a hemisphere.
        return new RadiusWalk(cappedPath(start, center, intervalMillis), now, intervalMillis);
    }

    static GeoCircle.Arc cappedPath(Place start, Place candidate, long intervalMillis) {
        GeoCircle.Arc arc = GeoCircle.between(start, candidate);
        double budget = walkingDistance(intervalMillis);
        return arc.meters() <= budget ? arc : GeoCircle.between(start, arc.pointAt(budget));
    }

    // Each excursion starts and ends at the road anchor, including the last partial interval.
    static Fix timed(MockTarget target, long seed, long interval, long elapsed, long duration) {
        Place center = target.center();
        if (elapsed >= duration || duration <= 1) {
            return new Fix(center, 0, null);
        }
        long cycle = Math.max(0, elapsed) / interval;
        long start = cycle * interval;
        long cycleLength = Math.min(duration - start, interval);
        long half = cycleLength / 2;
        SplittableRandom random = new SplittableRandom(seed ^ Long.rotateLeft(cycle, 23));
        Place candidate = GeoCircle.radialPoint(center, target.radiusMeters(), random.nextDouble(), random.nextDouble(2 * Math.PI));
        GeoCircle.Arc path = cappedPath(center, candidate, half);
        long offset = Math.max(0, elapsed - start);
        if (offset >= half) {
            path = GeoCircle.between(path.end(), center);
            offset -= half;
        }
        double distance = walkingDistance(offset);
        return new Fix(path.pointAt(distance), distance < path.meters() ? (float) WALK_METERS_PER_SECOND : 0, path);
    }

    Place pointAt(long now) {
        return path.pointAt(walkingDistance(Math.max(0, now - startedAt)));
    }

    float speedAt(long now) {
        return walkingDistance(Math.max(0, now - startedAt)) < path.meters() ? (float) WALK_METERS_PER_SECOND : 0;
    }

    boolean needsNewLeg(long now, long interval) {
        return interval != intervalMillis || now - startedAt >= intervalMillis;
    }

    private static double walkingDistance(long millis) {
        return millis / 1000.0 * WALK_METERS_PER_SECOND;
    }

    static RadiusWalk restore(Context context, MockTarget target, int boot, long now, long interval) {
        SharedPreferences prefs = Place.preferences(context);
        long time = prefs.getLong(TIME, -1);
        String area = key(target);
        String savedArea = prefs.getString(AREA, "");
        if (boot < 0 || prefs.getInt(BOOT, -1) != boot || time < 0 || time > now
                || (!area.equals(savedArea) && !savedArea.startsWith(area + ":"))) {
            return null;
        }
        try {
            Place start = readPoint(prefs, LATITUDE, LONGITUDE);
            long oldInterval = prefs.getLong(INTERVAL, 0);
            if (oldInterval == 0 && GeoCircle.between(target.center(), start).meters() <= target.radiusMeters() + 1e-5) {
                // Existing installs saved the last fix without a destination.
                RadiusWalk migrated = begin(target, start, now, interval);
                migrated.save(context, target, boot);
                return migrated;
            }
            GeoCircle.Arc path = GeoCircle.between(start, readPoint(prefs, END_LATITUDE, END_LONGITUDE));
            if (oldInterval <= 0 || path.meters() > walkingDistance(oldInterval) + 1e-5
                    || !path.staysWithin(target.center(), target.radiusMeters())) {
                return null;
            }
            return new RadiusWalk(path, time, oldInterval);
        } catch (IllegalArgumentException invalidSample) {
            return null;
        }
    }

    private static Place readPoint(SharedPreferences prefs, String latitude, String longitude) {
        return new Place(Double.longBitsToDouble(prefs.getLong(latitude, Long.MAX_VALUE)),
                Double.longBitsToDouble(prefs.getLong(longitude, Long.MAX_VALUE)), "");
    }

    void save(Context context, MockTarget target, int boot) {
        Place.preferences(context).edit()
                .putString(AREA, key(target))
                .putInt(BOOT, boot)
                .putLong(TIME, startedAt)
                .putLong(INTERVAL, intervalMillis)
                .putLong(LATITUDE, Double.doubleToRawLongBits(path.start().latitude()))
                .putLong(LONGITUDE, Double.doubleToRawLongBits(path.start().longitude()))
                .putLong(END_LATITUDE, Double.doubleToRawLongBits(path.end().latitude()))
                .putLong(END_LONGITUDE, Double.doubleToRawLongBits(path.end().longitude()))
                .apply();
    }

    static void clear(SharedPreferences.Editor editor) {
        editor.remove(AREA).remove(BOOT).remove(TIME).remove(LATITUDE).remove(LONGITUDE)
                .remove(END_LATITUDE).remove(END_LONGITUDE).remove(INTERVAL);
    }

    private static String key(MockTarget target) {
        return target.center().latitude() + "," + target.center().longitude()
                + "," + target.radiusMeters();
    }
}
