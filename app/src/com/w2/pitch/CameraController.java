package com.w2.pitch;

import android.app.Activity;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Back camera: shows the preview on a TextureView and hands small YUV frames
 * to the listener on a background thread. Also knows how the camera picture
 * sits on the screen, so points can be moved between the picture ("buffer")
 * and the screen ("view").
 */
final class CameraController {

    interface Listener {
        /** Called on the camera thread. Do not keep the image. */
        void onFrame(Image image);

        /** Called on the main thread. */
        void onFps(float fps, int targetFps);

        /** Called on the main thread. */
        void onCameraError(String message);

        /** Called on the main thread whenever the picture's place on screen changes. */
        void onMapChanged();

        /** 0.8.4: 120-frame mode, on the graphics chip's thread. Same as onFrame, in plane form. */
        void onGlFrame(BallDetector.Plane[] planes, int w, int h, long timestamp);

        /** 0.8.4: the 120-frame mode could not run on this phone; the camera went back to normal speed. Main thread. */
        void onHighSpeedFailed(String why);
    }

    /** Test recording events, on the camera thread. */
    interface RecListener {
        /** Recording runs; file is the clip being written now (a new one each time the last got full). */
        void onRecClip(File file, int index, long sensorTs);

        /** Recording ended (stopped, or failed with a message). */
        void onRecStopped(String error);

        /** Next clip file to write when the current one is full. */
        File nextRecFile(int index);
    }

    /** Clips stay small enough to send in a chat (under 30 MB with the log). */
    static final long REC_MAX_BYTES = 24L * 1024 * 1024;
    static final int REC_BITRATE = 8_000_000;

    private MediaRecorder recorder;
    private Surface recSurface;
    private RecListener recListener;
    private Size recSize;
    private int recIndex;
    private boolean recPendingStart;
    // the clip just started: the next camera frame's time marks the start of its video
    private volatile boolean clipTsPending;
    private volatile boolean recording;
    private volatile long lastFrameTs;

    private final Activity act;
    private final TextureView tv;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    /**
     * 1.4.3: one camera thread for the whole app, kept while the app runs. Before, every start made a
     * new thread and the old one was closing the camera at the same time, so a quick leave and come
     * back (or pitching to batting) could open the camera before it was let go. Now closing and
     * opening are done one after the other on this thread, from every screen.
     */
    private static HandlerThread sThread;
    private static Handler sBg;

    private static Handler camThread() {
        synchronized (CameraController.class) {
            if (sThread == null) {
                sThread = new HandlerThread("w2-camera");
                sThread.start();
                sBg = new Handler(sThread.getLooper());
            }
            return sBg;
        }
    }

    /** camera thread: cameras asked to open or not yet fully closed (any screen); a new open waits for 0 */
    private static int sOutstanding;
    private static long sOutstandingSince;
    /** which start this is; work posted for an earlier start sees another number and does nothing */
    private volatile int gen;
    private Handler bg;
    private CameraDevice device;
    /** the callback of the camera now open (or opening) */
    private DevCb devCb;
    /** 1.4.3: the preview picture made for the camera view, let go once its session has closed */
    private Surface ownedPreview;
    private CameraCaptureSession session;
    private ImageReader reader;
    private boolean running;
    private boolean opening;

    private Size previewSize;
    private Size analysisSize;
    // 0.8.4 120-frame mode: asked for by the user, and whether it is running now
    volatile boolean wantHighSpeed;
    private volatile boolean hsActive, hsFailed;
    /**
     * 1.4.3: the phone itself refused every way of asking for the fast mode (not a slow start or a
     * camera hiccup). Only this is kept from one start to the next, until the fast mode is turned on
     * again or '고속 다시 시도' is pressed; anything else tries the fast mode again at the next start.
     */
    private volatile boolean hsRefused;
    /** this start: every failed way so far was a refusal by the phone */
    private boolean hsAllRefusals;
    /** 1.4.3: why the camera is at normal speed although the fast mode is on (short, for the screen); null when not */
    private volatile String hsReason;
    /** 1.4.3: highest normal frame rate asked for (batting uses its own setting, 30 or 60) */
    private volatile int normalCap = FPS_MAX;
    /** 1.4.3: the front camera (swing practice / TV batting only; never the fast mode) */
    private volatile boolean front, frontOpen;
    private Size hsSize, normalAnalysis, normalPreview;
    private Range<Integer> hsRange;
    /**
     * 1.3.5: every way to ask for 120 frames this phone lists (picture size + fps range), best
     * first; when one is refused the next is tried, and what happened to each is kept for the screen.
     */
    private final List<Size> hsPlanSize = new ArrayList<Size>();
    /** screen check only (see createSession) */
    static volatile boolean debugGlView;
    /** 1.3.6: 120 (default) or 240 */
    private volatile int hsWantFps = 120;
    private final List<Range<Integer>> hsPlanRange = new ArrayList<Range<Integer>>();
    private int hsTry;
    /**
     * 1.4.7: the fast mode froze, would not start or was refused in this run of the app. Every later start
     * (the zone screen, the judging screen, coming back from settings) then opens at normal speed at once,
     * instead of trying the fast mode again and leaving the picture frozen for many seconds each time.
     * Only '고속 다시 시도' (or turning the fast mode on again in the settings) clears it.
     */
    private static volatile boolean sHsGaveUp;
    private static volatile String sHsGaveUpWhy;
    /** 1.4.7: tries to open again after the camera would not open or was lost; full restarts after it got stuck */
    private int openRetries, hardRestarts;
    private volatile long startAt;

    /** 1.4.7: try the fast mode again on the next start (the '고속 다시 시도' button, or the user turned it on) */
    static void allowHighSpeedAgain() {
        sHsGaveUp = false;
        sHsGaveUpWhy = null;
    }
    private final List<String> hsLog = new ArrayList<String>();
    private volatile String hsOkNote;
    private GlReader glReader;
    /**
     * 1.3.7: two roads for the fast mode. The screen kind of picture got only a quarter of the frames
     * on the S25+ (120 asked, 30 arrived), so the video recorder road (CodecPipe) comes first; the
     * 1.3.6 screen road stays as the last try.
     */
    static final int M_CODEC = 0, M_GL = 1;
    private final List<Integer> hsPlanMethod = new ArrayList<Integer>();
    private int hsMethod = M_CODEC;
    private CodecPipe codec;
    /** screen check only: the normal camera through the video recorder road */
    static volatile boolean debugCodec;
    // 1.3.7: frames the camera made (from its own reports) and frames the app looked at
    private long camWinStart;
    private int camFrames;
    private volatile float camFps, procFps;
    private long lastProcTs, lastCamTs, procTotal, encAtWin, procAtWin;
    private int lostWin;
    private volatile int lostPerSec;
    private volatile long lostTotal;
    private final CameraCaptureSession.CaptureCallback camCount = new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult res) {
            Long ts = res.get(CaptureResult.SENSOR_TIMESTAMP);
            if (ts == null) return;
            // 1.3.8: one count per picture taken (the same picture can be reported again)
            if (ts <= lastCamTs) return;
            lastCamTs = ts;
            if (camWinStart == 0) {
                camWinStart = ts;
                camFrames = 0;
            }
            camFrames++;
            long dt = ts - camWinStart;
            if (dt >= 1_000_000_000L) {
                camFps = camFrames * 1e9f / dt;
                camWinStart = ts;
                camFrames = 0;
            }
        }
    };
    private int sensorOrientation = 90;
    private Range<Integer> fpsRange;
    private boolean triedFallback;

    // where the picture sits on the TextureView
    volatile int rot;
    /** 0.8.5: the phone is fixed upside down (on a wall): turn the picture half round on the screen. */
    volatile boolean flip180;
    volatile float offX, offY, dispW, dispH;

    // digital zoom: the part of the camera's full picture ("field") that is shown, all 0..1 of the field
    private Rect activeArray;
    private volatile float maxZoom = 1f;
    private volatile float zoom = 1f, zoomCx = 0.5f, zoomCy = 0.5f;
    private Surface curPreview, curReader;

    private long fpsWindowStart;
    private int fpsFrames;

    CameraController(Activity act, TextureView tv, Listener listener) {
        this.act = act;
        this.tv = tv;
        this.listener = listener;
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (!running) return;
                final int g = gen;
                camThread().post(new Runnable() {
                    @Override
                    public void run() {
                        if (!running || gen != g) return;
                        // 1.4.3: the view got a new picture board while the camera was already open
                        // (before, nothing happened and the screen stayed black): set the camera up again on it
                        if (device != null) closeSessionThen(new Runnable() {
                            public void run() {
                                if (running && gen == g && device != null) createSession();
                            }
                        });
                        else open();
                    }
                });
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                updateTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                // 1.4.3: the picture board is gone: stop sending to it (it is set up again when a new one comes)
                if (running) {
                    final int g = gen;
                    camThread().post(new Runnable() {
                        @Override
                        public void run() {
                            if (running && gen == g && session != null) closeSessionThen(null);
                        }
                    });
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });
    }

    float zoom() {
        return zoom;
    }

    float maxZoom() {
        return maxZoom;
    }

    /** The shown part of the full field: {left, top, width, height}, 0..1. */
    float[] crop() {
        float z = zoom, cw = 1f / z, ch = 1f / z;
        float l = clamp01(zoomCx - cw / 2f, 1f - cw), t = clamp01(zoomCy - ch / 2f, 1f - ch);
        return new float[]{l, t, cw, ch};
    }

    private static float clamp01(float v, float max) {
        return Math.max(0f, Math.min(max, v));
    }

    /** Picture point (0..1 of what is shown now) to the full field (0..1). */
    PointF bufToField(float u, float v) {
        float[] c = crop();
        return new PointF(c[0] + u * c[2], c[1] + v * c[3]);
    }

    PointF fieldToBuf(float fu, float fv) {
        float[] c = crop();
        return new PointF((fu - c[0]) / c[2], (fv - c[1]) / c[3]);
    }

    /** Zoom in or out keeping the shown centre at (cx, cy) of the full field. Main thread. */
    void setZoom(float z, float cx, float cy) {
        // before the camera is open the limit is not known yet: keep the wish, check it on open
        z = Math.max(1f, Math.min(activeArray == null ? 6f : maxZoom, z));
        float half = 0.5f / z;
        zoomCx = Math.max(half, Math.min(1f - half, cx));
        zoomCy = Math.max(half, Math.min(1f - half, cy));
        zoom = z;
        final Handler h = bg;
        final int g = gen;
        if (h != null) {
            h.post(new Runnable() {
                @Override
                public void run() {
                    if (running && gen == g && session != null && curPreview != null) startRepeating(curPreview, curReader);
                }
            });
        }
        listener.onMapChanged();
    }

    /** Sensor rectangle for the current zoom, with the same shape as the output so nothing is cut again. */
    private Rect cropRect() {
        Rect a = activeArray;
        if (a == null || analysisSize == null) return null;
        // the full field: the biggest centred area of the sensor with the output's shape
        float outAspect = (float) analysisSize.getWidth() / analysisSize.getHeight();
        float aw = a.width(), ah = a.height();
        float fw = aw, fh = aw / outAspect;
        if (fh > ah) {
            fh = ah;
            fw = ah * outAspect;
        }
        float fl = a.left + (aw - fw) / 2f, ft = a.top + (ah - fh) / 2f;
        float[] c = crop();
        int l = Math.round(fl + c[0] * fw), t = Math.round(ft + c[1] * fh);
        int r = Math.round(fl + (c[0] + c[2]) * fw), b = Math.round(ft + (c[1] + c[3]) * fh);
        return new Rect(l, t, Math.max(l + 16, r), Math.max(t + 16, b));
    }

    boolean mapReady() {
        return dispW > 0 && dispH > 0;
    }

    /** Picture point (0..1 along the camera's own width/height) to a screen point on the view. */
    PointF toView(float u, float v) {
        float p, q;
        switch (rot) {
            case 90: p = 1 - v; q = u; break;
            case 180: p = 1 - u; q = 1 - v; break;
            case 270: p = v; q = 1 - u; break;
            default: p = u; q = v; break;
        }
        return new PointF(offX + p * dispW, offY + q * dispH);
    }

    /** Screen point on the view to a picture point (0..1). */
    PointF toBuf(float x, float y) {
        float p = (x - offX) / dispW;
        float q = (y - offY) / dispH;
        switch (rot) {
            case 90: return new PointF(q, 1 - p);
            case 180: return new PointF(1 - p, 1 - q);
            case 270: return new PointF(1 - q, p);
            default: return new PointF(p, q);
        }
    }

    void start() {
        if (running) return;
        running = true;
        final int g = ++gen;
        triedFallback = false;
        reopenTries = 0;
        noFrameRetries = 0;
        hsStallRetries = 0;
        fpsWindowStart = 0;
        // 1.4.3: every start tries the fast mode again, unless the phone itself refused every way last time
        hsFailed = hsRefused || sHsGaveUp;
        hsTry = 0;
        hsAllRefusals = true;
        hsReason = hsRefused ? "폰이 고속 방법을 모두 거절했어요" : sHsGaveUp ? "아까 고속이 안 돼서 보통 속도로 켰어요" : null;
        openRetries = 0;
        hardRestarts = 0;
        startAt = SystemClock.uptimeMillis();
        if (wantHighSpeed && sHsGaveUp) {
            final String w = hsReason;
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (running) listener.onHighSpeedFailed(w);
                }
            });
        }
        bg = camThread();
        bg.post(new Runnable() {
            @Override
            public void run() {
                if (running && gen == g && tv.isAvailable()) open();
            }
        });
        bg.postDelayed(new Watchdog(g), 1000);
    }

    void stop() {
        if (!running) return;
        running = false;
        gen++;
        // 1.4.3: closing on purpose is not "the app stopped while the fast mode was starting":
        // the mark goes now (before, it went only after the old thread had closed everything, so
        // coming back within a second read it as a crash and started at normal speed)
        if (hsGuardSet) setGuard(false);
        GlReader g0 = glReader;
        if (g0 != null) lastWorkMs = g0.workMs;
        CodecPipe c0 = codec;
        if (c0 != null) lastEncFps = c0.encFps;
        Handler h = bg;
        bg = null;
        if (h == null) return;
        // close on the camera thread so a frame being processed finishes first
        h.post(new Runnable() {
            @Override
            public void run() {
                if (recorder != null) endRecording(null);
                closeAll();
            }
        });
    }

    /** Camera thread: close the session and the camera; the parts it sent to go once the camera has closed. */
    private void closeAll() {
        final CameraCaptureSession s = session;
        final CameraDevice d = device;
        final ImageReader r = reader;
        final GlReader g = glReader;
        final CodecPipe cp = codec;
        final Surface op = ownedPreview;
        final DevCb cb = devCb;
        session = null;
        device = null;
        reader = null;
        glReader = null;
        codec = null;
        ownedPreview = null;
        curPreview = null;
        curReader = null;
        opening = false;
        closingSession = null;
        afterSessionClosed = null;
        try {
            if (s != null) s.close();
        } catch (Exception ignored) {
        }
        Runnable rel = new Runnable() {
            @Override
            public void run() {
                try {
                    if (r != null) r.close();
                } catch (Exception ignored) {
                }
                // 1.3.9: the encoder and the graphics part go only after the camera has stopped sending to them
                if (cp != null) cp.release();
                if (g != null) g.release();
                if (op != null) op.release();
            }
        };
        if (d != null && cb != null) {
            cb.afterClose(rel);
            try {
                d.close();
            } catch (Exception e) {
                cb.closed();
            }
        } else {
            rel.run();
        }
    }

    /**
     * 1.4.3: one camera open. Callbacks of an earlier start (left before it finished opening) only
     * close their camera and count it as let go; they never touch the camera of the start now running.
     */
    private final class DevCb extends CameraDevice.StateCallback {
        final int myGen;
        boolean done;
        private final List<Runnable> after = new ArrayList<Runnable>();

        DevCb(int g) {
            myGen = g;
        }

        boolean current() {
            return running && gen == myGen && devCb == this;
        }

        void afterClose(Runnable r) {
            if (done) r.run();
            else after.add(r);
        }

        /** the camera is let go: count it, run what waited for it */
        void closed() {
            if (done) return;
            done = true;
            sOutstanding = Math.max(0, sOutstanding - 1);
            for (Runnable r : after) {
                try {
                    r.run();
                } catch (Throwable ignored) {
                }
            }
            after.clear();
        }

        /** onClosed should follow close(); if it never comes, count it let go a little later anyway */
        void closeSoon(CameraDevice cd) {
            try {
                cd.close();
            } catch (Throwable ignored) {
            }
            camThread().postDelayed(new Runnable() {
                @Override
                public void run() {
                    closed();
                }
            }, 1500);
        }

        @Override
        public void onOpened(CameraDevice cd) {
            if (!current()) {
                closeSoon(cd);
                return;
            }
            opening = false;
            device = cd;
            createSession();
        }

        @Override
        public void onClosed(CameraDevice cd) {
            closed();
        }

        @Override
        public void onDisconnected(CameraDevice cd) {
            boolean cur = current() && (device == cd || opening);
            closeSoon(cd);
            if (!cur) return;
            opening = false;
            device = null;
            // 1.3.9: before, the picture just stopped with no word; now say so and open again once
            lostCamera("카메라 연결이 끊겼어요");
        }

        @Override
        public void onError(CameraDevice cd, int error) {
            boolean cur = current() && (device == cd || opening);
            closeSoon(cd);
            if (!cur) return;
            opening = false;
            device = null;
            lostCamera("카메라 오류 " + error + (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE
                    ? " (다른 앱이 쓰는 중일 수 있어요)" : ""));
        }
    }

    /** 1.3.9: the camera stopped or would not open: open it again once (normal speed), then only say so */
    private int reopenTries;

    private void lostCamera(String why) {
        final CameraCaptureSession s = session;
        final CodecPipe cp = codec;
        final GlReader g = glReader;
        final Surface op = ownedPreview;
        session = null;
        curPreview = null;
        curReader = null;
        codec = null;
        glReader = null;
        ownedPreview = null;
        closingSession = null;
        afterSessionClosed = null;
        try {
            if (s != null) s.close();
        } catch (Throwable ignored) {
        }
        if (cp != null) cp.release();
        if (g != null) g.release();
        if (op != null) op.release();
        if (hsGuardSet) setGuard(false);
        if (!running) return;
        if (reopenTries++ < 3) {
            if (hsActive) {
                // the fast mode may be what upset the camera: the second try is at normal speed
                // (1.4.3: for this time only; the next start tries the fast mode again)
                hsAllRefusals = false;
                normalNow("고속 중에 카메라가 멈췄어요");
            }
            fail(why + ". 다시 켜요");
            final int gg = gen;
            final Handler h = bg;
            if (h != null) h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (running && gen == gg) open();
                }
            }, 800L * reopenTries);
        } else {
            fail(why + ". 홈으로 갔다가 다시 들어오거나, 안 되면 폰을 다시 켜 보세요");
        }
    }

    /** Camera thread: go on at normal speed for this start, and tell the screen why. */
    private void normalNow(String why) {
        hsFailed = true;
        sHsGaveUp = true;
        sHsGaveUpWhy = why;
        final String w = why + thermalNote();
        hsReason = w;
        useHighSpeedSizes(false);
        main.post(new Runnable() {
            @Override
            public void run() {
                updateTransform();
                listener.onHighSpeedFailed(w);
            }
        });
    }

    private void open() {
        if (!running || opening || device != null || bg == null) return;
        // 1.4.3: wait until every camera asked to close (on any screen) has really let go, rather
        // than a fixed 0.7 s (the fast mode can take longer to close)
        long now = SystemClock.uptimeMillis();
        if (sOutstanding > 0) {
            if (now - sOutstandingSince < 2500) {
                final int g = gen;
                bg.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (running && gen == g) open();
                    }
                }, 60);
                return;
            }
            sOutstanding = 0; // never heard back: go on
        }
        opening = true;
        final CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
        try {
            String id = null, backId = null;
            int wantFacing = front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
            for (String c : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK && backId == null) backId = c;
                if (facing != null && facing == wantFacing && id == null) id = c;
            }
            if (id == null && front && backId != null) {
                id = backId;
                fail("앞 카메라를 찾지 못해서 뒤 카메라로 켰어요");
                opening = true;
            }
            if (id == null && cm.getCameraIdList().length > 0) id = cm.getCameraIdList()[0];
            if (id == null) {
                fail("카메라를 찾지 못했어요");
                return;
            }
            cameraId = id;
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            Integer lf = ch.get(CameraCharacteristics.LENS_FACING);
            frontOpen = lf != null && lf == CameraCharacteristics.LENS_FACING_FRONT;
            activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Float mz = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            maxZoom = mz == null || activeArray == null ? 1f : Math.max(1f, Math.min(6f, mz));
            if (zoom > maxZoom) {
                final float z0 = maxZoom, cx0 = zoomCx, cy0 = zoomCy;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        setZoom(z0, cx0, cy0);
                    }
                });
                zoom = maxZoom;
            }
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = so == null ? 90 : so;
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            normalAnalysis = analysisSize = pickAnalysis(map.getOutputSizes(ImageFormat.YUV_420_888));
            normalPreview = previewSize = pickPreview(map.getOutputSizes(SurfaceTexture.class), analysisSize);
            allFps = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            fpsRange = pickFps(allFps, normalCap);
            // 0.8.4: what this phone offers. Live analysis can only use the normal ranges above; the
            // phone's high-speed (slow-motion) mode only feeds a video recorder or the preview, not the
            // picture the app reads frame by frame.
            highSpeedMax = 0;
            hsSize = null;
            if (!frontOpen) try {
                int[] caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                boolean hs = false;
                if (caps != null) for (int c : caps) if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO) hs = true;
                if (hs && map != null) {
                    Range<Integer>[] hr = map.getHighSpeedVideoFpsRanges();
                    if (hr != null) for (Range<Integer> r : hr) highSpeedMax = Math.max(highSpeedMax, r.getUpper());
                    pickHighSpeed(map);
                }
            } catch (Throwable ignored) {
            }
            if (wantHighSpeed && !hsFailed && hsSize != null && guardOn()) {
                // 1.3.9: last time the fast mode was starting, the app stopped (closed or stuck):
                // start normal this time (1.4.3: only when the app itself was closed then, and only
                // this once; the mark goes, so the next start tries the fast mode again)
                setGuard(false);
                hsFailed = true;
                hsAllRefusals = false;
                logTry("지난번 고속 모드를 켜는 중에 앱이 꺼졌어요. 이번엔 보통 속도로 켰어요");
                final String w = "지난번 고속 시작 중에 앱이 꺼졌어요";
                hsReason = w;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onHighSpeedFailed(w);
                    }
                });
            }
            if (wantHighSpeed && hsSize == null && !frontOpen) hsReason = highSpeedMax > 0 ? "이 폰은 고속 크기를 안 열어 줘요" : "이 폰은 고속 모드가 없어요";
            if (wantHighSpeed && recSurface != null) hsReason = "판정 녹화 중에는 보통 속도예요";
            useHighSpeedSizes(wantHighSpeed && !hsFailed && hsSize != null && recSurface == null);
            main.post(new Runnable() {
                @Override
                public void run() {
                    updateTransform();
                }
            });
            DevCb cb = new DevCb(gen);
            devCb = cb;
            if (sOutstanding == 0) sOutstandingSince = SystemClock.uptimeMillis();
            sOutstanding++;
            try {
                cm.openCamera(id, cb, bg);
            } catch (Exception e) {
                cb.closed();
                devCb = null;
                throw e;
            }
        } catch (CameraAccessException e) {
            retryOpen("카메라를 열지 못했어요");
        } catch (SecurityException e) {
            fail("카메라 권한이 필요해요");
        } catch (RuntimeException e) {
            retryOpen("카메라를 열지 못했어요");
        }
    }

    /**
     * 1.4.7: the camera would not open (often: still let go by the screen before). Before, the picture
     * stayed black until the app was closed; now it tries again a few times, at normal speed.
     */
    private void retryOpen(String why) {
        opening = false;
        if (!running) return;
        if (openRetries++ < 3) {
            if (wantHighSpeed && !hsFailed) {
                hsAllRefusals = false;
                normalNow("고속으로 카메라가 안 열렸어요");
            }
            fail(why + ". 다시 켜요");
            final int gg = gen;
            final Handler h = bg;
            if (h != null) h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (running && gen == gg) open();
                }
            }, 1000L * openRetries);
        } else {
            fail(why + ". 홈으로 갔다가 다시 들어오거나, 안 되면 폰을 다시 켜 보세요");
        }
    }

    /**
     * 1.4.7: the camera is stuck (opening, closing or setting up never finished, no frame for seconds):
     * let go of everything and open it again from the start at normal speed, a few times at most.
     */
    private void hardRestart(String why) {
        long now = SystemClock.uptimeMillis();
        if (hardRestarts++ >= 3) {
            startAt = sessionAt = now + 3_600_000L; // said once; quiet until the screen starts it again
            fail("카메라가 계속 멈춰요. 홈으로 갔다가 다시 들어오거나, 안 되면 폰을 다시 켜 보세요");
            return;
        }
        if (wantHighSpeed && !hsFailed) {
            hsAllRefusals = false;
            normalNow("고속 시작 중에 카메라가 멈췄어요");
        }
        if (recorder != null) endRecording(null);
        closeAll();
        final int g = ++gen;
        startAt = now;
        lastProgressAt = 0;
        fail(why);
        final Handler h = bg;
        if (h == null) return;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && gen == g) open();
            }
        }, 700L * hardRestarts);
        h.postDelayed(new Watchdog(g), 1500);
    }

    private void fail(final String msg) {
        opening = false;
        main.post(new Runnable() {
            @Override
            public void run() {
                listener.onCameraError(msg);
            }
        });
    }

    /**
     * 1.3.5: all the ways this phone lists for 120 frames: 1280x720 first, then other pictures at
     * least 640 wide (smaller first); for each, a fixed 120 first, then an "up to 120" range.
     */
    private void pickHighSpeed(StreamConfigurationMap map) {
        hsPlanSize.clear();
        hsPlanRange.clear();
        hsSize = null;
        hsRange = null;
        Size[] sizes = map.getHighSpeedVideoSizes();
        if (sizes == null) return;
        List<Size> order = new ArrayList<Size>();
        for (Size sz : sizes) if (sz.getWidth() >= 640 && sz.getWidth() <= 1920) order.add(sz);
        java.util.Collections.sort(order, new java.util.Comparator<Size>() {
            public int compare(Size x, Size y) {
                boolean hx = x.getWidth() == 1280 && x.getHeight() == 720, hy = y.getWidth() == 1280 && y.getHeight() == 720;
                if (hx != hy) return hx ? -1 : 1;
                return Long.compare((long) x.getWidth() * x.getHeight(), (long) y.getWidth() * y.getHeight());
            }
        });
        int[] wants = hsWantFps == 240 ? new int[]{240, 120} : new int[]{120};
        for (int want : wants) for (Size sz : order) {
            Range<Integer>[] rs;
            try {
                rs = map.getHighSpeedVideoFpsRangesFor(sz);
            } catch (Throwable e) {
                continue;
            }
            if (rs == null) continue;
            for (int pass = 0; pass < 2; pass++) {
                for (Range<Integer> r : rs) {
                    if (r.getUpper() != want) continue;
                    boolean fixed = r.getLower().equals(r.getUpper());
                    if (fixed != (pass == 0)) continue;
                    hsPlanSize.add(sz);
                    hsPlanRange.add(r);
                    break;
                }
            }
        }
        // 1.3.7: the video recorder road for the best few first, then the 1.3.6 screen road
        List<Size> bs = new ArrayList<Size>(hsPlanSize);
        List<Range<Integer>> br = new ArrayList<Range<Integer>>(hsPlanRange);
        hsPlanSize.clear();
        hsPlanRange.clear();
        hsPlanMethod.clear();
        // 1.3.9: few tries, so a phone that refuses them all is back to normal in seconds
        for (int i = 0; i < bs.size() && i < 2; i++) {
            hsPlanSize.add(bs.get(i));
            hsPlanRange.add(br.get(i));
            hsPlanMethod.add(M_CODEC);
        }
        for (int i = 0; i < bs.size() && i < 1; i++) {
            hsPlanSize.add(bs.get(i));
            hsPlanRange.add(br.get(i));
            hsPlanMethod.add(M_GL);
        }
        // 1.4.7: the way that worked last time goes first, alone: if it does not start now, normal speed at
        // once (before, every way was tried again on each screen, 4 s each, with the picture frozen)
        String good = goodPlan();
        if (good != null) for (int i = 0; i < hsPlanSize.size(); i++) {
            hsSize = hsPlanSize.get(i);
            hsRange = hsPlanRange.get(i);
            hsMethod = hsPlanMethod.get(i);
            if (!good.equals(planName())) continue;
            Size gs = hsSize;
            Range<Integer> gr = hsRange;
            int gm = hsMethod;
            hsPlanSize.clear();
            hsPlanRange.clear();
            hsPlanMethod.clear();
            hsPlanSize.add(gs);
            hsPlanRange.add(gr);
            hsPlanMethod.add(gm);
            usingGoodPlan = true;
            break;
        }
        if (hsTry >= hsPlanSize.size()) hsTry = 0;
        if (!hsPlanSize.isEmpty()) {
            hsSize = hsPlanSize.get(hsTry);
            hsRange = hsPlanRange.get(hsTry);
            hsMethod = hsPlanMethod.get(hsTry);
        }
    }

    private boolean usingGoodPlan;
    private boolean goodSaved;

    private String goodPlan() {
        usingGoodPlan = false;
        try {
            return guardPrefs().getString("hs_good_" + hsWantFps, null);
        } catch (Throwable e) {
            return null;
        }
    }

    private void rememberGoodPlan() {
        if (goodSaved) return;
        goodSaved = true;
        try {
            guardPrefs().edit().putString("hs_good_" + hsWantFps, planName()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** the remembered way did not start this time: next time every way is tried again */
    private void forgetGoodPlan() {
        if (!usingGoodPlan) return;
        usingGoodPlan = false;
        try {
            guardPrefs().edit().remove("hs_good_" + hsWantFps).apply();
        } catch (Throwable ignored) {
        }
    }

    private String planName() {
        if (hsSize == null || hsRange == null) return "";
        return hsSize.getWidth() + "×" + hsSize.getHeight() + " "
                + (hsRange.getLower().equals(hsRange.getUpper()) ? hsRange.getUpper() + "fps 고정" : hsRange.getLower() + "~" + hsRange.getUpper() + "fps")
                + (hsMethod == M_CODEC ? " · 녹화 통로" : " · 화면 통로");
    }

    /** 1.3.5: what happened to each way of asking for 120 frames since the mode was turned on, one per line */
    String highSpeedLog() {
        synchronized (hsLog) {
            StringBuilder b = new StringBuilder();
            for (String l : hsLog) b.append(l).append('\n');
            if (hsOkNote != null) b.append(hsOkNote).append('\n');
            if (hsActive || wantHighSpeed) b.append(speedLine()).append('\n');
            return b.toString().trim();
        }
    }

    private void logTry(String line) {
        synchronized (hsLog) {
            hsLog.add(line);
            while (hsLog.size() > 8) hsLog.remove(0);
        }
    }

    private void useHighSpeedSizes(boolean on) {
        hsActive = on;
        if (on) {
            previewSize = hsSize;
            // the ball finder gets a 640-wide picture of the same shape
            analysisSize = new Size(640, Math.round(640f * hsSize.getHeight() / hsSize.getWidth()) & ~1);
        } else {
            previewSize = normalPreview;
            analysisSize = normalAnalysis;
        }
    }

    /** Main thread, before start(): ask for the 120-frame mode (or not), trying again even if it failed before. */
    /** 1.3.6: how fast the fast mode asks for, 120 or 240 (main thread, before start()) */
    void setHighSpeedFps(int f) {
        hsWantFps = f == 240 ? 240 : 120;
        hsTry = 0;
    }

    /** the frames a second of the fast mode now on, or asked for */
    int highSpeedFps() {
        return hsActive && hsRange != null ? hsRange.getUpper() : hsWantFps;
    }

    void setHighSpeed(boolean on) {
        if (on != wantHighSpeed) setGuard(false);
        wantHighSpeed = on;
        hsFailed = false;
        hsRefused = false;
        hsReason = null;
        hsTry = 0;
        hsOkNote = null;
        synchronized (hsLog) {
            hsLog.clear();
        }
    }

    boolean highSpeedActive() {
        return hsActive;
    }

    /** Whether this phone offers a fixed 120 frames a second for the fast mode (known once the camera opened). */
    boolean highSpeedOffered() {
        return hsSize != null;
    }

    /**
     * The fast mode did not work: the next way, or back to the normal camera, and tell the screen.
     * Camera thread. {@code refused}: the phone itself said no (kept until the next try by hand);
     * otherwise (slow start, stopped) the next start tries again.
     */
    private void highSpeedFailed(final String why0, boolean refused) {
        if (!hsActive) return;
        if (!refused) hsAllRefusals = false;
        logTry(planName() + ": " + why0);
        hsOkNote = null;
        // 1.3.5: another size or fps range this phone lists, before giving up
        if (hsTry + 1 < hsPlanSize.size()) {
            hsTry++;
            hsSize = hsPlanSize.get(hsTry);
            hsRange = hsPlanRange.get(hsTry);
            hsMethod = hsPlanMethod.get(hsTry);
            useHighSpeedSizes(true);
            main.post(new Runnable() {
                @Override
                public void run() {
                    updateTransform();
                }
            });
            // 1.4.3: the session of the way that failed closes first, then the next way opens
            // (before, the next one started at once, while the camera was still busy with the last)
            closeSessionThen(new Runnable() {
                @Override
                public void run() {
                    if (device != null) createSession();
                }
            });
            return;
        }
        if (hsGuardSet) setGuard(false);
        if (!why0.startsWith("고속 중에")) forgetGoodPlan(); // a stall after it ran is not the way's fault
        int n = hsPlanSize.size();
        String why;
        if (hsAllRefusals) {
            hsRefused = true;
            why = n > 1 ? "폰이 고속 방법 " + n + "가지를 모두 거절했어요" : "폰이 고속을 거절했어요";
        } else {
            int k = why0.indexOf(" (");
            why = "고속이 시작되지 않았어요" + (k > 0 ? " (" + why0.substring(0, k) + ")" : "");
        }
        normalNow(why);
        closeSessionThen(new Runnable() {
            @Override
            public void run() {
                if (device != null) createSession();
            }
        });
    }

    /**
     * 1.4.3: close the session now on, and only when the camera says it has closed (or after 1 s),
     * let go what it sent to and run {@code next}. Camera thread.
     */
    private CameraCaptureSession closingSession;
    private Runnable afterSessionClosed;

    private void closeSessionThen(final Runnable next) {
        final CameraCaptureSession s = session;
        final Surface op = ownedPreview;
        final CodecPipe cp = codec;
        final GlReader gl = glReader;
        session = null;
        curPreview = null;
        curReader = null;
        ownedPreview = null;
        codec = null;
        glReader = null;
        final int g0 = gen;
        final Runnable done = new Runnable() {
            boolean ran;

            @Override
            public void run() {
                if (ran) return;
                ran = true;
                if (closingSession == s) {
                    closingSession = null;
                    afterSessionClosed = null;
                }
                if (cp != null) cp.release();
                if (gl != null) gl.release();
                if (op != null) op.release();
                if (next != null && running && gen == g0) next.run();
            }
        };
        if (s == null) {
            done.run();
            return;
        }
        closingSession = s;
        afterSessionClosed = done;
        try {
            s.stopRepeating();
            s.abortCaptures();
        } catch (Throwable ignored) {
        }
        try {
            s.close();
        } catch (Throwable e) {
            done.run();
            return;
        }
        camThread().postDelayed(done, 1000);
    }

    private void sessionClosed(CameraCaptureSession s) {
        if (s != null && s == closingSession && afterSessionClosed != null) afterSessionClosed.run();
    }

    /** every session tells when it has closed */
    private abstract class SessCb extends CameraCaptureSession.StateCallback {
        final int myGen = gen;
        final CameraDevice myDev = device;

        /** this session belongs to the camera and start now running */
        boolean stale() {
            return !running || gen != myGen || device == null || device != myDev;
        }

        @Override
        public void onClosed(CameraCaptureSession s) {
            sessionClosed(s);
        }
    }

    /** 1.4.3: how long the fast mode may take to send its first frames before the next way is tried */
    private static final int HS_START_MS = 4000;

    /** Camera thread, HS_START_MS after a fast session started: did enough real frames arrive? */
    private void checkHighSpeedStart(final GlReader g, final CodecPipe cp) {
        final int g0 = gen;
        camThread().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running || gen != g0 || !hsActive || glReader != g || g == null || codec != cp) return;
                if (g.frames >= 30) return;
                highSpeedFailed(cp != null ? "화면이 오지 않음 (압축 " + cp.encoded + "장, 처리 " + g.frames + "장)"
                        : "화면이 오지 않음 (" + g.frames + "장)", false);
            }
        }, HS_START_MS);
    }

    private void createHighSpeedSession() {
        resetCounts();
        setGuard(true);
        if (hsMethod == M_CODEC) {
            createHighSpeedCodecSession();
            return;
        }
        try {
            SurfaceTexture st = tv.getSurfaceTexture();
            // 1.4.3: no picture board yet: the camera is set up when it comes
            if (st == null || device == null) return;
            st.setDefaultBufferSize(hsSize.getWidth(), hsSize.getHeight());
            // 1.3.6: one picture only (the phone refused two of the same kind); the graphics part
            // shows it on the camera view as well
            final Surface previewSurface = null;
            if (glReader != null) glReader.release();
            glReader = new GlReader(analysisSize.getWidth(), analysisSize.getHeight(), new GlReader.FrameSink() {
                @Override
                public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long ts) {
                    lastFrameTs = ts;
                    countFps(ts);
                    listener.onGlFrame(planes, w, h, ts);
                }
            });
            final Surface glSurface = glReader.start(hsSize.getWidth(), hsSize.getHeight(), st);
            if (glSurface == null) {
                highSpeedFailed("그래픽 처리를 준비하지 못했어요", true);
                return;
            }
            device.createConstrainedHighSpeedCaptureSession(Arrays.asList(glSurface), new SessCb() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (stale()) {
                        s.close();
                        return;
                    }
                    session = s;
                    sessionAt = SystemClock.uptimeMillis();
                    startRepeating(previewSurface, glSurface);
                    // no frames after a while: this phone doesn't really give them, try the next way
                    checkHighSpeedStart(glReader, null);
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    if (stale()) return;
                    highSpeedFailed("카메라 준비(세션)를 거절", true);
                }
            }, bg);
        } catch (Throwable e) {
            highSpeedFailed("카메라 준비 중 오류 (" + shortErr(e) + ")", true);
        }
    }

    /**
     * 1.3.7: the camera's picture for the screen (it may come slower) plus the video recorder's
     * picture (every frame), which CodecPipe opens again for the ball finder.
     */
    private void createHighSpeedCodecSession() {
        try {
            SurfaceTexture st = tv.getSurfaceTexture();
            if (st == null || device == null) return;
            st.setDefaultBufferSize(hsSize.getWidth(), hsSize.getHeight());
            final Surface previewSurface = new Surface(st);
            if (ownedPreview != null) ownedPreview.release();
            ownedPreview = previewSurface;
            if (codec != null) codec.release();
            codec = null;
            if (glReader != null) glReader.release();
            glReader = new GlReader(analysisSize.getWidth(), analysisSize.getHeight(), new GlReader.FrameSink() {
                @Override
                public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long ts) {
                    lastFrameTs = ts;
                    countFps(ts);
                    listener.onGlFrame(planes, w, h, ts);
                }
            });
            final Surface glSurface = glReader.start(hsSize.getWidth(), hsSize.getHeight());
            if (glSurface == null) {
                highSpeedFailed("그래픽 처리를 준비하지 못했어요", true);
                return;
            }
            final CodecPipe cp = new CodecPipe();
            codec = cp;
            glReader.onDone = new Runnable() {
                @Override
                public void run() {
                    cp.frameDone();
                }
            };
            final Handler hb = bg;
            String[] why = new String[1];
            final Surface encSurface = cp.start(hsSize.getWidth(), hsSize.getHeight(), hsRange.getUpper(), glSurface, new CodecPipe.Fail() {
                @Override
                public void onCodecFail(final String w) {
                    if (hb != null) hb.post(new Runnable() {
                        @Override
                        public void run() {
                            if (codec == cp && hsActive) highSpeedFailed(w, false);
                        }
                    });
                }
            }, why);
            if (encSurface == null) {
                codec = null;
                highSpeedFailed(why[0] == null ? "영상 압축기 준비 실패" : why[0], true);
                return;
            }
            device.createConstrainedHighSpeedCaptureSession(Arrays.asList(previewSurface, encSurface), new SessCb() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (stale()) {
                        s.close();
                        return;
                    }
                    session = s;
                    sessionAt = SystemClock.uptimeMillis();
                    startRepeating(previewSurface, encSurface);
                    // 1.4.3: 4 s (was 2.5 s), judged by the frames that really arrived
                    checkHighSpeedStart(glReader, cp);
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    if (stale()) return;
                    highSpeedFailed("카메라 준비(세션)를 거절", true);
                }
            }, bg);
        } catch (Throwable e) {
            highSpeedFailed("카메라 준비 중 오류 (" + shortErr(e) + ")", true);
        }
    }

    // 1.3.9: a mark kept on the phone while the fast mode is starting; still there at the next
    // start means the app stopped during it
    private volatile boolean hsGuardSet;

    private android.content.SharedPreferences guardPrefs() {
        return act.getSharedPreferences("w2_camera_guard", Context.MODE_PRIVATE);
    }

    /** 1.4.3: only a mark left by an earlier run of the app counts (the app was closed or stuck then) */
    private boolean guardOn() {
        try {
            android.content.SharedPreferences p = guardPrefs();
            return p.getBoolean("hs_starting", false) && p.getInt("hs_pid", -1) != android.os.Process.myPid();
        } catch (Throwable e) {
            return false;
        }
    }

    private void setGuard(boolean on) {
        hsGuardSet = on;
        try {
            guardPrefs().edit().putBoolean("hs_starting", on).putInt("hs_pid", android.os.Process.myPid()).commit();
        } catch (Throwable ignored) {
        }
    }

    /** 1.3.9: no picture some seconds after the camera was set up: say so on the screen, and try once more */
    private int noFrameRetries, hsStallRetries;
    /** 1.4.3: when the app last got a frame, and when the session now on was set up (uptime ms) */
    private volatile long lastProgressAt, sessionAt;

    /**
     * 1.4.3: looks every 1.5 s, in the fast mode too (before, only once, 5 s after the normal camera
     * was set up, and never in the fast mode): no frames for a while means the camera stopped
     * sending; set it up again once, then (fast mode) go to normal speed with the reason.
     */
    private final class Watchdog implements Runnable {
        final int g;

        Watchdog(int g) {
            this.g = g;
        }

        @Override
        public void run() {
            if (!running || gen != g) return;
            camThread().postDelayed(this, 1500);
            long now = SystemClock.uptimeMillis();
            // 1.4.7: stuck before any picture came (the camera never opened, or setting up never finished)
            long seen = Math.max(Math.max(lastProgressAt, sessionAt), startAt);
            if ((session == null || opening || closingSession != null) && now - seen > 7000) {
                hardRestart("카메라가 켜지지 않아서 처음부터 다시 켜요");
                return;
            }
            if (session == null || opening || closingSession != null) return;
            long since = Math.max(lastProgressAt, sessionAt);
            if (hsActive && lastProgressAt < sessionAt) return; // starting: checkHighSpeedStart looks
            long limit = hsActive ? 2000 : 5000;
            if (now - since < limit) {
                if (lastProgressAt > sessionAt && now - sessionAt > 10000) {
                    noFrameRetries = 0;
                    hsStallRetries = 0;
                }
                return;
            }
            if (hsActive) {
                if (hsStallRetries++ < 1) {
                    logTry(planName() + ": 화면이 멈춰서 다시 켬");
                    closeSessionThen(new Runnable() {
                        @Override
                        public void run() {
                            if (device != null) createSession();
                        }
                    });
                } else {
                    hsAllRefusals = false;
                    hsTry = Math.max(0, hsPlanSize.size() - 1); // no other way: straight to normal
                    highSpeedFailed("고속 중에 화면이 멈췄어요", false);
                }
                return;
            }
            if (noFrameRetries++ < 1) {
                fail("카메라 화면이 오지 않아서 다시 켜요");
                closeSessionThen(new Runnable() {
                    @Override
                    public void run() {
                        if (device != null) createSession();
                    }
                });
            } else {
                hardRestart("카메라 화면이 오지 않아서 처음부터 다시 켜요"); // 1.4.7 (was: only said so)
            }
        }
    }

    /** 1.4.3: the phone's heat level (0 fine ... 4+ very hot), -1 when the phone doesn't say */
    static int thermalStatus(Context c) {
        try {
            Object pm = c.getSystemService(Context.POWER_SERVICE);
            Object r = pm.getClass().getMethod("getCurrentThermalStatus").invoke(pm);
            return r instanceof Integer ? (Integer) r : -1;
        } catch (Throwable e) {
            return -1;
        }
    }

    /** " · 폰이 뜨거워요" when the phone says it is warm enough to slow the camera, else "" */
    String thermalNote() {
        long now = SystemClock.uptimeMillis();
        if (now - thermalAt > 3000) {
            thermalAt = now;
            thermalCached = thermalStatus(act);
        }
        return thermalCached >= 2 ? " · 폰이 뜨거워요" : "";
    }

    private long thermalAt;
    private int thermalCached = -1;

    /** 1.4.3: why the fast mode is asked for but the camera runs at normal speed; null when not so */
    String normalReason() {
        if (!wantHighSpeed || hsActive) return null;
        return hsReason;
    }

    /** 1.4.3: highest normal frame rate (batting: 30 or 60). Before start(). */
    void setNormalMaxFps(int f) {
        normalCap = Math.max(15, Math.min(FPS_MAX, f));
    }

    /** 1.4.3: use the front camera (before start()). Never the fast mode. */
    void setFront(boolean f) {
        front = f;
    }

    /** the front camera is open: the preview on screen is mirrored, the frames the app reads are not */
    boolean frontOpen() {
        return frontOpen;
    }

    /** 1.3.9: words for the screen while the fast mode is being set up (null when not) */
    String startingNote() {
        if (!hsActive || procFps > 0 || procTotal > 0) return null;
        return "고속 모드 준비 중 (" + (hsTry + 1) + "/" + hsPlanSize.size() + ")";
    }

    private void resetCounts() {
        camWinStart = 0;
        lastCamTs = 0;
        procTotal = 0;
        encAtWin = 0;
        procAtWin = 0;
        camFrames = 0;
        camFps = 0;
        procFps = 0;
        lastProcTs = 0;
        lostWin = 0;
        lostPerSec = 0;
        lostTotal = 0;
    }

    /** 1.3.7: frames the camera made, frames the app looked at, frames it missed, time per frame */
    String speedLine() {
        StringBuilder b = new StringBuilder();
        CodecPipe cp = codec;
        if (cp != null || lastEncFps > 0) {
            float ef = cp != null ? cp.encFps : lastEncFps;
            b.append("압축기가 받음: ").append(ef > 0 ? Math.round(ef) + "fps" : "-").append('\n');
        }
        b.append("앱이 처리: ").append(procFps > 0 ? Math.round(procFps) + "fps" : "-")
                .append("\n놓친 장: ").append(lostTotal).append("장");
        GlReader g = glReader;
        float ms = g != null && g.workMs > 0 ? g.workMs : lastWorkMs;
        if (ms > 0) b.append("\n한 장 처리 시간: ").append(String.format(java.util.Locale.KOREA, "%.1f", ms)).append("ms");
        return b.toString();
    }

    /** 1.3.8: frames a second that really reach the app's road: the encoder's count when that road is on */
    float cameraFps() {
        CodecPipe cp = codec;
        if (cp != null && cp.encFps > 0) return cp.encFps;
        return camFps;
    }

    // last values, kept for the check window after the camera screen closed
    private volatile float lastEncFps, lastWorkMs;

    int lostPerSecond() {
        return lostPerSec;
    }

    private void createSession() {
        if (hsActive) {
            createHighSpeedSession();
            return;
        }
        try {
            SurfaceTexture st = tv.getSurfaceTexture();
            if (st == null || device == null) return;
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            resetCounts();
            Surface ps = null;
            if (debugCodec) {
                // screen check only: the camera picture goes through the video recorder road
                // (squeezed and opened again) before it is drawn, to see that it stands the right way
                if (glReader != null) glReader.release();
                if (codec != null) codec.release();
                glReader = new GlReader(64, 36, new GlReader.FrameSink() {
                    @Override
                    public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long ts) {
                    }
                });
                Surface gs = glReader.start(previewSize.getWidth(), previewSize.getHeight(), st);
                if (gs != null) {
                    final CodecPipe cp = new CodecPipe();
                    codec = cp;
                    glReader.onDone = new Runnable() {
                        @Override
                        public void run() {
                            cp.frameDone();
                        }
                    };
                    ps = cp.start(previewSize.getWidth(), previewSize.getHeight(), 30, gs, new CodecPipe.Fail() {
                        @Override
                        public void onCodecFail(String w) {
                            android.util.Log.w("W2", "codec check: " + w);
                        }
                    }, new String[1]);
                }
            } else if (debugGlView) {
                // screen check only: draw the normal camera through the fast mode's graphics path,
                // to see that its picture stands the right way up (no fast mode on the test phone)
                if (glReader != null) glReader.release();
                glReader = new GlReader(64, 36, new GlReader.FrameSink() {
                    @Override
                    public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long ts) {
                    }
                });
                ps = glReader.start(previewSize.getWidth(), previewSize.getHeight(), st);
            }
            final Surface previewSurface;
            if (ps != null) previewSurface = ps;
            else {
                previewSurface = new Surface(st);
                if (ownedPreview != null) ownedPreview.release();
                ownedPreview = previewSurface;
            }
            if (reader != null) {
                try {
                    reader.close();
                } catch (Exception ignored) {
                }
            }
            reader = ImageReader.newInstance(analysisSize.getWidth(), analysisSize.getHeight(), ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader r) {
                    Image img = null;
                    try {
                        img = r.acquireLatestImage();
                        if (img == null) return;
                        lastFrameTs = img.getTimestamp();
                        countFps(lastFrameTs);
                        if (clipTsPending) {
                            clipTsPending = false;
                            RecListener rl = recListener;
                            if (rl != null && recording) rl.onRecClip(currentRecFile, recIndex, lastFrameTs);
                        }
                        listener.onFrame(img);
                    } catch (IllegalStateException ignored) {
                    } finally {
                        if (img != null) img.close();
                    }
                }
            }, bg);
            final Surface readerSurface = reader.getSurface();
            List<Surface> outs = new ArrayList<Surface>(Arrays.asList(previewSurface, readerSurface));
            if (recSurface != null) outs.add(recSurface);
            device.createCaptureSession(outs, new SessCb() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (stale()) {
                        s.close();
                        return;
                    }
                    session = s;
                    sessionAt = SystemClock.uptimeMillis();
                    startRepeating(previewSurface, readerSurface);
                    if (recPendingStart && recorder != null) {
                        recPendingStart = false;
                        try {
                            recorder.start();
                            recording = true;
                            // time the clip from the first frame after the start, not the last one
                            // before the camera was set up again (that made the log run ahead of the video)
                            clipTsPending = true;
                        } catch (RuntimeException e) {
                            endRecording("녹화를 시작하지 못했어요");
                        }
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    if (stale()) return;
                    if (recSurface != null) {
                        // this phone can't record and analyse at the same time at this size: go on without recording
                        endRecording("이 폰에서는 판정하면서 녹화할 수 없어요");
                        createSession();
                        return;
                    }
                    fail("카메라 화면을 준비하지 못했어요");
                }
            }, bg);
        } catch (CameraAccessException e) {
            fail("카메라 화면을 준비하지 못했어요");
        } catch (RuntimeException e) {
            fail("카메라 화면을 준비하지 못했어요");
        }
    }

    private void startRepeating(Surface previewSurface, Surface readerSurface) {
        curPreview = previewSurface;
        curReader = readerSurface;
        if (hsActive) {
            try {
                boolean fixed = hsRange.getLower().equals(hsRange.getUpper());
                CaptureRequest.Builder b = device.createCaptureRequest(fixed ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW);
                if (previewSurface != null) b.addTarget(previewSurface);
                b.addTarget(readerSurface);
                b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, hsRange);
                Rect crop = cropRect();
                if (crop != null) b.set(CaptureRequest.SCALER_CROP_REGION, crop);
                android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession hs =
                        (android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession) session;
                try {
                    hs.setRepeatingBurst(hs.createHighSpeedRequestList(b.build()), null, bg);
                } catch (IllegalArgumentException e) {
                    if (crop == null) throw e;
                    // the zoom (crop) refused in the fast mode: go on without it
                    logTry(planName() + ": 확대 없이 다시 (" + shortErr(e) + ")");
                    b.set(CaptureRequest.SCALER_CROP_REGION, null);
                    hs.setRepeatingBurst(hs.createHighSpeedRequestList(b.build()), null, bg);
                }
            } catch (Throwable e) {
                highSpeedFailed("화면 요청을 거절 (" + shortErr(e) + ")", true);
            }
            return;
        }
        try {
            CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            b.addTarget(previewSurface);
            b.addTarget(readerSurface);
            if (recSurface != null) b.addTarget(recSurface);
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            if (fpsRange != null && !triedFallback) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
            Rect crop = cropRect();
            if (crop != null) b.set(CaptureRequest.SCALER_CROP_REGION, crop);
            // 1.3.9: no report for every picture again (as up to 1.3.6): they are big and came on the
            // same thread as the pictures, which made the normal camera stutter
            session.setRepeatingRequest(b.build(), null, bg);
        } catch (Exception e) {
            if (!triedFallback && fpsRange != null && fpsRange.getUpper() > 60 && pickFps(allFps, 60) != null) {
                // 1.3.5: a 120 range refused in the normal mode: try the best one up to 60 first
                if (wantHighSpeed) logTry("보통 모드 " + rangeName(fpsRange) + "fps: 거절 (" + shortErr(e) + ")");
                fpsRange = pickFps(allFps, 60);
                startRepeating(previewSurface, readerSurface);
            } else if (!triedFallback) {
                // some phones refuse the fast setting: go back to the normal speed
                triedFallback = true;
                fpsRange = null;
                startRepeating(previewSurface, readerSurface);
            } else {
                fail("카메라 화면을 시작하지 못했어요");
            }
        }
    }

    boolean isRecording() {
        return recording || recPendingStart;
    }

    private File currentRecFile;

    /** Start the test recording: the camera picture as it is analysed, into short MP4 clips. Main thread. */
    void startRecording(final RecListener l) {
        final Handler h = bg;
        if (h == null) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                if (recorder != null || device == null) {
                    if (device == null) l.onRecStopped("카메라가 아직 준비되지 않았어요");
                    return;
                }
                if (hsActive) {
                    l.onRecStopped("120프레임 모드에서는 판정 녹화를 할 수 없어요. 판정 옵션에서 카메라 속도를 '보통'으로 바꿔 주세요");
                    return;
                }
                recListener = l;
                recIndex = 1;
                fpsRange = pickFps(allFps, FPS_REC);
                triedFallback = false;
                if (!prepareRecorder(l.nextRecFile(recIndex))) {
                    fpsRange = pickFps(allFps, normalCap);
                    return;
                }
                recPendingStart = true;
                reconfigure();
            }
        });
    }

    void stopRecording() {
        final Handler h = bg;
        if (h == null) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                if (recorder == null) return;
                endRecording(null);
                reconfigure();
            }
        });
    }

    private void reconfigure() {
        closeSessionThen(new Runnable() {
            @Override
            public void run() {
                if (device != null) createSession();
            }
        });
    }

    private boolean prepareRecorder(File f) {
        try {
            MediaRecorder r = new MediaRecorder();
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setOutputFile(f.getAbsolutePath());
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recSize = pickRecord();
            r.setVideoSize(recSize.getWidth(), recSize.getHeight());
            int fr = fpsRange == null ? 30 : fpsRange.getUpper();
            r.setVideoFrameRate(fr);
            r.setVideoEncodingBitRate(REC_BITRATE);
            r.setOrientationHint(rot);
            r.setMaxFileSize(REC_MAX_BYTES);
            r.setOnInfoListener(new MediaRecorder.OnInfoListener() {
                @Override
                public void onInfo(MediaRecorder mr, int what, int extra) {
                    onRecInfo(what);
                }
            });
            r.setOnErrorListener(new MediaRecorder.OnErrorListener() {
                @Override
                public void onError(MediaRecorder mr, int what, int extra) {
                    final Handler h = bg;
                    if (h != null) h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (recorder == null) return;
                            endRecording("녹화 중에 문제가 생겼어요");
                            reconfigure();
                        }
                    });
                }
            });
            r.prepare();
            recorder = r;
            recSurface = r.getSurface();
            currentRecFile = f;
            return true;
        } catch (Exception e) {
            recorder = null;
            recSurface = null;
            if (recListener != null) recListener.onRecStopped("녹화를 준비하지 못했어요");
            recListener = null;
            return false;
        }
    }

    // MediaRecorder info codes (API 26): the file is nearly full / the next file started
    private static final int INFO_APPROACHING = 802;
    private static final int INFO_NEXT_STARTED = 803;

    private void onRecInfo(final int what) {
        final Handler h = bg;
        if (h == null) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                MediaRecorder r = recorder;
                if (r == null || recListener == null) return;
                if (what == INFO_APPROACHING) {
                    // hand over the next file so recording goes on without a gap (Android 8+)
                    try {
                        File next = recListener.nextRecFile(recIndex + 1);
                        java.lang.reflect.Method m = MediaRecorder.class.getMethod("setNextOutputFile", File.class);
                        m.invoke(r, next);
                        currentRecFile = next;
                    } catch (Exception ignored) {
                    }
                } else if (what == INFO_NEXT_STARTED) {
                    recIndex++;
                    recListener.onRecClip(currentRecFile, recIndex, lastFrameTs);
                } else if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                        || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    // the phone stopped this clip itself: start a new one
                    RecListener l = recListener;
                    int idx = recIndex + 1;
                    releaseRecorder();
                    if (prepareRecorder(l.nextRecFile(idx))) {
                        recListener = l;
                        recIndex = idx;
                        recPendingStart = true;
                    } else {
                        recording = false;
                    }
                    reconfigure();
                }
            }
        });
    }

    private void endRecording(String error) {
        RecListener l = recListener;
        fpsRange = pickFps(allFps, normalCap);
        triedFallback = false;
        if (recorder != null && recording) {
            try {
                recorder.stop();
            } catch (RuntimeException ignored) {
                // nothing was written
            }
        }
        releaseRecorder();
        recListener = null;
        recPendingStart = false;
        clipTsPending = false;
        recording = false;
        if (l != null) l.onRecStopped(error);
    }

    private void releaseRecorder() {
        MediaRecorder r = recorder;
        recorder = null;
        recSurface = null;
        recording = false;
        if (r != null) {
            try {
                r.reset();
            } catch (Exception ignored) {
            }
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** Same shape as the analysed picture, so the zone in the log fits the video exactly. */
    private Size pickRecord() {
        Size best = null;
        try {
            CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            StreamConfigurationMap map = cm.getCameraCharacteristics(cameraId).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            for (Size sz : map.getOutputSizes(MediaRecorder.class)) {
                boolean same = (long) sz.getWidth() * analysisSize.getHeight() == (long) sz.getHeight() * analysisSize.getWidth();
                if (!same || sz.getWidth() > 1440) continue;
                if (best == null || (long) sz.getWidth() * sz.getHeight() > (long) best.getWidth() * best.getHeight()) best = sz;
            }
        } catch (Exception ignored) {
        }
        return best == null ? analysisSize : best;
    }

    Size recordSize() {
        return recSize;
    }

    Size analysisSize() {
        return analysisSize;
    }

    int sensorOrientation() {
        return sensorOrientation;
    }

    private volatile int highSpeedMax;

    /** Highest frame rate the phone gives for normal capture (what live analysis can use). */
    int normalMaxFps() {
        int m = 0;
        Range<Integer>[] r = allFps;
        if (r != null) for (Range<Integer> x : r) m = Math.max(m, x.getUpper());
        return m;
    }

    /** Highest slow-motion recording rate the phone has, 0 if none (not usable for live analysis). */
    int highSpeedMaxFps() {
        return highSpeedMax;
    }

    int targetFps() {
        if (hsActive) return hsRange == null ? 120 : hsRange.getUpper();
        return fpsRange == null ? 30 : fpsRange.getUpper();
    }

    long lastFrameTs() {
        return lastFrameTs;
    }

    private String cameraId;

    private void countFps(long ts) {
        procTotal++;
        lastProgressAt = SystemClock.uptimeMillis();
        if (procTotal == 30) reopenTries = 0;
        if (hsGuardSet && hsActive && procTotal == 120) setGuard(false);
        CodecPipe cp0 = codec;
        // 1.3.7: a gap longer than the camera's own frame step means frames went by unseen
        // (1.3.8: on the video recorder road, the frames the encoder got minus those looked at, below)
        float cf = camFps;
        if (cp0 == null && lastProcTs != 0 && cf > 5 && ts > lastProcTs) {
            double step = 1e9 / cf;
            long miss = Math.round((ts - lastProcTs) / step) - 1;
            if (miss > 0) {
                lostWin += miss;
                lostTotal += miss;
            }
        }
        lastProcTs = ts;
        if (fpsWindowStart == 0) {
            fpsWindowStart = ts;
            fpsFrames = 0;
        }
        fpsFrames++;
        long dt = ts - fpsWindowStart;
        if (dt >= 1_000_000_000L) {
            final float fps = fpsFrames * 1e9f / dt;
            final int target = hsActive ? (hsRange == null ? 120 : hsRange.getUpper()) : fpsRange == null ? 30 : fpsRange.getUpper();
            procFps = fps;
            if (cp0 != null) {
                // frames the encoder got from the camera, minus the frames the ball finder looked at
                long e = cp0.encoded;
                long miss = Math.max(0, (e - encAtWin) - (procTotal - procAtWin));
                if (encAtWin > 0) {
                    lostWin = (int) miss;
                    lostTotal = Math.max(0, e - procTotal - 4);
                }
                encAtWin = e;
                procAtWin = procTotal;
            }
            lostPerSec = Math.round(lostWin * 1e9f / dt);
            lostWin = 0;
            if (hsActive) {
                hsOkNote = planName() + ": 켜짐";
                hsReason = null;
                rememberGoodPlan();
            }
            if (!hsActive && wantHighSpeed && hsFailed && hsOkNote == null)
                hsOkNote = "보통 모드 " + (fpsRange == null || triedFallback ? "기본" : rangeName(fpsRange)) + "fps로 받는 중: 실제 " + Math.round(fps) + "fps";
            fpsWindowStart = ts;
            fpsFrames = 0;
            main.post(new Runnable() {
                @Override
                public void run() {
                    listener.onFps(fps, target);
                }
            });
        }
    }

    private static Size pickAnalysis(Size[] sizes) {
        Size best = null;
        long bestScore = Long.MAX_VALUE;
        for (Size s : sizes) {
            boolean fourThree = s.getWidth() * 3 == s.getHeight() * 4;
            long score = Math.abs((long) s.getWidth() * s.getHeight() - 640L * 480L) + (fourThree ? 0 : 400_000L);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best == null ? new Size(640, 480) : best;
    }

    private static Size pickPreview(Size[] sizes, Size analysis) {
        Size best = null;
        for (Size s : sizes) {
            boolean same = (long) s.getWidth() * analysis.getHeight() == (long) s.getHeight() * analysis.getWidth();
            if (!same || s.getWidth() > 1600) continue;
            if (best == null || (long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) best = s;
        }
        return best == null ? analysis : best;
    }

    /** Analyse as fast as the phone allows; while recording, at most 60 so the clips stay normal. */
    private static final int FPS_MAX = 120, FPS_REC = 60;
    private Range<Integer>[] allFps;

    private static Range<Integer> pickFps(Range<Integer>[] ranges, int max) {
        if (ranges == null || ranges.length == 0) return null;
        Range<Integer> best = null;
        for (Range<Integer> r : ranges) {
            int up = r.getUpper();
            if (up > max) continue;
            if (best == null || up > best.getUpper() || (up == best.getUpper() && r.getLower() > best.getLower())) best = r;
        }
        return best;
    }

    /** Places the preview on the view (fitted, upright) and remembers where it is. Main thread. */
    void updateTransform() {
        int vw = tv.getWidth();
        int vh = tv.getHeight();
        Size ps = previewSize;
        if (vw == 0 || vh == 0 || ps == null) return;
        int d;
        switch (act.getWindowManager().getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90: d = 90; break;
            case Surface.ROTATION_180: d = 180; break;
            case Surface.ROTATION_270: d = 270; break;
            default: d = 0; break;
        }
        float pw = ps.getWidth();
        float ph = ps.getHeight();
        // the TextureView shows the picture turned to the phone's natural way up, stretched to the view
        float wn = sensorOrientation % 180 == 90 ? ph : pw;
        float hn = sensorOrientation % 180 == 90 ? pw : ph;
        float wr = d % 180 == 90 ? hn : wn;
        float hr = d % 180 == 90 ? wn : hn;
        float s = Math.min(vw / wr, vh / hr);

        Matrix m = new Matrix();
        m.postScale(wn / vw, hn / vh);
        m.postTranslate(-wn / 2f, -hn / 2f);
        int extra = flip180 ? 180 : 0;
        m.postRotate((360 - d + extra) % 360);
        m.postScale(s, s);
        m.postTranslate(vw / 2f, vh / 2f);
        tv.setTransform(m);

        // 1.4.3: the front camera turns the other way; the frames the app reads are not mirrored
        // (only the preview is), so the pose is worked out unmirrored and the drawing is flipped
        rot = frontOpen ? (sensorOrientation + d + extra) % 360 : (sensorOrientation - d + extra + 360) % 360;
        dispW = wr * s;
        dispH = hr * s;
        offX = (vw - dispW) / 2f;
        offY = (vh - dispH) / 2f;
        listener.onMapChanged();
    }

    private static String rangeName(Range<Integer> r) {
        return r.getLower().equals(r.getUpper()) ? String.valueOf(r.getUpper()) : r.getLower() + "~" + r.getUpper();
    }

    private static String shortErr(Throwable e) {
        String m = e.getMessage();
        String n = e.getClass().getSimpleName();
        if (m == null) return n;
        m = m.replace('\n', ' ');
        return n + ": " + (m.length() > 60 ? m.substring(0, 60) + "…" : m);
    }

    /**
     * 1.3.5: in plain words, what fast modes this phone opens to apps like this one (every back
     * camera): the slow-motion ("high-speed") sizes and frame rates, the normal frame rates, and how
     * fast the picture the app reads can come at the usual sizes. For a screenshot to send.
     */
    static String highSpeedReport(Context c) {
        StringBuilder b = new StringBuilder();
        b.append("이 폰: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
                .append(" · 안드로이드 ").append(android.os.Build.VERSION.RELEASE).append('\n');
        try {
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                b.append("\n[뒤 카메라 ").append(id).append("]");
                Integer lv = ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
                String lvs = lv == null ? "?" : lv == 3 ? "LEVEL_3" : lv == 1 ? "FULL" : lv == 0 ? "LIMITED" : lv == 2 ? "LEGACY" : lv == 4 ? "EXTERNAL" : String.valueOf(lv);
                b.append(" 지원 수준 ").append(lvs);
                b.append('\n');
                StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                int[] caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                boolean hs = false;
                if (caps != null) for (int k : caps) if (k == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO) hs = true;
                b.append("• 고속(슬로모션) 모드: ").append(hs ? "있음" : "다른 앱에는 안 열어 줌").append('\n');
                if (hs && map != null) {
                    Size[] hz = map.getHighSpeedVideoSizes();
                    if (hz != null) for (Size sz : hz) {
                        StringBuilder rl = new StringBuilder();
                        Range<Integer>[] rs = map.getHighSpeedVideoFpsRangesFor(sz);
                        if (rs != null) for (Range<Integer> r : rs) {
                            if (rl.length() > 0) rl.append(", ");
                            rl.append(r.getLower().equals(r.getUpper()) ? r.getUpper() + " 고정" : r.getLower() + "~" + r.getUpper());
                        }
                        b.append("   ").append(sz.getWidth()).append('×').append(sz.getHeight()).append(": ").append(rl).append('\n');
                    }
                }
                Range<Integer>[] ae = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                StringBuilder al = new StringBuilder();
                if (ae != null) for (Range<Integer> r : ae) {
                    if (al.length() > 0) al.append(", ");
                    al.append(r.getLower().equals(r.getUpper()) ? String.valueOf(r.getUpper()) : r.getLower() + "~" + r.getUpper());
                }
                b.append("• 보통 모드 속도(fps): ").append(al.length() == 0 ? "정보 없음" : al).append('\n');
                if (map != null) {
                    StringBuilder yl = new StringBuilder();
                    for (Size sz : new Size[]{new Size(640, 480), new Size(1280, 720), new Size(1920, 1080)}) {
                        try {
                            long d = map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, sz);
                            if (d <= 0) continue;
                            if (yl.length() > 0) yl.append(", ");
                            yl.append(sz.getWidth()).append('×').append(sz.getHeight()).append(' ').append(Math.round(1e9 / d)).append("fps");
                        } catch (Throwable ignored) {
                        }
                    }
                    b.append("• 앱이 읽는 화면 최대: ").append(yl.length() == 0 ? "정보 없음" : yl).append('\n');
                }
            }
        } catch (Throwable e) {
            b.append("\n카메라 정보를 읽지 못했어요 (").append(shortErr(e)).append(")\n");
        }
        return b.toString().trim();
    }
}
