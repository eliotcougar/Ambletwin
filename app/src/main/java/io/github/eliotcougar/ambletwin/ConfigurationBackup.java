package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Portable, versioned document. The format identifier is independent of the launcher name. */
final class ConfigurationBackup {
    // Keep the original v1 identifier so existing backups and readers stay compatible.
    private static final String FORMAT = "geolife.configuration";
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_VALUES = 250_000;
    private static final int MAX_DEPTH = 12;
    private static final Map<String, String> ARRAYS = Map.of(
            "locations", LocationLibrary.LIBRARY, "intervals", ScheduleStore.ENTRIES,
            "drives", ScheduleStore.DRIVES, "visits", FlexibleStore.VISITS,
            "changes", DayChanges.KEY, "roads", FlexibleRoads.PATHS, "zones", FlexibleRoads.ZONES);

    static final class TooLarge extends IOException {}
    static final class UnsupportedVersion extends IOException {}

    private final JSONObject data;
    final long created;
    final int locations, intervals, visits, changes, drives;
    final String home;

    private ConfigurationBackup(JSONObject data, boolean exporting) throws JSONException {
        this.data = data;
        var check = new ConfigurationChecks();
        check.validate(data, exporting);
        home = check.home;
        created = data.getLong("created");
        locations = data.getJSONArray("locations").length();
        intervals = data.getJSONArray("intervals").length();
        visits = data.getJSONArray("visits").length();
        drives = data.getJSONArray("drives").length();
        changes = check.changes;
    }

    static ConfigurationBackup capture(Context context) throws JSONException {
        var prefs = Place.preferences(context);
        var data = new JSONObject().put("format", FORMAT).put("version", VERSION)
                .put("created", System.currentTimeMillis())
                .put("workdays", ScheduleStore.workdays(context))
                .put("radiusMinutes", LocationLibrary.radiusIntervalMinutes(context))
                .put("weekRoutes", prefs.getBoolean(WeekRoutePreview.ENABLED, false))
                .put("schedule", ScheduleStore.enabled(context))
                .put("home", FlexibleStore.home(context))
                .put("selectionId", LocationLibrary.selectedId(context));
        if (prefs.contains(FlexibleStore.SEED)) data.put("visitSeed", prefs.getLong(FlexibleStore.SEED, 0));
        if (prefs.contains(GroupPicks.SEED)) data.put("groupSeed", prefs.getLong(GroupPicks.SEED, 0));
        MockTarget target = MockTarget.load(context);
        if (target != null) data.put("selection", LocationLibrary.encodeTarget(target));
        // The road worker publishes both arrays in the same preferences edit.
        var snapshot = prefs.getAll();
        for (var pair : ARRAYS.entrySet()) {
            String value = (String) snapshot.get(pair.getValue());
            data.put(pair.getKey(), new JSONArray(value == null ? "[]" : value));
        }
        return new ConfigurationBackup(data, true);
    }

    void write(OutputStream out) throws IOException, JSONException {
        // Exports must meet the same limits as imports, including large sets of short paths.
        checkSize(data, 0, MAX_VALUES);
        byte[] bytes = data.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new TooLarge();
        out.write(bytes);
    }

    private static int checkSize(Object value, int depth, int left) throws TooLarge, JSONException {
        if (depth > MAX_DEPTH || --left < 0) throw new TooLarge();
        if (value instanceof JSONArray array) {
            for (int i = 0; i < array.length(); i++) left = checkSize(array.get(i), depth + 1, left);
        } else if (value instanceof JSONObject object) {
            for (var keys = object.keys(); keys.hasNext();) left = checkSize(object.get(keys.next()), depth + 1, left);
        }
        return left;
    }

    static ConfigurationBackup read(InputStream in) throws IOException, JSONException {
        // Document providers can report an unknown or incorrect size. Bound the stream itself.
        InputStream limited = new java.io.FilterInputStream(in) {
            private int remaining = MAX_BYTES;
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = super.read(bytes, offset, Math.min(length, remaining + 1));
                if (count > remaining) throw new TooLarge();
                if (count > 0) remaining -= count;
                return count;
            }
        };
        var reader = new JsonReader(new InputStreamReader(limited, StandardCharsets.UTF_8.newDecoder()));
        Object root = readValue(reader, 0, new int[]{MAX_VALUES});
        if (!(root instanceof JSONObject data) || reader.peek() != JsonToken.END_DOCUMENT
                || !FORMAT.equals(data.opt("format"))) throw new JSONException("Not a configuration");
        if (ConfigurationChecks.integer(data, "version") != VERSION) throw new UnsupportedVersion();
        return new ConfigurationBackup(data, false);
    }

    // Android's JSONObject(String) accepts comments, duplicate keys and trailing data.
    private static Object readValue(JsonReader reader, int depth, int[] remaining) throws IOException, JSONException {
        if (depth > MAX_DEPTH || --remaining[0] < 0) throw new TooLarge();
        switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var object = new JSONObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.has(name)) throw new JSONException("Duplicate field");
                    object.put(name, readValue(reader, depth + 1, remaining));
                }
                reader.endObject();
                return object;
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                var array = new JSONArray();
                while (reader.hasNext()) array.put(readValue(reader, depth + 1, remaining));
                reader.endArray();
                return array;
            }
            case STRING -> { return reader.nextString(); }
            case BOOLEAN -> { return reader.nextBoolean(); }
            case NUMBER -> {
                String value = reader.nextString();
                if (value.indexOf('.') >= 0 || value.indexOf('e') >= 0 || value.indexOf('E') >= 0) {
                    double number = Double.parseDouble(value);
                    if (!Double.isFinite(number)) throw new JSONException("Non-finite number");
                    return number;
                }
                return Long.parseLong(value);
            }
            default -> throw new JSONException("Expected a configuration value");
        }
    }

    // Only explicit configuration fields reach the editor. Runtime permissions, prompts and
    // Android provider registrations belong to this device and must never come from a file.
    boolean replace(Context context) throws JSONException {
        var prefs = Place.preferences(context);
        var before = prefs.getAll();
        var editor = prefs.edit();
        for (var pair : ARRAYS.entrySet()) {
            JSONArray entries = data.getJSONArray(pair.getKey());
            if (entries.length() == 0) editor.remove(pair.getValue());
            else editor.putString(pair.getValue(), entries.toString());
        }
        editor.putInt(ScheduleStore.WORKDAYS, data.getInt("workdays"))
                .putInt(LocationLibrary.INTERVAL_MINUTES, data.getInt("radiusMinutes"))
                .putBoolean(WeekRoutePreview.ENABLED, data.getBoolean("weekRoutes"))
                .putBoolean(ScheduleStore.ENABLED, data.getBoolean("schedule"))
                .putString(FlexibleStore.HOME, data.optString("home", null))
                .putString(LocationLibrary.SELECTED_ID, data.optString("selectionId", null));
        if (data.has("selection")) LocationLibrary.readTarget(data.getJSONObject("selection")).writeTo(editor);
        else MockTarget.clear(editor);
        editor.remove(FlexibleStore.SEED).remove(GroupPicks.SEED);
        if (data.has("visitSeed")) editor.putLong(FlexibleStore.SEED, data.getLong("visitSeed"));
        if (data.has("groupSeed")) editor.putLong(GroupPicks.SEED, data.getLong("groupSeed"));
        editor.remove(FlexibleStore.QUEUE).remove(GroupPicks.LOCKS).remove(MockLocationService.RESUME_SESSION);
        for (String key : before.keySet()) if (key.startsWith("manual_recent_")) editor.remove(key);
        RadiusWalk.clear(editor);
        RouteRun.clear(editor);
        if (editor.commit()) return true;

        // A failed SharedPreferences commit still changes the in-process map. Put it back.
        var rollback = prefs.edit();
        var current = prefs.getAll();
        for (String key : current.keySet()) if (!before.containsKey(key)) rollback.remove(key);
        for (var item : before.entrySet()) {
            String key = item.getKey();
            Object value = item.getValue();
            if (value.equals(current.get(key))) continue;
            if (value instanceof String s) rollback.putString(key, s);
            else if (value instanceof Long n) rollback.putLong(key, n);
            else if (value instanceof Integer n) rollback.putInt(key, n);
            else if (value instanceof Boolean flag) rollback.putBoolean(key, flag);
        }
        rollback.apply();
        return false;
    }
}
