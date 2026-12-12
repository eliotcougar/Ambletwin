package io.github.eliotcougar.ambletwin;

import android.content.res.AssetManager;

import java.io.ByteArrayInputStream;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;

final class TimeZoneLookup {
    private static final String ASSET = "timezone/tzraster.bin";
    private static final int HEADER_SIZE = 32;
    private static final int MAGIC = 0x4250545A; // BPTZ
    private static final int UNKNOWN_ZONE = 0xFFFF;

    private static final int ROWS_PER_BLOCK = 256;
    private static final int MAX_BLOCKS = 8;
    private static final java.util.LinkedHashMap<Integer, byte[]> blocks =
            new java.util.LinkedHashMap<>(MAX_BLOCKS, .75f, true);
    private static Index index;

    private record Index(int width, String[] zones, int[] rows, int dataOffset) {
        int row(double latitude) {
            return Math.min(rows.length - 1, (int) ((90 - latitude) / 180 * rows.length));
        }
    }

    private TimeZoneLookup() {}

    static synchronized String forPlace(AssetManager assets, Place place) throws IOException {
        if (index == null) {
            try (var input = new DataInputStream(new BufferedInputStream(assets.open(ASSET)))) {
                index = readIndex(input);
            }
        }
        int row = index.row(place.latitude());
        int first = row / ROWS_PER_BLOCK * ROWS_PER_BLOCK;
        byte[] bytes = blocks.get(first);
        int start = index.rows()[first];
        if (bytes == null) {
            try (var input = new DataInputStream(assets.open(ASSET, AssetManager.ACCESS_STREAMING))) {
                int end = first + ROWS_PER_BLOCK;
                int length = end < index.rows().length ? index.rows()[end] - start : input.available() - start;
                if (length <= 0 || length > 4 * 1024 * 1024) throw new IOException("Invalid raster block");
                skip(input, start);
                bytes = new byte[length];
                input.readFully(bytes);
            }
            if (blocks.size() == MAX_BLOCKS) blocks.remove(blocks.keySet().iterator().next());
            blocks.put(first, bytes);
        }
        int offset = index.rows()[row] - start;
        try (var data = new DataInputStream(new ByteArrayInputStream(bytes, offset, bytes.length - offset))) {
            return lookup(data, index, place.longitude());
        }
    }

    static String readZone(DataInputStream input, double latitude, double longitude) throws IOException {
        Index index = readIndex(input);
        skip(input, index.rows()[index.row(latitude)] - index.dataOffset());
        return lookup(input, index, longitude);
    }

    private static Index readIndex(DataInputStream input) throws IOException {
        if (input.readInt() != MAGIC || input.readUnsignedShort() != 1) {
            throw new IOException("Unsupported time-zone raster");
        }
        input.readUnsignedShort(); // Reserved
        int width = input.readInt();
        int height = input.readInt();
        int zoneCount = input.readUnsignedShort();
        input.readUnsignedShort(); // Reserved
        int paletteOffset = input.readInt();
        int rowIndexOffset = input.readInt();
        int runsOffset = input.readInt();
        if (width <= 0 || height <= 0 || zoneCount == 0 || paletteOffset < HEADER_SIZE
                || rowIndexOffset < paletteOffset || (long) rowIndexOffset + 4L * height > runsOffset) {
            throw new IOException("Invalid time-zone raster header");
        }

        skip(input, paletteOffset - HEADER_SIZE);
        int position = paletteOffset;
        String[] zones = new String[zoneCount];
        for (int i = 0; i < zoneCount; i++) {
            int length = input.readUnsignedShort();
            position += Short.BYTES;
            if (length == 0 || length > rowIndexOffset - position) {
                throw new IOException("Invalid time-zone identifier length");
            }
            byte[] name = new byte[length];
            input.readFully(name);
            zones[i] = new String(name, StandardCharsets.UTF_8);
            position += length;
        }

        skip(input, rowIndexOffset - position);
        int[] rows = new int[height];
        for (int i = 0; i < height; i++) {
            long offset = (long) runsOffset + input.readInt();
            if (offset < runsOffset || offset > Integer.MAX_VALUE || (i > 0 && offset < rows[i - 1])) {
                throw new IOException("Invalid time-zone raster row offset");
            }
            rows[i] = (int) offset;
        }
        return new Index(width, zones, rows, rowIndexOffset + Integer.BYTES * height);
    }

    private static String lookup(DataInputStream input, Index index, double longitude) throws IOException {
        int width = index.width();
        String[] zones = index.zones();
        int column = Math.min(width - 1, (int) ((longitude + 180) / 360 * width));
        int endColumn = 0;
        while (endColumn <= column) {
            int length = readRunLength(input);
            int zoneIndex = input.readUnsignedShort();
            if (length <= 0 || length > width - endColumn) {
                throw new IOException("Invalid time-zone raster run");
            }
            endColumn += length;
            if (column < endColumn) {
                if (zoneIndex == UNKNOWN_ZONE) {
                    return null;
                }
                if (zoneIndex >= zones.length) {
                    throw new IOException("Invalid time-zone raster palette index");
                }
                try {
                    return ZoneId.of(zones[zoneIndex]).getId();
                } catch (DateTimeException unavailableOnDevice) {
                    return null;
                }
            }
        }
        return null;
    }

    private static int readRunLength(DataInputStream input) throws IOException {
        int length = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int part = input.readUnsignedByte();
            length |= (part & 0x7F) << shift;
            if ((part & 0x80) == 0) {
                return length;
            }
        }
        throw new IOException("Invalid time-zone raster run length");
    }

    private static void skip(DataInputStream input, int byteCount) throws IOException {
        if (byteCount < 0 || input.skipBytes(byteCount) != byteCount) {
            throw new EOFException("Invalid time-zone raster offset");
        }
    }
}
