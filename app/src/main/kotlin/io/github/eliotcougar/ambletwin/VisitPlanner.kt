package io.github.eliotcougar.ambletwin

import java.time.ZoneId
import java.util.SplittableRandom

object VisitPlanner {
    data class Window(val first: Long, val last: Long) {
        fun intersect(other: Window): Window {
            return Window(maxOf(first, other.first), minOf(last, other.last))
        }

        fun shift(millis: Long): Window = Window(first + millis, last + millis)

        fun exists(): Boolean = first <= last
    }

    data class Venue(val id: String, val target: MockTarget, val zone: ZoneId) {
        fun name(): String = target.center.label

        fun arrival(): Place = target.center

        fun departure(): Place = SchedulePlan.departurePoint(target)
    }

    data class Option(
        val venue: Venue,
        val arrival: Window,
        val minimumStay: Long,
        val maximumStay: Long,
        val canWait: Boolean,
    ) {
        constructor(
            venue: Venue,
            arrival: Window,
            minimumStay: Long,
            maximumStay: Long,
        ) : this(venue, arrival, minimumStay, maximumStay, false) {}

        fun maximumBeforeDeparture(horizon: Long): Long =
            (if (canWait) horizon - arrival.first else maximumStay)
    }

    enum class Kind {
        ORIGIN,
        VISIT,
        HOME,
        AFTER,
        FIXED,
    }

    data class Stage(val id: String, val kind: Kind, val options: List<Option>)

    data class Transit(val route: RoadRoute?) {
        fun duration(): Long = (if (route == null) 0 else route.durationMillis)
    }

    fun interface Roads {
        fun between(from: Venue, to: Venue): Transit?
    }

    data class Stop(
        val stage: Stage,
        val venue: Venue,
        val arrival: Long,
        val stayEnd: Long,
        val departure: Long,
        val incoming: Transit?,
    )

    fun interface Selector {
        fun choose(stage: Stage, eligible: List<Int>, random: SplittableRandom): Int
    }

    fun solve(stages: List<Stage>, roads: Roads, seed: Long, horizon: Long): List<Stop> {
        return solve(
            stages,
            roads,
            seed,
            horizon,
            { stage, choices, random -> choices[random.nextInt(choices.size)] },
        )
    }

    fun solve(
        stages: List<Stage>,
        roads: Roads,
        seed: Long,
        horizon: Long,
        selector: Selector,
    ): List<Stop> {
        val feasible = List(stages.size) { mutableListOf<List<Window>>() }
        val legs = List(stages.size) { mutableListOf<List<Transit?>>() }
        for (i in stages.indices.reversed()) {
            for (option in stages[i].options) {
                val windows = mutableListOf<Window>()
                val outgoing = mutableListOf<Transit?>()
                if (i == stages.size - 1) {
                    windows.add(
                        option.arrival.intersect(
                            Window(Long.MIN_VALUE, horizon - option.minimumStay)
                        )
                    )
                } else {
                    val following = stages[i + 1]
                    for (j in following.options.indices) {
                        val leg = roads.between(option.venue, following.options[j].venue)
                        outgoing.add(leg)
                        if (leg != null) {
                            for (next in feasible[i + 1][j]) {
                                windows.add(
                                    option.arrival.intersect(
                                        Window(
                                            next.first -
                                                leg.duration() -
                                                option.maximumBeforeDeparture(horizon),
                                            next.last - leg.duration() - option.minimumStay,
                                        )
                                    )
                                )
                            }
                        }
                    }
                }
                feasible[i].add(merge(windows))
                legs[i].add(outgoing)
            }
        }

        val random = SplittableRandom(seed)
        val result = mutableListOf<Stop>()
        var choice = choose(random, feasible[0], stages[0], selector)
        if (choice == null) {
            return result
        }
        var arrival: Long = choice.time
        var index: Int = choice.index
        var incoming: Transit? = null
        for (i in stages.indices) {
            val stage = stages[i]
            val option = stage.options[index]
            val dwell = Window(arrival + option.minimumStay, arrival + option.maximumStay)
            if (i == stages.size - 1) {
                val departure = draw(random, listOf(dwell.intersect(Window(arrival, horizon))))
                result.add(Stop(stage, option.venue, arrival, departure, departure, incoming))
            } else {
                val departures = mutableListOf<List<Window>>()
                val outgoing = legs[i][index]
                for (j in outgoing.indices) {
                    val leg = outgoing[j]
                    val times = mutableListOf<Window>()
                    if (leg != null) {
                        for (next in feasible[i + 1][j]) {
                            val allowed =
                                next
                                    .shift(-leg.duration())
                                    .intersect(
                                        (if (option.canWait) Window(dwell.first, horizon)
                                        else dwell)
                                    )
                            if (allowed.exists()) {
                                times.add(allowed)
                            }
                        }
                    }
                    departures.add(times)
                }
                choice = choose(random, departures, stages[i + 1], selector)
                if (choice == null) {
                    throw IllegalStateException("A feasible visit has no outgoing option")
                }
                val stayEnd =
                    (if (option.canWait)
                        draw(random, listOf(dwell.intersect(Window(arrival, choice.time))))
                    else choice.time)
                result.add(Stop(stage, option.venue, arrival, stayEnd, choice.time, incoming))
                index = choice.index
                incoming = requireNotNull(outgoing[index])
                arrival = choice.time + incoming.duration()
            }
        }
        return result
    }

    private data class Choice(val index: Int, val time: Long)

    private fun choose(
        random: SplittableRandom,
        options: List<List<Window>>,
        stage: Stage,
        selector: Selector,
    ): Choice? {
        val available = mutableListOf<Int>()
        for (i in options.indices) {
            if (!options[i].isEmpty()) {
                available.add(i)
            }
        }
        if (available.isEmpty()) {
            return null
        }
        val index = selector.choose(stage, available, random)
        return Choice(index, draw(random, options[index]))
    }

    private fun draw(random: SplittableRandom, windows: List<Window>): Long {
        var total = 0L
        for (window in windows) {
            total += window.last - window.first + 1
        }
        var offset: Long = random.nextLong(total)
        for (window in windows) {
            val size = window.last - window.first + 1
            if (offset < size) {
                return window.first + offset
            }
            offset -= size
        }
        throw IllegalStateException("No time in the feasible windows")
    }

    private fun merge(windows: MutableList<Window>): List<Window> {
        windows.sortBy(Window::first)
        val merged = mutableListOf<Window>()
        for (window in windows) {
            if (window.exists()) {
                val last = merged.size - 1
                if (last >= 0 && window.first <= merged[last].last + 1) {
                    val previous = merged[last]
                    merged.set(last, Window(previous.first, maxOf(previous.last, window.last)))
                } else {
                    merged.add(window)
                }
            }
        }
        return merged
    }
}
