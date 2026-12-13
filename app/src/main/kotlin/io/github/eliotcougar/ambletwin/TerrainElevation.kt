package io.github.eliotcougar.ambletwin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.util.Arrays
import java.util.Comparator
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

class TerrainElevation {
    private data class Retry(val at: Long, val delay: Long)

    data class Sample(val meanSeaLevel: Double, val ellipsoid: Double)

    private val app: Context
    private val cacheDirectory: File
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler: Handler = Handler(Looper.getMainLooper())
    private val tiles: LruCache<TerrainTile.Key, IntArray> = LruCache(12)
    private val retryAfter: LruCache<TerrainTile.Key, Retry> = LruCache(32)
    private var geoid: GeoidGrid? = null
    private var loading = false
    private @Volatile var closed = false

    constructor(context: Context) {
        app = context.getApplicationContext()
        cacheDirectory = File(app.getCacheDir(), "terrain-v1")
    }

    fun sample(point: Place): Sample? {
        val pixel = TerrainTile.pixelAt(point) ?: return null
        val colors = tiles[pixel.tile]
        if (colors == null) {
            request(pixel.tile)
            return null
        }
        val height = TerrainTile.metersAt(colors, pixel)
        return if (height.isFinite())
            Sample(height, height + (geoid?.offsetMeters(point) ?: return null))
        else null
    }

    fun prefetch(point: Place) {
        val pixel = TerrainTile.pixelAt(point)
        if (pixel != null && tiles[pixel.tile] == null) {
            request(pixel.tile)
        }
    }

    private fun request(key: TerrainTile.Key) {
        val retry = retryAfter[key]
        if (loading || closed || (retry != null && SystemClock.elapsedRealtime() < retry.at)) {
            return
        }
        loading = true
        val model = geoid
        worker.execute({
            var loaded: GeoidGrid
            var colors: IntArray
            try {
                loaded =
                    (if (model == null) GeoidGrid.read(app.getAssets().open(GeoidGrid.ASSET))
                    else model)
                if (model == null) {
                    // The local model is also useful when the first terrain download fails.
                    handler.post({ if (!closed) geoid = loaded })
                }
                colors = loadTile(key)
            } catch (error: Exception) {
                if (error !is IOException && error !is RuntimeException) throw error

                AppLog.d(error, "Terrain elevation is temporarily unavailable")
                handler.post({
                    if (!closed) {
                        loading = false
                        val delay =
                            (if (retry == null) RETRY_DELAY_MS
                            else minOf(retry.delay * 2, MAX_DELAY_MS))
                        retryAfter.put(key, Retry(SystemClock.elapsedRealtime() + delay, delay))
                    }
                })
                return@execute
            }
            handler.post({
                if (!closed) {
                    loading = false
                    tiles.put(key, colors)
                    retryAfter.remove(key)
                }
            })
        })
    }

    private fun loadTile(key: TerrainTile.Key): IntArray {
        val file = File(cacheDirectory, key.x.toString() + "-" + key.y + ".png")
        if (file.isFile() && file.length() <= MAX_TILE_BYTES) {
            try {
                val pixels = decode(Files.readAllBytes(file.toPath()))
                file.setLastModified(System.currentTimeMillis())
                return pixels
            } catch (ignored: IOException) {
                // Re-download a missing or incomplete cache entry.
            }
        }
        val bytes = download(key)
        val pixels = decode(bytes)
        if (!closed) {
            cache(file, bytes)
        }
        return pixels
    }

    private fun cache(file: File, bytes: ByteArray) {
        if (!cacheDirectory.isDirectory() && !cacheDirectory.mkdirs()) {
            return
        }
        try {
            val temp = File.createTempFile("tile-", ".part", cacheDirectory)
            try {
                Files.write(temp.toPath(), bytes)
                if (!temp.renameTo(file)) {
                    return
                }
            } finally {
                temp.delete()
            }
            val cached = cacheDirectory.listFiles({ dir, name -> name.endsWith(".png") })
            if (cached != null && cached.size > DISK_TILES) {
                Arrays.sort(cached, Comparator.comparingLong(File::lastModified))
                for (i in 0 until cached.size - DISK_TILES) {
                    cached[i].delete()
                }
            }
        } catch (error: IOException) {
            AppLog.d(error, "Could not cache the terrain tile")
        }
    }

    fun close() {
        closed = true
        worker.shutdownNow()
        handler.removeCallbacksAndMessages(null)
        tiles.evictAll()
    }

    companion object {
        private const val TILE_URL: String =
            "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/"
        private const val MAX_TILE_BYTES: Int = 512 * 1024
        private const val DISK_TILES: Int = 96
        private const val RETRY_DELAY_MS: Long = 30_000
        private const val MAX_DELAY_MS: Long = 15 * 60_000

        private fun download(key: TerrainTile.Key): ByteArray {
            val url = URL(TILE_URL + TerrainTile.ZOOM + "/" + key.x + "/" + key.y + ".png")
            val connection = (url.openConnection() as HttpsURLConnection)
            connection.setInstanceFollowRedirects(false)
            connection.setConnectTimeout(6000)
            connection.setReadTimeout(6000)
            connection.setRequestProperty(
                "User-Agent",
                "Ambletwin (Android; io.github.eliotcougar.ambletwin)",
            )
            try {
                connection.getInputStream().use { input ->
                    val data = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break

                        if (
                            data.size() + count > MAX_TILE_BYTES ||
                                Thread.currentThread().isInterrupted()
                        ) {
                            throw IOException("Terrain tile download stopped")
                        }
                        data.write(buffer, 0, count)
                    }
                    return data.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }

        private fun decode(png: ByteArray): IntArray {
            val options = BitmapFactory.Options()
            options.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(png, 0, png.size, options)
            if (
                options.outWidth != TerrainTile.SIZE ||
                    options.outHeight != TerrainTile.SIZE ||
                    !"image/png".equals(options.outMimeType)
            ) {
                throw IOException("Unexpected terrain tile format")
            }
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            val tile = BitmapFactory.decodeByteArray(png, 0, png.size, options)
            if (tile == null) {
                throw IOException("Could not decode the terrain tile")
            }
            val pixels = IntArray(TerrainTile.SIZE * TerrainTile.SIZE)
            tile.getPixels(pixels, 0, TerrainTile.SIZE, 0, 0, TerrainTile.SIZE, TerrainTile.SIZE)
            tile.recycle()
            return pixels
        }
    }
}
