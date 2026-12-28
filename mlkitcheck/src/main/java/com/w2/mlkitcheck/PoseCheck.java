package com.w2.mlkitcheck;

import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

/** Only proves that ML Kit pose detection downloads and compiles. Not used by the app. */
public final class PoseCheck {
    private PoseCheck() {
    }

    public static PoseDetector make() {
        PoseDetectorOptions o = new PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build();
        return PoseDetection.getClient(o);
    }
}
