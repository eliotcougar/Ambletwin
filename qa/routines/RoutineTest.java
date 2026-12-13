package io.github.eliotcougar.ambletwin;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.*;
import java.util.*;

/** Deterministic JVM regression checks with synthetic locations and no network. */
public class RoutineTest {
    static final LocalDate today = LocalDate.now(ZoneOffset.UTC);
    static final Instant now = today.atTime(7, 0).toInstant(ZoneOffset.UTC);
    static final Place a = new Place(48.859007, 2.293434, "A");
    static final Place b = new Place(48.860124, 2.295024, "B");
    static final String geometry = "}vbe|Asj~jCe@u@iDuF_@m@i}@qwA";

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static JSONObject coord(Place place) throws Exception {
        return new JSONObject().put("lat", place.getLatitude()).put("lon", place.getLongitude()).put("zone", "UTC");
    }

    static JSONObject path(Place origin, Place destination) throws Exception {
        return new JSONObject().put("from", coord(origin)).put("to", coord(destination))
                .put("route", new RoadRoute(origin, destination, geometry, 61000).toJson());
    }

    static Context fixture() throws Exception {
        Context c = new Context();
        c.values.put("flexible_seed", 4000L);
        c.values.put("group_pick_seed", 5000L);
        LocationLibrary.INSTANCE.save(c, "A", new MockTarget(a, 0), false);
        LocationLibrary.INSTANCE.save(c, "B", new MockTarget(b, 0), false);
        c.values.put("flexible_zones", new JSONArray().put(coord(a)).put(coord(b)).toString());
        c.values.put("flexible_roads", new JSONArray().put(path(a, b)).put(path(b, a)).toString());
        return c;
    }

    static FlexibleStore.Visit visit(String id, String where, int start, int duration, int chance, int priority) {
        return new FlexibleStore.Visit(id, where, start, start, duration, duration, ScheduleDays.Companion.getDAILY(),
                true, now.toEpochMilli(), null, chance, priority);
    }

    static SchedulePlan.Entry fixed(String rule, String where, int start, int end) {
        return new SchedulePlan.Entry(rule, where, start, end, ZoneOffset.UTC, ScheduleDays.Companion.getDAILY());
    }

    static List<String> visits(SchedulePlan plan, LocalDate date) {
        List<String> result = new ArrayList<>();
        for (var row : plan.localDayTimeline(date, now)) {
            var match = row.getMatch();
            String id = match.getSlot().getEntry().getId();
            if (match.getInInterval() && id.endsWith(":VISIT")) result.add(FlexibleSchedule.Companion.visitId(id));
        }
        return result;
    }

    static void overrides() throws Exception {
        Context c = fixture();
        ScheduleStore.INSTANCE.save(c, fixed("office", "A", 1380, 90));
        DayChanges.Companion.update(c, today, "office", new DayChanges.Change(fixed("office", "B", 1320, 60), null));
        SchedulePlan plan = ScheduleStore.INSTANCE.loadPlan(c);
        Instant midnight = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        check(plan.targetAt(midnight).displayedLocationId().equals("B"), "overnight date override");
        check(plan.targetAt(midnight.plusSeconds(86400)).displayedLocationId().equals("A"), "next day unaffected");
        DayChanges.Companion.update(c, today, "office", new DayChanges.Change(null, null));
        var held = ScheduleStore.INSTANCE.loadPlan(c).targetAt(midnight);
        check(!held.getInInterval() && held.displayedLocationId().equals("A"), "skip still holds previous location");
        DayChanges.Companion.update(c, today, "office", null);
        check(ScheduleStore.INSTANCE.loadPlan(c).targetAt(midnight).getInInterval(), "restore fixed");
        ScheduleStore.INSTANCE.delete(c, "office");
        FlexibleStore.INSTANCE.save(c, visit("lunch", "A", 720, 30, 100, 1), "A");
        var flex = ScheduleStore.INSTANCE.loadPlan(c).flexible();
        flex.queue(now);
        flex.freeze(today, now);
        DayChanges.Companion.update(c, today, "lunch", new DayChanges.Change(null, null));
        plan = ScheduleStore.INSTANCE.loadPlan(c);
        check(visits(plan, today).isEmpty(), "skip today");
        check(visits(plan, today.plusDays(1)).equals(List.of("lunch")), "tomorrow intact");
        check(!ScheduleStore.INSTANCE.loadPlan(c).targetAt(now.plusSeconds(19000)).getSlot().getEntry().getId().endsWith(":VISIT"),
                "a stale queue cannot restore a skip after restart");
        DayChanges.Companion.update(c, today, "lunch", new DayChanges.Change(null, visit("lunch", "B", 780, 40, 100, 1)));
        check(ScheduleStore.INSTANCE.loadPlan(c).targetAt(now.plusSeconds(22000)).displayedLocationId().equals("B"), "one-time change");
        LocationLibrary.INSTANCE.remove(c, "B", "A", ZoneOffset.UTC);
        check(DayChanges.Companion.load(c).get(today, "lunch").getVisit().getLocation().equals("A"), "one-time replacement");
        FlexibleStore.INSTANCE.delete(c, "lunch");
        check(DayChanges.Companion.load(c).getEdits().isEmpty(), "clean exceptions when deleting a rule");
    }

    static void chanceAndPriority() throws Exception {
        Context c = fixture();
        FlexibleStore.INSTANCE.save(c, visit("early", "A", 540, 30, 100, 1), "A");
        FlexibleStore.INSTANCE.save(c, visit("important", "A", 550, 120, 100, 2), "A");
        FlexibleStore.INSTANCE.save(c, visit("late", "A", 600, 30, 100, 1), "A");
        FlexibleStore.INSTANCE.save(c, visit("off", "A", 720, 30, 0, 1), "A");
        var plan = ScheduleStore.INSTANCE.loadPlan(c);
        check(visits(plan, today).equals(List.of("important")), "high priority beats two normal visits");
        check(plan.flexible().omittedOn(today).equals(List.of("off")), "0% not a conflict");
        DayChanges.Companion.update(c, today, "off", new DayChanges.Change(null, visit("off", "A", 720, 30, 100, 1)));
        check(visits(ScheduleStore.INSTANCE.loadPlan(c), today).contains("off"), "force one occurrence");
        c = fixture();
        FlexibleStore.INSTANCE.save(c, visit("maybe", "A", 540, 30, 70, 1), "A");
        int count = 0;
        for (long seed = 0; seed < 500; seed++) {
            c.values.put("flexible_seed", seed);
            var result = visits(ScheduleStore.INSTANCE.loadPlan(c), today);
            if (!result.isEmpty()) count++;
            check(result.equals(visits(ScheduleStore.INSTANCE.loadPlan(c), today)), "stable probability on reload");
        }
        check(count > 310 && count < 390, "70% frequency " + count);
        System.out.println("70% probability selected " + count + " out of 500 draws");
    }

    static void groups() throws Exception {
        Context c = fixture();
        var group = LocationLibrary.Group.Companion.invoke("Restaurants", List.of("A", "B"), Map.of("B", 4), 1);
        LocationLibrary.INSTANCE.saveGroup(c, "G", group);
        var random = new SplittableRandom(29);
        int count = 0;
        for (int i = 0; i < 10000; i++) count += group.choose(group.getIds(), List.of(), random);
        check(count > 7800 && count < 8200, "weighted draw " + count);
        System.out.println("4x weight selected " + count + " out of 10000 draws");
        check(group.choose(List.of("B"), List.of("B"), random) == 0, "one reachable member");
        FlexibleStore.INSTANCE.save(c, visit("lunch", "G", 720, 30, 100, 1), "A");
        var plan = ScheduleStore.INSTANCE.loadPlan(c);
        String previous = "";
        for (int i = 0; i < 7; i++) {
            var date = today.plusDays(i);
            String member = plan.targetAt(date.atTime(12, 10).toInstant(ZoneOffset.UTC)).displayedLocationId();
            check(!member.equals(previous), "repeat in flexible week");
            previous = member;
        }
        FlexibleStore.INSTANCE.delete(c, "lunch");
        ScheduleStore.INSTANCE.save(c, fixed("noon", "G", 720, 750));
        plan = ScheduleStore.INSTANCE.loadPlan(c);
        previous = "";
        for (int i = 0; i < 7; i++) {
            String member = plan.targetAt(today.plusDays(i).atTime(12, 10).toInstant(ZoneOffset.UTC)).displayedLocationId();
            check(!member.equals(previous), "repeat in fixed week");
            previous = member;
        }
    }

    static void fixedRegeneration() throws Exception {
        Context c = fixture();
        LocationLibrary.INSTANCE.saveGroup(c, "G", LocationLibrary.Group.Companion.invoke("Restaurants", List.of("A", "B"), Map.of(), 0));
        ScheduleStore.INSTANCE.save(c, fixed("first", "G", 540, 600));
        ScheduleStore.INSTANCE.save(c, fixed("later", "A", 580, 620));
        var morning = today.atTime(9, 10).toInstant(ZoneOffset.UTC);
        var noon = today.atTime(12, 0).toInstant(ZoneOffset.UTC);
        DayChanges.Companion.regenerate(c, today, now);
        var original = ScheduleStore.INSTANCE.loadPlan(c);
        check(original.overlaps(today).size() == 1, "overlapping fixed stops are visible");
        var picked = original.targetAt(morning).displayedLocationId();
        var completed = original.settledPicks(today, noon);
        check(completed.size() == 1, "remember a completed Group even after a different stop");
        original.groupPicks().remember(c, completed, noon);
        DayChanges.Companion.regenerate(c, today, noon);
        check(ScheduleStore.INSTANCE.loadPlan(c).targetAt(morning).displayedLocationId().equals(picked), "completed Group preserved");
    }

    static void regeneration() throws Exception {
        var c = fixture();
        FlexibleStore.INSTANCE.save(c, visit("breakfast", "A", 480, 20, 100, 1), "A");
        FlexibleStore.INSTANCE.save(c, visit("lunch", "B", 720, 30, 100, 1), "A");
        FlexibleStore.INSTANCE.save(c, new FlexibleStore.Visit("dinner", "A", 1080, 1160, 30, 60,
                ScheduleDays.Companion.getDAILY(), false, now.toEpochMilli()), "A");
        var old = ScheduleStore.INSTANCE.loadPlan(c);
        Instant driving = now.plusSeconds(17970);
        var fix = old.targetAt(driving);
        check(fix.getSlot().getScheduledDrive(), "inbound drive");
        old.flexible().freeze(today, driving);
        var dinner = old.nextStartAfter(now.plusSeconds(30000));
        DayChanges.Companion.regenerate(c, today, driving);
        var plan = ScheduleStore.INSTANCE.loadPlan(c);
        check(plan.targetAt(driving).occurrenceId().equals(fix.occurrenceId()), "current drive preserved");
        check(plan.targetAt(now.plusSeconds(18500)).displayedLocationId().equals("B"), "locked visit preserved");
        check(plan.targetAt(now.plusSeconds(20400)).displayedLocationId().equals("A"), "return home preserved");
        check(visits(plan, today).equals(List.of("breakfast", "lunch", "dinner")), "completed and future stops");
        check(!plan.nextStartAfter(now.plusSeconds(30000)).getStart().equals(dinner.getStart()), "new future arrival");
        plan.flexible().queue(driving);
        check(plan.localDayTimeline(today, driving).stream().map(SchedulePlan.Moment::getFrom).toList()
                .equals(ScheduleStore.INSTANCE.loadPlan(c).localDayTimeline(today, driving).stream().map(SchedulePlan.Moment::getFrom).toList()),
                "stable regeneration on restart");
    }

    static Context tripFixture(boolean between) throws Exception {
        Context c = fixture();
        var places = List.of(a, b, new Place(48.8606, 2.29582, "C"), new Place(48.8611, 2.29612, "D"),
                new Place(48.8619, 2.29623, "Final"));
        JSONArray zones = new JSONArray();
        JSONArray routes = new JSONArray();
        for (Place origin : places) {
            LocationLibrary.INSTANCE.save(c, origin.getLabel(), new MockTarget(origin, origin.getLabel().equals("C") ? 30 : 0), false);
            zones.put(coord(origin));
            for (Place destination : places) {
                if (origin != destination && (between || origin == a || destination == a)) {
                    routes.put(path(origin, destination));
                }
            }
        }
        c.values.put("flexible_zones", zones.toString());
        c.values.put("flexible_roads", routes.toString());
        LocationLibrary.INSTANCE.saveGroup(c, "G", LocationLibrary.Group.Companion.invoke("Shops", List.of("B", "C", "D"), Map.of("C", 4), 1));
        return c;
    }

    static void trip(Context c, int chance, int count, String after) {
        FlexibleStore.INSTANCE.save(c, new FlexibleStore.Visit("outing", "G", 720, 720, 20, 20, ScheduleDays.Companion.getDAILY(),
                "A".equals(after), now.toEpochMilli(), "A".equals(after) ? null : after, 100, 1,
                new FlexibleStore.GroupStops(chance, count)), "A");
    }

    static List<FlexibleSchedule.Segment> queue(Context c) {
        ScheduleStore.INSTANCE.loadPlan(c).flexible().queue(now);
        return FlexibleStore.INSTANCE.queued(c).get(today).getSegments();
    }

    static void groupTrips() throws Exception {
        var legacy = FlexibleStore.INSTANCE.encode(visit("outing", "G", 720, 20, 100, 1));
        legacy.remove("continueChance");
        legacy.remove("stopLimit");
        check(FlexibleStore.INSTANCE.decode(legacy).getGroupStops().getChance() == 0, "upgrade keeps single stops");
        var c = tripFixture(true);
        trip(c, 0, 3, "A");
        var single = queue(c);
        check(single.size() == 4 && single.get(3).getKind() == FlexibleSchedule.Kind.HOME, "0% is a single visit");
        trip(c, 100, 3, "A");
        var route = queue(c);
        check(route.size() == 8, "three stays, four drives and home");
        var distinct = new HashSet<String>();
        Place prior = a;
        for (int i = 0; i < 8; i += 2) {
            var drive = route.get(i);
            var stay = route.get(i + 1);
            check(drive.getKind() == FlexibleSchedule.Kind.DRIVE && drive.getEnd() == stay.getStart(), "continuous arrival");
            check(SchedulePlan.Companion.connects(drive.getTarget().getRoute(), prior, stay.getTarget().getCenter()), "correct road endpoints");
            if (i > 0) check(route.get(i-1).getEnd() == drive.getStart(), "leave immediately after each stay");
            if (i < 6) {
                check(stay.getKind() == FlexibleSchedule.Kind.VISIT && distinct.add(stay.getLocationId()), "distinct Group stops");
                check(stay.getEnd() - stay.getStart() == 1200000, "per-stop stay");
                check(FlexibleSchedule.Companion.stopNumber(stay.getId()).equals((i / 2 + 1) + "/3"), "stop number");
                check(FlexibleSchedule.Companion.visitId(stay.getId()).equals("outing"), "one rule for all stops");
            }
            prior = stay.getTarget().getCenter();
        }
        check(route.get(1).getStart() == single.get(1).getStart(), "arrival window applies to first stop");
        check(route.get(7).getStart() - single.get(3).getStart() == 2 * (1200000 + 61000), "delayed return");
        Object encoded = c.values.get("flexible_queue");
        var restored = queue(c);
        check(restored.size() == route.size() && c.values.get("flexible_queue").equals(encoded), "stable queue after reload");
        for (int i = 0; i < route.size(); i++) {
            var saved = route.get(i);
            var loaded = restored.get(i);
            check(saved.getId().equals(loaded.getId()) && saved.getLocationId().equals(loaded.getLocationId())
                    && saved.getStart() == loaded.getStart() && saved.getEnd() == loaded.getEnd(), "persisted stop identity and times");
        }
        var plan = ScheduleStore.INSTANCE.loadPlan(c);
        var focus = new AdjacentStops.Focus("outing", today, ZoneOffset.UTC, 720, 740, ScheduleDays.Companion.getDAILY());
        var neighbors = AdjacentStops.INSTANCE.calculate(plan, focus, now, 31);
        check(neighbors.getTrip().size() == 3 && neighbors.getNext().getName().equals("A"), "preview shows entire trip before Home");
        var inDrive = Instant.ofEpochMilli(route.get(2).getStart() + 10000);
        plan.flexible().freeze(today, inDrive);
        DayChanges.Companion.regenerate(c, today, inDrive);
        var reloaded = ScheduleStore.INSTANCE.loadPlan(c);
        for (int i = 2; i < route.size(); i++) {
            var leg = route.get(i);
            check(reloaded.targetAt(Instant.ofEpochMilli(leg.getStart() + 1000)).displayedLocationId().equals(leg.getLocationId()),
                    "started trip preserved through final return");
        }

        c = tripFixture(true);
        trip(c, 100, 2, "Final");
        var two = queue(c);
        check(two.size() == 6 && two.get(5).getLocationId().equals("Final") &&
                two.get(5).getKind() == FlexibleSchedule.Kind.AFTER, "two-stop limit and custom finish");
        c = tripFixture(true);
        trip(c, 100, 3, "A");
        ScheduleStore.INSTANCE.save(c, fixed("meeting", "A", 770, 830));
        var limited = queue(c);
        check(limited.stream().filter(s -> s.getKind() == FlexibleSchedule.Kind.VISIT).count() == 2,
                "drop optional stops to make fixed appointment");
        c = tripFixture(true);
        trip(c, 100, 3, null);
        FlexibleStore.INSTANCE.save(c, visit("next", "Final", 755, 20, 100, 0), "A");
        check(visits(ScheduleStore.INSTANCE.loadPlan(c), today).equals(List.of("outing", "next")), "protect next flexible visit");

        c = tripFixture(false);
        trip(c, 100, 3, "A");
        var before = ScheduleStore.INSTANCE.loadPlan(c);
        check(before.flexible().needsRoads(now), "discover missing inter-member roads");
        before.flexible().queue(now);
        check(FlexibleStore.INSTANCE.queued(c).get(today).getPartialTrip() && queue(c).size() == 4, "safe fallback while offline");
        c.values.put("flexible_roads", tripFixture(true).values.get("flexible_roads"));
        check(queue(c).size() == 8, "retry unstarted trip when roads arrive");
        c = tripFixture(false);
        trip(c, 100, 3, null);
        FlexibleStore.INSTANCE.save(c, visit("next", "A", 755, 20, 100, 1), "A");
        check(!ScheduleStore.INSTANCE.loadPlan(c).flexible().needsRoads(now), "no inter-member requests when two stays cannot fit");
        c = tripFixture(false);
        LocationLibrary.INSTANCE.saveGroup(c, "G", LocationLibrary.Group.Companion.invoke("Two", List.of("B", "C"), Map.of(), 0));
        trip(c, 100, 3, "A");
        Place third = LocationLibrary.INSTANCE.find(c, "C").getTarget().getCenter();
        JSONArray paths = new JSONArray((String) c.values.get("flexible_roads"));
        paths.put(path(third, b));
        c.values.put("flexible_roads", paths.toString());
        var oneWay = queue(c);
        check(oneWay.size() == 6 && oneWay.get(1).getLocationId().equals("C")
                && oneWay.get(3).getLocationId().equals("B"), "use the reachable direction when roads are one-way");
        c = tripFixture(true);
        trip(c, 0, 2, "A");
        var changed = new FlexibleStore.Visit("outing", "G", 720, 730, 15, 25, ScheduleDays.Companion.getDAILY(), true,
                now.toEpochMilli(), null, 100, 1, new FlexibleStore.GroupStops(100, 3));
        DayChanges.Companion.update(c, today, "outing", new DayChanges.Change(null, changed));
        var dated = queue(c);
        check(dated.size() == 8, "dated change supports extra stops");
        check(visits(ScheduleStore.INSTANCE.loadPlan(c), today.plusDays(1)).size() == 1, "other days keep one stop");
        for (var segment : dated) {
            if (segment.getKind() == FlexibleSchedule.Kind.VISIT) {
                long stay = segment.getEnd() - segment.getStart();
                check(stay >= 900000 && stay <= 1500000, "independent stay within configured range");
            }
        }
        int[] distribution = new int[4];
        var config = new FlexibleStore.GroupStops(50, 3);
        for (long i = 0; i < 10000; i++) distribution[config.count(10, i)]++;
        check(Math.abs(distribution[1] - 5000) < 200 && Math.abs(distribution[2] - 2500) < 200 &&
                Math.abs(distribution[3] - 2500) < 200, "chance is applied per extra stop");
        System.out.println("Group trips, onward routes, time budgets, offline recovery and repeat draws passed.");
    }

    static void weekRoutes() throws Exception {
        Context c = tripFixture(true);
        check(WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now).getAll().getCount() == 0, "empty preview");
        trip(c, 100, 3, "A");
        var before = new HashMap<>(c.values);
        WeekRoutes week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now);
        check(c.values.equals(before), "preview does not queue visits or lock Group picks");
        check(week.getAll().getCount() == 28 && week.getDays().size() == 7, "seven days of Group trips");
        check(week.forDate(today.plusDays(7)) == null, "week ends after day six");
        var first = week.forDate(today);
        check(first.getCount() == 4 && first.getPaths().size() == 4, "outbound, two connections and return");
        check(first.getPaths().get(3).getDestination().sameCoordinates(a), "return ends at Home");
        var actual = queue(c);
        for (int i = 0; i < 4; i++) {
            check(first.getPaths().get(i).getId().equals(actual.get(i * 2).getTarget().getRoute().getId()),
                    "preview matches the queued Group itinerary");
        }
        DayChanges.Companion.update(c, today.plusDays(2), "outing", new DayChanges.Change(null, null));
        week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now);
        check(week.getAll().getCount() == 24 && week.forDate(today.plusDays(2)).getCount() == 0, "one-time skip");
        week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), today.atTime(14, 0).toInstant(ZoneOffset.UTC));
        check(week.forDate(today).getCount() == 0 && week.getAll().getCount() == 20, "completed visits leave the preview");

        c = fixture();
        RoadRoute route = new RoadRoute(a, b, geometry, 120000);
        check(route.previewPoints().equals(route.points()), "preview geometry matches playback");
        LocationLibrary.INSTANCE.save(c, "R", new MockTarget(route.getFirst(), 0, route), false);
        ScheduleStore.INSTANCE.save(c, fixed("out", "R", 420, 510));
        week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now.plusSeconds(20));
        check(week.getAll().getCount() == 7 && week.getAll().getPaths().size() == 1, "recurring saved route drawn once");
        check(week.getRefreshAt().equals(now.plusSeconds(120)), "refresh when movement ends");
        week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now.plusSeconds(120));
        check(week.getAll().getCount() == 6 && week.forDate(today).getCount() == 0, "no stationary tail of saved route");
        ScheduleStore.INSTANCE.save(c, fixed("out", "R", 1439, 5));
        week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now);
        check(week.getAll().getCount() == 7 && week.forDate(today.plusDays(1)).getCount() == 2,
                "overnight drives appear on both dates and count once in the week");
        ScheduleStore.INSTANCE.save(c, new SchedulePlan.Entry("out", "R", 10, 20, ZoneOffset.ofHours(-8), ScheduleDays.Companion.getDAILY()));
        week = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now);
        check(week.getToday().equals(today.minusDays(1)) && week.getAll().getCount() == 6, "local calendar and held endpoints");
    }

    static void maintenance() throws Exception {
        var c = fixture();
        ScheduleStore.INSTANCE.save(c, fixed("from", "A", 540, 600));
        ScheduleStore.INSTANCE.save(c, fixed("to", "B", 600, 660));
        var pair = new SchedulePlan.PairId("from", "to");
        var requested = ScheduleStore.INSTANCE.loadPlan(c).adjacentPoints(Instant.now()).get(pair);
        check(ScheduleStore.INSTANCE.addDrive(c, requested, new RoadRoute(a, b, geometry, 61000)) == 0, "configured drive");
        check(WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now).getAll().getCount() == 7, "generated fixed drives");
        var moved = new Place(48.8605, 2.2954, "Moved");
        LocationLibrary.INSTANCE.save(c, "B", new MockTarget(moved, 0), false);
        var cache = new FlexibleRoads(c, null);
        var pending = ScheduleStore.INSTANCE.prepareFixed(c, cache);
        check(cache.missing() && pending.getDrivePending() && !pending.drives().containsKey(pair), "request moved path and reject stale geometry");
        WeekRoutes missing = WeekRoutes.Companion.collect(ScheduleStore.INSTANCE.loadPlan(c), now);
        check(missing.getMissingRoads() && missing.getAll().getCount() == 0, "no obsolete or invented roads");
        c.values.put("flexible_roads", new JSONArray().put(path(a, moved)).toString());
        check(ScheduleStore.INSTANCE.loadPlan(c).targetAt(now.plusSeconds(10790)).getSlot().getScheduledDrive(), "updated path attached");
        LocationLibrary.INSTANCE.saveGroup(c, "G", LocationLibrary.Group.Companion.invoke("Group", List.of("B"), Map.of(), 0));
        ScheduleStore.INSTANCE.save(c, fixed("to", "G", 600, 660));
        LocationLibrary.INSTANCE.save(c, "C", new MockTarget(b, 0), false);
        LocationLibrary.INSTANCE.saveGroup(c, "G", LocationLibrary.Group.Companion.invoke("Group", List.of("B", "C"), Map.of(), 0));
        cache = new FlexibleRoads(c, null);
        ScheduleStore.INSTANCE.prepareFixed(c, cache);
        check(!cache.missing(), "existing road is reused for a new member at the same coordinates");
        var third = new Place(48.861, 2.296, "Third");
        LocationLibrary.INSTANCE.save(c, "C", new MockTarget(third, 0), false);
        cache = new FlexibleRoads(c, null);
        ScheduleStore.INSTANCE.prepareFixed(c, cache);
        check(cache.missing(), "new Group member requests a path");
        c.values.put("flexible_roads", new JSONArray().put(path(a, moved)).put(path(a, third)).toString());
        check(ScheduleStore.INSTANCE.loadPlan(c).drives().get(pair).getVariants().size() == 2, "both paths ready");
    }

    public static void main(String[] args) throws Exception {
        ConfigurationTest.run();
        overrides();
        chanceAndPriority();
        groups();
        fixedRegeneration();
        regeneration();
        groupTrips();
        weekRoutes();
        maintenance();
        System.out.println("All routine checks passed.");
    }
}
