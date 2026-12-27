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
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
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

    private HandlerThread thread;
    private Handler bg;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private boolean running;
    private boolean opening;

    private Size previewSize;
    private Size analysisSize;
    private int sensorOrientation = 90;
    private Range<Integer> fpsRange;
    private boolean triedFallback;

    // where the picture sits on the TextureView
    volatile int rot;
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
                if (running) open();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                updateTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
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
        if (h != null) {
            h.post(new Runnable() {
                @Override
                public void run() {
                    if (session != null && curPreview != null) startRepeating(curPreview, curReader);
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
        triedFallback = false;
        fpsWindowStart = 0;
        thread = new HandlerThread("w2-camera");
        thread.start();
        bg = new Handler(thread.getLooper());
        if (tv.isAvailable()) open();
    }

    void stop() {
        if (!running) return;
        running = false;
        opening = false;
        final CameraCaptureSession s = session;
        final CameraDevice d = device;
        final ImageReader r = reader;
        final HandlerThread t = thread;
        session = null;
        device = null;
        reader = null;
        thread = null;
        Handler h = bg;
        bg = null;
        if (h == null) return;
        // close on the camera thread so a frame being processed finishes first
        h.post(new Runnable() {
            @Override
            public void run() {
                if (recorder != null) endRecording(null);
                try {
                    if (s != null) s.close();
                } catch (Exception ignored) {
                }
                try {
                    if (d != null) d.close();
                } catch (Exception ignored) {
                }
                try {
                    if (r != null) r.close();
                } catch (Exception ignored) {
                }
                if (t != null) t.quitSafely();
            }
        });
    }

    private void open() {
        if (opening || device != null || bg == null) return;
        opening = true;
        final CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
        try {
            String id = null;
            for (String c : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    id = c;
                    break;
                }
            }
            if (id == null && cm.getCameraIdList().length > 0) id = cm.getCameraIdList()[0];
            if (id == null) {
                fail("카메라를 찾지 못했어요");
                return;
            }
            cameraId = id;
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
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
            analysisSize = pickAnalysis(map.getOutputSizes(ImageFormat.YUV_420_888));
            previewSize = pickPreview(map.getOutputSizes(SurfaceTexture.class), analysisSize);
            allFps = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            fpsRange = pickFps(allFps, FPS_MAX);
            main.post(new Runnable() {
                @Override
                public void run() {
                    updateTransform();
                }
            });
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice cd) {
                    opening = false;
                    if (!running) {
                        cd.close();
                        return;
                    }
                    device = cd;
                    createSession();
                }

                @Override
                public void onDisconnected(CameraDevice cd) {
                    opening = false;
                    cd.close();
                    if (device == cd) device = null;
                }

                @Override
                public void onError(CameraDevice cd, int error) {
                    opening = false;
                    cd.close();
                    if (device == cd) device = null;
                    fail("카메라를 열지 못했어요 (다른 앱이 쓰고 있을 수 있어요)");
                }
            }, bg);
        } catch (CameraAccessException e) {
            fail("카메라를 열지 못했어요");
        } catch (SecurityException e) {
            fail("카메라 권한이 필요해요");
        } catch (RuntimeException e) {
            fail("카메라를 열지 못했어요");
        }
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

    private void createSession() {
        try {
            SurfaceTexture st = tv.getSurfaceTexture();
            if (st == null || device == null) return;
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            final Surface previewSurface = new Surface(st);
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
            device.createCaptureSession(outs, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (!running || device == null) {
                        s.close();
                        return;
                    }
                    session = s;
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
            session.setRepeatingRequest(b.build(), null, bg);
        } catch (Exception e) {
            if (!triedFallback) {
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
                recListener = l;
                recIndex = 1;
                fpsRange = pickFps(allFps, FPS_REC);
                triedFallback = false;
                if (!prepareRecorder(l.nextRecFile(recIndex))) {
                    fpsRange = pickFps(allFps, FPS_MAX);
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
        CameraCaptureSession s = session;
        session = null;
        curPreview = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        createSession();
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
        fpsRange = pickFps(allFps, FPS_MAX);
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

    int targetFps() {
        return fpsRange == null ? 30 : fpsRange.getUpper();
    }

    long lastFrameTs() {
        return lastFrameTs;
    }

    private String cameraId;

    private void countFps(long ts) {
        if (fpsWindowStart == 0) {
            fpsWindowStart = ts;
            fpsFrames = 0;
        }
        fpsFrames++;
        long dt = ts - fpsWindowStart;
        if (dt >= 1_000_000_000L) {
            final float fps = fpsFrames * 1e9f / dt;
            final int target = fpsRange == null ? 30 : fpsRange.getUpper();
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
        m.postRotate((360 - d) % 360);
        m.postScale(s, s);
        m.postTranslate(vw / 2f, vh / 2f);
        tv.setTransform(m);

        rot = (sensorOrientation - d + 360) % 360;
        dispW = wr * s;
        dispH = hr * s;
        offX = (vw - dispW) / 2f;
        offY = (vh - dispH) / 2f;
        listener.onMapChanged();
    }
}
