package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

final class TerrainElevation {
    private static final String TAG = "Ambletwin";
    private static final String TILE_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/";
    private static final int MAX_TILE_BYTES = 512 * 1024;
    private static final int DISK_TILES = 96;
    private static final long RETRY_DELAY_MS = 30_000;
    private static final long MAX_DELAY_MS = 15 * 60_000;
    private record Retry(long at, long delay) {}

    record Sample(double meanSeaLevel, double ellipsoid) {}

    private final Context app;
    private final File cacheDirectory;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LruCache<TerrainTile.Key, int[]> tiles = new LruCache<>(12);
    private final LruCache<TerrainTile.Key, Retry> retryAfter = new LruCache<>(32);
    private GeoidGrid geoid;
    private boolean loading;
    private volatile boolean closed;

    TerrainElevation(Context context) {
        app = context.getApplicationContext();
        cacheDirectory = new File(app.getCacheDir(), "terrain-v1");
    }

    Sample sample(Place point) {
        TerrainTile.Pixel pixel = TerrainTile.pixelAt(point);
        if (pixel == null) {
            return null;
        }
        int[] colors = tiles.get(pixel.tile());
        if (colors == null) {
            request(pixel.tile());
            return null;
        }
        double height = TerrainTile.metersAt(colors, pixel);
        return Double.isFinite(height) ? new Sample(height, height + geoid.offsetMeters(point)) : null;
    }

    void prefetch(Place point) {
        TerrainTile.Pixel pixel = TerrainTile.pixelAt(point);
        if (pixel != null && tiles.get(pixel.tile()) == null) {
            request(pixel.tile());
        }
    }

    private void request(TerrainTile.Key key) {
        Retry retry = retryAfter.get(key);
        if (loading || closed || (retry != null && SystemClock.elapsedRealtime() < retry.at())) {
            return;
        }
        loading = true;
        GeoidGrid model = geoid;
        worker.execute(() -> {
            GeoidGrid loaded;
            int[] colors;
            try {
                loaded = model == null ? GeoidGrid.read(app.getAssets().open(GeoidGrid.ASSET)) : model;
                if (model == null) {
                    // The local model is also useful when the first terrain download fails.
                    handler.post(() -> {
                        if (!closed) geoid = loaded;
                    });
                }
                colors = loadTile(key);
            } catch (IOException | RuntimeException error) {
                Log.d(TAG, "Terrain elevation is temporarily unavailable", error);
                handler.post(() -> {
                    if (!closed) {
                        loading = false;
                        long delay = retry == null ? RETRY_DELAY_MS : Math.min(retry.delay() * 2, MAX_DELAY_MS);
                        retryAfter.put(key, new Retry(SystemClock.elapsedRealtime() + delay, delay));
                    }
                });
                return;
            }
            handler.post(() -> {
                if (!closed) {
                    loading = false;
                    tiles.put(key, colors);
                    retryAfter.remove(key);
                }
            });
        });
    }

    private int[] loadTile(TerrainTile.Key key) throws IOException {
        File file = new File(cacheDirectory, key.x() + "-" + key.y() + ".png");
        if (file.isFile() && file.length() <= MAX_TILE_BYTES) {
            try {
                int[] pixels = decode(Files.readAllBytes(file.toPath()));
                file.setLastModified(System.currentTimeMillis());
                return pixels;
            } catch (IOException ignored) {
                // Re-download a missing or incomplete cache entry.
            }
        }
        byte[] bytes = download(key);
        int[] pixels = decode(bytes);
        if (!closed) {
            cache(file, bytes);
        }
        return pixels;
    }

    private static byte[] download(TerrainTile.Key key) throws IOException {
        URL url = new URL(TILE_URL + TerrainTile.ZOOM + "/" + key.x() + "/" + key.y() + ".png");
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(6000);
        connection.setRequestProperty("User-Agent", "Ambletwin (Android; io.github.eliotcougar.ambletwin)");
        try (var input = connection.getInputStream()) {
            var data = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1; ) {
                if (data.size() + count > MAX_TILE_BYTES || Thread.currentThread().isInterrupted()) {
                    throw new IOException("Terrain tile download stopped");
                }
                data.write(buffer, 0, count);
            }
            return data.toByteArray();
        } finally {
            connection.disconnect();
        }
    }

    private static int[] decode(byte[] png) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(png, 0, png.length, options);
        if (options.outWidth != TerrainTile.SIZE || options.outHeight != TerrainTile.SIZE
                || !"image/png".equals(options.outMimeType)) {
            throw new IOException("Unexpected terrain tile format");
        }
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap tile = BitmapFactory.decodeByteArray(png, 0, png.length, options);
        if (tile == null) {
            throw new IOException("Could not decode the terrain tile");
        }
        int[] pixels = new int[TerrainTile.SIZE * TerrainTile.SIZE];
        tile.getPixels(pixels, 0, TerrainTile.SIZE, 0, 0, TerrainTile.SIZE, TerrainTile.SIZE);
        tile.recycle();
        return pixels;
    }

    private void cache(File file, byte[] bytes) {
        if (!cacheDirectory.isDirectory() && !cacheDirectory.mkdirs()) {
            return;
        }
        try {
            File temp = File.createTempFile("tile-", ".part", cacheDirectory);
            try {
                Files.write(temp.toPath(), bytes);
                if (!temp.renameTo(file)) {
                    return;
                }
            } finally {
                temp.delete();
            }
            File[] cached = cacheDirectory.listFiles((dir, name) -> name.endsWith(".png"));
            if (cached != null && cached.length > DISK_TILES) {
                Arrays.sort(cached, Comparator.comparingLong(File::lastModified));
                for (int i = 0; i < cached.length - DISK_TILES; i++) {
                    cached[i].delete();
                }
            }
        } catch (IOException error) {
            Log.d(TAG, "Could not cache the terrain tile", error);
        }
    }

    void close() {
        closed = true;
        worker.shutdownNow();
        handler.removeCallbacksAndMessages(null);
        tiles.evictAll();
    }
}
