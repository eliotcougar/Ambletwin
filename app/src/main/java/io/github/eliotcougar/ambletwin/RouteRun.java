package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;

final class RouteRun {
    private static final String ROUTE = "route_run_id";
    private static final String BOOT = "route_run_boot";
    private static final String START = "route_run_started";

    private RouteRun() {}

    static long begin(Context context, RoadRoute route, String occurrence, int boot, long now) {
        SharedPreferences prefs = Place.preferences(context);
        String key = occurrence == null ? route.id() : route.id() + ":" + occurrence;
        long start = prefs.getLong(START, -1);
        if (boot >= 0 && prefs.getInt(BOOT, -1) == boot && start >= 0 && start <= now
                && key.equals(prefs.getString(ROUTE, null))) {
            return start;
        }
        prefs.edit().putString(ROUTE, key).putInt(BOOT, boot).putLong(START, now).apply();
        return now;
    }

    static void clear(SharedPreferences.Editor editor) {
        editor.remove(ROUTE).remove(BOOT).remove(START);
    }
}
