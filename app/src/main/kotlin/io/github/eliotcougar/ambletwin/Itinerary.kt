package io.github.eliotcougar.ambletwin

import android.content.Context
import java.time.*

/** Only precomputed local times and display data cross the worker/UI boundary. */
data class Occurrence(val id: String, val day: LocalDate)

data class PlanRow(
    val title: String,
    val time: String = "",
    val details: String = "",
    val stop: Occurrence? = null,
    val drive: SchedulePlan.PairId? = null,
    val now: Boolean = false,
    val warning: Boolean = false,
)

data class PlanDay(val date: LocalDate, val rows: List<PlanRow>) {
    val conflict
        get() = rows.any { it.warning }
}

data class RuleRow(
    val minute: Int,
    val id: String,
    val label: String,
    val details: String,
    val flexible: Boolean = false,
    val drive: SchedulePlan.Drive? = null,
)

data class Itinerary(
    val plan: SchedulePlan,
    val today: LocalDate,
    val days: List<PlanDay>,
    val rules: List<RuleRow>,
    val visits: Map<String, Visit>,
    val fixed: Map<String, Fixed>,
    val pending: Boolean,
    val valid: Boolean,
)

fun Context.describe(problem: FlexibleSchedule.Problem): String =
    with(problem) {
        val arrival = ready + travel
        fun time(value: Long) = timeAt(Instant.ofEpochMilli(value), zone)
        val extra = (arrival - latest + 59999) / 60000
        when (reason) {
            FlexibleSchedule.Reason.DESTINATION -> getString(R.string.problem_destination)
            FlexibleSchedule.Reason.AFTER -> getString(R.string.problem_after)
            FlexibleSchedule.Reason.EMPTY_GROUP -> getString(R.string.flex_visit_empty)
            FlexibleSchedule.Reason.ZONE -> getString(R.string.problem_zone)
            FlexibleSchedule.Reason.EXPIRED -> getString(R.string.problem_expired)
            FlexibleSchedule.Reason.STAY -> getString(R.string.problem_stay)
            FlexibleSchedule.Reason.ROAD_PENDING -> getString(R.string.problem_pending)
            FlexibleSchedule.Reason.NO_ROAD -> getString(R.string.problem_unreachable)
            FlexibleSchedule.Reason.CONFLICT -> getString(R.string.problem_conflict)
            FlexibleSchedule.Reason.LATE ->
                if (travel > 0)
                    getString(
                        R.string.problem_late,
                        from,
                        time(ready),
                        (travel + 59999) / 60000,
                        time(arrival),
                        time(latest),
                        zone.id,
                        extra,
                    )
                else
                    getString(
                        R.string.problem_overlap,
                        from,
                        time(ready),
                        time(latest),
                        zone.id,
                        extra,
                    )
        }
    }

fun Context.visitSummary(visit: Visit): String =
    with(visit) {
        val arrival =
            clock(earliest) +
                if (latest == earliest) ""
                else " – " + clock(latest) + if (latest < earliest) " (+1)" else ""
        val stay = if (minimum == maximum) "$minimum min" else "$minimum–$maximum min"
        "$arrival · $stay · $chance%" +
            if (groupStops.chance > 0) " · Up to ${groupStops.limit} stops" else ""
    }

fun Context.itinerary(
    date: LocalDate?,
    count: Int,
    filter: Int,
    locations: Map<String, SavedPlace>,
): Itinerary {
    val now = Instant.now()
    val plan = ScheduleStore.loadPlan(this)
    val today = now.atZone(plan.calendarZone(now)).toLocalDate()
    val first = date ?: today
    val visits = FlexibleStore.visits(this).associateBy { it.id }
    val fixed = ScheduleStore.entries(this).associateBy { it.id }
    val flex = plan.flexible()
    val changes = plan.exceptions()
    val mask = ScheduleStore.workdays(this)
    fun name(id: String?) = locations[id]?.name() ?: getString(R.string.schedule_rule_missing)
    val days =
        if (count == 0) emptyList()
        else {
            flex?.prepareThrough(now, first.plusDays(count.toLong()))
            List(count) { offset ->
                val day = first.plusDays(offset.toLong())
                val rows = buildList {
                    for ((a, b) in plan.overlaps(day)) {
                        val body =
                            if (a.start == b.start) R.string.fixed_overlap_same
                            else R.string.fixed_overlap_body
                        add(
                            PlanRow(
                                b.slot.name(),
                                getString(R.string.fixed_overlap),
                                getString(body, a.slot.name()),
                                Occurrence(b.slot.entry.id, day),
                                warning = true,
                            )
                        )
                    }
                    for (moment in plan.localDayTimeline(day, now)) {
                        val match = moment.match
                        val slot = match.slot
                        val entry = slot.entry
                        val zone = entry.zone
                        val kind =
                            if (match.isFlexible()) FlexibleSchedule.segmentKind(entry.id) else null
                        val drive =
                            if (!match.isFlexible() && slot.scheduledDrive)
                                plan.drives().values.firstOrNull { it.route.entry.id == entry.id }
                            else null
                        val rule =
                            when {
                                match.isFlexible() ->
                                    FlexibleSchedule.visitId(entry.id)?.let {
                                        Occurrence(it, FlexibleSchedule.visitDate(entry.id) ?: day)
                                    }
                                slot.scheduledDrive -> null
                                else -> Occurrence(entry.id, match.start.atZone(zone).toLocalDate())
                            }
                        val target = slot.resolvedTarget
                        val label = target.center.title(this@itinerary)
                        val template =
                            when {
                                !match.inInterval -> R.string.schedule_timeline_wait
                                slot.scheduledDrive || kind == FlexibleSchedule.Kind.DRIVE ->
                                    R.string.schedule_timeline_drive
                                kind == FlexibleSchedule.Kind.HOME ->
                                    R.string.schedule_timeline_home
                                kind == FlexibleSchedule.Kind.WAIT ->
                                    R.string.schedule_timeline_wait
                                kind == FlexibleSchedule.Kind.AFTER ->
                                    R.string.schedule_timeline_after
                                kind == FlexibleSchedule.Kind.VISIT ->
                                    R.string.schedule_timeline_visit
                                else -> null
                            }
                        val title = template?.let { getString(it, label) } ?: label
                        fun at(t: Instant) = timeAt(t, zone, t.atZone(zone).toLocalDate() != day)
                        val extra = buildList {
                            add(zone.id)
                            if (slot.isGroup()) add(slot.name())
                            if (rule != null && changes.get(rule.day, rule.id) != null)
                                add(getString(R.string.date_changed))
                            if (kind == FlexibleSchedule.Kind.VISIT) {
                                FlexibleSchedule.stopNumber(entry.id)?.let { add("Stop $it") }
                                if (rule != null && flex?.partialTrip(rule.day, rule.id) == true)
                                    add(getString(R.string.group_trip_pending))
                            }
                        }
                        add(
                            PlanRow(
                                title,
                                "${at(moment.from)} – ${at(moment.to)}",
                                extra.joinToString(" · "),
                                rule,
                                drive?.id(),
                                now >= moment.from && now < moment.to,
                            )
                        )
                    }
                    for (id in flex?.missedOn(now, day).orEmpty()) {
                        val visit = changes.get(day, id)?.visit ?: visits[id] ?: continue
                        add(
                            PlanRow(
                                name(visit.location),
                                getString(R.string.visit_unplaced),
                                flex?.problem(day, id)?.let { describe(it) }
                                    ?: getString(R.string.problem_conflict),
                                Occurrence(id, day),
                                warning = true,
                            )
                        )
                    }
                    for (id in flex?.omittedOn(day).orEmpty()) {
                        val visit = visits[id] ?: continue
                        add(
                            PlanRow(
                                name(visit.location),
                                getString(R.string.date_omitted),
                                getString(R.string.date_omitted_hint, visit.chance),
                                Occurrence(id, day),
                            )
                        )
                    }
                    changes.edits
                        .filter { it.key.day == day && it.value.skipped() }
                        .forEach { (key, _) ->
                            add(
                                PlanRow(
                                    name(fixed[key.id]?.locationId ?: visits[key.id]?.location),
                                    getString(R.string.date_skipped),
                                    getString(R.string.date_skipped_hint),
                                    Occurrence(key.id, day),
                                )
                            )
                        }
                }
                PlanDay(day, rows)
            }
        }
    val rules =
        if (count != 0) emptyList()
        else
            buildList {
                    val adjacent = plan.adjacentPoints(now)
                    val outgoing =
                        plan.drives().values.filterNot { it.hasVariants() }.groupBy { it.id().from }
                    fun days(mask: Int) =
                        if (mask == 0) getString(R.string.schedule_no_days)
                        else daysText(ScheduleDays.specific(mask))
                    fun hours(start: Int, end: Int) =
                        clock(start) + " – " + clock(end) + if (end < start) " (+1)" else ""
                    for (stop in fixed.values) {
                        var remaining = stop.days.effectiveMask(mask) and filter
                        val visible = remaining
                        if (filter != ScheduleDays.ALL && remaining == 0) continue
                        fun row(end: Int, repeat: String) =
                            RuleRow(
                                stop.startMinute,
                                stop.id,
                                name(stop.locationId),
                                "${hours(stop.startMinute,end)} · ${stop.zone.id}\n$repeat",
                            )
                        for (drive in outgoing[stop.id].orEmpty()) {
                            val leaves = remaining and (adjacent[drive.id()]?.startDays ?: 0)
                            if (leaves != 0) {
                                add(row(drive.route.entry.startMinute, days(leaves)))
                                remaining = remaining and leaves.inv()
                            }
                        }
                        if (remaining != 0 || visible == 0)
                            add(
                                row(
                                    stop.endMinute,
                                    if (remaining == visible) daysText(stop.days)
                                    else days(remaining),
                                )
                            )
                    }
                    for (drive in plan.drives().values) {
                        val stop = drive.points.from.entry
                        val route = drive.route.entry
                        var on = adjacent[drive.id()]?.startDays ?: 0
                        if (
                            stop.endMinute < stop.startMinute &&
                                route.startMinute < stop.startMinute
                        )
                            on = ((on shl 1) and ScheduleDays.ALL) or (on shr 6)
                        if (filter != ScheduleDays.ALL && on and filter == 0) continue
                        val repeat =
                            if (on == 0) getString(R.string.schedule_drive_no_occurrences)
                            else days(on)
                        val duration =
                            if (drive.hasVariants())
                                getString(R.string.group_drive_earliest, drive.minutes)
                            else "${drive.minutes} min"
                        add(
                            RuleRow(
                                route.startMinute,
                                route.id,
                                drive.route.name(),
                                "${hours(route.startMinute,route.endMinute)} · $duration\n$repeat",
                                drive = drive,
                            )
                        )
                    }
                    for (visit in visits.values) {
                        if (
                            filter != ScheduleDays.ALL &&
                                visit.days.effectiveMask(mask) and filter == 0
                        )
                            continue
                        add(
                            RuleRow(
                                visit.earliest,
                                visit.id,
                                name(visit.location),
                                visitSummary(visit) + "\n" + daysText(visit.days),
                                true,
                            )
                        )
                    }
                }
                .sortedBy { it.minute }
    return Itinerary(
        plan,
        today,
        days,
        rules,
        visits,
        fixed,
        plan.drivePending ||
            plan.driveUnavailable ||
            flex?.needsRoads(now) == true ||
            flex?.hasUnroutableRoads() == true,
        !plan.isEmpty(),
    )
}

fun Context.started(plan: SchedulePlan, stop: Occurrence, now: Instant): Boolean {
    val (id, day) = stop
    val base =
        ScheduleStore.entries(this).firstOrNull { it.id == id }
            ?: return plan.flexible()?.started(day, id, now) == true
    val fixed = plan.exceptions().get(day, id)?.fixed ?: base
    if (SchedulePlan.boundary(day, fixed.startMinute, fixed.zone) <= now) return true
    val current = plan.targetAt(now) ?: return false
    if (
        !current.slot.scheduledDrive ||
            !current.inInterval ||
            (current.isFlexible() && !current.slot.entry.id.endsWith(":drive-FIXED"))
    )
        return false
    val next = plan.fixedNextStartAfter(now) ?: return false
    return next.slot.entry.id == id && next.start.atZone(fixed.zone).toLocalDate() == day
}

fun AppModel.changeDate(stop: Occurrence, change: DayChanges.Change?): Boolean {
    val plan = ScheduleStore.loadPlan(app)
    val now = Instant.now()
    val fixed = change?.fixed
    if (fixed != null && SchedulePlan.boundary(stop.day, fixed.startMinute, fixed.zone) <= now) {
        message = app.getString(R.string.future_stop)
        return false
    }
    if (app.started(plan, stop, now)) {
        message = app.getString(R.string.date_closed)
        return false
    }
    plan.flexible()?.freeze(stop.day, now)
    DayChanges.update(app, stop.day, stop.id, change)
    changed(scheduled)
    return true
}
