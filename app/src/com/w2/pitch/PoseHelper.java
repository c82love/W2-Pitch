package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PointF;
import android.media.Image;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.android.gms.tasks.Task;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.ByteBufferExtractor;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The batter's body from the phone's camera (free, runs on the phone, no internet).
 *
 * 1.1.0: Google ML Kit pose detection (one person, grey picture).
 * 1.3.4: Google MediaPipe Pose Landmarker (Apache 2.0) is the new engine and the default. It finds
 * up to three people in a colour picture, and this class keeps the one standing in the batter's
 * place, so someone sitting or walking by is left out. It also tells which parts of the picture are
 * a person (the "mask"), so the bat colour is not looked for on clothes. The body points get a
 * One Euro filter: still points stop shaking, fast ones (a swing) pass almost as they are.
 * ML Kit stays as the old engine (a setting), and is used when the new one cannot start.
 *
 * All points are in the upright picture (0..1), the same space as orient().
 */
final class PoseHelper {
    interface HandsListener {
        void onHands(long t, float p, float q);
    }

    /** 1.3.0 swing practice: the whole body (SwingMath's 13 points), every frame the detector finishes. */
    interface BodyListener {
        /** body = 26 numbers (p, q of 13 points in the upright picture, 0..1, NaN = not seen); aspect = width / height */
        void onBody(long t, float[] body, float aspect);
    }

    static final String PREF = "pose_engine"; // 1 = new (MediaPipe), 0 = old (ML Kit)
    static final String[] ENGINE_NAMES = {"예전 엔진", "새 엔진"};
    /** the choice on the screens: new first */
    static final String[] ENGINE_NAMES_UI = {"새 엔진", "예전 엔진"};
    private static final String TAG = "W2POSE";
    private static final String MODEL_FULL = "pose_landmarker_full.task", MODEL_LITE = "pose_landmarker_lite.task";
    /** past this many ms a frame on average the lighter model is used */
    private static final float SLOW_MS = 70f;
    private static final int LONG_SIDE = 480;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context ctx;
    private volatile boolean busy;
    private HandsListener listener;
    private BodyListener bodyListener;
    /** 1.3.0: the 13 body points of the newest frame (see BodyListener) */
    final float[] body = new float[26];

    /** l shoulder, l elbow, l wrist, r shoulder, r elbow, r wrist as (p, q); NaN = not seen */
    final float[] arms = new float[12];
    /** the middle of the hands (or the one wrist seen), and when its frame was taken (nanoTime, 0 = never) */
    volatile float handP, handQ;
    /**
     * 1.3.2: where the batter stands, in upright picture units (0..1). When gateL >= 0 the hands
     * count only if the middle of that person's shoulders and hips is inside; someone sitting or
     * walking elsewhere on the picture gives no hands at all.
     */
    volatile float gateL = -1, gateR = 2, gateT = -1, gateB = 2;
    volatile long handsAt;
    /**
     * 1.3.4: where the batter should be (upright 0..1: left, right, feet line, head line); with
     * several people on the picture the one who fits it best is kept. prefL < 0 = not set.
     */
    volatile float prefL = -1, prefR = 2, prefFeet = 1, prefHead = 0;

    /** 1.3.4: which cells of BatTracker's 32 x 24 grid (camera buffer) are a person, and when (nanoTime) */
    final boolean[] personCell = new boolean[BatTracker.CELLS];
    volatile long personAt;

    /** what is running now, for the screen: engine name, ms per frame, people seen */
    volatile String engineName = "";
    volatile float msPerFrame;
    volatile int people;

    // ---- old engine
    private PoseDetector mlkit;
    private byte[] nv21;

    // ---- new engine
    private final boolean useMp;
    private HandlerThread mpThread;
    private Handler mpHandler;
    private PoseLandmarker mp;
    private boolean mpLite;
    private volatile boolean mpFailed;
    private int[] argb;
    private long lastMpMs = -1;
    private float msSum;
    private int msN;

    // ---- choosing and smoothing
    private float lastCx = Float.NaN, lastCy;
    private long lastPickT;
    private final OneEuro[] euro = new OneEuro[26];

    PoseHelper(Context c) {
        ctx = c.getApplicationContext();
        java.util.Arrays.fill(arms, Float.NaN);
        for (int i = 0; i < euro.length; i++) euro[i] = new OneEuro(1.5f, 3f, 1f);
        useMp = ctx.getSharedPreferences("w2pitch", Context.MODE_PRIVATE).getInt(PREF, 1) == 1;
        if (useMp) {
            mpThread = new HandlerThread("w2-pose");
            mpThread.start();
            mpHandler = new Handler(mpThread.getLooper());
            engineName = ENGINE_NAMES[1];
        } else {
            startMlkit();
        }
    }

    private synchronized void startMlkit() {
        if (mlkit != null) return;
        PoseDetectorOptions o = new PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build();
        mlkit = PoseDetection.getClient(o);
        if (!useMp) engineName = ENGINE_NAMES[0];
    }

    void setListener(HandsListener l) {
        listener = l;
    }

    void setBodyListener(BodyListener l) {
        bodyListener = l;
    }

    /** Camera thread. Takes a copy of the frame when the engine is free; skips it otherwise. */
    void offer(Image img, int rotation, final long t) {
        if (busy) return;
        if (useMp && !mpFailed) offerMp(img, rotation, t);
        else offerMlkit(img, rotation, t);
    }

    // ------------------------------------------------------------------ old engine (ML Kit)

    private void offerMlkit(Image img, int rotation, final long t) {
        if (mlkit == null) startMlkit();
        final int w = img.getWidth(), h = img.getHeight();
        int need = w * h * 3 / 2;
        if (nv21 == null || nv21.length != need) {
            nv21 = new byte[need];
            java.util.Arrays.fill(nv21, w * h, need, (byte) 128); // no colour: grey is enough to find a person
        }
        Image.Plane y = img.getPlanes()[0];
        ByteBuffer b = y.getBuffer();
        int rs = y.getRowStride(), ps = y.getPixelStride();
        if (ps == 1) {
            for (int r = 0; r < h; r++) {
                b.position(r * rs);
                b.get(nv21, r * w, w);
            }
        } else {
            for (int r = 0; r < h; r++) for (int c = 0; c < w; c++) nv21[r * w + c] = b.get(r * rs + c * ps);
        }
        b.rewind();
        final boolean side = rotation == 90 || rotation == 270;
        final float uw = side ? h : w, uh = side ? w : h;
        InputImage in = InputImage.fromByteArray(nv21, w, h, rotation, InputImage.IMAGE_FORMAT_NV21);
        busy = true;
        final long t0 = SystemClock.elapsedRealtime();
        Task<Pose> task = mlkit.process(in);
        task.addOnSuccessListener(new OnSuccessListener<Pose>() {
            public void onSuccess(Pose pose) {
                timed(SystemClock.elapsedRealtime() - t0);
                float[] p = new float[33 * 3];
                for (int i = 0; i < 33; i++) {
                    PoseLandmark lm = pose.getPoseLandmark(i);
                    if (lm == null) {
                        p[i * 3] = Float.NaN;
                        p[i * 3 + 1] = Float.NaN;
                        continue;
                    }
                    PointF pt = lm.getPosition();
                    p[i * 3] = pt.x / uw;
                    p[i * 3 + 1] = pt.y / uh;
                    p[i * 3 + 2] = lm.getInFrameLikelihood();
                }
                List<float[]> all = new ArrayList<float[]>();
                if (!pose.getAllPoseLandmarks().isEmpty()) all.add(p);
                people = all.size();
                handle(all, uw / uh, t);
            }
        });
        task.addOnCompleteListener(new OnCompleteListener<Pose>() {
            public void onComplete(Task<Pose> tk) {
                busy = false;
            }
        });
    }

    // ------------------------------------------------------------------ new engine (MediaPipe)

    /** Camera thread: a small colour copy of the frame, turned upright. */
    private void offerMp(Image img, final int rotation, final long t) {
        final int w = img.getWidth(), h = img.getHeight();
        final boolean side = rotation == 90 || rotation == 270;
        float uw = side ? h : w, uh = side ? w : h;
        float s = LONG_SIDE / Math.max(uw, uh);
        if (s > 1) s = 1;
        final int ow = Math.max(16, Math.round(uw * s)), oh = Math.max(16, Math.round(uh * s));
        if (argb == null || argb.length != ow * oh) argb = new int[ow * oh];
        Image.Plane[] pl = img.getPlanes();
        ByteBuffer yb = pl[0].getBuffer(), ub = pl[1].getBuffer(), vb = pl[2].getBuffer();
        int yrs = pl[0].getRowStride(), yps = pl[0].getPixelStride();
        int urs = pl[1].getRowStride(), ups = pl[1].getPixelStride();
        int vrs = pl[2].getRowStride(), vps = pl[2].getPixelStride();
        for (int oy = 0; oy < oh; oy++) {
            float q = (oy + 0.5f) / oh;
            for (int ox = 0; ox < ow; ox++) {
                float p = (ox + 0.5f) / ow;
                float u, v; // buffer place of this upright pixel
                switch (rotation) {
                    case 90: u = q; v = 1 - p; break;
                    case 180: u = 1 - p; v = 1 - q; break;
                    case 270: u = 1 - q; v = p; break;
                    default: u = p; v = q;
                }
                int x = Math.min(w - 1, (int) (u * w)), y = Math.min(h - 1, (int) (v * h));
                int Y = yb.get(y * yrs + x * yps) & 255;
                int U = (ub.get((y >> 1) * urs + (x >> 1) * ups) & 255) - 128;
                int V = (vb.get((y >> 1) * vrs + (x >> 1) * vps) & 255) - 128;
                int r = Y + ((359 * V) >> 8), g = Y - ((88 * U + 183 * V) >> 8), b = Y + ((454 * U) >> 8);
                r = r < 0 ? 0 : r > 255 ? 255 : r;
                g = g < 0 ? 0 : g > 255 ? 255 : g;
                b = b < 0 ? 0 : b > 255 ? 255 : b;
                argb[oy * ow + ox] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        final Bitmap bm = Bitmap.createBitmap(argb, ow, oh, Bitmap.Config.ARGB_8888);
        busy = true;
        mpHandler.post(new Runnable() {
            public void run() {
                try {
                    runMp(bm, rotation, ow, oh, t);
                } catch (Throwable e) {
                    Log.w(TAG, "new engine failed, using the old one", e);
                    mpFailed = true;
                    engineName = ENGINE_NAMES[0] + " (새 엔진을 못 써서)";
                } finally {
                    bm.recycle();
                    busy = false;
                }
            }
        });
    }

    /** Worker thread. */
    private void runMp(Bitmap bm, int rotation, int ow, int oh, long t) {
        if (mp == null) {
            PoseLandmarker.PoseLandmarkerOptions o = PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(mpLite ? MODEL_LITE : MODEL_FULL).build())
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumPoses(3)
                    .setMinPoseDetectionConfidence(0.5f)
                    .setMinPosePresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .setOutputSegmentationMasks(true)
                    .build();
            mp = PoseLandmarker.createFromOptions(ctx, o);
            engineName = ENGINE_NAMES[1] + (mpLite ? " (가벼운 모델)" : "");
            msSum = 0;
            msN = 0;
            Log.i(TAG, "start " + engineName);
        }
        long ms = t / 1_000_000L;
        if (ms <= lastMpMs) ms = lastMpMs + 1;
        lastMpMs = ms;
        MPImage im = new BitmapImageBuilder(bm).build();
        long t0 = SystemClock.elapsedRealtime();
        PoseLandmarkerResult res = mp.detectForVideo(im, ms);
        timed(SystemClock.elapsedRealtime() - t0);
        final List<float[]> all = new ArrayList<float[]>();
        for (List<NormalizedLandmark> lms : res.landmarks()) {
            float[] p = new float[33 * 3];
            for (int i = 0; i < 33; i++) {
                if (i >= lms.size()) {
                    p[i * 3] = Float.NaN;
                    p[i * 3 + 1] = Float.NaN;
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
        readMasks(res, rotation);
        people = all.size();
        final float aspect = ow / (float) oh;
        final long tt = t;
        main.post(new Runnable() {
            public void run() {
                handle(all, aspect, tt);
            }
        });
        // slow phone: the lighter model, once
        if (!mpLite && msN >= 20 && msSum / msN > SLOW_MS) {
            Log.i(TAG, "slow (" + Math.round(msSum / msN) + " ms), lighter model");
            mp.close();
            mp = null;
            mpLite = true;
        }
    }

    /** Worker thread: every person's mask, on BatTracker's grid of the camera buffer. */
    private void readMasks(PoseLandmarkerResult res, int rotation) {
        Optional<List<MPImage>> ms = res.segmentationMasks();
        boolean[] cell = new boolean[BatTracker.CELLS];
        if (ms.isPresent()) {
            for (MPImage m : ms.get()) {
                int mw = m.getWidth(), mh = m.getHeight();
                ByteBuffer bb = ByteBufferExtractor.extract(m);
                bb.order(ByteOrder.nativeOrder());
                FloatBuffer fb = bb.asFloatBuffer();
                if (fb.capacity() < mw * mh) continue;
                for (int i = 0; i < BatTracker.CELLS; i++) {
                    if (cell[i]) continue;
                    float u = (i % BatTracker.GW + 0.5f) / BatTracker.GW, v = (i / BatTracker.GW + 0.5f) / BatTracker.GH;
                    float p, q; // upright place of this buffer cell
                    switch (rotation) {
                        case 90: p = 1 - v; q = u; break;
                        case 180: p = 1 - u; q = 1 - v; break;
                        case 270: p = v; q = 1 - u; break;
                        default: p = u; q = v;
                    }
                    int x = Math.min(mw - 1, (int) (p * mw)), y = Math.min(mh - 1, (int) (q * mh));
                    if (fb.get(y * mw + x) > 0.5f) cell[i] = true;
                }
            }
        }
        System.arraycopy(cell, 0, personCell, 0, cell.length);
        personAt = System.nanoTime();
    }

    private void timed(long ms) {
        msSum += ms;
        msN++;
        msPerFrame = msPerFrame == 0 ? ms : msPerFrame * 0.9f + ms * 0.1f;
        if (msN == 5 || msN % 30 == 0) Log.i(TAG, engineName + " " + Math.round(msPerFrame) + " ms/frame, people " + people);
    }

    /** the engine this helper was made for (PREF): 1 = new, 0 = old */
    int engine() {
        return useMp ? 1 : 0;
    }

    /** the engine set by the user (PREF) */
    static int wanted(Context c) {
        return c.getSharedPreferences("w2pitch", Context.MODE_PRIVATE).getInt(PREF, 1);
    }

    /** one short line for the screen, like "새 엔진 · 35ms" */
    String label() {
        String n = engineName;
        return msPerFrame > 0 ? n + " · " + Math.round(msPerFrame) + "ms" : n;
    }

    // ------------------------------------------------------------------ the batter among the people

    /** Main thread. */
    private void handle(List<float[]> all, float aspect, long t) {
        float[] p = pick(all);
        int[] types = {11, 13, 15, 12, 14, 16}; // l shoulder, elbow, wrist, r shoulder, elbow, wrist
        for (int i = 0; i < types.length; i++) {
            arms[i * 2] = seen(p, types[i]) ? p[types[i] * 3] : Float.NaN;
            arms[i * 2 + 1] = seen(p, types[i]) ? p[types[i] * 3 + 1] : Float.NaN;
        }
        if (bodyListener != null) {
            boolean jump = p == null || t - lastPickT > 500_000_000L;
            for (int i = 0; i < SwingMath.JOINTS; i++) {
                int k = SwingMath.LANDMARK[i];
                for (int c = 0; c < 2; c++) {
                    float raw = seen(p, k) ? p[k * 3 + c] : Float.NaN;
                    if (jump) euro[i * 2 + c].reset();
                    body[i * 2 + c] = euro[i * 2 + c].filter(raw, t);
                }
            }
            bodyListener.onBody(t, body.clone(), aspect);
        }
        if (p == null) return;
        lastPickT = t;
        if (gateL >= 0) {
            float[] c = center(p);
            if (c == null || c[0] < gateL || c[0] > gateR || c[1] < gateT || c[1] > gateB) return;
        }
        float sp = 0, sq = 0;
        int n = 0;
        for (int i : new int[]{2, 5}) {
            if (!Float.isNaN(arms[i * 2])) {
                sp += arms[i * 2];
                sq += arms[i * 2 + 1];
                n++;
            }
        }
        if (n == 0) return;
        handP = sp / n;
        handQ = sq / n;
        handsAt = t;
        if (listener != null) listener.onHands(t, handP, handQ);
    }

    private static boolean seen(float[] p, int k) {
        return p != null && !Float.isNaN(p[k * 3]) && p[k * 3 + 2] >= 0.5f;
    }

    /** the middle of the shoulders and hips seen (at least two), or null */
    private static float[] center(float[] p) {
        float cx = 0, cy = 0;
        int k = 0;
        for (int ty : new int[]{11, 12, 23, 24}) {
            if (!seen(p, ty)) continue;
            cx += p[ty * 3];
            cy += p[ty * 3 + 1];
            k++;
        }
        return k < 2 ? null : new float[]{cx / k, cy / k};
    }

    /**
     * 1.3.4: with several people, keep the one in the batter's place: inside the gate, nearest the
     * batter's place, standing, feet seen and about the right size, and the same person as a moment
     * ago when it is close.
     */
    private float[] pick(List<float[]> all) {
        if (all.size() == 1 && gateL < 0 && prefL < 0) {
            float[] c = center(all.get(0));
            if (c != null) {
                lastCx = c[0];
                lastCy = c[1];
            }
            return all.get(0);
        }
        float[] best = null, bc = null;
        float bestS = -1e9f;
        for (float[] p : all) {
            float[] c = center(p);
            if (c == null) continue;
            float s = 0;
            if (gateL >= 0) s += (c[0] >= gateL && c[0] <= gateR && c[1] >= gateT && c[1] <= gateB) ? 10 : -10;
            if (prefL >= 0) {
                float dx = c[0] < prefL ? prefL - c[0] : c[0] > prefR ? c[0] - prefR : 0;
                s += 4 - 20 * dx;
                float sy = Math.min(y(p, 11), y(p, 12)), hy = Math.max(y(p, 23), y(p, 24));
                float ay = Math.max(yOr(p, 27), yOr(p, 28));
                if (ay > 0) s += 1;
                if (ay > 0 && !Float.isNaN(sy) && !Float.isNaN(hy) && sy < hy && hy < ay) s += 1;
                float kid = prefFeet - prefHead;
                if (ay > 0 && !Float.isNaN(sy) && kid > 0) {
                    float r = (ay - sy) / kid;
                    if (r > 0.4f && r < 1.4f) s += 1;
                }
            }
            if (!Float.isNaN(lastCx) && Math.abs(c[0] - lastCx) < 0.08f && Math.abs(c[1] - lastCy) < 0.1f) s += 2;
            if (s > bestS) {
                bestS = s;
                best = p;
                bc = c;
            }
        }
        if (bc != null) {
            lastCx = bc[0];
            lastCy = bc[1];
        }
        return best;
    }

    private static float y(float[] p, int k) {
        return seen(p, k) ? p[k * 3 + 1] : Float.NaN;
    }

    private static float yOr(float[] p, int k) {
        return seen(p, k) ? p[k * 3 + 1] : -1;
    }

    void close() {
        if (mlkit != null) mlkit.close();
        if (mpHandler != null) {
            mpHandler.post(new Runnable() {
                public void run() {
                    try {
                        if (mp != null) mp.close();
                    } catch (Throwable ignored) {
                    }
                    mp = null;
                    mpThread.quitSafely();
                }
            });
        }
    }

    /**
     * One Euro filter (Casiez, Roussel and Vogel, 2012): a smoothing that follows fast moves.
     * Still: strong smoothing (min cutoff). Fast: the cutoff rises with the speed (beta), so a
     * swing is not held back.
     */
    static final class OneEuro {
        final float minCut, beta, dCut;
        private float x = Float.NaN, dx;
        private long t;

        OneEuro(float minCut, float beta, float dCut) {
            this.minCut = minCut;
            this.beta = beta;
            this.dCut = dCut;
        }

        void reset() {
            x = Float.NaN;
            dx = 0;
        }

        float filter(float v, long tn) {
            if (Float.isNaN(v)) {
                reset();
                return Float.NaN;
            }
            if (Float.isNaN(x) || tn <= t) {
                x = v;
                dx = 0;
                t = tn;
                return v;
            }
            float dt = (tn - t) / 1e9f;
            t = tn;
            if (dt > 0.5f) {
                x = v;
                dx = 0;
                return v;
            }
            float d = (v - x) / dt;
            dx += alpha(dt, dCut) * (d - dx);
            float cut = minCut + beta * Math.abs(dx);
            x += alpha(dt, cut) * (v - x);
            return x;
        }

        private static float alpha(float dt, float cut) {
            float tau = 1f / (2f * (float) Math.PI * cut);
            return 1f / (1f + tau / dt);
        }
    }
}
