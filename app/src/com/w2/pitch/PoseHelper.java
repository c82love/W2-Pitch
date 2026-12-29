package com.w2.pitch;

import android.graphics.PointF;
import android.media.Image;
import android.os.Handler;
import android.os.Looper;

import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.android.gms.tasks.Task;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

import java.nio.ByteBuffer;

/**
 * 1.1.0: the batter's arms from Google ML Kit pose detection (free, runs on the phone, no internet).
 * Takes a grey copy of a camera frame whenever the last one is done, and keeps the newest
 * shoulder / elbow / wrist points in the upright picture (0..1), the same space as orient().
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

    private final PoseDetector detector;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean busy;
    private byte[] nv21;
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

    PoseHelper() {
        PoseDetectorOptions o = new PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build();
        detector = PoseDetection.getClient(o);
        java.util.Arrays.fill(arms, Float.NaN);
    }

    void setListener(HandsListener l) {
        listener = l;
    }

    void setBodyListener(BodyListener l) {
        bodyListener = l;
    }

    /** Camera thread. Copies the brightness of the frame when the detector is free; skips it otherwise. */
    void offer(Image img, int rotation, final long t) {
        if (busy) return;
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
        Task<Pose> task = detector.process(in);
        task.addOnSuccessListener(new OnSuccessListener<Pose>() {
            public void onSuccess(Pose pose) {
                read(pose, uw, uh, t);
            }
        });
        task.addOnCompleteListener(new OnCompleteListener<Pose>() {
            public void onComplete(Task<Pose> tk) {
                busy = false;
            }
        });
    }

    /** Main thread (ML Kit's default for these callbacks). */
    private void read(Pose pose, float uw, float uh, long t) {
        int[] types = {PoseLandmark.LEFT_SHOULDER, PoseLandmark.LEFT_ELBOW, PoseLandmark.LEFT_WRIST,
                PoseLandmark.RIGHT_SHOULDER, PoseLandmark.RIGHT_ELBOW, PoseLandmark.RIGHT_WRIST};
        for (int i = 0; i < types.length; i++) {
            PoseLandmark lm = pose.getPoseLandmark(types[i]);
            if (lm == null || lm.getInFrameLikelihood() < 0.5f) {
                arms[i * 2] = Float.NaN;
                arms[i * 2 + 1] = Float.NaN;
            } else {
                PointF pt = lm.getPosition();
                arms[i * 2] = pt.x / uw;
                arms[i * 2 + 1] = pt.y / uh;
            }
        }
        if (bodyListener != null) {
            for (int i = 0; i < SwingMath.JOINTS; i++) {
                PoseLandmark lm = pose.getPoseLandmark(SwingMath.LANDMARK[i]);
                if (lm == null || lm.getInFrameLikelihood() < 0.5f) {
                    body[i * 2] = Float.NaN;
                    body[i * 2 + 1] = Float.NaN;
                } else {
                    PointF pt = lm.getPosition();
                    body[i * 2] = pt.x / uw;
                    body[i * 2 + 1] = pt.y / uh;
                }
            }
            bodyListener.onBody(t, body.clone(), uw / uh);
        }
        if (gateL >= 0) {
            float cx = 0, cy = 0;
            int k = 0;
            for (int ty : new int[]{PoseLandmark.LEFT_SHOULDER, PoseLandmark.RIGHT_SHOULDER, PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP}) {
                PoseLandmark lm = pose.getPoseLandmark(ty);
                if (lm == null || lm.getInFrameLikelihood() < 0.5f) continue;
                cx += lm.getPosition().x / uw;
                cy += lm.getPosition().y / uh;
                k++;
            }
            if (k < 2) return;
            cx /= k;
            cy /= k;
            if (cx < gateL || cx > gateR || cy < gateT || cy > gateB) return;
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

    void close() {
        detector.close();
    }
}
