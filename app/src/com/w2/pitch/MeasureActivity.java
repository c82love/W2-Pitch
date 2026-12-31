package com.w2.pitch;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.ar.core.Anchor;
import com.google.ar.core.ArCoreApk;
import com.google.ar.core.Camera;
import com.google.ar.core.Config;
import com.google.ar.core.Coordinates2d;
import com.google.ar.core.Frame;
import com.google.ar.core.HitResult;
import com.google.ar.core.Plane;
import com.google.ar.core.Pose;
import com.google.ar.core.Session;
import com.google.ar.core.Trackable;
import com.google.ar.core.TrackingState;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 1.4.0: measures the pitching distance with Google ARCore (free). The user points the phone at the floor,
 * taps where the pitcher lets the ball go, then the front of the home plate; the distance along the floor
 * between the two goes back to the settings. ARCore cannot run while the judging camera is on, so this is
 * its own screen. Phones without ARCore never open it (the distance is typed in instead).
 */
public class MeasureActivity extends Activity implements GLSurfaceView.Renderer {
    static final String EXTRA_METERS = "meters";

    /** True when this phone can (or may after a quick install) run ARCore. */
    static boolean supported(Context c) {
        try {
            ArCoreApk.Availability a = ArCoreApk.getInstance().checkAvailability(c);
            return a.isSupported() || a.isTransient();
        } catch (Throwable e) {
            return false;
        }
    }

    private GLSurfaceView gl;
    private Session session;
    private boolean installAsked;
    private TextView info;
    private Button useB, againB;

    // GL thread
    private int camTex, bgProg, ptProg;
    private FloatBuffer quad, quadTex;
    private final float[] quadCoords = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
    private final float[] texCoords = new float[8];
    private boolean geometrySet;
    private int viewW, viewH;
    private final float[] proj = new float[16], view = new float[16], vp = new float[16];

    // taps and marks (anchor A = pitcher's release spot, B = home plate)
    private volatile float tapX = -1, tapY = -1;
    private volatile Anchor a, b;
    private volatile float meters = Float.NaN;
    private volatile int planes;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        Ui.fitScreen(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        gl = new GLSurfaceView(this);
        gl.setPreserveEGLContextOnPause(true);
        gl.setEGLContextClientVersion(2);
        gl.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        gl.setRenderer(this);
        gl.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        gl.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_UP) {
                    tapX = e.getX();
                    tapY = e.getY();
                }
                return true;
            }
        });
        root.addView(gl, new FrameLayout.LayoutParams(-1, -1));

        info = Ui.text(this, "", 16, Ui.TEXT, true);
        info.setGravity(Gravity.CENTER);
        info.setBackground(Ui.round(0xD00E1116, 0, 14, 0));
        info.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        ip.setMargins(Ui.dp(12), Ui.dp(36), Ui.dp(12), 0);
        root.addView(info, ip);

        Button cancel = Ui.secondary(this, "취소", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setResult(RESULT_CANCELED);
                finish();
            }
        });
        againB = Ui.secondary(this, "다시", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearMarks();
            }
        });
        useB = Ui.primary(this, "이 거리 쓰기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Float.isNaN(meters)) return;
                setResult(RESULT_OK, new Intent().putExtra(EXTRA_METERS, meters));
                finish();
            }
        });
        LinearLayout row = Ui.row(this, 8, cancel, againB, useB);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(-1, Ui.dp(Ui.H + 4), Gravity.BOTTOM);
        rp.setMargins(Ui.dp(12), 0, Ui.dp(12), Ui.dp(28));
        root.addView(row, rp);
        setContentView(root);
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.holdScreen(this, true); // 1.4.11
        PairUi.resumed(this); // 1.4.18: another phone's '허용' window shows here too
        if (session == null) {
            try {
                ArCoreApk.InstallStatus st = ArCoreApk.getInstance().requestInstall(this, !installAsked);
                if (st == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installAsked = true;
                    return;
                }
                session = new Session(this);
                Config c = new Config(session);
                c.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL);
                c.setFocusMode(Config.FocusMode.AUTO);
                c.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
                session.configure(c);
            } catch (Throwable e) {
                fail("이 폰에서 AR을 켜지 못했어요. 줄자로 잰 거리를 넣어 주세요.");
                return;
            }
        }
        try {
            session.resume();
        } catch (Throwable e) {
            fail("카메라를 쓰지 못했어요. 다른 앱이 카메라를 쓰는지 확인해 주세요.");
            return;
        }
        gl.onResume();
    }

    @Override
    protected void onPause() {
        Ui.holdScreen(this, false); // 1.4.11
        PairUi.paused(this);
        super.onPause();
        gl.onPause();
        if (session != null) session.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (session != null) {
            session.close();
            session = null;
        }
    }

    private void fail(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        setResult(RESULT_CANCELED);
        finish();
    }

    private void clearMarks() {
        Anchor x = a, y = b;
        a = null;
        b = null;
        meters = Float.NaN;
        if (x != null) x.detach();
        if (y != null) y.detach();
        refreshUi();
    }

    private void refreshUi() {
        String s;
        if (planes == 0) s = "폰을 천천히 움직이며 바닥을 비춰 주세요\n바닥이 잡히면 하얀 점들이 보여요";
        else if (a == null) s = "① 투수가 공을 놓는 곳 바닥을 눌러 주세요";
        else if (b == null) s = "② 홈플레이트 앞쪽 바닥을 눌러 주세요";
        else s = "투구 거리 약 " + MainActivity.fmtDist(Math.round(meters * 100f) / 100f) + " m";
        info.setText(s);
        boolean done = b != null && !Float.isNaN(meters);
        useB.setEnabled(done);
        useB.setAlpha(done ? 1f : 0.4f);
        againB.setEnabled(a != null);
        againB.setAlpha(a != null ? 1f : 0.4f);
    }

    // ------------------------------------------------------------------ GL thread

    @Override
    public void onSurfaceCreated(GL10 g, EGLConfig cfg) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        camTex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        bgProg = program(
                "attribute vec4 a_Pos; attribute vec2 a_Tex; varying vec2 v_Tex;"
                        + "void main(){ gl_Position = a_Pos; v_Tex = a_Tex; }",
                "#extension GL_OES_EGL_image_external : require\n"
                        + "precision mediump float; varying vec2 v_Tex; uniform samplerExternalOES s_Tex;"
                        + "void main(){ gl_FragColor = texture2D(s_Tex, v_Tex); }");
        ptProg = program(
                "uniform mat4 u_MVP; uniform float u_Size; attribute vec4 a_Pos;"
                        + "void main(){ gl_Position = u_MVP * a_Pos; gl_PointSize = u_Size; }",
                "precision mediump float; uniform vec4 u_Color;"
                        + "void main(){ gl_FragColor = u_Color; }");
        quad = buf(quadCoords);
        quadTex = buf(new float[8]);
    }

    @Override
    public void onSurfaceChanged(GL10 g, int w, int h) {
        GLES20.glViewport(0, 0, w, h);
        viewW = w;
        viewH = h;
        geometrySet = false;
    }

    @Override
    public void onDrawFrame(GL10 g) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        Session ss = session;
        if (ss == null) return;
        try {
            if (!geometrySet && viewW > 0) {
                int rot = getWindowManager().getDefaultDisplay().getRotation();
                ss.setDisplayGeometry(rot, viewW, viewH);
                geometrySet = true;
            }
            ss.setCameraTextureName(camTex);
            Frame f = ss.update();
            if (f.hasDisplayGeometryChanged() || quadTex.get(0) == 0f && quadTex.get(1) == 0f) {
                f.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quadCoords,
                        Coordinates2d.TEXTURE_NORMALIZED, texCoords);
                quadTex.position(0);
                quadTex.put(texCoords);
                quadTex.position(0);
            }
            drawBackground();
            Camera cam = f.getCamera();
            if (cam.getTrackingState() != TrackingState.TRACKING) return;
            cam.getProjectionMatrix(proj, 0, 0.05f, 100f);
            cam.getViewMatrix(view, 0);
            Matrix.multiplyMM(vp, 0, proj, 0, view, 0);

            int n = 0;
            for (Plane p : ss.getAllTrackables(Plane.class)) {
                if (p.getTrackingState() == TrackingState.TRACKING && p.getSubsumedBy() == null) n++;
            }
            boolean changed = n > 0 != planes > 0;
            planes = n;

            // floor points ARCore found, so the user sees that the floor is recognised
            float[] cloud = null;
            com.google.ar.core.PointCloud pc = f.acquirePointCloud();
            try {
                FloatBuffer pb = pc.getPoints();
                int cnt = Math.min(pb.remaining() / 4, 400);
                cloud = new float[cnt * 3];
                for (int i = 0; i < cnt; i++) {
                    cloud[i * 3] = pb.get(i * 4);
                    cloud[i * 3 + 1] = pb.get(i * 4 + 1);
                    cloud[i * 3 + 2] = pb.get(i * 4 + 2);
                }
            } finally {
                pc.release();
            }
            if (cloud != null && cloud.length > 0) drawPoints(cloud, 0xCCFFFFFF, 6f, GLES20.GL_POINTS);

            float x = tapX, y = tapY;
            if (x >= 0) {
                tapX = tapY = -1;
                place(f, x, y);
                changed = true;
            }
            Anchor aa = a, bb = b;
            if (aa != null && bb != null) {
                Pose p0 = aa.getPose(), p1 = bb.getPose();
                float dx = p1.tx() - p0.tx(), dz = p1.tz() - p0.tz();
                float m = (float) Math.sqrt(dx * dx + dz * dz);
                if (Math.abs(m - (Float.isNaN(meters) ? -1 : meters)) > 0.005f) {
                    meters = m;
                    changed = true;
                }
                drawPoints(new float[]{p0.tx(), p0.ty(), p0.tz(), p1.tx(), p1.ty(), p1.tz()}, 0xFFFFD23F, 8f, GLES20.GL_LINES);
            }
            if (aa != null) drawPoints(new float[]{aa.getPose().tx(), aa.getPose().ty(), aa.getPose().tz()}, 0xFF3DDC84, 40f, GLES20.GL_POINTS);
            if (bb != null) drawPoints(new float[]{bb.getPose().tx(), bb.getPose().ty(), bb.getPose().tz()}, 0xFFFF6FB5, 40f, GLES20.GL_POINTS);
            if (changed) runOnUiThread(new Runnable() {
                public void run() {
                    refreshUi();
                }
            });
        } catch (Throwable e) {
            // a frame that fails is skipped
        }
    }

    private void place(Frame f, float x, float y) {
        HitResult best = null;
        for (HitResult h : f.hitTest(x, y)) {
            Trackable t = h.getTrackable();
            if (t instanceof Plane && ((Plane) t).isPoseInPolygon(h.getHitPose())
                    && ((Plane) t).getType() == Plane.Type.HORIZONTAL_UPWARD_FACING) {
                best = h;
                break;
            }
        }
        if (best == null) {
            runOnUiThread(new Runnable() {
                public void run() {
                    Toast.makeText(MeasureActivity.this, "그곳은 아직 바닥으로 잡히지 않았어요. 폰을 조금 더 움직여 주세요", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        Anchor an = best.createAnchor();
        if (a == null) a = an;
        else if (b == null) b = an;
        else {
            Anchor old = b;
            b = an;
            old.detach();
        }
    }

    private void drawBackground() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(false);
        GLES20.glUseProgram(bgProg);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(bgProg, "s_Tex"), 0);
        int ap = GLES20.glGetAttribLocation(bgProg, "a_Pos"), at = GLES20.glGetAttribLocation(bgProg, "a_Tex");
        quad.position(0);
        quadTex.position(0);
        GLES20.glVertexAttribPointer(ap, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glVertexAttribPointer(at, 2, GLES20.GL_FLOAT, false, 0, quadTex);
        GLES20.glEnableVertexAttribArray(ap);
        GLES20.glEnableVertexAttribArray(at);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(ap);
        GLES20.glDisableVertexAttribArray(at);
        GLES20.glDepthMask(true);
    }

    private void drawPoints(float[] xyz, int argb, float size, int mode) {
        GLES20.glUseProgram(ptProg);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(ptProg, "u_MVP"), 1, false, vp, 0);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(ptProg, "u_Size"), size);
        GLES20.glUniform4f(GLES20.glGetUniformLocation(ptProg, "u_Color"), ((argb >> 16) & 255) / 255f,
                ((argb >> 8) & 255) / 255f, (argb & 255) / 255f, ((argb >>> 24) & 255) / 255f);
        GLES20.glLineWidth(size);
        int ap = GLES20.glGetAttribLocation(ptProg, "a_Pos");
        FloatBuffer fb = buf(xyz);
        GLES20.glVertexAttribPointer(ap, 3, GLES20.GL_FLOAT, false, 0, fb);
        GLES20.glEnableVertexAttribArray(ap);
        GLES20.glDrawArrays(mode, 0, xyz.length / 3);
        GLES20.glDisableVertexAttribArray(ap);
    }

    private static FloatBuffer buf(float[] v) {
        FloatBuffer f = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        f.put(v);
        f.position(0);
        return f;
    }

    private static int program(String vs, String fs) {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs), f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
