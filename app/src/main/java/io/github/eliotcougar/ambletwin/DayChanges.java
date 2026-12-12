package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

/** Sparse exceptions keyed by the rule and the start date in its destination's calendar. */
final class DayChanges {
    static final String KEY = "schedule_exceptions";
    record Key(LocalDate day, String id) {}
    record Change(SchedulePlan.Entry fixed, FlexibleStore.Visit visit) {
        boolean skipped() { return fixed == null && visit == null; }
    }
    record Roll(long seed, long cutoff) {}
    final Map<Key, Change> edits = new LinkedHashMap<>();
    private final Map<LocalDate, Roll> rolls = new LinkedHashMap<>();

    static DayChanges load(Context context) {
        DayChanges result = new DayChanges();
        for (JSONObject item : FlexibleStore.loadArray(context, KEY)) {
            try {
                LocalDate date = LocalDate.parse(item.getString("date"));
                if (item.has("seed")) {
                    result.rolls.put(date, new Roll(item.getLong("seed"), item.getLong("cutoff")));
                    continue;
                }
                String id = item.getString("rule");
                SchedulePlan.Entry fixed = item.has("start") ? new SchedulePlan.Entry(id, item.getString("location"),
                        item.getInt("start"), item.getInt("end"), ZoneId.of(item.getString("zone")), ScheduleDays.DAILY) : null;
                FlexibleStore.Visit visit = item.has("earliest") ? FlexibleStore.decode(item) : null;
                result.edits.put(new Key(date, id), new Change(fixed, visit));
            } catch (JSONException | IllegalArgumentException | DateTimeException invalid) {
                Log.w("Ambletwin", "Invalid schedule exception", invalid);
            }
        }
        return result;
    }

    private void write(SharedPreferences.Editor editor) {
        LocalDate oldest = LocalDate.now(ZoneOffset.UTC).minusDays(32);
        JSONArray data = new JSONArray();
        try {
            for (var pair : edits.entrySet()) {
                Key key = pair.getKey();
                if (key.day().isBefore(oldest)) continue;
                Change change = pair.getValue();
                JSONObject item = change.visit() == null ? new JSONObject() : FlexibleStore.encode(change.visit());
                SchedulePlan.Entry fixed = change.fixed();
                if (fixed != null) {
                    item.put("location", fixed.locationId()).put("start", fixed.startMinute())
                            .put("end", fixed.endMinute()).put("zone", fixed.zone().getId());
                }
                data.put(item.put("date", key.day().toString()).put("rule", key.id()));
            }
            for (var pair : rolls.entrySet()) {
                if (!pair.getKey().isBefore(oldest)) data.put(new JSONObject().put("date", pair.getKey().toString())
                        .put("seed", pair.getValue().seed()).put("cutoff", pair.getValue().cutoff()));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not save schedule exceptions", error);
        }
        editor.putString(KEY, data.toString());
    }

    Change get(LocalDate day, String id) { return edits.get(new Key(day, id)); }

    void put(LocalDate day, String id, Change change) {
        Key key = new Key(day, id);
        if (change == null) edits.remove(key);
        else edits.put(key, change);
    }

    static void update(Context context, LocalDate day, String id, Change change) {
        DayChanges changes = load(context);
        changes.put(day, id, change);
        var editor = Place.preferences(context).edit();
        changes.write(editor);
        editor.apply();
    }

    static void regenerate(Context context, LocalDate date, Instant now) {
        DayChanges changes = load(context);
        changes.rolls.put(date, new Roll(new SplittableRandom().nextLong(), now.toEpochMilli()));
        var editor = Place.preferences(context).edit();
        changes.write(editor);
        editor.apply();
    }

    long salt(LocalDate date) {
        Roll roll = rolls.get(date);
        return roll == null ? 0 : roll.seed();
    }

    long cutoff(LocalDate date) {
        Roll roll = rolls.get(date);
        return roll == null ? Long.MIN_VALUE : roll.cutoff();
    }

    static void removeRule(Context context, SharedPreferences.Editor editor, String id) {
        DayChanges changes = load(context);
        if (changes.edits.keySet().removeIf(key -> key.id().equals(id))) changes.write(editor);
    }

    void references(Set<String> used) {
        for (Change change : edits.values()) {
            if (change.fixed() != null) used.add(change.fixed().locationId());
            if (change.visit() != null) {
                used.add(change.visit().location());
                used.add(change.visit().afterLocation());
            }
        }
    }

    static void replace(Context context, SharedPreferences.Editor editor, Set<String> removed, String replacement, ZoneId zone) {
        DayChanges changes = load(context);
        var deleted = new java.util.HashSet<String>();
        if (replacement == null) {
            for (var entry : ScheduleStore.entries(context)) if (removed.contains(entry.locationId())) deleted.add(entry.id());
            for (var visit : FlexibleStore.visits(context)) {
                if (removed.contains(visit.location()) || (visit.afterLocation() != null && removed.contains(visit.afterLocation()))) deleted.add(visit.id());
            }
        }
        boolean changed = changes.edits.keySet().removeIf(key -> deleted.contains(key.id()));
        for (var pair : changes.edits.entrySet()) {
            Change change = pair.getValue();
            var entry = change.fixed();
            var visit = change.visit();
            if (entry != null && removed.contains(entry.locationId())) {
                pair.setValue(new Change(replacement == null ? null : new SchedulePlan.Entry(entry.id(), replacement,
                        entry.startMinute(), entry.endMinute(), zone, entry.days()), null));
            } else if (visit != null && (removed.contains(visit.location()) || (visit.afterLocation() != null && removed.contains(visit.afterLocation())))) {
                pair.setValue(new Change(null, replacement == null ? null : new FlexibleStore.Visit(visit.id(),
                        removed.contains(visit.location()) ? replacement : visit.location(), visit.earliest(), visit.latest(),
                        visit.minimum(), visit.maximum(), visit.days(), visit.returnHome(), visit.savedAt(),
                        visit.afterLocation() != null && removed.contains(visit.afterLocation()) ? replacement : visit.afterLocation(), visit.chance(), visit.priority(), visit.groupStops())));
            } else continue;
            changed = true;
        }
        if (changed) changes.write(editor);
    }
}
