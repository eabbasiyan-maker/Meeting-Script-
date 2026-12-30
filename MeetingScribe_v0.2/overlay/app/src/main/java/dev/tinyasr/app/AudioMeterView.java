package dev.tinyasr.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/** Graphical microphone RMS level. Silence stays visually quiet; indicator is not decorative. */
final class AudioMeterView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] recent = new float[32];
    private int position;
    private float smoothed;
    private boolean running;
    AudioMeterView(Context context) { super(context); setMinimumHeight(AppUi.dp(context, 48)); }

    void setRecording(boolean active) {
        running = active;
        if (!active) {
            smoothed = 0;
            for (int i = 0; i < recent.length; i++) recent[i] = 0;
        }
        invalidate();
    }

    void pushLevel(float level) {
        if (!running) return;
        // MicCapture reports a 0..1 RMS-derived level. Attack faster than decay.
        float l = Math.max(0, Math.min(1, level));
        smoothed = smoothed * (l > smoothed ? 0.25f : 0.82f)
                + l * (l > smoothed ? 0.75f : 0.18f);
        recent[position] = smoothed;
        position = (position + 1) % recent.length;
        invalidate();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(
                AppUi.dp(getContext(), 50), MeasureSpec.EXACTLY));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float gap = AppUi.dp(getContext(), 3);
        float bw = Math.max(2, (w - (recent.length - 1) * gap) / recent.length);
        float half = h / 2f;
        paint.setColor(running ? AppUi.RED : AppUi.MUTED);
        for (int i = 0; i < recent.length; i++) {
            float v = recent[(position + i) % recent.length];
            float bar = AppUi.dp(getContext(), 3) + v * (h - AppUi.dp(getContext(), 7));
            float left = i * (bw + gap);
            canvas.drawRoundRect(left, half - bar / 2f, left + bw,
                    half + bar / 2f, bw/2f, bw/2f, paint);
        }
    }
}
