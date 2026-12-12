package io.github.eliotcougar.ambletwin;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

final class AdjacentStops {
    record Focus(String rule, LocalDate day, ZoneId zone, int start, int end, ScheduleDays days) {}

    record Stop(String occurrence, String rule, LocalDate day, String name, ZoneId zone, Instant from, Instant to, long inboundMillis) {}

    record Neighbors(LocalDate date, Stop current, Stop previous, Stop next, List<Stop> trip) {
        Neighbors(LocalDate date, Stop current, Stop previous, Stop next) {
            this(date, current, previous, next, List.of());
        }
    }

    private static boolean sameVisit(Stop one, Stop other) {
        return one.occurrence().equals(other.occurrence()) ||
                (one.occurrence().startsWith(FlexibleSchedule.SEGMENT_PREFIX)
                        && one.rule() != null && one.rule().equals(other.rule()) && one.day().equals(other.day()));
    }

    private AdjacentStops() {}

    static Neighbors calculate(SchedulePlan plan, Focus focus, Instant now, int workdays) {
        LocalDate referenceDate = focus.day() == null ? now.atZone(focus.zone()).toLocalDate() : focus.day();
        Instant reference = referenceDate.atStartOfDay(focus.zone()).toInstant();
        if (plan.flexible() != null) {
            plan.flexible().prepareThrough(now, referenceDate.plusDays(16));
        }
        List<Stop> stops = new ArrayList<>();
        long drive = 0;
        for (SchedulePlan.Moment moment : plan.timeline(reference.minus(8, ChronoUnit.DAYS), reference.plus(16, ChronoUnit.DAYS), now)) {
            var match = moment.match();
            boolean transfer = match.isFlexible()
                    ? FlexibleSchedule.segmentKind(match.slot().entry().id()) == FlexibleSchedule.Kind.DRIVE
                    : match.slot().scheduledDrive();
            if (transfer && match.inInterval()) {
                drive += moment.to().toEpochMilli() - moment.from().toEpochMilli();
            }
            Stop stop = actualStop(moment, drive);
            if (stop != null) {
                stops.add(stop);
                drive = 0;
            }
        }
        for (int i = 0; i < stops.size(); i++) {
            Stop stop = stops.get(i);
            if (focus.rule().equals(stop.rule()) && (focus.day() == null ? stop.to().isAfter(now) : focus.day().equals(stop.day()))) {
                int before = i - 1;
                int after = i + 1;
                while (before >= 0 && sameVisit(stop, stops.get(before))) {
                    before--;
                }
                while (after < stops.size() && sameVisit(stop, stops.get(after))) {
                    after++;
                }
                Stop previous = before < 0 ? null : stops.get(before);
                Stop next = after == stops.size() ? null : stops.get(after);
                List<Stop> trip = after > before + 2 && stop.occurrence().startsWith(FlexibleSchedule.SEGMENT_PREFIX)
                        ? new ArrayList<>(stops.subList(before + 1, after)) : List.of();
                return new Neighbors(stop.day(), trip.isEmpty() ? stop : trip.get(0), previous, next, trip);
            }
        }

        LocalDate expected = referenceDate;
        if (focus.day() == null) {
            int days = focus.days().effectiveMask(workdays);
            int length = Math.floorDiv(focus.end(), 1440);
            for (int step = 0; step <= 7; step++) {
                LocalDate date = referenceDate.plusDays(step);
                Instant end = SchedulePlan.boundary(date.plusDays(length), Math.floorMod(focus.end(), 1440), focus.zone());
                if ((days & ScheduleDays.bit(date.getDayOfWeek())) != 0 && end.isAfter(now)) {
                    expected = date;
                    break;
                }
            }
        }
        Instant intended = SchedulePlan.boundary(expected, focus.start(), focus.zone());
        Stop previous = null;
        for (Stop stop : stops) {
            if (!focus.rule().equals(stop.rule())) {
                if (stop.from().isAfter(intended)) {
                    return new Neighbors(expected, null, previous, stop);
                }
                previous = stop;
            }
        }
        return new Neighbors(expected, null, previous, null);
    }

    private static Stop actualStop(SchedulePlan.Moment moment, long drive) {
        SchedulePlan.Match match = moment.match();
        SchedulePlan.Entry entry = match.slot().entry();
        String rule = entry.id();
        LocalDate date = match.start().atZone(entry.zone()).toLocalDate();
        if (match.isFlexible()) {
            String visit = FlexibleSchedule.visitId(rule);
            if (visit == null) {
                return null;
            }
            var kind = FlexibleSchedule.segmentKind(rule);
            if (kind == FlexibleSchedule.Kind.VISIT) {
                if (!match.inInterval()) {
                    return null;
                }
                rule = visit;
                date = FlexibleSchedule.visitDate(entry.id());
            } else if (kind == FlexibleSchedule.Kind.HOME || kind == FlexibleSchedule.Kind.AFTER) {
                if (!moment.from().equals(match.start())) {
                    return null;
                }
                rule = null;
            } else {
                return null;
            }
        } else if (!match.inInterval() || match.slot().scheduledDrive()) {
            return null;
        }
        return new Stop(match.occurrenceId(), rule, date, match.slot().target().center().label(), entry.zone(),
                moment.from(), moment.to(), drive);
    }
}
