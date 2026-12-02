package com.subledger.mobile;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/**
 * Small line icons drawn in code on a 24-unit grid, so they take any palette colour: the UI's own
 * glyphs, or a built-in {@link Symbols} symbol.
 */
final class Glyph extends Drawable {
    static final int BACK = 0, CLOSE = 1, DOWN = 2, FORWARD = 3, PLUS = 4, CHECK = 5;
    private static final int SYMBOL = -1;
    /** Symbol outlines in grid units, built once (UI thread only). */
    private static final Map<String, Path> SYMBOL_PATHS = new HashMap<>();

    private final int kind;
    private final int size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path;

    /** @param size intrinsic size in px */
    Glyph(int kind, int color, int size) {
        this(kind, new Path(), color, size);
    }

    /** A built-in symbol, e.g. for the icon picker. */
    Glyph(Symbols.Symbol symbol, int color, int size) {
        this(SYMBOL, path(symbol), color, size);
    }

    private Glyph(int kind, Path path, int color, int size) {
        this.kind = kind;
        this.path = path;
        this.size = size;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** The symbol's outline in 24-unit grid units, to be stroked 2 units wide. Shared: do not modify. */
    static Path path(Symbols.Symbol symbol) {
        Path cached = SYMBOL_PATHS.get(symbol.key);
        if (cached != null) {
            return cached;
        }
        Path path = new Path();
        RectF oval = new RectF();
        symbol.draw(new Symbols.Pen() {
            @Override
            public void moveTo(float x, float y) {
                path.moveTo(x, y);
            }

            @Override
            public void lineTo(float x, float y) {
                path.lineTo(x, y);
            }

            @Override
            public void cubicTo(float x1, float y1, float x2, float y2, float x, float y) {
                path.cubicTo(x1, y1, x2, y2, x, y);
            }

            @Override
            public void arc(float cx, float cy, float r, float start, float sweep, boolean connect) {
                oval.set(cx - r, cy - r, cx + r, cy + r);
                path.arcTo(oval, start, sweep, !connect);
            }

            @Override
            public void circle(float cx, float cy, float r) {
                path.addCircle(cx, cy, r, Path.Direction.CW);
            }

            @Override
            public void roundRect(float left, float top, float right, float bottom, float radius) {
                oval.set(left, top, right, bottom);
                path.addRoundRect(oval, radius, radius, Path.Direction.CW);
            }

            @Override
            public void close() {
                path.close();
            }
        });
        SYMBOL_PATHS.put(symbol.key, path);
        return path;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float side = Math.min(bounds.width(), bounds.height());
        float unit = side / 24f;
        canvas.save();
        canvas.translate(bounds.exactCenterX() - side / 2, bounds.exactCenterY() - side / 2);
        if (isAutoMirrored() && getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
            canvas.scale(-1, 1, side / 2, side / 2);
        }
        canvas.scale(unit, unit);
        if (kind == SYMBOL) {
            paint.setStrokeWidth(2f);
            canvas.drawPath(path, paint);
            canvas.restore();
            return;
        }
        path.reset();
        switch (kind) {
            case BACK:
                line(15, 5, 8, 12, 15, 19);
                break;
            case FORWARD:
                line(9, 5, 16, 12, 9, 19);
                break;
            case DOWN:
                line(6, 9, 12, 15, 18, 9);
                break;
            case CLOSE:
                line(7, 7, 17, 17);
                line(17, 7, 7, 17);
                break;
            case CHECK:
                line(5, 12.5f, 10, 17.5f, 19, 7);
                break;
            default:
                line(12, 5, 12, 19);
                line(5, 12, 19, 12);
                break;
        }
        // In grid units: the canvas is already scaled.
        paint.setStrokeWidth(2.2f);
        canvas.drawPath(path, paint);
        canvas.restore();
    }

    private void line(float... points) {
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) {
            path.lineTo(points[i], points[i + 1]);
        }
    }

    @Override
    public boolean isAutoMirrored() {
        return kind == BACK || kind == FORWARD;
    }

    @Override
    public int getIntrinsicWidth() {
        return size;
    }

    @Override
    public int getIntrinsicHeight() {
        return size;
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
