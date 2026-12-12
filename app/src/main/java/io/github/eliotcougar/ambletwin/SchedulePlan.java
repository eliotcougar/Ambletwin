package io.github.eliotcougar.ambletwin;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.PriorityQueue;

final class SchedulePlan {
    private static final int MINUTES_PER_DAY = 24 * 60;
    // Include an extra week in case a local clock change skips a weekly occurrence.
    private static final int SEARCH_DAYS = 14;

    record Entry(String id, String locationId, int startMinute, int endMinute, ZoneId zone, ScheduleDays days) {
        Entry {
            if (startMinute < 0 || startMinute >= MINUTES_PER_DAY
                    || endMinute < 0 || endMinute >= MINUTES_PER_DAY || startMinute == endMinute) {
                throw new IllegalArgumentException("Invalid schedule interval");
            }
        }
    }

    record Slot(Entry entry, MockTarget target, boolean scheduledDrive, String groupName, List<LocationLibrary.Entry> members) {
        Slot(Entry entry, MockTarget target) {
            this(entry, target, false);
        }

        Slot(Entry entry, MockTarget target, boolean scheduledDrive) {
            this(entry, target, scheduledDrive, null, Collections.emptyList());
        }

        boolean isGroup() { return groupName != null; }

        String name() { return isGroup() ? groupName : target.center().label(); }

        List<MockTarget> options() {
            if (!isGroup()) {
                return Collections.singletonList(target);
            }
            List<MockTarget> options = new ArrayList<>();
            for (LocationLibrary.Entry member : members) {
                options.add(member.target());
            }
            return options;
        }

        Slot resolved(MockTarget chosen) { return new Slot(entry, chosen, scheduledDrive, groupName, members); }
    }
    record PairId(String from, String to) {}
    record AdjacentPoints(Slot from, Slot to, int startDays) {
        PairId id() { return new PairId(from.entry().id(), to.entry().id()); }
    }
    record Drive(AdjacentPoints points, Slot route, int minutes, List<RoadRoute> variants) {
        Drive(AdjacentPoints points, Slot route, int minutes) {
            this(points, route, minutes, Collections.emptyList());
        }

        PairId id() { return points.id(); }

        boolean hasVariants() { return !variants.isEmpty(); }

        RoadRoute path(Place from, Place to) {
            if (!hasVariants()) {
                RoadRoute path = route.target().route();
                return connects(path, from, to) ? path : null;
            }
            for (RoadRoute path : variants) {
                if (connects(path, from, to)) {
                    return path;
                }
            }
            return null;
        }
    }

    record Upcoming(Slot slot, Instant start) {}
    record Moment(Instant from, Instant to, Match match) {}

    record Match(Slot slot, Instant start, Instant end, boolean inInterval, List<GroupPicks.Pick> picks) {
        Match(Slot slot, Instant start, Instant end, boolean inInterval) {
            this(slot, start, end, inInterval, Collections.emptyList());
        }

        String occurrenceId() {
            return slot.entry().id() + "@" + start.toEpochMilli();
        }

        String displayedLocationId() {
            return slot.isGroup() ? picks.get(0).member().id() : slot.entry().locationId();
        }

        boolean isFlexible() { return slot.entry().id().startsWith(FlexibleSchedule.SEGMENT_PREFIX); }
    }

    private record Interval(Instant start, Instant end) {
        boolean exists() {
            return start.isBefore(end);
        }
    }

    private final List<Slot> slots;
    private final int workdays;
    private final Map<PairId, Drive> drives;
    private final GroupPicks groupPicks;
    private FlexibleSchedule flexible;
    boolean drivePending;
    boolean driveUnavailable;
    boolean driveTooLong;
    private DayChanges exceptions = new DayChanges();
    private Map<String, LocationLibrary.Entry> library = Map.of();
    private final Map<DayChanges.Key, Slot> replacements = new LinkedHashMap<>();
    private final Map<GroupPicks.Key, GroupPicks.Pick> forecasts = new LinkedHashMap<>();

    DayChanges exceptions() { return exceptions; }

    void configure(DayChanges changes, Map<String, LocationLibrary.Entry> locations) {
        exceptions = changes;
        library = locations;
        for (var item : changes.edits.entrySet()) {
            Entry entry = item.getValue().fixed();
            if (entry == null) continue;
            var location = library.get(entry.locationId());
            if (location == null) continue;
            replacements.put(item.getKey(), location.group() == null ? new Slot(entry, location.target())
                    : new Slot(entry, null, false, location.name(), location.members(library)));
        }
        // Calculate in chronological order so lookups from previews and playback cannot reorder the draws.
        boolean varied = locations.values().stream().anyMatch(e -> e.group() != null && e.group().avoid() > 0);
        if (!varied || (slots.stream().noneMatch(Slot::isGroup) && replacements.values().stream().noneMatch(Slot::isGroup))) return;
        var recent = new java.util.HashMap<String, List<String>>();
        List<Upcoming> all = new ArrayList<>();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (Slot base : slots) {
            for (LocalDate day = today.minusDays(32); !day.isAfter(today.plusDays(48)); day = day.plusDays(1)) {
                Slot slot = slotOn(base, day);
                if (slot == null || !slot.isGroup()) continue;
                Interval interval = intervalOn(slot.entry(), day);
                if (interval.exists()) all.add(new Upcoming(slot, interval.start()));
            }
        }
        all.sort(Comparator.comparing(Upcoming::start));
        for (var stop : all) {
            Entry entry = stop.slot().entry();
            List<String> history = recent.computeIfAbsent(entry.locationId(), key -> new ArrayList<>());
            var choice = draw(stop.slot(), stop.start(), history);
            if (choice != null) {
                forecasts.put(choice.key(), choice);
                history.add(choice.member().id());
            }
        }
    }

    private Slot slotOn(Slot base, LocalDate date) {
        if ((base.entry().days().effectiveMask(workdays) & ScheduleDays.bit(date.getDayOfWeek())) == 0) return null;
        if (exceptions.edits.isEmpty()) return base;
        var key = new DayChanges.Key(date, base.entry().id());
        return exceptions.edits.containsKey(key) ? replacements.get(key) : base;
    }

    // One ordered index serves playback, the day view and local editing previews.
    private final NavigableMap<Instant, Match> changes = new TreeMap<>();
    private final NavigableMap<Instant, Upcoming> starts = new TreeMap<>();
    private Instant indexedFrom;
    private Instant indexedUntil;
    private LocalDate cachedDay;
    private List<Moment> cachedTimeline;
    private LocalDate cachedReference;

    SchedulePlan(List<Slot> slots, int workdays) {
        this(slots, workdays, Collections.emptyMap());
    }

    SchedulePlan(List<Slot> slots, int workdays, Map<PairId, Drive> drives) {
        this(slots, workdays, drives, new GroupPicks(0, Collections.emptyMap()));
    }

    SchedulePlan(List<Slot> slots, int workdays, Map<PairId, Drive> drives, GroupPicks groupPicks) {
        this.workdays = workdays;
        this.drives = drives;
        this.groupPicks = groupPicks;
        this.slots = new ArrayList<>();
        for (Slot slot : slots) {
            if (slot.entry().days().effectiveMask(workdays) != 0
                    && (!slot.isGroup() || !slot.members().isEmpty() || groupPicks.hasLocks(slot.entry().id()))) {
                this.slots.add(slot);
            }
        }
    }

    boolean isEmpty() {
        return slots.isEmpty() && (flexible == null || !flexible.usable(Instant.now()));
    }

    Upcoming nextStartAfter(Instant now) {
        return first(fixedNextStartAfter(now), flexible == null ? null : flexible.next(now));
    }

    private static Upcoming first(Upcoming fixed, Upcoming flex) {
        return flex != null && (fixed == null || flex.start().isBefore(fixed.start())) ? flex : fixed;
    }

    Upcoming fixedNextStartAfter(Instant now) {
        Upcoming next = nextStopAfter(now);
        if (drives.isEmpty()) {
            return next;
        }
        Match current = stopAt(now);
        Match drive = current == null || !current.inInterval() ? null : driveFor(current);
        return drive != null && drive.start().isAfter(now) ? new Upcoming(drive.slot(), drive.start()) : next;
    }

    private Upcoming nextStopAfter(Instant now) {
        index(now);
        var next = starts.higherEntry(now);
        return next == null ? null : next.getValue();
    }

    private void index(Instant now) {
        if (indexedFrom != null && !now.isBefore(indexedFrom) && now.isBefore(indexedUntil)) {
            return;
        }
        indexedFrom = now.minus(9, ChronoUnit.DAYS);
        indexedUntil = now.plus(25, ChronoUnit.DAYS);
        starts.clear();
        changes.clear();
        if (slots.isEmpty()) return;
        List<Match> occurrences = fixedOccurrences(indexedFrom.minus(SEARCH_DAYS, ChronoUnit.DAYS),
                indexedUntil.plus(SEARCH_DAYS, ChronoUnit.DAYS));
        // Stable insertion order breaks ties between rules with the same start.
        record Event(int order, Match match) {}
        var active = new PriorityQueue<Event>(Comparator.<Event, Instant>comparing(event -> event.match().start())
                .reversed().thenComparingInt(Event::order));
        var ends = new PriorityQueue<Event>(Comparator.<Event, Instant>comparing(event -> event.match().end())
                .thenComparing(event -> event.match().start()).thenComparing(Comparator.comparingInt(Event::order).reversed()));
        int i = 0;
        Match held = null;
        while (i < occurrences.size() || !ends.isEmpty()) {
            Instant time = i == occurrences.size() ? ends.peek().match().end() : occurrences.get(i).start();
            if (!ends.isEmpty() && ends.peek().match().end().isBefore(time)) {
                time = ends.peek().match().end();
            }
            while (!ends.isEmpty() && ends.peek().match().end().equals(time)) {
                Match ended = ends.remove().match();
                held = new Match(ended.slot(), ended.start(), ended.end(), false, ended.picks());
            }
            while (i < occurrences.size() && occurrences.get(i).start().equals(time)) {
                Match match = occurrences.get(i);
                Event event = new Event(i++, match);
                active.add(event);
                ends.add(event);
                Slot slot = match.slot();
                starts.putIfAbsent(time, new Upcoming(slot.isGroup() ? slot.resolved(null) : slot, time));
            }
            while (!active.isEmpty() && !active.peek().match().end().isAfter(time)) {
                active.remove();
            }
            changes.put(time, active.isEmpty() ? held : active.peek().match());
        }
    }

    Instant nextBoundaryAfter(Instant now, Match current) {
        Upcoming upcoming = nextStartAfter(now);
        Instant start = upcoming == null ? null : upcoming.start();
        if (current != null && current.inInterval() && (start == null || current.end().isBefore(start))) {
            start = current.end();
        }
        if (flexible != null) {
            Instant refresh = flexible.refreshAt();
            if (start == null || refresh.isBefore(start)) {
                start = refresh;
            }
        }
        return start;
    }

    Match targetAt(Instant now) {
        Match fixedMatch = fixedTargetAt(now);
        return flexible == null || (fixedMatch != null && fixedMatch.inInterval())
                ? fixedMatch : flexible.targetAt(now, fixedMatch);
    }

    List<Moment> timeline(Instant from, Instant to, Instant reference) {
        if (flexible != null) {
            flexible.refresh(reference);
        }
        List<Moment> moments = new ArrayList<>();
        Instant cursor = from;
        while (cursor.isBefore(to)) {
            if (Thread.currentThread().isInterrupted()) break;
            Match fixed = fixedTargetAt(cursor);
            Match match = flexible == null || (fixed != null && fixed.inInterval()) ? fixed
                    : flexible.preparedTargetAt(cursor, fixed);
            Upcoming upcoming = first(fixedNextStartAfter(cursor), flexible == null ? null : flexible.nextPrepared(cursor));
            Instant end = upcoming == null || upcoming.start().isAfter(to) ? to : upcoming.start();
            if (match != null && match.inInterval() && match.end().isBefore(end)) {
                end = match.end();
            }
            if (match != null) {
                Moment prior = moments.isEmpty() ? null : moments.get(moments.size() - 1);
                if (prior != null && prior.to().equals(cursor) && prior.match().inInterval() == match.inInterval()
                        && prior.match().occurrenceId().equals(match.occurrenceId())) {
                    moments.set(moments.size() - 1, new Moment(prior.from(), end, prior.match()));
                } else {
                    moments.add(new Moment(cursor, end, match));
                }
            }
            cursor = end;
        }
        return moments;
    }

    ZoneId calendarZone(Instant reference) {
        Match current = targetAt(reference);
        if (current != null) {
            return current.slot().entry().zone();
        }
        Upcoming upcoming = nextStartAfter(reference);
        return upcoming == null ? ZoneId.systemDefault() : upcoming.slot().entry().zone();
    }

    List<Moment> localDayTimeline(LocalDate day, Instant reference) {
        LocalDate referenceDay = flexible == null ? day : flexible.referenceDay(reference);
        if (day.equals(cachedDay) && referenceDay.equals(cachedReference)) {
            return cachedTimeline;
        }
        LocalDate following = day.plusDays(1);
        // Include the whole local date in every zone, then trim each row to its own local day.
        Instant earliest = day.atStartOfDay().toInstant(ZoneOffset.MAX);
        Instant latest = following.atStartOfDay().toInstant(ZoneOffset.MIN);
        List<Moment> moments = new ArrayList<>();
        for (Moment moment : timeline(earliest, latest, reference)) {
            ZoneId zone = moment.match().slot().entry().zone();
            Instant start = day.atStartOfDay(zone).toInstant();
            Instant end = following.atStartOfDay(zone).toInstant();
            Instant from = moment.from().isAfter(start) ? moment.from() : start;
            Instant to = moment.to().isBefore(end) ? moment.to() : end;
            if (from.isBefore(to)) {
                moments.add(new Moment(from, to, moment.match()));
            }
        }
        cachedDay = day;
        cachedReference = referenceDay;
        cachedTimeline = Collections.unmodifiableList(moments);
        return cachedTimeline;
    }

    Match fixedTargetAt(Instant now) {
        Match stop = stopAt(now);
        Match drive = stop == null ? null : driveFor(stop);
        if (drive == null) {
            return stop;
        }
        if (now.isBefore(drive.start())) {
            return new Match(stop.slot(), stop.start(), drive.start(), true, stop.picks());
        }
        return drive;
    }

    List<Match> fixedOccurrences(Instant from, Instant to) {
        List<Match> occurrences = new ArrayList<>();
        for (Slot base : slots) {
            ZoneId zone = base.entry().zone();
            int margin = replacements.isEmpty() ? 0 : 2;
            LocalDate first = from.atZone(zone).toLocalDate().minusDays(1 + margin);
            LocalDate last = to.atZone(zone).toLocalDate().plusDays(margin);
            for (LocalDate date = first; !date.isAfter(last); date = date.plusDays(1)) {
                Slot slot = slotOn(base, date);
                if (slot == null) continue;
                Interval interval = intervalOn(slot.entry(), date);
                if (interval.exists() && interval.end().isAfter(from) && interval.start().isBefore(to)) {
                    GroupPicks.Pick pick = pick(slot, interval.start());
                    if (!slot.isGroup() || pick != null) {
                        occurrences.add(match(slot, interval, pick, true));
                    }
                }
            }
        }
        occurrences.sort(Comparator.comparing(Match::start));
        return occurrences;
    }

    record Overlap(Match first, Match second) {}

    List<Overlap> overlaps(LocalDate day) {
        var overlaps = new ArrayList<Overlap>();
        Match latestEnd = null;
        for (var match : fixedOccurrences(day.atStartOfDay().toInstant(ZoneOffset.MAX),
                day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.MIN))) {
            if (latestEnd != null && latestEnd.end().isAfter(match.start())
                    && match.start().atZone(match.slot().entry().zone()).toLocalDate().equals(day)) {
                overlaps.add(new Overlap(latestEnd, match));
            }
            if (latestEnd == null || match.end().isAfter(latestEnd.end())) latestEnd = match;
        }
        return overlaps;
    }

    void attachFlexible(FlexibleSchedule schedule) { flexible = schedule; }

    FlexibleSchedule flexible() { return flexible; }

    private Match driveFor(Match stop) {
        if (drives.isEmpty() || !driveStop(stop.slot())) {
            return null;
        }
        Upcoming next = nextStopAfter(stop.start());
        if (next == null || next.start().isBefore(stop.end())) {
            return null;
        }
        Drive drive = drives.get(new PairId(stop.slot().entry().id(), next.slot().entry().id()));
        if (drive == null) {
            return null;
        }
        if (drive.hasVariants()) {
            GroupPicks.Pick destinationPick = pick(next.slot(), next.start());
            MockTarget to = destinationPick == null ? next.slot().target() : destinationPick.member().target();
            if (to == null) {
                return null;
            }
            MockTarget from = stop.slot().target();
            RoadRoute path = drive.path(departurePoint(from), to.center());
            if (path == null) {
                // Identical anchors or a member added since the routes were generated.
                return null;
            }
            int minutes = travelMinutes(stop.slot().entry(), path, from.route());
            Instant departure = stop.end().minus(minutes, ChronoUnit.MINUTES);
            Instant ready = from.route() == null ? stop.start() : stop.start().plusMillis(from.route().durationMillis());
            if (minutes == 0 || !departure.isAfter(stop.start()) || departure.isBefore(ready)) {
                return null;
            }
            Place first = path.first();
            String label = from.center().label() + " → " + to.center().label();
            MockTarget target = new MockTarget(new Place(first.latitude(), first.longitude(), label), 0, path);
            List<GroupPicks.Pick> picks = new ArrayList<>(stop.picks());
            if (destinationPick != null) {
                picks.add(destinationPick);
            }
            var row = drive.route().entry();
            Entry anchor = stop.slot().entry();
            var adjusted = new Entry(row.id(), row.locationId(), departureMinute(anchor, minutes),
                    anchor.endMinute(), anchor.zone(), anchor.days());
            return new Match(new Slot(adjusted, target, true), departure, stop.end(), stop.inInterval(), picks);
        }
        // Never play an obsolete edge while the new endpoints are being prepared.
        if (next.slot().target() == null || drive.path(departurePoint(stop.slot().target()), next.slot().target().center()) == null) return null;
        Instant departure = stop.end().minus(drive.minutes(), ChronoUnit.MINUTES);
        return departure.isAfter(stop.start()) ? new Match(drive.route(), departure, stop.end(), stop.inInterval()) : null;
    }

    GroupPicks groupPicks() { return groupPicks; }

    List<GroupPicks.Pick> settledPicks(LocalDate day, Instant now) {
        var picks = new ArrayList<GroupPicks.Pick>();
        Instant earliest = day.atStartOfDay().toInstant(ZoneOffset.MAX);
        Instant latest = day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.MIN);
        for (var match : fixedOccurrences(earliest, latest)) {
            if (match.start().isAfter(now)) break;
            if (match.start().atZone(match.slot().entry().zone()).toLocalDate().equals(day)) {
                picks.addAll(match.picks());
            }
        }
        // The destination of a drive is settled even when its own interval has not yet begun.
        Match active = targetAt(now);
        if (active != null) {
            picks.addAll(active.picks());
            if (active.isFlexible() && active.inInterval() && active.slot().entry().id().endsWith(":drive-FIXED")) {
                Match destination = fixedTargetAt(active.end());
                if (destination != null) picks.addAll(destination.picks());
            }
        }
        return picks;
    }

    private GroupPicks.Pick pick(Slot slot, Instant start) {
        if (!slot.isGroup()) return null;
        var forecast = forecasts.get(new GroupPicks.Key(slot.entry().id(), start.toEpochMilli()));
        return forecast == null ? draw(slot, start, List.of()) : forecast;
    }

    private GroupPicks.Pick draw(Slot slot, Instant start, List<String> history) {
        var group = library.get(slot.entry().locationId());
        LocalDate date = start.atZone(slot.entry().zone()).toLocalDate();
        long salt = start.toEpochMilli() <= exceptions.cutoff(date) ? 0 : exceptions.salt(date);
        return groupPicks.pick(slot.entry().id(), start, slot.members(), group == null ? null : group.group(), history, salt);
    }

    Map<PairId, Drive> drives() {
        return Collections.unmodifiableMap(drives);
    }

    Map<PairId, AdjacentPoints> adjacentPoints(Instant now) {
        Map<PairId, AdjacentPoints> pairs = new LinkedHashMap<>();
        Instant earliest = now.minus(1, ChronoUnit.DAYS);
        Instant horizon = now.plus(SEARCH_DAYS, ChronoUnit.DAYS);
        Instant latest = horizon.plus(SEARCH_DAYS, ChronoUnit.DAYS);
        List<Upcoming> starts = new ArrayList<>();
        for (Slot slot : slots) {
            Entry entry = slot.entry();
            int days = entry.days().effectiveMask(workdays);
            LocalDate first = earliest.atZone(entry.zone()).toLocalDate();
            LocalDate last = latest.atZone(entry.zone()).toLocalDate();
            for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
                if ((days & ScheduleDays.bit(day.getDayOfWeek())) != 0) {
                    Interval interval = intervalOn(entry, day);
                    if (interval.exists() && !interval.start().isBefore(earliest)
                            && (!slot.isGroup() || pick(slot, interval.start()) != null)) {
                        starts.add(new Upcoming(slot, interval.start()));
                    }
                }
            }
        }
        // Keep the same first slot for simultaneous starts as the playback plan.
        starts.sort(Comparator.comparing(Upcoming::start));
        Upcoming from = null;
        for (Upcoming to : starts) {
            if (from != null && from.start().equals(to.start())) {
                continue;
            }
            if (from != null && from.start().isBefore(horizon) && driveStop(from.slot()) && driveStop(to.slot())
                    && hasDistinctAnchors(from.slot(), to.slot())) {
                Entry entry = from.slot().entry();
                LocalDate day = from.start().atZone(entry.zone()).toLocalDate();
                if (!to.start().isBefore(intervalOn(entry, day).end())) {
                    PairId id = new PairId(entry.id(), to.slot().entry().id());
                    int days = ScheduleDays.bit(day.getDayOfWeek());
                    AdjacentPoints seen = pairs.get(id);
                    pairs.put(id, new AdjacentPoints(from.slot(), to.slot(), seen == null ? days : days | seen.startDays()));
                }
            }
            from = to;
        }
        return pairs;
    }

    static boolean isPoint(Slot slot) {
        return !slot.isGroup() && slot.target().route() == null && !slot.target().isRadius();
    }

    static boolean driveStop(Slot slot) { return slot.isGroup() || slot.target().route() == null; }

    static Place departurePoint(MockTarget from) {
        return from.route() == null ? from.center() : from.route().last();
    }

    static boolean connects(RoadRoute route, Place from, Place to) {
        return route.origin().sameCoordinates(from) && route.destination().sameCoordinates(to);
    }

    private static boolean hasDistinctAnchors(Slot from, Slot to) {
        List<MockTarget> destinations = to.options();
        for (MockTarget origin : from.options()) {
            for (MockTarget destination : destinations) {
                if (!departurePoint(origin).sameCoordinates(destination.center())) {
                    return true;
                }
            }
        }
        return false;
    }

    static int travelMinutes(Entry stop, RoadRoute route) {
        return travelMinutes(stop, route, null);
    }

    static int travelMinutes(Entry stop, RoadRoute route, RoadRoute preceding) {
        long duration = route.durationMillis();
        long minutes = 1 + (duration - 1) / 60_000;
        int length = Math.floorMod(stop.endMinute() - stop.startMinute(), MINUTES_PER_DAY);
        int available = minutes < length ? length - (int) minutes : 0;
        return available > 0 && (preceding == null || preceding.durationMillis() <= available * 60_000L)
                ? (int) minutes : 0;
    }

    static int departureMinute(Entry from, int travelMinutes) {
        return Math.floorMod(from.endMinute() - travelMinutes, MINUTES_PER_DAY);
    }

    private Match stopAt(Instant now) {
        index(now);
        var change = changes.floorEntry(now);
        return change == null ? null : change.getValue();
    }

    private static Match match(Slot slot, Interval interval, GroupPicks.Pick choice, boolean active) {
        Slot resolved = choice == null ? slot : slot.resolved(choice.member().target());
        List<GroupPicks.Pick> picks = choice == null ? Collections.emptyList() : Collections.singletonList(choice);
        return new Match(resolved, interval.start(), interval.end(), active, picks);
    }

    private static Interval intervalOn(Entry entry, LocalDate day) {
        LocalDate endDay = entry.endMinute() < entry.startMinute() ? day.plusDays(1) : day;
        return new Interval(boundary(day, entry.startMinute(), entry.zone()),
                boundary(endDay, entry.endMinute(), entry.zone()));
    }

    static Instant boundary(LocalDate date, int minute, ZoneId zone) {
        var localTime = date.atTime(minute / 60, minute % 60);
        ZoneOffsetTransition transition = zone.getRules().getTransition(localTime);
        if (transition != null && transition.isGap()) {
            // A time skipped by daylight saving runs at the first valid instant after the gap.
            return transition.getInstant();
        }
        // At an overlap, use the earlier occurrence so the interval runs once.
        return localTime.atZone(zone).toInstant();
    }
}
