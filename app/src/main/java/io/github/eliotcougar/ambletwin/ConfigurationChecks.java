package io.github.eliotcougar.ambletwin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Validate the entire graph before offering a replacement. Store readers normally skip bad rows. */
final class ConfigurationChecks {
    private final Map<String, MockTarget> targets = new HashMap<>();
    private final Set<String> locations = new HashSet<>();
    private final Set<String> intervals = new HashSet<>();
    private final Set<String> visits = new HashSet<>();
    private final Set<Coord> used = new HashSet<>();
    String home;
    int changes;

    private record Coord(double lat, double lon) {
        Coord(Place p) { this(p.latitude() + 0.0, p.longitude() + 0.0); }
    }

    private static void require(boolean valid) throws JSONException {
        if (!valid) throw new JSONException("Invalid configuration field or reference");
    }

    private static String text(JSONObject o, String key) throws JSONException {
        require(o.get(key) instanceof String);
        return o.getString(key);
    }

    private static String id(JSONObject o, String key) throws JSONException {
        String value = text(o, key);
        require(value.length() <= 128 && value.matches("[a-zA-Z0-9_-]+"));
        return value;
    }

    private static long number(JSONObject o, String key) throws JSONException {
        Object value = o.get(key);
        require(value instanceof Integer || value instanceof Long);
        return ((Number) value).longValue();
    }

    static int integer(JSONObject o, String key) throws JSONException {
        long value = number(o, key);
        require(value == (int) value);
        return (int) value;
    }

    void validate(JSONObject data, boolean exporting) throws JSONException {
        require(number(data, "created") >= 0);
        require((integer(data, "workdays") & ~ScheduleDays.ALL) == 0 && integer(data, "radiusMinutes") > 0);
        require(data.get("weekRoutes") instanceof Boolean && data.get("schedule") instanceof Boolean);
        if (data.has("visitSeed")) number(data, "visitSeed");
        if (data.has("groupSeed")) number(data, "groupSeed");
        JSONArray library = data.getJSONArray("locations");
        for (int i = 0; i < library.length(); i++) {
            var row = library.getJSONObject(i);
            String key = id(row, "id");
            String name = text(row, "name");
            require(locations.add(key) && !name.trim().isEmpty() && name.length() <= 1024);
            if (row.has("members")) continue;
            MockTarget target = target(row);
            targets.put(key, target);
            used.add(new Coord(target.center()));
            used.add(new Coord(SchedulePlan.departurePoint(target)));
        }
        for (int i = 0; i < library.length(); i++) {
            var row = library.getJSONObject(i);
            if (row.has("members")) group(row);
        }
        if (data.has("home")) home = site(id(data, "home")).center().label();
        if (data.has("selection")) target(data.getJSONObject("selection"));
        if (data.has("selectionId")) {
            require(data.has("selection") && targets.containsKey(id(data, "selectionId")));
        }
        var fixed = data.getJSONArray("intervals");
        for (int i = 0; i < fixed.length(); i++) {
            var row = fixed.getJSONObject(i);
            String key = id(row, "id");
            require(intervals.add(key));
            interval(row, key);
        }
        var flexible = data.getJSONArray("visits");
        for (int i = 0; i < flexible.length(); i++) {
            String key = visit(flexible.getJSONObject(i));
            require(!intervals.contains(key) && visits.add(key));
        }
        changes(data.getJSONArray("changes"));
        drives(data.getJSONArray("drives"));
        cache(data, exporting);
    }

    private static MockTarget target(JSONObject row) throws JSONException {
        require(text(row, "name").length() <= 4096);
        require(row.get("latitude") instanceof Number && row.get("longitude") instanceof Number);
        integer(row, "radiusMeters");
        if (row.has("route")) route(row.getJSONObject("route"));
        return LocationLibrary.readTarget(row);
    }

    private static RoadRoute route(JSONObject row) throws JSONException {
        id(row, "id");
        text(row, "geometry");
        require(number(row, "durationMillis") <= 365L * 86_400_000);
        for (String key : new String[]{"origin", "destination"}) {
            var point = row.getJSONArray(key);
            require(point.get(0) instanceof Number && point.get(1) instanceof Number
                    && (point.length() == 2 || point.get(2) instanceof String));
        }
        return RoadRoute.fromJson(row);
    }

    private MockTarget site(String key) throws JSONException {
        var target = targets.get(key);
        require(target != null && target.route() == null);
        return target;
    }

    private void group(JSONObject row) throws JSONException {
        require(!row.has("latitude") && !row.has("route"));
        var members = row.getJSONArray("members");
        require(members.length() > 0);
        var seen = new HashSet<String>();
        for (int i = 0; i < members.length(); i++) {
            require(members.get(i) instanceof String && targets.containsKey(members.getString(i))
                    && seen.add(members.getString(i)));
        }
        if (row.has("weights")) {
            var weights = row.getJSONObject("weights");
            for (var keys = weights.keys(); keys.hasNext();) {
                String member = keys.next();
                int weight = integer(weights, member);
                require(seen.contains(member) && weight >= 1 && weight <= 10);
            }
        }
        int avoid = row.has("avoid") ? integer(row, "avoid") : 0;
        require(avoid >= 0 && avoid <= 5);
    }

    private void interval(JSONObject row, String key) throws JSONException {
        String location = id(row, "location");
        require(locations.contains(location));
        ScheduleDays days = ScheduleDays.DAILY;
        if (row.has("repeat")) {
            String repeat = text(row, "repeat");
            require(!row.has("days") && (repeat.equals("workdays") || repeat.equals("weekends")));
            days = repeat.equals("workdays") ? ScheduleDays.WORKDAYS : ScheduleDays.WEEKENDS;
        } else if (row.has("days")) days = ScheduleDays.specific(integer(row, "days"));
        new SchedulePlan.Entry(key, location, integer(row, "start"), integer(row, "end"),
                ZoneId.of(text(row, "zone")), days);
    }

    private String visit(JSONObject row) throws JSONException {
        require(locations.contains(id(row, "location")) && row.get("returnHome") instanceof Boolean);
        if (row.has("after")) site(id(row, "after"));
        text(row, "daysKind");
        number(row, "savedAt");
        for (String key : new String[]{"days", "earliest", "latest", "minimum", "maximum",
                "chance", "priority", "continueChance", "stopLimit"}) {
            if (row.has(key)) integer(row, key);
        }
        FlexibleStore.decode(row);
        return id(row, "id");
    }

    private void changes(JSONArray list) throws JSONException {
        var seen = new HashSet<DayChanges.Key>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.getJSONObject(i);
            LocalDate date = LocalDate.parse(text(row, "date"));
            if (row.has("seed")) {
                number(row, "seed");
                number(row, "cutoff");
                require(!row.has("rule") && seen.add(new DayChanges.Key(date, "")));
                continue;
            }
            String key = id(row, "rule");
            require(seen.add(new DayChanges.Key(date, key)) && (intervals.contains(key) || visits.contains(key)));
            if (row.has("start")) {
                require(intervals.contains(key) && !row.has("earliest"));
                interval(row, key);
            } else if (row.has("earliest")) {
                require(visits.contains(key) && visit(row).equals(key));
            } else require(row.length() == 2); // skip
            changes++;
        }
    }

    private void drives(JSONArray list) throws JSONException {
        var seen = new HashSet<SchedulePlan.PairId>();
        for (int i = 0; i < list.length(); i++) {
            var row = list.getJSONObject(i);
            String from = id(row, "from"), to = id(row, "to"), key = id(row, "route");
            require(intervals.contains(from) && intervals.contains(to) && seen.add(new SchedulePlan.PairId(from, to)));
            if (row.has("variants")) {
                var paths = row.getJSONArray("variants");
                require(paths.length() > 0);
                for (int j = 0; j < paths.length(); j++) route(paths.getJSONObject(j));
            } else require(targets.containsKey(key) && targets.get(key).route() != null);
        }
    }

    private static Coord coord(JSONObject row) throws JSONException {
        require(row.get("lat") instanceof Number && row.get("lon") instanceof Number);
        return new Coord(new Place(row.getDouble("lat"), row.getDouble("lon"), ""));
    }

    // The phone's road cache can outlive deleted or moved locations. Keep only current endpoints.
    private void cache(JSONObject data, boolean exporting) throws JSONException {
        var roads = data.getJSONArray("roads");
        var kept = new JSONArray();
        for (int i = 0; i < roads.length(); i++) {
            var row = roads.getJSONObject(i);
            var from = coord(row.getJSONObject("from"));
            var to = coord(row.getJSONObject("to"));
            if (exporting && (!used.contains(from) || !used.contains(to))) continue;
            if (row.has("route")) {
                var path = route(row.getJSONObject("route"));
                require(from.equals(new Coord(path.origin())) && to.equals(new Coord(path.destination())));
            }
            kept.put(row);
        }
        data.put("roads", kept);
        var zones = data.getJSONArray("zones");
        kept = new JSONArray();
        for (int i = 0; i < zones.length(); i++) {
            var row = zones.getJSONObject(i);
            Coord where = coord(row);
            if (exporting && !used.contains(where)) continue;
            ZoneId.of(text(row, "zone"));
            kept.put(row);
        }
        data.put("zones", kept);
    }
}
