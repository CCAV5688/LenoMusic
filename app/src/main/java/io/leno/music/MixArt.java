package io.leno.music;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Luxury midnight plum-coral vinyl card artwork for Daily Mix. */
final class MixArt extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader record = new SweepGradient(0, 0, new int[]{
        0xff17131D, 0xff3C2A3B, 0xff120E18, 0xff2A1F31, 0xff4A2D3E, 0xff17131D}, null);
    private Shader backdrop;
    private int lastW;

    MixArt(Context context) { super(context); }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (backdrop == null || w != lastW) {
            lastW = w;
            backdrop = new LinearGradient(0, 0, w, h,
                new int[]{0xff2E1429, 0xff48192A, 0xff1E1428},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(backdrop);
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        float scale = h / 118f;
        c.save();
        c.scale(scale, scale);
        float vw = w / scale;

        // Soft glowing coral halo behind vinyl
        paint.setColor(0x36FF4D6D);
        c.drawCircle(vw - 74, 72, 82, paint);
        paint.setColor(0x24FF8552);
        c.drawCircle(vw - 74, 72, 66, paint);

        c.translate(vw - 74, 72);
        paint.setShader(record);
        c.drawCircle(0, 0, 56, paint);
        paint.setShader(null);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.6f);
        paint.setColor(0x40FFB4C2);
        for (int r = 24; r < 54; r += 3) c.drawCircle(0, 0, r, paint);

        // Warm sunset coral center label
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffFF5470);
        c.drawCircle(0, 0, 21, paint);
        paint.setColor(0xffFF9466);
        c.drawCircle(0, 0, 14, paint);
        paint.setColor(0xff1A1220);
        c.drawCircle(0, 0, 4.2f, paint);

        // Sleek brushed silver tonearm
        paint.setColor(0xFFE6ECF7);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2.8f);
        c.drawLine(50, -52, 46, -12, paint);
        c.drawLine(46, -12, 33, 5, paint);
        paint.setStrokeWidth(6.5f);
        c.drawLine(36, 1, 30, 8, paint);
        paint.setColor(0xffFF8552);
        c.drawCircle(50, -52, 6.2f, paint);

        // Subtle warm sparkles
        paint.setColor(0x99FFD6A5);
        paint.setStrokeWidth(1.6f);
        c.drawLine(-70, -40, -70, -28, paint);
        c.drawLine(-76, -34, -64, -34, paint);
        paint.setColor(0x88FF9EBB);
        c.drawLine(-84, -14, -84, -6, paint);
        c.drawLine(-88, -10, -80, -10, paint);
        c.restore();
    }
}
