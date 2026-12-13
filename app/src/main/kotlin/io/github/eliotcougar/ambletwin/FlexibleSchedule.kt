package io.github.eliotcougar.ambletwin

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.SplittableRandom

class FlexibleSchedule(
    private val context: Context,
    private val configuration: Configuration,
    private val fixed: SchedulePlan,
    private val roads: FlexibleRoads,
    private val collecting: Boolean,
    private val previewingChanges: Boolean = false,
) {
    enum class Kind {
        DRIVE,
        VISIT,
        HOME,
        AFTER,
        WAIT,
    }

    data class Segment(
        val id: String,
        val visitId: String,
        val kind: Kind,
        val locationId: String,
        val target: MockTarget,
        val zone: ZoneId,
        val start: Long,
        val end: Long,
    ) {
        fun slot(): SchedulePlan.Slot {
            return SchedulePlan.Slot(
                SchedulePlan.Entry(id, locationId, 0, 1, zone, ScheduleDays.DAILY),
                target,
                target.route != null,
            )
        }

        fun match(now: Long): SchedulePlan.Match {
            return SchedulePlan.Match(
                slot(),
                Instant.ofEpochMilli(start),
                Instant.ofEpochMilli(end),
                now < end,
            )
        }

        fun holdThrough(time: Long): Segment = copy(end = time)

        fun waiting(): Boolean = kind == Kind.HOME || kind == Kind.AFTER || kind == Kind.WAIT

        fun atEnd(): VisitPlanner.Venue {
            if (kind != Kind.DRIVE) {
                return VisitPlanner.Venue(locationId, target, zone)
            }
            val destination = requireNotNull(target.route).destination
            return VisitPlanner.Venue(locationId, MockTarget(destination, 0), zone)
        }
    }

    data class Configuration(
        val home: LocationLibrary.Entry?,
        val locations: Map<String, LocationLibrary.Entry>,
        val visits: List<FlexibleStore.Visit>,
        val workdays: Int,
    ) {
        fun venues(): List<LocationLibrary.Entry> {
            val required = linkedMapOf<String, LocationLibrary.Entry>()
            if (home != null) {
                required[home.id] = home
            }
            for (visit in visits) {
                val location = locations[visit.location]
                if (location != null) {
                    for (member in location.members(locations)) {
                        required.putIfAbsent(member.id, member)
                    }
                }
                val after = locations[visit.afterLocation]
                if (FlexibleStore.isHome(after)) {
                    required.putIfAbsent(requireNotNull(after).id, after)
                }
            }
            return ArrayList(required.values)
        }
    }

    private data class Occurrence(
        val visit: FlexibleStore.Visit,
        val options: List<VisitPlanner.Option>,
    )

    private data class Gap(
        val start: Long,
        val end: Long,
        val origin: VisitPlanner.Venue,
        val nextFixed: VisitPlanner.Venue?,
    )

    enum class Reason {
        DESTINATION,
        AFTER,
        EMPTY_GROUP,
        ZONE,
        EXPIRED,
        STAY,
        ROAD_PENDING,
        NO_ROAD,
        LATE,
        CONFLICT,
    }

    data class Problem(
        val reason: Reason,
        val from: String = "",
        val ready: Long = 0,
        val travel: Long = 0,
        val latest: Long = 0,
        val zone: ZoneId = ZoneOffset.UTC,
    )

    private data class Candidate(
        val occurrence: Occurrence,
        val options: List<VisitPlanner.Option>,
    )

    private data class Path(
        val previous: Path?,
        val gap: Int,
        val occurrence: Occurrence,
        val end: VisitPlanner.Venue,
        val ready: Long,
        val total: Long,
        val used: Set<String>,
    )

    private data class State(val venue: String, val used: Set<String>)

    private class Choices {
        val open = hashMapOf<State, MutableList<Path>>()
        val finished = hashMapOf<Set<String>, Path>()

        // At a common endpoint an earlier departure can always wait for the same next drive.
        fun add(path: Path) {
            val state = State(path.end.id, path.used)
            val paths = open.computeIfAbsent(state, { ignored -> ArrayList() })
            for (other in paths) {
                if (other.ready <= path.ready && other.total >= path.total) {
                    return
                }
            }
            paths.removeIf({ other -> other.ready >= path.ready && other.total <= path.total })
            paths.add(path)
        }
    }

    private data class Day(val segments: List<Segment>, val missed: List<String>)

    private val problems = hashMapOf<LocalDate, MutableMap<String, Problem>>()
    private var through: LocalDate? = null
    private val partialTrips = hashMapOf<LocalDate, MutableSet<String>>()
    private val omitted = hashMapOf<LocalDate, MutableList<String>>()
    private val recent = hashMapOf<String, MutableList<String>>()
    private val groups = hashMapOf<String, LocationLibrary.Group>()

    fun omittedOn(day: LocalDate): List<String> = omitted.getOrDefault(day, listOf())

    private fun daySeed(day: LocalDate): Long =
        ((seed xor day.toEpochDay().rotateLeft(23)) xor fixed.exceptions().salt(day))

    private fun included(visit: FlexibleStore.Visit, day: LocalDate): Boolean {
        return visit.chance == 100 ||
            (visit.chance > 0 &&
                SplittableRandom(
                        (daySeed(day) xor (0x9e3779b97f4a7c15uL.toLong() * visit.id.hashCode()))
                    )
                    .nextInt(100) < visit.chance)
    }

    private fun active(day: LocalDate): List<FlexibleStore.Visit> {
        val absent = mutableListOf<String>()
        val active = mutableListOf<FlexibleStore.Visit>()
        val bit = ScheduleDays.bit(day.dayOfWeek)
        groups.clear()
        for (base in configuration.visits) {
            if (((base.days.effectiveMask(configuration.workdays) and bit)) == 0) continue
            val change = fixed.exceptions().get(day, base.id)
            val visit = (if (change == null) base else change.visit)
            if (visit == null) continue
            if (!included(visit, day)) {
                absent.add(visit.id)
                continue
            }
            active.add(visit)
            val location = configuration.locations[visit.location]
            if (location != null && location.group != null) {
                groups[visit.id] = location.group
                groupIds[visit.id] = location.id
            }
        }
        omitted[day] = absent
        return active
    }

    private fun remember(segments: List<Segment>) {
        for (segment in segments) {
            if (segment.kind != Kind.VISIT) continue
            val group = groups[segment.visitId]
            if (group != null)
                recent
                    .computeIfAbsent(groupIds.getValue(segment.visitId), { k -> ArrayList() })
                    .add(segment.locationId)
        }
    }

    private val groupIds = hashMapOf<String, String>()

    private fun select(
        stage: VisitPlanner.Stage,
        eligible: List<Int>,
        random: SplittableRandom,
        trial: MutableMap<String, MutableList<String>>,
    ): Int {
        val group = groups[stage.id]
        if (stage.kind != VisitPlanner.Kind.VISIT || group == null)
            return eligible[random.nextInt(eligible.size)]
        val ids = eligible.map { stage.options[it].venue.id }
        val history =
            trial.computeIfAbsent(
                groupIds.getValue(stage.id),
                { key -> ArrayList(recent.getOrDefault(key, listOf())) },
            )
        val choice = group.choose(ids, history, random)
        history.add(ids[choice])
        return eligible[choice]
    }

    private val home =
        configuration.home?.let { VisitPlanner.Venue(it.id, it.concrete, homeZone(it.concrete)) }
    private val seed = FlexibleStore.seed(context)
    private val revision = FlexibleStore.revision(context)
    private val queued = FlexibleStore.queued(context)
    private val days = linkedMapOf<LocalDate, Day>()
    private val timeline = mutableListOf<Segment>()
    private var today: LocalDate? = null

    private fun homeZone(target: MockTarget): ZoneId {
        val zone = roads.zone(target.center)
        return zone ?: ZoneOffset.UTC
    }

    fun usable(now: Instant): Boolean {
        return (home != null && configuration.visits.isNotEmpty()) ||
            queued.values.any({ day ->
                day.start() <= now.toEpochMilli() && day.end() > now.toEpochMilli()
            })
    }

    fun referenceDay(now: Instant): LocalDate =
        now.atZone((home?.zone ?: ZoneOffset.UTC)).toLocalDate()

    fun refresh(now: Instant) {
        val date = referenceDay(now)
        if ((date == today)) {
            return
        }
        build(date, date.plusDays(LOOKAHEAD.toLong()), now)
    }

    fun prepareThrough(now: Instant, lastDay: LocalDate) {
        val date = referenceDay(now)
        if (date != today || lastDay.isAfter(through)) {
            val normalEnd = date.plusDays(LOOKAHEAD.toLong())
            build(date, (if (lastDay.isAfter(normalEnd)) lastDay else normalEnd), now)
        }
    }

    private fun build(date: LocalDate, lastDay: LocalDate, now: Instant) {
        today = date
        through = lastDay
        recent.clear()
        omitted.clear()
        partialTrips.clear()
        problems.clear()
        timeline.clear()
        days.clear()
        var carry: Segment? = null
        for (day in
            generateSequence(date.minusDays(8)) { it.plusDays(1) }
                .takeWhile { !it.isAfter(lastDay) }) {
            val active = active(day)
            val lock = queued[day]
            var result: Day
            if (Thread.currentThread().isInterrupted()) return
            if (
                lock != null &&
                    lock.revision == revision &&
                    !previewingChanges &&
                    !collecting &&
                    !lock.partialTrip &&
                    (lock.missed.isEmpty() ||
                        (lock.roads == roads.cacheRevision() &&
                            lock.issues.keys.containsAll(lock.missed)))
            ) {
                problems[day] = lock.issues.toMutableMap()
                result = Day(lock.segments, lock.missed)
                remember(lock.segments)
            } else {
                val started: List<Segment> =
                    (if (lock == null) listOf() else started(lock.segments, now.toEpochMilli()))
                if (started.isNotEmpty()) {
                    carry = started[started.size - 1]
                }
                val alreadyVisited = started.map(Segment::visitId).toSet()
                // A completed download must be able to recover a missed visit without replaying an
                // earlier leg.
                var resume: Long =
                    (if (
                        lock != null &&
                            (lock.missed.isNotEmpty() ||
                                lock.partialTrip && lock.roads != roads.cacheRevision()) &&
                            !day.isBefore(today)
                    )
                        now.toEpochMilli()
                    else Long.MIN_VALUE)
                remember(started)
                omitted[day]?.removeAll(alreadyVisited)
                // A fresh roll may not insert an activity into the elapsed part of a day.
                resume = maxOf(resume, fixed.exceptions().cutoff(day))
                if (started.isNotEmpty() && (day == today))
                    resume = maxOf(resume, now.toEpochMilli())
                val pending = plan(day, carry, alreadyVisited, resume, active)
                val segments: MutableList<Segment> = ArrayList(started)
                segments.addAll(pending.segments)
                result = Day(segments, pending.missed)
            }
            for (segment in result.segments) {
                if (segment.kind == Kind.VISIT) omitted[day]?.remove(segment.visitId)
            }
            days.put(day, result)
            timeline.addAll(result.segments)
            if (result.segments.isNotEmpty()) {
                carry = result.segments[result.segments.size - 1]
            }
        }
        timeline.sortBy(Segment::start)
    }

    private fun plan(
        date: LocalDate,
        carry: Segment?,
        alreadyVisited: Set<String>,
        resume: Long,
        active: List<FlexibleStore.Visit>,
    ): Day {
        if (home == null || configuration.visits.isEmpty()) {
            return Day(listOf(), listOf())
        }
        val missed = linkedMapOf<String, Problem>()
        problems[date] = missed
        val occurrences = mutableListOf<Occurrence>()
        var earliest: Long = Long.MAX_VALUE
        var latest: Long = Long.MIN_VALUE
        for (visit in active) {
            if (alreadyVisited.contains(visit.id)) {
                continue
            }
            val options = options(visit, date)
            if (options.isEmpty() || (visit.leavesImmediately() && after(visit) == null)) {
                if (
                    date.atStartOfDay(requireNotNull(home).zone).toInstant().toEpochMilli() + DAY >
                        visit.savedAt
                ) {
                    missed[visit.id] = unavailable(visit, date)
                }
                continue
            }
            for (option in options) {
                earliest = minOf(earliest, option.arrival.first)
                latest = maxOf(latest, option.arrival.last)
            }
            occurrences.add(Occurrence(visit, options))
        }
        if (occurrences.isEmpty()) {
            return Day(listOf(), ArrayList(missed.keys))
        }
        val gaps = gaps(date, earliest, latest, carry)
        val segments = place(date, gaps, occurrences, resume)
        if (collecting) return Day(segments, listOf())
        for (occurrence in occurrences) {
            val id = occurrence.visit.id
            if (
                segments.none({ segment -> segment.kind == Kind.VISIT && (segment.visitId == id) })
            ) {
                missed[id] = diagnose(occurrence, gaps, segments, resume)
            }
        }
        return Day(segments, ArrayList(missed.keys))
    }

    private fun options(visit: FlexibleStore.Visit, date: LocalDate): List<VisitPlanner.Option> =
        options(visit, date, null)

    private fun options(
        visit: FlexibleStore.Visit,
        date: LocalDate,
        additional: VisitPlanner.Window?,
    ): List<VisitPlanner.Option> {
        val options = mutableListOf<VisitPlanner.Option>()
        val location = configuration.locations[visit.location]
        if (location == null) {
            return options
        }
        for (entry in location.members(configuration.locations)) {
            val target = entry.concrete
            val zone = roads.zone(target.center)
            if (zone != null) {
                val first =
                    (if (additional != null) additional.first
                    else SchedulePlan.boundary(date, visit.earliest, zone).toEpochMilli())
                val endDate = (if (visit.latest < visit.earliest) date.plusDays(1) else date)
                val last =
                    (if (additional != null) additional.last
                    else SchedulePlan.boundary(endDate, visit.latest, zone).toEpochMilli())
                if (last >= visit.savedAt) {
                    val venue = VisitPlanner.Venue(entry.id, target, zone)
                    var minimum: Long = visit.minimum * 60_000L
                    if (target.route != null) {
                        minimum = maxOf(minimum, target.route.durationMillis)
                    }
                    val maximum = visit.maximum * 60_000L
                    if (maximum >= minimum) {
                        options.add(
                            VisitPlanner.Option(
                                venue,
                                VisitPlanner.Window(maxOf(visit.savedAt, first), last),
                                minimum,
                                maximum,
                                !visit.leavesImmediately(),
                            )
                        )
                    }
                }
            }
        }
        return options
    }

    private fun after(visit: FlexibleStore.Visit): VisitPlanner.Venue? {
        if (visit.returnHome) {
            return home
        }
        val place = configuration.locations[visit.afterLocation]
        val zone =
            (if (FlexibleStore.isHome(place)) roads.zone(requireNotNull(place).concrete.center)
            else null)
        return if (zone == null) null
        else VisitPlanner.Venue(requireNotNull(place).id, place.concrete, zone)
    }

    private fun gaps(date: LocalDate, earliest: Long, latest: Long, carry: Segment?): List<Gap> {
        val localDay = date.atStartOfDay(requireNotNull(home).zone).toInstant().toEpochMilli()
        var cursor: Long = minOf(localDay, earliest) - DAY
        if (carry != null) {
            cursor = maxOf(cursor, carry.end)
        }
        val horizon = maxOf(localDay + DAY, latest) + DAY
        val gaps = mutableListOf<Gap>()
        if (cursor > latest) {
            return gaps
        }
        val busy =
            fixed.fixedOccurrences(Instant.ofEpochMilli(cursor), Instant.ofEpochMilli(horizon))
        // A commitment after this routine day allows the last location to be held overnight.
        val commitmentLimit =
            maxOf(date.plusDays(1).atStartOfDay(home.zone).toInstant().toEpochMilli(), latest)
        for (taken in busy) {
            val start = taken.start.toEpochMilli()
            if (cursor > latest || start > commitmentLimit) {
                break
            }
            if (start > cursor && start >= earliest) {
                gaps.add(Gap(cursor, start, origin(cursor, carry), venue(taken, false)))
            }
            cursor = maxOf(cursor, taken.end.toEpochMilli())
        }
        if (cursor <= latest) {
            gaps.add(Gap(cursor, horizon, origin(cursor, carry), null))
        }
        return gaps
    }

    private fun origin(time: Long, carry: Segment?): VisitPlanner.Venue {
        val previous = fixed.fixedTargetAt(Instant.ofEpochMilli(time))
        if (
            carry != null &&
                (previous == null || !previous.end.isAfter(Instant.ofEpochMilli(carry.end)))
        ) {
            return carry.atEnd()
        }
        return if (previous == null) requireNotNull(home) else venue(previous, true)
    }

    private fun place(
        date: LocalDate,
        gaps: List<Gap>,
        occurrences: List<Occurrence>,
        resume: Long,
    ): List<Segment> {
        val candidates = mutableListOf<Candidate>()
        val split = hashSetOf<String>()
        for (occurrence in occurrences) {
            // Members in different time zones can fall on opposite sides of another visit.
            val windows = occurrence.options.groupBy { it.arrival.first }
            if (windows.size > 1) {
                split.add(occurrence.visit.id)
            }
            for (options in windows.values) {
                candidates.add(Candidate(occurrence, options))
            }
        }
        candidates.sortBy { it.options.first().arrival.first }
        val daySeed = daySeed(date)
        if (gaps.size == 1 && split.isEmpty()) {
            val ordered = mutableListOf<Occurrence>()
            for (candidate in candidates) ordered.add(candidate.occurrence)
            val direct = mutableListOf<Segment>()
            appendBlock(date, gaps[0], ordered, resume, daySeed, direct)
            // Resolve consecutive roads before requesting alternatives for skipped visits.
            if (direct.isNotEmpty() || (collecting && roads.missing())) return direct
        }
        val choices = mutableListOf<Choices>()
        for (i in gaps.indices) {
            choices.add(Choices())
        }
        val random = SplittableRandom(daySeed)
        val lastOption = hashMapOf<String, Candidate>()
        for (candidate in candidates) lastOption.put(candidate.occurrence.visit.id, candidate)
        for (candidate in candidates) {
            if (Thread.currentThread().isInterrupted()) {
                return listOf()
            }
            val visit = candidate.occurrence.visit
            if (lastOption[visit.id] == candidate) split.remove(visit.id)
            val after = after(visit)
            // Descending order prevents using this occurrence twice across different gaps.
            for (g in gaps.indices.reversed()) {
                val gap = gaps[g]
                val start = maxOf(maxOf(gap.start, resume), visit.savedAt)
                if (start > gap.end || candidate.options[0].arrival.first > gap.end) {
                    continue
                }
                val current = choices[g]
                val extensions = mutableListOf<Path>()
                for (option in candidate.options) {
                    if (option.arrival.last < start) {
                        continue
                    }
                    // Discover both directions during offline preparation, even before the inbound
                    // road exists.
                    if (after != null) {
                        roads.between(option.venue, after)
                    }
                    if (gap.nextFixed != null) {
                        roads.between((if (after == null) option.venue else after), gap.nextFixed)
                    }
                    extend(
                        null,
                        g,
                        gap,
                        start,
                        candidate.occurrence,
                        option,
                        after,
                        split,
                        extensions,
                    )
                    for (prior in 0 until g) {
                        for (previous in choices[prior].finished.values) {
                            extend(
                                previous,
                                g,
                                gap,
                                start,
                                candidate.occurrence,
                                option,
                                after,
                                split,
                                extensions,
                            )
                        }
                    }
                    for (paths in current.open.values) {
                        for (previous in paths) {
                            extend(
                                previous,
                                g,
                                gap,
                                start,
                                candidate.occurrence,
                                option,
                                after,
                                split,
                                extensions,
                            )
                        }
                    }
                }
                for (path in extensions) {
                    current.add(path)
                    if (gap.nextFixed != null) {
                        val outputStream = roads.between(path.end, gap.nextFixed)
                        if (
                            outputStream == null || path.ready + outputStream.duration() > gap.end
                        ) {
                            continue
                        }
                    }
                    val best = current.finished[path.used]
                    if (
                        best == null ||
                            path.total > best.total ||
                            (path.total == best.total && random.nextBoolean())
                    ) {
                        current.finished[path.used] = path
                    }
                }
            }
        }
        var best: Path? = null
        for (choice in choices) {
            for (path in choice.finished.values) {
                if (best == null || path.total > best.total) {
                    best = path
                }
            }
        }
        val order = mutableListOf<Path>()
        for (path in generateSequence(best) { it.previous }) {
            order.add(path)
        }
        order.reverse()
        val result = mutableListOf<Segment>()
        var i = 0
        while (i < order.size) {
            val gapIndex = order[i].gap
            val block = mutableListOf<Occurrence>()
            while (i < order.size && order[i].gap == gapIndex) {
                block.add(order[i++].occurrence)
            }
            appendBlock(date, gaps[gapIndex], block, resume, daySeed, result)
        }
        return result
    }

    private fun appendBlock(
        date: LocalDate,
        gap: Gap,
        block: List<Occurrence>,
        resume: Long,
        daySeed: Long,
        result: MutableList<Segment>,
    ) {
        val first = block[0].visit
        val ready = maxOf(maxOf(gap.start, resume), first.savedAt)
        if (ready > gap.end) return
        val stages = mutableListOf<VisitPlanner.Stage>()
        stages.add(stage("", VisitPlanner.Kind.ORIGIN, gap.origin, ready, ready, gap.end - ready))
        for (i in block.indices) {
            val item = block[i]
            val visit = item.visit
            stages.add(VisitPlanner.Stage(visit.id, VisitPlanner.Kind.VISIT, item.options))
            val after = after(visit)
            if (after != null) {
                val last = i == block.size - 1 && gap.nextFixed == null
                val kind =
                    (if (visit.returnHome) VisitPlanner.Kind.HOME else VisitPlanner.Kind.AFTER)
                stages.add(
                    stage(visit.id, kind, after, ready, gap.end, (if (last) 0 else gap.end - ready))
                )
            }
        }
        if (gap.nextFixed != null) {
            val id = block[block.size - 1].visit.id
            stages.add(stage(id, VisitPlanner.Kind.FIXED, gap.nextFixed, gap.end, gap.end, 0))
        }
        val blockSeed = (daySeed xor first.id.hashCode().toLong())
        var stops = solve(stages, blockSeed, gap.end)
        if (stops.isEmpty()) return
        for (item in block) {
            val visit = item.visit
            val group = groups[visit.id]
            if (group == null || visit.groupStops.chance == 0) continue
            val tripSeed = (daySeed xor (0xd1342543de82ef95uL.toLong() * visit.id.hashCode()))
            val count = visit.groupStops.count(group.ids.size, tripSeed)
            if (count < 2) continue
            var index = 1
            val history = ArrayList(recent.getOrDefault(visit.location, listOf()))
            while (index < stops.size && !visit.id.equals(stops[index].stage.id)) {
                val prior = stops[index++]
                if (
                    prior.stage.kind == VisitPlanner.Kind.VISIT &&
                        visit.location.equals(groupIds[prior.stage.id])
                )
                    history.add(prior.venue.id)
            }
            // Keep a late outing from running through the next morning's fixed appointment.
            var horizon: Long = gap.end
            if (gap.nextFixed == null) {
                val next = fixed.fixedNextStartAfter(Instant.ofEpochMilli(stops[index].arrival))
                if (next != null) horizon = minOf(horizon, next.start.toEpochMilli())
            }
            val deadline = horizon
            val candidates = options(visit, date, VisitPlanner.Window(ready, deadline))
            val trip =
                GroupTrips.extend(
                    stops,
                    index,
                    candidates,
                    count,
                    group,
                    history,
                    roads,
                    tripSeed.rotateLeft(19),
                    { trial -> solve(trial, blockSeed, deadline) },
                )
            stops = trip.stops
            if (trip.missingRoad)
                partialTrips.computeIfAbsent(date, { ignored -> HashSet() }).add(visit.id)
        }
        val start = result.size
        append(date, stops, result)
        remember(result.subList(start, result.size))
    }

    private fun solve(
        stages: List<VisitPlanner.Stage>,
        seed: Long,
        deadline: Long,
    ): List<VisitPlanner.Stop> {
        // Only the accepted itinerary contributes to repeat avoidance, never an unsuccessful trial.
        val trial = hashMapOf<String, MutableList<String>>()
        return VisitPlanner.solve(
            stages,
            roads,
            seed,
            deadline,
            { stage, eligible, random -> select(stage, eligible, random, trial) },
        )
    }

    private fun extend(
        previous: Path?,
        index: Int,
        gap: Gap,
        start: Long,
        occurrence: Occurrence,
        option: VisitPlanner.Option,
        after: VisitPlanner.Venue?,
        split: Set<String>,
        result: MutableList<Path>,
    ) {
        val id = occurrence.visit.id
        var used: Set<String> = (if (previous == null) setOf() else previous.used)
        if (used.contains(id)) {
            return
        }
        val continuing = previous != null && previous.gap == index
        val origin = (if (continuing) previous.end else gap.origin)
        val ready = (if (continuing) previous.ready else start)
        if (ready > option.arrival.last) {
            return
        }
        val inbound = roads.between(origin, option.venue)
        if (inbound == null) {
            return
        }
        val arrival = maxOf(ready + inbound.duration(), option.arrival.first)
        if (arrival > option.arrival.last) {
            return
        }
        var departure: Long = arrival + option.minimumStay
        if (after != null) {
            val outbound = roads.between(option.venue, after)
            if (outbound == null) {
                return
            }
            departure += outbound.duration()
        }
        if (departure > gap.end) {
            return
        }
        if (used.isNotEmpty() || split.contains(id)) {
            used = HashSet(used)
            used.retainAll(split)
            if (split.contains(id)) used.add(id)
        }
        // Lexicographic priority: a higher tier beats all lower-tier visits in this day.
        val base = configuration.visits.size + 1L
        val value =
            when (occurrence.visit.priority) {
                2 -> base * base
                1 -> base
                else -> 1L
            }
        result.add(
            Path(
                previous,
                index,
                occurrence,
                (if (after == null) option.venue else after),
                departure,
                (if (previous == null) value else previous.total + value),
                used,
            )
        )
    }

    fun problem(date: LocalDate, id: String): Problem? {
        val day = problems[date]
        return if (day == null) null else day[id]
    }

    private fun unavailable(visit: FlexibleStore.Visit, date: LocalDate): Problem {
        val location = configuration.locations[visit.location]
        if (location == null) {
            return Problem(Reason.DESTINATION)
        }
        if (location.members(configuration.locations).isEmpty()) {
            return Problem(Reason.EMPTY_GROUP)
        }
        if (
            visit.afterLocation != null &&
                !FlexibleStore.isHome(configuration.locations[visit.afterLocation])
        ) {
            return Problem(Reason.AFTER)
        }
        val zone = visitZone(visit.location)
        if (zone == null || (visit.leavesImmediately() && after(visit) == null)) {
            return Problem(Reason.ZONE)
        }
        val last = (if (visit.latest < visit.earliest) date.plusDays(1) else date)
        return Problem(
            (if (SchedulePlan.boundary(last, visit.latest, zone).toEpochMilli() < visit.savedAt)
                Reason.EXPIRED
            else Reason.STAY)
        )
    }

    private fun diagnose(
        item: Occurrence,
        gaps: List<Gap>,
        segments: List<Segment>,
        resume: Long,
    ): Problem {
        var best: Problem? = null
        var pending = false
        var unreachable = false
        for (option in item.options) {
            for (gap in gaps) {
                if (gap.end < option.arrival.first) {
                    continue
                }
                var from: VisitPlanner.Venue = gap.origin
                var ready: Long = maxOf(gap.start, maxOf(resume, item.visit.savedAt))
                for (segment in segments) {
                    if (
                        segment.start >= gap.start &&
                            segment.start <= option.arrival.last &&
                            segment.kind != Kind.WAIT &&
                            segment.kind != Kind.DRIVE
                    ) {
                        from = segment.atEnd()
                        ready =
                            maxOf(
                                ready,
                                (if (segment.kind == Kind.VISIT) segment.end else segment.start),
                            )
                    }
                }
                val leg = roads.between(from, option.venue)
                val after = after(item.visit)
                val end = after ?: option.venue
                if (
                    leg == null ||
                        (after != null && roads.between(option.venue, after) == null) ||
                        (gap.nextFixed != null && roads.between(end, gap.nextFixed) == null)
                ) {
                    pending =
                        pending or roads.pending(from, option.venue) ||
                            (after != null && roads.pending(option.venue, after)) ||
                            (gap.nextFixed != null && roads.pending(end, gap.nextFixed))
                    unreachable = true
                    continue
                }
                val late = ready + leg.duration() - option.arrival.last
                if (late > 0 && (best == null || late < best.ready + best.travel - best.latest)) {
                    best =
                        Problem(
                            Reason.LATE,
                            from.name(),
                            ready,
                            leg.duration(),
                            option.arrival.last,
                            option.venue.zone,
                        )
                }
            }
        }
        if (best == null && !unreachable) {
            for (option in item.options) {
                val busy = fixed.fixedTargetAt(Instant.ofEpochMilli(option.arrival.last))
                if (busy == null || !busy.inInterval) continue
                val from = venue(busy, true)
                val leg = roads.between(from, option.venue)
                if (leg == null) {
                    pending = pending or roads.pending(from, option.venue)
                    unreachable = true
                    continue
                }
                best =
                    Problem(
                        Reason.LATE,
                        from.name(),
                        busy.end.toEpochMilli(),
                        leg.duration(),
                        option.arrival.last,
                        option.venue.zone,
                    )
                break
            }
        }
        if (pending) return Problem(Reason.ROAD_PENDING)
        best?.let {
            return it
        }
        return Problem((if (unreachable) Reason.NO_ROAD else Reason.CONFLICT))
    }

    fun targetAt(now: Instant, fixedMatch: SchedulePlan.Match?): SchedulePlan.Match? {
        refresh(now)
        return preparedTargetAt(now, fixedMatch)
    }

    fun preparedTargetAt(now: Instant, fixedMatch: SchedulePlan.Match?): SchedulePlan.Match? {
        if (!usable(now)) {
            return fixedMatch
        }
        val time = now.toEpochMilli()
        var selected: Segment? = null
        var latestEnd: Long =
            (if (fixedMatch == null) Long.MIN_VALUE else fixedMatch.end.toEpochMilli())
        for (segment in timeline) {
            if (segment.start > time) {
                break
            }
            if (latestEnd <= segment.end) {
                selected = segment
                latestEnd = segment.end
            }
        }
        if (
            selected == null &&
                fixedMatch == null &&
                home != null &&
                configuration.visits.isNotEmpty()
        ) {
            selected =
                Segment(
                    SEGMENT_PREFIX + "home",
                    "",
                    Kind.HOME,
                    home.id,
                    home.target,
                    home.zone,
                    0,
                    0,
                )
        }
        if (selected == null) {
            return fixedMatch
        }
        if (!selected.waiting() || !selected.target.isRadius() || time < selected.end) {
            return selected.match(time)
        }
        // A held Home has no stop interval. Allow radius walks up to the next actual handoff.
        val flex = nextPrepared(now)
        val appointment = fixed.fixedNextStartAfter(now)
        var until: Instant =
            (if (flex == null) Instant.ofEpochMilli(Long.MAX_VALUE) else flex.start)
        if (appointment != null && appointment.start.isBefore(until)) {
            until = appointment.start
        }
        return SchedulePlan.Match(
            selected.slot(),
            Instant.ofEpochMilli(selected.start),
            until,
            false,
        )
    }

    fun next(now: Instant): SchedulePlan.Upcoming? {
        refresh(now)
        return nextPrepared(now, false)
    }

    fun nextPrepared(now: Instant): SchedulePlan.Upcoming? = nextPrepared(now, true)

    private fun nextPrepared(now: Instant, includeWaiting: Boolean): SchedulePlan.Upcoming? {
        for (segment in timeline) {
            if (
                segment.start > now.toEpochMilli() && (includeWaiting || segment.kind != Kind.WAIT)
            ) {
                return SchedulePlan.Upcoming(segment.slot(), Instant.ofEpochMilli(segment.start))
            }
        }
        return null
    }

    fun refreshAt(): Instant =
        requireNotNull(today).plusDays(1).atStartOfDay((home?.zone ?: ZoneOffset.UTC)).toInstant()

    // Preserve elapsed visits even if the user only previewed the day while paused.
    fun freeze(day: LocalDate, now: Instant) {
        refresh(now)
        val current = days[day]
        if (current == null) return
        val elapsed = started(current.segments, now.toEpochMilli())
        if (elapsed.isEmpty() && !queued.containsKey(day)) return
        // The replaced future must not become "started" if the next launch occurs after its old
        // departure.
        FlexibleStore.remember(
            context,
            FlexibleStore.Queue(revision, day, elapsed, listOf(), roads.cacheRevision(), mapOf()),
            requireNotNull(today),
        )
    }

    fun started(day: LocalDate, id: String, now: Instant): Boolean {
        refresh(now)
        val current = days[day]
        return current != null &&
            current.segments.any({ segment ->
                (segment.visitId == id) && segment.start <= now.toEpochMilli()
            })
    }

    fun queue(now: Instant) {
        refresh(now)
        val time = now.toEpochMilli()
        for (item in days.entries) {
            val segments = item.value.segments
            if (segments.isEmpty() || segments[segments.size - 1].end < time) {
                continue
            }
            val previous = queued[item.key]
            if (
                previous == null ||
                    previous.revision != revision ||
                    previous.segments != segments ||
                    previous.partialTrip != partialTrips.containsKey(item.key) ||
                    ((previous.missed.isNotEmpty() || previous.partialTrip) &&
                        previous.roads != roads.cacheRevision()) ||
                    previous.missed != item.value.missed
            ) {
                val selected: FlexibleStore.Queue =
                    FlexibleStore.Queue(
                        revision,
                        item.key,
                        segments,
                        item.value.missed,
                        roads.cacheRevision(),
                        problems.getOrDefault(item.key, mapOf()),
                        partialTrips.containsKey(item.key),
                    )
                FlexibleStore.remember(context, selected, requireNotNull(today))
                queued[item.key] = selected
            }
            // Preserve the current or next itinerary, and leave later days available for edits.
            return
        }
    }

    fun missedOn(reference: Instant, date: LocalDate): List<String> {
        refresh(reference)
        val day = days[date]
        return if (day == null) listOf() else day.missed
    }

    fun visitZone(locationId: String): ZoneId? {
        val entry = configuration.locations[locationId]
        if (entry != null) {
            for (member in entry.members(configuration.locations)) {
                val zone = roads.zone(member.concrete.center)
                if (zone != null) {
                    return zone
                }
            }
        }
        return null
    }

    fun partialTrip(day: LocalDate, visit: String): Boolean =
        partialTrips.getOrDefault(day, setOf()).contains(visit)

    fun needsRoads(now: Instant): Boolean {
        refresh(now)
        return roads.missing()
    }

    fun hasUnroutableRoads(): Boolean = roads.hasUnroutableRoads()

    companion object {
        private const val DAY: Long = 86_400_000L
        private const val LOOKAHEAD: Int = 8
        const val SEGMENT_PREFIX: String = "flex:"

        fun configuration(context: Context): Configuration {
            val locations = hashMapOf<String, LocationLibrary.Entry>()
            for (entry in LocationLibrary.entries(context)) {
                locations[entry.id] = entry
            }
            val homeId = FlexibleStore.home(context)
            val home = (if (homeId == null) null else locations[homeId])
            return Configuration(
                (if (FlexibleStore.isHome(home)) home else null),
                locations,
                FlexibleStore.visits(context),
                ScheduleStore.workdays(context),
            )
        }

        private fun started(queued: List<Segment>, now: Long): List<Segment> {
            val result = mutableListOf<Segment>()
            var active: String? = null
            for (segment in queued) {
                if (segment.start <= now) {
                    if (segment.waiting() && segment.end > now) {
                        result.add(segment.holdThrough(now))
                        break
                    }
                    result.add(segment)
                    active = (if (segment.end > now) segment.visitId else null)
                } else if ((segment.visitId == active)) {
                    result.add(
                        (if (segment.waiting()) segment.holdThrough(segment.start) else segment)
                    )
                } else {
                    break
                }
            }
            return result
        }

        private fun venue(match: SchedulePlan.Match, departure: Boolean): VisitPlanner.Venue {
            var target: MockTarget = match.slot.resolvedTarget
            if (departure && match.slot.scheduledDrive && target.route != null) {
                target = MockTarget(requireNotNull(target.route).destination, 0)
            }
            return VisitPlanner.Venue(match.displayedLocationId(), target, match.slot.entry.zone)
        }

        private fun stage(
            id: String,
            kind: VisitPlanner.Kind,
            venue: VisitPlanner.Venue,
            first: Long,
            last: Long,
            wait: Long,
        ): VisitPlanner.Stage =
            VisitPlanner.Stage(
                id,
                kind,
                listOf(VisitPlanner.Option(venue, VisitPlanner.Window(first, last), 0, wait)),
            )

        private fun append(
            date: LocalDate,
            stops: List<VisitPlanner.Stop>,
            output: MutableList<Segment>,
        ) {
            val totals = hashMapOf<String, Int>()
            val order = hashMapOf<String, Int>()
            for (stop in stops) {
                if (stop.stage.kind == VisitPlanner.Kind.VISIT)
                    totals.merge(stop.stage.id, 1, Int::plus)
            }
            for (i in 1 until stops.size) {
                val stop = stops[i]
                val previous = stops[i - 1]
                val visit = stop.stage.id
                var id: String = SEGMENT_PREFIX + date + ':' + visit + ':'
                val count = totals.getOrDefault(visit, 0)
                if (count > 1 && stop.stage.kind == VisitPlanner.Kind.VISIT) {
                    id += "stop-" + order.merge(visit, 1, Int::plus) + "-" + count + ":"
                }
                val road = stop.incoming?.route
                if (road != null) {
                    val point = road.first
                    val title = previous.venue.name() + " → " + stop.venue.name()
                    val target = MockTarget(Place(point.latitude, point.longitude, title), 0, road)
                    output.add(
                        Segment(
                            id + "drive-" + stop.stage.kind,
                            visit,
                            Kind.DRIVE,
                            stop.venue.id,
                            target,
                            previous.venue.zone,
                            previous.departure,
                            stop.arrival,
                        )
                    )
                }
                val kind =
                    when (stop.stage.kind) {
                        VisitPlanner.Kind.VISIT -> Kind.VISIT
                        VisitPlanner.Kind.HOME -> Kind.HOME
                        VisitPlanner.Kind.AFTER -> Kind.AFTER
                        else -> null
                    }
                if (kind != null) {
                    output.add(
                        Segment(
                            id + kind,
                            visit,
                            kind,
                            stop.venue.id,
                            stop.venue.target,
                            stop.venue.zone,
                            stop.arrival,
                            stop.stayEnd,
                        )
                    )
                    if (stop.stayEnd < stop.departure) {
                        var waiting: MockTarget = stop.venue.target
                        if (waiting.route != null) {
                            val end = waiting.route.last
                            waiting =
                                MockTarget(Place(end.latitude, end.longitude, stop.venue.name()), 0)
                        }
                        output.add(
                            Segment(
                                id + Kind.WAIT,
                                visit,
                                Kind.WAIT,
                                stop.venue.id,
                                waiting,
                                stop.venue.zone,
                                stop.stayEnd,
                                stop.departure,
                            )
                        )
                    }
                }
            }
        }

        fun segmentKind(id: String): Kind? {
            val split = id.lastIndexOf(':')
            if (split < 0) {
                return null
            }
            val phase = id.substring(split + 1)
            if (phase.startsWith("drive-")) {
                return Kind.DRIVE
            }
            if (phase.equals("home")) {
                return Kind.HOME
            }
            for (kind in Kind.entries) {
                if ((kind.name == phase)) {
                    return kind
                }
            }
            return null
        }

        fun stopNumber(id: String): String? {
            val start = id.indexOf(":stop-")
            if (start < 0) return null
            val end = id.indexOf(':', start + 6)
            return if (end < 0) null else id.substring(start + 6, end).replace('-', '/')
        }

        fun visitId(id: String): String? {
            val parts = id.split(":", limit = 4)
            return if (parts.size == 4) parts[2] else null
        }

        fun visitDate(id: String): LocalDate? {
            val parts = id.split(":", limit = 4)
            return if (parts.size == 4) LocalDate.parse(parts[1]) else null
        }
    }
}
