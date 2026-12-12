package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class FlexibleRoads implements VisitPlanner.Roads {
    static final String PATHS = "flexible_roads";
    static final String ZONES = "flexible_zones";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Set<Runnable> OBSERVERS = new HashSet<>();
    private static final VisitPlanner.Transit AT_LOCATION = new VisitPlanner.Transit(null);
    private static boolean preparing;
    private static volatile int generation;
    private static boolean refreshRequested;
    private static boolean failed;
    private static int attemptedRevision;
    private static LocalDate attemptedDay;
    private static int version;
    static int version() { return version; }
    private static int completed;
    private static int total;

    private record Coord(double lat, double lon) {
        Coord(Place place) { this(place.latitude() == 0 ? 0 : place.latitude(), place.longitude() == 0 ? 0 : place.longitude()); }
        Place place() { return new Place(lat, lon, ""); }
        JSONObject json() throws JSONException { return new JSONObject().put("lat", lat).put("lon", lon); }
        static Coord read(JSONObject item) throws JSONException { return new Coord(item.getDouble("lat"), item.getDouble("lon")); }
    }

    private record Edge(Coord origin, Coord destination) {
        Edge(Place origin, Place destination) { this(new Coord(origin), new Coord(destination)); }
    }

    private final int cacheRevision;
    int cacheRevision() { return cacheRevision; }

    private final Map<Edge, RoadRoute> paths = new LinkedHashMap<>(); // A null path is a confirmed unavailable edge.
    private final Map<Coord, ZoneId> zones = new LinkedHashMap<>();
    private final Set<Edge> needed = new HashSet<>();
    private boolean unroutable;

    FlexibleRoads(Context context, SchedulePlan fixed) {
        var prefs = Place.preferences(context);
        String encoded = prefs.getString(PATHS, "[]");
        String encodedZones = prefs.getString(ZONES, "[]");
        cacheRevision = java.util.Objects.hash(encoded, encodedZones);
        Cached cached = snapshot;
        if (cached != null && cached.paths().equals(encoded) && cached.zones().equals(encodedZones)) {
            paths.putAll(cached.routes());
            zones.putAll(cached.timeZones());
        } else {
            readCache(encoded, encodedZones);
            snapshot = new Cached(encoded, encodedZones, new LinkedHashMap<>(paths), new LinkedHashMap<>(zones));
        }
        if (fixed == null) return;
        for (SchedulePlan.Drive drive : fixed.drives().values()) {
            for (RoadRoute route : drive.variants().isEmpty() ? java.util.List.of(drive.route().target().route()) : drive.variants()) {
                paths.put(new Edge(route.origin(), route.destination()), route);
            }
        }
    }

    private record Cached(String paths, String zones, Map<Edge, RoadRoute> routes, Map<Coord, ZoneId> timeZones) {}
    private static volatile Cached snapshot;

    private void readCache(String encoded, String encodedZones) {
        for (JSONObject item : FlexibleStore.readArray(encoded, PATHS)) {
            try {
                Edge edge = new Edge(Coord.read(item.getJSONObject("from")), Coord.read(item.getJSONObject("to")));
                JSONObject path = item.optJSONObject("route");
                paths.put(edge, path == null ? null : RoadRoute.fromJson(path));
            } catch (JSONException | IllegalArgumentException error) {
                Log.w("Ambletwin", "Could not read a cached routine drive", error);
            }
        }
        for (JSONObject item : FlexibleStore.readArray(encodedZones, ZONES)) {
            try {
                zones.put(Coord.read(item), ZoneId.of(item.getString("zone")));
            } catch (JSONException | DateTimeException error) {
                Log.w("Ambletwin", "Could not read a routine time zone", error);
            }
        }
    }

    ZoneId zone(Place place) { return zones.get(new Coord(place)); }

    @Override public VisitPlanner.Transit between(VisitPlanner.Venue from, VisitPlanner.Venue to) {
        Place origin = from.departure();
        Place destination = to.arrival();
        if (origin.sameCoordinates(destination)) {
            return AT_LOCATION;
        }
        Edge edge = new Edge(origin, destination);
        RoadRoute path = paths.get(edge);
        if (path != null) {
            return new VisitPlanner.Transit(path);
        }
        if (!paths.containsKey(edge)) {
            needed.add(edge);
        } else {
            unroutable = true;
        }
        return null;
    }

    void include(RoadRoute path) {
        paths.put(new Edge(path.origin(), path.destination()), path);
    }

    RoadRoute request(Place from, Place to) {
        Edge edge = new Edge(from, to);
        if (!paths.containsKey(edge)) needed.add(edge);
        else if (paths.get(edge) == null) unroutable = true;
        return paths.get(edge);
    }

    boolean pending(VisitPlanner.Venue from, VisitPlanner.Venue to) {
        return !from.departure().sameCoordinates(to.arrival())
                && !paths.containsKey(new Edge(from.departure(), to.arrival()));
    }

    boolean missing() { return !needed.isEmpty(); }

    boolean hasUnroutableRoads() { return unroutable; }

    static boolean preparing() { return preparing; }
    static boolean failed() { return failed; }
    static int completed() { return completed; }
    static int total() { return total; }

    static void observe(Runnable observer) { OBSERVERS.add(observer); }
    static void removeObserver(Runnable observer) { OBSERVERS.remove(observer); }

    // Called on the main thread before installing a backup. Never let an old download
    // write its road cache over the replacement, even for an identical schedule.
    static synchronized void resetForImport() {
        generation++;
        version++;
        attemptedDay = null;
        preparing = refreshRequested = failed = false;
        completed = total = 0;
        snapshot = null;
    }

    static void prepare(Context caller, boolean retry) {
        if (FlexibleStore.visits(caller).isEmpty() && !ScheduleStore.hasDrives(caller)) {
            return;
        }
        int revision = FlexibleStore.revision(caller);
        LocalDate day = LocalDate.now(ZoneOffset.UTC);
        if (preparing) {
            refreshRequested |= revision != attemptedRevision || !day.equals(attemptedDay);
            return;
        }
        if (!retry && revision == attemptedRevision && day.equals(attemptedDay)) {
            return;
        }
        Context context = caller.getApplicationContext();
        attemptedRevision = revision;
        attemptedDay = day;
        preparing = true;
        int job = generation;
        failed = false;
        completed = 0;
        total = 0;
        notifyObservers();
        WORKER.execute(() -> {
            boolean error = false;
            boolean changed = false;
            try {
                FlexibleRoads roads = new FlexibleRoads(context, null);
                if (retry) {
                    changed = roads.paths.values().removeIf(path -> path == null);
                }
                var configuration = FlexibleSchedule.configuration(context);
                var venues = configuration.venues();
                for (var change : DayChanges.load(context).edits.values()) {
                    var visit = change.visit();
                    if (visit == null) continue;
                    var location = configuration.locations().get(visit.location());
                    if (location != null) venues.addAll(location.members(configuration.locations()));
                    var after = configuration.locations().get(visit.afterLocation());
                    if (FlexibleStore.isHome(after)) venues.add(after);
                }
                for (LocationLibrary.Entry entry : venues) {
                    if (job != generation) return;
                    Place place = entry.target().center();
                    Coord key = new Coord(place);
                    if (!roads.zones.containsKey(key)) {
                        String zone = TimeZoneLookup.forPlace(context.getAssets(), place);
                        if (zone != null) {
                            roads.zones.put(key, ZoneId.of(zone));
                            changed = true;
                        }
                    }
                }
                try {
                    int done = 0;
                    // Newly reachable stops can expose additional legs. Never retry a failed network request here.
                    while (!error && job == generation) {
                        roads.needed.clear();
                        SchedulePlan fixed = ScheduleStore.prepareFixed(context, roads);
                        if (!configuration.visits().isEmpty()) {
                            FlexibleSchedule schedule = new FlexibleSchedule(context, configuration, fixed, roads, true);
                            schedule.refresh(Instant.now());
                        }
                        if (!roads.missing()) {
                            break;
                        }
                        int count = done + roads.needed.size();
                        postProgress(job, done, count);
                        for (Edge edge : roads.needed) {
                            if (job != generation) return;
                            try {
                                RoadRoute path = RoadRouter.generate(edge.origin().place(), edge.destination().place());
                                roads.paths.put(edge, path);
                                changed = true;
                            } catch (IOException | JSONException | IllegalArgumentException problem) {
                                Log.w("Ambletwin", "Could not prepare a routine drive", problem);
                                error = true;
                                break;
                            }
                            postProgress(job, ++done, count);
                        }
                    }
                } finally {
                    synchronized (FlexibleRoads.class) {
                        if (changed && job == generation) roads.save(context);
                    }
                }
            } catch (IOException | JSONException | DateTimeException | InterruptedException problem) {
                Log.w("Ambletwin", "Could not prepare flexible visits", problem);
                error = true;
            } finally {
                boolean failure = error;
                boolean saved = changed;
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (job != generation) return;
                    version++;
                    preparing = false;
                    failed = failure;
                    boolean refresh = refreshRequested;
                    refreshRequested = false;
                    if (saved && ScheduleStore.enabled(context) && MockLocationService.isRunning()) {
                        MockLocationService.apply(context);
                    }
                    notifyObservers();
                    if (refresh) {
                        prepare(context, false);
                    }
                });
            }
        });
    }

    private static void postProgress(int job, int done, int count) {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (job != generation) return;
            completed = done;
            total = count;
            notifyObservers();
        });
    }

    private static void notifyObservers() {
        for (Runnable observer : new ArrayList<>(OBSERVERS)) {
            observer.run();
        }
    }

    private void save(Context context) throws JSONException {
        JSONArray routes = new JSONArray();
        for (var item : paths.entrySet()) {
            Edge edge = item.getKey();
            JSONObject json = new JSONObject().put("from", edge.origin().json()).put("to", edge.destination().json());
            if (item.getValue() != null) {
                json.put("route", item.getValue().toJson());
            }
            routes.put(json);
        }
        JSONArray timeZones = new JSONArray();
        for (var item : zones.entrySet()) {
            timeZones.put(item.getKey().json().put("zone", item.getValue().getId()));
        }
        Place.preferences(context).edit().putString(PATHS, routes.toString()).putString(ZONES, timeZones.toString()).apply();
    }
}
