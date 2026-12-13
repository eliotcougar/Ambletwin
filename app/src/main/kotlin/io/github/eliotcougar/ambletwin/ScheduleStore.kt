package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object ScheduleStore {
    const val ENABLED: String = "use_schedule"
    const val ENTRIES: String = "schedule_intervals"
    const val WORKDAYS: String = "schedule_workdays"
    const val DRIVES: String = "schedule_drives"

    private data class StoredDrive(val id: String, val variants: List<RoadRoute>)

    fun enabled(context: Context): Boolean = Place.preferences(context).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        Place.preferences(context).edit { putBoolean(ENABLED, enabled) }
    }

    fun manual(editor: SharedPreferences.Editor) {
        editor.putBoolean(ENABLED, false)
    }

    fun workdays(context: Context): Int =
        (Place.preferences(context).getInt(WORKDAYS, ScheduleDays.DEFAULT_WORKDAYS) and
            ScheduleDays.ALL)

    fun setWorkdays(context: Context, workdays: Int) {
        Place.preferences(context).edit { putInt(WORKDAYS, workdays) }
    }

    fun entries(context: Context): MutableList<SchedulePlan.Entry> {
        val list = mutableListOf<SchedulePlan.Entry>()
        try {
            val data = JSONArray(Place.preferences(context).getString(ENTRIES, "[]").orEmpty())
            for (index in 0 until data.length()) {
                try {
                    val item = data.getJSONObject(index)
                    val days =
                        when (item.optString("repeat")) {
                            "workdays" -> ScheduleDays.WORKDAYS
                            "weekends" -> ScheduleDays.WEEKENDS
                            else -> ScheduleDays.specific(item.optInt("days", ScheduleDays.ALL))
                        }
                    list.add(
                        SchedulePlan.Entry(
                            item.getString("id"),
                            item.getString("location"),
                            item.getInt("start"),
                            item.getInt("end"),
                            ZoneId.of(item.getString("zone")),
                            days,
                        )
                    )
                } catch (e: Exception) {
                    if (
                        e !is JSONException &&
                            e !is IllegalArgumentException &&
                            e !is DateTimeException
                    )
                        throw e

                    AppLog.w(e, "Could not read a scheduled interval")
                }
            }
        } catch (e: JSONException) {
            AppLog.w(e, "Could not read the schedule")
        }
        return list
    }

    fun loadPlan(context: Context): SchedulePlan {
        val plan = loadFixedPlan(context)
        if (FlexibleStore.present(context)) {
            val configuration = FlexibleSchedule.configuration(context)
            plan.attachFlexible(
                FlexibleSchedule(context, configuration, plan, FlexibleRoads(context, plan), false)
            )
        }
        return plan
    }

    fun loadFixedPlan(context: Context): SchedulePlan =
        loadFixedPlan(context, entries(context), DayChanges.load(context), null)

    fun hasDrives(context: Context): Boolean =
        !Place.preferences(context).getString(DRIVES, "[]").orEmpty().equals("[]")

    fun prepareFixed(context: Context, roads: FlexibleRoads): SchedulePlan =
        loadFixedPlan(context, entries(context), DayChanges.load(context), roads)

    fun previewPlan(
        context: Context,
        interval: SchedulePlan.Entry?,
        visit: FlexibleStore.Visit?,
        homeId: String,
    ): SchedulePlan = previewPlan(context, interval, visit, homeId, null)

    fun previewPlan(
        context: Context,
        interval: SchedulePlan.Entry?,
        visit: FlexibleStore.Visit?,
        homeId: String?,
        day: java.time.LocalDate?,
    ): SchedulePlan {
        val exceptions = DayChanges.load(context)
        if (day != null) {
            exceptions.put(
                day,
                interval?.id ?: requireNotNull(visit).id,
                DayChanges.Change(interval, visit),
            )
        }
        val intervals = entries(context)
        if (day == null && interval != null) {
            var index = 0
            while (index < intervals.size && intervals[index].id != interval.id) {
                index++
            }
            if (index == intervals.size) {
                intervals.add(interval)
            } else {
                intervals.set(index, interval)
            }
        }
        val plan = loadFixedPlan(context, intervals, exceptions, null)
        if (visit != null || FlexibleStore.present(context)) {
            val current = FlexibleSchedule.configuration(context)
            var visits: List<FlexibleStore.Visit> = current.visits
            var home = current.home
            if (day == null && visit != null) {
                val replacements = linkedMapOf<String, FlexibleStore.Visit>()
                for (saved in visits) {
                    replacements[saved.id] = saved
                }
                replacements[visit.id] = visit
                visits = ArrayList(replacements.values)
                home = current.locations[homeId]
            }
            val draft =
                FlexibleSchedule.Configuration(
                    (if (FlexibleStore.isHome(home)) home else null),
                    current.locations,
                    visits,
                    current.workdays,
                )
            plan.attachFlexible(
                FlexibleSchedule(context, draft, plan, FlexibleRoads(context, plan), false, true)
            )
        }
        return plan
    }

    private fun loadFixedPlan(
        context: Context,
        intervals: List<SchedulePlan.Entry>,
        exceptions: DayChanges,
        preparation: FlexibleRoads?,
    ): SchedulePlan {
        val locations = hashMapOf<String, LocationLibrary.Entry>()
        for (entry in LocationLibrary.entries(context)) {
            locations[entry.id] = entry
        }
        val slots = mutableListOf<SchedulePlan.Slot>()
        val byId = hashMapOf<String, SchedulePlan.Slot>()
        var hasGroups = false
        for (entry in intervals) {
            val location = locations[entry.locationId]
            if (location != null) {
                val group = location.group != null
                val slot =
                    (if (group)
                        SchedulePlan.Slot(
                            entry,
                            null,
                            false,
                            location.name(),
                            location.members(locations),
                        )
                    else SchedulePlan.Slot(entry, location.concrete))
                hasGroups = hasGroups or group
                slots.add(slot)
                byId[entry.id] = slot
            }
        }
        val drives = linkedMapOf<SchedulePlan.PairId, SchedulePlan.Drive>()
        val saved = storedDrives(context)
        val roads =
            (if (preparation != null) preparation
            else (if (saved.isEmpty()) null else FlexibleRoads(context, null)))
        var tooLong = false
        for ((id, stored) in saved) {
            requireNotNull(roads)
            val from = byId[id.from]
            val to = byId[id.to]
            if (
                from == null ||
                    to == null ||
                    !SchedulePlan.driveStop(from) ||
                    !SchedulePlan.driveStop(to)
            ) {
                continue
            }
            val savedRoute = locations[stored.id]
            val target = savedRoute?.target
            if (target != null && target.route != null) roads.include(target.route)
            for (route in stored.variants) roads.include(route)
            val origins = driveOptions(from, exceptions, locations)
            val destinations = driveOptions(to, exceptions, locations)
            val paths = mutableListOf<RoadRoute>()
            var minutes = 0
            var longest: RoadRoute? = null
            for (origin in origins) {
                for (destination in destinations) {
                    val start = SchedulePlan.departurePoint(origin)
                    val end = destination.center
                    if (start.sameCoordinates(end)) continue
                    val route = roads.request(start, end)
                    if (route == null) continue
                    if (!paths.contains(route)) paths.add(route)
                    val duration = SchedulePlan.travelMinutes(from.entry, route, origin.route)
                    if (duration == 0) tooLong = true
                    if (duration > minutes) {
                        minutes = duration
                        longest = route
                    }
                }
            }
            if (longest == null) continue
            val single =
                !from.isGroup() && !to.isGroup() && origins.size == 1 && destinations.size == 1
            val preview =
                (if (single && target != null && target.route == longest) target
                else routeTarget(context, from, to, longest))
            drives[id] =
                createDrive(
                    from,
                    to,
                    stored.id,
                    preview,
                    minutes,
                    (if (single) listOf() else paths),
                )
        }
        val picks: GroupPicks =
            (if (hasGroups || exceptions.edits.isNotEmpty()) GroupPicks.load(context)
            else GroupPicks(0, emptyMap()))
        val plan = SchedulePlan(slots, workdays(context), drives, picks)
        plan.configure(exceptions, locations)
        plan.drivePending = roads != null && roads.missing()
        plan.driveUnavailable = roads != null && roads.hasUnroutableRoads()
        plan.driveTooLong = tooLong
        return plan
    }

    private fun driveOptions(
        slot: SchedulePlan.Slot,
        changes: DayChanges,
        locations: Map<String, LocationLibrary.Entry>,
    ): List<MockTarget> {
        val options = ArrayList(slot.options())
        for (change in changes.edits.values) {
            val entry = change.fixed
            if (entry == null || slot.entry.id != entry.id) continue
            val location = locations[entry.locationId]
            if (location == null) continue
            for (member in location.members(locations)) {
                if (!options.contains(member.target)) options.add(member.target)
            }
        }
        return options
    }

    private fun createDrive(
        from: SchedulePlan.Slot,
        to: SchedulePlan.Slot,
        id: String,
        target: MockTarget,
        minutes: Int,
        variants: List<RoadRoute>,
    ): SchedulePlan.Drive {
        val stop = from.entry
        val row =
            SchedulePlan.Entry(
                id,
                id,
                SchedulePlan.departureMinute(stop, minutes),
                stop.endMinute,
                stop.zone,
                stop.days,
            )
        return SchedulePlan.Drive(
            SchedulePlan.AdjacentPoints(from, to, 0),
            SchedulePlan.Slot(row, target, true),
            minutes,
            variants,
        )
    }

    private fun routeTarget(
        context: Context,
        from: SchedulePlan.Slot,
        to: SchedulePlan.Slot,
        route: RoadRoute,
    ): MockTarget {
        val label = context.getString(R.string.schedule_drive_name, from.name(), to.name())
        return MockTarget(Place(route.first.latitude, route.first.longitude, label), 0, route)
    }

    fun addDrive(context: Context, requested: SchedulePlan.AdjacentPoints, route: RoadRoute): Int {
        val plan = loadPlan(context)
        val points = plan.adjacentPoints(Instant.now())[requested.id()]
        if (
            points == null ||
                !needsDrive(points, plan.drives()[requested.id()]) ||
                !matchesEndpoints(points.from, points.to, route)
        ) {
            return R.string.schedule_drive_changed
        }
        if (SchedulePlan.travelMinutes(points.from.entry, route) == 0) {
            return R.string.schedule_drive_too_long
        }
        val id = UUID.randomUUID().toString()
        Place.preferences(context).edit {
            LocationLibrary.putEntry(
                context,
                this,
                LocationLibrary.Entry(id, routeTarget(context, points.from, points.to, route)),
            )
            val routes = storedDrives(context)
            routes[points.id()] = StoredDrive(id, emptyList())
            putString(DRIVES, encodeDrives(routes))
        }
        return 0
    }

    fun needsDrive(pair: SchedulePlan.AdjacentPoints, drive: SchedulePlan.Drive?): Boolean {
        if (drive == null) {
            return true
        }
        for (from in pair.from.options()) {
            val origin = SchedulePlan.departurePoint(from)
            for (to in pair.to.options()) {
                if (!origin.sameCoordinates(to.center) && drive.path(origin, to.center) == null) {
                    return true
                }
            }
        }
        return false
    }

    fun addGroupDrive(
        context: Context,
        requested: SchedulePlan.AdjacentPoints,
        routes: List<RoadRoute>,
    ): Int {
        val plan = loadPlan(context)
        val pair = plan.adjacentPoints(Instant.now())[requested.id()]
        if (pair == null || (!pair.from.isGroup() && !pair.to.isGroup())) {
            return R.string.schedule_drive_changed
        }
        val destinations = pair.to.options()
        for (from in pair.from.options()) {
            val origin = SchedulePlan.departurePoint(from)
            for (to in destinations) {
                if (!origin.sameCoordinates(to.center)) {
                    var path: RoadRoute? = null
                    for (candidate in routes) {
                        if (SchedulePlan.connects(candidate, origin, to.center)) {
                            path = candidate
                            break
                        }
                    }
                    if (path == null) {
                        return R.string.schedule_drive_changed
                    }
                    if (SchedulePlan.travelMinutes(pair.from.entry, path, from.route) == 0) {
                        return R.string.schedule_group_drive_too_long
                    }
                }
            }
        }
        val stored = storedDrives(context)
        val previous = stored[pair.id()]
        val id =
            (if (previous != null && previous.variants.isNotEmpty()) previous.id
            else UUID.randomUUID().toString())
        stored.put(pair.id(), StoredDrive(id, routes))
        Place.preferences(context).edit { putString(DRIVES, encodeDrives(stored)) }
        return 0
    }

    fun removeDrive(context: Context, id: SchedulePlan.PairId) {
        val routes = storedDrives(context)
        routes.remove(id)
        Place.preferences(context).edit { putString(DRIVES, encodeDrives(routes)) }
    }

    private fun matchesEndpoints(
        from: SchedulePlan.Slot?,
        to: SchedulePlan.Slot?,
        route: RoadRoute,
    ): Boolean =
        from != null &&
            to != null &&
            !from.isGroup() &&
            !to.isGroup() &&
            from.resolvedTarget.route == null &&
            to.resolvedTarget.route == null &&
            from.resolvedTarget.center.sameCoordinates(route.origin) &&
            to.resolvedTarget.center.sameCoordinates(route.destination)

    private fun storedDrives(context: Context): MutableMap<SchedulePlan.PairId, StoredDrive> {
        val routes = linkedMapOf<SchedulePlan.PairId, StoredDrive>()
        try {
            val array = JSONArray(Place.preferences(context).getString(DRIVES, "[]").orEmpty())
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val variants = item.optJSONArray("variants")
                val paths = mutableListOf<RoadRoute>()
                if (variants != null)
                    for (index in 0 until variants.length()) {
                        paths.add(RoadRoute.fromJson(variants.getJSONObject(index)))
                    }
                routes.put(
                    SchedulePlan.PairId(item.getString("from"), item.getString("to")),
                    StoredDrive(item.getString("route"), paths),
                )
            }
        } catch (error: Exception) {
            if (error !is JSONException && error !is IllegalArgumentException) throw error

            AppLog.w(error, "Could not read scheduled drives")
        }
        return routes
    }

    private fun encodeDrives(routes: Map<SchedulePlan.PairId, StoredDrive>): String {
        val array = JSONArray()
        try {
            for (entry in routes.entries) {
                val route = entry.value
                val item =
                    JSONObject()
                        .put("from", entry.key.from)
                        .put("to", entry.key.to)
                        .put("route", route.id)
                if (route.variants.isNotEmpty()) {
                    val variants = JSONArray()
                    for (path in route.variants) {
                        variants.put(path.toJson())
                    }
                    item.put("variants", variants)
                }
                array.put(item)
            }
        } catch (error: JSONException) {
            throw IllegalStateException("Could not save scheduled drives", error)
        }
        return array.toString()
    }

    fun save(context: Context, entry: SchedulePlan.Entry) {
        val entries = entries(context)
        var position = 0
        while (position < entries.size && entries[position].id != entry.id) {
            position++
        }
        if (position == entries.size) {
            entries.add(entry)
        } else {
            entries.set(position, entry)
        }
        write(context, entries)
    }

    fun replaceReferences(
        context: Context,
        editor: SharedPreferences.Editor,
        removed: Set<String>,
        replacement: String?,
        zone: ZoneId,
    ) {
        val affected = HashSet<String>()
        val intervals = mutableListOf<SchedulePlan.Entry>()
        for (entry in entries(context)) {
            if (!removed.contains(entry.locationId)) {
                intervals.add(entry)
            } else {
                affected.add(entry.id)
                if (replacement != null) {
                    intervals.add(
                        SchedulePlan.Entry(
                            entry.id,
                            replacement,
                            entry.startMinute,
                            entry.endMinute,
                            zone,
                            entry.days,
                        )
                    )
                }
            }
        }
        if (affected.isNotEmpty()) editor.putString(ENTRIES, encode(intervals))
        val routes = storedDrives(context)
        var changed: Boolean =
            routes.entries.removeIf({ item ->
                replacement == null &&
                    (affected.contains(item.key.from) ||
                        affected.contains(item.key.to) ||
                        removed.contains(item.value.id))
            })
        for (item in routes.entries) {
            if (removed.contains(item.value.id)) {
                item.setValue(StoredDrive(requireNotNull(replacement), emptyList()))
                changed = true
            }
        }
        if (changed) editor.putString(DRIVES, encodeDrives(routes))
    }

    fun delete(context: Context, id: String) {
        val entries = entries(context)
        entries.removeAll { it.id == id }
        val drives = storedDrives(context)
        drives.keys.removeAll { it.from == id || it.to == id }
        Place.preferences(context).edit {
            putString(ENTRIES, encode(entries))
            putString(DRIVES, encodeDrives(drives))
            DayChanges.removeRule(context, this, id)
        }
    }

    fun updateZone(
        context: Context,
        editor: SharedPreferences.Editor,
        locationId: String,
        zone: ZoneId,
    ) {
        DayChanges.replace(context, editor, java.util.Set.of(locationId), locationId, zone)
        val entries = entries(context)
        var changed = false
        for (i in entries.indices) {
            val entry = entries[i]
            if ((locationId == entry.locationId) && zone != entry.zone) {
                entries.set(
                    i,
                    SchedulePlan.Entry(
                        entry.id,
                        locationId,
                        entry.startMinute,
                        entry.endMinute,
                        zone,
                        entry.days,
                    ),
                )
                changed = true
            }
        }
        if (changed) {
            editor.putString(ENTRIES, encode(entries))
        }
    }

    private fun write(context: Context, entries: List<SchedulePlan.Entry>) {
        Place.preferences(context).edit { putString(ENTRIES, encode(entries)) }
    }

    private fun encode(entries: List<SchedulePlan.Entry>): String {
        val data = JSONArray()
        try {
            for (entry in entries) {
                val item =
                    JSONObject()
                        .put("id", entry.id)
                        .put("location", entry.locationId)
                        .put("start", entry.startMinute)
                        .put("end", entry.endMinute)
                        .put("zone", entry.zone.getId())
                when (entry.days.kind) {
                    ScheduleDays.Kind.SPECIFIC -> item.put("days", entry.days.mask)
                    ScheduleDays.Kind.WORKDAYS -> item.put("repeat", "workdays")
                    ScheduleDays.Kind.WEEKENDS -> item.put("repeat", "weekends")
                }
                data.put(item)
            }
        } catch (error: JSONException) {
            throw IllegalStateException("Could not encode the schedule", error)
        }
        return data.toString()
    }
}
