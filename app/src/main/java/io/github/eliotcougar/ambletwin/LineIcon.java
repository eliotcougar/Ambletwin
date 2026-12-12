package io.github.eliotcougar.ambletwin;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

final class LineIcon extends Drawable {
    enum Symbol { MENU, LIBRARY, SEARCH, CLEAR, PLUS, MINUS, CENTER, BACK }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Symbol symbol;

    LineIcon(Symbol symbol, int color) {
        this.symbol = symbol;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override
    public void draw(Canvas canvas) {
        int saved = canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        switch (symbol) {
            case MENU -> {
                canvas.drawCircle(5, 12, 1, paint);
                canvas.drawCircle(12, 12, 1, paint);
                canvas.drawCircle(19, 12, 1, paint);
            }
            case LIBRARY -> {
                for (int y = 6; y <= 18; y += 6) {
                    canvas.drawCircle(5, y, 0.7f, paint);
                    canvas.drawLine(9, y, 20, y, paint);
                }
            }
            case SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 5.8f, paint);
                canvas.drawLine(15, 15, 20, 20, paint);
            }
            case CLEAR -> {
                canvas.drawLine(7, 7, 17, 17, paint);
                canvas.drawLine(7, 17, 17, 7, paint);
            }
            case PLUS -> {
                canvas.drawLine(6, 12, 18, 12, paint);
                canvas.drawLine(12, 6, 12, 18, paint);
            }
            case MINUS -> canvas.drawLine(6, 12, 18, 12, paint);
            case BACK -> {
                canvas.drawLine(5, 12, 19, 12, paint);
                canvas.drawLine(5, 12, 12, 5, paint);
                canvas.drawLine(5, 12, 12, 19, paint);
            }
            case CENTER -> {
                canvas.drawCircle(12, 12, 6, paint);
                canvas.drawCircle(12, 12, 1.5f, paint);
                canvas.drawLine(12, 3, 12, 6, paint);
                canvas.drawLine(12, 18, 12, 21, paint);
                canvas.drawLine(3, 12, 6, 12, paint);
                canvas.drawLine(18, 12, 21, 12, paint);
            }
        }
        canvas.restoreToCount(saved);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
