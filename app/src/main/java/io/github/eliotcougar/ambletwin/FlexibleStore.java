package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class FlexibleStore {
    static final String VISITS = "flexible_visits";
    static final String HOME = "flexible_home";
    static final String SEED = "flexible_seed";
    static final String QUEUE = "flexible_queue";
    private static final int ITINERARY_FORMAT = 3;
    static final int MAX_STAY_MINUTES = 24 * 60;

    record GroupStops(int chance, int limit) {
        static final GroupStops SINGLE = new GroupStops(0, 2);

        GroupStops {
            if (chance < 0 || chance > 100 || limit < 2) throw new IllegalArgumentException("Invalid Group stop settings");
        }

        int count(int members, long seed) {
            if (chance == 0 || members < 2) return 1;
            var random = new java.util.SplittableRandom(seed);
            int count = 1;
            while (count < Math.min(members, limit) && random.nextInt(100) < chance) count++;
            return count;
        }
    }

    record Visit(String id, String location, int earliest, int latest, int minimum, int maximum,
                 ScheduleDays days, boolean returnHome, long savedAt, String afterLocation, int chance, int priority,
                 GroupStops groupStops) {
        Visit(String id, String location, int earliest, int latest, int minimum, int maximum,
              ScheduleDays days, boolean returnHome, long savedAt, String afterLocation, int chance, int priority) {
            this(id, location, earliest, latest, minimum, maximum, days, returnHome, savedAt, afterLocation,
                    chance, priority, GroupStops.SINGLE);
        }
        Visit(String id, String location, int earliest, int latest, int minimum, int maximum,
              ScheduleDays days, boolean returnHome, long savedAt, String afterLocation) {
            this(id, location, earliest, latest, minimum, maximum, days, returnHome, savedAt, afterLocation, 100, 1);
        }
        Visit(String id, String location, int earliest, int latest, int minimum, int maximum,
              ScheduleDays days, boolean returnHome, long savedAt) {
            this(id, location, earliest, latest, minimum, maximum, days, returnHome, savedAt, null);
        }

        Visit {
            if (chance < 0 || chance > 100 || priority < 0 || priority > 2 || earliest < 0 || latest < 0 || earliest >= 1440 || latest >= 1440
                    || minimum < 1 || maximum < minimum || maximum > MAX_STAY_MINUTES
                    || (returnHome && afterLocation != null)) {
                throw new IllegalArgumentException("Invalid flexible visit");
            }
        }

        boolean leavesImmediately() { return returnHome || afterLocation != null; }

        Visit savedAt(long time) {
            return new Visit(id, location, earliest, latest, minimum, maximum, days, returnHome, time, afterLocation, chance, priority, groupStops);
        }
    }

    private FlexibleStore() {}

    static boolean present(Context context) { return Place.preferences(context).contains(VISITS); }

    static String home(Context context) { return Place.preferences(context).getString(HOME, null); }

    static boolean isHome(LocationLibrary.Entry entry) {
        return entry != null && entry.target() != null && entry.target().route() == null;
    }

    static void setHome(Context context, String home) {
        Place.preferences(context).edit().putString(HOME, home).apply();
    }

    static void replaceReferences(Context context, SharedPreferences.Editor editor, Set<String> removed, String replacement) {
        if (removed.contains(home(context))) editor.putString(HOME, replacement);
        List<Visit> visits = visits(context);
        List<Visit> result = new ArrayList<>();
        for (Visit visit : visits) {
            boolean destination = removed.contains(visit.location());
            boolean after = removed.contains(visit.afterLocation());
            if (!destination && !after) {
                result.add(visit);
            } else if (replacement != null) {
                result.add(new Visit(visit.id(), destination ? replacement : visit.location(), visit.earliest(), visit.latest(),
                        visit.minimum(), visit.maximum(), visit.days(), visit.returnHome(), System.currentTimeMillis(),
                        after ? replacement : visit.afterLocation(), visit.chance(), visit.priority(), visit.groupStops()));
            }
        }
        if (!visits.equals(result)) writeVisits(editor, result);
    }

    static void save(Context context, Visit visit, String home) {
        Map<String, Visit> visits = new LinkedHashMap<>();
        for (Visit existing : visits(context)) {
            visits.put(existing.id(), existing);
        }
        visits.put(visit.id(), visit);
        SharedPreferences.Editor editor = Place.preferences(context).edit().putString(HOME, home);
        writeVisits(editor, visits.values());
        editor.apply();
    }

    static void delete(Context context, String id) {
        List<Visit> visits = visits(context);
        visits.removeIf(visit -> visit.id().equals(id));
        SharedPreferences.Editor editor = Place.preferences(context).edit();
        writeVisits(editor, visits);
        DayChanges.removeRule(context, editor, id);
        editor.apply();
    }

    private static void writeVisits(SharedPreferences.Editor editor, Iterable<Visit> visits) {
        JSONArray array = new JSONArray();
        try {
            for (Visit visit : visits) {
                array.put(encode(visit));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not save flexible visits", error);
        }
        editor.putString(VISITS, array.toString());
    }

    static JSONObject encode(Visit visit) throws JSONException {
        return new JSONObject().put("id", visit.id()).put("location", visit.location())
                .put("earliest", visit.earliest()).put("latest", visit.latest())
                .put("minimum", visit.minimum()).put("maximum", visit.maximum())
                .put("daysKind", visit.days().kind().name()).put("days", visit.days().mask())
                .put("returnHome", visit.returnHome()).put("savedAt", visit.savedAt())
                .put("chance", visit.chance()).put("priority", visit.priority()).put("after", visit.afterLocation())
                .put("continueChance", visit.groupStops().chance()).put("stopLimit", visit.groupStops().limit());
    }

    static Visit decode(JSONObject item) throws JSONException {
        ScheduleDays days = new ScheduleDays(ScheduleDays.Kind.valueOf(item.getString("daysKind")), item.getInt("days"));
        return new Visit(item.getString("id"), item.getString("location"), item.getInt("earliest"),
                item.getInt("latest"), item.getInt("minimum"), item.getInt("maximum"), days,
                item.getBoolean("returnHome"), item.getLong("savedAt"), item.optString("after", null),
                item.optInt("chance", 100), item.optInt("priority", 1),
                new GroupStops(item.optInt("continueChance", 0), item.optInt("stopLimit", 2)));
    }

    static List<Visit> visits(Context context) {
        List<Visit> visits = new ArrayList<>();
        for (JSONObject item : loadArray(context, VISITS)) {
            try {
                visits.add(decode(item));
            } catch (JSONException | IllegalArgumentException error) {
                Log.w("Ambletwin", "Could not read a flexible visit", error);
            }
        }
        return visits;
    }

    static synchronized long seed(Context context) {
        var prefs = Place.preferences(context);
        if (!prefs.contains(SEED)) {
            prefs.edit().putLong(SEED, new SecureRandom().nextLong()).apply();
        }
        return prefs.getLong(SEED, 0L);
    }

    static int revision(Context context) {
        var prefs = Place.preferences(context);
        Set<String> used = new HashSet<>();
        used.add(home(context));
        for (Visit visit : visits(context)) {
            used.add(visit.location());
            used.add(visit.afterLocation());
        }
        for (SchedulePlan.Entry interval : ScheduleStore.entries(context)) {
            used.add(interval.locationId());
        }
        DayChanges.load(context).references(used);
        for (JSONObject drive : loadArray(context, "schedule_drives")) {
            used.add(drive.optString("route"));
        }
        List<LocationLibrary.Entry> library = LocationLibrary.entries(context);
        for (LocationLibrary.Entry entry : library) {
            if (used.contains(entry.id()) && entry.group() != null) {
                used.addAll(entry.group().ids());
            }
        }
        int places = 0;
        for (LocationLibrary.Entry entry : library) {
            if (used.contains(entry.id())) {
                MockTarget target = entry.target();
                places += target == null ? Objects.hash(entry.id(), entry.group())
                        : Objects.hash(entry.id(), target.center(), target.radiusMeters(),
                                target.route() == null ? null : target.route().id());
            }
        }
        return Objects.hash(ITINERARY_FORMAT, prefs.getString(VISITS, ""), prefs.getString(HOME, ""),
                places, prefs.getString("schedule_intervals", ""), prefs.getString(DayChanges.KEY, ""),
                prefs.getString("schedule_drives", ""), ScheduleStore.workdays(context));
    }

    record Queue(int revision, LocalDate day, List<FlexibleSchedule.Segment> segments, List<String> missed,
                 int roads, Map<String, FlexibleSchedule.Problem> issues, boolean partialTrip) {
        Queue(int revision, LocalDate day, List<FlexibleSchedule.Segment> segments, List<String> missed,
              int roads, Map<String, FlexibleSchedule.Problem> issues) {
            this(revision, day, segments, missed, roads, issues, false);
        }
        long start() { return segments.get(0).start(); }
        long end() { return segments.get(segments.size() - 1).end(); }
    }

    static Map<LocalDate, Queue> queued(Context context) {
        Map<LocalDate, Queue> result = new LinkedHashMap<>();
        for (JSONObject item : loadArray(context, QUEUE)) {
            try {
                LocalDate date = LocalDate.parse(item.getString("day"));
                JSONArray list = item.getJSONArray("segments");
                List<FlexibleSchedule.Segment> segments = new ArrayList<>();
                for (int i = 0; i < list.length(); i++) {
                    JSONObject leg = list.getJSONObject(i);
                    segments.add(new FlexibleSchedule.Segment(leg.getString("id"), leg.getString("visit"),
                            FlexibleSchedule.Kind.valueOf(leg.getString("kind")), leg.getString("location"),
                            LocationLibrary.readTarget(leg.getJSONObject("target")), ZoneId.of(leg.getString("zone")),
                            leg.getLong("start"), leg.getLong("end")));
                }
                if (!segments.isEmpty()) {
                    List<String> missed = new ArrayList<>();
                    JSONArray failures = item.optJSONArray("missed");
                    for (int i = 0; failures != null && i < failures.length(); i++) {
                        missed.add(failures.getString(i));
                    }
                    Map<String, FlexibleSchedule.Problem> issues = new LinkedHashMap<>();
                    JSONArray details = item.optJSONArray("issues");
                    for (int i = 0; details != null && i < details.length(); i++) {
                        JSONObject detail = details.getJSONObject(i);
                        issues.put(detail.getString("id"), new FlexibleSchedule.Problem(
                                FlexibleSchedule.Reason.valueOf(detail.getString("cause")), detail.optString("from"),
                                detail.optLong("ready"), detail.optLong("travel"), detail.optLong("latest"),
                                ZoneId.of(detail.optString("zone", "UTC"))));
                    }
                    result.put(date, new Queue(item.getInt("revision"), date, segments, missed,
                            item.optInt("roads"), issues, item.optBoolean("partialTrip")));
                }
            } catch (JSONException | IllegalArgumentException | DateTimeException error) {
                Log.w("Ambletwin", "Could not read a queued itinerary", error);
            }
        }
        return result;
    }

    static void remember(Context context, Queue queue, LocalDate today) {
        Map<LocalDate, Queue> current = queued(context);
        current.entrySet().removeIf(item -> item.getKey().isBefore(today.minusDays(8)));
        if (queue.segments().isEmpty()) current.remove(queue.day());
        else current.put(queue.day(), queue);
        JSONArray array = new JSONArray();
        try {
            for (Queue day : current.values()) {
                JSONArray segments = new JSONArray();
                for (FlexibleSchedule.Segment segment : day.segments()) {
                    segments.put(new JSONObject().put("id", segment.id()).put("visit", segment.visitId())
                            .put("kind", segment.kind().name()).put("location", segment.locationId())
                            .put("target", LocationLibrary.encodeTarget(segment.target()))
                            .put("zone", segment.zone().getId()).put("start", segment.start()).put("end", segment.end()));
                }
                JSONArray issues = new JSONArray();
                for (var entry : day.issues().entrySet()) {
                    var problem = entry.getValue();
                    issues.put(new JSONObject().put("id", entry.getKey()).put("cause", problem.reason().name())
                            .put("from", problem.from()).put("ready", problem.ready()).put("travel", problem.travel())
                            .put("latest", problem.latest()).put("zone", problem.zone().getId()));
                }
                array.put(new JSONObject().put("day", day.day().toString()).put("revision", day.revision())
                        .put("roads", day.roads()).put("issues", issues).put("partialTrip", day.partialTrip())
                        .put("segments", segments).put("missed", new JSONArray(day.missed())));
            }
            // Commit before the first fix of a newly queued itinerary can be published.
            if (!Place.preferences(context).edit().putString(QUEUE, array.toString()).commit()) {
                Log.w("Ambletwin", "Could not persist the queued itinerary");
            }
        } catch (JSONException error) {
            Log.w("Ambletwin", "Could not save the queued itinerary", error);
        }
    }

    static List<JSONObject> loadArray(Context context, String key) {
        return readArray(Place.preferences(context).getString(key, "[]"), key);
    }

    static List<JSONObject> readArray(String json, String key) {
        List<JSONObject> items = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item != null) {
                    items.add(item);
                }
            }
        } catch (JSONException error) {
            Log.w("Ambletwin", "Could not read " + key, error);
        }
        return items;
    }
}
