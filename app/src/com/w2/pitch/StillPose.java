package com.w2.pitch;

import android.content.Context;
import android.graphics.Bitmap;

import com.google.android.gms.tasks.Tasks;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 1.4.32: the people on one still picture (the side camera's zone screen), to set the zone's height from the
 * batter's body. Free and on the phone: MediaPipe Pose Landmarker (Apache 2.0), or Google ML Kit when it cannot
 * start. Worker thread only.
 */
final class StillPose {
    private static final int LONG_SIDE = 480;
    private final Context ctx;
    private PoseLandmarker mp;
    private boolean mpFailed;
    private PoseDetector mlkit;

    StillPose(Context c) {
        ctx = c.getApplicationContext();
    }

    /**
     * People on a camera picture's brightness (w x h, turned by rot to stand upright). Each person is
     * 33 points as (x, y, seen) in the upright picture (0..1); seen is 0..1.
     */
    synchronized List<float[]> find(byte[] y, int w, int h, int rot) {
        int uw = rot % 180 == 90 ? h : w, uh = rot % 180 == 90 ? w : h;
        float s = Math.min(1f, LONG_SIDE / (float) Math.max(uw, uh));
        int ow = Math.max(16, Math.round(uw * s)), oh = Math.max(16, Math.round(uh * s));
        int[] px = new int[ow * oh];
        for (int j = 0; j < oh; j++) {
            float q = (j + 0.5f) / oh;
            for (int i = 0; i < ow; i++) {
                float p = (i + 0.5f) / ow;
                float u, v;
                switch (rot) {
                    case 90: u = q; v = 1 - p; break;
                    case 180: u = 1 - p; v = 1 - q; break;
                    case 270: u = 1 - q; v = p; break;
                    default: u = p; v = q; break;
                }
                int bx = Math.min(w - 1, Math.max(0, (int) (u * w)));
                int by = Math.min(h - 1, Math.max(0, (int) (v * h)));
                int g = y[by * w + bx] & 0xff;
                px[j * ow + i] = 0xFF000000 | (g << 16) | (g << 8) | g;
            }
        }
        Bitmap bm = Bitmap.createBitmap(px, ow, oh, Bitmap.Config.ARGB_8888);
        try {
            if (!mpFailed) {
                try {
                    return findMp(bm);
                } catch (Throwable e) {
                    mpFailed = true;
                }
            }
            return findMlkit(bm, ow, oh);
        } catch (Throwable e) {
            return new ArrayList<float[]>();
        } finally {
            bm.recycle();
        }
    }

    private List<float[]> findMp(Bitmap bm) {
        if (mp == null) {
            PoseLandmarker.PoseLandmarkerOptions o = PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("pose_landmarker_full.task").build())
                    .setRunningMode(RunningMode.IMAGE)
                    .setNumPoses(3)
                    .setMinPoseDetectionConfidence(0.5f)
                    .setMinPosePresenceConfidence(0.5f)
                    .build();
            mp = PoseLandmarker.createFromOptions(ctx, o);
        }
        PoseLandmarkerResult res = mp.detect(new BitmapImageBuilder(bm).build());
        List<float[]> all = new ArrayList<float[]>();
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
        return all;
    }

    private List<float[]> findMlkit(Bitmap bm, int ow, int oh) throws Exception {
        if (mlkit == null) {
            mlkit = PoseDetection.getClient(new PoseDetectorOptions.Builder()
                    .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build());
        }
        Pose pose = Tasks.await(mlkit.process(InputImage.fromBitmap(bm, 0)));
        List<float[]> all = new ArrayList<float[]>();
        if (pose.getAllPoseLandmarks().isEmpty()) return all;
        float[] p = new float[33 * 3];
        for (int i = 0; i < 33; i++) {
            PoseLandmark lm = pose.getPoseLandmark(i);
            if (lm == null) {
                p[i * 3] = p[i * 3 + 1] = Float.NaN;
                continue;
            }
            p[i * 3] = lm.getPosition().x / ow;
            p[i * 3 + 1] = lm.getPosition().y / oh;
            p[i * 3 + 2] = lm.getInFrameLikelihood();
        }
        all.add(p);
        return all;
    }

    synchronized void close() {
        if (mp != null) {
            try {
                mp.close();
            } catch (Throwable ignored) {
            }
            mp = null;
        }
        if (mlkit != null) {
            mlkit.close();
            mlkit = null;
        }
    }
}
