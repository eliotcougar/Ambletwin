package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.security.SecureRandom
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Objects
import java.util.SplittableRandom
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object FlexibleStore {
    const val VISITS: String = "flexible_visits"
    const val HOME: String = "flexible_home"
    const val SEED: String = "flexible_seed"
    const val QUEUE: String = "flexible_queue"
    private const val ITINERARY_FORMAT: Int = 3
    const val MAX_STAY_MINUTES: Int = 24 * 60

    data class GroupStops(val chance: Int, val limit: Int) {
        init {
            if (chance < 0 || chance > 100 || limit < 2)
                throw IllegalArgumentException("Invalid Group stop settings")
        }

        fun count(members: Int, seed: Long): Int {
            if (chance == 0 || members < 2) return 1
            val random = SplittableRandom(seed)
            var count = 1
            while (count < minOf(members, limit) && random.nextInt(100) < chance) count++
            return count
        }

        companion object {
            val SINGLE: GroupStops = GroupStops(0, 2)
        }
    }

    data class Visit
    @JvmOverloads
    constructor(
        val id: String,
        val location: String,
        val earliest: Int,
        val latest: Int,
        val minimum: Int,
        val maximum: Int,
        val days: ScheduleDays,
        val returnHome: Boolean,
        val savedAt: Long,
        val afterLocation: String? = null,
        val chance: Int = 100,
        val priority: Int = 1,
        val groupStops: GroupStops = GroupStops.SINGLE,
    ) {
        init {
            if (
                chance < 0 ||
                    chance > 100 ||
                    priority < 0 ||
                    priority > 2 ||
                    earliest < 0 ||
                    latest < 0 ||
                    earliest >= 1440 ||
                    latest >= 1440 ||
                    minimum < 1 ||
                    maximum < minimum ||
                    maximum > MAX_STAY_MINUTES ||
                    (returnHome && afterLocation != null)
            ) {
                throw IllegalArgumentException("Invalid flexible visit")
            }
        }

        fun leavesImmediately(): Boolean = returnHome || afterLocation != null
    }

    fun present(context: Context): Boolean = Place.preferences(context).contains(VISITS)

    fun home(context: Context): String? = Place.preferences(context).getString(HOME, null)

    fun isHome(entry: LocationLibrary.Entry?): Boolean =
        entry != null && entry.target != null && entry.target.route == null

    fun setHome(context: Context, home: String) {
        Place.preferences(context).edit { putString(HOME, home) }
    }

    fun replaceReferences(
        context: Context,
        editor: SharedPreferences.Editor,
        removed: Set<String>,
        replacement: String?,
    ) {
        if (removed.contains(home(context))) editor.putString(HOME, replacement)
        val visits = visits(context)
        val result = mutableListOf<Visit>()
        for (visit in visits) {
            val destination = removed.contains(visit.location)
            val after = removed.contains(visit.afterLocation)
            if (!destination && !after) {
                result.add(visit)
            } else if (replacement != null) {
                result.add(
                    Visit(
                        visit.id,
                        (if (destination) replacement else visit.location),
                        visit.earliest,
                        visit.latest,
                        visit.minimum,
                        visit.maximum,
                        visit.days,
                        visit.returnHome,
                        System.currentTimeMillis(),
                        (if (after) replacement else visit.afterLocation),
                        visit.chance,
                        visit.priority,
                        visit.groupStops,
                    )
                )
            }
        }
        if (visits != result) writeVisits(editor, result)
    }

    fun save(context: Context, visit: Visit, home: String) {
        val visits = linkedMapOf<String, Visit>()
        for (existing in visits(context)) {
            visits[existing.id] = existing
        }
        visits[visit.id] = visit
        Place.preferences(context).edit {
            putString(HOME, home)
            writeVisits(this, visits.values)
        }
    }

    fun delete(context: Context, id: String) {
        val visits = visits(context)
        visits.removeAll { it.id == id }
        Place.preferences(context).edit {
            writeVisits(this, visits)
            DayChanges.removeRule(context, this, id)
        }
    }

    private fun writeVisits(editor: SharedPreferences.Editor, visits: Iterable<Visit>) {
        val array = JSONArray()
        try {
            for (visit in visits) {
                array.put(encode(visit))
            }
        } catch (error: JSONException) {
            throw IllegalStateException("Could not save flexible visits", error)
        }
        editor.putString(VISITS, array.toString())
    }

    fun encode(visit: Visit): JSONObject =
        JSONObject()
            .put("id", visit.id)
            .put("location", visit.location)
            .put("earliest", visit.earliest)
            .put("latest", visit.latest)
            .put("minimum", visit.minimum)
            .put("maximum", visit.maximum)
            .put("daysKind", visit.days.kind.name)
            .put("days", visit.days.mask)
            .put("returnHome", visit.returnHome)
            .put("savedAt", visit.savedAt)
            .put("chance", visit.chance)
            .put("priority", visit.priority)
            .put("after", visit.afterLocation)
            .put("continueChance", visit.groupStops.chance)
            .put("stopLimit", visit.groupStops.limit)

    fun decode(item: JSONObject): Visit {
        val days =
            ScheduleDays(ScheduleDays.Kind.valueOf(item.getString("daysKind")), item.getInt("days"))
        return Visit(
            item.getString("id"),
            item.getString("location"),
            item.getInt("earliest"),
            item.getInt("latest"),
            item.getInt("minimum"),
            item.getInt("maximum"),
            days,
            item.getBoolean("returnHome"),
            item.getLong("savedAt"),
            item.optString("after").takeUnless { item.isNull("after") },
            item.optInt("chance", 100),
            item.optInt("priority", 1),
            GroupStops(item.optInt("continueChance", 0), item.optInt("stopLimit", 2)),
        )
    }

    fun visits(context: Context): MutableList<Visit> {
        val visits = mutableListOf<Visit>()
        for (item in loadArray(context, VISITS)) {
            try {
                visits.add(decode(item))
            } catch (error: Exception) {
                if (error !is JSONException && error !is IllegalArgumentException) throw error

                AppLog.w(error, "Could not read a flexible visit")
            }
        }
        return visits
    }

    @Synchronized
    fun seed(context: Context): Long {
        val prefs = Place.preferences(context)
        if (!prefs.contains(SEED)) {
            prefs.edit { putLong(SEED, SecureRandom().nextLong()) }
        }
        return prefs.getLong(SEED, 0L)
    }

    fun revision(context: Context): Int {
        val prefs = Place.preferences(context)
        val used = hashSetOf<String>()
        home(context)?.let(used::add)
        for (visit in visits(context)) {
            used.add(visit.location)
            visit.afterLocation?.let(used::add)
        }
        for (interval in ScheduleStore.entries(context)) {
            used.add(interval.locationId)
        }
        DayChanges.load(context).references(used)
        for (drive in loadArray(context, "schedule_drives")) {
            used.add(drive.optString("route"))
        }
        val library = LocationLibrary.entries(context)
        for (entry in library) {
            if (used.contains(entry.id) && entry.group != null) {
                used.addAll(entry.group.ids)
            }
        }
        var places = 0
        for (entry in library) {
            if (used.contains(entry.id)) {
                val target = entry.target
                places +=
                    (if (target == null) Objects.hash(entry.id, entry.group)
                    else
                        Objects.hash(
                            entry.id,
                            target.center,
                            target.radiusMeters,
                            target.route?.id,
                        ))
            }
        }
        return Objects.hash(
            ITINERARY_FORMAT,
            prefs.getString(VISITS, ""),
            prefs.getString(HOME, ""),
            places,
            prefs.getString("schedule_intervals", ""),
            prefs.getString(DayChanges.KEY, ""),
            prefs.getString("schedule_drives", ""),
            ScheduleStore.workdays(context),
        )
    }

    data class Queue(
        val revision: Int,
        val day: LocalDate,
        val segments: List<FlexibleSchedule.Segment>,
        val missed: List<String>,
        val roads: Int,
        val issues: Map<String, FlexibleSchedule.Problem>,
        val partialTrip: Boolean = false,
    ) {

        fun start(): Long = segments[0].start

        fun end(): Long = segments[segments.size - 1].end
    }

    fun queued(context: Context): MutableMap<LocalDate, Queue> {
        val result = linkedMapOf<LocalDate, Queue>()
        for (item in loadArray(context, QUEUE)) {
            try {
                val date = LocalDate.parse(item.getString("day"))
                val list = item.getJSONArray("segments")
                val segments = mutableListOf<FlexibleSchedule.Segment>()
                for (i in 0 until list.length()) {
                    val leg = list.getJSONObject(i)
                    segments.add(
                        FlexibleSchedule.Segment(
                            leg.getString("id"),
                            leg.getString("visit"),
                            FlexibleSchedule.Kind.valueOf(leg.getString("kind")),
                            leg.getString("location"),
                            LocationLibrary.readTarget(leg.getJSONObject("target")),
                            ZoneId.of(leg.getString("zone")),
                            leg.getLong("start"),
                            leg.getLong("end"),
                        )
                    )
                }
                if (segments.isNotEmpty()) {
                    val missed = mutableListOf<String>()
                    val failures = item.optJSONArray("missed")
                    if (failures != null)
                        for (i in 0 until failures.length()) {
                            missed.add(failures.getString(i))
                        }
                    val issues = linkedMapOf<String, FlexibleSchedule.Problem>()
                    val details = item.optJSONArray("issues")
                    if (details != null)
                        for (i in 0 until details.length()) {
                            val detail = details.getJSONObject(i)
                            issues.put(
                                detail.getString("id"),
                                FlexibleSchedule.Problem(
                                    FlexibleSchedule.Reason.valueOf(detail.getString("cause")),
                                    detail.optString("from"),
                                    detail.optLong("ready"),
                                    detail.optLong("travel"),
                                    detail.optLong("latest"),
                                    ZoneId.of(detail.optString("zone", "UTC")),
                                ),
                            )
                        }
                    result.put(
                        date,
                        Queue(
                            item.getInt("revision"),
                            date,
                            segments,
                            missed,
                            item.optInt("roads"),
                            issues,
                            item.optBoolean("partialTrip"),
                        ),
                    )
                }
            } catch (error: Exception) {
                if (
                    error !is JSONException &&
                        error !is IllegalArgumentException &&
                        error !is DateTimeException
                )
                    throw error

                AppLog.w(error, "Could not read a queued itinerary")
            }
        }
        return result
    }

    fun remember(context: Context, queue: Queue, today: LocalDate) {
        val current = queued(context)
        current.entries.removeIf({ item -> item.key.isBefore(today.minusDays(8)) })
        if (queue.segments.isEmpty()) current.remove(queue.day) else current.put(queue.day, queue)
        val array = JSONArray()
        try {
            for (day in current.values) {
                val segments = JSONArray()
                for (segment in day.segments) {
                    segments.put(
                        JSONObject()
                            .put("id", segment.id)
                            .put("visit", segment.visitId)
                            .put("kind", segment.kind.name)
                            .put("location", segment.locationId)
                            .put("target", LocationLibrary.encodeTarget(segment.target))
                            .put("zone", segment.zone.getId())
                            .put("start", segment.start)
                            .put("end", segment.end)
                    )
                }
                val issues = JSONArray()
                for (entry in day.issues.entries) {
                    val problem = entry.value
                    issues.put(
                        JSONObject()
                            .put("id", entry.key)
                            .put("cause", problem.reason.name)
                            .put("from", problem.from)
                            .put("ready", problem.ready)
                            .put("travel", problem.travel)
                            .put("latest", problem.latest)
                            .put("zone", problem.zone.getId())
                    )
                }
                array.put(
                    JSONObject()
                        .put("day", day.day.toString())
                        .put("revision", day.revision)
                        .put("roads", day.roads)
                        .put("issues", issues)
                        .put("partialTrip", day.partialTrip)
                        .put("segments", segments)
                        .put("missed", JSONArray(day.missed))
                )
            }
            // Commit before the first fix of a newly queued itinerary can be published.
            Place.preferences(context).edit().putString(QUEUE, array.toString()).commitOrElse {
                AppLog.w("Could not persist the queued itinerary")
            }
        } catch (error: JSONException) {
            AppLog.w(error, "Could not save the queued itinerary")
        }
    }

    fun loadArray(context: Context, key: String): List<JSONObject> =
        readArray(Place.preferences(context).getString(key, "[]").orEmpty(), key)

    fun readArray(json: String, key: String): List<JSONObject> {
        val items = mutableListOf<JSONObject>()
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i)
                if (item != null) {
                    items.add(item)
                }
            }
        } catch (error: JSONException) {
            AppLog.w(error, "Could not read %s", key)
        }
        return items
    }
}
