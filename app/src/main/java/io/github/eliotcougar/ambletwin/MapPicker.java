package io.github.eliotcougar.ambletwin;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PointF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapLibreMapOptions;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.Property;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.MultiLineString;
import org.maplibre.geojson.Point;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

@SuppressLint("ViewConstructor") // Created in code with map state and selection callbacks.
final class MapPicker extends FrameLayout {
    private static final String MAP_STYLE = "https://tiles.openfreemap.org/styles/liberty";
    private static final double MAX_MAP_LATITUDE = 85.05112878;
    private static final double PLACE_ZOOM = 15;
    private static final int TILE_PIXELS = 512;
    static final int WEEK_COLOR = 0xFF5345C2;
    private static final String WEEK_SOURCE = "ambletwin-week";
    private static final String ROUTE_SOURCE = "ambletwin-route";
    private static final String WALK_SOURCE = "ambletwin-radius-walk";

    final MapView view;
    private final RadiusOverlay radiusOverlay;
    private final SavedLocationOverlay savedLocations;
    private final ImageView marker;
    private final TextView endMarker;
    private final View currentPoint;
    private MapLibreMap map;
    private MockTarget selected;
    private Place mockPoint;
    private GeoCircle.Arc radiusPath;
    private List<Place> radiusLine;
    private boolean centerWhenReady;
    private boolean editingRoute;
    private Place previewStart;
    private Place previewEnd;
    private RoadRoute previewRoute;
    private WeekPaths weekPaths;
    private boolean fitWeekWhenReady;

    @SuppressLint("RtlHardcoded") // The marker is positioned in map coordinates from the left edge.
    MapPicker(Context context, Bundle state, MockTarget initialSelection,
              Consumer<Place> onPick, java.util.function.Predicate<List<String>> onMarker, Consumer<Boolean> onError) {
        super(context);
        MapLibre.getInstance(context);
        selected = initialSelection;
        centerWhenReady = initialSelection != null && initialSelection.route() != null;
        MapLibreMapOptions options = MapLibreMapOptions.createFromAttributes(context)
                .textureMode(true)
                .logoEnabled(false)
                .attributionEnabled(false)
                .compassEnabled(false)
                .rotateGesturesEnabled(false)
                .tiltGesturesEnabled(false)
                .camera(new CameraPosition.Builder()
                        .target(initialSelection == null ? new LatLng(25, 0) : mapPoint(initialSelection.center()))
                        .zoom(initialSelection == null ? 1.5 : selectionZoom(initialSelection))
                        .build());
        view = new MapView(context, options);
        view.setId(R.id.map);
        addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        view.onCreate(state);

        radiusOverlay = new RadiusOverlay(context);
        radiusOverlay.select(initialSelection);
        addView(radiusOverlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        savedLocations = new SavedLocationOverlay(context);
        addView(savedLocations, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        marker = new ImageView(context);
        marker.setImageResource(R.drawable.ic_pin);
        marker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(marker, new LayoutParams(dp(38), dp(46), Gravity.TOP | Gravity.LEFT));
        marker.setVisibility(INVISIBLE);

        endMarker = new TextView(context);
        endMarker.setText(R.string.route_destination_marker);
        endMarker.setGravity(Gravity.CENTER);
        endMarker.setTextColor(0xFFFFFFFF);
        endMarker.setTextSize(14);
        GradientDrawable endDot = new GradientDrawable();
        endDot.setShape(GradientDrawable.OVAL);
        endDot.setColor(0xFF16664E);
        endDot.setStroke(dp(2), 0xFFFFFFFF);
        endMarker.setBackground(endDot);
        endMarker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        endMarker.setVisibility(INVISIBLE);
        addView(endMarker, new LayoutParams(dp(28), dp(28), Gravity.TOP | Gravity.LEFT));

        currentPoint = new View(context);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xFFCF570E);
        dot.setStroke(dp(2), 0xFFFFFFFF);
        currentPoint.setBackground(dot);
        currentPoint.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        currentPoint.setVisibility(INVISIBLE);
        addView(currentPoint, new LayoutParams(dp(16), dp(16), Gravity.TOP | Gravity.LEFT));

        view.addOnDidFailLoadingMapListener(error -> onError.accept(true));
        view.getMapAsync(readyMap -> {
            map = readyMap;
            map.addOnCameraMoveListener(this::positionMapOverlays);
            map.addOnCameraIdleListener(this::positionMapOverlays);
            map.addOnMapClickListener(point -> {
                var hits = savedLocations.at(map, point);
                if (!hits.isEmpty() && onMarker.test(hits)) return true;
                onPick.accept(new Place(point.getLatitude(), point.wrap().getLongitude(), ""));
                return true;
            });
            if (centerWhenReady) {
                centerWhenReady = false;
                recenter();
            }
            positionMapOverlays();
            loadStyle(onError);
        });
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> positionMapOverlays());
    }

    void loadStyle(Consumer<Boolean> onError) {
        if (map != null) {
            onError.accept(false);
            savedLocations.resetStyle();
            map.setStyle(new Style.Builder().fromUri(MAP_STYLE), style -> {
                addPathLayers(style, WEEK_SOURCE, WEEK_COLOR, 3.5f);
                addPathLayers(style, ROUTE_SOURCE, 0xFF16664E, 5f);
                addPathLayers(style, WALK_SOURCE, 0xFFCF570E, 3.5f);
                savedLocations.install(style);
                drawWeek();
                drawRoute();
                drawRadiusPath();
                positionMapOverlays();
            });
        }
    }

    private static void addPathLayers(Style style, String source, int color, float width) {
        style.addSource(new GeoJsonSource(source));
        style.addLayer(new LineLayer(source + "-outline", source).withProperties(
                PropertyFactory.lineColor(0xFFFFFFFF), PropertyFactory.lineWidth(width + 3),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)));
        style.addLayer(new LineLayer(source + "-line", source).withProperties(
                PropertyFactory.lineColor(color), PropertyFactory.lineWidth(width),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)));
    }

    void showSavedLocations(List<LocationLibrary.Entry> locations) {
        savedLocations.setLocations(locations);
    }

    void setDisplayedLocationId(String id) {
        savedLocations.setSelectedId(id);
    }

    void select(MockTarget target, boolean center) {
        RoadRoute before = shownRoute();
        if (target == null ? selected != null : !target.sameArea(selected)) {
            radiusOverlay.select(target);
            mockPoint = null;
            setRadiusPath(null);
        }
        selected = target;
        if (shownRoute() != before) {
            drawRoute();
        }
        if (map == null) {
            centerWhenReady = center && target != null;
        } else if (center && target != null) {
            if (target.route() != null) {
                fitRoute(target.route());
            } else {
                centerOnSelection(selectionZoom(target));
            }
        }
        positionMarker();
    }

    void previewRoute(Place start, Place end, RoadRoute route, Place focus) {
        RoadRoute before = shownRoute();
        boolean hideRadiusLine = !editingRoute && radiusLine != null;
        editingRoute = true;
        if (hideRadiusLine) {
            drawRadiusPath();
        }
        previewStart = start;
        previewEnd = end;
        previewRoute = route;
        radiusOverlay.select(null);
        if (before != route) {
            drawRoute();
        }
        if (map == null) {
            centerWhenReady = true;
        } else if (route != null) {
            fitRoute(route);
        } else if (focus != null) {
            map.easeCamera(CameraUpdateFactory.newLatLngZoom(mapPoint(focus), PLACE_ZOOM));
        }
        positionMarker();
    }

    void endRoutePreview() {
        editingRoute = false;
        previewStart = null;
        previewEnd = null;
        previewRoute = null;
        radiusOverlay.select(selected);
        drawRoute();
        drawRadiusPath();
        positionMarker();
    }

    void showMockPoint(Place point, GeoCircle.Arc path) {
        mockPoint = point;
        setRadiusPath(path);
        positionMarker();
    }

    private void setRadiusPath(GeoCircle.Arc path) {
        if (radiusPath == path) {
            return;
        }
        radiusPath = path;
        radiusLine = null;
        if (path != null && path.meters() > 0) {
            // Subdivide geodesics to keep long walking segments aligned with the projected path.
            int segments = Math.max(1, (int) Math.ceil(path.meters() / 100_000));
            radiusLine = new ArrayList<>(segments + 1);
            radiusLine.add(path.start());
            for (int i = 1; i < segments; i++) {
                radiusLine.add(path.pointAt(path.meters() * i / segments));
            }
            radiusLine.add(path.end());
        }
        drawRadiusPath();
    }

    void recenter() {
        if (map == null) {
            return;
        }
        RoadRoute route = shownRoute();
        if (route != null) {
            fitRoute(route);
        } else if (editingRoute) {
            Place point = previewStart == null ? previewEnd : previewStart;
            if (point != null) {
                map.easeCamera(CameraUpdateFactory.newLatLngZoom(mapPoint(point), PLACE_ZOOM));
            }
        } else if (radiusLine != null) {
            fitPath(radiusLine);
        } else if (selected != null) {
            centerOnSelection(selected.isRadius() ? selectionZoom(selected)
                    : Math.max(map.getCameraPosition().zoom, 11));
        }
    }

    private RoadRoute shownRoute() {
        return editingRoute ? previewRoute : selected == null ? null : selected.route();
    }

    private void drawRoute() {
        RoadRoute route = shownRoute();
        drawPath(ROUTE_SOURCE, route == null ? null : route.points());
    }

    private void drawRadiusPath() {
        drawPath(WALK_SOURCE, editingRoute ? null : radiusLine);
    }

    record WeekPaths(MultiLineString lines, LatLngBounds bounds) {
        // Decode each distinct road on the preview worker. Never join separate drives.
        static WeekPaths build(List<RoadRoute> routes) {
            if (routes.isEmpty()) return null;
            List<List<Point>> lines = new ArrayList<>();
            List<List<Place>> paths = new ArrayList<>();
            for (RoadRoute route : routes) {
                if (Thread.currentThread().isInterrupted()) return null;
                List<Place> path = route.previewPoints();
                paths.add(path);
                appendPath(lines, path);
            }
            return new WeekPaths(MultiLineString.fromLngLats(lines), pathBounds(paths));
        }
    }

    void showWeek(WeekPaths paths, boolean fit) {
        weekPaths = paths;
        fitWeekWhenReady = paths != null && fit;
        drawWeek();
    }

    private void drawWeek() {
        setLines(WEEK_SOURCE, weekPaths == null ? null : weekPaths.lines());
        if (fitWeekWhenReady) fitWeek();
    }

    void fitWeek() {
        if (weekPaths == null) return;
        fitWeekWhenReady = map == null || map.getStyle() == null;
        if (!fitWeekWhenReady) fitBounds(weekPaths.bounds(), true);
    }

    private void drawPath(String sourceId, List<Place> path) {
        if (map == null || map.getStyle() == null) return;
        List<List<Point>> lines = new ArrayList<>();
        if (path != null) appendPath(lines, path);
        setLines(sourceId, path == null ? null : MultiLineString.fromLngLats(lines));
    }

    private void setLines(String sourceId, MultiLineString lines) {
        if (map == null || map.getStyle() == null) return;
        GeoJsonSource source = map.getStyle().getSourceAs(sourceId);
        if (source == null) return;
        if (lines == null) source.setGeoJson(FeatureCollection.fromFeatures(new Feature[0]));
        else source.setGeoJson(lines);
    }

    private static void appendPath(List<List<Point>> lines, List<Place> path) {
        List<Point> line = new ArrayList<>();
        lines.add(line);
        Place previous = path.get(0);
        line.add(Point.fromLngLat(previous.longitude(), previous.latitude()));
        for (Place point : path.subList(1, path.size())) {
            double delta = point.longitude() - previous.longitude();
            if (Math.abs(delta) > 180) {
                double meridian = delta < 0 ? 180 : -180;
                double longitudeDelta = GeoCircle.wrapLongitude(delta);
                double fraction = longitudeDelta == 0 ? 0 : (meridian - previous.longitude()) / longitudeDelta;
                double latitude = previous.latitude() + (point.latitude() - previous.latitude()) * fraction;
                line.add(Point.fromLngLat(meridian, latitude));
                line = new ArrayList<>();
                lines.add(line);
                line.add(Point.fromLngLat(-meridian, latitude));
            }
            line.add(Point.fromLngLat(point.longitude(), point.latitude()));
            previous = point;
        }
    }

    private void fitRoute(RoadRoute route) {
        fitPath(route.points());
    }

    private void fitPath(List<Place> path) {
        fitBounds(pathBounds(List.of(path)), false);
    }

    private static LatLngBounds pathBounds(List<List<Place>> paths) {
        LatLng first = mapPoint(paths.get(0).get(0));
        double north = first.getLatitude(), south = north;
        double west = first.getLongitude(), east = west;
        for (List<Place> path : paths) {
            // Unwrap each independent road near the current bounds, including date line crossings.
            double longitude = (west + east) / 2;
            for (Place point : path) {
                double latitude = Math.min(MAX_MAP_LATITUDE, Math.max(-MAX_MAP_LATITUDE, point.latitude()));
                north = Math.max(north, latitude);
                south = Math.min(south, latitude);
                longitude += GeoCircle.wrapLongitude(point.longitude() - longitude);
                west = Math.min(west, longitude);
                east = Math.max(east, longitude);
            }
        }
        return LatLngBounds.from(north, east, south, west);
    }

    private void fitBounds(LatLngBounds bounds, boolean week) {
        int side = Math.min(dp(68), getWidth() / 5);
        int top = week ? Math.min(dp(256), getHeight() / 3) : Math.min(dp(160), getHeight() / 4);
        int bottom = Math.min(dp(285), getHeight() / 3);
        map.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom));
    }

    void zoom(boolean in) {
        if (map != null) {
            map.easeCamera(in ? CameraUpdateFactory.zoomIn() : CameraUpdateFactory.zoomOut());
        }
    }

    private void centerOnSelection(double zoom) {
        if (map != null && selected != null) {
            map.easeCamera(CameraUpdateFactory.newLatLngZoom(mapPoint(selected.center()), zoom));
        }
    }

    private double selectionZoom(MockTarget target) {
        if (!target.isRadius()) {
            return PLACE_ZOOM;
        }
        var metrics = getResources().getDisplayMetrics();
        int width = getWidth() > 0 ? getWidth() : metrics.widthPixels;
        int height = getHeight() > 0 ? getHeight() : metrics.heightPixels;
        double span = Math.min(width * 0.80, height * 0.48) / metrics.density;
        double circumference = 2 * GeoCircle.HALF_CIRCUMFERENCE_METERS
                * Math.cos(Math.toRadians(mapPoint(target.center()).getLatitude()));
        double zoom = Math.log(span * circumference / (TILE_PIXELS * 2.0 * target.radiusMeters()))
                / Math.log(2);
        return Math.max(0, Math.min(19, zoom));
    }

    private void positionMapOverlays() {
        positionMarker();
        if (map != null) {
            savedLocations.align(map.getProjection(), worldPixels());
        }
    }

    private float worldPixels() {
        return (float) (TILE_PIXELS * view.getPixelRatio() * Math.pow(2, map.getCameraPosition().zoom));
    }

    private void positionMarker() {
        if (map == null) {
            marker.setVisibility(INVISIBLE);
            endMarker.setVisibility(INVISIBLE);
            currentPoint.setVisibility(INVISIBLE);
            return;
        }
        var projection = map.getProjection();
        RoadRoute route = shownRoute();
        Place start = route != null ? route.first() : editingRoute ? previewStart
                : selected == null ? null : selected.center();
        Place end = route != null ? route.last() : editingRoute ? previewEnd : null;
        marker.setVisibility(start == null ? INVISIBLE : VISIBLE);
        if (start != null) {
            PointF point = projection.toScreenLocation(mapPoint(start));
            marker.setTranslationX(point.x - dp(19));
            marker.setTranslationY(point.y - dp(44));
        }
        endMarker.setVisibility(end == null ? INVISIBLE : VISIBLE);
        if (end != null) {
            PointF point = projection.toScreenLocation(mapPoint(end));
            endMarker.setTranslationX(point.x - dp(14));
            endMarker.setTranslationY(point.y - dp(14));
        }
        Place anchor = radiusOverlay.anchor();
        if (anchor != null) {
            radiusOverlay.align(projection.toScreenLocation(mapPoint(anchor)), worldPixels());
        }
        currentPoint.setVisibility(mockPoint == null || editingRoute ? INVISIBLE : VISIBLE);
        if (mockPoint != null && !editingRoute) {
            PointF active = projection.toScreenLocation(mapPoint(mockPoint));
            currentPoint.setTranslationX(active.x - dp(8));
            currentPoint.setTranslationY(active.y - dp(8));
        }
    }

    static LatLng mapPoint(Place place) {
        double latitude = Math.min(MAX_MAP_LATITUDE, Math.max(-MAX_MAP_LATITUDE, place.latitude()));
        return new LatLng(latitude, place.longitude());
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
