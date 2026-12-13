package io.github.eliotcougar.ambletwin

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import androidx.core.content.edit
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Portable, versioned document. The format identifier is independent of the launcher name. */
class ConfigurationBackup {
    class TooLarge : IOException()

    class UnsupportedVersion : IOException()

    private val data: JSONObject
    val created: Long
    val locations: Int
    val intervals: Int
    val visits: Int
    val changes: Int
    val drives: Int
    val home: String?

    private constructor(data: JSONObject, exporting: Boolean) {
        this.data = data
        val check = ConfigurationChecks()
        check.validate(data, exporting)
        home = check.home
        created = data.getLong("created")
        locations = data.getJSONArray("locations").length()
        intervals = data.getJSONArray("intervals").length()
        visits = data.getJSONArray("visits").length()
        drives = data.getJSONArray("drives").length()
        changes = check.changes
    }

    fun write(outputStream: OutputStream) {
        // Exports must meet the same limits as imports, including large sets of short paths.
        checkSize(data, 0, MAX_VALUES)
        val bytes = data.toString().toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw TooLarge()
        outputStream.write(bytes)
    }

    // Only explicit configuration fields reach the editor. Runtime permissions, prompts and
    // Android provider registrations belong to this device and must never come from a file.
    fun replace(context: Context): Boolean {
        val prefs = Place.preferences(context)
        val before = prefs.getAll()
        val editor = prefs.edit()
        for (pair in ARRAYS.entries) {
            val entries = data.getJSONArray(pair.key)
            if (entries.length() == 0) editor.remove(pair.value)
            else editor.putString(pair.value, entries.toString())
        }
        editor
            .putInt(ScheduleStore.WORKDAYS, data.getInt("workdays"))
            .putInt(LocationLibrary.INTERVAL_MINUTES, data.getInt("radiusMinutes"))
            .putBoolean(WeekRoutes.ENABLED, data.getBoolean("weekRoutes"))
            .putBoolean(ScheduleStore.ENABLED, data.getBoolean("schedule"))
            .putString(
                FlexibleStore.HOME,
                data.optString("home").takeUnless { data.isNull("home") },
            )
            .putString(
                LocationLibrary.SELECTED_ID,
                data.optString("selectionId").takeUnless { data.isNull("selectionId") },
            )
        if (data.has("selection"))
            LocationLibrary.readTarget(data.getJSONObject("selection")).writeTo(editor)
        else MockTarget.clear(editor)
        editor.remove(FlexibleStore.SEED).remove(GroupPicks.SEED)
        if (data.has("visitSeed")) editor.putLong(FlexibleStore.SEED, data.getLong("visitSeed"))
        if (data.has("groupSeed")) editor.putLong(GroupPicks.SEED, data.getLong("groupSeed"))
        editor
            .remove(FlexibleStore.QUEUE)
            .remove(GroupPicks.LOCKS)
            .remove(MockLocationService.RESUME_SESSION)
        for (key in before.keys) if (key.startsWith("manual_recent_")) editor.remove(key)
        RadiusWalk.clear(editor)
        RouteRun.clear(editor)
        if (editor.commit()) return true

        // A failed SharedPreferences commit still changes the in-process map. Put it back.
        prefs.edit {
            val current = prefs.all
            for (key in current.keys - before.keys) remove(key)
            for ((key, value) in before) {
                if (value == current[key]) continue
                when (value) {
                    is String -> putString(key, value)
                    is Long -> putLong(key, value)
                    is Int -> putInt(key, value)
                    is Boolean -> putBoolean(key, value)
                }
            }
        }
        return false
    }

    companion object {
        // Keep the original v1 identifier so existing backups and readers stay compatible.
        private const val FORMAT: String = "geolife.configuration"
        private const val VERSION: Int = 1
        private const val MAX_BYTES: Int = 16 * 1024 * 1024
        private const val MAX_VALUES: Int = 250_000
        private const val MAX_DEPTH: Int = 12
        private val ARRAYS: Map<String, String> =
            mapOf(
                "locations" to LocationLibrary.LIBRARY,
                "intervals" to ScheduleStore.ENTRIES,
                "drives" to ScheduleStore.DRIVES,
                "visits" to FlexibleStore.VISITS,
                "changes" to DayChanges.KEY,
                "roads" to FlexibleRoads.PATHS,
                "zones" to FlexibleRoads.ZONES,
            )

        fun capture(context: Context): ConfigurationBackup {
            val prefs = Place.preferences(context)
            val data =
                JSONObject()
                    .put("format", FORMAT)
                    .put("version", VERSION)
                    .put("created", System.currentTimeMillis())
                    .put("workdays", ScheduleStore.workdays(context))
                    .put("radiusMinutes", LocationLibrary.radiusIntervalMinutes(context))
                    .put("weekRoutes", prefs.getBoolean(WeekRoutes.ENABLED, false))
                    .put("schedule", ScheduleStore.enabled(context))
                    .put("home", FlexibleStore.home(context))
                    .put("selectionId", LocationLibrary.selectedId(context))
            if (prefs.contains(FlexibleStore.SEED))
                data.put("visitSeed", prefs.getLong(FlexibleStore.SEED, 0))
            if (prefs.contains(GroupPicks.SEED))
                data.put("groupSeed", prefs.getLong(GroupPicks.SEED, 0))
            val target = MockTarget.load(context)
            if (target != null) data.put("selection", LocationLibrary.encodeTarget(target))
            // The road worker publishes both arrays in the same preferences edit.
            val snapshot = prefs.getAll()
            for (pair in ARRAYS.entries) {
                val value = snapshot[pair.value] as? String
                data.put(pair.key, JSONArray((if (value == null) "[]" else value)))
            }
            return ConfigurationBackup(data, true)
        }

        private fun checkSize(value: Any, depth: Int, left: Int): Int {
            var left = left

            if (depth > MAX_DEPTH || --left < 0) throw TooLarge()
            if (value is JSONArray) {
                for (i in 0 until value.length()) left = checkSize(value[i], depth + 1, left)
            } else if (value is JSONObject) {
                for (key in value.keys()) left = checkSize(value[key], depth + 1, left)
            }
            return left
        }

        fun read(inputStream: InputStream): ConfigurationBackup {
            // Document providers can report an unknown or incorrect size. Bound the stream itself.
            val limited =
                object : java.io.FilterInputStream(inputStream) {
                    private var remaining: Int = MAX_BYTES

                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        val count = super.read(bytes, offset, minOf(length, remaining + 1))
                        if (count > remaining) throw TooLarge()
                        if (count > 0) remaining -= count
                        return count
                    }
                }
            val reader = JsonReader(InputStreamReader(limited, StandardCharsets.UTF_8.newDecoder()))
            val data = readValue(reader, 0, intArrayOf(MAX_VALUES))
            if (
                !(data is JSONObject) ||
                    reader.peek() != JsonToken.END_DOCUMENT ||
                    !FORMAT.equals(data.opt("format"))
            )
                throw JSONException("Not a configuration")
            if (ConfigurationChecks.integer(data, "version") != VERSION) throw UnsupportedVersion()
            return ConfigurationBackup(data, false)
        }

        // Android's JSONObject(String) accepts comments, duplicate keys and trailing data.
        private fun readValue(reader: JsonReader, depth: Int, remaining: IntArray): Any {

            if (depth > MAX_DEPTH || --remaining[0] < 0) throw TooLarge()
            when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val obj = JSONObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        if (obj.has(name)) throw JSONException("Duplicate field")
                        obj.put(name, readValue(reader, depth + 1, remaining))
                    }
                    reader.endObject()
                    return obj
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    val array = JSONArray()
                    while (reader.hasNext()) array.put(readValue(reader, depth + 1, remaining))
                    reader.endArray()
                    return array
                }
                JsonToken.STRING -> {
                    return reader.nextString()
                }
                JsonToken.BOOLEAN -> {
                    return reader.nextBoolean()
                }
                JsonToken.NUMBER -> {
                    val value = reader.nextString()
                    if (
                        value.indexOf('.') >= 0 ||
                            value.indexOf('e') >= 0 ||
                            value.indexOf('E') >= 0
                    ) {
                        val number = value.toDouble()
                        if (!number.isFinite()) throw JSONException("Non-finite number")
                        return number
                    }
                    return value.toLong()
                }
                else -> throw JSONException("Expected a configuration value")
            }
        }
    }
}
