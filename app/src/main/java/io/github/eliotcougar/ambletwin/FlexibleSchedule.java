package io.github.eliotcougar.ambletwin;

import android.content.Context;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.SplittableRandom;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class FlexibleSchedule {
    private static final long DAY = 86_400_000L;
    private static final int LOOKAHEAD = 8;
    static final String SEGMENT_PREFIX = "flex:";

    enum Kind { DRIVE, VISIT, HOME, AFTER, WAIT }
    record Segment(String id, String visitId, Kind kind, String locationId, MockTarget target, ZoneId zone,
                   long start, long end) {
        SchedulePlan.Slot slot() {
            return new SchedulePlan.Slot(new SchedulePlan.Entry(id, locationId, 0, 1, zone, ScheduleDays.DAILY),
                    target, target.route() != null);
        }

        SchedulePlan.Match match(long now) {
            return new SchedulePlan.Match(slot(), Instant.ofEpochMilli(start), Instant.ofEpochMilli(end), now < end);
        }

        Segment holdThrough(long time) { return new Segment(id, visitId, kind, locationId, target, zone, start, time); }

        boolean waiting() { return kind == Kind.HOME || kind == Kind.AFTER || kind == Kind.WAIT; }

        VisitPlanner.Venue atEnd() {
            if (kind != Kind.DRIVE) {
                return new VisitPlanner.Venue(locationId, target, zone);
            }
            Place destination = target.route().destination();
            return new VisitPlanner.Venue(locationId, new MockTarget(destination, 0), zone);
        }
    }

    record Configuration(LocationLibrary.Entry home, Map<String, LocationLibrary.Entry> locations,
                         List<FlexibleStore.Visit> visits, int workdays) {
        List<LocationLibrary.Entry> venues() {
            Map<String, LocationLibrary.Entry> required = new LinkedHashMap<>();
            if (home != null) {
                required.put(home.id(), home);
            }
            for (FlexibleStore.Visit visit : visits) {
                LocationLibrary.Entry location = locations.get(visit.location());
                if (location != null) {
                    for (LocationLibrary.Entry member : location.members(locations)) {
                        required.putIfAbsent(member.id(), member);
                    }
                }
                LocationLibrary.Entry after = locations.get(visit.afterLocation());
                if (FlexibleStore.isHome(after)) {
                    required.putIfAbsent(after.id(), after);
                }
            }
            return new ArrayList<>(required.values());
        }
    }

    private record Occurrence(FlexibleStore.Visit visit, List<VisitPlanner.Option> options) {}
    private record Gap(long start, long end, VisitPlanner.Venue origin, VisitPlanner.Venue nextFixed) {}
    enum Reason { DESTINATION, AFTER, EMPTY_GROUP, ZONE, EXPIRED, STAY, ROAD_PENDING, NO_ROAD, LATE, CONFLICT }
    record Problem(Reason reason, String from, long ready, long travel, long latest, ZoneId zone) {
        Problem(Reason reason) { this(reason, "", 0, 0, 0, ZoneOffset.UTC); }
    }
    private record Candidate(Occurrence occurrence, List<VisitPlanner.Option> options) {}
    private record Path(Path previous, int gap, Occurrence occurrence, VisitPlanner.Venue end,
                        long ready, long total, Set<String> used) {}
    private record State(String venue, Set<String> used) {}
    private static final class Choices {
        final Map<State, List<Path>> open = new HashMap<>();
        final Map<Set<String>, Path> finished = new HashMap<>();

        // At a common endpoint an earlier departure can always wait for the same next drive.
        void add(Path path) {
            State state = new State(path.end().id(), path.used());
            List<Path> paths = open.computeIfAbsent(state, ignored -> new ArrayList<>());
            for (Path other : paths) {
                if (other.ready() <= path.ready() && other.total() >= path.total()) {
                    return;
                }
            }
            paths.removeIf(other -> other.ready() >= path.ready() && other.total() <= path.total());
            paths.add(path);
        }
    }
    private record Day(List<Segment> segments, List<String> missed) {}
    private final Map<LocalDate, Map<String, Problem>> problems = new HashMap<>();
    private LocalDate through;
    private final Map<LocalDate, Set<String>> partialTrips = new HashMap<>();
    private final Map<LocalDate, List<String>> omitted = new HashMap<>();
    private final Map<String, List<String>> recent = new HashMap<>();
    private final Map<String, LocationLibrary.Group> groups = new HashMap<>();

    List<String> omittedOn(LocalDate day) { return omitted.getOrDefault(day, List.of()); }

    private long daySeed(LocalDate day) {
        return seed ^ Long.rotateLeft(day.toEpochDay(), 23) ^ fixed.exceptions().salt(day);
    }

    private boolean included(FlexibleStore.Visit visit, LocalDate day) {
        return visit.chance() == 100 || (visit.chance() > 0 && new SplittableRandom(
                daySeed(day) ^ (0x9e3779b97f4a7c15L * visit.id().hashCode())).nextInt(100) < visit.chance());
    }

    private List<FlexibleStore.Visit> active(LocalDate day) {
        List<String> absent = new ArrayList<>();
        List<FlexibleStore.Visit> active = new ArrayList<>();
        int bit = ScheduleDays.bit(day.getDayOfWeek());
        groups.clear();
        for (var base : configuration.visits()) {
            if ((base.days().effectiveMask(configuration.workdays()) & bit) == 0) continue;
            DayChanges.Change change = fixed.exceptions().get(day, base.id());
            var visit = change == null ? base : change.visit();
            if (visit == null) continue;
            if (!included(visit, day)) {
                absent.add(visit.id());
                continue;
            }
            active.add(visit);
            var location = configuration.locations().get(visit.location());
            if (location != null && location.group() != null) {
                groups.put(visit.id(), location.group());
                groupIds.put(visit.id(), location.id());
            }
        }
        omitted.put(day, absent);
        return active;
    }

    private void remember(List<Segment> segments) {
        for (var segment : segments) {
            if (segment.kind() != Kind.VISIT) continue;
            var group = groups.get(segment.visitId());
            if (group != null) recent.computeIfAbsent(groupIds.get(segment.visitId()), k -> new ArrayList<>()).add(segment.locationId());
        }
    }

    private final Map<String, String> groupIds = new HashMap<>();

    private int select(VisitPlanner.Stage stage, List<Integer> eligible, SplittableRandom random,
                       Map<String, List<String>> trial) {
        var group = groups.get(stage.id());
        if (stage.kind() != VisitPlanner.Kind.VISIT || group == null) return eligible.get(random.nextInt(eligible.size()));
        List<String> ids = new ArrayList<>();
        for (int index : eligible) ids.add(stage.options().get(index).venue().id());
        List<String> history = trial.computeIfAbsent(groupIds.get(stage.id()),
                key -> new ArrayList<>(recent.getOrDefault(key, List.of())));
        int choice = group.choose(ids, history, random);
        history.add(ids.get(choice));
        return eligible.get(choice);
    }

    private final Context context;
    private final Configuration configuration;
    private final SchedulePlan fixed;
    private final FlexibleRoads roads;
    private final VisitPlanner.Venue home;
    private final long seed;
    private final int revision;
    private final boolean previewingChanges;
    private final boolean collecting;
    private final Map<LocalDate, FlexibleStore.Queue> queued;
    private final Map<LocalDate, Day> days = new LinkedHashMap<>();
    private final List<Segment> timeline = new ArrayList<>();
    private LocalDate today;

    static Configuration configuration(Context context) {
        Map<String, LocationLibrary.Entry> locations = new HashMap<>();
        for (LocationLibrary.Entry entry : LocationLibrary.entries(context)) {
            locations.put(entry.id(), entry);
        }
        String homeId = FlexibleStore.home(context);
        LocationLibrary.Entry home = homeId == null ? null : locations.get(homeId);
        return new Configuration(FlexibleStore.isHome(home) ? home : null, locations, FlexibleStore.visits(context),
                ScheduleStore.workdays(context));
    }

    FlexibleSchedule(Context context, Configuration configuration, SchedulePlan fixed, FlexibleRoads roads, boolean collecting) {
        this(context, configuration, fixed, roads, collecting, false);
    }

    FlexibleSchedule(Context context, Configuration configuration, SchedulePlan fixed, FlexibleRoads roads, boolean collecting,
                     boolean previewingChanges) {
        this.context = context;
        this.configuration = configuration;
        this.fixed = fixed;
        this.roads = roads;
        home = configuration.home() == null ? null : new VisitPlanner.Venue(configuration.home().id(),
                configuration.home().target(), homeZone(configuration.home().target()));
        seed = FlexibleStore.seed(context);
        revision = FlexibleStore.revision(context);
        this.previewingChanges = previewingChanges;
        this.collecting = collecting;
        queued = FlexibleStore.queued(context);
    }

    private ZoneId homeZone(MockTarget target) {
        ZoneId zone = roads.zone(target.center());
        return zone == null ? ZoneOffset.UTC : zone;
    }

    boolean usable(Instant now) {
        return (home != null && !configuration.visits().isEmpty())
                || queued.values().stream().anyMatch(day -> day.start() <= now.toEpochMilli() && day.end() > now.toEpochMilli());
    }

    LocalDate referenceDay(Instant now) {
        return now.atZone(home == null ? ZoneOffset.UTC : home.zone()).toLocalDate();
    }

    void refresh(Instant now) {
        LocalDate date = referenceDay(now);
        if (date.equals(today)) {
            return;
        }
        build(date, date.plusDays(LOOKAHEAD), now);
    }

    void prepareThrough(Instant now, LocalDate lastDay) {
        LocalDate date = referenceDay(now);
        if (!date.equals(today) || lastDay.isAfter(through)) {
            LocalDate normalEnd = date.plusDays(LOOKAHEAD);
            build(date, lastDay.isAfter(normalEnd) ? lastDay : normalEnd, now);
        }
    }

    private void build(LocalDate date, LocalDate lastDay, Instant now) {
        today = date;
        through = lastDay;
        recent.clear();
        omitted.clear();
        partialTrips.clear();
        problems.clear();
        timeline.clear();
        days.clear();
        Segment carry = null;
        for (LocalDate day = date.minusDays(8); !day.isAfter(lastDay); day = day.plusDays(1)) {
            List<FlexibleStore.Visit> active = active(day);
            FlexibleStore.Queue lock = queued.get(day);
            Day result;
            if (Thread.currentThread().isInterrupted()) return;
            if (lock != null && lock.revision() == revision && !previewingChanges && !collecting
                    && !lock.partialTrip() && (lock.missed().isEmpty() || (lock.roads() == roads.cacheRevision()
                    && lock.issues().keySet().containsAll(lock.missed())))) {
                problems.put(day, lock.issues());
                result = new Day(lock.segments(), lock.missed());
                remember(lock.segments());
            } else {
                List<Segment> started = lock == null ? List.of() : started(lock.segments(), now.toEpochMilli());
                if (!started.isEmpty()) {
                    carry = started.get(started.size() - 1);
                }
                Set<String> alreadyVisited = started.stream().map(Segment::visitId).collect(Collectors.toSet());
                // A completed download must be able to recover a missed visit without replaying an earlier leg.
                long resume = lock != null && (!lock.missed().isEmpty() || lock.partialTrip() && lock.roads() != roads.cacheRevision()) && !day.isBefore(today)
                        ? now.toEpochMilli() : Long.MIN_VALUE;
                remember(started);
                omitted.get(day).removeAll(alreadyVisited);
                // A fresh roll may not insert an activity into the elapsed part of a day.
                resume = Math.max(resume, fixed.exceptions().cutoff(day));
                if (!started.isEmpty() && day.equals(today)) resume = Math.max(resume, now.toEpochMilli());
                Day pending = plan(day, carry, alreadyVisited, resume, active);
                List<Segment> segments = new ArrayList<>(started);
                segments.addAll(pending.segments());
                result = new Day(segments, pending.missed());
            }
            for (Segment segment : result.segments()) {
                if (segment.kind() == Kind.VISIT) omitted.get(day).remove(segment.visitId());
            }
            days.put(day, result);
            timeline.addAll(result.segments());
            if (!result.segments().isEmpty()) {
                carry = result.segments().get(result.segments().size() - 1);
            }
        }
        timeline.sort(Comparator.comparingLong(Segment::start));
    }

    private static List<Segment> started(List<Segment> queued, long now) {
        List<Segment> result = new ArrayList<>();
        String active = null;
        for (Segment segment : queued) {
            if (segment.start() <= now) {
                if (segment.waiting() && segment.end() > now) {
                    result.add(segment.holdThrough(now));
                    break;
                }
                result.add(segment);
                active = segment.end() > now ? segment.visitId() : null;
            } else if (segment.visitId().equals(active)) {
                result.add(segment.waiting() ? segment.holdThrough(segment.start()) : segment);
            } else {
                break;
            }
        }
        return result;
    }

    private Day plan(LocalDate date, Segment carry, Set<String> alreadyVisited, long resume, List<FlexibleStore.Visit> active) {
        if (home == null || configuration.visits().isEmpty()) {
            return new Day(List.of(), List.of());
        }
        Map<String, Problem> missed = new LinkedHashMap<>();
        problems.put(date, missed);
        List<Occurrence> occurrences = new ArrayList<>();
        long earliest = Long.MAX_VALUE;
        long latest = Long.MIN_VALUE;
        for (FlexibleStore.Visit visit : active) {
            if (alreadyVisited.contains(visit.id())) {
                continue;
            }
            List<VisitPlanner.Option> options = options(visit, date);
            if (options.isEmpty() || (visit.leavesImmediately() && after(visit) == null)) {
                if (date.atStartOfDay(home.zone()).toInstant().toEpochMilli() + DAY > visit.savedAt()) {
                    missed.put(visit.id(), unavailable(visit, date));
                }
                continue;
            }
            for (VisitPlanner.Option option : options) {
                earliest = Math.min(earliest, option.arrival().first());
                latest = Math.max(latest, option.arrival().last());
            }
            occurrences.add(new Occurrence(visit, options));
        }
        if (occurrences.isEmpty()) {
            return new Day(List.of(), new ArrayList<>(missed.keySet()));
        }
        List<Gap> gaps = gaps(date, earliest, latest, carry);
        List<Segment> segments = place(date, gaps, occurrences, resume);
        if (collecting) return new Day(segments, List.of());
        for (Occurrence occurrence : occurrences) {
            String id = occurrence.visit().id();
            if (segments.stream().noneMatch(segment -> segment.kind() == Kind.VISIT && segment.visitId().equals(id))) {
                missed.put(id, diagnose(occurrence, gaps, segments, resume));
            }
        }
        return new Day(segments, new ArrayList<>(missed.keySet()));
    }

    private List<VisitPlanner.Option> options(FlexibleStore.Visit visit, LocalDate date) {
        return options(visit, date, null);
    }

    private List<VisitPlanner.Option> options(FlexibleStore.Visit visit, LocalDate date, VisitPlanner.Window additional) {
        List<VisitPlanner.Option> options = new ArrayList<>();
        LocationLibrary.Entry location = configuration.locations().get(visit.location());
        if (location == null) {
            return options;
        }
        for (LocationLibrary.Entry entry : location.members(configuration.locations())) {
            MockTarget target = entry.target();
            ZoneId zone = roads.zone(target.center());
            if (zone != null) {
                long first = additional != null ? additional.first() : SchedulePlan.boundary(date, visit.earliest(), zone).toEpochMilli();
                LocalDate endDate = visit.latest() < visit.earliest() ? date.plusDays(1) : date;
                long last = additional != null ? additional.last() : SchedulePlan.boundary(endDate, visit.latest(), zone).toEpochMilli();
                if (last >= visit.savedAt()) {
                    VisitPlanner.Venue venue = new VisitPlanner.Venue(entry.id(), target, zone);
                    long minimum = visit.minimum() * 60_000L;
                    if (target.route() != null) {
                        minimum = Math.max(minimum, target.route().durationMillis());
                    }
                    long maximum = visit.maximum() * 60_000L;
                    if (maximum >= minimum) {
                        options.add(new VisitPlanner.Option(venue, new VisitPlanner.Window(Math.max(visit.savedAt(), first), last),
                                minimum, maximum, !visit.leavesImmediately()));
                    }
                }
            }
        }
        return options;
    }

    private VisitPlanner.Venue after(FlexibleStore.Visit visit) {
        if (visit.returnHome()) {
            return home;
        }
        LocationLibrary.Entry place = configuration.locations().get(visit.afterLocation());
        ZoneId zone = FlexibleStore.isHome(place) ? roads.zone(place.target().center()) : null;
        return zone == null ? null : new VisitPlanner.Venue(place.id(), place.target(), zone);
    }

    private List<Gap> gaps(LocalDate date, long earliest, long latest, Segment carry) {
        long localDay = date.atStartOfDay(home.zone()).toInstant().toEpochMilli();
        long cursor = Math.min(localDay, earliest) - DAY;
        if (carry != null) {
            cursor = Math.max(cursor, carry.end());
        }
        long horizon = Math.max(localDay + DAY, latest) + DAY;
        List<Gap> gaps = new ArrayList<>();
        if (cursor > latest) {
            return gaps;
        }
        List<SchedulePlan.Match> busy = fixed.fixedOccurrences(Instant.ofEpochMilli(cursor), Instant.ofEpochMilli(horizon));
        // A commitment after this routine day allows the last location to be held overnight.
        long commitmentLimit = Math.max(date.plusDays(1).atStartOfDay(home.zone()).toInstant().toEpochMilli(), latest);
        for (SchedulePlan.Match taken : busy) {
            long start = taken.start().toEpochMilli();
            if (cursor > latest || start > commitmentLimit) {
                break;
            }
            if (start > cursor && start >= earliest) {
                gaps.add(new Gap(cursor, start, origin(cursor, carry), venue(taken, false)));
            }
            cursor = Math.max(cursor, taken.end().toEpochMilli());
        }
        if (cursor <= latest) {
            gaps.add(new Gap(cursor, horizon, origin(cursor, carry), null));
        }
        return gaps;
    }

    private VisitPlanner.Venue origin(long time, Segment carry) {
        SchedulePlan.Match previous = fixed.fixedTargetAt(Instant.ofEpochMilli(time));
        if (carry != null && (previous == null || !previous.end().isAfter(Instant.ofEpochMilli(carry.end())))) {
            return carry.atEnd();
        }
        return previous == null ? home : venue(previous, true);
    }

    private static VisitPlanner.Venue venue(SchedulePlan.Match match, boolean departure) {
        MockTarget target = match.slot().target();
        if (departure && match.slot().scheduledDrive() && target.route() != null) {
            target = new MockTarget(target.route().destination(), 0);
        }
        return new VisitPlanner.Venue(match.displayedLocationId(), target, match.slot().entry().zone());
    }

    private List<Segment> place(LocalDate date, List<Gap> gaps, List<Occurrence> occurrences, long resume) {
        List<Candidate> candidates = new ArrayList<>();
        Set<String> split = new HashSet<>();
        for (Occurrence occurrence : occurrences) {
            // Members in different time zones can fall on opposite sides of another visit.
            var windows = occurrence.options().stream().collect(Collectors.groupingBy(option -> option.arrival().first()));
            if (windows.size() > 1) {
                split.add(occurrence.visit().id());
            }
            for (var options : windows.values()) {
                candidates.add(new Candidate(occurrence, options));
            }
        }
        candidates.sort(Comparator.comparingLong(item -> item.options().get(0).arrival().first()));
        long daySeed = daySeed(date);
        if (gaps.size() == 1 && split.isEmpty()) {
            List<Occurrence> ordered = new ArrayList<>();
            for (Candidate candidate : candidates) ordered.add(candidate.occurrence());
            List<Segment> direct = new ArrayList<>();
            appendBlock(date, gaps.get(0), ordered, resume, daySeed, direct);
            // Resolve consecutive roads before requesting alternatives for skipped visits.
            if (!direct.isEmpty() || (collecting && roads.missing())) return direct;
        }
        List<Choices> choices = new ArrayList<>();
        for (int i = 0; i < gaps.size(); i++) {
            choices.add(new Choices());
        }
        SplittableRandom random = new SplittableRandom(daySeed);
        Map<String, Candidate> lastOption = new HashMap<>();
        for (Candidate candidate : candidates) lastOption.put(candidate.occurrence().visit().id(), candidate);
        for (Candidate candidate : candidates) {
            if (Thread.currentThread().isInterrupted()) {
                return List.of();
            }
            FlexibleStore.Visit visit = candidate.occurrence().visit();
            if (lastOption.get(visit.id()) == candidate) split.remove(visit.id());
            VisitPlanner.Venue after = after(visit);
            // Descending order prevents using this occurrence twice across different gaps.
            for (int g = gaps.size() - 1; g >= 0; g--) {
                Gap gap = gaps.get(g);
                long start = Math.max(Math.max(gap.start(), resume), visit.savedAt());
                if (start > gap.end() || candidate.options().get(0).arrival().first() > gap.end()) {
                    continue;
                }
                Choices current = choices.get(g);
                List<Path> extensions = new ArrayList<>();
                for (VisitPlanner.Option option : candidate.options()) {
                    if (option.arrival().last() < start) {
                        continue;
                    }
                    // Discover both directions during offline preparation, even before the inbound road exists.
                    if (after != null) {
                        roads.between(option.venue(), after);
                    }
                    if (gap.nextFixed() != null) {
                        roads.between(after == null ? option.venue() : after, gap.nextFixed());
                    }
                    extend(null, g, gap, start, candidate.occurrence(), option, after, split, extensions);
                    for (int prior = 0; prior < g; prior++) {
                        for (Path previous : choices.get(prior).finished.values()) {
                            extend(previous, g, gap, start, candidate.occurrence(), option, after, split, extensions);
                        }
                    }
                    for (List<Path> paths : current.open.values()) {
                        for (Path previous : paths) {
                            extend(previous, g, gap, start, candidate.occurrence(), option, after, split, extensions);
                        }
                    }
                }
                for (Path path : extensions) {
                    current.add(path);
                    if (gap.nextFixed() != null) {
                        VisitPlanner.Transit out = roads.between(path.end(), gap.nextFixed());
                        if (out == null || path.ready() + out.duration() > gap.end()) {
                            continue;
                        }
                    }
                    Path best = current.finished.get(path.used());
                    if (best == null || path.total() > best.total()
                            || (path.total() == best.total() && random.nextBoolean())) {
                        current.finished.put(path.used(), path);
                    }
                }
            }
        }
        Path best = null;
        for (Choices choice : choices) {
            for (Path path : choice.finished.values()) {
                if (best == null || path.total() > best.total()) {
                    best = path;
                }
            }
        }
        List<Path> order = new ArrayList<>();
        for (Path path = best; path != null; path = path.previous()) {
            order.add(path);
        }
        java.util.Collections.reverse(order);
        List<Segment> result = new ArrayList<>();
        for (int i = 0; i < order.size();) {
            int gapIndex = order.get(i).gap();
            List<Occurrence> block = new ArrayList<>();
            while (i < order.size() && order.get(i).gap() == gapIndex) {
                block.add(order.get(i++).occurrence());
            }
            appendBlock(date, gaps.get(gapIndex), block, resume, daySeed, result);
        }
        return result;
    }

    private void appendBlock(LocalDate date, Gap gap, List<Occurrence> block, long resume,
                             long daySeed, List<Segment> result) {
        FlexibleStore.Visit first = block.get(0).visit();
        long ready = Math.max(Math.max(gap.start(), resume), first.savedAt());
        if (ready > gap.end()) return;
        List<VisitPlanner.Stage> stages = new ArrayList<>();
        stages.add(stage("", VisitPlanner.Kind.ORIGIN, gap.origin(), ready, ready, gap.end() - ready));
        for (int i = 0; i < block.size(); i++) {
            Occurrence item = block.get(i);
            FlexibleStore.Visit visit = item.visit();
            stages.add(new VisitPlanner.Stage(visit.id(), VisitPlanner.Kind.VISIT, item.options()));
            VisitPlanner.Venue after = after(visit);
            if (after != null) {
                boolean last = i == block.size() - 1 && gap.nextFixed() == null;
                VisitPlanner.Kind kind = visit.returnHome() ? VisitPlanner.Kind.HOME : VisitPlanner.Kind.AFTER;
                stages.add(stage(visit.id(), kind, after, ready, gap.end(), last ? 0 : gap.end() - ready));
            }
        }
        if (gap.nextFixed() != null) {
            String id = block.get(block.size() - 1).visit().id();
            stages.add(stage(id, VisitPlanner.Kind.FIXED, gap.nextFixed(), gap.end(), gap.end(), 0));
        }
        long blockSeed = daySeed ^ first.id().hashCode();
        List<VisitPlanner.Stop> stops = solve(stages, blockSeed, gap.end());
        if (stops.isEmpty()) return;
        for (Occurrence item : block) {
            FlexibleStore.Visit visit = item.visit();
            var group = groups.get(visit.id());
            if (group == null || visit.groupStops().chance() == 0) continue;
            long tripSeed = daySeed ^ (0xd1342543de82ef95L * visit.id().hashCode());
            int count = visit.groupStops().count(group.ids().size(), tripSeed);
            if (count < 2) continue;
            int index = 1;
            var history = new ArrayList<>(recent.getOrDefault(visit.location(), List.of()));
            while (index < stops.size() && !visit.id().equals(stops.get(index).stage().id())) {
                var prior = stops.get(index++);
                if (prior.stage().kind() == VisitPlanner.Kind.VISIT
                        && visit.location().equals(groupIds.get(prior.stage().id()))) history.add(prior.venue().id());
            }
            // Keep a late outing from running through the next morning's fixed appointment.
            long horizon = gap.end();
            if (gap.nextFixed() == null) {
                var next = fixed.fixedNextStartAfter(Instant.ofEpochMilli(stops.get(index).arrival()));
                if (next != null) horizon = Math.min(horizon, next.start().toEpochMilli());
            }
            final long deadline = horizon;
            var candidates = options(visit, date, new VisitPlanner.Window(ready, deadline));
            var trip = GroupTrips.extend(stops, index, candidates, count, group, history, roads,
                    Long.rotateLeft(tripSeed, 19), trial -> solve(trial, blockSeed, deadline));
            stops = trip.stops();
            if (trip.missingRoad()) partialTrips.computeIfAbsent(date, ignored -> new HashSet<>()).add(visit.id());
        }
        int start = result.size();
        append(date, stops, result);
        remember(result.subList(start, result.size()));
    }

    private List<VisitPlanner.Stop> solve(List<VisitPlanner.Stage> stages, long seed, long deadline) {
        // Only the accepted itinerary contributes to repeat avoidance, never an unsuccessful trial.
        Map<String, List<String>> trial = new HashMap<>();
        return VisitPlanner.solve(stages, roads, seed, deadline,
                (stage, eligible, random) -> select(stage, eligible, random, trial));
    }

    private void extend(Path previous, int index, Gap gap, long start, Occurrence occurrence,
                        VisitPlanner.Option option, VisitPlanner.Venue after, Set<String> split, List<Path> result) {
        String id = occurrence.visit().id();
        Set<String> used = previous == null ? Set.of() : previous.used();
        if (used.contains(id)) {
            return;
        }
        boolean continuing = previous != null && previous.gap() == index;
        VisitPlanner.Venue origin = continuing ? previous.end() : gap.origin();
        long ready = continuing ? previous.ready() : start;
        if (ready > option.arrival().last()) {
            return;
        }
        VisitPlanner.Transit inbound = roads.between(origin, option.venue());
        if (inbound == null) {
            return;
        }
        long arrival = Math.max(ready + inbound.duration(), option.arrival().first());
        if (arrival > option.arrival().last()) {
            return;
        }
        long departure = arrival + option.minimumStay();
        if (after != null) {
            VisitPlanner.Transit outbound = roads.between(option.venue(), after);
            if (outbound == null) {
                return;
            }
            departure += outbound.duration();
        }
        if (departure > gap.end()) {
            return;
        }
        if (!used.isEmpty() || split.contains(id)) {
            used = new HashSet<>(used);
            used.retainAll(split);
            if (split.contains(id)) used.add(id);
        }
        // Lexicographic priority: a higher tier beats all lower-tier visits in this day.
        long base = configuration.visits().size() + 1L;
        long value = switch (occurrence.visit().priority()) { case 2 -> base * base; case 1 -> base; default -> 1L; };
        result.add(new Path(previous, index, occurrence, after == null ? option.venue() : after,
                departure, previous == null ? value : previous.total() + value, used));
    }

    Problem problem(LocalDate date, String id) {
        Map<String, Problem> day = problems.get(date);
        return day == null ? null : day.get(id);
    }

    private Problem unavailable(FlexibleStore.Visit visit, LocalDate date) {
        LocationLibrary.Entry location = configuration.locations().get(visit.location());
        if (location == null) {
            return new Problem(Reason.DESTINATION);
        }
        if (location.members(configuration.locations()).isEmpty()) {
            return new Problem(Reason.EMPTY_GROUP);
        }
        if (visit.afterLocation() != null && !FlexibleStore.isHome(configuration.locations().get(visit.afterLocation()))) {
            return new Problem(Reason.AFTER);
        }
        ZoneId zone = visitZone(visit.location());
        if (zone == null || (visit.leavesImmediately() && after(visit) == null)) {
            return new Problem(Reason.ZONE);
        }
        LocalDate last = visit.latest() < visit.earliest() ? date.plusDays(1) : date;
        return new Problem(SchedulePlan.boundary(last, visit.latest(), zone).toEpochMilli() < visit.savedAt()
                ? Reason.EXPIRED : Reason.STAY);
    }

    private Problem diagnose(Occurrence item, List<Gap> gaps, List<Segment> segments, long resume) {
        Problem best = null;
        boolean pending = false;
        boolean unreachable = false;
        for (VisitPlanner.Option option : item.options()) {
            for (Gap gap : gaps) {
                if (gap.end() < option.arrival().first()) {
                    continue;
                }
                VisitPlanner.Venue from = gap.origin();
                long ready = Math.max(gap.start(), Math.max(resume, item.visit().savedAt()));
                for (Segment segment : segments) {
                    if (segment.start() >= gap.start() && segment.start() <= option.arrival().last()
                            && segment.kind() != Kind.WAIT && segment.kind() != Kind.DRIVE) {
                        from = segment.atEnd();
                        ready = Math.max(ready, segment.kind() == Kind.VISIT ? segment.end() : segment.start());
                    }
                }
                VisitPlanner.Transit leg = roads.between(from, option.venue());
                VisitPlanner.Venue after = after(item.visit());
                VisitPlanner.Venue end = after == null ? option.venue() : after;
                if (leg == null || (after != null && roads.between(option.venue(), after) == null)
                        || (gap.nextFixed() != null && roads.between(end, gap.nextFixed()) == null)) {
                    pending |= roads.pending(from, option.venue()) || (after != null && roads.pending(option.venue(), after))
                            || (gap.nextFixed() != null && roads.pending(end, gap.nextFixed()));
                    unreachable = true;
                    continue;
                }
                long late = ready + leg.duration() - option.arrival().last();
                if (late > 0 && (best == null || late < best.ready() + best.travel() - best.latest())) {
                    best = new Problem(Reason.LATE, from.name(), ready, leg.duration(), option.arrival().last(), option.venue().zone());
                }
            }
        }
        if (best == null && !unreachable) {
            for (VisitPlanner.Option option : item.options()) {
                SchedulePlan.Match busy = fixed.fixedTargetAt(Instant.ofEpochMilli(option.arrival().last()));
                if (busy == null || !busy.inInterval()) continue;
                VisitPlanner.Venue from = venue(busy, true);
                VisitPlanner.Transit leg = roads.between(from, option.venue());
                if (leg == null) {
                    pending |= roads.pending(from, option.venue());
                    unreachable = true;
                    continue;
                }
                best = new Problem(Reason.LATE, from.name(), busy.end().toEpochMilli(),
                        leg.duration(), option.arrival().last(), option.venue().zone());
                break;
            }
        }
        if (pending) return new Problem(Reason.ROAD_PENDING);
        if (best != null) return best;
        return new Problem(unreachable ? Reason.NO_ROAD : Reason.CONFLICT);
    }

    private static VisitPlanner.Stage stage(String id, VisitPlanner.Kind kind, VisitPlanner.Venue venue,
                                            long first, long last, long wait) {
        return new VisitPlanner.Stage(id, kind, List.of(new VisitPlanner.Option(venue, new VisitPlanner.Window(first, last), 0, wait)));
    }

    private static void append(LocalDate date, List<VisitPlanner.Stop> stops, List<Segment> output) {
        Map<String, Integer> totals = new HashMap<>();
        Map<String, Integer> order = new HashMap<>();
        for (var stop : stops) {
            if (stop.stage().kind() == VisitPlanner.Kind.VISIT) totals.merge(stop.stage().id(), 1, Integer::sum);
        }
        for (int i = 1; i < stops.size(); i++) {
            VisitPlanner.Stop stop = stops.get(i);
            VisitPlanner.Stop previous = stops.get(i - 1);
            String visit = stop.stage().id();
            String id = SEGMENT_PREFIX + date + ':' + visit + ':';
            int count = totals.getOrDefault(visit, 0);
            if (count > 1 && stop.stage().kind() == VisitPlanner.Kind.VISIT) {
                id += "stop-" + order.merge(visit, 1, Integer::sum) + "-" + count + ":";
            }
            RoadRoute road = stop.incoming().route();
            if (road != null) {
                Place point = road.first();
                String title = previous.venue().name() + " → " + stop.venue().name();
                MockTarget target = new MockTarget(new Place(point.latitude(), point.longitude(), title), 0, road);
                output.add(new Segment(id + "drive-" + stop.stage().kind(), visit, Kind.DRIVE, stop.venue().id(), target,
                        previous.venue().zone(), previous.departure(), stop.arrival()));
            }
            Kind kind = switch (stop.stage().kind()) {
                case VISIT -> Kind.VISIT;
                case HOME -> Kind.HOME;
                case AFTER -> Kind.AFTER;
                default -> null;
            };
            if (kind != null) {
                output.add(new Segment(id + kind, visit, kind, stop.venue().id(), stop.venue().target(), stop.venue().zone(),
                        stop.arrival(), stop.stayEnd()));
                if (stop.stayEnd() < stop.departure()) {
                    MockTarget waiting = stop.venue().target();
                    if (waiting.route() != null) {
                        Place end = waiting.route().last();
                        waiting = new MockTarget(new Place(end.latitude(), end.longitude(), stop.venue().name()), 0);
                    }
                    output.add(new Segment(id + Kind.WAIT, visit, Kind.WAIT, stop.venue().id(), waiting,
                            stop.venue().zone(), stop.stayEnd(), stop.departure()));
                }
            }
        }
    }

    SchedulePlan.Match targetAt(Instant now, SchedulePlan.Match fixedMatch) {
        refresh(now);
        return preparedTargetAt(now, fixedMatch);
    }

    SchedulePlan.Match preparedTargetAt(Instant now, SchedulePlan.Match fixedMatch) {
        if (!usable(now)) {
            return fixedMatch;
        }
        long time = now.toEpochMilli();
        Segment selected = null;
        long latestEnd = fixedMatch == null ? Long.MIN_VALUE : fixedMatch.end().toEpochMilli();
        for (Segment segment : timeline) {
            if (segment.start() > time) {
                break;
            }
            if (latestEnd <= segment.end()) {
                selected = segment;
                latestEnd = segment.end();
            }
        }
        if (selected == null && fixedMatch == null && home != null && !configuration.visits().isEmpty()) {
            selected = new Segment(SEGMENT_PREFIX + "home", "", Kind.HOME, home.id(), home.target(), home.zone(), 0, 0);
        }
        if (selected == null) {
            return fixedMatch;
        }
        if (!selected.waiting() || !selected.target().isRadius() || time < selected.end()) {
            return selected.match(time);
        }
        // A held Home has no stop interval. Allow radius walks up to the next actual handoff.
        SchedulePlan.Upcoming flex = nextPrepared(now);
        SchedulePlan.Upcoming appointment = fixed.fixedNextStartAfter(now);
        Instant until = flex == null ? Instant.ofEpochMilli(Long.MAX_VALUE) : flex.start();
        if (appointment != null && appointment.start().isBefore(until)) {
            until = appointment.start();
        }
        return new SchedulePlan.Match(selected.slot(), Instant.ofEpochMilli(selected.start()), until, false);
    }

    SchedulePlan.Upcoming next(Instant now) {
        refresh(now);
        return nextPrepared(now, false);
    }

    SchedulePlan.Upcoming nextPrepared(Instant now) {
        return nextPrepared(now, true);
    }

    private SchedulePlan.Upcoming nextPrepared(Instant now, boolean includeWaiting) {
        for (Segment segment : timeline) {
            if (segment.start() > now.toEpochMilli() && (includeWaiting || segment.kind() != Kind.WAIT)) {
                return new SchedulePlan.Upcoming(segment.slot(), Instant.ofEpochMilli(segment.start()));
            }
        }
        return null;
    }

    Instant refreshAt() {
        return today.plusDays(1).atStartOfDay(home == null ? ZoneOffset.UTC : home.zone()).toInstant();
    }

    // Preserve elapsed visits even if the user only previewed the day while paused.
    void freeze(LocalDate day, Instant now) {
        refresh(now);
        Day current = days.get(day);
        if (current == null) return;
        List<Segment> elapsed = started(current.segments(), now.toEpochMilli());
        if (elapsed.isEmpty() && !queued.containsKey(day)) return;
        // The replaced future must not become "started" if the next launch occurs after its old departure.
        FlexibleStore.remember(context, new FlexibleStore.Queue(revision, day, elapsed, List.of(),
                roads.cacheRevision(), Map.of()), today);
    }

    boolean started(LocalDate day, String id, Instant now) {
        refresh(now);
        Day current = days.get(day);
        return current != null && current.segments().stream().anyMatch(segment ->
                segment.visitId().equals(id) && segment.start() <= now.toEpochMilli());
    }

    void queue(Instant now) {
        refresh(now);
        long time = now.toEpochMilli();
        for (var item : days.entrySet()) {
            List<Segment> segments = item.getValue().segments();
            if (segments.isEmpty() || segments.get(segments.size() - 1).end() < time) {
                continue;
            }
            FlexibleStore.Queue previous = queued.get(item.getKey());
            if (previous == null || previous.revision() != revision || !previous.segments().equals(segments)
                    || previous.partialTrip() != partialTrips.containsKey(item.getKey())
                    || ((!previous.missed().isEmpty() || previous.partialTrip()) && previous.roads() != roads.cacheRevision())
                    || !previous.missed().equals(item.getValue().missed())) {
                FlexibleStore.Queue selected = new FlexibleStore.Queue(revision, item.getKey(), segments,
                        item.getValue().missed(), roads.cacheRevision(), problems.getOrDefault(item.getKey(), Map.of()),
                        partialTrips.containsKey(item.getKey()));
                FlexibleStore.remember(context, selected, today);
                queued.put(item.getKey(), selected);
            }
            // Preserve the current or next itinerary, and leave later days available for edits.
            return;
        }
    }

    List<String> missedOn(Instant reference, LocalDate date) {
        refresh(reference);
        Day day = days.get(date);
        return day == null ? List.of() : day.missed();
    }

    static Kind segmentKind(String id) {
        int split = id.lastIndexOf(':');
        if (split < 0) {
            return null;
        }
        String phase = id.substring(split + 1);
        if (phase.startsWith("drive-")) {
            return Kind.DRIVE;
        }
        if (phase.equals("home")) {
            return Kind.HOME;
        }
        for (Kind kind : Kind.values()) {
            if (kind.name().equals(phase)) {
                return kind;
            }
        }
        return null;
    }

    static String stopNumber(String id) {
        int start = id.indexOf(":stop-");
        if (start < 0) return null;
        int end = id.indexOf(':', start + 6);
        return end < 0 ? null : id.substring(start + 6, end).replace('-', '/');
    }

    static String visitId(String id) {
        String[] parts = id.split(":", 4);
        return parts.length == 4 ? parts[2] : null;
    }

    static LocalDate visitDate(String id) {
        String[] parts = id.split(":", 4);
        return parts.length == 4 ? LocalDate.parse(parts[1]) : null;
    }

    ZoneId visitZone(String locationId) {
        LocationLibrary.Entry entry = configuration.locations().get(locationId);
        if (entry != null) {
            for (LocationLibrary.Entry member : entry.members(configuration.locations())) {
                ZoneId zone = roads.zone(member.target().center());
                if (zone != null) {
                    return zone;
                }
            }
        }
        return null;
    }

    boolean partialTrip(LocalDate day, String visit) { return partialTrips.getOrDefault(day, Set.of()).contains(visit); }

    boolean needsRoads(Instant now) {
        refresh(now);
        return roads.missing();
    }

    boolean hasUnroutableRoads() { return roads.hasUnroutableRoads(); }
}
