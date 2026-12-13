package io.github.eliotcougar.ambletwin

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class FlexibleRoads : VisitPlanner.Roads {
    private data class Coord(val lat: Double, val lon: Double) {
        constructor(
            place: Place
        ) : this(
            (if (place.latitude == 0.0) 0.0 else place.latitude),
            (if (place.longitude == 0.0) 0.0 else place.longitude),
        ) {}

        fun place(): Place = Place(lat, lon, "")

        fun json(): JSONObject = JSONObject().put("lat", lat).put("lon", lon)

        companion object {
            fun read(item: JSONObject): Coord = Coord(item.getDouble("lat"), item.getDouble("lon"))
        }
    }

    private data class Edge(val origin: Coord, val destination: Coord) {
        constructor(origin: Place, destination: Place) : this(Coord(origin), Coord(destination)) {}
    }

    private val cacheRevision: Int

    fun cacheRevision(): Int = cacheRevision

    private val paths = linkedMapOf<Edge, RoadRoute?>()
    // A null path is a confirmed unavailable edge.
    private val zones = linkedMapOf<Coord, ZoneId>()
    private val needed = hashSetOf<Edge>()
    private var unroutable = false

    constructor(context: Context, fixed: SchedulePlan?) {
        val prefs = Place.preferences(context)
        val encoded = prefs.getString(PATHS, "[]").orEmpty()
        val encodedZones = prefs.getString(ZONES, "[]").orEmpty()
        cacheRevision = java.util.Objects.hash(encoded, encodedZones)
        val cached = snapshot
        if (cached != null && (cached.paths == encoded) && (cached.zones == encodedZones)) {
            paths.putAll(cached.routes)
            zones.putAll(cached.timeZones)
        } else {
            readCache(encoded, encodedZones)
            snapshot = Cached(encoded, encodedZones, LinkedHashMap(paths), LinkedHashMap(zones))
        }
        if (fixed == null) return
        for (drive in fixed.drives().values) {
            for (route in
                (if (drive.variants.isEmpty()) listOfNotNull(drive.route.resolvedTarget.route)
                else drive.variants)) {
                paths.put(Edge(route.origin, route.destination), route)
            }
        }
    }

    private data class Cached(
        val paths: String,
        val zones: String,
        val routes: Map<Edge, RoadRoute?>,
        val timeZones: Map<Coord, ZoneId>,
    )

    private fun readCache(encoded: String, encodedZones: String) {
        for (item in FlexibleStore.readArray(encoded, PATHS)) {
            try {
                val edge =
                    Edge(
                        Coord.read(item.getJSONObject("from")),
                        Coord.read(item.getJSONObject("to")),
                    )
                val path = item.optJSONObject("route")
                paths[edge] = (if (path == null) null else RoadRoute.fromJson(path))
            } catch (error: Exception) {
                if (error !is JSONException && error !is IllegalArgumentException) throw error

                AppLog.w(error, "Could not read a cached routine drive")
            }
        }
        for (item in FlexibleStore.readArray(encodedZones, ZONES)) {
            try {
                zones.put(Coord.read(item), ZoneId.of(item.getString("zone")))
            } catch (error: Exception) {
                if (error !is JSONException && error !is DateTimeException) throw error

                AppLog.w(error, "Could not read a routine time zone")
            }
        }
    }

    fun zone(place: Place): ZoneId? = zones[Coord(place)]

    override fun between(from: VisitPlanner.Venue, to: VisitPlanner.Venue): VisitPlanner.Transit? {
        val origin = from.departure()
        val destination = to.arrival()
        if (origin.sameCoordinates(destination)) {
            return AT_LOCATION
        }
        val edge = Edge(origin, destination)
        val path = paths[edge]
        if (path != null) {
            return VisitPlanner.Transit(path)
        }
        if (!paths.containsKey(edge)) {
            needed.add(edge)
        } else {
            unroutable = true
        }
        return null
    }

    fun include(path: RoadRoute) {
        paths.put(Edge(path.origin, path.destination), path)
    }

    fun request(from: Place, to: Place): RoadRoute? {
        val edge = Edge(from, to)
        if (!paths.containsKey(edge)) needed.add(edge)
        else if (paths[edge] == null) unroutable = true
        return paths[edge]
    }

    fun pending(from: VisitPlanner.Venue, to: VisitPlanner.Venue): Boolean =
        !from.departure().sameCoordinates(to.arrival()) &&
            !paths.containsKey(Edge(from.departure(), to.arrival()))

    fun missing(): Boolean = needed.isNotEmpty()

    fun hasUnroutableRoads(): Boolean = unroutable

    private fun save(context: Context) {
        val routes = JSONArray()
        for (item in paths.entries) {
            val edge = item.key
            val json =
                JSONObject().put("from", edge.origin.json()).put("to", edge.destination.json())
            if (item.value != null) {
                json.put("route", item.value?.toJson())
            }
            routes.put(json)
        }
        val timeZones = JSONArray()
        for (item in zones.entries) {
            timeZones.put(item.key.json().put("zone", item.value.getId()))
        }
        Place.preferences(context).edit {
            putString(PATHS, routes.toString())
            putString(ZONES, timeZones.toString())
        }
    }

    companion object {
        const val PATHS: String = "flexible_roads"
        const val ZONES: String = "flexible_zones"
        private val WORKER: ExecutorService = Executors.newSingleThreadExecutor()
        private val OBSERVERS = hashSetOf<Runnable>()
        private val AT_LOCATION: VisitPlanner.Transit = VisitPlanner.Transit(null)
        private var preparing = false
        private @Volatile var generation = 0
        private var refreshRequested = false
        private var failed = false
        private var attemptedRevision = 0
        private var attemptedDay: LocalDate? = null
        private var version = 0

        fun version(): Int = version

        private var completed = 0
        private var total = 0
        private @Volatile var snapshot: Cached? = null

        fun preparing(): Boolean = preparing

        fun failed(): Boolean = failed

        fun completed(): Int = completed

        fun total(): Int = total

        fun observe(observer: Runnable) {
            OBSERVERS.add(observer)
        }

        fun removeObserver(observer: Runnable) {
            OBSERVERS.remove(observer)
        }

        // Called on the main thread before installing a backup. Never let an old download
        // write its road cache over the replacement, even for an identical schedule.
        @Synchronized
        fun resetForImport() {
            generation++
            version++
            attemptedDay = null
            preparing = false
            refreshRequested = false
            failed = false
            completed = 0
            total = 0
            snapshot = null
        }

        fun prepare(caller: Context, retry: Boolean) {
            if (FlexibleStore.visits(caller).isEmpty() && !ScheduleStore.hasDrives(caller)) {
                return
            }
            val revision = FlexibleStore.revision(caller)
            val day = LocalDate.now(ZoneOffset.UTC)
            if (preparing) {
                refreshRequested =
                    refreshRequested || revision != attemptedRevision || day != attemptedDay
                return
            }
            if (!retry && revision == attemptedRevision && (day == attemptedDay)) {
                return
            }
            val context = caller.getApplicationContext()
            attemptedRevision = revision
            attemptedDay = day
            preparing = true
            val job = generation
            failed = false
            completed = 0
            total = 0
            notifyObservers()
            WORKER.execute({
                var error = false
                var changed = false
                try {
                    val roads = FlexibleRoads(context, null)
                    if (retry) {
                        changed = roads.paths.values.removeIf({ path -> path == null })
                    }
                    val configuration = FlexibleSchedule.configuration(context)
                    val venues = configuration.venues().toMutableList()
                    for (change in DayChanges.load(context).edits.values) {
                        val visit = change.visit
                        if (visit == null) continue
                        val location = configuration.locations[visit.location]
                        if (location != null)
                            venues.addAll(location.members(configuration.locations))
                        val after = configuration.locations[visit.afterLocation]
                        if (FlexibleStore.isHome(after)) venues.add(requireNotNull(after))
                    }
                    for (entry in venues) {
                        if (job != generation) return@execute
                        val place = entry.concrete.center
                        val key = Coord(place)
                        if (!roads.zones.containsKey(key)) {
                            val zone = TimeZoneLookup.forPlace(context.getAssets(), place)
                            if (zone != null) {
                                roads.zones[key] = ZoneId.of(zone)
                                changed = true
                            }
                        }
                    }
                    try {
                        var done = 0
                        // Newly reachable stops can expose additional legs. Never retry a failed
                        // network request here.
                        while (!error && job == generation) {
                            roads.needed.clear()
                            val fixed = ScheduleStore.prepareFixed(context, roads)
                            if (configuration.visits.isNotEmpty()) {
                                val schedule =
                                    FlexibleSchedule(context, configuration, fixed, roads, true)
                                schedule.refresh(Instant.now())
                            }
                            if (!roads.missing()) {
                                break
                            }
                            val count = done + roads.needed.size
                            postProgress(job, done, count)
                            for (edge in roads.needed) {
                                if (job != generation) return@execute
                                try {
                                    val path =
                                        RoadRouter.generate(
                                            edge.origin.place(),
                                            edge.destination.place(),
                                        )
                                    roads.paths[edge] = path
                                    changed = true
                                } catch (problem: Exception) {
                                    if (
                                        problem !is IOException &&
                                            problem !is JSONException &&
                                            problem !is IllegalArgumentException
                                    )
                                        throw problem

                                    AppLog.w(problem, "Could not prepare a routine drive")
                                    error = true
                                    break
                                }
                                postProgress(job, ++done, count)
                            }
                        }
                    } finally {
                        synchronized(FlexibleRoads::class.java) {
                            if (changed && job == generation) roads.save(context)
                        }
                    }
                } catch (problem: Exception) {
                    if (
                        problem !is IOException &&
                            problem !is JSONException &&
                            problem !is DateTimeException &&
                            problem !is InterruptedException
                    )
                        throw problem

                    AppLog.w(problem, "Could not prepare flexible visits")
                    error = true
                } finally {
                    val failure = error
                    val saved = changed
                    Handler(Looper.getMainLooper())
                        .post({
                            if (job != generation) return@post
                            version++
                            preparing = false
                            failed = failure
                            val refresh = refreshRequested
                            refreshRequested = false
                            if (
                                saved &&
                                    ScheduleStore.enabled(context) &&
                                    MockLocationService.isRunning()
                            ) {
                                MockLocationService.apply(context)
                            }
                            notifyObservers()
                            if (refresh) {
                                prepare(context, false)
                            }
                        })
                }
            })
        }

        private fun postProgress(job: Int, done: Int, count: Int) {
            Handler(Looper.getMainLooper())
                .post({
                    if (job != generation) return@post
                    completed = done
                    total = count
                    notifyObservers()
                })
        }

        private fun notifyObservers() {
            for (observer in ArrayList(OBSERVERS)) {
                observer.run()
            }
        }
    }
}
