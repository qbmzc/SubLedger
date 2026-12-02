package com.subledger.mobile;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Frames a picture for a subscription icon: the picture is dragged and pinched under a fixed
 * icon-shaped window, from wholly shown (the rest of the window shows the background colour) to a
 * close-up. The part outside the window stays visible but dimmed, so a small logo in a screenshot
 * is easy to find. Double tap switches between filling the window and showing the whole picture.
 */
final class CropView extends View {
    /** Window side as a share of the view's shorter side. */
    private static final float WINDOW = 0.78f;
    /** The closest zoom shows this many picture pixels across the window (or 4× fill, if closer). */
    private static final float CLOSEST_PX = 64;

    private final Bitmap bitmap;
    private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path window = new Path();
    private final Path outside = new Path();
    private final RectF viewport = new RectF();
    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;
    private final boolean startWhole;
    private ValueAnimator animator;
    /** View px per picture px, and the picture's top-left corner in view px. */
    private float scale, left, top;
    private boolean placed, moved;
    private int background;

    /**
     * @param startWhole start with the whole picture shown instead of filling the window
     * @param background RGB shown behind transparent and uncovered parts
     */
    CropView(Context context, LedgerActivity.Palette colors, Bitmap bitmap, boolean startWhole, int background) {
        super(context);
        this.bitmap = bitmap;
        this.startWhole = startWhole;
        this.background = background;
        float density = context.getResources().getDisplayMetrics().density;
        dim.setColor(colors.scrim);
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(1.5f * density);
        frame.setColor((colors.onHero & 0x00FFFFFF) | 0xCC000000);
        setBackground(new Squircle(colors.card, 16 * density));
        setClipToOutline(true);
        setContentDescription("图标取景框：拖动移动图片，双指缩放");
        scaler = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                moved = true;
                zoomAround(detector.getFocusX(), detector.getFocusY(), scale * detector.getScaleFactor());
                return true;
            }
        });
        // Double tap toggles the zoom instead.
        scaler.setQuickScaleEnabled(false);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent event) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent first, MotionEvent event, float dx, float dy) {
                moved = true;
                left -= dx;
                top -= dy;
                clamp();
                invalidate();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent event) {
                animateTo(scale < fillScale() * 0.99f ? fillScale() : wholeScale());
                return true;
            }
        });
    }

    void setFill(int rgb) {
        background = rgb;
        invalidate();
    }

    /** Zooms so the picture covers the whole window. */
    void fill() {
        animateTo(fillScale());
    }

    /** Zooms out until the whole picture fits in the window. */
    void whole() {
        animateTo(wholeScale());
    }

    /** The window's square in picture pixels; it reaches past the picture when zoomed out. */
    RectF region() {
        if (animator != null) {
            animator.end();
        }
        return new RectF((viewport.left - left) / scale, (viewport.top - top) / scale,
                (viewport.right - left) / scale, (viewport.bottom - top) / scale);
    }

    private float wholeScale() {
        return viewport.width() / Math.max(bitmap.getWidth(), bitmap.getHeight());
    }

    private float fillScale() {
        return viewport.width() / Math.min(bitmap.getWidth(), bitmap.getHeight());
    }

    private float closestScale() {
        return Math.max(fillScale() * 4, viewport.width() / CLOSEST_PX);
    }

    /** Keeps the scale in range, the picture centred along a side it does not fill, and the window covered elsewhere. */
    private void clamp() {
        scale = Math.max(wholeScale(), Math.min(closestScale(), scale));
        float width = bitmap.getWidth() * scale;
        float height = bitmap.getHeight() * scale;
        left = width <= viewport.width() ? viewport.centerX() - width / 2
                : Math.max(viewport.right - width, Math.min(viewport.left, left));
        top = height <= viewport.height() ? viewport.centerY() - height / 2
                : Math.max(viewport.bottom - height, Math.min(viewport.top, top));
    }

    /** Scales to {@code next} keeping the picture point under (x, y) in place. */
    private void zoomAround(float x, float y, float next) {
        float bounded = Math.max(wholeScale(), Math.min(closestScale(), next));
        left = x - (x - left) * bounded / scale;
        top = y - (y - top) * bounded / scale;
        scale = bounded;
        clamp();
        invalidate();
    }

    /** Animates to {@code target} around the window's centre. */
    private void animateTo(float target) {
        if (animator != null) {
            animator.cancel();
        }
        float fromScale = scale, fromLeft = left, fromTop = top;
        zoomAround(viewport.centerX(), viewport.centerY(), target);
        float toScale = scale, toLeft = left, toTop = top;
        scale = fromScale;
        left = fromLeft;
        top = fromTop;
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(320);
        next.setInterpolator(Motion.EMPHASIZED);
        next.addUpdateListener(animation -> {
            float t = (float) animation.getAnimatedValue();
            scale = fromScale + (toScale - fromScale) * t;
            left = fromLeft + (toLeft - fromLeft) * t;
            top = fromTop + (toTop - fromTop) * t;
            invalidate();
        });
        next.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (animator == animation) {
                    animator = null;
                }
            }
        });
        animator = next;
        next.start();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        // Square, but never taller than half the screen (landscape phones).
        int height = Math.min(width, Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f));
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float side = Math.min(width, height) * WINDOW;
        if (side <= 0) {
            return;
        }
        RectF region = placed ? region() : null;
        viewport.set((width - side) / 2, (height - side) / 2, (width + side) / 2, (height + side) / 2);
        float radius = side * IconDrawable.CORNER;
        window.reset();
        Squircle.addTo(window, viewport, new float[]{radius, radius, radius, radius}, Squircle.SMOOTHING);
        outside.reset();
        outside.setFillType(Path.FillType.EVEN_ODD);
        outside.addRect(0, 0, width, height, Path.Direction.CW);
        outside.addPath(window);
        if (region == null) {
            scale = startWhole ? wholeScale() : fillScale();
            left = viewport.centerX() - bitmap.getWidth() * scale / 2;
            top = viewport.centerY() - bitmap.getHeight() * scale / 2;
            placed = true;
        } else {
            // Keep the same part of the picture in the resized window.
            scale = side / region.width();
            left = viewport.left - region.left * scale;
            top = viewport.top - region.top * scale;
        }
        clamp();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // The sheet and its scroll view must not take over while the picture is moved.
            getParent().requestDisallowInterceptTouchEvent(true);
            moved = false;
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }
        boolean handled = scaler.onTouchEvent(event);
        handled |= gestures.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP && !moved) {
            performClick();
        }
        return handled || super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        // A tap does nothing; double tap is handled by the gesture detector.
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!placed) {
            return;
        }
        fill.setColor(0xFF000000 | background);
        canvas.drawPath(window, fill);
        matrix.setScale(scale, scale);
        matrix.postTranslate(left, top);
        canvas.drawBitmap(bitmap, matrix, image);
        canvas.drawPath(outside, dim);
        canvas.drawPath(window, frame);
    }
}
