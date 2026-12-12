package io.github.eliotcougar.ambletwin;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AddressSearch {
    private static final String NUMBER = "([+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+))";
    private static final Pattern COORDINATES = Pattern.compile(
            "^" + NUMBER + "(?:\\s*,\\s*|\\s+)" + NUMBER + "$");

    private AddressSearch() {}

    static Place parseCoordinates(String query) {
        Matcher matcher = COORDINATES.matcher(query.replace('−', '-'));
        if (!matcher.matches()) {
            return null;
        }
        return new Place(Double.parseDouble(matcher.group(1)),
                Double.parseDouble(matcher.group(2)), "");
    }

    static List<Result> lookup(String query) throws IOException, JSONException {
        Uri uri = Uri.parse("https://photon.komoot.io/api/").buildUpon()
                .appendQueryParameter("q", query)
                .appendQueryParameter("limit", "6")
                .build();
        HttpURLConnection connection = (HttpURLConnection) new URL(uri.toString()).openConnection();
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(7000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag());
        connection.setRequestProperty("User-Agent", "Ambletwin (Android; io.github.eliotcougar.ambletwin)");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("Address search returned HTTP " + connection.getResponseCode());
            }
            try (var reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder body = new StringBuilder();
                char[] buffer = new char[4096];
                for (int length; (length = reader.read(buffer)) != -1; ) {
                    body.append(buffer, 0, length);
                    if (body.length() > 128_000) {
                        throw new IOException("Address search response is too large");
                    }
                }
                return readResults(new JSONObject(body.toString()).getJSONArray("features"));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static List<Result> readResults(JSONArray features) {
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < features.length(); i++) {
            try {
                JSONObject feature = features.getJSONObject(i);
                JSONArray coordinates = feature.getJSONObject("geometry").getJSONArray("coordinates");
                JSONObject properties = feature.getJSONObject("properties");
                String street = (properties.optString("housenumber") + " "
                        + properties.optString("street")).trim();
                String title = properties.optString("name").trim();
                if (title.isEmpty()) {
                    title = street;
                }
                Set<String> details = new LinkedHashSet<>();
                details.add(street);
                for (String field : new String[]{"city", "county", "state", "postcode", "country"}) {
                    details.add(properties.optString(field).trim());
                }
                details.remove("");
                details.remove(title);
                if (title.isEmpty() && !details.isEmpty()) {
                    title = details.iterator().next();
                    details.remove(title);
                }
                Place place = new Place(coordinates.getDouble(1), coordinates.getDouble(0), title);
                results.add(new Result(place, String.join(", ", details)));
            } catch (JSONException | IllegalArgumentException ignored) {
                // A malformed feature does not prevent showing the other results.
            }
        }
        return results;
    }

    record Result(Place place, String details) {}
}
