package io.github.eliotcougar.ambletwin;

import java.util.concurrent.ThreadLocalRandom;

final class GeoCircle {
    static final double EARTH_RADIUS_METERS = 6_371_008.8;
    static final double HALF_CIRCUMFERENCE_METERS = Math.PI * EARTH_RADIUS_METERS;

    private GeoCircle() {}

    record Arc(Place start, Place end, double angle, double bearing) {
        double meters() {
            return angle * EARTH_RADIUS_METERS;
        }

        Place pointAt(double meters) {
            if (meters <= 0) {
                return start;
            }
            return meters >= meters() ? end : destination(start, meters / EARTH_RADIUS_METERS, bearing);
        }

        boolean staysWithin(Place center, int radiusMeters) {
            Arc toCenter = between(start, center);
            if (toCenter.meters() > radiusMeters + 1e-5 || between(end, center).meters() > radiusMeters + 1e-5) {
                return false;
            }
            if (radiusMeters <= HALF_CIRCUMFERENCE_METERS / 2) {
                return true; // A cap no larger than a hemisphere contains the shorter arc.
            }
            // For larger caps, also check the most distant interior point on the arc.
            double bearingDifference = toCenter.bearing() - bearing;
            double centerSine = Math.sin(toCenter.angle());
            double alongArc = Math.PI + Math.atan2(centerSine * Math.cos(bearingDifference), Math.cos(toCenter.angle()));
            double crossTrack = Math.abs(centerSine * Math.sin(bearingDifference));
            double farthestMeters = (Math.PI - Math.asin(Math.min(1, crossTrack))) * EARTH_RADIUS_METERS;
            return alongArc <= 0 || alongArc >= angle || farthestMeters <= radiusMeters + 1e-5;
        }
    }

    static Arc between(Place start, Place end) {
        double from = Math.toRadians(start.latitude());
        double to = Math.toRadians(end.latitude());
        double longitude = Math.toRadians(wrapLongitude(end.longitude() - start.longitude()));
        double east = Math.cos(to) * Math.sin(longitude);
        double north = Math.cos(from) * Math.sin(to) - Math.sin(from) * Math.cos(to) * Math.cos(longitude);
        double dot = Math.sin(from) * Math.sin(to) + Math.cos(from) * Math.cos(to) * Math.cos(longitude);
        return new Arc(start, end, Math.atan2(Math.hypot(east, north), dot), Math.atan2(east, north));
    }

    static Place randomPoint(Place center, int radiusMeters) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return radialPoint(center, radiusMeters, random.nextDouble(), random.nextDouble(2 * Math.PI));
    }

    static Place radialPoint(Place center, int radiusMeters, double areaFraction, double bearing) {
        // The area of a spherical cap is proportional to sin²(angular radius / 2).
        double halfAngleSine = Math.sin(radiusMeters / EARTH_RADIUS_METERS / 2);
        double angle = 2 * Math.asin(Math.sqrt(areaFraction) * halfAngleSine);
        return destination(center, angle, bearing);
    }

    static Place destination(Place center, double angle, double bearing) {
        double latitude = Math.toRadians(center.latitude());
        double longitude = Math.toRadians(center.longitude());
        double horizontal = Math.cos(latitude) * Math.cos(angle)
                - Math.sin(latitude) * Math.cos(bearing) * Math.sin(angle);
        double east = Math.sin(bearing) * Math.sin(angle);
        double north = Math.sin(latitude) * Math.cos(angle)
                + Math.cos(latitude) * Math.cos(bearing) * Math.sin(angle);
        double targetLatitude = Math.atan2(north, Math.hypot(horizontal, east));
        return new Place(Math.toDegrees(targetLatitude),
                wrapLongitude(Math.toDegrees(longitude + Math.atan2(east, horizontal))), "");
    }

    static double wrapLongitude(double degrees) {
        return degrees - 360 * Math.floor((degrees + 180) / 360);
    }
}
