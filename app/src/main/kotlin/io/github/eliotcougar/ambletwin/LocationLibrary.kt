package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.ZoneId
import java.util.Collections
import java.util.SplittableRandom
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object LocationLibrary {
    const val DEFAULT_RADIUS_METERS: Int = 1000
    private const val DEFAULT_INTERVAL_MINUTES: Int = 5
    const val LIBRARY: String = "location_library"
    const val SELECTED_ID: String = "selected_location_id"
    const val INTERVAL_MINUTES: String = "radius_interval_minutes"

    @ConsistentCopyVisibility
    data class Group
    private constructor(
        val name: String,
        val ids: List<String>,
        val weights: Map<String, Int>,
        val avoid: Int,
    ) {
        companion object {
            operator fun invoke(
                name: String,
                ids: List<String>,
                weights: Map<String, Int> = emptyMap(),
                avoid: Int = 0,
            ): Group {
                val members = ids.toSet()
                return Group(
                    name,
                    members.toList(),
                    weights
                        .filter { it.key in members && it.value > 1 }
                        .mapValues { it.value.coerceAtMost(10) },
                    avoid.coerceIn(0, 5),
                )
            }
        }

        fun weight(member: String): Int = weights.getOrDefault(member, 1)

        // Drop the most recent distinct venues first, relaxing the limit if few are reachable.
        fun choose(available: List<String>, recent: List<String>, random: SplittableRandom): Int {
            val excluded = LinkedHashSet<String>()
            for (i in recent.indices.reversed()) {
                if (excluded.size >= avoid) break

                if (excluded.size + 1 >= available.size) break
                if (available.contains(recent[i])) excluded.add(recent[i])
            }
            var total = 0
            for (id in available) if (!excluded.contains(id)) total += weight(id)
            var ticket: Int = random.nextInt(total)
            for (i in available.indices) {
                val id = available[i]
                if (id !in excluded) {
                    ticket -= weight(id)
                    if (ticket < 0) return i
                }
            }
            throw IllegalStateException("No eligible Group member")
        }
    }

    data class Entry(val id: String, val target: MockTarget?, val group: Group? = null) {
        val concrete: MockTarget
            get() = requireNotNull(target) { "Choose a Group member first" }

        init {
            require((target == null) != (group == null))
        }

        fun name(): String =
            (if (group == null) requireNotNull(target).center.label else group.name)

        fun members(locations: Map<String, Entry>): List<Entry> =
            group?.ids?.mapNotNull { locations[it]?.takeIf { member -> member.group == null } }
                ?: listOf(this)
    }

    private data class Snapshot(val json: String, val entries: List<Entry>)

    private @Volatile var cached: Snapshot? = null

    fun selectedId(context: Context): String? =
        Place.preferences(context).getString(SELECTED_ID, null)

    fun entries(context: Context): MutableList<Entry> {
        val json = Place.preferences(context).getString(LIBRARY, "[]").orEmpty()
        val current = cached
        if (current != null && (current.json == json)) {
            return ArrayList(current.entries)
        }
        val entries = mutableListOf<Entry>()
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                try {
                    val obj = array.getJSONObject(i)
                    val ids = obj.optJSONArray("members")
                    val id = obj.getString("id")
                    if (ids == null) {
                        entries.add(Entry(id, readTarget(obj)))
                    } else {
                        val members = mutableListOf<String>()
                        for (index in 0 until ids.length()) {
                            members.add(ids.getString(index))
                        }
                        val weights = HashMap<String, Int>()
                        val preferences = obj.optJSONObject("weights")
                        if (preferences != null) {
                            for (member in members) weights.put(
                                member,
                                preferences.optInt(member, 1),
                            )
                        }
                        entries.add(
                            Entry(
                                id,
                                null,
                                Group(obj.getString("name"), members, weights, obj.optInt("avoid")),
                            )
                        )
                    }
                } catch (error: Exception) {
                    if (error !is JSONException && error !is IllegalArgumentException) throw error

                    AppLog.w(error, "Could not read a saved location")
                }
            }
        } catch (error: JSONException) {
            AppLog.w(error, "Could not read the saved location library")
        }
        cached = Snapshot(json, Collections.unmodifiableList(ArrayList(entries)))
        return entries
    }

    fun find(context: Context, id: String?): Entry? =
        id?.let { entries(context).firstOrNull { entry -> entry.id == it } }

    fun manualPick(context: Context, group: Entry, members: List<Entry>): Entry {
        val prefs = Place.preferences(context)
        val key = "manual_recent_" + group.id
        val history = ArrayList(prefs.getString(key, "").orEmpty().split(","))
        val ids = members.map { it.id }
        val pick = members[requireNotNull(group.group).choose(ids, history, SplittableRandom())]
        history.remove(pick.id)
        history.add(pick.id)
        while (history.size > 5) history.removeAt(0)
        prefs.edit { putString(key, history.joinToString(",")) }
        return pick
    }

    fun select(context: Context, target: MockTarget, entryId: String?) {
        Place.preferences(context).edit {
            writeSelection(this, target, entryId)
            ScheduleStore.manual(this)
        }
    }

    fun save(context: Context, entryId: String?, target: MockTarget, select: Boolean) {
        save(context, entryId, target, select, null)
    }

    fun save(
        context: Context,
        entryId: String?,
        target: MockTarget,
        select: Boolean,
        routeZone: ZoneId? = null,
    ) {
        val id = entryId ?: UUID.randomUUID().toString()
        Place.preferences(context).edit {
            putEntry(context, this, Entry(id, target))
            if (select) writeSelection(this, target, id)
            if (entryId != null && routeZone != null)
                ScheduleStore.updateZone(context, this, entryId, routeZone)
        }
    }

    fun putEntry(context: Context, editor: SharedPreferences.Editor, entry: Entry) {
        val entries = entries(context)
        val index = entries.indexOfFirst { it.id == entry.id }
        if (index < 0) entries.add(entry) else entries[index] = entry
        editor.putString(LIBRARY, encode(entries))
    }

    fun saveGroup(context: Context, id: String?, group: Group) {
        Place.preferences(context).edit {
            putEntry(context, this, Entry(id ?: UUID.randomUUID().toString(), null, group))
        }
    }

    fun remove(
        context: Context,
        entryId: String,
        replacement: String?,
        zone: ZoneId = java.time.ZoneOffset.UTC,
    ) {
        val entries = entries(context)
        val removed = HashSet<String>()
        removed.add(entryId)
        val valid = HashSet<String>()
        for (entry in entries) {
            if (entry.target != null && entry.id != entryId) valid.add(entry.id)
        }
        val kept = mutableListOf<Entry>()
        for (entry in entries) {
            if (entry.id == entryId) continue
            if (entry.group == null || !entry.group.ids.contains(entryId)) {
                kept.add(entry)
                continue
            }
            val ids: MutableList<String> = ArrayList(entry.group.ids)
            if (replacement != null) ids.set(ids.indexOf(entryId), replacement)
            ids.retainAll(valid)
            if (ids.isEmpty()) {
                removed.add(entry.id)
            } else {
                kept.add(
                    Entry(
                        entry.id,
                        null,
                        Group(entry.name(), ids, entry.group.weights, entry.group.avoid),
                    )
                )
            }
        }
        Place.preferences(context).edit {
            putString(LIBRARY, encode(kept))
            if (selectedId(context) in removed) remove(SELECTED_ID)
            DayChanges.replace(context, this, removed, replacement, zone)
            ScheduleStore.replaceReferences(context, this, removed, replacement, zone)
            FlexibleStore.replaceReferences(context, this, removed, replacement)
        }
    }

    fun radiusIntervalMinutes(context: Context): Int =
        maxOf(1, Place.preferences(context).getInt(INTERVAL_MINUTES, DEFAULT_INTERVAL_MINUTES))

    fun setRadiusIntervalMinutes(context: Context, minutes: Int) {
        Place.preferences(context).edit { putInt(INTERVAL_MINUTES, minutes) }
    }

    private fun writeSelection(editor: SharedPreferences.Editor, target: MockTarget, id: String?) {
        target.writeTo(editor)
        editor.putString(SELECTED_ID, id)
    }

    private fun encode(entries: List<Entry>): String {
        val array = JSONArray()
        for (entry in entries) {
            try {
                val obj =
                    (if (entry.group == null) encodeTarget(requireNotNull(entry.target))
                    else
                        JSONObject()
                            .put("name", entry.name())
                            .put("members", JSONArray(entry.group.ids))
                            .put("weights", JSONObject(entry.group.weights))
                            .put("avoid", entry.group.avoid))
                obj.put("id", entry.id)
                array.put(obj)
            } catch (error: JSONException) {
                throw IllegalStateException("Could not encode a valid saved location", error)
            }
        }
        return array.toString()
    }

    fun encodeTarget(target: MockTarget): JSONObject {
        val center = target.center
        val obj =
            JSONObject()
                .put("name", center.label)
                .put("latitude", center.latitude)
                .put("longitude", center.longitude)
                .put("radiusMeters", target.radiusMeters)
        if (target.route != null) {
            obj.put("route", target.route.toJson())
        }
        return obj
    }

    fun readTarget(obj: JSONObject): MockTarget {
        val place =
            Place(obj.getDouble("latitude"), obj.getDouble("longitude"), obj.getString("name"))
        val route = obj.optJSONObject("route")
        return MockTarget(
            place,
            obj.getInt("radiusMeters"),
            (if (route == null) null else RoadRoute.fromJson(route)),
        )
    }
}
