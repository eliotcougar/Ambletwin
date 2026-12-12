package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.Paint;
import android.graphics.PointF;
import android.view.View;

import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.Projection;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.SymbolLayer;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.Point;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class SavedLocationOverlay extends View {
    private enum Symbol { POINT, RADIUS, ROUTE }

    private record Marker(String id, LatLng coordinate, Symbol symbol) {}

    private final Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final float iconRadius;
    private List<Marker> markers = Collections.emptyList();
    private String selectedId;
    private static final String SOURCE = "ambletwin-saved";
    private static final String LAYER = "ambletwin-markers";
    private GeoJsonSource source;
    private SymbolLayer layer;
    private Projection projection;
    private float worldWidth;

    SavedLocationOverlay(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        iconRadius = 12 * density;
        white.setColor(0xFFFFFFFF);
        background.setColor(0xFF465A61);
        stroke.setColor(0xFFFFFFFF);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(1.5f * density);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setLocations(List<LocationLibrary.Entry> locations) {
        List<Marker> updated = new ArrayList<>(locations.size());
        for (LocationLibrary.Entry entry : locations) {
            MockTarget target = entry.target();
            if (target == null) {
                continue;
            }
            Symbol symbol = target.route() != null ? Symbol.ROUTE : target.isRadius() ? Symbol.RADIUS : Symbol.POINT;
            updated.add(new Marker(entry.id(), MapPicker.mapPoint(target.center()), symbol));
        }
        if (!updated.equals(markers)) {
            markers = updated;
            publish();
        }
    }

    void setSelectedId(String id) {
        if (!Objects.equals(id, selectedId)) {
            selectedId = id;
            filter();
        }
    }

    void resetStyle() {
        source = null;
        layer = null;
        setVisibility(VISIBLE);
    }

    void install(Style style) {
        for (Symbol symbol : Symbol.values()) {
            int size = Math.round(iconRadius * 2);
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            bitmap.setDensity(getResources().getDisplayMetrics().densityDpi);
            drawIcon(new Canvas(bitmap), iconRadius, iconRadius, symbol);
            style.addImage(SOURCE + symbol, bitmap);
        }
        source = new GeoJsonSource(SOURCE);
        style.addSource(source);
        layer = new SymbolLayer(LAYER, SOURCE).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true));
        style.addLayer(layer);
        publish();
        filter();
        setVisibility(INVISIBLE);
    }

    private void publish() {
        if (source == null) {
            invalidate();
            return;
        }
        List<Feature> features = new ArrayList<>(markers.size());
        for (Marker marker : markers) {
            LatLng location = marker.coordinate();
            Feature feature = Feature.fromGeometry(Point.fromLngLat(location.getLongitude(), location.getLatitude()));
            feature.addStringProperty("key", marker.id());
            feature.addStringProperty("icon", SOURCE + marker.symbol());
            features.add(feature);
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features));
    }

    private void filter() {
        if (layer == null) {
            invalidate();
        } else {
            layer.setFilter(Expression.neq(Expression.get("key"), Expression.literal(selectedId == null ? "" : selectedId)));
        }
    }

    List<String> at(MapLibreMap map, LatLng coordinate) {
        PointF tap = map.getProjection().toScreenLocation(coordinate);
        List<String> hits = new ArrayList<>();
        if (layer != null) {
            float edge = 8 * density;
            RectF area = new RectF(tap.x - edge, tap.y - edge, tap.x + edge, tap.y + edge);
            for (Feature feature : map.queryRenderedFeatures(area, LAYER)) {
                String id = feature.getStringProperty("key");
                if (!hits.contains(id) && !id.equals(selectedId)) hits.add(id);
            }
        } else if (projection != null && worldWidth > 0) {
            // Keep the icons usable when the base style is offline.
            for (Marker marker : markers) {
                if (marker.id().equals(selectedId)) continue;
                PointF point = projection.toScreenLocation(marker.coordinate());
                double x = Math.IEEEremainder(point.x - tap.x, worldWidth);
                if (Math.hypot(x, point.y - tap.y) <= 20 * density) hits.add(marker.id());
            }
        }
        return hits;
    }

    void align(Projection projection, float worldWidth) {
        if (layer != null) return;
        this.projection = projection;
        this.worldWidth = worldWidth;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (projection == null || worldWidth <= 0) {
            return;
        }
        float right = getWidth() + iconRadius;
        float bottom = getHeight() + iconRadius;
        for (Marker marker : markers) {
            if (marker.id().equals(selectedId)) {
                continue;
            }
            PointF point = projection.toScreenLocation(marker.coordinate());
            if (point.y < -iconRadius || point.y >= bottom) {
                continue;
            }
            // The map can show multiple world copies with rotation and tilt disabled.
            float firstX = (float) (point.x - Math.floor((point.x + iconRadius) / worldWidth) * worldWidth);
            for (float x = firstX; x < right; x += worldWidth) {
                drawIcon(canvas, x, point.y, marker.symbol());
            }
        }
    }

    private void drawIcon(Canvas canvas, float x, float y, Symbol symbol) {
        canvas.drawCircle(x, y, iconRadius, white);
        canvas.drawCircle(x, y, iconRadius - 1.5f * density, background);
        switch (symbol) {
            case POINT -> canvas.drawCircle(x, y, 3 * density, white);
            case RADIUS -> {
                canvas.drawCircle(x, y, 5 * density, stroke);
                canvas.drawCircle(x, y, 1.5f * density, white);
            }
            case ROUTE -> {
                float startX = x - 4 * density;
                float startY = y + 4 * density;
                float endX = x + 4 * density;
                float endY = y - 4 * density;
                canvas.drawLine(startX, startY, x, endY, stroke);
                canvas.drawLine(x, endY, endX, endY, stroke);
                canvas.drawCircle(startX, startY, 2 * density, white);
                canvas.drawCircle(endX, endY, 2 * density, white);
            }
        }
    }
}
