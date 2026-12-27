package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/**
 * Plays the last pitch slowly over the camera picture: the frames, the zone,
 * the points where the ball was seen and the spot that was called.
 */
final class ReplayView extends View {

    interface Host {
        CameraController camera();

        RectF zoneOnView();

        /** Main thread: the replay finished (or was closed). */
        void onReplayDone();
    }

    static final float SPEED = 0.5f;

    private final Host host;
    private Clips.Clip clip;
    private Bitmap bmp;
    private int[] px;
    private int shown = -1;
    private long startedAt;
    private final Matrix m = new Matrix();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private boolean holding;

    ReplayView(Context c, Host host) {
        super(c);
        this.host = host;
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(Ui.dp(1));
        dash.setColor(0x80FFFFFF);
        dash.setPathEffect(new DashPathEffect(new float[]{Ui.dp(4), Ui.dp(4)}, 0));
    }

    Clips.Clip clip() {
        return clip;
    }

    void play(Clips.Clip c) {
        clip = c;
        if (bmp == null || bmp.getWidth() != c.w || bmp.getHeight() != c.h) {
            bmp = Bitmap.createBitmap(c.w, c.h, Bitmap.Config.ARGB_8888);
            px = new int[c.w * c.h];
        }
        shown = -1;
        holding = false;
        startedAt = SystemClock.uptimeMillis();
        invalidate();
    }

    void stop() {
        clip = null;
        shown = -1;
    }

    @Override
    protected void onDraw(Canvas cv) {
        Clips.Clip c = clip;
        CameraController cam = host.camera();
        if (c == null || cam == null || !cam.mapReady()) return;
        cv.drawColor(0xFF000000);

        long el = SystemClock.uptimeMillis() - startedAt;
        long t = c.ts[0] + (long) (el * 1e6 * SPEED);
        int i = 0;
        while (i + 1 < c.n && c.ts[i + 1] <= t) i++;
        boolean ended = t > c.ts[c.n - 1];
        if (i != shown) {
            c.toArgb(i, px);
            bmp.setPixels(px, 0, c.w, 0, 0, c.w, c.h);
            shown = i;
        }
        // frame pixel -> camera picture 0..1 -> view
        PointF p0 = cam.toView(0, 0);
        PointF p1 = cam.toView(c.w * c.uScale, 0);
        PointF p2 = cam.toView(0, c.h * c.vScale);
        float[] src = {0, 0, c.w, 0, 0, c.h};
        float[] dst = {p0.x, p0.y, p1.x, p1.y, p2.x, p2.y};
        m.setPolyToPoly(src, 0, dst, 0, 3);
        cv.drawBitmap(bmp, m, paint);

        RectF z = host.zoneOnView();
        if (z != null) {
            for (int k = 1; k <= 2; k++) {
                cv.drawLine(z.left + z.width() * k / 3f, z.top, z.left + z.width() * k / 3f, z.bottom, dash);
                cv.drawLine(z.left, z.top + z.height() * k / 3f, z.right, z.top + z.height() * k / 3f, dash);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(2));
            paint.setColor(0xD9FFFFFF);
            cv.drawRect(z, paint);
        }

        // ball points appear as the replay reaches the moment they were seen
        boolean called = c.markTs > 0 && t >= c.markTs;
        if (c.track != null) {
            int npts = c.track.length / 2;
            // the track ends at the call: spread its points over the frames just before
            float showUpTo = called ? npts : 0;
            if (!called && c.markTs > 0) {
                long span = Math.max(1, (long) (npts * 33_000_000L));
                float f = 1f - (float) (c.markTs - t) / span;
                showUpTo = Math.max(0, Math.min(npts, f * npts));
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            for (int k = 0; k < (int) showUpTo; k++) {
                PointF q = cam.toView(c.track[k * 2], c.track[k * 2 + 1]);
                cv.drawCircle(q.x, q.y, Ui.dp(4), paint);
            }
        }
        if (called && !Float.isNaN(c.u)) {
            PointF q = cam.toView(c.u, c.v);
            int col = c.strike ? Ui.YELLOW : Ui.GREEN;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(col);
            cv.drawCircle(q.x, q.y, Ui.dp(9), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(3));
            paint.setColor(0xFFFFFFFF);
            cv.drawCircle(q.x, q.y, Ui.dp(14), paint);
        }

        // label
        String label = c.manual ? "방금 3초 · 느리게" : "다시 보기 · 느리게"
                + (called ? (c.strike ? " · 스트라이크" : " · 볼") : "");
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(Ui.dp(15));
        float tw = paint.measureText(label);
        tmp.set(Ui.dp(10), Ui.dp(10), Ui.dp(10) + tw + Ui.dp(20), Ui.dp(40));
        paint.setColor(0xCC0E1116);
        cv.drawRoundRect(tmp, Ui.dp(8), Ui.dp(8), paint);
        paint.setColor(called ? (c.strike ? Ui.YELLOW : Ui.GREEN) : Ui.TEXT);
        cv.drawText(label, Ui.dp(20), Ui.dp(31), paint);
        // progress bar
        float prog = Math.min(1f, (float) (t - c.ts[0]) / Math.max(1, c.ts[c.n - 1] - c.ts[0]));
        paint.setColor(0x66FFFFFF);
        cv.drawRect(0, getHeight() - Ui.dp(4), getWidth(), getHeight(), paint);
        paint.setColor(Ui.YELLOW);
        cv.drawRect(0, getHeight() - Ui.dp(4), getWidth() * prog, getHeight(), paint);

        if (!ended) {
            postInvalidateOnAnimation();
        } else if (!holding) {
            holding = true;
            postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (holding && clip != null) host.onReplayDone();
                }
            }, 1500);
        }
    }
}
