package io.github.eliotcougar.ambletwin

import androidx.core.net.toUri
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object AddressSearch {
    private const val NUMBER: String = "([+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+))"
    private val coordinates = Regex("""$NUMBER(?:\s*,\s*|\s+)$NUMBER""")

    fun parseCoordinates(query: String): Place? {
        val (latitude, longitude) =
            coordinates.matchEntire(query.replace('−', '-'))?.destructured ?: return null
        return Place(latitude.toDouble(), longitude.toDouble(), "")
    }

    fun lookup(query: String): List<Result> {
        val uri =
            "https://photon.komoot.io/api/"
                .toUri()
                .buildUpon()
                .appendQueryParameter("q", query)
                .appendQueryParameter("limit", "6")
                .build()
        val connection = URL(uri.toString()).openConnection() as HttpURLConnection
        connection.connectTimeout = 7000
        connection.readTimeout = 7000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
        connection.setRequestProperty(
            "User-Agent",
            "Ambletwin (Android; io.github.eliotcougar.ambletwin)",
        )
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Address search returned HTTP " + connection.responseCode)
            }
            connection.inputStream.bufferedReader().use { reader ->
                val body = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val length = reader.read(buffer)
                    if (length == -1) break

                    body.append(buffer, 0, length)
                    if (body.length > 128_000) {
                        throw IOException("Address search response is too large")
                    }
                }
                return readResults(JSONObject(body.toString()).getJSONArray("features"))
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun readResults(features: JSONArray): List<Result> {
        val results = mutableListOf<Result>()
        for (i in 0 until features.length()) {
            try {
                val feature = features.getJSONObject(i)
                val coordinates = feature.getJSONObject("geometry").getJSONArray("coordinates")
                val properties = feature.getJSONObject("properties")
                val street =
                    (properties.optString("housenumber") + " " + properties.optString("street"))
                        .trim()
                var title = properties.optString("name").trim().ifEmpty { street }
                val details = linkedSetOf<String>()
                details.add(street)
                for (field in arrayOf("city", "county", "state", "postcode", "country")) {
                    details.add(properties.optString(field).trim())
                }
                details.remove("")
                details.remove(title)
                if (title.isEmpty() && details.isNotEmpty()) {
                    title = details.first()
                    details.remove(title)
                }
                val place = Place(coordinates.getDouble(1), coordinates.getDouble(0), title)
                results.add(Result(place, details.joinToString(", ")))
            } catch (ignored: Exception) {
                if (ignored !is JSONException && ignored !is IllegalArgumentException) throw ignored

                // A malformed feature does not prevent showing the other results.
            }
        }
        return results
    }

    data class Result(val place: Place, val details: String)
}
