package io.github.eliotcougar.ambletwin

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object AdjacentStops {
    data class Focus(
        val rule: String?,
        val day: LocalDate?,
        val zone: ZoneId,
        val start: Int,
        val end: Int,
        val days: ScheduleDays,
    )

    data class Stop(
        val occurrence: String,
        val rule: String?,
        val day: LocalDate,
        val name: String,
        val zone: ZoneId,
        val from: Instant,
        val to: Instant,
        val inboundMillis: Long,
    )

    data class Neighbors(
        val date: LocalDate,
        val current: Stop?,
        val previous: Stop?,
        val next: Stop?,
        val trip: List<Stop> = emptyList(),
    )

    private fun sameVisit(one: Stop, other: Stop): Boolean =
        (one.occurrence == other.occurrence) ||
            (one.occurrence.startsWith(FlexibleSchedule.SEGMENT_PREFIX) &&
                one.rule != null &&
                (one.rule == other.rule) &&
                (one.day == other.day))

    fun calculate(plan: SchedulePlan, focus: Focus, now: Instant, workdays: Int): Neighbors {
        val referenceDate = focus.day ?: now.atZone(focus.zone).toLocalDate()
        val reference = referenceDate.atStartOfDay(focus.zone).toInstant()
        plan.flexible()?.prepareThrough(now, referenceDate.plusDays(16))
        val stops = mutableListOf<Stop>()
        var drive = 0L
        for (moment in
            plan.timeline(
                reference.minus(8, ChronoUnit.DAYS),
                reference.plus(16, ChronoUnit.DAYS),
                now,
            )) {
            val match = moment.match
            val transfer =
                (if (match.isFlexible())
                    FlexibleSchedule.segmentKind(match.slot.entry.id) == FlexibleSchedule.Kind.DRIVE
                else match.slot.scheduledDrive)
            if (transfer && match.inInterval) {
                drive += moment.to.toEpochMilli() - moment.from.toEpochMilli()
            }
            val stop = actualStop(moment, drive)
            if (stop != null) {
                stops.add(stop)
                drive = 0
            }
        }
        for (i in stops.indices) {
            val stop = stops[i]
            if (
                (focus.rule == stop.rule) &&
                    ((if (focus.day == null) stop.to.isAfter(now) else (focus.day == stop.day)))
            ) {
                var before: Int = i - 1
                var after: Int = i + 1
                while (before >= 0 && sameVisit(stop, stops[before])) {
                    before--
                }
                while (after < stops.size && sameVisit(stop, stops[after])) {
                    after++
                }
                val previous = (if (before < 0) null else stops[before])
                val next = (if (after == stops.size) null else stops[after])
                val trip: List<Stop> =
                    (if (
                        after > before + 2 &&
                            stop.occurrence.startsWith(FlexibleSchedule.SEGMENT_PREFIX)
                    )
                        ArrayList(stops.subList(before + 1, after))
                    else listOf())
                return Neighbors(
                    stop.day,
                    (if (trip.isEmpty()) stop else trip[0]),
                    previous,
                    next,
                    trip,
                )
            }
        }

        var expected: LocalDate = referenceDate
        if (focus.day == null) {
            val days = focus.days.effectiveMask(workdays)
            val length = Math.floorDiv(focus.end, 1440)
            for (step in 0..7) {
                val date = referenceDate.plusDays((step).toLong())
                val end =
                    SchedulePlan.boundary(
                        date.plusDays((length).toLong()),
                        Math.floorMod(focus.end, 1440),
                        focus.zone,
                    )
                if (((days and ScheduleDays.bit(date.dayOfWeek))) != 0 && end.isAfter(now)) {
                    expected = date
                    break
                }
            }
        }
        val intended = SchedulePlan.boundary(expected, focus.start, focus.zone)
        var previous: Stop? = null
        for (stop in stops) {
            if (focus.rule != stop.rule) {
                if (stop.from.isAfter(intended)) {
                    return Neighbors(expected, null, previous, stop)
                }
                previous = stop
            }
        }
        return Neighbors(expected, null, previous, null)
    }

    private fun actualStop(moment: SchedulePlan.Moment, drive: Long): Stop? {
        val match = moment.match
        val entry = match.slot.entry
        var rule: String? = entry.id
        var date: LocalDate = match.start.atZone(entry.zone).toLocalDate()
        if (match.isFlexible()) {
            val visit = FlexibleSchedule.visitId(entry.id) ?: return null
            val kind = FlexibleSchedule.segmentKind(entry.id)
            if (kind == FlexibleSchedule.Kind.VISIT) {
                if (!match.inInterval) {
                    return null
                }
                rule = visit
                date = FlexibleSchedule.visitDate(entry.id) ?: return null
            } else if (kind == FlexibleSchedule.Kind.HOME || kind == FlexibleSchedule.Kind.AFTER) {
                if (moment.from != match.start) {
                    return null
                }
                rule = null
            } else {
                return null
            }
        } else if (!match.inInterval || match.slot.scheduledDrive) {
            return null
        }
        return Stop(
            match.occurrenceId(),
            rule,
            date,
            match.slot.resolvedTarget.center.label,
            entry.zone,
            moment.from,
            moment.to,
            drive,
        )
    }
}
