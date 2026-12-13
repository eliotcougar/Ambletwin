package io.github.eliotcougar.ambletwin

import android.content.res.AssetManager
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.DateTimeException
import java.time.ZoneId

object TimeZoneLookup {
    private const val ASSET: String = "timezone/tzraster.bin"
    private const val HEADER_SIZE: Int = 32
    private const val MAGIC: Int = 0x4250545A
    // BPTZ
    private const val UNKNOWN_ZONE: Int = 0xFFFF
    private const val ROWS_PER_BLOCK: Int = 256
    private const val MAX_BLOCKS: Int = 8
    private val blocks: LinkedHashMap<Int, ByteArray> = LinkedHashMap(MAX_BLOCKS, .75f, true)
    private var index: Index? = null

    private data class Index(
        val width: Int,
        val zones: Array<String>,
        val rows: IntArray,
        val dataOffset: Int,
    ) {
        fun row(latitude: Double): Int {
            return minOf(rows.size - 1, (((90 - latitude) / 180 * rows.size)).toInt())
        }
    }

    @Synchronized
    fun forPlace(assets: AssetManager, place: Place): String? {
        val index =
            this.index
                ?: DataInputStream(BufferedInputStream(assets.open(ASSET))).use(::readIndex).also {
                    this.index = it
                }
        val row = index.row(place.latitude)
        val first = row / ROWS_PER_BLOCK * ROWS_PER_BLOCK
        var bytes = blocks[first]
        val start = index.rows[first]
        if (bytes == null) {
            DataInputStream(assets.open(ASSET, AssetManager.ACCESS_STREAMING)).use { input ->
                val end = first + ROWS_PER_BLOCK
                val length =
                    (if (end < index.rows.size) index.rows[end] - start
                    else input.available() - start)
                if (length <= 0 || length > 4 * 1024 * 1024)
                    throw IOException("Invalid raster block")
                skip(input, start)
                bytes = ByteArray(length)
                input.readFully(bytes)
            }
            if (blocks.size == MAX_BLOCKS) blocks.remove(blocks.keys.iterator().next())
            blocks[first] = requireNotNull(bytes)
        }
        val offset = index.rows[row] - start
        DataInputStream(ByteArrayInputStream(requireNotNull(bytes), offset, bytes.size - offset))
            .use { data ->
                return lookup(data, index, place.longitude)
            }
    }

    fun readZone(input: DataInputStream, latitude: Double, longitude: Double): String? {
        val index = readIndex(input)
        skip(input, index.rows[index.row(latitude)] - index.dataOffset)
        return lookup(input, index, longitude)
    }

    private fun readIndex(input: DataInputStream): Index {
        if (input.readInt() != MAGIC || input.readUnsignedShort() != 1) {
            throw IOException("Unsupported time-zone raster")
        }
        input.readUnsignedShort() // Reserved
        val width = input.readInt()
        val height = input.readInt()
        val zoneCount = input.readUnsignedShort()
        input.readUnsignedShort() // Reserved
        val paletteOffset = input.readInt()
        val rowIndexOffset = input.readInt()
        val runsOffset = input.readInt()
        if (
            width <= 0 ||
                height <= 0 ||
                zoneCount == 0 ||
                paletteOffset < HEADER_SIZE ||
                rowIndexOffset < paletteOffset ||
                (rowIndexOffset).toLong() + 4L * height > runsOffset
        ) {
            throw IOException("Invalid time-zone raster header")
        }

        skip(input, paletteOffset - HEADER_SIZE)
        var position: Int = paletteOffset
        val zones = Array(zoneCount) { "" }
        for (i in 0 until zoneCount) {
            val length = input.readUnsignedShort()
            position += Short.SIZE_BYTES
            if (length == 0 || length > rowIndexOffset - position) {
                throw IOException("Invalid time-zone identifier length")
            }
            val name = ByteArray(length)
            input.readFully(name)
            zones[i] = String(name, StandardCharsets.UTF_8)
            position += length
        }

        skip(input, rowIndexOffset - position)
        val rows = IntArray(height)
        for (i in 0 until height) {
            val offset = (runsOffset).toLong() + input.readInt()
            if (offset < runsOffset || offset > Int.MAX_VALUE || (i > 0 && offset < rows[i - 1])) {
                throw IOException("Invalid time-zone raster row offset")
            }
            rows[i] = (offset).toInt()
        }
        return Index(width, zones, rows, rowIndexOffset + Int.SIZE_BYTES * height)
    }

    private fun lookup(input: DataInputStream, index: Index, longitude: Double): String? {
        val width = index.width
        val zones = index.zones
        val column = minOf(width - 1, (((longitude + 180) / 360 * width)).toInt())
        var endColumn = 0
        while (endColumn <= column) {
            val length = readRunLength(input)
            val zoneIndex = input.readUnsignedShort()
            if (length <= 0 || length > width - endColumn) {
                throw IOException("Invalid time-zone raster run")
            }
            endColumn += length
            if (column < endColumn) {
                if (zoneIndex == UNKNOWN_ZONE) {
                    return null
                }
                if (zoneIndex >= zones.size) {
                    throw IOException("Invalid time-zone raster palette index")
                }
                try {
                    return ZoneId.of(zones[zoneIndex]).getId()
                } catch (unavailableOnDevice: DateTimeException) {
                    return null
                }
            }
        }
        return null
    }

    private fun readRunLength(input: DataInputStream): Int {
        var length = 0
        for (shift in 0..28 step 7) {
            val part = input.readUnsignedByte()
            length = length or (((part and 0x7F)) shl shift)
            if (((part and 0x80)) == 0) {
                return length
            }
        }
        throw IOException("Invalid time-zone raster run length")
    }

    private fun skip(input: DataInputStream, byteCount: Int) {
        if (byteCount < 0 || input.skipBytes(byteCount) != byteCount) {
            throw EOFException("Invalid time-zone raster offset")
        }
    }
}
