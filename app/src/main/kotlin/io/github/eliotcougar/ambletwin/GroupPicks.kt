package io.github.eliotcougar.ambletwin

import android.content.Context
import androidx.core.content.edit
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.SplittableRandom
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class GroupPicks(private val seed: Long, locks: Map<Key, LocationLibrary.Entry>) {
    data class Key(val intervalId: String, val startMillis: Long)

    data class Pick(val key: Key, val member: LocationLibrary.Entry)

    private val locks = locks.toMutableMap()

    fun pick(intervalId: String, start: Instant, members: List<LocationLibrary.Entry>): Pick? =
        pick(intervalId, start, members, null, listOf(), 0)

    fun pick(
        intervalId: String,
        start: Instant,
        members: List<LocationLibrary.Entry>,
        group: LocationLibrary.Group?,
        recent: List<String>,
        salt: Long,
    ): Pick? {
        val key = Key(intervalId, start.toEpochMilli())
        val locked = locks[key]
        if (locked != null) {
            return Pick(key, locked)
        }
        if (members.isEmpty()) {
            return null
        }
        // A forecast and the service can compute the same pick without locking it before departure.
        val occurrence =
            ((seed xor key.startMillis.rotateLeft(17)) xor intervalId.hashCode().toLong())
        val random = SplittableRandom((occurrence xor salt))
        val index =
            (if (group == null) random.nextInt(members.size)
            else group.choose(members.map(LocationLibrary.Entry::id), recent, random))
        return Pick(key, members[index])
    }

    fun hasLocks(intervalId: String): Boolean {
        for (key in locks.keys) {
            if ((key.intervalId == intervalId)) {
                return true
            }
        }
        return false
    }

    fun remember(context: Context, picks: List<Pick>, now: Instant) {
        var changed = false
        for (pick in picks) {
            changed = (locks.putIfAbsent(pick.key, pick.member) == null) || changed
        }
        if (!changed) {
            return
        }
        // Keep picks long enough for the scheduler's held previous period and weekly lookback.
        val oldest = now.minus(16, ChronoUnit.DAYS).toEpochMilli()
        locks.keys.removeIf({ key -> key.startMillis < oldest })
        val json = JSONArray()
        try {
            for (locked in locks.entries) {
                json.put(
                    JSONObject()
                        .put("interval", locked.key.intervalId)
                        .put("start", locked.key.startMillis)
                        .put("member", locked.value.id)
                        .put("target", LocationLibrary.encodeTarget(locked.value.concrete))
                )
            }
            Place.preferences(context).edit().putString(LOCKS, json.toString()).commitOrElse {
                AppLog.w("Could not persist the locked group picks")
            }
        } catch (error: JSONException) {
            AppLog.w(error, "Could not save group picks")
        }
    }

    companion object {
        const val SEED: String = "group_pick_seed"
        const val LOCKS: String = "group_picks"

        @Synchronized
        fun load(context: Context): GroupPicks {
            val prefs = Place.preferences(context)
            if (!prefs.contains(SEED)) {
                prefs.edit { putLong(SEED, SecureRandom().nextLong()) }
            }
            val existing = hashMapOf<Key, LocationLibrary.Entry>()
            try {
                val json = JSONArray(prefs.getString(LOCKS, "[]"))
                for (i in 0 until json.length()) {
                    val item = json.getJSONObject(i)
                    val key = Key(item.getString("interval"), item.getLong("start"))
                    existing.put(
                        key,
                        LocationLibrary.Entry(
                            item.getString("member"),
                            LocationLibrary.readTarget(item.getJSONObject("target")),
                        ),
                    )
                }
            } catch (error: Exception) {
                if (error !is JSONException && error !is IllegalArgumentException) throw error

                AppLog.w(error, "Could not read saved group picks")
            }
            return GroupPicks(prefs.getLong(SEED, 0), existing)
        }
    }
}
