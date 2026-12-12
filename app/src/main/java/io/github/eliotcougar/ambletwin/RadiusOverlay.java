package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.view.View;

final class RadiusOverlay extends View {
    private static final int SEGMENTS = 120;
    private static final double MAX_MAP_LATITUDE = 85.05112878;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path boundary = new Path();
    private final Path copies = new Path();
    private final Path filledArea = new Path();
    private final Matrix screenTransform = new Matrix();
    private Place anchor;
    private PointF screenAnchor;
    private float worldPixels;
    private boolean complement;

    RadiusOverlay(Context context) {
        super(context);
        fillPaint.setColor(0x2E16664E);
        outlinePaint.setColor(0xFF16664E);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void select(MockTarget target) {
        boundary.reset();
        screenAnchor = null;
        if (target == null || !target.isRadius()) {
            anchor = null;
            invalidate();
            return;
        }
        Place center = target.center();
        double angle = target.radiusMeters() / GeoCircle.EARTH_RADIUS_METERS;
        // A cap larger than a hemisphere is the complement of a smaller one at the antipode.
        complement = angle > Math.PI / 2;
        anchor = complement ? new Place(-center.latitude(),
                GeoCircle.wrapLongitude(center.longitude() + 180), "") : center;
        double boundaryAngle = complement ? Math.PI - angle : angle;
        double anchorY = mercatorY(anchor.latitude());
        double previousLongitude = anchor.longitude();
        float firstX = 0;
        float lastX = 0;
        for (int i = 0; i <= SEGMENTS; i++) {
            Place point = GeoCircle.destination(anchor, boundaryAngle, i * (2 * Math.PI / SEGMENTS));
            previousLongitude += GeoCircle.wrapLongitude(point.longitude() - previousLongitude);
            lastX = (float) ((previousLongitude - anchor.longitude()) / 360);
            float y = (float) (mercatorY(point.latitude()) - anchorY);
            if (i == 0) {
                firstX = lastX;
                boundary.moveTo(lastX, y);
            } else {
                boundary.lineTo(lastX, y);
            }
        }
        // A ring around a pole spans a full map width. Close it at that edge of the map.
        if (Math.abs(lastX - firstX) > 0.5) {
            float edgeY = (float) ((anchor.latitude() >= 0 ? 0 : 1) - anchorY);
            boundary.lineTo(lastX, edgeY);
            boundary.lineTo(firstX, edgeY);
        }
        boundary.close();
    }

    Place anchor() {
        return anchor;
    }

    void align(PointF screenAnchor, float worldPixels) {
        this.screenAnchor = screenAnchor;
        this.worldPixels = worldPixels;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (screenAnchor == null || worldPixels <= 0) {
            return;
        }
        copies.rewind();
        int first = (int) Math.floor(-screenAnchor.x / worldPixels) - 1;
        int last = (int) Math.ceil((getWidth() - screenAnchor.x) / worldPixels) + 1;
        for (int copy = first; copy <= last; copy++) {
            screenTransform.setScale(worldPixels, worldPixels);
            screenTransform.postTranslate(screenAnchor.x + copy * worldPixels, screenAnchor.y);
            copies.addPath(boundary, screenTransform);
        }
        if (complement) {
            filledArea.rewind();
            filledArea.setFillType(Path.FillType.EVEN_ODD);
            filledArea.addRect(0, 0, getWidth(), getHeight(), Path.Direction.CW);
            filledArea.addPath(copies);
            canvas.drawPath(filledArea, fillPaint);
        } else {
            canvas.drawPath(copies, fillPaint);
        }
        canvas.drawPath(copies, outlinePaint);
    }

    private static double mercatorY(double latitude) {
        double clamped = Math.max(-MAX_MAP_LATITUDE, Math.min(MAX_MAP_LATITUDE, latitude));
        double angle = Math.toRadians(clamped);
        return 0.5 - Math.log(Math.tan(Math.PI / 4 + angle / 2)) / (2 * Math.PI);
    }
}
