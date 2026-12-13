package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

object RouteRun {
    private const val ROUTE: String = "route_run_id"
    private const val BOOT: String = "route_run_boot"
    private const val START: String = "route_run_started"

    fun begin(context: Context, route: RoadRoute, occurrence: String?, boot: Int, now: Long): Long {
        val prefs = Place.preferences(context)
        val key = if (occurrence == null) route.id else "${route.id}:$occurrence"
        val start = prefs.getLong(START, -1)
        if (
            boot >= 0 &&
                prefs.getInt(BOOT, -1) == boot &&
                start >= 0 &&
                start <= now &&
                key.equals(prefs.getString(ROUTE, null))
        ) {
            return start
        }
        prefs.edit {
            putString(ROUTE, key)
            putInt(BOOT, boot)
            putLong(START, now)
        }
        return now
    }

    fun clear(editor: SharedPreferences.Editor) {
        editor.remove(ROUTE).remove(BOOT).remove(START)
    }
}
