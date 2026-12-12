package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class ScheduleStore {
    static final String ENABLED = "use_schedule";
    static final String ENTRIES = "schedule_intervals";
    static final String WORKDAYS = "schedule_workdays";
    static final String DRIVES = "schedule_drives";

    private record StoredDrive(String id, List<RoadRoute> variants) {}

    private ScheduleStore() {}

    static boolean enabled(Context context) {
        return Place.preferences(context).getBoolean(ENABLED, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        Place.preferences(context).edit().putBoolean(ENABLED, enabled).apply();
    }

    static void manual(SharedPreferences.Editor editor) {
        editor.putBoolean(ENABLED, false);
    }

    static int workdays(Context context) {
        return Place.preferences(context).getInt(WORKDAYS, ScheduleDays.DEFAULT_WORKDAYS) & ScheduleDays.ALL;
    }

    static void setWorkdays(Context context, int workdays) {
        Place.preferences(context).edit().putInt(WORKDAYS, workdays).apply();
    }

    static List<SchedulePlan.Entry> entries(Context context) {
        List<SchedulePlan.Entry> list = new ArrayList<>();
        try {
            JSONArray data = new JSONArray(Place.preferences(context).getString(ENTRIES, "[]"));
            for (int index = 0; index < data.length(); index++) {
                try {
                    JSONObject item = data.getJSONObject(index);
                    ScheduleDays days = switch (item.optString("repeat")) {
                        case "workdays" -> ScheduleDays.WORKDAYS;
                        case "weekends" -> ScheduleDays.WEEKENDS;
                        default -> ScheduleDays.specific(item.optInt("days", ScheduleDays.ALL));
                    };
                    list.add(new SchedulePlan.Entry(item.getString("id"), item.getString("location"),
                            item.getInt("start"), item.getInt("end"),
                            ZoneId.of(item.getString("zone")), days));
                } catch (JSONException | IllegalArgumentException | DateTimeException e) {
                    Log.w("Ambletwin", "Could not read a scheduled interval", e);
                }
            }
        } catch (JSONException e) {
            Log.w("Ambletwin", "Could not read the schedule", e);
        }
        return list;
    }

    static SchedulePlan loadPlan(Context context) {
        SchedulePlan plan = loadFixedPlan(context);
        if (FlexibleStore.present(context)) {
            var configuration = FlexibleSchedule.configuration(context);
            plan.attachFlexible(new FlexibleSchedule(context, configuration, plan, new FlexibleRoads(context, plan), false));
        }
        return plan;
    }

    static SchedulePlan loadFixedPlan(Context context) {
        return loadFixedPlan(context, entries(context), DayChanges.load(context), null);
    }

    static boolean hasDrives(Context context) {
        return !Place.preferences(context).getString(DRIVES, "[]").equals("[]");
    }

    static SchedulePlan prepareFixed(Context context, FlexibleRoads roads) {
        return loadFixedPlan(context, entries(context), DayChanges.load(context), roads);
    }

    static SchedulePlan previewPlan(Context context, SchedulePlan.Entry interval, FlexibleStore.Visit visit, String homeId) {
        return previewPlan(context, interval, visit, homeId, null);
    }

    static SchedulePlan previewPlan(Context context, SchedulePlan.Entry interval, FlexibleStore.Visit visit, String homeId,
                                    java.time.LocalDate day) {
        DayChanges exceptions = DayChanges.load(context);
        if (day != null) {
            exceptions.put(day, interval == null ? visit.id() : interval.id(), new DayChanges.Change(interval, visit));
        }
        List<SchedulePlan.Entry> intervals = entries(context);
        if (day == null && interval != null) {
            int index = 0;
            while (index < intervals.size() && !intervals.get(index).id().equals(interval.id())) {
                index++;
            }
            if (index == intervals.size()) {
                intervals.add(interval);
            } else {
                intervals.set(index, interval);
            }
        }
        SchedulePlan plan = loadFixedPlan(context, intervals, exceptions, null);
        if (visit != null || FlexibleStore.present(context)) {
            FlexibleSchedule.Configuration current = FlexibleSchedule.configuration(context);
            List<FlexibleStore.Visit> visits = current.visits();
            LocationLibrary.Entry home = current.home();
            if (day == null && visit != null) {
                Map<String, FlexibleStore.Visit> replacements = new LinkedHashMap<>();
                for (FlexibleStore.Visit saved : visits) {
                    replacements.put(saved.id(), saved);
                }
                replacements.put(visit.id(), visit);
                visits = new ArrayList<>(replacements.values());
                home = current.locations().get(homeId);
            }
            FlexibleSchedule.Configuration draft = new FlexibleSchedule.Configuration(
                    FlexibleStore.isHome(home) ? home : null, current.locations(), visits, current.workdays());
            plan.attachFlexible(new FlexibleSchedule(context, draft, plan, new FlexibleRoads(context, plan), false, true));
        }
        return plan;
    }

    private static SchedulePlan loadFixedPlan(Context context, List<SchedulePlan.Entry> intervals,
                                              DayChanges exceptions, FlexibleRoads preparation) {
        Map<String, LocationLibrary.Entry> locations = new HashMap<>();
        for (LocationLibrary.Entry entry : LocationLibrary.entries(context)) {
            locations.put(entry.id(), entry);
        }
        List<SchedulePlan.Slot> slots = new ArrayList<>();
        Map<String, SchedulePlan.Slot> byId = new HashMap<>();
        boolean hasGroups = false;
        for (SchedulePlan.Entry entry : intervals) {
            LocationLibrary.Entry location = locations.get(entry.locationId());
            if (location != null) {
                boolean group = location.group() != null;
                SchedulePlan.Slot slot = group ? new SchedulePlan.Slot(entry, null, false, location.name(), location.members(locations))
                        : new SchedulePlan.Slot(entry, location.target());
                hasGroups |= group;
                slots.add(slot);
                byId.put(entry.id(), slot);
            }
        }
        Map<SchedulePlan.PairId, SchedulePlan.Drive> drives = new LinkedHashMap<>();
        Map<SchedulePlan.PairId, StoredDrive> saved = storedDrives(context);
        FlexibleRoads roads = preparation != null ? preparation : saved.isEmpty() ? null : new FlexibleRoads(context, null);
        boolean[] tooLong = {false};
        saved.forEach((id, stored) -> {
            SchedulePlan.Slot from = byId.get(id.from());
            SchedulePlan.Slot to = byId.get(id.to());
            if (from == null || to == null || !SchedulePlan.driveStop(from) || !SchedulePlan.driveStop(to)) {
                return;
            }
            var savedRoute = locations.get(stored.id());
            var target = savedRoute == null ? null : savedRoute.target();
            if (target != null && target.route() != null) roads.include(target.route());
            for (RoadRoute route : stored.variants()) roads.include(route);
            var origins = driveOptions(from, exceptions, locations);
            var destinations = driveOptions(to, exceptions, locations);
            List<RoadRoute> paths = new ArrayList<>();
            int minutes = 0;
            RoadRoute longest = null;
            for (MockTarget origin : origins) {
                for (MockTarget destination : destinations) {
                    Place start = SchedulePlan.departurePoint(origin);
                    Place end = destination.center();
                    if (start.sameCoordinates(end)) continue;
                    RoadRoute route = roads.request(start, end);
                    if (route == null) continue;
                    if (!paths.contains(route)) paths.add(route);
                    int duration = SchedulePlan.travelMinutes(from.entry(), route, origin.route());
                    if (duration == 0) tooLong[0] = true;
                    if (duration > minutes) {
                        minutes = duration;
                        longest = route;
                    }
                }
            }
            if (longest == null) return;
            boolean single = !from.isGroup() && !to.isGroup() && origins.size() == 1 && destinations.size() == 1;
            MockTarget preview = single && target != null && target.route() == longest ? target : routeTarget(context, from, to, longest);
            drives.put(id, createDrive(from, to, stored.id(), preview, minutes, single ? List.of() : paths));
        });
        GroupPicks picks = hasGroups || !exceptions.edits.isEmpty() ? GroupPicks.load(context) : new GroupPicks(0, Collections.emptyMap());
        SchedulePlan plan = new SchedulePlan(slots, workdays(context), drives, picks);
        plan.configure(exceptions, locations);
        plan.drivePending = roads != null && roads.missing();
        plan.driveUnavailable = roads != null && roads.hasUnroutableRoads();
        plan.driveTooLong = tooLong[0];
        return plan;
    }

    private static List<MockTarget> driveOptions(SchedulePlan.Slot slot, DayChanges changes,
                                                 Map<String, LocationLibrary.Entry> locations) {
        var options = new ArrayList<>(slot.options());
        for (var change : changes.edits.values()) {
            var entry = change.fixed();
            if (entry == null || !slot.entry().id().equals(entry.id())) continue;
            var location = locations.get(entry.locationId());
            if (location == null) continue;
            for (var member : location.members(locations)) {
                if (!options.contains(member.target())) options.add(member.target());
            }
        }
        return options;
    }

    private static SchedulePlan.Drive createDrive(SchedulePlan.Slot from, SchedulePlan.Slot to, String id,
                                                  MockTarget target, int minutes, List<RoadRoute> variants) {
        SchedulePlan.Entry stop = from.entry();
        SchedulePlan.Entry row = new SchedulePlan.Entry(id, id, SchedulePlan.departureMinute(stop, minutes),
                stop.endMinute(), stop.zone(), stop.days());
        return new SchedulePlan.Drive(new SchedulePlan.AdjacentPoints(from, to, 0),
                new SchedulePlan.Slot(row, target, true), minutes, variants);
    }

    private static MockTarget routeTarget(Context context, SchedulePlan.Slot from, SchedulePlan.Slot to, RoadRoute route) {
        String label = context.getString(R.string.schedule_drive_name, from.name(), to.name());
        return new MockTarget(new Place(route.first().latitude(), route.first().longitude(), label), 0, route);
    }

    static int addDrive(Context context, SchedulePlan.AdjacentPoints requested, RoadRoute route) {
        SchedulePlan plan = loadPlan(context);
        SchedulePlan.AdjacentPoints points = plan.adjacentPoints(Instant.now()).get(requested.id());
        if (points == null || !needsDrive(points, plan.drives().get(requested.id()))
                || !matchesEndpoints(points.from(), points.to(), route)) {
            return R.string.schedule_drive_changed;
        }
        if (SchedulePlan.travelMinutes(points.from().entry(), route) == 0) {
            return R.string.schedule_drive_too_long;
        }
        String id = UUID.randomUUID().toString();
        var editor = Place.preferences(context).edit();
        LocationLibrary.putEntry(context, editor, new LocationLibrary.Entry(id, routeTarget(context, points.from(), points.to(), route)));
        Map<SchedulePlan.PairId, StoredDrive> routes = storedDrives(context);
        routes.put(points.id(), new StoredDrive(id, Collections.emptyList()));
        editor.putString(DRIVES, encodeDrives(routes)).apply();
        return 0;
    }

    static boolean needsDrive(SchedulePlan.AdjacentPoints pair, SchedulePlan.Drive drive) {
        if (drive == null) {
            return true;
        }
        for (MockTarget from : pair.from().options()) {
            Place origin = SchedulePlan.departurePoint(from);
            for (MockTarget to : pair.to().options()) {
                if (!origin.sameCoordinates(to.center()) && drive.path(origin, to.center()) == null) {
                    return true;
                }
            }
        }
        return false;
    }

    static int addGroupDrive(Context context, SchedulePlan.AdjacentPoints requested, List<RoadRoute> routes) {
        SchedulePlan plan = loadPlan(context);
        SchedulePlan.AdjacentPoints pair = plan.adjacentPoints(Instant.now()).get(requested.id());
        if (pair == null || (!pair.from().isGroup() && !pair.to().isGroup())) {
            return R.string.schedule_drive_changed;
        }
        List<MockTarget> destinations = pair.to().options();
        for (MockTarget from : pair.from().options()) {
            Place origin = SchedulePlan.departurePoint(from);
            for (MockTarget to : destinations) {
                if (!origin.sameCoordinates(to.center())) {
                    RoadRoute path = null;
                    for (RoadRoute candidate : routes) {
                        if (SchedulePlan.connects(candidate, origin, to.center())) {
                            path = candidate;
                            break;
                        }
                    }
                    if (path == null) {
                        return R.string.schedule_drive_changed;
                    }
                    if (SchedulePlan.travelMinutes(pair.from().entry(), path, from.route()) == 0) {
                        return R.string.schedule_group_drive_too_long;
                    }
                }
            }
        }
        Map<SchedulePlan.PairId, StoredDrive> stored = storedDrives(context);
        StoredDrive previous = stored.get(pair.id());
        String id = previous != null && !previous.variants().isEmpty() ? previous.id() : UUID.randomUUID().toString();
        stored.put(pair.id(), new StoredDrive(id, routes));
        Place.preferences(context).edit().putString(DRIVES, encodeDrives(stored)).apply();
        return 0;
    }

    static void removeDrive(Context context, SchedulePlan.PairId id) {
        Map<SchedulePlan.PairId, StoredDrive> routes = storedDrives(context);
        routes.remove(id);
        Place.preferences(context).edit().putString(DRIVES, encodeDrives(routes)).apply();
    }

    private static boolean matchesEndpoints(SchedulePlan.Slot from, SchedulePlan.Slot to, RoadRoute route) {
        return from != null && to != null && !from.isGroup() && !to.isGroup() && from.target().route() == null && to.target().route() == null
                && from.target().center().sameCoordinates(route.origin()) && to.target().center().sameCoordinates(route.destination());
    }

    private static Map<SchedulePlan.PairId, StoredDrive> storedDrives(Context context) {
        Map<SchedulePlan.PairId, StoredDrive> routes = new LinkedHashMap<>();
        try {
            JSONArray array = new JSONArray(Place.preferences(context).getString(DRIVES, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                JSONArray variants = item.optJSONArray("variants");
                List<RoadRoute> paths = new ArrayList<>();
                for (int index = 0; variants != null && index < variants.length(); index++) {
                    paths.add(RoadRoute.fromJson(variants.getJSONObject(index)));
                }
                routes.put(new SchedulePlan.PairId(item.getString("from"), item.getString("to")),
                        new StoredDrive(item.getString("route"), paths));
            }
        } catch (JSONException | IllegalArgumentException error) {
            Log.w("Ambletwin", "Could not read scheduled drives", error);
        }
        return routes;
    }

    private static String encodeDrives(Map<SchedulePlan.PairId, StoredDrive> routes) {
        JSONArray array = new JSONArray();
        try {
            for (var entry : routes.entrySet()) {
                StoredDrive route = entry.getValue();
                JSONObject item = new JSONObject().put("from", entry.getKey().from()).put("to", entry.getKey().to())
                        .put("route", route.id());
                if (!route.variants().isEmpty()) {
                    JSONArray variants = new JSONArray();
                    for (RoadRoute path : route.variants()) {
                        variants.put(path.toJson());
                    }
                    item.put("variants", variants);
                }
                array.put(item);
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not save scheduled drives", error);
        }
        return array.toString();
    }

    static void save(Context context, SchedulePlan.Entry entry) {
        List<SchedulePlan.Entry> entries = entries(context);
        int position = 0;
        while (position < entries.size() && !entries.get(position).id().equals(entry.id())) {
            position++;
        }
        if (position == entries.size()) {
            entries.add(entry);
        } else {
            entries.set(position, entry);
        }
        write(context, entries);
    }

    static void replaceReferences(Context context, SharedPreferences.Editor editor, java.util.Set<String> removed,
                                  String replacement, ZoneId zone) {
        var affected = new java.util.HashSet<String>();
        List<SchedulePlan.Entry> intervals = new ArrayList<>();
        for (SchedulePlan.Entry entry : entries(context)) {
            if (!removed.contains(entry.locationId())) {
                intervals.add(entry);
            } else {
                affected.add(entry.id());
                if (replacement != null) {
                    intervals.add(new SchedulePlan.Entry(entry.id(), replacement, entry.startMinute(),
                            entry.endMinute(), zone, entry.days()));
                }
            }
        }
        if (!affected.isEmpty()) editor.putString(ENTRIES, encode(intervals));
        Map<SchedulePlan.PairId, StoredDrive> routes = storedDrives(context);
        boolean changed = routes.entrySet().removeIf(item -> replacement == null && (affected.contains(item.getKey().from())
                || affected.contains(item.getKey().to()) || removed.contains(item.getValue().id())));
        for (var item : routes.entrySet()) {
            if (removed.contains(item.getValue().id())) {
                item.setValue(new StoredDrive(replacement, Collections.emptyList()));
                changed = true;
            }
        }
        if (changed) editor.putString(DRIVES, encodeDrives(routes));
    }

    static void delete(Context context, String id) {
        List<SchedulePlan.Entry> entries = entries(context);
        entries.removeIf(entry -> entry.id().equals(id));
        Map<SchedulePlan.PairId, StoredDrive> drives = storedDrives(context);
        drives.keySet().removeIf(pair -> pair.from().equals(id) || pair.to().equals(id));
        var editor = Place.preferences(context).edit().putString(ENTRIES, encode(entries))
                .putString(DRIVES, encodeDrives(drives));
        DayChanges.removeRule(context, editor, id);
        editor.apply();
    }

    static void updateZone(Context context, SharedPreferences.Editor editor, String locationId, ZoneId zone) {
        DayChanges.replace(context, editor, java.util.Set.of(locationId), locationId, zone);
        List<SchedulePlan.Entry> entries = entries(context);
        boolean changed = false;
        for (int i = 0; i < entries.size(); i++) {
            SchedulePlan.Entry entry = entries.get(i);
            if (locationId.equals(entry.locationId()) && !zone.equals(entry.zone())) {
                entries.set(i, new SchedulePlan.Entry(entry.id(), locationId,
                        entry.startMinute(), entry.endMinute(), zone, entry.days()));
                changed = true;
            }
        }
        if (changed) {
            editor.putString(ENTRIES, encode(entries));
        }
    }

    private static void write(Context context, List<SchedulePlan.Entry> entries) {
        Place.preferences(context).edit().putString(ENTRIES, encode(entries)).apply();
    }

    private static String encode(List<SchedulePlan.Entry> entries) {
        JSONArray data = new JSONArray();
        try {
            for (SchedulePlan.Entry entry : entries) {
                JSONObject item = new JSONObject().put("id", entry.id()).put("location", entry.locationId())
                        .put("start", entry.startMinute()).put("end", entry.endMinute())
                        .put("zone", entry.zone().getId());
                switch (entry.days().kind()) {
                    case SPECIFIC -> item.put("days", entry.days().mask());
                    case WORKDAYS -> item.put("repeat", "workdays");
                    case WEEKENDS -> item.put("repeat", "weekends");
                }
                data.put(item);
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not encode the schedule", error);
        }
        return data.toString();
    }
}
