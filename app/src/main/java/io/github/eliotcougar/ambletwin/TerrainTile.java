package io.github.eliotcougar.ambletwin;

final class TerrainTile {
    static final int ZOOM = 13;
    static final int SIZE = 256;
    private static final int TILES = 1 << ZOOM;
    private static final double MAX_LATITUDE = 85.05112878;

    record Key(int x, int y) {}
    record Pixel(Key tile, double x, double y) {}

    private TerrainTile() {}

    static Pixel pixelAt(Place point) {
        if (Math.abs(point.latitude()) > MAX_LATITUDE) {
            return null;
        }
        double latitude = Math.toRadians(point.latitude());
        double x = (GeoCircle.wrapLongitude(point.longitude()) + 180) / 360 * TILES;
        double mercator = Math.log(Math.tan(latitude) + 1 / Math.cos(latitude));
        double y = (1 - mercator / Math.PI) / 2 * TILES;
        int tileX = Math.min(TILES - 1, (int) x);
        int tileY = Math.min(TILES - 1, Math.max(0, (int) y));
        // Account for pixel centers and use the nearest edge pixel at tile boundaries.
        return new Pixel(new Key(tileX, tileY), limitPixel((x - tileX) * SIZE - 0.5),
                limitPixel((y - tileY) * SIZE - 0.5));
    }

    static double metersAt(int[] colors, Pixel pixel) {
        int left = (int) pixel.x();
        int top = (int) pixel.y();
        int right = Math.min(left + 1, SIZE - 1);
        int bottom = Math.min(top + 1, SIZE - 1);
        double dx = pixel.x() - left;
        double dy = pixel.y() - top;
        double north = GeoidGrid.interpolate(meters(colors[top * SIZE + left]), meters(colors[top * SIZE + right]), dx);
        double south = GeoidGrid.interpolate(meters(colors[bottom * SIZE + left]), meters(colors[bottom * SIZE + right]), dx);
        return GeoidGrid.interpolate(north, south, dy);
    }

    private static double limitPixel(double pixel) {
        return Math.max(0, Math.min(SIZE - 1, pixel));
    }

    private static double meters(int color) {
        double value = (color & 0x00ffffff) / 256.0 - 32768;
        return (color >>> 24) == 0 || value < -11_100 || value > 9000 ? Double.NaN : value;
    }
}
