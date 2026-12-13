package io.github.eliotcougar.ambletwin

import io.github.eliotcougar.ambletwin.VisitPlanner.Kind
import io.github.eliotcougar.ambletwin.VisitPlanner.Option
import io.github.eliotcougar.ambletwin.VisitPlanner.Stage
import io.github.eliotcougar.ambletwin.VisitPlanner.Stop
import io.github.eliotcougar.ambletwin.VisitPlanner.Venue
import java.util.SplittableRandom

/**
 * Extend a feasible itinerary one leg at a time. Failed trials never replace the last complete
 * plan.
 */
object GroupTrips {
    data class Result(val stops: List<Stop>, val missingRoad: Boolean)

    fun extend(
        initial: List<Stop>,
        index: Int,
        members: List<Option>,
        count: Int,
        group: LocationLibrary.Group,
        history: List<String>,
        roads: FlexibleRoads,
        seed: Long,
        solve: (List<Stage>) -> List<Stop>,
    ): Result {
        if (members.size < 2) return Result(initial, false)
        var best: List<Stop> = initial
        var stages: MutableList<Stage> = ArrayList()
        for (stop in initial) stages.add(stop.stage)
        val first = stages[index]
        var finalPlace: Venue? = null
        if (index + 1 < stages.size) {
            val next = stages[index + 1]
            if (next.kind == Kind.HOME || next.kind == Kind.AFTER)
                finalPlace = next.options[0].venue
        }
        var deadline: Long = members[0].arrival.last
        for (i in index + 1 until stages.size) {
            val stage = stages[i]
            if (stage.kind != Kind.VISIT && stage.kind != Kind.FIXED) continue
            val latest = stage.options.maxOfOrNull { it.arrival.last } ?: deadline
            deadline = minOf(deadline, latest)
            break
        }
        val random = SplittableRandom(seed)
        var missing = false
        for (step in 1 until count) {
            if (Thread.currentThread().isInterrupted()) break
            val tail = index + step - 1
            val current = best[tail].venue
            val remaining = mutableListOf<Option>()
            var elapsed = 0L
            for (i in index until tail) {
                elapsed +=
                    stages[i].options[0].minimumStay +
                        requireNotNull(best[i + 1].incoming).duration()
            }
            val chosen = option(stages[tail].options, current)
            val reverseEnd = option(members, current)
            for (option in members) {
                val candidate = option.venue
                if (finalPlace != null && same(candidate, finalPlace)) continue
                if (visited(best, index, tail, candidate)) continue
                remaining.add(option)
            }
            rank(remaining, group, history, random)
            // Keep the drawn first member when possible. A one-way road may require the reverse
            // order.
            var added = false
            var requested = false
            for (pass in 0 until ((if (step == 1) 2 else 1))) {
                if (added) break

                if (
                    pass == 1 &&
                        (reverseEnd == null || (finalPlace != null && same(current, finalPlace)))
                )
                    break
                for (candidate in remaining) {
                    if (Thread.currentThread().isInterrupted()) return Result(best, missing)
                    val start = (if (pass == 0) chosen else option(first.options, candidate.venue))
                    val extra = (if (pass == 0) candidate else requireNotNull(reverseEnd))
                    if (
                        start == null ||
                            start.venue.departure().sameCoordinates(extra.venue.arrival())
                    )
                        continue
                    // Reject even a zero-drive-time impossibility without fetching any roads.
                    val earliest =
                        (if (step == 1) start.arrival.first
                        else stages[index].options[0].arrival.first)
                    if (earliest + elapsed + start.minimumStay + extra.minimumStay > deadline)
                        continue
                    // Only discover one unknown inter-member edge per step and preparation pass.
                    // Already cached alternatives are still usable offline, even with a failed
                    // download.
                    if (roads.pending(start.venue, extra.venue)) {
                        missing = true
                        if (!requested) {
                            roads.between(start.venue, extra.venue)
                            requested = true
                        }
                        continue
                    }
                    if (roads.between(start.venue, extra.venue) == null) {
                        missing = true
                        continue
                    }
                    val trial: MutableList<Stage> = ArrayList(stages)
                    val depart =
                        Option(
                            start.venue,
                            start.arrival,
                            start.minimumStay,
                            start.maximumStay,
                            false,
                        )
                    trial.set(tail, Stage(first.id, Kind.VISIT, listOf(depart)))
                    trial.add(tail + 1, Stage(first.id, Kind.VISIT, listOf(extra)))
                    val resolved = solve(trial)
                    if (resolved.isEmpty()) {
                        if (finalPlace != null && roads.pending(extra.venue, finalPlace))
                            missing = true
                        continue
                    }
                    stages = trial
                    best = resolved
                    added = true
                    break
                }
            }
            if (!added) break
        }
        return Result(best, missing && best.size < initial.size + count - 1)
    }

    // A weighted random permutation gives every alternative a stable place in the fallback order.
    private fun rank(
        candidates: MutableList<Option>,
        group: LocationLibrary.Group,
        history: List<String>,
        random: SplittableRandom,
    ) {
        val rank = HashMap<String, Double>()
        for (option in candidates) {
            val id = option.venue.id
            rank[id] = -Math.log1p(-random.nextDouble()) / group.weight(id)
        }
        val deferred = HashMap<String, Int>()
        for (i in history.indices.reversed()) {
            if (deferred.size >= group.avoid) break

            val id = history[i]
            if (rank.containsKey(id)) deferred.putIfAbsent(id, i + 1)
        }
        candidates.sortWith(
            compareBy<Option> { deferred.getOrDefault(it.venue.id, 0) }.thenBy { rank[it.venue.id] }
        )
    }

    private fun same(a: Venue, b: Venue): Boolean =
        (a.id == b.id) || a.arrival().sameCoordinates(b.arrival())

    private fun visited(stops: List<Stop>, first: Int, last: Int, venue: Venue): Boolean {
        for (i in first..last) {
            if (same(venue, stops[i].venue)) return true
        }
        return false
    }

    private fun option(options: List<Option>, venue: Venue): Option? {
        for (option in options) if ((option.venue.id == venue.id)) return option
        return null
    }
}
