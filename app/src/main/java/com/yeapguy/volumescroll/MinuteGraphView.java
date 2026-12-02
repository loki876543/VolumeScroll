package com.yeapguy.volumescroll;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

 /**
 * Minute-by-minute speed graph of the current day. Consecutive active minutes
 * form a "stint"; idle stretches longer than an hour are collapsed into a gap.
 * The vertical range is the low warning minus five to the high warning plus
 * five, so both warning thresholds sit inside the chart. Fixed reference lines
 * mark 90/100/110/120 steps per minute when they fall inside that range.
 */
public class MinuteGraphView extends View {
    private static final int MINUTES_PER_DAY = 24 * 60;
    /** Idle runs longer than this are removed from the graph. */
    private static final int GAP_MINUTES = 60;
    /** Extra headroom below/above the warning limits. */
    private static final int RANGE_MARGIN = 5;
    private static final int[] GRID_LEVELS = {90, 100, 110, 120};

    private final Paint linePaint = new Paint();
    private final Paint nowPaint = new Paint();
    private final Paint gridPaint = new Paint();
    private final Paint boundaryPaint = new Paint();
    private final Paint labelPaint = new Paint();

    // Reuse these objects to avoid allocations during draw
    private final Rect bounds = new Rect();
    private final String timeText = new String();

    private int[] minuteSteps = new int[MINUTES_PER_DAY];
    private int nowMinute = -1;
    private int yMin = 85;
    private int yMax = 115;
    private final List<Stint> stints = new ArrayList<>();
    private boolean colorsInitialized = false;

    private static final class Stint {
        final int start;
        final int end;

        Stint(int start, int end) {
            this.start = start;
            this.end = end;
        }

        int minutes() {
            return this.end - this.start + 1;
        }
    }

    public MinuteGraphView(Context context) {
        this(context, null);
    }

    public MinuteGraphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.labelPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 10f, getResources().getDisplayMetrics()));
    }

    /**
     * Minute-by-minute speed graph of the current day. Consecutive active minutes
     * form a "stint"; idle stretches longer than an hour are collapsed into a gap.
     * The vertical range is the low warning minus five to the high warning plus
     * five, so both warning thresholds sit inside the chart. Fixed reference lines
     * mark 90/100/110/120 steps per minute when they fall inside that range.
     */
    public void setData(int[] steps, int nowMinute, int lowWarning, int highWarning) {
        if (steps != null && steps.length == MINUTES_PER_DAY) {
            this.minuteSteps = steps.clone();
        } else {
            this.minuteSteps = new int[MINUTES_PER_DAY];
        }
        this.nowMinute = nowMinute;
        int low = Math.min(lowWarning, highWarning);
        int high = Math.max(lowWarning, highWarning);
        this.yMin = Math.max(0, low - RANGE_MARGIN);
        this.yMax = Math.max(this.yMin + 1, high + RANGE_MARGIN);
        buildStints();
        invalidate();
    }

    /** Splits the day into active runs; idle runs over an hour become gaps. */
    private void buildStints() {
        this.stints.clear();
        int i = 0;
        while (i < MINUTES_PER_DAY) {
            while (i < MINUTES_PER_DAY && this.minuteSteps[i] <= 0) {
                i++;
            }
            if (i >= MINUTES_PER_DAY) {
                break;
            }
            int start = i;
            int lastActive = i;
            int idle = 0;
            i++;
            while (i < MINUTES_PER_DAY) {
                if (this.minuteSteps[i] > 0) {
                    lastActive = i;
                    idle = 0;
                } else if (++idle > GAP_MINUTES) {
                    break;
                }
                i++;
            }
            this.stints.add(new Stint(start, lastActive));
            while (i < MINUTES_PER_DAY && this.minuteSteps[i] <= 0) {
                i++;
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!this.colorsInitialized) {
            this.colorsInitialized = true;
            int accent = MaterialColors.getColor(this,
                    com.google.android.material.R.attr.colorPrimary);
            int dim = MaterialColors.getColor(this,
                    com.google.android.material.R.attr.colorOnSurfaceVariant);
            this.linePaint.setColor(accent);
            this.nowPaint.setColor(dim);
            this.gridPaint.setColor(dim);
            this.gridPaint.setAlpha(60);
            this.boundaryPaint.setColor(dim);
            this.boundaryPaint.setAlpha(130);
            this.labelPaint.setColor(dim);
        }

        int width = getWidth();
        int height = getHeight();
        int baseline = height - dp(2);
        int plotTop = Math.round(this.labelPaint.getTextSize()) + dp(4);
        int gutter = Math.min(dp(22), Math.max(0, width / 5));
        int plotLeft = gutter;
        int plotWidth = width - plotLeft;
        if (plotWidth <= dp(4) || baseline - plotTop <= dp(4)) {
            return;
        }
        canvas.drawLine(plotLeft, baseline, width, baseline, this.gridPaint);
        float lineHeight = baseline - plotTop;
        drawGridLines(canvas, plotLeft, width, baseline, lineHeight);
        if (this.stints.isEmpty()) {
            return;
        }

        int activeMinutes = 0;
        for (Stint stint : this.stints) {
            activeMinutes += stint.minutes();
        }
        if (activeMinutes <= 0) {
            return;
        }

        int gapWidth = dp(40);
        int gapCount = this.stints.size() - 1;
        int available = plotWidth - gapCount * gapWidth;
        if (available < dp(20)) {
            gapWidth = 0;
            available = plotWidth;
        }
        float slot = (float) available / activeMinutes;
        float scale = this.yMax - this.yMin;

        float[] stintX = new float[this.stints.size()];
        float[] stintEndX = new float[this.stints.size()];
        float cursor = 0f;
        for (int i = 0; i < this.stints.size(); i++) {
            Stint stint = this.stints.get(i);
            stintX[i] = cursor;
            float endX = cursor + stint.minutes() * slot;

            for (int minute = stint.start; minute <= stint.end; minute++) {
                int steps = this.minuteSteps[minute];
                if (steps <= 0) {
                    continue;
                }
                float value = Math.max(this.yMin, Math.min(steps, this.yMax));
                float lineH = Math.max(dp(1), ((value - this.yMin) / scale) * lineHeight);
                float x = plotLeft + cursor + (minute - stint.start) * slot;
                canvas.drawLine(x, baseline - lineH, x, baseline, this.linePaint);
            }

            float startLineX = plotLeft + cursor;
            float endLineX = plotLeft + endX;
            canvas.drawLine(startLineX, plotTop, startLineX, baseline, this.boundaryPaint);
            canvas.drawLine(endLineX, plotTop, endLineX, baseline, this.boundaryPaint);

            cursor = endX + gapWidth;
            stintEndX[i] = plotLeft + endX;
        }

        // Start labels win; end labels are added only where they fit.
        List<float[]> labels = new ArrayList<>();
        for (int i = 0; i < this.stints.size(); i++) {
            Stint stint = this.stints.get(i);
            drawLabel(canvas, formatTime(stint.start), plotLeft + stintX[i] + dp(2),
                    plotTop - dp(2), plotLeft, width, false, labels);
        }
        for (int i = 0; i < this.stints.size(); i++) {
            Stint stint = this.stints.get(i);
            drawLabel(canvas, formatTime(stint.end), stintEndX[i] - dp(2),
                    plotTop - dp(2), plotLeft, width, true, labels);
        }

        if (this.nowMinute >= 0 && this.nowMinute < MINUTES_PER_DAY) {
            float x = plotLeft + nowX(stintX, slot, gapWidth, plotWidth);
            x = Math.max(plotLeft, Math.min(x, width));
            canvas.drawLine(x, plotTop, x, baseline, this.nowPaint);
        }
    }

    /** Horizontal reference lines and their labels in the left gutter. */
    private void drawGridLines(Canvas canvas, int plotLeft, int plotRight,
                               int baseline, float lineHeight) {
        float scale = this.yMax - this.yMin;
        for (int level : GRID_LEVELS) {
            if (level < this.yMin || level > this.yMax) {
                continue;
            }
            float y = baseline - ((level - this.yMin) / scale) * lineHeight;
            canvas.drawLine(plotLeft, y, plotRight, y, this.gridPaint);
            String label = String.valueOf(level);
            float labelWidth = this.labelPaint.measureText(label);
            float labelX = Math.max(0f, plotLeft - labelWidth - dp(3));
            float labelBaseline = y + this.labelPaint.getTextSize() / 3f;
            if (labelBaseline > baseline) {
                labelBaseline = y - dp(2);
            }
            canvas.drawText(label, labelX, labelBaseline, this.labelPaint);
        }
    }

    /**
     * Draws a time label when it does not overlap any label already drawn.
     * Labels are kept inside {@code [minX, maxX]}.
     */
    private void drawLabel(Canvas canvas, String label, float anchorX, float baselineY,
                           int minX, int maxX, boolean rightAligned, List<float[]> labels) {
        float labelWidth = this.labelPaint.measureText(label);
        float labelX = rightAligned ? anchorX - labelWidth : anchorX;
        labelX = Math.max(minX, Math.min(labelX, maxX - labelWidth));
        float right = labelX + labelWidth;
        for (float[] drawn : labels) {
            if (labelX < drawn[1] + dp(3) && right + dp(3) > drawn[0]) {
                return;
            }
        }
        canvas.drawText(label, labelX, baselineY, this.labelPaint);
        labels.add(new float[]{labelX, right});
    }

    /** Maps the current minute into the compressed layout. */
    private float nowX(float[] stintX, float slot, int gapWidth, float plotWidth) {
        for (int i = 0; i < this.stints.size(); i++) {
            Stint stint = this.stints.get(i);
            if (this.nowMinute >= stint.start && this.nowMinute <= stint.end) {
                return stintX[i] + (this.nowMinute - stint.start) * slot;
            }
            if (this.nowMinute < stint.start) {
                return i == 0 ? 0f : stintX[i] - gapWidth / 2f;
            }
        }
        return plotWidth;
    }

    private static String formatTime(int minuteOfDay) {
        return String.format(Locale.US, "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}