package com.yeapguy.volumescroll;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * Draws a centered square (optionally filled) inside the view bounds.
 * Used by the calendar to mark the current date with a square outline even
 * though the calendar cell itself is wider than it is tall.
 */
final class SquareOutlineDrawable extends Drawable {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int fillColor;

    SquareOutlineDrawable(int strokeColor, int fillColor, float strokeWidth) {
        this.fillColor = fillColor;
        this.fillPaint.setStyle(Paint.Style.FILL);
        this.fillPaint.setColor(fillColor);
        this.strokePaint.setStyle(Paint.Style.STROKE);
        this.strokePaint.setColor(strokeColor);
        this.strokePaint.setStrokeWidth(strokeWidth);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float stroke = this.strokePaint.getStrokeWidth();
        float size = Math.min(bounds.width(), bounds.height());
        float left = bounds.exactCenterX() - size / 2f;
        float top = bounds.exactCenterY() - size / 2f;
        float right = left + size;
        float bottom = top + size;
        if (this.fillColor != 0) {
            canvas.drawRect(left, top, right, bottom, this.fillPaint);
        }
        float inset = stroke / 2f;
        canvas.drawRect(left + inset, top + inset, right - inset, bottom - inset,
                this.strokePaint);
    }

    @Override
    public void setAlpha(int alpha) {
        this.fillPaint.setAlpha(alpha);
        this.strokePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        this.fillPaint.setColorFilter(colorFilter);
        this.strokePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
