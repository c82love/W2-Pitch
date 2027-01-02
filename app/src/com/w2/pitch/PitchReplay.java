package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 1.4.33: the pitch just thrown, slowly, in a small box over the camera: the pitcher's throwing arm and
 * glove arm glowing in two colours, and the ball's path as a glowing trail.
 *
 * It keeps small grey copies of the last two seconds of camera pictures (about 35 a second). After a
 * call it takes the pictures from a little before the ball was first seen to the end of the flight,
 * finds the pitcher on them in the background (MediaPipe Pose Landmarker, free, on the phone) and hands
 * a short clip to the screen. It only reads pictures and the finished track: the call does not wait for
 * it and nothing in it changes a call. If no pitcher is found (a camera that can't see the pitcher), the
 * clip shows the pictures and the ball's path only.
 */
final class PitchReplay implements BallDetector.FrameTap {
    private static final String TAG = "W2PitchReplay";
    private static final int RING = 80, LONG_SIDE = 320, MAX_POSES = 36;
    private static final long KEEP_GAP_NS = 27_000_000L, BEFORE_NS = 900_000_000L, AFTER_NS = 120_000_000L;
    /** replay speed (0.4 = two and a half times slower) */
    static final float RATE = 0.4f;
    private static final long HOLD_MS = 700;

    interface Listener {
        void onClip(Clip c);
    }

    /** one replay: pictures (upright), when each was taken, the arms on them, the ball's path */
    static final class Clip {
        Bitmap[] frames;
        long[] t;
        /** per frame: l shoulder, l elbow, l wrist, r shoulder, r elbow, r wrist (p, q in 0..1 of the upright picture), or null */
        float[][] arms;
        /** 0 the left-labelled arm throws, 1 the right, -1 not sure */
        int throwSide = -1;
        /** ball path in 0..1 of the upright picture, and when each point was seen */
        float[] track;
        long[] trackT;
        float aspect;
        boolean pitcherSeen;

        long lengthMs() {
            return (long) ((t[t.length - 1] - t[0]) / 1e6f / RATE) + HOLD_MS;
        }

        void recycle() {
            if (frames == null) return;
            for (Bitmap b : frames) if (b != null) b.recycle();
            frames = null;
        }

        /** draws the clip at elapsed ms into box; false once it has finished */
        boolean draw(Canvas c, Paint p, Paint txt, RectF box, long elapsedMs) {
            if (frames == null || frames.length == 0) return false;
            if (elapsedMs > lengthMs()) return false;
            long tNow = t[0] + (long) (Math.max(0, elapsedMs) * 1_000_000L * RATE);
            if (tNow > t[t.length - 1]) tNow = t[t.length - 1];
            int k = 0;
            while (k + 1 < t.length && t[k + 1] <= tNow) k++;
            // frame
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF000000);
            c.drawRect(box, p);
            Bitmap bm = frames[k];
            if (bm != null && !bm.isRecycled()) {
                p.setFilterBitmap(true);
                c.drawBitmap(bm, null, box, p);
            }
            p.setColor(0x66000000);
            c.drawRect(box, p);
            float W = box.width(), H = box.height();
            float lw = Math.max(2f, Ui.dp(2.5f));
            // arms, in between two found frames
            float[] a = armsAt(tNow);
            if (a != null) {
                int lc = throwSide == 0 ? Glow.THROW_ARM : throwSide == 1 ? Glow.GLOVE_ARM : Glow.ARMS;
                int rc = throwSide == 1 ? Glow.THROW_ARM : throwSide == 0 ? Glow.GLOVE_ARM : Glow.ARMS;
                // shoulders, thin and white
                if (!Float.isNaN(a[0]) && !Float.isNaN(a[6])) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Math.max(1f, lw * 0.6f));
                    p.setColor(0xAAFFFFFF);
                    c.drawLine(box.left + a[0] * W, box.top + a[1] * H, box.left + a[6] * W, box.top + a[7] * H, p);
                }
                // the throwing wrist's path so far, glowing
                int ts = throwSide;
                if (ts >= 0) wristTrail(c, p, box, tNow, ts == 0 ? 4 : 10, Glow.THROW_ARM, lw);
                for (int side = 0; side < 2; side++) {
                    int col = side == 0 ? lc : rc;
                    for (int s = 0; s < 2; s++) {
                        int i = side * 6 + s * 2;
                        if (Float.isNaN(a[i]) || Float.isNaN(a[i + 2])) continue;
                        Glow.line(c, p, box.left + a[i] * W, box.top + a[i + 1] * H, box.left + a[i + 2] * W, box.top + a[i + 3] * H, col, lw);
                    }
                }
            }
            // the ball's path up to now
            if (track != null && track.length >= 4) {
                Path path = new Path();
                int n = 0;
                float lx = 0, ly = 0;
                for (int i = 0; i * 2 + 1 < track.length && i < trackT.length; i++) {
                    if (trackT[i] > tNow) break;
                    float x = box.left + track[i * 2] * W, y = box.top + track[i * 2 + 1] * H;
                    if (n == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                    lx = x;
                    ly = y;
                    n++;
                }
                if (n >= 2) {
                    Glow.haloPath(c, p, path, 0xFFFFD166, lw);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(lw);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    p.setColor(0xFFFFD166);
                    c.drawPath(path, p);
                    p.setStrokeCap(Paint.Cap.BUTT);
                }
                if (n >= 1) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xFFFFFFFF);
                    c.drawCircle(lx, ly, Math.max(2f, Ui.dp(3.5f)), p);
                }
            }
            // frame line and label
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, Ui.dp(1.5f)));
            p.setColor(0xCCFFFFFF);
            c.drawRect(box, p);
            txt.setTextAlign(Paint.Align.LEFT);
            txt.setTypeface(Typeface.DEFAULT_BOLD);
            txt.setTextSize(Ui.dp(11));
            txt.setColor(Ui.YELLOW);
            c.drawText(pitcherSeen ? "방금 투구 · 느리게" : "방금 공 · 느리게", box.left + Ui.dp(6), box.top + Ui.dp(15), txt);
            txt.setTypeface(Typeface.DEFAULT);
            txt.setTextAlign(Paint.Align.CENTER);
            return true;
        }

        private float[] armsAt(long tNow) {
            int before = -1, after = -1;
            for (int i = 0; i < t.length; i++) {
                if (arms[i] == null) continue;
                if (t[i] <= tNow) before = i;
                else {
                    after = i;
                    break;
                }
            }
            if (before < 0 && after < 0) return null;
            if (before < 0) return arms[after];
            if (after < 0 || t[after] == t[before]) {
                // no newer pose: keep the last one only for a short while
                return tNow - t[before] < 250_000_000L ? arms[before] : null;
            }
            float f = (tNow - t[before]) / (float) (t[after] - t[before]);
            float[] a = arms[before], b = arms[after], o = new float[12];
            for (int i = 0; i < 12; i++) {
                o[i] = Float.isNaN(a[i]) ? b[i] : Float.isNaN(b[i]) ? a[i] : a[i] + (b[i] - a[i]) * f;
            }
            return o;
        }

        private void wristTrail(Canvas c, Paint p, RectF box, long tNow, int wi, int color, float lw) {
            Path path = new Path();
            int n = 0;
            long from = tNow - 350_000_000L;
            for (int i = 0; i < t.length; i++) {
                if (t[i] > tNow) break;
                if (t[i] < from || arms[i] == null || Float.isNaN(arms[i][wi])) continue;
                float x = box.left + arms[i][wi] * box.width(), y = box.top + arms[i][wi + 1] * box.height();
                if (n == 0) path.moveTo(x, y);
                else path.lineTo(x, y);
                n++;
            }
            if (n < 2) return;
            Glow.haloPath(c, p, path, color, lw);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, lw * 0.7f));
            p.setColor(Glow.alpha(color, 0.75f));
            c.drawPath(path, p);
        }
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final byte[][] ring = new byte[RING][];
    private final long[] rt = new long[RING];
    private int rw, rh, rn;
    private long lastKept;
    private int[] xmap, ymap;
    private int mapW, mapH;
    private HandlerThread thread;
    private Handler work;
    private PoseLandmarker mp;
    private boolean mpFailed;
    private volatile boolean busy;
    /** only keeps pictures while on (the judging screen with the glow setting on) */
    volatile boolean armed;

    PitchReplay(Context c) {
        ctx = c.getApplicationContext();
    }

    /** camera thread */
    @Override
    public void onLuma(byte[] luma, int w, int h, long t) {
        if (!armed || busy) return;
        if (t >= lastKept && t - lastKept < KEEP_GAP_NS) return;
        lastKept = t;
        float s = Math.min(1f, LONG_SIDE / (float) Math.max(w, h));
        int ow = Math.max(16, Math.round(w * s)), oh = Math.max(16, Math.round(h * s));
        synchronized (lock) {
            if (ow != rw || oh != rh) {
                rw = ow;
                rh = oh;
                rn = 0;
                for (int i = 0; i < RING; i++) ring[i] = null;
            }
            if (xmap == null || mapW != w || mapH != h || xmap.length != ow || ymap.length != oh) {
                xmap = new int[ow];
                ymap = new int[oh];
                for (int x = 0; x < ow; x++) xmap[x] = Math.min(w - 1, (int) ((x + 0.5f) * w / ow));
                for (int y = 0; y < oh; y++) ymap[y] = Math.min(h - 1, (int) ((y + 0.5f) * h / oh));
                mapW = w;
                mapH = h;
            }
            int i = rn % RING;
            byte[] b = ring[i];
            if (b == null) b = ring[i] = new byte[ow * oh];
            for (int y = 0; y < oh; y++) {
                int so = ymap[y] * w, o = y * ow;
                for (int x = 0; x < ow; x++) b[o + x] = luma[so + xmap[x]];
            }
            rt[i] = t;
            rn++;
        }
    }

    /**
     * UI thread, after a call. trackView: the ball's path on the view (x, y pairs); trackT: when each point
     * was seen. The clip comes back to the listener on the UI thread.
     */
    void start(float[] trackView, long[] trackT, CameraController cam, final Listener l) {
        if (busy || trackView == null || trackT == null || trackT.length < 2 || cam == null || !cam.mapReady()) return;
        final long from = trackT[0] - BEFORE_NS, to = trackT[trackT.length - 1] + AFTER_NS;
        final List<byte[]> pics = new ArrayList<byte[]>();
        final List<Long> times = new ArrayList<Long>();
        final int w, h;
        synchronized (lock) {
            w = rw;
            h = rh;
            for (int k = Math.max(0, rn - RING); k < rn; k++) {
                int i = k % RING;
                if (ring[i] == null || rt[i] < from || rt[i] > to) continue;
                pics.add(ring[i].clone());
                times.add(rt[i]);
            }
        }
        if (pics.size() < 4 || w <= 0) return;
        final int rot = cam.rot;
        final float dw = cam.dispW, dh = cam.dispH, ox = cam.offX, oy = cam.offY;
        final float[] up = new float[trackView.length];
        for (int i = 0; i + 1 < trackView.length; i += 2) {
            up[i] = (trackView[i] - ox) / dw;
            up[i + 1] = (trackView[i + 1] - oy) / dh;
        }
        final long[] tt = trackT.clone();
        busy = true;
        if (thread == null) {
            thread = new HandlerThread("w2-pitch-replay", Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            work = new Handler(thread.getLooper());
        }
        work.post(new Runnable() {
            public void run() {
                Clip clip = null;
                try {
                    clip = build(pics, times, w, h, rot, up, tt, dw / Math.max(1f, dh));
                } catch (Throwable e) {
                    Log.w(TAG, "replay failed", e);
                } finally {
                    busy = false;
                }
                final Clip done = clip;
                if (done != null) {
                    main.post(new Runnable() {
                        public void run() {
                            l.onClip(done);
                        }
                    });
                }
            }
        });
    }

    /** worker thread */
    private Clip build(List<byte[]> pics, List<Long> times, int w, int h, int rot, float[] up, long[] tt, float viewAspect) {
        int n = pics.size();
        boolean side = rot == 90 || rot == 270;
        int ow = side ? h : w, oh = side ? w : h;
        Clip c = new Clip();
        c.frames = new Bitmap[n];
        c.t = new long[n];
        c.arms = new float[n][];
        c.track = up;
        c.trackT = tt;
        c.aspect = viewAspect > 0 ? viewAspect : ow / (float) oh;
        int step = Math.max(1, (n + MAX_POSES - 1) / MAX_POSES);
        float rx = up[0], ry = up[1];
        int[] argb = new int[ow * oh];
        List<List<float[]>> people = new ArrayList<List<float[]>>();
        for (int f = 0; f < n; f++) {
            byte[] b = pics.get(f);
            for (int oy2 = 0; oy2 < oh; oy2++) {
                float q = (oy2 + 0.5f) / oh;
                for (int ox2 = 0; ox2 < ow; ox2++) {
                    float p = (ox2 + 0.5f) / ow;
                    float u, v; // buffer place of this upright pixel (as CameraController.toBuf)
                    switch (rot) {
                        case 90: u = q; v = 1 - p; break;
                        case 180: u = 1 - p; v = 1 - q; break;
                        case 270: u = 1 - q; v = p; break;
                        default: u = p; v = q;
                    }
                    int x = Math.min(w - 1, (int) (u * w)), y = Math.min(h - 1, (int) (v * h));
                    int g = b[y * w + x] & 255;
                    argb[oy2 * ow + ox2] = 0xFF000000 | (g << 16) | (g << 8) | g;
                }
            }
            Bitmap bm = Bitmap.createBitmap(argb, ow, oh, Bitmap.Config.ARGB_8888);
            List<float[]> found = null;
            if (f % step == 0 || f == n - 1) found = find(bm);
            people.add(found);
            c.frames[f] = bm.copy(Bitmap.Config.RGB_565, false);
            bm.recycle();
            c.t[f] = times.get(f);
        }
        // the pitcher: on each picture, the person with an arm point nearest where the ball was first seen
        float asp = ow / (float) oh;
        float[] lastMid = null;
        for (int f = 0; f < n; f++) {
            List<float[]> all = people.get(f);
            if (all == null || all.isEmpty()) continue;
            float best = Float.MAX_VALUE;
            float[] pick = null;
            for (float[] pp : all) {
                float d = Float.MAX_VALUE;
                for (int j : new int[]{11, 12, 13, 14, 15, 16}) {
                    if (pp[j * 3 + 2] < 0.3f || Float.isNaN(pp[j * 3])) continue;
                    float dx = (pp[j * 3] - rx) * asp, dy = pp[j * 3 + 1] - ry;
                    d = Math.min(d, (float) Math.hypot(dx, dy));
                }
                // stay with the same person from picture to picture
                if (lastMid != null) {
                    float mx = mid(pp, 11, 12, 0), my = mid(pp, 11, 12, 1);
                    if (!Float.isNaN(mx)) d = Math.min(d, (float) Math.hypot((mx - lastMid[0]) * asp, my - lastMid[1]) + 0.05f);
                }
                if (d < best) {
                    best = d;
                    pick = pp;
                }
            }
            if (pick == null || best > 0.4f) continue;
            float[] a = new float[12];
            int[] ids = {11, 13, 15, 12, 14, 16};
            for (int k = 0; k < 6; k++) {
                int j = ids[k];
                boolean ok = pick[j * 3 + 2] >= 0.3f && !Float.isNaN(pick[j * 3]);
                a[k * 2] = ok ? pick[j * 3] : Float.NaN;
                a[k * 2 + 1] = ok ? pick[j * 3 + 1] : Float.NaN;
            }
            c.arms[f] = a;
            float mx = mid(pick, 11, 12, 0), my = mid(pick, 11, 12, 1);
            if (!Float.isNaN(mx)) lastMid = new float[]{mx, my};
        }
        // the throwing arm moves much further than the glove arm
        float lp = 0, rp = 0;
        float[] prev = null;
        int seen = 0;
        for (int f = 0; f < n; f++) {
            float[] a = c.arms[f];
            if (a == null) continue;
            seen++;
            if (prev != null) {
                if (!Float.isNaN(a[4]) && !Float.isNaN(prev[4])) lp += Math.hypot((a[4] - prev[4]) * asp, a[5] - prev[5]);
                if (!Float.isNaN(a[10]) && !Float.isNaN(prev[10])) rp += Math.hypot((a[10] - prev[10]) * asp, a[11] - prev[11]);
            }
            prev = a;
        }
        c.pitcherSeen = seen >= 3;
        if (!c.pitcherSeen) {
            for (int f = 0; f < n; f++) c.arms[f] = null;
        } else if (lp > rp * 1.2f) c.throwSide = 0;
        else if (rp > lp * 1.2f) c.throwSide = 1;
        return c;
    }

    private static float mid(float[] pp, int a, int b, int k) {
        if (pp[a * 3 + 2] < 0.3f || pp[b * 3 + 2] < 0.3f) return Float.NaN;
        return (pp[a * 3 + k] + pp[b * 3 + k]) / 2f;
    }

    /** worker thread: everyone on the picture (33 points: x, y, visibility) */
    private List<float[]> find(Bitmap bm) {
        List<float[]> all = new ArrayList<float[]>();
        if (mpFailed) return all;
        try {
            if (mp == null) {
                PoseLandmarker.PoseLandmarkerOptions o = PoseLandmarker.PoseLandmarkerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("pose_landmarker_full.task").build())
                        .setRunningMode(RunningMode.IMAGE)
                        .setNumPoses(3)
                        .setMinPoseDetectionConfidence(0.4f)
                        .setMinPosePresenceConfidence(0.4f)
                        .build();
                mp = PoseLandmarker.createFromOptions(ctx, o);
            }
            PoseLandmarkerResult res = mp.detect(new BitmapImageBuilder(bm).build());
            for (List<NormalizedLandmark> lms : res.landmarks()) {
                float[] p = new float[33 * 3];
                for (int i = 0; i < 33; i++) {
                    if (i >= lms.size()) {
                        p[i * 3] = p[i * 3 + 1] = Float.NaN;
                        continue;
                    }
                    NormalizedLandmark lm = lms.get(i);
                    p[i * 3] = lm.x();
                    p[i * 3 + 1] = lm.y();
                    Optional<Float> vis = lm.visibility();
                    p[i * 3 + 2] = vis.isPresent() ? vis.get() : 1f;
                }
                all.add(p);
            }
        } catch (Throwable e) {
            // no model in this build, or the phone can't run it: the clip shows the ball's path only
            Log.w(TAG, "pose not available", e);
            mpFailed = true;
        }
        return all;
    }

    void close() {
        armed = false;
        if (work != null) {
            work.post(new Runnable() {
                public void run() {
                    if (mp != null) {
                        try {
                            mp.close();
                        } catch (Throwable ignored) {
                        }
                        mp = null;
                    }
                }
            });
            thread.quitSafely();
            thread = null;
            work = null;
        }
    }
}
