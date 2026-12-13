package io.github.eliotcougar.ambletwin;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.*;

import static io.github.eliotcougar.ambletwin.RoutineTest.*;

final class ConfigurationTest {
    private static String export(Context context) throws Exception {
        var out = new ByteArrayOutputStream();
        ConfigurationBackup.Companion.capture(context).write(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static ConfigurationBackup read(String json) throws Exception {
        return ConfigurationBackup.Companion.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static void reject(String json) throws Exception {
        try {
            read(json);
            throw new AssertionError("Accepted invalid backup");
        } catch (JSONException | IOException | IllegalArgumentException | DateTimeException expected) {
            // Rejected before a preferences editor is opened.
        }
    }

    // Exported through the Android document picker using a synthetic routine.
    private static void importVersionOne() throws Exception {
        Context dest = new Context();
        try (var in = ConfigurationTest.class.getResourceAsStream("/fixtures/chicago-v1.json")) {
            check(in != null, "missing Version 1 fixture");
            var file = ConfigurationBackup.Companion.read(in);
            check(file.getLocations() == 7 && file.getIntervals() == 2 && file.getDrives() == 1
                    && file.getChanges() == 1 && file.getVisits() == 1 && file.getHome().equals("Home"), "Version 1 preview");
            check(file.replace(dest), "Version 1 import");
        }
        check("A".equals(LocationLibrary.INSTANCE.selectedId(dest)) && "A".equals(FlexibleStore.INSTANCE.home(dest))
                && MockTarget.Companion.load(dest).getRadiusMeters() == 160 && LocationLibrary.INSTANCE.radiusIntervalMinutes(dest) == 8,
                "Version 1 selected radius and Home");
        var group = LocationLibrary.INSTANCE.find(dest, "G").getGroup();
        check(group.weight("C") == 3 && group.getAvoid() == 1 && group.getIds().equals(List.of("C","D")), "Version 1 Group");
        var visit = FlexibleStore.INSTANCE.visits(dest).get(0);
        check(visit.getLocation().equals("G") && visit.getChance() == 95 && visit.getReturnHome()
                && visit.getGroupStops().equals(new FlexibleStore.GroupStops(40,2)), "Version 1 multi-stop visit");
        check(ScheduleStore.INSTANCE.workdays(dest) == 63 && ScheduleStore.INSTANCE.entries(dest).get(0).getZone().equals(ZoneId.of("America/Chicago"))
                && DayChanges.Companion.load(dest).get(java.time.LocalDate.of(2026,12,16), "office").getFixed().getEndMinute() == 690,
                "Version 1 dated edit and workdays");
        check(ScheduleStore.INSTANCE.loadFixedPlan(dest).drives().containsKey(new SchedulePlan.PairId("breakfast", "office"))
                && LocationLibrary.INSTANCE.find(dest,"S").getTarget().getRoute().points().size() > 2, "Version 1 offline drives");
        JSONObject copy = new JSONObject(export(dest));
        check(copy.getString("format").equals("geolife.configuration") && copy.getInt("version") == 1
                && copy.getJSONArray("roads").length() == 10 && copy.getBoolean("weekRoutes")
                && !dest.values.containsKey("resume_session"), "interoperable re-export without playback");
        System.out.println("Version 1 import and re-export passed.");
    }

    private static void checkCommitResult() {
        var context = new Context();
        var prefs = Place.Companion.preferences(context);
        context.failNextCommit = true;
        var failures = new ArrayList<String>();
        PreferencesKt.commitOrElse(prefs.edit().putString("queue", "first"), () -> {
            failures.add("first");
            return kotlin.Unit.INSTANCE;
        });
        check(failures.equals(List.of("first")), "synchronous save reports a failed commit");
        PreferencesKt.commitOrElse(prefs.edit().putString("queue", "second"), () -> {
            throw new AssertionError("successful retry reported a failure");
        });
        check("second".equals(prefs.getString("queue", null)), "synchronous save succeeds on retry");
    }

    static void run() throws Exception {
        checkCommitResult();
        importVersionOne();
        Context c = fixture();
        c.values.put("flexible_seed", Long.MIN_VALUE + 7);
        c.values.put("group_pick_seed", Long.MAX_VALUE);
        c.values.put("show_week_routes", true);
        c.values.put("notification_prompt_shown", true);
        c.values.put("resume_session", true);
        c.values.put("manual_recent_G", "A,B");
        LocationLibrary.INSTANCE.save(c, "A", new MockTarget(new Place(a.getLatitude(), a.getLongitude(), "Дом 🏠"), 200), true);
        LocationLibrary.INSTANCE.saveGroup(c, "G", LocationLibrary.Group.Companion.invoke("Cafés", List.of("A","B"), Map.of("A", 4), 1));
        RoadRoute route = new RoadRoute(a, b, geometry, 61000);
        LocationLibrary.INSTANCE.save(c, "R", new MockTarget(new Place(route.getFirst().getLatitude(), route.getFirst().getLongitude(), "Drive"), 0, route), false);
        ScheduleStore.INSTANCE.save(c, new SchedulePlan.Entry("early", "A", 60, 120, ZoneId.of("Europe/Paris"), ScheduleDays.Companion.getWORKDAYS()));
        ScheduleStore.INSTANCE.save(c, fixed("late", "B", 120, 180));
        c.values.put("schedule_drives", new JSONArray().put(new JSONObject().put("from","early").put("to","late").put("route","R")).toString());
        ScheduleStore.INSTANCE.setEnabled(c, true);
        ScheduleStore.INSTANCE.setWorkdays(c, 85);
        LocationLibrary.INSTANCE.setRadiusIntervalMinutes(c, 9);
        FlexibleStore.Visit lunch = new FlexibleStore.Visit("lunch","G",720,780,30,45, ScheduleDays.Companion.getWEEKENDS(),
                false, now.toEpochMilli(), "B", 75, 2, new FlexibleStore.GroupStops(60,2));
        FlexibleStore.INSTANCE.save(c, lunch, "A");
        DayChanges.Companion.update(c, today, "lunch", new DayChanges.Change(null, lunch));
        DayChanges.Companion.update(c, today, "early", new DayChanges.Change(null, null));
        DayChanges.Companion.regenerate(c, today, now);
        var stale = new Place(54.0, 0, "Deleted location");
        c.values.put("flexible_roads", new JSONArray().put(path(a,b)).put(path(b,a)).put(path(a,stale)).toString());
        String json = export(c);
        check(!json.contains("resume_session") && !json.contains("manual_recent") && !json.contains("notification_prompt")
                && !json.contains("Deleted location"), "no session, device state or stale road exported");
        ConfigurationBackup copy = read(json);
        check(copy.getLocations() == 4 && copy.getDrives() == 1 && copy.getVisits() == 1 && copy.getChanges() == 2 && copy.getIntervals() == 2, "preview counts");
        Context dest = new Context();
        LocationLibrary.INSTANCE.save(dest, "old", new MockTarget(b, 50), true);
        dest.values.put("manual_recent_old","A");
        dest.values.put("group_picks","previous");
        dest.values.put("flexible_queue","previous");
        dest.values.put("notification_prompt_shown",false);
        dest.values.put("resume_session",true);
        var before = new HashMap<>(dest.values);
        dest.failNextCommit = true;
        check(!copy.replace(dest) && before.equals(dest.values), "failed commit restores previous data");
        check(copy.replace(dest), "import succeeded");
        check(!dest.values.containsKey("manual_recent_old") && !dest.values.containsKey("group_picks")
                && !dest.values.containsKey("resume_session") && !dest.values.containsKey("flexible_queue")
                && Boolean.FALSE.equals(dest.values.get("notification_prompt_shown")), "device and runtime state");
        check("A".equals(FlexibleStore.INSTANCE.home(dest)) && "A".equals(LocationLibrary.INSTANCE.selectedId(dest))
                && MockTarget.Companion.load(dest).getRadiusMeters() == 200 && LocationLibrary.INSTANCE.find(dest,"old") == null, "replace and selected radius");
        check(LocationLibrary.INSTANCE.find(c,"G").equals(LocationLibrary.INSTANCE.find(dest,"G")) && FlexibleStore.INSTANCE.visits(dest).equals(List.of(lunch)), "group and visit");
        check(ScheduleStore.INSTANCE.entries(c).equals(ScheduleStore.INSTANCE.entries(dest)) && ScheduleStore.INSTANCE.enabled(dest)
                && ScheduleStore.INSTANCE.workdays(dest) == 85 && LocationLibrary.INSTANCE.radiusIntervalMinutes(dest) == 9
                && Boolean.TRUE.equals(dest.values.get("show_week_routes")), "schedule and settings");
        check(DayChanges.Companion.load(c).getEdits().equals(DayChanges.Companion.load(dest).getEdits()) && DayChanges.Companion.load(c).salt(today) == DayChanges.Companion.load(dest).salt(today)
                && FlexibleStore.INSTANCE.seed(dest) == Long.MIN_VALUE + 7 && (long)dest.values.get("group_pick_seed") == Long.MAX_VALUE, "preserve exact seeds and overrides");
        check(LocationLibrary.INSTANCE.find(dest,"R").getTarget().getRoute().getId().equals(route.getId()) && !new FlexibleRoads(dest,null).missing()
                && new JSONArray((String)dest.values.get("flexible_roads")).length() == 2, "offline routes");
        check(read(export(new Context())).replace(dest) && LocationLibrary.INSTANCE.entries(dest).isEmpty()
                && MockTarget.Companion.load(dest) == null && FlexibleStore.INSTANCE.home(dest) == null && !ScheduleStore.INSTANCE.enabled(dest)
                && !FlexibleStore.INSTANCE.present(dest) && !ScheduleStore.INSTANCE.hasDrives(dest), "empty restore clears old fields");

        reject("{}");
        reject(json.substring(0, json.length() - 1));
        reject(json + "{}");
        reject("{\"version\":1," + json.substring(1));
        reject(new JSONObject(json).put("version", 2).toString());
        reject(new JSONObject(json).put("radiusMinutes", 0).toString());
        reject(new JSONObject(json).put("workdays", 1.5).toString());
        reject(new JSONObject(json).put("home", "R").toString());
        reject(new JSONObject(json).put("selectionId", "missing").toString());
        reject(new JSONObject(json).put("locations", new JSONArray()).toString());
        JSONObject invalid = new JSONObject(json);
        invalid.getJSONArray("locations").getJSONObject(0).put("latitude",91);
        reject(invalid.toString());
        invalid = new JSONObject(json);
        invalid.getJSONArray("locations").getJSONObject(2).getJSONArray("members").put("G");
        reject(invalid.toString());
        invalid = new JSONObject(json);
        invalid.getJSONArray("drives").getJSONObject(0).put("to", "missing");
        reject(invalid.toString());
        invalid = new JSONObject(json);
        invalid.getJSONArray("intervals").getJSONObject(0).put("zone","Planet/Mars");
        reject(invalid.toString());
        invalid = new JSONObject(json);
        invalid.getJSONArray("visits").getJSONObject(0).put("chance",101);
        reject(invalid.toString());
        invalid = new JSONObject(json);
        invalid.getJSONArray("roads").getJSONObject(0).getJSONObject("route").put("geometry","?");
        reject(invalid.toString());
        reject("[".repeat(50) + "]".repeat(50));
        reject(" ".repeat(16 * 1024 * 1024) + json);
        System.out.println("Configuration round-trip, rollback and invalid input checks passed.");
    }
}
