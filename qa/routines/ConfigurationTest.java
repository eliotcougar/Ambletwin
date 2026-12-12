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
        ConfigurationBackup.capture(context).write(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static ConfigurationBackup read(String json) throws Exception {
        return ConfigurationBackup.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    private static void reject(String json) throws Exception {
        try {
            read(json);
            throw new AssertionError("Accepted invalid backup");
        } catch (JSONException | IOException | IllegalArgumentException | DateTimeException expected) {
            // Rejected before a preferences editor is opened.
        }
    }

    // Exported through the Android document picker in Geolife 0.11.0 using a synthetic routine.
    private static void importGeolife() throws Exception {
        Context dest = new Context();
        try (var in = ConfigurationTest.class.getResourceAsStream("/fixtures/geolife-0.11.0.json")) {
            check(in != null, "missing Geolife fixture");
            var file = ConfigurationBackup.read(in);
            check(file.locations == 7 && file.intervals == 2 && file.drives == 1
                    && file.changes == 1 && file.visits == 1 && file.home.equals("Home"), "Geolife preview");
            check(file.replace(dest), "Geolife import");
        }
        check("A".equals(LocationLibrary.selectedId(dest)) && "A".equals(FlexibleStore.home(dest))
                && MockTarget.load(dest).radiusMeters() == 160 && LocationLibrary.radiusIntervalMinutes(dest) == 8,
                "Geolife selected radius and Home");
        var group = LocationLibrary.find(dest, "G").group();
        check(group.weight("C") == 3 && group.avoid() == 1 && group.ids().equals(List.of("C","D")), "Geolife Group");
        var visit = FlexibleStore.visits(dest).get(0);
        check(visit.location().equals("G") && visit.chance() == 95 && visit.returnHome()
                && visit.groupStops().equals(new FlexibleStore.GroupStops(40,2)), "Geolife multi-stop visit");
        check(ScheduleStore.workdays(dest) == 63 && ScheduleStore.entries(dest).get(0).zone().equals(ZoneId.of("America/Chicago"))
                && DayChanges.load(dest).get(java.time.LocalDate.of(2026,12,16), "office").fixed().endMinute() == 690,
                "Geolife dated edit and workdays");
        check(ScheduleStore.loadFixedPlan(dest).drives().containsKey(new SchedulePlan.PairId("breakfast", "office"))
                && LocationLibrary.find(dest,"S").target().route().points().size() > 2, "Geolife offline drives");
        JSONObject copy = new JSONObject(export(dest));
        check(copy.getString("format").equals("geolife.configuration") && copy.getInt("version") == 1
                && copy.getJSONArray("roads").length() == 10 && copy.getBoolean("weekRoutes")
                && !dest.values.containsKey("resume_session"), "interoperable re-export without playback");
        System.out.println("Geolife 0.11.0 import and re-export passed.");
    }

    static void run() throws Exception {
        importGeolife();
        Context c = fixture();
        c.values.put("flexible_seed", Long.MIN_VALUE + 7);
        c.values.put("group_pick_seed", Long.MAX_VALUE);
        c.values.put("show_week_routes", true);
        c.values.put("notification_prompt_shown", true);
        c.values.put("resume_session", true);
        c.values.put("manual_recent_G", "A,B");
        LocationLibrary.save(c, "A", new MockTarget(new Place(a.latitude(), a.longitude(), "Дом 🏠"), 200), true);
        LocationLibrary.saveGroup(c, "G", new LocationLibrary.Group("Cafés", List.of("A","B"), Map.of("A", 4), 1));
        RoadRoute route = new RoadRoute(a, b, geometry, 61000);
        LocationLibrary.save(c, "R", new MockTarget(new Place(route.first().latitude(), route.first().longitude(), "Drive"), 0, route), false);
        ScheduleStore.save(c, new SchedulePlan.Entry("early", "A", 60, 120, ZoneId.of("Europe/Paris"), ScheduleDays.WORKDAYS));
        ScheduleStore.save(c, fixed("late", "B", 120, 180));
        c.values.put("schedule_drives", new JSONArray().put(new JSONObject().put("from","early").put("to","late").put("route","R")).toString());
        ScheduleStore.setEnabled(c, true);
        ScheduleStore.setWorkdays(c, 85);
        LocationLibrary.setRadiusIntervalMinutes(c, 9);
        FlexibleStore.Visit lunch = new FlexibleStore.Visit("lunch","G",720,780,30,45, ScheduleDays.WEEKENDS,
                false, now.toEpochMilli(), "B", 75, 2, new FlexibleStore.GroupStops(60,2));
        FlexibleStore.save(c, lunch, "A");
        DayChanges.update(c, today, "lunch", new DayChanges.Change(null, lunch));
        DayChanges.update(c, today, "early", new DayChanges.Change(null, null));
        DayChanges.regenerate(c, today, now);
        var stale = new Place(54.0, 0, "Deleted location");
        c.values.put("flexible_roads", new JSONArray().put(path(a,b)).put(path(b,a)).put(path(a,stale)).toString());
        String json = export(c);
        check(!json.contains("resume_session") && !json.contains("manual_recent") && !json.contains("notification_prompt")
                && !json.contains("Deleted location"), "no session, device state or stale road exported");
        ConfigurationBackup copy = read(json);
        check(copy.locations == 4 && copy.drives == 1 && copy.visits == 1 && copy.changes == 2 && copy.intervals == 2, "preview counts");
        Context dest = new Context();
        LocationLibrary.save(dest, "old", new MockTarget(b, 50), true);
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
        check("A".equals(FlexibleStore.home(dest)) && "A".equals(LocationLibrary.selectedId(dest))
                && MockTarget.load(dest).radiusMeters() == 200 && LocationLibrary.find(dest,"old") == null, "replace and selected radius");
        check(LocationLibrary.find(c,"G").equals(LocationLibrary.find(dest,"G")) && FlexibleStore.visits(dest).equals(List.of(lunch)), "group and visit");
        check(ScheduleStore.entries(c).equals(ScheduleStore.entries(dest)) && ScheduleStore.enabled(dest)
                && ScheduleStore.workdays(dest) == 85 && LocationLibrary.radiusIntervalMinutes(dest) == 9
                && Boolean.TRUE.equals(dest.values.get("show_week_routes")), "schedule and settings");
        check(DayChanges.load(c).edits.equals(DayChanges.load(dest).edits) && DayChanges.load(c).salt(today) == DayChanges.load(dest).salt(today)
                && FlexibleStore.seed(dest) == Long.MIN_VALUE + 7 && (long)dest.values.get("group_pick_seed") == Long.MAX_VALUE, "preserve exact seeds and overrides");
        check(LocationLibrary.find(dest,"R").target().route().id().equals(route.id()) && !new FlexibleRoads(dest,null).missing()
                && new JSONArray((String)dest.values.get("flexible_roads")).length() == 2, "offline routes");
        check(read(export(new Context())).replace(dest) && LocationLibrary.entries(dest).isEmpty()
                && MockTarget.load(dest) == null && FlexibleStore.home(dest) == null && !ScheduleStore.enabled(dest)
                && !FlexibleStore.present(dest) && !ScheduleStore.hasDrives(dest), "empty restore clears old fields");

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
