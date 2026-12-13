package io.github.eliotcougar.ambletwin

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

data class Place(val latitude: Double, val longitude: Double, val label: String) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Invalid coordinates" }
    }

    fun coordinates(): String = String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude)

    fun title(context: Context): String =
        if (label.isEmpty()) context.getString(R.string.selected_location) else label

    fun sameCoordinates(other: Place?): Boolean =
        other != null && latitude == other.latitude && longitude == other.longitude

    fun writeTo(editor: SharedPreferences.Editor) {
        editor
            .putLong("latitude", latitude.toRawBits())
            .putLong("longitude", longitude.toRawBits())
            .putString("label", label)
    }

    companion object {
        fun preferences(context: Context): SharedPreferences =
            context.getSharedPreferences("ambletwin", Context.MODE_PRIVATE)

        fun load(context: Context): Place? {
            val preferences = preferences(context)
            if (!preferences.contains("latitude")) {
                return null
            }
            return Place(
                Double.fromBits(preferences.getLong("latitude", 0)),
                Double.fromBits(preferences.getLong("longitude", 0)),
                preferences.getString("label", "").orEmpty(),
            )
        }
    }
}
