package io.github.eliotcougar.ambletwin

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.NavigableMap
import java.util.PriorityQueue
import java.util.TreeMap

class SchedulePlan(
    slots: List<Slot>,
    private val workdays: Int,
    private val drives: Map<PairId, Drive> = emptyMap(),
    private val groupPicks: GroupPicks = GroupPicks(0, emptyMap()),
) {
    data class Entry(
        val id: String,
        val locationId: String,
        val startMinute: Int,
        val endMinute: Int,
        val zone: ZoneId,
        val days: ScheduleDays,
    ) {
        init {
            if (
                startMinute < 0 ||
                    startMinute >= MINUTES_PER_DAY ||
                    endMinute < 0 ||
                    endMinute >= MINUTES_PER_DAY ||
                    startMinute == endMinute
            ) {
                throw IllegalArgumentException("Invalid schedule interval")
            }
        }
    }

    data class Slot(
        val entry: Entry,
        val target: MockTarget?,
        val scheduledDrive: Boolean = false,
        val groupName: String? = null,
        val members: List<LocationLibrary.Entry> = emptyList(),
    ) {

        val resolvedTarget: MockTarget
            get() = requireNotNull(target) { "This Group has not been resolved" }

        fun isGroup(): Boolean = groupName != null

        fun name(): String = groupName ?: requireNotNull(target).center.label

        fun options(): List<MockTarget> =
            if (isGroup()) members.map { it.concrete } else listOf(resolvedTarget)

        fun resolved(chosen: MockTarget?): Slot = copy(target = chosen)
    }

    data class PairId(val from: String, val to: String)

    data class AdjacentPoints(val from: Slot, val to: Slot, val startDays: Int) {
        fun id(): PairId = PairId(from.entry.id, to.entry.id)
    }

    data class Drive(
        val points: AdjacentPoints,
        val route: Slot,
        val minutes: Int,
        val variants: List<RoadRoute> = emptyList(),
    ) {

        fun id(): PairId = points.id()

        fun hasVariants(): Boolean = variants.isNotEmpty()

        fun path(from: Place, to: Place): RoadRoute? {
            if (!hasVariants()) {
                val path = requireNotNull(route.resolvedTarget.route)
                return if (connects(path, from, to)) path else null
            }
            for (path in variants) {
                if (connects(path, from, to)) {
                    return path
                }
            }
            return null
        }
    }

    data class Upcoming(val slot: Slot, val start: Instant)

    data class Moment(val from: Instant, val to: Instant, val match: Match)

    data class Match(
        val slot: Slot,
        val start: Instant,
        val end: Instant,
        val inInterval: Boolean,
        val picks: List<GroupPicks.Pick> = emptyList(),
    ) {

        fun occurrenceId(): String {
            return slot.entry.id + "@" + start.toEpochMilli()
        }

        fun displayedLocationId(): String {
            return if (slot.isGroup()) picks[0].member.id else slot.entry.locationId
        }

        fun isFlexible(): Boolean = slot.entry.id.startsWith(FlexibleSchedule.SEGMENT_PREFIX)
    }

    private data class Interval(val start: Instant, val end: Instant) {
        fun exists(): Boolean {
            return start.isBefore(end)
        }
    }

    private val slots =
        slots.filter { slot ->
            slot.entry.days.effectiveMask(workdays) != 0 &&
                (!slot.isGroup() || slot.members.isNotEmpty() || groupPicks.hasLocks(slot.entry.id))
        }
    private var flexible: FlexibleSchedule? = null
    var drivePending = false
    var driveUnavailable = false
    var driveTooLong = false
    private var exceptions: DayChanges = DayChanges()
    private var library: Map<String, LocationLibrary.Entry> = mapOf()
    private val replacements = linkedMapOf<DayChanges.Key, Slot>()
    private val forecasts = linkedMapOf<GroupPicks.Key, GroupPicks.Pick>()

    fun exceptions(): DayChanges = exceptions

    fun configure(changes: DayChanges, locations: Map<String, LocationLibrary.Entry>) {
        exceptions = changes
        library = locations
        for (item in changes.edits.entries) {
            val entry = item.value.fixed
            if (entry == null) continue
            val location = library[entry.locationId]
            if (location == null) continue
            replacements[item.key] =
                (if (location.group == null) Slot(entry, location.concrete)
                else Slot(entry, null, false, location.name(), location.members(library)))
        }
        // Calculate in chronological order so lookups from previews and playback cannot reorder the
        // draws.
        val varied = locations.values.any({ e -> e.group != null && e.group.avoid > 0 })
        if (!varied || (slots.none(Slot::isGroup) && replacements.values.none(Slot::isGroup)))
            return
        val recent = HashMap<String, MutableList<String>>()
        val all = mutableListOf<Upcoming>()
        val today = LocalDate.now(ZoneOffset.UTC)
        for (base in slots) {
            for (day in
                generateSequence(today.minusDays(32)) { it.plusDays(1) }
                    .takeWhile { !it.isAfter(today.plusDays(48)) }) {
                val slot = slotOn(base, day)
                if (slot == null || !slot.isGroup()) continue
                val interval = intervalOn(slot.entry, day)
                if (interval.exists()) all.add(Upcoming(slot, interval.start))
            }
        }
        all.sortBy(Upcoming::start)
        for (stop in all) {
            val entry = stop.slot.entry
            val history = recent.getOrPut(entry.locationId) { mutableListOf() }
            val choice = draw(stop.slot, stop.start, history)
            if (choice != null) {
                forecasts[choice.key] = choice
                history.add(choice.member.id)
            }
        }
    }

    private fun slotOn(base: Slot, date: LocalDate): Slot? {
        if (((base.entry.days.effectiveMask(workdays) and ScheduleDays.bit(date.dayOfWeek))) == 0)
            return null
        if (exceptions.edits.isEmpty()) return base
        val key = DayChanges.Key(date, base.entry.id)
        return if (exceptions.edits.containsKey(key)) replacements[key] else base
    }

    // One ordered index serves playback, the day view and local editing previews.
    private val changes: NavigableMap<Instant, Match> = TreeMap()
    private val starts: NavigableMap<Instant, Upcoming> = TreeMap()
    private var indexedFrom: Instant? = null
    private var indexedUntil: Instant? = null
    private var cachedDay: LocalDate? = null
    private var cachedTimeline: List<Moment>? = null
    private var cachedReference: LocalDate? = null

    fun isEmpty(): Boolean {
        val flexible = this.flexible
        return slots.isEmpty() && (flexible == null || !flexible.usable(Instant.now()))
    }

    fun nextStartAfter(now: Instant): Upcoming? {
        val flexible = this.flexible
        return first(fixedNextStartAfter(now), flexible?.next(now))
    }

    fun fixedNextStartAfter(now: Instant): Upcoming? {
        val next = nextStopAfter(now)
        if (drives.isEmpty()) {
            return next
        }
        val current = stopAt(now)
        val drive = (if (current == null || !current.inInterval) null else driveFor(current))
        return if (drive != null && drive.start.isAfter(now)) Upcoming(drive.slot, drive.start)
        else next
    }

    private fun nextStopAfter(now: Instant): Upcoming? {
        index(now)
        val next = starts.higherEntry(now)
        return next?.value
    }

    private fun index(now: Instant) {
        if (indexedFrom != null && !now.isBefore(indexedFrom) && now.isBefore(indexedUntil)) {
            return
        }
        indexedFrom = now.minus(9, ChronoUnit.DAYS)
        indexedUntil = now.plus(25, ChronoUnit.DAYS)
        starts.clear()
        changes.clear()
        if (slots.isEmpty()) return
        val occurrences =
            fixedOccurrences(
                requireNotNull(indexedFrom).minus(SEARCH_DAYS.toLong(), ChronoUnit.DAYS),
                requireNotNull(indexedUntil).plus(SEARCH_DAYS.toLong(), ChronoUnit.DAYS),
            )
        // Stable insertion order breaks ties between rules with the same start.
        data class Event(val order: Int, val match: Match)
        val active =
            PriorityQueue(compareByDescending<Event> { it.match.start }.thenBy { it.order })
        val ends =
            PriorityQueue(
                compareBy<Event> { it.match.end }
                    .thenBy { it.match.start }
                    .thenByDescending { it.order }
            )
        var i = 0
        var held: Match? = null
        while (i < occurrences.size || ends.isNotEmpty()) {
            val start = occurrences.getOrNull(i)?.start
            val end = ends.peek()?.match?.end
            val time =
                when {
                    start == null -> requireNotNull(end)
                    end == null -> start
                    else -> minOf(start, end)
                }
            while (ends.peek()?.match?.end == time) {
                val ended = ends.remove().match
                held = ended.copy(inInterval = false)
            }
            while (i < occurrences.size && occurrences[i].start == time) {
                val match = occurrences[i]
                val event = Event(i++, match)
                active.add(event)
                ends.add(event)
                val slot = match.slot
                starts.putIfAbsent(
                    time,
                    Upcoming((if (slot.isGroup()) slot.resolved(null) else slot), time),
                )
            }
            while (active.peek()?.match?.end?.isAfter(time) == false) {
                active.remove()
            }
            changes[time] = active.peek()?.match ?: requireNotNull(held)
        }
    }

    fun nextBoundaryAfter(now: Instant, current: Match?): Instant? {
        val flexible = this.flexible
        val upcoming = nextStartAfter(now)
        var start: Instant? = upcoming?.start
        if (
            current != null && current.inInterval && (start == null || current.end.isBefore(start))
        ) {
            start = current.end
        }
        if (flexible != null) {
            val refresh = flexible.refreshAt()
            if (start == null || refresh.isBefore(start)) {
                start = refresh
            }
        }
        return start
    }

    fun targetAt(now: Instant): Match? {
        val flexible = this.flexible
        val fixedMatch = fixedTargetAt(now)
        return if (flexible == null || (fixedMatch != null && fixedMatch.inInterval)) fixedMatch
        else flexible.targetAt(now, fixedMatch)
    }

    fun timeline(from: Instant, to: Instant, reference: Instant): List<Moment> {
        val flexible = this.flexible
        flexible?.refresh(reference)
        val moments = mutableListOf<Moment>()
        var cursor: Instant = from
        while (cursor.isBefore(to)) {
            if (Thread.currentThread().isInterrupted()) break
            val fixed = fixedTargetAt(cursor)
            val match =
                (if (flexible == null || (fixed != null && fixed.inInterval)) fixed
                else flexible.preparedTargetAt(cursor, fixed))
            val upcoming = first(fixedNextStartAfter(cursor), (flexible?.nextPrepared(cursor)))
            var end: Instant =
                (if (upcoming == null || upcoming.start.isAfter(to)) to else upcoming.start)
            if (match != null && match.inInterval && match.end.isBefore(end)) {
                end = match.end
            }
            if (match != null) {
                val prior = (if (moments.isEmpty()) null else moments[moments.size - 1])
                if (
                    prior != null &&
                        (prior.to == cursor) &&
                        prior.match.inInterval == match.inInterval &&
                        prior.match.occurrenceId().equals(match.occurrenceId())
                ) {
                    moments.set(moments.size - 1, Moment(prior.from, end, prior.match))
                } else {
                    moments.add(Moment(cursor, end, match))
                }
            }
            cursor = end
        }
        return moments
    }

    fun calendarZone(reference: Instant): ZoneId {
        val current = targetAt(reference)
        if (current != null) {
            return current.slot.entry.zone
        }
        val upcoming = nextStartAfter(reference)
        return if (upcoming == null) ZoneId.systemDefault() else upcoming.slot.entry.zone
    }

    fun localDayTimeline(day: LocalDate, reference: Instant): List<Moment> {
        val flexible = this.flexible
        val referenceDay = flexible?.referenceDay(reference) ?: day
        if ((day == cachedDay) && (referenceDay == cachedReference)) {
            return requireNotNull(cachedTimeline)
        }
        val following = day.plusDays(1)
        // Include the whole local date in every zone, then trim each row to its own local day.
        val earliest = day.atStartOfDay().toInstant(ZoneOffset.MAX)
        val latest = following.atStartOfDay().toInstant(ZoneOffset.MIN)
        val moments = mutableListOf<Moment>()
        for (moment in timeline(earliest, latest, reference)) {
            val zone = moment.match.slot.entry.zone
            val start = day.atStartOfDay(zone).toInstant()
            val end = following.atStartOfDay(zone).toInstant()
            val from = (if (moment.from.isAfter(start)) moment.from else start)
            val to = (if (moment.to.isBefore(end)) moment.to else end)
            if (from.isBefore(to)) {
                moments.add(Moment(from, to, moment.match))
            }
        }
        cachedDay = day
        cachedReference = referenceDay
        cachedTimeline = Collections.unmodifiableList(moments)
        return requireNotNull(cachedTimeline)
    }

    fun fixedTargetAt(now: Instant): Match? {
        val stop = stopAt(now) ?: return null
        val drive = driveFor(stop)
        if (drive == null) {
            return stop
        }
        if (now.isBefore(drive.start)) {
            return Match(stop.slot, stop.start, drive.start, true, stop.picks)
        }
        return drive
    }

    fun fixedOccurrences(from: Instant, to: Instant): List<Match> {
        val occurrences = mutableListOf<Match>()
        for (base in slots) {
            val zone = base.entry.zone
            val margin = (if (replacements.isEmpty()) 0 else 2)
            val first = from.atZone(zone).toLocalDate().minusDays(1L + margin)
            val last = to.atZone(zone).toLocalDate().plusDays(margin.toLong())
            for (date in
                generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }) {
                val slot = slotOn(base, date)
                if (slot == null) continue
                val interval = intervalOn(slot.entry, date)
                if (
                    interval.exists() && interval.end.isAfter(from) && interval.start.isBefore(to)
                ) {
                    val pick = pick(slot, interval.start)
                    if (!slot.isGroup() || pick != null) {
                        occurrences.add(match(slot, interval, pick, true))
                    }
                }
            }
        }
        occurrences.sortBy(Match::start)
        return occurrences
    }

    data class Overlap(val first: Match, val second: Match)

    fun overlaps(day: LocalDate): List<Overlap> {
        val overlaps = ArrayList<Overlap>()
        var latestEnd: Match? = null
        for (match in
            fixedOccurrences(
                day.atStartOfDay().toInstant(ZoneOffset.MAX),
                day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.MIN),
            )) {
            if (
                latestEnd != null &&
                    latestEnd.end.isAfter(match.start) &&
                    match.start.atZone(match.slot.entry.zone).toLocalDate().equals(day)
            ) {
                overlaps.add(Overlap(latestEnd, match))
            }
            if (latestEnd == null || match.end.isAfter(latestEnd.end)) latestEnd = match
        }
        return overlaps
    }

    fun attachFlexible(schedule: FlexibleSchedule) {
        flexible = schedule
    }

    fun flexible(): FlexibleSchedule? = flexible

    private fun driveFor(stop: Match): Match? {
        if (drives.isEmpty() || !driveStop(stop.slot)) {
            return null
        }
        val next = nextStopAfter(stop.start)
        if (next == null || next.start.isBefore(stop.end)) {
            return null
        }
        val drive = drives.get(PairId(stop.slot.entry.id, next.slot.entry.id)) ?: return null
        if (drive.hasVariants()) {
            val destinationPick = pick(next.slot, next.start)
            val to =
                (if (destinationPick == null) next.slot.target else destinationPick.member.target)
                    ?: return null
            val from = stop.slot.resolvedTarget
            val path = drive.path(departurePoint(from), to.center)
            if (path == null) {
                // Identical anchors or a member added since the routes were generated.
                return null
            }
            val minutes = travelMinutes(stop.slot.entry, path, from.route)
            val departure = stop.end.minus(minutes.toLong(), ChronoUnit.MINUTES)
            val ready =
                (if (from.route == null) stop.start
                else stop.start.plusMillis(from.route.durationMillis))
            if (minutes == 0 || !departure.isAfter(stop.start) || departure.isBefore(ready)) {
                return null
            }
            val first = path.first
            val label = from.center.label + " → " + to.center.label
            val target = MockTarget(Place(first.latitude, first.longitude, label), 0, path)
            val picks: MutableList<GroupPicks.Pick> = ArrayList(stop.picks)
            if (destinationPick != null) {
                picks.add(destinationPick)
            }
            val row = drive.route.entry
            val anchor = stop.slot.entry
            val adjusted =
                Entry(
                    row.id,
                    row.locationId,
                    departureMinute(anchor, minutes),
                    anchor.endMinute,
                    anchor.zone,
                    anchor.days,
                )
            return Match(Slot(adjusted, target, true), departure, stop.end, stop.inInterval, picks)
        }
        // Never play an obsolete edge while the new endpoints are being prepared.
        if (
            next.slot.target == null ||
                drive.path(departurePoint(stop.slot.resolvedTarget), next.slot.target.center) ==
                    null
        )
            return null
        val departure = stop.end.minus(drive.minutes.toLong(), ChronoUnit.MINUTES)
        return if (departure.isAfter(stop.start))
            Match(drive.route, departure, stop.end, stop.inInterval)
        else null
    }

    fun groupPicks(): GroupPicks = groupPicks

    fun settledPicks(day: LocalDate, now: Instant): List<GroupPicks.Pick> {
        val picks = ArrayList<GroupPicks.Pick>()
        val earliest = day.atStartOfDay().toInstant(ZoneOffset.MAX)
        val latest = day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.MIN)
        for (match in fixedOccurrences(earliest, latest)) {
            if (match.start.isAfter(now)) break
            if (match.start.atZone(match.slot.entry.zone).toLocalDate().equals(day)) {
                picks.addAll(match.picks)
            }
        }
        // The destination of a drive is settled even when its own interval has not yet begun.
        val active = targetAt(now)
        if (active != null) {
            picks.addAll(active.picks)
            if (
                active.isFlexible() &&
                    active.inInterval &&
                    active.slot.entry.id.endsWith(":drive-FIXED")
            ) {
                val destination = fixedTargetAt(active.end)
                if (destination != null) picks.addAll(destination.picks)
            }
        }
        return picks
    }

    private fun pick(slot: Slot, start: Instant): GroupPicks.Pick? {
        if (!slot.isGroup()) return null
        val forecast = forecasts.get(GroupPicks.Key(slot.entry.id, start.toEpochMilli()))
        return if (forecast == null) draw(slot, start, listOf()) else forecast
    }

    private fun draw(slot: Slot, start: Instant, history: List<String>): GroupPicks.Pick? {
        val group = library[slot.entry.locationId]
        val date = start.atZone(slot.entry.zone).toLocalDate()
        val salt =
            (if (start.toEpochMilli() <= exceptions.cutoff(date)) 0 else exceptions.salt(date))
        return groupPicks.pick(slot.entry.id, start, slot.members, group?.group, history, salt)
    }

    fun drives(): Map<PairId, Drive> {
        return Collections.unmodifiableMap(drives)
    }

    fun adjacentPoints(now: Instant): Map<PairId, AdjacentPoints> {
        val pairs = linkedMapOf<PairId, AdjacentPoints>()
        val earliest = now.minus(1, ChronoUnit.DAYS)
        val horizon = now.plus(SEARCH_DAYS.toLong(), ChronoUnit.DAYS)
        val latest = horizon.plus(SEARCH_DAYS.toLong(), ChronoUnit.DAYS)
        val starts = mutableListOf<Upcoming>()
        for (slot in slots) {
            val entry = slot.entry
            val days = entry.days.effectiveMask(workdays)
            val first = earliest.atZone(entry.zone).toLocalDate()
            val last = latest.atZone(entry.zone).toLocalDate()
            for (day in
                generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }) {
                if (((days and ScheduleDays.bit(day.dayOfWeek))) != 0) {
                    val interval = intervalOn(entry, day)
                    if (
                        interval.exists() &&
                            !interval.start.isBefore(earliest) &&
                            (!slot.isGroup() || pick(slot, interval.start) != null)
                    ) {
                        starts.add(Upcoming(slot, interval.start))
                    }
                }
            }
        }
        // Keep the same first slot for simultaneous starts as the playback plan.
        starts.sortBy(Upcoming::start)
        var from: Upcoming? = null
        for (to in starts) {
            if (from != null && (from.start == to.start)) {
                continue
            }
            if (
                from != null &&
                    from.start.isBefore(horizon) &&
                    driveStop(from.slot) &&
                    driveStop(to.slot) &&
                    hasDistinctAnchors(from.slot, to.slot)
            ) {
                val entry = from.slot.entry
                val day = from.start.atZone(entry.zone).toLocalDate()
                if (!to.start.isBefore(intervalOn(entry, day).end)) {
                    val id = PairId(entry.id, to.slot.entry.id)
                    val days = ScheduleDays.bit(day.dayOfWeek)
                    val seen = pairs[id]
                    pairs[id] =
                        AdjacentPoints(
                            from.slot,
                            to.slot,
                            (if (seen == null) days else (days or seen.startDays)),
                        )
                }
            }
            from = to
        }
        return pairs
    }

    private fun stopAt(now: Instant): Match? {
        index(now)
        val change = changes.floorEntry(now)
        return change?.value
    }

    companion object {
        private const val MINUTES_PER_DAY: Int = 24 * 60
        // Include an extra week in case a local clock change skips a weekly occurrence.
        private const val SEARCH_DAYS: Int = 14

        private fun first(fixed: Upcoming?, flex: Upcoming?): Upcoming? =
            if (flex != null && (fixed == null || flex.start.isBefore(fixed.start))) flex else fixed

        fun isPoint(slot: Slot): Boolean =
            !slot.isGroup() && slot.resolvedTarget.route == null && !slot.resolvedTarget.isRadius()

        fun driveStop(slot: Slot): Boolean = slot.isGroup() || slot.resolvedTarget.route == null

        fun departurePoint(from: MockTarget): Place =
            if (from.route == null) from.center else from.route.last

        fun connects(route: RoadRoute, from: Place, to: Place): Boolean =
            route.origin.sameCoordinates(from) && route.destination.sameCoordinates(to)

        private fun hasDistinctAnchors(from: Slot, to: Slot): Boolean {
            val destinations = to.options()
            for (origin in from.options()) {
                for (destination in destinations) {
                    if (!departurePoint(origin).sameCoordinates(destination.center)) {
                        return true
                    }
                }
            }
            return false
        }

        fun travelMinutes(stop: Entry, route: RoadRoute): Int = travelMinutes(stop, route, null)

        fun travelMinutes(stop: Entry, route: RoadRoute, preceding: RoadRoute?): Int {
            val duration = route.durationMillis
            val minutes = 1 + (duration - 1) / 60_000
            val length = Math.floorMod(stop.endMinute - stop.startMinute, MINUTES_PER_DAY)
            val available = (if (minutes < length) length - (minutes).toInt() else 0)
            return if (
                available > 0 &&
                    (preceding == null || preceding.durationMillis <= available * 60_000L)
            )
                (minutes).toInt()
            else 0
        }

        fun departureMinute(from: Entry, travelMinutes: Int): Int =
            Math.floorMod(from.endMinute - travelMinutes, MINUTES_PER_DAY)

        private fun match(
            slot: Slot,
            interval: Interval,
            choice: GroupPicks.Pick?,
            active: Boolean,
        ): Match {
            val resolved = choice?.let { slot.resolved(it.member.target) } ?: slot
            val picks = listOfNotNull(choice)
            return Match(resolved, interval.start, interval.end, active, picks)
        }

        private fun intervalOn(entry: Entry, day: LocalDate): Interval {
            val endDay = (if (entry.endMinute < entry.startMinute) day.plusDays(1) else day)
            return Interval(
                boundary(day, entry.startMinute, entry.zone),
                boundary(endDay, entry.endMinute, entry.zone),
            )
        }

        fun boundary(date: LocalDate, minute: Int, zone: ZoneId): Instant {
            val localTime = date.atTime(minute / 60, minute % 60)
            val transition = zone.getRules().getTransition(localTime)
            if (transition != null && transition.isGap()) {
                // A time skipped by daylight saving runs at the first valid instant after the gap.
                return transition.getInstant()
            }
            // At an overlap, use the earlier occurrence so the interval runs once.
            return localTime.atZone(zone).toInstant()
        }
    }
}
