package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

record MockTarget(Place center, int radiusMeters, RoadRoute route) {
    static final int MAX_RADIUS_METERS = (int) GeoCircle.HALF_CIRCUMFERENCE_METERS;
    private static final String RADIUS_METERS = "selection_radius_m";
    private static final String ROUTE = "selection_route";

    MockTarget(Place center, int radiusMeters) {
        this(center, radiusMeters, null);
    }

    MockTarget {
        if (radiusMeters < 0 || radiusMeters > MAX_RADIUS_METERS
                || (route != null && (radiusMeters != 0 || !center.sameCoordinates(route.first())))) {
            throw new IllegalArgumentException("Invalid target geometry");
        }
    }

    boolean isRadius() {
        return radiusMeters > 0;
    }

    boolean sameArea(MockTarget other) {
        return other != null && radiusMeters == other.radiusMeters
                && center.sameCoordinates(other.center)
                && Objects.equals(route == null ? null : route.id(), other.route == null ? null : other.route.id());
    }

    static MockTarget load(Context context) {
        Place center = Place.load(context);
        if (center == null) {
            return null;
        }
        SharedPreferences prefs = Place.preferences(context);
        String savedRoute = prefs.getString(ROUTE, null);
        try {
            RoadRoute route = savedRoute == null ? null : RoadRoute.fromJson(new JSONObject(savedRoute));
            return new MockTarget(center, prefs.getInt(RADIUS_METERS, 0), route);
        } catch (JSONException | IllegalArgumentException error) {
            Log.w("Ambletwin", "Could not read the selected route", error);
            return null;
        }
    }

    static void clear(SharedPreferences.Editor editor) {
        editor.remove("latitude").remove("longitude").remove("label").remove(RADIUS_METERS).remove(ROUTE);
    }

    void writeTo(SharedPreferences.Editor editor) {
        center.writeTo(editor);
        editor.putInt(RADIUS_METERS, radiusMeters);
        if (route == null) {
            editor.remove(ROUTE);
        } else {
            try {
                editor.putString(ROUTE, route.toJson().toString());
            } catch (JSONException error) {
                throw new IllegalStateException("Could not encode a valid route", error);
            }
        }
    }
}
