package com.w2.pitch;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 0.8.4, the 120-frame mode. In the phone's fast (slow-motion) camera mode the app may not read the
 * camera's pictures directly; it may only show them on a preview or hand them to a video recorder.
 * So the camera's second picture goes to a picture on the graphics chip, which shrinks it, turns it
 * into the same brightness and colour numbers the camera gives, and hands those to the ball finder.
 */
final class GlReader {

    interface FrameSink {
        /** On this class's own thread. Planes are Y, U, V (U and V read at half the width and height). */
        void onGlFrame(BallDetector.Plane[] planes, int w, int h, long timestamp);
    }

    private final int outW, outH;
    private final FrameSink sink;
    private HandlerThread thread;
    private Handler gl;
    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surf = EGL14.EGL_NO_SURFACE;
    private int oesTex, fbo, fboTex, prog, aPos, uTex, uMat;
    private SurfaceTexture st;
    private Surface surface;
    private ByteBuffer pixels;
    private final BallDetector.Plane[] planes = new BallDetector.Plane[3];
    private final float[] mat = new float[16];
    private FloatBuffer quad;
    private volatile boolean closed;
    volatile long frames;
    /** 1.3.7: called after each frame was handed on (the video decoder then sends the next) */
    volatile Runnable onDone;
    /** 1.3.7: time one frame takes here (reading it + the ball finder), smoothed, in ms */
    volatile float workMs;
    /**
     * 1.3.6: the phone's fast mode takes one picture of each kind only (one for the screen, one for
     * a video recorder). Two screen pictures were refused ("must have different type"), so the camera
     * now gives only this one, and this class also draws it onto the app's camera view.
     */
    private SurfaceTexture viewSt;
    private EGLSurface win = EGL14.EGL_NO_SURFACE;
    private EGLConfig cfg0;
    private int progView, aPosV, uTexV, uMatV, viewW, viewH;

    GlReader(int outW, int outH, FrameSink sink) {
        this.outW = outW;
        this.outH = outH;
        this.sink = sink;
    }

    /** Sets everything up and returns the surface for the camera, or null if this phone can't. */
    Surface start(final int camW, final int camH) {
        return start(camW, camH, null);
    }

    /** As start(), and also shows the picture on view (a camera view's surface), when not null. */
    Surface start(final int camW, final int camH, SurfaceTexture view) {
        viewSt = view;
        viewW = camW;
        viewH = camH;
        thread = new HandlerThread("w2-gl");
        thread.start();
        gl = new Handler(thread.getLooper());
        final CountDownLatch done = new CountDownLatch(1);
        final boolean[] ok = {false};
        gl.post(new Runnable() {
            @Override
            public void run() {
                try {
                    setUp(camW, camH);
                    ok[0] = true;
                } catch (Throwable e) {
                    ok[0] = false;
                } finally {
                    done.countDown();
                }
            }
        });
        try {
            if (!done.await(3, TimeUnit.SECONDS)) ok[0] = false;
        } catch (InterruptedException e) {
            ok[0] = false;
        }
        if (!ok[0]) {
            release();
            return null;
        }
        return surface;
    }

    private void setUp(int camW, int camH) {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new RuntimeException("egl init");
        int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT | (viewSt != null ? EGL14.EGL_WINDOW_BIT : 0), EGL14.EGL_NONE};
        EGLConfig[] cfg = new EGLConfig[1];
        int[] n = new int[1];
        if (!EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, n, 0) || n[0] < 1) throw new RuntimeException("egl config");
        ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) throw new RuntimeException("egl context");
        surf = EGL14.eglCreatePbufferSurface(dpy, cfg[0], new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new RuntimeException("egl current");
        cfg0 = cfg[0];

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        oesTex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        GLES20.glGenTextures(1, t, 0);
        fboTex = t[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, outH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glGenFramebuffers(1, t, 0);
        fbo = t[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) throw new RuntimeException("fbo");

        // The picture is drawn upside down on purpose: reading it back then gives the top row first,
        // like the camera's own picture.
        String vs = "attribute vec2 aPos; uniform mat4 uMat; varying vec2 vTex;\n"
                + "void main(){ vec2 tc = aPos * 0.5 + 0.5; vTex = (uMat * vec4(tc, 0.0, 1.0)).xy;"
                + " gl_Position = vec4(aPos.x, -aPos.y, 0.0, 1.0); }";
        // brightness and colour numbers as the camera gives them (BT.601, full range)
        String fs = "#extension GL_OES_EGL_image_external : require\nprecision mediump float;\n"
                + "varying vec2 vTex; uniform samplerExternalOES uTex;\n"
                + "void main(){ vec3 c = texture2D(uTex, vTex).rgb;"
                + " float y = dot(c, vec3(0.299, 0.587, 0.114));"
                + " float u = dot(c, vec3(-0.168736, -0.331264, 0.5)) + 0.5;"
                + " float v = dot(c, vec3(0.5, -0.418688, -0.081312)) + 0.5;"
                + " gl_FragColor = vec4(y, u, v, 1.0); }";
        prog = link(vs, fs);
        aPos = GLES20.glGetAttribLocation(prog, "aPos");
        uTex = GLES20.glGetUniformLocation(prog, "uTex");
        uMat = GLES20.glGetUniformLocation(prog, "uMat");
        if (viewSt != null) {
            // the picture as it is, for the screen (same way up as the camera would give it)
            String vv = "attribute vec2 aPos; uniform mat4 uMat; varying vec2 vTex;\n"
                    + "void main(){ vec2 tc = aPos * 0.5 + 0.5; vTex = (uMat * vec4(tc, 0.0, 1.0)).xy; gl_Position = vec4(aPos, 0.0, 1.0); }";
            String fv = "#extension GL_OES_EGL_image_external : require\nprecision mediump float;\n"
                    + "varying vec2 vTex; uniform samplerExternalOES uTex;\n"
                    + "void main(){ gl_FragColor = vec4(texture2D(uTex, vTex).rgb, 1.0); }";
            progView = link(vv, fv);
            aPosV = GLES20.glGetAttribLocation(progView, "aPos");
            uTexV = GLES20.glGetUniformLocation(progView, "uTex");
            uMatV = GLES20.glGetUniformLocation(progView, "uMat");
            viewSt.setDefaultBufferSize(viewW, viewH);
            win = EGL14.eglCreateWindowSurface(dpy, cfg0, viewSt, new int[]{EGL14.EGL_NONE}, 0);
            if (win == null || win == EGL14.EGL_NO_SURFACE) throw new RuntimeException("egl window");
            EGL14.eglMakeCurrent(dpy, win, win, ctx);
            EGL14.eglSwapInterval(dpy, 0); // never wait for the screen: the ball finder comes first
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx);
        }
        quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);

        pixels = ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder());
        int rs = outW * 4;
        planes[0] = new BallDetector.Plane(pixels, rs, 4);
        pixels.position(1);
        ByteBuffer u = pixels.slice();
        pixels.position(2);
        ByteBuffer v = pixels.slice();
        pixels.position(0);
        // U and V are read at half the width and height: every second pixel of every second row
        planes[1] = new BallDetector.Plane(u, rs * 2, 8);
        planes[2] = new BallDetector.Plane(v, rs * 2, 8);

        st = new SurfaceTexture(oesTex);
        st.setDefaultBufferSize(camW, camH);
        st.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override
            public void onFrameAvailable(SurfaceTexture s) {
                frame();
            }
        }, gl);
        surface = new Surface(st);
    }

    private void frame() {
        if (closed || st == null) return;
        long t0 = System.nanoTime();
        try {
            st.updateTexImage();
            st.getTransformMatrix(mat);
            long ts = st.getTimestamp();
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glViewport(0, 0, outW, outH);
            GLES20.glUseProgram(prog);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
            GLES20.glUniform1i(uTex, 0);
            GLES20.glUniformMatrix4fv(uMat, 1, false, mat, 0);
            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            pixels.position(0);
            GLES20.glReadPixels(0, 0, outW, outH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
            pixels.position(0);
            frames++;
            sink.onGlFrame(planes, outW, outH, ts);
            if (win != EGL14.EGL_NO_SURFACE) drawView(ts);
        } catch (Throwable ignored) {
            // a bad frame is skipped; the camera side notices if no frames come at all
        }
        float ms = (System.nanoTime() - t0) / 1e6f;
        workMs = workMs == 0 ? ms : workMs * 0.95f + ms * 0.05f;
        Runnable d = onDone;
        if (d != null) d.run();
    }

    /** the same camera picture on the app's camera view */
    private void drawView(long ts) {
        try {
            if (!EGL14.eglMakeCurrent(dpy, win, win, ctx)) return;
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, viewW, viewH);
            GLES20.glUseProgram(progView);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
            GLES20.glUniform1i(uTexV, 0);
            GLES20.glUniformMatrix4fv(uMatV, 1, false, mat, 0);
            GLES20.glEnableVertexAttribArray(aPosV);
            GLES20.glVertexAttribPointer(aPosV, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            android.opengl.EGLExt.eglPresentationTimeANDROID(dpy, win, ts);
            EGL14.eglSwapBuffers(dpy, win);
        } finally {
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx);
        }
    }

    private static int link(String vs, String fs) {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs), f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("link");
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("shader");
        return s;
    }

    void release() {
        closed = true;
        final Handler h = gl;
        final HandlerThread t = thread;
        gl = null;
        thread = null;
        if (h == null) return;
        final CountDownLatch gone = new CountDownLatch(1);
        h.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (st != null) st.release();
                    if (surface != null) surface.release();
                } catch (Throwable ignored) {
                }
                try {
                    if (dpy != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                        // let go of the camera view first, so the normal camera can draw on it again
                        if (win != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, win);
                        if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
                        if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx);
                        // no eglTerminate: the screen's own drawing shares the same display
                    }
                } catch (Throwable ignored) {
                }
                win = EGL14.EGL_NO_SURFACE;
                st = null;
                surface = null;
                if (t != null) t.quitSafely();
                gone.countDown();
            }
        });
        // the camera view is shared with the normal camera: wait (a little) until it is free again
        if (viewSt != null && Thread.currentThread() != t) {
            try {
                gone.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }
    }
}
