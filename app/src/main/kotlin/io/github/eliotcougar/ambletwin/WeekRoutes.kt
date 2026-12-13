package io.github.eliotcougar.ambletwin

import java.time.Instant
import java.time.LocalDate

/** A read-only snapshot of the same local days and resolved choices shown in Schedule. */
data class WeekRoutes(
    val today: LocalDate,
    val all: Drives,
    val days: List<Drives>,
    val refreshAt: Instant,
    val missingRoads: Boolean,
) {
    data class Drives(val count: Int, val paths: List<RoadRoute>)

    private class Collector {
        private val occurrences: HashSet<String> = HashSet()
        private val paths: LinkedHashMap<String, RoadRoute> = LinkedHashMap()

        fun add(match: SchedulePlan.Match, route: RoadRoute) {
            occurrences.add(match.occurrenceId())
            paths.putIfAbsent(route.id, route)
        }

        fun result(): Drives {
            return Drives(occurrences.size, ArrayList(paths.values))
        }
    }

    fun forDate(date: LocalDate?): Drives? {
        if (date == null) return all
        val index = ((date.toEpochDay() - today.toEpochDay())).toInt()
        return if (index >= 0 && index < days.size) days[index] else null
    }

    companion object {
        const val ENABLED = "show_week_routes"
        const val DAYS: Int = 7

        fun collect(plan: SchedulePlan, now: Instant): WeekRoutes {
            val zone = plan.calendarZone(now)
            val today = now.atZone(zone).toLocalDate()
            val flexible = plan.flexible()
            if (flexible != null) flexible.prepareThrough(now, today.plusDays((DAYS + 1).toLong()))
            var refresh: Instant = today.plusDays(1).atStartOfDay(zone).toInstant()
            val boundary = plan.nextBoundaryAfter(now, plan.targetAt(now))
            if (boundary != null && boundary.isBefore(refresh)) refresh = boundary

            val week = Collector()
            val days = mutableListOf<Drives>()
            for (i in 0 until DAYS) {
                val day = Collector()
                for (moment in plan.localDayTimeline(today.plusDays((i).toLong()), now)) {
                    val match = moment.match
                    if (!match.inInterval || !moment.to.isAfter(now)) continue
                    val route = match.slot.resolvedTarget.route
                    if (route == null) continue
                    // A saved route can finish moving before its fixed interval ends.
                    var end: Instant = match.start.plusMillis(route.durationMillis)
                    if (moment.to.isBefore(end)) end = moment.to
                    if (!end.isAfter(now) || !end.isAfter(moment.from)) continue
                    if (end.isBefore(refresh)) refresh = end
                    day.add(match, route)
                    week.add(
                        match,
                        route,
                    ) // An overnight drive belongs to both dates but counts once.
                }
                days.add(day.result())
            }
            return WeekRoutes(
                today,
                week.result(),
                days,
                refresh,
                plan.drivePending || (flexible != null && flexible.needsRoads(now)),
            )
        }
    }
}
