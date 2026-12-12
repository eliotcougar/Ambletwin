package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

record Place(double latitude, double longitude, String label) {
    Place {
        if (!Double.isFinite(latitude) || Math.abs(latitude) > 90
                || !Double.isFinite(longitude) || Math.abs(longitude) > 180) {
            throw new IllegalArgumentException("Invalid coordinates");
        }
    }

    String coordinates() {
        return String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude);
    }

    String title(Context context) {
        return label.isEmpty() ? context.getString(R.string.selected_location) : label;
    }

    boolean sameCoordinates(Place other) {
        return other != null && latitude == other.latitude && longitude == other.longitude;
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("ambletwin", Context.MODE_PRIVATE);
    }

    static Place load(Context context) {
        SharedPreferences preferences = preferences(context);
        if (!preferences.contains("latitude")) {
            return null;
        }
        return new Place(
                Double.longBitsToDouble(preferences.getLong("latitude", 0)),
                Double.longBitsToDouble(preferences.getLong("longitude", 0)),
                preferences.getString("label", ""));
    }

    void writeTo(SharedPreferences.Editor editor) {
        editor
                .putLong("latitude", Double.doubleToRawLongBits(latitude))
                .putLong("longitude", Double.doubleToRawLongBits(longitude))
                .putString("label", label);
    }
}
