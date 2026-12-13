package io.github.eliotcougar.ambletwin

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Validate the entire graph before offering a replacement. Store readers normally skip bad rows.
 */
class ConfigurationChecks {
    private val targets = hashMapOf<String, MockTarget>()
    private val locations = hashSetOf<String>()
    private val intervals = hashSetOf<String>()
    private val visits = hashSetOf<String>()
    private val used = hashSetOf<Coord>()
    var home: String? = null
    var changes = 0

    private data class Coord(val lat: Double, val lon: Double) {
        constructor(p: Place) : this(p.latitude + 0.0, p.longitude + 0.0) {}
    }

    fun validate(data: JSONObject, exporting: Boolean) {
        require(number(data, "created") >= 0)
        require(
            ((integer(data, "workdays") and ScheduleDays.ALL.inv())) == 0 &&
                integer(data, "radiusMinutes") > 0
        )
        require(data["weekRoutes"] is Boolean && data["schedule"] is Boolean)
        if (data.has("visitSeed")) number(data, "visitSeed")
        if (data.has("groupSeed")) number(data, "groupSeed")
        val library = data.getJSONArray("locations")
        for (i in 0 until library.length()) {
            val row = library.getJSONObject(i)
            val key = id(row, "id")
            val name = text(row, "name")
            require(locations.add(key) && !name.trim().isEmpty() && name.length <= 1024)
            if (row.has("members")) continue
            val target = target(row)
            targets[key] = target
            used.add(Coord(target.center))
            used.add(Coord(SchedulePlan.departurePoint(target)))
        }
        for (i in 0 until library.length()) {
            val row = library.getJSONObject(i)
            if (row.has("members")) group(row)
        }
        if (data.has("home")) home = site(id(data, "home")).center.label
        if (data.has("selection")) target(data.getJSONObject("selection"))
        if (data.has("selectionId")) {
            require(data.has("selection") && targets.containsKey(id(data, "selectionId")))
        }
        val fixed = data.getJSONArray("intervals")
        for (i in 0 until fixed.length()) {
            val row = fixed.getJSONObject(i)
            val key = id(row, "id")
            require(intervals.add(key))
            interval(row, key)
        }
        val flexible = data.getJSONArray("visits")
        for (i in 0 until flexible.length()) {
            val key = visit(flexible.getJSONObject(i))
            require(!intervals.contains(key) && visits.add(key))
        }
        changes(data.getJSONArray("changes"))
        drives(data.getJSONArray("drives"))
        cache(data, exporting)
    }

    private fun site(key: String): MockTarget {
        val target = targets[key]
        require(target != null && target.route == null)
        return requireNotNull(target)
    }

    private fun group(row: JSONObject) {
        require(!row.has("latitude") && !row.has("route"))
        val members = row.getJSONArray("members")
        require(members.length() > 0)
        val seen = HashSet<String>()
        for (i in 0 until members.length()) {
            require(
                members[i] is String &&
                    targets.containsKey(members.getString(i)) &&
                    seen.add(members.getString(i))
            )
        }
        if (row.has("weights")) {
            val weights = row.getJSONObject("weights")
            for (key in weights.keys()) {
                val member = key
                val weight = integer(weights, member)
                require(seen.contains(member) && weight >= 1 && weight <= 10)
            }
        }
        val avoid = (if (row.has("avoid")) integer(row, "avoid") else 0)
        require(avoid >= 0 && avoid <= 5)
    }

    private fun interval(row: JSONObject, key: String) {
        val location = id(row, "location")
        require(locations.contains(location))
        var days: ScheduleDays = ScheduleDays.DAILY
        if (row.has("repeat")) {
            val repeat = text(row, "repeat")
            require(!row.has("days") && (repeat.equals("workdays") || repeat.equals("weekends")))
            days = (if (repeat.equals("workdays")) ScheduleDays.WORKDAYS else ScheduleDays.WEEKENDS)
        } else if (row.has("days")) days = ScheduleDays.specific(integer(row, "days"))
        SchedulePlan.Entry(
            key,
            location,
            integer(row, "start"),
            integer(row, "end"),
            ZoneId.of(text(row, "zone")),
            days,
        )
    }

    private fun visit(row: JSONObject): String {
        require(locations.contains(id(row, "location")) && row["returnHome"] is Boolean)
        if (row.has("after")) site(id(row, "after"))
        text(row, "daysKind")
        number(row, "savedAt")
        for (key in
            arrayOf(
                "days",
                "earliest",
                "latest",
                "minimum",
                "maximum",
                "chance",
                "priority",
                "continueChance",
                "stopLimit",
            )) {
            if (row.has(key)) integer(row, key)
        }
        FlexibleStore.decode(row)
        return id(row, "id")
    }

    private fun changes(list: JSONArray) {
        val seen = HashSet<DayChanges.Key>()
        for (i in 0 until list.length()) {
            val row = list.getJSONObject(i)
            val date = LocalDate.parse(text(row, "date"))
            if (row.has("seed")) {
                number(row, "seed")
                number(row, "cutoff")
                require(!row.has("rule") && seen.add(DayChanges.Key(date, "")))
                continue
            }
            val key = id(row, "rule")
            require(
                seen.add(DayChanges.Key(date, key)) &&
                    (intervals.contains(key) || visits.contains(key))
            )
            if (row.has("start")) {
                require(intervals.contains(key) && !row.has("earliest"))
                interval(row, key)
            } else if (row.has("earliest")) {
                require(visits.contains(key) && visit(row).equals(key))
            } else require(row.length() == 2) // skip
            changes++
        }
    }

    private fun drives(list: JSONArray) {
        val seen = HashSet<SchedulePlan.PairId>()
        for (i in 0 until list.length()) {
            val row = list.getJSONObject(i)
            val from = id(row, "from")
            val to = id(row, "to")
            val key = id(row, "route")
            require(
                intervals.contains(from) &&
                    intervals.contains(to) &&
                    seen.add(SchedulePlan.PairId(from, to))
            )
            if (row.has("variants")) {
                val paths = row.getJSONArray("variants")
                require(paths.length() > 0)
                for (j in 0 until paths.length()) route(paths.getJSONObject(j))
            } else require(targets.containsKey(key) && targets[key]?.route != null)
        }
    }

    // The phone's road cache can outlive deleted or moved locations. Keep only current endpoints.
    private fun cache(data: JSONObject, exporting: Boolean) {
        val roads = data.getJSONArray("roads")
        var kept = JSONArray()
        for (i in 0 until roads.length()) {
            val row = roads.getJSONObject(i)
            val from = coord(row.getJSONObject("from"))
            val to = coord(row.getJSONObject("to"))
            if (exporting && (!used.contains(from) || !used.contains(to))) continue
            if (row.has("route")) {
                val path = route(row.getJSONObject("route"))
                require(from.equals(Coord(path.origin)) && to.equals(Coord(path.destination)))
            }
            kept.put(row)
        }
        data.put("roads", kept)
        val zones = data.getJSONArray("zones")
        kept = JSONArray()
        for (i in 0 until zones.length()) {
            val row = zones.getJSONObject(i)
            val where = coord(row)
            if (exporting && !used.contains(where)) continue
            ZoneId.of(text(row, "zone"))
            kept.put(row)
        }
        data.put("zones", kept)
    }

    companion object {
        private fun require(valid: Boolean) {
            if (!valid) throw JSONException("Invalid configuration field or reference")
        }

        private fun text(o: JSONObject, key: String): String {
            require(o[key] is String)
            return o.getString(key)
        }

        private fun id(o: JSONObject, key: String): String {
            val value = text(o, key)
            require(value.length <= 128 && value.matches(Regex("[a-zA-Z0-9_-]+")))
            return value
        }

        private fun number(o: JSONObject, key: String): Long {
            val value = o[key]
            require(value is Int || value is Long)
            return (value as Number).toLong()
        }

        fun integer(o: JSONObject, key: String): Int {
            val value = number(o, key)
            require(value == value.toInt().toLong())
            return (value).toInt()
        }

        private fun target(row: JSONObject): MockTarget {
            require(text(row, "name").length <= 4096)
            require(row["latitude"] is Number && row["longitude"] is Number)
            integer(row, "radiusMeters")
            if (row.has("route")) route(row.getJSONObject("route"))
            return LocationLibrary.readTarget(row)
        }

        private fun route(row: JSONObject): RoadRoute {
            id(row, "id")
            text(row, "geometry")
            require(number(row, "durationMillis") <= 365L * 86_400_000)
            for (key in arrayOf("origin", "destination")) {
                val point = row.getJSONArray(key)
                require(
                    point[0] is Number &&
                        point[1] is Number &&
                        (point.length() == 2 || point[2] is String)
                )
            }
            return RoadRoute.fromJson(row)
        }

        private fun coord(row: JSONObject): Coord {
            require(row["lat"] is Number && row["lon"] is Number)
            return Coord(Place(row.getDouble("lat"), row.getDouble("lon"), ""))
        }
    }
}
