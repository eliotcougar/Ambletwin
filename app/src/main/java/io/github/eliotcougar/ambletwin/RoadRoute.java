package io.github.eliotcougar.ambletwin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

final class RoadRoute {
    private final String id;
    private final Place origin;
    private final Place destination;
    private final String geometry;
    private final long durationMillis;
    private final Place first;
    private final Place last;
    private record Geometry(List<Place> points, double[] distances) {}
    private volatile Geometry decoded;

    RoadRoute(Place origin, Place destination, String geometry, long durationMillis) {
        this(UUID.randomUUID().toString(), origin, destination, geometry, durationMillis);
    }

    private RoadRoute(String id, Place origin, Place destination, String geometry, long durationMillis) {
        if (durationMillis <= 0) {
            throw new IllegalArgumentException("Invalid route duration");
        }
        this.id = id;
        this.origin = origin;
        this.destination = destination;
        this.geometry = geometry;
        this.durationMillis = Math.max(1000, durationMillis);
        // Validate saved polylines once, without allocating a Place and computing distances for every vertex.
        int[] offset = {0};
        long latitude = readDelta(geometry, offset);
        long longitude = readDelta(geometry, offset);
        first = new Place(latitude / 1e6, longitude / 1e6, "");
        boolean distinct = false;
        while (offset[0] < geometry.length()) {
            long dy = readDelta(geometry, offset);
            long dx = readDelta(geometry, offset);
            latitude += dy;
            longitude += dx;
            if (Math.abs(latitude) > 90_000_000 || Math.abs(longitude) > 180_000_000) {
                throw new IllegalArgumentException("Invalid route geometry");
            }
            distinct |= dy != 0 || dx != 0;
        }
        if (!distinct) throw new IllegalArgumentException("Route has no usable geometry");
        last = new Place(latitude / 1e6, longitude / 1e6, "");
    }

    private Geometry geometry() {
        Geometry current = decoded;
        if (current != null) return current;
        List<Place> points = decode(geometry);
        double[] distances = new double[points.size()];
        for (int i = 1; i < points.size(); i++) {
            distances[i] = distances[i - 1] + distanceBetween(points.get(i - 1), points.get(i));
        }
        current = new Geometry(points, distances);
        decoded = current;
        return current;
    }

    String id() { return id; }
    Place origin() { return origin; }
    Place destination() { return destination; }
    List<Place> points() { return geometry().points(); }

    // A weekly preview needs vertices only. Avoid retaining a playback distance table for every road.
    List<Place> previewPoints() {
        Geometry current = decoded;
        return current == null ? decode(geometry) : current.points();
    }

    Place first() { return first; }
    Place last() { return last; }
    long durationMillis() { return durationMillis; }
    double lengthMeters() {
        double[] distances = geometry().distances();
        return distances[distances.length - 1];
    }

    float speedAt(long elapsedMillis) {
        return elapsedMillis < durationMillis ? (float) (lengthMeters() * 1000 / durationMillis) : 0;
    }

    Place positionAt(long elapsedMillis) {
        if (elapsedMillis <= 0) {
            return first();
        }
        if (elapsedMillis >= durationMillis) {
            return last();
        }
        double distance = lengthMeters() * ((double) elapsedMillis / durationMillis);
        List<Place> points = points();
        double[] distances = geometry().distances();
        int end = Arrays.binarySearch(distances, distance);
        if (end >= 0) {
            return points.get(end);
        }
        end = -end - 1;
        int start = end - 1;
        Place a = points.get(start);
        Place b = points.get(end);
        double fraction = (distance - distances[start]) / (distances[end] - distances[start]);
        double longitudeDelta = GeoCircle.wrapLongitude(b.longitude() - a.longitude());
        return new Place(a.latitude() + (b.latitude() - a.latitude()) * fraction,
                GeoCircle.wrapLongitude(a.longitude() + longitudeDelta * fraction), "");
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("id", id).put("origin", coordinates(origin))
                .put("destination", coordinates(destination)).put("geometry", geometry)
                .put("durationMillis", durationMillis);
    }

    static RoadRoute fromJson(JSONObject json) throws JSONException {
        return new RoadRoute(json.getString("id"), endpoint(json.getJSONArray("origin")),
                endpoint(json.getJSONArray("destination")), json.getString("geometry"),
                json.getLong("durationMillis"));
    }

    private static JSONArray coordinates(Place place) throws JSONException {
        return new JSONArray().put(place.latitude()).put(place.longitude()).put(place.label());
    }

    private static Place endpoint(JSONArray coordinates) throws JSONException {
        return new Place(coordinates.getDouble(0), coordinates.getDouble(1), coordinates.optString(2));
    }

    private static List<Place> decode(String geometry) {
        List<Place> points = new ArrayList<>();
        long latitude = 0;
        long longitude = 0;
        int[] index = {0};
        while (index[0] < geometry.length()) {
            latitude += readDelta(geometry, index);
            longitude += readDelta(geometry, index);
            Place point = new Place(latitude / 1e6, longitude / 1e6, "");
            if (points.isEmpty() || !point.sameCoordinates(points.get(points.size() - 1))) {
                points.add(point);
            }
        }
        if (points.size() < 2) {
            throw new IllegalArgumentException("Route has fewer than two distinct points");
        }
        return Collections.unmodifiableList(points);
    }

    private static long readDelta(String encoded, int[] index) {
        long value = 0;
        for (int shift = 0; shift <= 30 && index[0] < encoded.length(); shift += 5) {
            int chunk = encoded.charAt(index[0]++) - 63;
            if (chunk < 0 || chunk > 63) {
                break;
            }
            value |= (long) (chunk & 31) << shift;
            if (chunk < 32) {
                return (value >>> 1) ^ -(value & 1);
            }
        }
        throw new IllegalArgumentException("Invalid route polyline");
    }

    private static double distanceBetween(Place a, Place b) {
        double latA = Math.toRadians(a.latitude());
        double latB = Math.toRadians(b.latitude());
        double dLon = Math.toRadians(GeoCircle.wrapLongitude(b.longitude() - a.longitude()));
        double sinLat = Math.sin((latB - latA) / 2);
        double sinLon = Math.sin(dLon / 2);
        double haversine = sinLat * sinLat + Math.cos(latA) * Math.cos(latB) * sinLon * sinLon;
        return 2 * GeoCircle.EARTH_RADIUS_METERS * Math.asin(Math.min(1, Math.sqrt(haversine)));
    }
}
