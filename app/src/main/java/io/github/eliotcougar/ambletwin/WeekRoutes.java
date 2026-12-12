package io.github.eliotcougar.ambletwin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

/** A read-only snapshot of the same local days and resolved choices shown in Schedule. */
record WeekRoutes(LocalDate today, Drives all, List<Drives> days, Instant refreshAt, boolean missingRoads) {
    static final int DAYS = 7;

    record Drives(int count, List<RoadRoute> paths) {}

    private static final class Collector {
        private final HashSet<String> occurrences = new HashSet<>();
        private final LinkedHashMap<String, RoadRoute> paths = new LinkedHashMap<>();

        void add(SchedulePlan.Match match, RoadRoute route) {
            occurrences.add(match.occurrenceId());
            paths.putIfAbsent(route.id(), route);
        }

        Drives result() {
            return new Drives(occurrences.size(), new ArrayList<>(paths.values()));
        }
    }

    Drives forDate(LocalDate date) {
        if (date == null) return all;
        int index = (int) (date.toEpochDay() - today.toEpochDay());
        return index >= 0 && index < days.size() ? days.get(index) : null;
    }

    static WeekRoutes collect(SchedulePlan plan, Instant now) {
        var zone = plan.calendarZone(now);
        LocalDate today = now.atZone(zone).toLocalDate();
        var flexible = plan.flexible();
        if (flexible != null) flexible.prepareThrough(now, today.plusDays(DAYS + 1));
        Instant refresh = today.plusDays(1).atStartOfDay(zone).toInstant();
        Instant boundary = plan.nextBoundaryAfter(now, plan.targetAt(now));
        if (boundary != null && boundary.isBefore(refresh)) refresh = boundary;

        Collector week = new Collector();
        List<Drives> days = new ArrayList<>();
        for (int i = 0; i < DAYS; i++) {
            Collector day = new Collector();
            for (var moment : plan.localDayTimeline(today.plusDays(i), now)) {
                var match = moment.match();
                if (!match.inInterval() || !moment.to().isAfter(now)) continue;
                RoadRoute route = match.slot().target().route();
                if (route == null) continue;
                // A saved route can finish moving before its fixed interval ends.
                Instant end = match.start().plusMillis(route.durationMillis());
                if (moment.to().isBefore(end)) end = moment.to();
                if (!end.isAfter(now) || !end.isAfter(moment.from())) continue;
                if (end.isBefore(refresh)) refresh = end;
                day.add(match, route);
                week.add(match, route); // An overnight drive belongs to both dates but counts once.
            }
            days.add(day.result());
        }
        return new WeekRoutes(today, week.result(), days, refresh,
                plan.drivePending || (flexible != null && flexible.needsRoads(now)));
    }
}
