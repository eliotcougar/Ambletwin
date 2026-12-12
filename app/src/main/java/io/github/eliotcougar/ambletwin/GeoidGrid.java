package io.github.eliotcougar.ambletwin;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

final class GeoidGrid {
    static final String ASSET = "elevation/egm96-centimeters.bin";
    private static final int COLUMNS = 1440;
    private static final int ROWS = 721;

    private final short[] offsets;

    private GeoidGrid(short[] offsets) {
        this.offsets = offsets;
    }

    static GeoidGrid read(InputStream stream) throws IOException {
        try (var input = new DataInputStream(new BufferedInputStream(stream))) {
            short[] offsets = new short[ROWS * COLUMNS];
            for (int i = 0; i < offsets.length; i++) {
                offsets[i] = input.readShort();
            }
            if (input.read() != -1) {
                throw new IOException("Unexpected EGM96 grid size");
            }
            return new GeoidGrid(offsets);
        }
    }

    double offsetMeters(Place point) {
        // The public grid starts at 90°S, 180°W, with a node every 0.25°.
        double x = (GeoCircle.wrapLongitude(point.longitude()) + 180) * 4;
        double y = (point.latitude() + 90) * 4;
        int left = Math.min((int) x, COLUMNS - 1);
        int right = (left + 1) % COLUMNS;
        int south = (int) y;
        int north = Math.min(south + 1, ROWS - 1);
        double lower = interpolate(offsets[south * COLUMNS + left], offsets[south * COLUMNS + right], x - left);
        double upper = interpolate(offsets[north * COLUMNS + left], offsets[north * COLUMNS + right], x - left);
        return interpolate(lower, upper, y - south) / 100;
    }

    static double interpolate(double a, double b, double fraction) {
        return a + (b - a) * fraction;
    }
}
