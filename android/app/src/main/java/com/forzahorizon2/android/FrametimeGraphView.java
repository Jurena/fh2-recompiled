package com.forzahorizon2.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/**
 * Lightweight 120-frame frametime sparkline View with 30 FPS (33.3 ms) and 60 FPS (16.7 ms)
 * reference lines and min/avg/max summary text. Used both in the top-left HUD overlay and
 * expanded on the AYN Thor secondary OLED screen.
 */
final class FrametimeGraphView extends View {
    private static final int CAPACITY = 120;
    private static final float MAX_MS = 50.0f;  // 20 FPS ceiling for crisp 16.7/33.3 ms spacing

    private final float[] samples = new float[CAPACITY];
    private int head = 0;
    private int count = 0;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint refLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint refTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statsPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    FrametimeGraphView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        bgPaint.setColor(0xAA0A0A0E);
        bgPaint.setStyle(Paint.Style.FILL);

        refLinePaint.setColor(0x44FFFFFF);
        refLinePaint.setStrokeWidth(Math.max(1f, d * 0.8f));
        refLinePaint.setStyle(Paint.Style.STROKE);
        refLinePaint.setPathEffect(new DashPathEffect(new float[] {4f * d, 4f * d}, 0f));

        refTextPaint.setColor(0x88FFFFFF);
        refTextPaint.setTypeface(Typeface.MONOSPACE);
        refTextPaint.setTextSize(8.5f * d);

        linePaint.setColor(Menu.ACCENT_TEXT);
        linePaint.setStrokeWidth(Math.max(1.5f, 1.5f * d));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        fillPaint.setColor(0x33E6007E);
        fillPaint.setStyle(Paint.Style.FILL);

        statsPaint.setColor(0xEEFFFFFF);
        statsPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        statsPaint.setTextSize(9.5f * d);
    }

    void addSample(float ms) {
        if (ms <= 0f || Float.isNaN(ms) || Float.isInfinite(ms)) {
            return;
        }
        samples[head] = Math.min(200f, ms);
        head = (head + 1) % CAPACITY;
        if (count < CAPACITY) count++;
        postInvalidate();
    }

    void clear() {
        head = 0;
        count = 0;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float d = getResources().getDisplayMetrics().density;
        float r = 6f * d;
        canvas.drawRoundRect(0, 0, w, h, r, r, bgPaint);

        float padLeft = 4f * d;
        float padRight = 4f * d;
        float padTop = 14f * d;
        float padBottom = 4f * d;
        float gw = Math.max(1f, w - padLeft - padRight);
        float gh = Math.max(1f, h - padTop - padBottom);

        // Reference lines: 60 FPS (16.67 ms) and 30 FPS (33.33 ms)
        drawRefLine(canvas, 16.67f, "60", padLeft, padTop, gw, gh, d);
        drawRefLine(canvas, 33.33f, "30", padLeft, padTop, gw, gh, d);

        if (count == 0) {
            canvas.drawText("frametime --", padLeft + 2f * d, 11f * d, statsPaint);
            return;
        }

        float min = Float.MAX_VALUE;
        float max = 0f;
        float sum = 0f;

        linePath.reset();
        fillPath.reset();

        int start = (head - count + CAPACITY) % CAPACITY;
        float stepX = CAPACITY > 1 ? gw / (CAPACITY - 1) : gw;
        int offset = CAPACITY - count;
        float firstX = 0f;
        float lastX = 0f;

        for (int i = 0; i < count; i++) {
            float v = samples[(start + i) % CAPACITY];
            min = Math.min(min, v);
            max = Math.max(max, v);
            sum += v;

            float x = padLeft + (offset + i) * stepX;
            float norm = Math.max(0f, Math.min(1f, v / MAX_MS));
            float y = padTop + gh * (1f - norm);
            if (i == 0) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, padTop + gh);
                fillPath.lineTo(x, y);
                firstX = x;
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
            lastX = x;
        }
        if (count > 1) {
            fillPath.lineTo(lastX, padTop + gh);
            fillPath.lineTo(firstX, padTop + gh);
            fillPath.close();
            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);
        }

        float avg = sum / count;
        String stats = String.format(Locale.ROOT, "min %.1f  avg %.1f  max %.1f ms", min, avg, max);
        canvas.drawText(stats, padLeft + 2f * d, 11f * d, statsPaint);
    }

    private void drawRefLine(Canvas canvas, float targetMs, String label,
                             float padLeft, float padTop, float gw, float gh, float d) {
        float norm = Math.max(0f, Math.min(1f, targetMs / MAX_MS));
        float y = padTop + gh * (1f - norm);
        canvas.drawLine(padLeft, y, padLeft + gw, y, refLinePaint);
        canvas.drawText(label, padLeft + gw - 15f * d, y - 2f * d, refTextPaint);
    }
}
