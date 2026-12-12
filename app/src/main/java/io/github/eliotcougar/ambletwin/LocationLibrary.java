package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class LocationLibrary {
    static final int DEFAULT_RADIUS_METERS = 1000;
    private static final int DEFAULT_INTERVAL_MINUTES = 5;
    static final String LIBRARY = "location_library";
    static final String SELECTED_ID = "selected_location_id";
    static final String INTERVAL_MINUTES = "radius_interval_minutes";

    record Group(String name, List<String> ids, Map<String, Integer> weights, int avoid) {
        Group(String name, List<String> ids) { this(name, ids, Map.of(), 0); }

        int weight(String member) { return weights.getOrDefault(member, 1); }

        // Drop the most recent distinct venues first, relaxing the limit if few are reachable.
        int choose(List<String> available, List<String> recent, java.util.SplittableRandom random) {
            var excluded = new LinkedHashSet<String>();
            for (int i = recent.size() - 1; i >= 0 && excluded.size() < avoid; i--) {
                if (excluded.size() + 1 >= available.size()) break;
                if (available.contains(recent.get(i))) excluded.add(recent.get(i));
            }
            int total = 0;
            for (String id : available) if (!excluded.contains(id)) total += weight(id);
            int ticket = random.nextInt(total);
            for (int i = 0; i < available.size(); i++) {
                String id = available.get(i);
                if (!excluded.contains(id) && (ticket -= weight(id)) < 0) return i;
            }
            throw new IllegalStateException("No eligible Group member");
        }

        Group {
            ids = Collections.unmodifiableList(new ArrayList<>(new LinkedHashSet<>(ids)));
            var saved = new java.util.HashMap<String, Integer>();
            for (String id : ids) {
                int weight = weights.getOrDefault(id, 1);
                if (weight > 1) saved.put(id, Math.min(weight, 10));
            }
            weights = Collections.unmodifiableMap(saved);
            avoid = Math.max(0, Math.min(5, avoid));
        }
    }

    record Entry(String id, MockTarget target, Group group) {
        Entry(String id, MockTarget target) { this(id, target, null); }

        String name() { return group == null ? target.center().label() : group.name(); }

        List<Entry> members(Map<String, Entry> locations) {
            if (group == null) {
                return Collections.singletonList(this);
            }
            List<Entry> members = new ArrayList<>();
            for (String id : group.ids()) {
                Entry member = locations.get(id);
                if (member != null && member.group() == null) {
                    members.add(member);
                }
            }
            return members;
        }
    }

    private LocationLibrary() {}

    private record Snapshot(String json, List<Entry> entries) {}
    private static volatile Snapshot cached;

    static String selectedId(Context context) {
        return Place.preferences(context).getString(SELECTED_ID, null);
    }

    static List<Entry> entries(Context context) {
        String json = Place.preferences(context).getString(LIBRARY, "[]");
        Snapshot current = cached;
        if (current != null && current.json().equals(json)) {
            return new ArrayList<>(current.entries());
        }
        List<Entry> entries = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                try {
                    JSONObject object = array.getJSONObject(i);
                    JSONArray ids = object.optJSONArray("members");
                    String id = object.getString("id");
                    if (ids == null) {
                        entries.add(new Entry(id, readTarget(object)));
                    } else {
                        List<String> members = new ArrayList<>();
                        for (int index = 0; index < ids.length(); index++) {
                            members.add(ids.getString(index));
                        }
                        var weights = new java.util.HashMap<String, Integer>();
                        JSONObject preferences = object.optJSONObject("weights");
                        if (preferences != null) {
                            for (String member : members) weights.put(member, preferences.optInt(member, 1));
                        }
                        entries.add(new Entry(id, null, new Group(object.getString("name"), members, weights, object.optInt("avoid"))));
                    }
                } catch (JSONException | IllegalArgumentException error) {
                    Log.w("Ambletwin", "Could not read a saved location", error);
                }
            }
        } catch (JSONException error) {
            Log.w("Ambletwin", "Could not read the saved location library", error);
        }
        cached = new Snapshot(json, Collections.unmodifiableList(new ArrayList<>(entries)));
        return entries;
    }

    static Entry find(Context context, String id) {
        if (id != null) {
            for (Entry entry : entries(context)) {
                if (id.equals(entry.id())) {
                    return entry;
                }
            }
        }
        return null;
    }

    static Entry manualPick(Context context, Entry group, List<Entry> members) {
        var prefs = Place.preferences(context);
        String key = "manual_recent_" + group.id();
        var history = new ArrayList<>(java.util.Arrays.asList(prefs.getString(key, "").split(",")));
        List<String> ids = new ArrayList<>();
        for (Entry member : members) ids.add(member.id());
        Entry pick = members.get(group.group().choose(ids, history, new java.util.SplittableRandom()));
        history.remove(pick.id());
        history.add(pick.id());
        while (history.size() > 5) history.remove(0);
        prefs.edit().putString(key, String.join(",", history)).apply();
        return pick;
    }

    static void select(Context context, MockTarget target, String entryId) {
        SharedPreferences.Editor editor = Place.preferences(context).edit();
        writeSelection(editor, target, entryId);
        ScheduleStore.manual(editor);
        editor.apply();
    }

    static void save(Context context, String entryId, MockTarget target, boolean select) {
        save(context, entryId, target, select, null);
    }

    static void save(Context context, String entryId, MockTarget target, boolean select, ZoneId routeZone) {
        String id = entryId == null ? UUID.randomUUID().toString() : entryId;
        SharedPreferences.Editor editor = Place.preferences(context).edit();
        putEntry(context, editor, new Entry(id, target));
        if (select) {
            writeSelection(editor, target, id);
        }
        if (entryId != null && routeZone != null) {
            ScheduleStore.updateZone(context, editor, entryId, routeZone);
        }
        editor.apply();
    }

    static void putEntry(Context context, SharedPreferences.Editor editor, Entry entry) {
        List<Entry> entries = entries(context);
        int position = 0;
        while (position < entries.size() && !entries.get(position).id().equals(entry.id())) {
            position++;
        }
        if (position == entries.size()) {
            entries.add(entry);
        } else {
            entries.set(position, entry);
        }
        editor.putString(LIBRARY, encode(entries));
    }

    static void saveGroup(Context context, String id, Group group) {
        SharedPreferences.Editor editor = Place.preferences(context).edit();
        putEntry(context, editor, new Entry(id == null ? UUID.randomUUID().toString() : id, null, group));
        editor.apply();
    }

    static void remove(Context context, String entryId, String replacement, ZoneId zone) {
        List<Entry> entries = entries(context);
        var removed = new java.util.HashSet<String>();
        removed.add(entryId);
        var valid = new java.util.HashSet<String>();
        for (Entry entry : entries) {
            if (entry.target() != null && !entry.id().equals(entryId)) valid.add(entry.id());
        }
        List<Entry> kept = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.id().equals(entryId)) continue;
            if (entry.group() == null || !entry.group().ids().contains(entryId)) {
                kept.add(entry);
                continue;
            }
            List<String> ids = new ArrayList<>(entry.group().ids());
            if (replacement != null) ids.set(ids.indexOf(entryId), replacement);
            ids.removeIf(id -> !valid.contains(id));
            if (ids.isEmpty()) {
                removed.add(entry.id());
            } else {
                kept.add(new Entry(entry.id(), null, new Group(entry.name(), ids, entry.group().weights(), entry.group().avoid())));
            }
        }
        SharedPreferences.Editor editor = Place.preferences(context).edit().putString(LIBRARY, encode(kept));
        if (removed.contains(selectedId(context))) editor.remove(SELECTED_ID);
        DayChanges.replace(context, editor, removed, replacement, zone);
        ScheduleStore.replaceReferences(context, editor, removed, replacement, zone);
        FlexibleStore.replaceReferences(context, editor, removed, replacement);
        editor.apply();
    }

    static int radiusIntervalMinutes(Context context) {
        return Math.max(1, Place.preferences(context).getInt(INTERVAL_MINUTES, DEFAULT_INTERVAL_MINUTES));
    }

    static void setRadiusIntervalMinutes(Context context, int minutes) {
        Place.preferences(context).edit().putInt(INTERVAL_MINUTES, minutes).apply();
    }

    private static void writeSelection(SharedPreferences.Editor editor, MockTarget target, String id) {
        target.writeTo(editor);
        editor.putString(SELECTED_ID, id);
    }

    private static String encode(List<Entry> entries) {
        JSONArray array = new JSONArray();
        for (Entry entry : entries) {
            try {
                JSONObject object = entry.group() == null ? encodeTarget(entry.target()) : new JSONObject()
                        .put("name", entry.name()).put("members", new JSONArray(entry.group().ids()))
                        .put("weights", new JSONObject(entry.group().weights())).put("avoid", entry.group().avoid());
                object.put("id", entry.id());
                array.put(object);
            } catch (JSONException error) {
                throw new IllegalStateException("Could not encode a valid saved location", error);
            }
        }
        return array.toString();
    }

    static JSONObject encodeTarget(MockTarget target) throws JSONException {
        Place center = target.center();
        JSONObject object = new JSONObject().put("name", center.label()).put("latitude", center.latitude())
                .put("longitude", center.longitude()).put("radiusMeters", target.radiusMeters());
        if (target.route() != null) {
            object.put("route", target.route().toJson());
        }
        return object;
    }

    static MockTarget readTarget(JSONObject object) throws JSONException {
        Place place = new Place(object.getDouble("latitude"), object.getDouble("longitude"), object.getString("name"));
        JSONObject route = object.optJSONObject("route");
        return new MockTarget(place, object.getInt("radiusMeters"), route == null ? null : RoadRoute.fromJson(route));
    }
}
