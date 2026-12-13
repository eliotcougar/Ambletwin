package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.SplittableRandom
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Sparse exceptions keyed by the rule and the start date in its destination's calendar. */
class DayChanges {
    data class Key(val day: LocalDate, val id: String)

    data class Change(val fixed: SchedulePlan.Entry?, val visit: FlexibleStore.Visit?) {
        fun skipped(): Boolean = fixed == null && visit == null
    }

    data class Roll(val seed: Long, val cutoff: Long)

    val edits = linkedMapOf<Key, Change>()
    private val rolls = linkedMapOf<LocalDate, Roll>()

    private fun write(editor: SharedPreferences.Editor) {
        val oldest = LocalDate.now(ZoneOffset.UTC).minusDays(32)
        val data = JSONArray()
        try {
            for (pair in edits.entries) {
                val key = pair.key
                if (key.day.isBefore(oldest)) continue
                val change = pair.value
                val item =
                    (if (change.visit == null) JSONObject() else FlexibleStore.encode(change.visit))
                val fixed = change.fixed
                if (fixed != null) {
                    item
                        .put("location", fixed.locationId)
                        .put("start", fixed.startMinute)
                        .put("end", fixed.endMinute)
                        .put("zone", fixed.zone.getId())
                }
                data.put(item.put("date", key.day.toString()).put("rule", key.id))
            }
            for (pair in rolls.entries) {
                if (!pair.key.isBefore(oldest))
                    data.put(
                        JSONObject()
                            .put("date", pair.key.toString())
                            .put("seed", pair.value.seed)
                            .put("cutoff", pair.value.cutoff)
                    )
            }
        } catch (error: JSONException) {
            throw IllegalStateException("Could not save schedule exceptions", error)
        }
        editor.putString(KEY, data.toString())
    }

    fun get(day: LocalDate, id: String): Change? = edits.get(Key(day, id))

    fun put(day: LocalDate, id: String, change: Change?) {
        val key = Key(day, id)
        if (change == null) edits.remove(key) else edits.put(key, change)
    }

    fun salt(date: LocalDate): Long {
        val roll = rolls[date]
        return if (roll == null) 0 else roll.seed
    }

    fun cutoff(date: LocalDate): Long {
        val roll = rolls[date]
        return if (roll == null) Long.MIN_VALUE else roll.cutoff
    }

    fun references(used: MutableSet<String>) {
        for (change in edits.values) {
            if (change.fixed != null) used.add(change.fixed.locationId)
            if (change.visit != null) {
                used.add(change.visit.location)
                change.visit.afterLocation?.let(used::add)
            }
        }
    }

    companion object {
        const val KEY: String = "schedule_exceptions"

        fun load(context: Context): DayChanges {
            val result = DayChanges()
            for (item in FlexibleStore.loadArray(context, KEY)) {
                try {
                    val date = LocalDate.parse(item.getString("date"))
                    if (item.has("seed")) {
                        result.rolls[date] = Roll(item.getLong("seed"), item.getLong("cutoff"))
                        continue
                    }
                    val id = item.getString("rule")
                    val fixed =
                        (if (item.has("start"))
                            SchedulePlan.Entry(
                                id,
                                item.getString("location"),
                                item.getInt("start"),
                                item.getInt("end"),
                                ZoneId.of(item.getString("zone")),
                                ScheduleDays.DAILY,
                            )
                        else null)
                    val visit = (if (item.has("earliest")) FlexibleStore.decode(item) else null)
                    result.edits.put(Key(date, id), Change(fixed, visit))
                } catch (invalid: Exception) {
                    if (
                        invalid !is JSONException &&
                            invalid !is IllegalArgumentException &&
                            invalid !is DateTimeException
                    )
                        throw invalid

                    AppLog.w(invalid, "Invalid schedule exception")
                }
            }
            return result
        }

        fun update(context: Context, day: LocalDate, id: String, change: Change?) {
            val changes = load(context)
            changes.put(day, id, change)
            Place.preferences(context).edit { changes.write(this) }
        }

        fun regenerate(context: Context, date: LocalDate, now: Instant) {
            val changes = load(context)
            changes.rolls[date] = Roll(SplittableRandom().nextLong(), now.toEpochMilli())
            Place.preferences(context).edit { changes.write(this) }
        }

        fun removeRule(context: Context, editor: SharedPreferences.Editor, id: String) {
            val changes = load(context)
            if (changes.edits.keys.removeIf({ key -> (key.id == id) })) changes.write(editor)
        }

        fun replace(
            context: Context,
            editor: SharedPreferences.Editor,
            removed: Set<String>,
            replacement: String?,
            zone: ZoneId,
        ) {
            val changes = load(context)
            val deleted = HashSet<String>()
            if (replacement == null) {
                for (entry in ScheduleStore.entries(context)) if (
                    removed.contains(entry.locationId)
                )
                    deleted.add(entry.id)
                for (visit in FlexibleStore.visits(context)) {
                    if (
                        removed.contains(visit.location) ||
                            (visit.afterLocation != null && removed.contains(visit.afterLocation))
                    )
                        deleted.add(visit.id)
                }
            }
            var changed: Boolean = changes.edits.keys.removeIf({ key -> deleted.contains(key.id) })
            for (pair in changes.edits.entries) {
                val change = pair.value
                val entry = change.fixed
                val visit = change.visit
                if (entry != null && removed.contains(entry.locationId)) {
                    pair.setValue(
                        Change(
                            (if (replacement == null) null
                            else
                                SchedulePlan.Entry(
                                    entry.id,
                                    replacement,
                                    entry.startMinute,
                                    entry.endMinute,
                                    zone,
                                    entry.days,
                                )),
                            null,
                        )
                    )
                } else if (
                    visit != null &&
                        (removed.contains(visit.location) ||
                            (visit.afterLocation != null && removed.contains(visit.afterLocation)))
                ) {
                    pair.setValue(
                        Change(
                            null,
                            (if (replacement == null) null
                            else
                                FlexibleStore.Visit(
                                    visit.id,
                                    (if (removed.contains(visit.location)) replacement
                                    else visit.location),
                                    visit.earliest,
                                    visit.latest,
                                    visit.minimum,
                                    visit.maximum,
                                    visit.days,
                                    visit.returnHome,
                                    visit.savedAt,
                                    (if (
                                        visit.afterLocation != null &&
                                            removed.contains(visit.afterLocation)
                                    )
                                        replacement
                                    else visit.afterLocation),
                                    visit.chance,
                                    visit.priority,
                                    visit.groupStops,
                                )),
                        )
                    )
                } else continue
                changed = true
            }
            if (changed) changes.write(editor)
        }
    }
}
