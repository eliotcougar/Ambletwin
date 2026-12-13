package io.github.eliotcougar.ambletwin

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

object RoadRouter {
    private const val ENDPOINT: String =
        "https://routing.openstreetmap.de/routed-car/route/v1/driving/"
    private const val MAX_RESPONSE_BYTES: Int = 2 * 1024 * 1024
    private var nextRequestTime = 0L

    fun generate(start: Place, end: Place): RoadRoute? {
        val coordinates =
            String.format(
                Locale.ROOT,
                "%.6f,%.6f;%.6f,%.6f",
                start.longitude,
                start.latitude,
                end.longitude,
                end.latitude,
            )
        val url =
            URL(ENDPOINT + coordinates + "?overview=full&geometries=polyline6&generate_hints=false")
        val connection = (url.openConnection() as HttpsURLConnection)
        connection.setConnectTimeout(12_000)
        connection.setReadTimeout(18_000)
        connection.setInstanceFollowRedirects(false)
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty(
            "User-Agent",
            "Ambletwin (Android; io.github.eliotcougar.ambletwin)",
        )
        try {
            waitForRequestSlot()
            val status = connection.getResponseCode()
            if (status != 400 && status != 200) {
                throw IOException("Routing server returned HTTP " + status)
            }
            (if (status == 200) connection.getInputStream() else connection.getErrorStream()).use {
                stream ->
                if (stream == null) {
                    throw IOException("Routing response was empty")
                }
                val body = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count == -1) break

                    if (Thread.currentThread().isInterrupted()) {
                        throw InterruptedException()
                    }
                    if (body.size() + count > MAX_RESPONSE_BYTES) {
                        throw IOException("Routing response was too large")
                    }
                    body.write(buffer, 0, count)
                }
                val result = JSONObject(String(body.toByteArray(), StandardCharsets.UTF_8))
                val code = result.optString("code")
                if ("NoRoute".equals(code) || "NoSegment".equals(code)) {
                    return null
                }
                val route = result.getJSONArray("routes").getJSONObject(0)
                val duration = route.getDouble("duration")
                if (!duration.isFinite() || duration < 0) {
                    throw IOException("Routing response has an invalid duration")
                }
                if (duration == 0.0 || route.getDouble("distance") <= 0) {
                    return null
                }
                return RoadRoute(
                    start,
                    end,
                    route.getString("geometry"),
                    maxOf(1, Math.round(duration * 1000)),
                )
            }
        } finally {
            connection.disconnect()
        }
    }

    private @Synchronized fun waitForRequestSlot() {
        val delay = nextRequestTime - SystemClock.elapsedRealtime()
        if (delay > 0) {
            Thread.sleep(delay)
        }
        if (Thread.currentThread().isInterrupted()) {
            throw InterruptedException()
        }
        nextRequestTime = SystemClock.elapsedRealtime() + 1000
    }
}
