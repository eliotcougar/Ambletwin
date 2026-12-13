package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONException
import org.json.JSONObject

data class MockTarget
@JvmOverloads
constructor(val center: Place, val radiusMeters: Int, val route: RoadRoute? = null) {

    init {
        if (
            radiusMeters < 0 ||
                radiusMeters > MAX_RADIUS_METERS ||
                (route != null && (radiusMeters != 0 || !center.sameCoordinates(route.first)))
        ) {
            throw IllegalArgumentException("Invalid target geometry")
        }
    }

    fun isRadius(): Boolean = radiusMeters > 0

    fun sameArea(other: MockTarget?): Boolean =
        other != null &&
            radiusMeters == other.radiusMeters &&
            center.sameCoordinates(other.center) &&
            route?.id == other.route?.id

    fun writeTo(editor: SharedPreferences.Editor) {
        center.writeTo(editor)
        editor.putInt(RADIUS_METERS, radiusMeters)
        if (route == null) {
            editor.remove(ROUTE)
        } else {
            try {
                editor.putString(ROUTE, route.toJson().toString())
            } catch (error: JSONException) {
                throw IllegalStateException("Could not encode a valid route", error)
            }
        }
    }

    companion object {
        val MAX_RADIUS_METERS: Int = (GeoCircle.HALF_CIRCUMFERENCE_METERS).toInt()
        private const val RADIUS_METERS: String = "selection_radius_m"
        private const val ROUTE: String = "selection_route"

        fun load(context: Context): MockTarget? {
            val center = Place.load(context) ?: return null
            val prefs = Place.preferences(context)
            val savedRoute = prefs.getString(ROUTE, null)
            try {
                val route = savedRoute?.let { RoadRoute.fromJson(JSONObject(it)) }
                return MockTarget(center, prefs.getInt(RADIUS_METERS, 0), route)
            } catch (error: Exception) {
                if (error !is JSONException && error !is IllegalArgumentException) throw error

                AppLog.w(error, "Could not read the selected route")
                return null
            }
        }

        fun clear(editor: SharedPreferences.Editor) {
            editor
                .remove("latitude")
                .remove("longitude")
                .remove("label")
                .remove(RADIUS_METERS)
                .remove(ROUTE)
        }
    }
}
