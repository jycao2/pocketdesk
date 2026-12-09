package com.pocketdesk.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * 环形进度条：套在圆形头像外圈，传输文件时用。
 *
 * 只画描边不吃掉中心区域，所以可以直接把头像压在它上面；
 * indeterminate=true 时是「转圈」，用于长度未知 / 正在等对方确认的阶段。
 */
public class RingProgressView extends View {

    /** 传输中（主题蓝） */
    public static final int COLOR_RUNNING = 0xFF54D6FF;
    /** 完成（绿） */
    public static final int COLOR_OK = 0xFF4ADE80;
    /** 失败（红） */
    public static final int COLOR_FAIL = 0xFFFB7185;
    /** 已取消（灰，避免和失败一个观感） */
    public static final int COLOR_IDLE = 0xFF5A6B8C;

    private static final long SPIN_MS = 1100L;
    private static final int SPIN_SWEEP = 90;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private float progress = 0f;
    private boolean indeterminate = true;
    private long spinStart = SystemClock.uptimeMillis();

    public RingProgressView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        float stroke = Math.max(2f, 2.5f * d);
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(stroke);
        trackPaint.setColor(0xFF2A3859);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(stroke);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setColor(COLOR_RUNNING);
    }

    /** 0..1；传出范围会被夹紧。 */
    public void setProgress(float value) {
        float v = value < 0f ? 0f : (value > 1f ? 1f : value);
        if (Math.abs(v - progress) < 0.0005f) return;
        progress = v;
        if (!indeterminate) invalidate();
    }

    public float getProgress() {
        return progress;
    }

    public void setRingColor(int color) {
        if (arcPaint.getColor() == color) return;
        arcPaint.setColor(color);
        invalidate();
    }

    /** true = 转圈（长度未知）；false = 按 setProgress 画固定进度。 */
    public void setIndeterminate(boolean value) {
        if (indeterminate == value) return;
        indeterminate = value;
        spinStart = SystemClock.uptimeMillis();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        int h = getHeight() - getPaddingTop() - getPaddingBottom();
        if (w <= 0 || h <= 0) return;
        float stroke = arcPaint.getStrokeWidth();
        float half = stroke / 2f;
        oval.set(getPaddingLeft() + half, getPaddingTop() + half,
                getPaddingLeft() + w - half, getPaddingTop() + h - half);
        canvas.drawArc(oval, 0f, 360f, false, trackPaint);

        if (indeterminate) {
            float t = (SystemClock.uptimeMillis() - spinStart) % SPIN_MS / (float) SPIN_MS;
            canvas.drawArc(oval, -90f + t * 360f, SPIN_SWEEP, false, arcPaint);
            postInvalidateOnAnimation();
        } else if (progress > 0f) {
            canvas.drawArc(oval, -90f, 360f * progress, false, arcPaint);
        }
    }
}
