package io.github.eliotcougar.ambletwin;

import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

final class RoadRouter {
    private static final String ENDPOINT = "https://routing.openstreetmap.de/routed-car/route/v1/driving/";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static long nextRequestTime;

    private RoadRouter() {}

    static RoadRoute generate(Place start, Place end) throws IOException, JSONException, InterruptedException {
        String coordinates = String.format(Locale.ROOT, "%.6f,%.6f;%.6f,%.6f",
                start.longitude(), start.latitude(), end.longitude(), end.latitude());
        var url = new URL(ENDPOINT + coordinates + "?overview=full&geometries=polyline6&generate_hints=false");
        var connection = (HttpsURLConnection) url.openConnection();
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(18_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "Ambletwin (Android; io.github.eliotcougar.ambletwin)");
        try {
            waitForRequestSlot();
            int status = connection.getResponseCode();
            if (status != 400 && status != 200) {
                throw new IOException("Routing server returned HTTP " + status);
            }
            try (var stream = status == 200 ? connection.getInputStream() : connection.getErrorStream()) {
                if (stream == null) {
                    throw new IOException("Routing response was empty");
                }
                var body = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int count; (count = stream.read(buffer)) != -1; ) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException();
                    }
                    if (body.size() + count > MAX_RESPONSE_BYTES) {
                        throw new IOException("Routing response was too large");
                    }
                    body.write(buffer, 0, count);
                }
                JSONObject result = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                String code = result.optString("code");
                if ("NoRoute".equals(code) || "NoSegment".equals(code)) {
                    return null;
                }
                JSONObject route = result.getJSONArray("routes").getJSONObject(0);
                double duration = route.getDouble("duration");
                if (!Double.isFinite(duration) || duration < 0) {
                    throw new IOException("Routing response has an invalid duration");
                }
                if (duration == 0 || route.getDouble("distance") <= 0) {
                    return null;
                }
                return new RoadRoute(start, end, route.getString("geometry"), Math.max(1, Math.round(duration * 1000)));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static synchronized void waitForRequestSlot() throws InterruptedException {
        long delay = nextRequestTime - SystemClock.elapsedRealtime();
        if (delay > 0) {
            Thread.sleep(delay);
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        nextRequestTime = SystemClock.elapsedRealtime() + 1000;
    }
}
