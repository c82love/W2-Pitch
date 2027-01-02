package com.w2.pitch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.media.Image;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.view.ViewGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 1.3.0 swing practice (no ball, no TV): one phone in front of the batter, on the diagonal toward
 * the pitcher, about 3 m away. Every swing is caught by itself from the body points (ML Kit pose,
 * on the phone), then shown again slowly as a stick figure with the bat tip and hands paths, with
 * three checks: head movement, hips before hands, bat path. Swings can be compared with the best
 * one, or with a reference video picked from the phone (only its body points are kept; the video
 * itself stays where it is and is never copied or sent anywhere).
 *
 * The TV batting practice (BatActivity) and the pitching screens are not changed by this screen.
 */
public class SwingActivity extends Activity implements CameraController.Listener {

    private static final int S_PLACE = 0, S_CAM = 1, S_REPLAY = 2, S_COMPARE = 3, S_LIST = 4, S_REF = 5;
    private static final int PICK_VIDEO = 41;
    private static final float[] SPEEDS = {0.25f, 0.5f, 1f};

    private int screen = S_PLACE;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private FrameLayout root, camBox, page;
    private int insL, insR, insB;
    private TextureView camTv;
    private CameraController camera;
    private LiveOverlay live;
    private PoseHelper pose;
    /** 1.3.4: the person engine the user picked (PoseHelper.PREF) */
    private volatile int poseWanted = 1;
    private final BatTracker tracker = new BatTracker();
    private boolean resumed, pickColorNext;

    // settings
    private boolean rhb = true, plateOn = true, wholeBat = true;
    private int speedIdx = 1;
    /** 1.4.3: front camera (see yourself), the batting camera speed (shared with TV batting) */
    private boolean swFront;
    private int camFps = 30;
    /** 1.4.3 (front camera): right after a swing it plays slowly twice by itself, then back to the camera */
    private boolean autoBack;
    private int autoLoops;

    // swings
    private final List<SwingMath.Swing> today = new ArrayList<SwingMath.Swing>();
    private SwingMath.Swing best, ref, shown;
    private final SwingMath.Catcher catcher = new SwingMath.Catcher();
    private long t0Nanos = -1;
    private volatile float tipP = Float.NaN, tipQ = Float.NaN;
    private volatile long tipAt;
    private float[] liveBody;
    private float liveAspect = 1;
    // 1.3.2: only the person standing in the batter's place is followed
    private volatile boolean batterOn;
    private float batterOkSince = -1, batterLostAt = -1;
    /** 0 nobody, 1 someone outside the batter's place, 2 in the place but feet or stance not seen, 3 followed */
    private int batterState;
    private String batterWhy = "사람이 안 보여요";

    // 1.4.9: the strike zone beside the batter, the bat held level on it, and two games
    private static final int DRILL_FREE = 0, DRILL_TEE = 1, DRILL_RHYTHM = 2;
    private static final String[] ROW = {"아래 칸", "중간 칸", "위 칸"};
    /** 1.4.27: tee batting level: 0 easy (through the zone), 1 normal (the yellow row), 2 hard (the row's middle) */
    private int teeLv = 0;
    private static final String[] TEE_LV = {"쉬움", "보통", "어려움"};
    private Button[] teeLvBs;
    private LinearLayout teeLvRow;
    /** 1.4.30: the phone's angle: false = front diagonal (45°, pitcher side), true = side (across the plate, chest seen) */
    private boolean sideView;
    private Button[] viewBs;
    private int drill = DRILL_FREE;
    /** tee batting: the height to hit, 0 low, 1 middle, 2 high */
    private int teeRow = 1;
    /** the zone's top and bottom in picture heights (from the batter's body, smoothed), NaN = not yet */
    private float zoneT = Float.NaN, zoneB = Float.NaN;
    private float prevWristX = Float.NaN, prevWristY = Float.NaN;
    /** the bat held level, in picture heights; NaN = not level or not seen */
    private volatile float liveBar = Float.NaN;
    private TextView drillTv, howTv;
    private Button[] drillBs;
    // rhythm: '삐, 삐, 삐익' and the swing's time against the long beep
    private android.media.ToneGenerator beeper;
    private long beatNano;           // System.nanoTime when the long beep started, 0 = none yet
    private long beatsStartNano;     // when the three beeps started, 0 = not playing
    private long lastSwingNano;
    private long camClockOff;        // camera clock minus System.nanoTime

    // playback
    private float tm, tFrom, tTo;
    private boolean playing = true, overlayMode;
    private long lastTick, holdUntil;
    private float holdAtT = Float.NaN;
    private final List<SwingView> views = new ArrayList<SwingView>();
    private SeekBar seek;
    private Button playB;

    // reference video
    private volatile boolean extracting, cancelExtract;
    private RefEntry refRedo;
    private volatile float extractProg;
    private String extractMsg;
    private TextView progTv;
    private ProgressBar progBar;

    // ---------------------------------------------------------------- life cycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        Ui.fitScreen(this); // 1.4.11: a smaller phone shows the whole screen smaller, as one picture
        prefs = getSharedPreferences("w2pitch", MODE_PRIVATE);
        BatterFigure.init(this, prefs);
        poseWanted = PoseHelper.wanted(this);
        Shot.prep(this, prefs); // test build only: the orientation the screen check asks for
        rhb = prefs.getBoolean("bat_rhb", true);
        drill = Math.max(0, Math.min(2, prefs.getInt("sw_drill", DRILL_FREE)));
        teeLv = Math.max(0, Math.min(2, prefs.getInt("sw_teeLv", 0)));
        sideView = prefs.getBoolean("sw_side", false);
        plateOn = prefs.getBoolean("plate_show", true);
        wholeBat = prefs.getBoolean("bat_whole", true);
        speedIdx = prefs.getInt("sw_speed", 1);
        swFront = prefs.getBoolean("sw_front", false);
        camFps = prefs.getInt("batcam_fps", 30) >= 60 ? 60 : 30;
        refVideo = prefs.getBoolean("sw_ref_video", true);
        glowOn = Glow.on(this);
        flipLR = prefs.getBoolean("sw_flip", false);
        syncContactOnly = prefs.getBoolean("sw_sync_contact", false);
        tracker.wholeBat = wholeBat;
        if (prefs.contains("bat_cy")) tracker.setColor(prefs.getFloat("bat_cy", 0), prefs.getFloat("bat_cu", 0), prefs.getFloat("bat_cv", 0));
        applyOrientation();

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        camBox = new FrameLayout(this);
        camBox.setBackgroundColor(Ui.CAM_BG);
        camTv = new TextureView(this);
        camBox.addView(camTv, new FrameLayout.LayoutParams(-1, -1));
        live = new LiveOverlay();
        camBox.addView(live, new FrameLayout.LayoutParams(-1, -1));
        camBox.setVisibility(View.GONE);
        root.addView(camBox, new FrameLayout.LayoutParams(-1, -1));
        page = new FrameLayout(this);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            page.setPadding(in.getSystemWindowInsetLeft(), 0, in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            insL = in.getSystemWindowInsetLeft();
            insR = in.getSystemWindowInsetRight();
            insB = in.getSystemWindowInsetBottom();
            return in;
        });
        camera = new CameraController(this, camTv, this);
        loadSwings();
        show(S_PLACE);
        Shot.run(this, this::runShot);
    }

    /** test build only (screen check): opens one screen by name, with made-up swings (no recording) */
    private void runShot(String n) {
        if (n.equals("replay") || n.equals("compare") || n.equals("compare_over") || n.equals("list") || n.equals("ref_done") || n.equals("compare_ref")) {
            today.clear();
            for (int i = 0; i < 3; i++) {
                SwingMath.Swing s = Shot.fakeSwing(rhb);
                s.when -= (3 - i) * 60_000L;
                today.add(s);
            }
            best = copyOf(today.get(0));
            shown = today.get(2);
            fakeVid(shown);
            fakeRefs();
        }
        if (n.equals("replay")) shown.drill = "티 배팅 · 보통 · 목표 위 칸 · 중간 칸을 지나갔어요. 조금 더 높게!";
        if (n.equals("compare_ref_empty")) {
            today.clear();
            best = null;
            shown = null;
            fakeRefs();
        }
        switch (n) {
            case "place": show(S_PLACE); break;
            case "cam": show(S_CAM); break;
            case "cam_tee": // 1.4.9: tee batting with a zone and the bat held level (made up, no camera)
                drill = DRILL_TEE;
                teeRow = 2;
                show(S_CAM);
                ui.postDelayed(new Runnable() {
                    public void run() {
                        float[] A = batterArea();
                        float kidH = A[2] - A[3];
                        zoneT = A[2] - 0.6f * kidH;
                        zoneB = A[2] - 0.28f * kidH;
                        liveBar = zoneT + 0.2f * (zoneB - zoneT);
                        if (live != null) live.invalidate();
                        ui.postDelayed(this, 200);
                    }
                }, 600);
                break;
            case "cam_rhythm": drill = DRILL_RHYTHM; show(S_CAM); break;
            case "replay": show(S_REPLAY); break;
            case "replay_auto": autoBack = true; show(S_REPLAY); break;
            case "compare": compareRef = false; overlayMode = false; show(S_COMPARE); break;
            case "compare_over": compareRef = false; overlayMode = true; show(S_COMPARE); break;
            case "compare_ref": compareRef = true; overlayMode = false; show(S_COMPARE); break;
            case "list": show(S_LIST); break;
            case "ref": refs.clear(); selectRef(null); show(S_REF); break;
            case "compare_ref_empty": compareRef = true; overlayMode = false; show(S_COMPARE); break;
            case "ref_done": show(S_REF); break;
            case "help": showHelp(); break;
            default: break;
        }
    }

    /** test build only: made-up camera pictures (plain shades) so the video-under-skeleton box can be looked at */
    private static void fakeVid(SwingMath.Swing s) {
        Bitmap[] v = new Bitmap[s.n()];
        for (int i = 0; i < v.length; i++) {
            Bitmap b = Bitmap.createBitmap(384, 216, Bitmap.Config.RGB_565);
            new Canvas(b).drawColor(0xFF203040 + (i % 8) * 0x080808);
            v[i] = b;
        }
        s.vid = v;
        s.vidAspect = 384 / 216f;
    }

    /** test build only: two made-up references (no video, so the screen falls back to the skeleton) */
    private void fakeRefs() {
        refs.clear();
        RefEntry a = new RefEntry();
        a.id = 1;
        a.name = "AI 타자 영상";
        a.uri = "content://w2pitch.test/none";
        a.aspect = 0.5625f;
        a.ver = REF_VER;
        a.s = Shot.fakeSwing(!rhb);
        a.s.ref = true;
        refs.add(a);
        RefEntry b = new RefEntry();
        b.id = 2;
        b.name = "내 스윙 연습";
        b.s = Shot.fakeSwing(rhb);
        b.s.ref = true;
        refs.add(b);
        refSel = a;
        ref = a.s;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.holdScreen(this, true); // 1.4.11
        PairUi.resumed(this); // 1.4.18: another phone's '허용' window shows here too
        resumed = true;
        applyOrientation();
        hideBars();
        if (screen == S_CAM) startCamera();
        if (screen == S_REF && page.getChildCount() > 0) show(S_REF); // the video opens again
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        Ui.holdScreen(this, false); // 1.4.11
        PairUi.paused(this);
        resumed = false;
        camera.stop();
        ui.removeCallbacks(tick);
        stopBeats();
        if (beeper != null) {
            beeper.release();
            beeper = null;
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        cancelExtract = true;
        dropRefFrames();
        ui.removeCallbacksAndMessages(null);
        if (pose != null) pose.close();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        Ui.fitScreen(this);
        show(screen);
    }

    @Override
    public void onBackPressed() {
        if (screen == S_REPLAY || screen == S_COMPARE || screen == S_REF) show(S_LIST);
        else if (screen == S_LIST) show(S_CAM);
        else if (screen == S_CAM) show(S_PLACE);
        else super.onBackPressed();
    }

    private void applyOrientation() {
        int o;
        switch (prefs.getInt("orient", 0)) {
            case 1: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; break;
            case 2: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT; break;
            default: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER; break;
        }
        if (getRequestedOrientation() != o) setRequestedOrientation(o);
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    private boolean land() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void save() {
        prefs.edit().putBoolean("bat_rhb", rhb).putBoolean("plate_show", plateOn).putBoolean("bat_whole", wholeBat)
                .putInt("sw_speed", speedIdx).apply();
    }

    // ---------------------------------------------------------------- camera

    private void startCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 7);
            return;
        }
        if (resumed) {
            applyCamChoice();
            camera.start();
        }
    }

    /** 1.4.3: the batting camera's own speed and front or back, before it opens */
    private void applyCamChoice() {
        camera.setNormalMaxFps(camFps);
        camera.setFront(swFront);
    }

    /** the picture is a mirror (front camera): the drawing follows it, the words still read the right way */
    private boolean mirrorShown() {
        return camera.frontOpen();
    }

    private void mtext(Canvas c, String t, float x, float y, Paint pt) {
        if (!mirrorShown()) {
            c.drawText(t, x, y, pt);
            return;
        }
        Paint.Align a = pt.getTextAlign();
        c.save();
        c.scale(-1, 1, x, y);
        pt.setTextAlign(a == Paint.Align.LEFT ? Paint.Align.RIGHT : a == Paint.Align.RIGHT ? Paint.Align.LEFT : a);
        c.drawText(t, x, y, pt);
        pt.setTextAlign(a);
        c.restore();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        // 1.4.3: a touch during the slow look stops the trip back to the camera
        if (autoBack && screen == S_REPLAY && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            autoBack = false;
            toast("멈췄어요. '다시 스윙하기'로 카메라에 돌아가요");
        }
        return super.dispatchTouchEvent(e);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 7 && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
            if (screen == S_CAM && resumed) {
                applyCamChoice();
                camera.start();
            }
        } else if (code == 7) {
            toast("카메라를 쓸 수 있게 허용해 주세요");
        }
    }

    @Override
    public void onFrame(Image image) {
        long ts = image.getTimestamp();
        if (pose != null && pose.engine() != poseWanted) {
            pose.close(); // 1.3.4: the user changed the engine
            pose = null;
        }
        if (pose == null) {
            PoseHelper ph = new PoseHelper(this);
            ph.setBodyListener((t, body, aspect) -> onBody(t, body, aspect));
            pose = ph;
        }
        // whole-bat mode: the far end of the bat from the hands is the tip
        if (tracker.wholeBat && pose.handsAt != 0 && System.nanoTime() - pose.handsAt < 300_000_000L) {
            float[] b = unorient(pose.handP, pose.handQ);
            tracker.anchorU = b[0];
            tracker.anchorV = b[1];
        }
        pose.offer(image, camera.rot, ts);
        keepPicture(image, camera.rot);
        setBatSearch();
        boolean took = tracker.process(image, ts);
        if (took) {
            final float[] c = tracker.color();
            ui.post(() -> {
                prefs.edit().putFloat("bat_cy", c[0]).putFloat("bat_cu", c[1]).putFloat("bat_cv", c[2]).apply();
                toast("배트 색을 잡았어요");
                if (screen == S_CAM) show(S_CAM);
            });
        }
        if (tracker.found) {
            float[] pq = orient(tracker.u, tracker.v);
            tipP = pq[0];
            tipQ = pq[1];
            tipAt = ts;
        }
    }

    /** camera thread: the bat colour counts only near the batter's hands, or in his place before that */
    private void setBatSearch() {
        float[] A = batterArea();
        float kidH = Math.max(0.05f, A[2] - A[3]);           // in picture heights
        float longSide = Math.max(1f, liveAspect);            // the long side in picture heights
        float cp, cq, r;
        PoseHelper ph = pose;
        if (ph != null) {
            float sp = A[1] - A[0];
            ph.gateL = A[0] - 0.35f * sp;
            ph.gateR = A[1] + 0.35f * sp;
            ph.gateT = A[3] - 0.1f;
            ph.gateB = A[2] + 0.1f;
            ph.prefL = A[0];
            ph.prefR = A[1];
            ph.prefFeet = A[2];
            ph.prefHead = A[3];
            tracker.personCell = ph.personCell;
            tracker.personAt = ph.personAt;
        }
        if (batterOn && ph != null && ph.handsAt != 0 && System.nanoTime() - ph.handsAt < 300_000_000L) {
            cp = ph.handP;
            cq = ph.handQ;
            r = 0.6f * kidH; // 1.4.31: about a bat's length from the hands (was 0.85), so the floor is not searched
            float[] hb = unorient(cp, cq);
            tracker.handU = hb[0];
            tracker.handV = hb[1];
            tracker.handAt = ph.handsAt;
        } else {
            cp = (A[0] + A[1]) / 2;
            cq = (A[2] + A[3]) / 2;
            r = 0.95f * kidH;
        }
        float[] b = unorient(cp, cq);
        tracker.moveOnly = true; // 1.4.31: still colour (a yellow floor) is not the bat unless it is in the hands
        tracker.nearU = b[0];
        tracker.nearV = b[1];
        tracker.nearR = r / longSide;
    }

    private static float midOf(float[] b, int i, int j, int xy) {
        float a = b[i * 2 + xy], c = b[j * 2 + xy];
        if (Float.isNaN(a)) return c;
        if (Float.isNaN(c)) return a;
        return (a + c) / 2;
    }

    /**
     * 1.3.2: is this the batter? Picked up only when a person stands in the batter's place, upright,
     * with the feet seen near the floor line and about the guide's size. Once picked up he is kept
     * while his hips stay near the place (the feet can blur in the swing). Anyone else on the
     * picture (sitting on a sofa, walking by) is left out, so a still person never makes a swing.
     */
    private boolean followBatter(float[] b, float ts) {
        float[] A = batterArea();
        float span = A[1] - A[0], kidH = A[2] - A[3];
        float hx = midOf(b, SwingMath.LHIP, SwingMath.RHIP, 0), hy = midOf(b, SwingMath.LHIP, SwingMath.RHIP, 1);
        float sy = midOf(b, SwingMath.LSH, SwingMath.RSH, 1);
        boolean seen = !Float.isNaN(hx) && !Float.isNaN(sy);
        boolean inPlace = seen && hx >= A[0] - 0.15f * span && hx <= A[1] + 0.15f * span;
        boolean near = seen && hx >= A[0] - 0.35f * span && hx <= A[1] + 0.35f * span;
        float ay = Math.max(nz(b[SwingMath.LAN * 2 + 1]), nz(b[SwingMath.RAN * 2 + 1]));
        float ky = midOf(b, SwingMath.LKN, SwingMath.RKN, 1);
        boolean feetSeen = ay > 0;
        // 1.4.7: looser, so a batter is picked up more easily (feet may be cut off at the bottom of the picture,
        // the phone may stand a little nearer or farther than the guide); someone sitting still is left out
        boolean upright = sy < hy && (!feetSeen || (hy < ay && (Float.isNaN(ky) || (ky > hy && ky < ay))
                && (ky - hy > 0.06f * kidH || Float.isNaN(ky)))); // knees well below the hips: not sitting
        boolean feetOnLine = !feetSeen || (ay > A[2] - 0.3f && ay < A[2] + 0.25f);
        boolean small = feetSeen && ay - sy <= 0.30f * kidH, big = feetSeen && ay - sy >= 1.7f * kidH;
        boolean standing = inPlace && upright && feetOnLine && !small && !big;
        // 1.3.3: what is missing, in plain words, for the status line
        batterWhy = !seen ? "사람이 안 보여요" : !inPlace ? "회색 사람 안에 서 주세요"
                : !upright ? "앉거나 숙이면 안 세요. 똑바로 서 주세요"
                : small ? "사람이 작게 보여요. 폰 쪽으로 조금 다가와요" : big ? "사람이 크게 보여요. 폰에서 조금 멀어져요"
                : !feetOnLine ? "발을 회색 사람 발 높이에 맞춰 주세요" : "그대로 잠깐 서 있어요";
        if (!batterOn) {
            if (standing) {
                if (batterOkSince < 0) batterOkSince = ts;
                if (ts - batterOkSince >= 0.4f) {
                    batterOn = true;
                    batterLostAt = -1;
                }
            } else {
                batterOkSince = -1;
            }
        } else if (near) {
            batterLostAt = -1;
        } else {
            if (batterLostAt < 0) batterLostAt = ts;
            if (ts - batterLostAt > 0.6f) {
                batterOn = false;
                batterOkSince = -1;
                catcher.clear();
            }
        }
        batterState = batterOn ? 3 : standing ? 3 : inPlace ? 2 : seen ? 1 : 0;
        lastNear = near;
        return batterOn && near;
    }

    /** 1.4.7: the last person seen stood near the batter's place */
    private boolean lastNear;

    private static float nz(float v) {
        return Float.isNaN(v) ? -1 : v;
    }

    /** main thread: a new set of body points from the live camera */
    private void onBody(long t, float[] body, float aspect) {
        liveBody = body;
        liveAspect = aspect;
        if (screen != S_CAM) return;
        if (t0Nanos < 0) t0Nanos = t;
        // which clock the camera times use (for the rhythm beeps)
        long nowN = System.nanoTime();
        if (nowN - t < 0 || nowN - t > 600_000_000L) {
            long er = SystemClock.elapsedRealtimeNanos();
            if (er - t >= 0 && er - t < 600_000_000L) camClockOff = er - nowN;
        } else {
            camClockOff = 0;
        }
        float ts = (t - t0Nanos) / 1e9f;
        boolean follow = followBatter(body, ts);
        updateZone(body, t);
        if (!follow && !lastNear) return;
        catcher.autoOn = follow;
        float[] p = new float[body.length];
        for (int i = 0; i < SwingMath.JOINTS; i++) {
            p[i * 2] = body[i * 2] * aspect;  // picture-height units
            p[i * 2 + 1] = body[i * 2 + 1];
        }
        float[] tip = null;
        if (tracker.hasColor() && Math.abs(tipAt - t) < 45_000_000L && !Float.isNaN(tipP)) tip = new float[]{tipP * aspect, tipQ};
        SwingMath.Swing s = catcher.add(ts, p, tip, rhb);
        if (s != null) caught(s, "스윙을 찾았어요");
    }

    /**
     * 1.4.9: the strike zone from the batter's own body: the top halfway between shoulders and hips, the bottom
     * at the knees, kept steady (it follows only while the hands are still, so a swing does not pull it).
     * And the bat held level: the bat tip and the hands at about the same height.
     */
    private void updateZone(float[] b, long t) {
        float[] A = batterArea();
        float kidH = A[2] - A[3];
        float sy = midOf(b, SwingMath.LSH, SwingMath.RSH, 1), hy = midOf(b, SwingMath.LHIP, SwingMath.RHIP, 1);
        float ky = midOf(b, SwingMath.LKN, SwingMath.RKN, 1);
        float wx = midOf(b, SwingMath.LWR, SwingMath.RWR, 0), wy = midOf(b, SwingMath.LWR, SwingMath.RWR, 1);
        boolean still = !Float.isNaN(wx) && !Float.isNaN(prevWristX)
                && Math.abs(wx - prevWristX) + Math.abs(wy - prevWristY) < 0.012f;
        prevWristX = wx;
        prevWristY = wy;
        float top, bot;
        boolean fromBody = batterOn && !Float.isNaN(sy) && !Float.isNaN(hy) && !Float.isNaN(ky) && sy < hy && hy < ky;
        if (fromBody) {
            top = (sy + hy) / 2;
            bot = ky;
        } else {
            top = A[2] - 0.6f * kidH; // the guide person's zone, until the batter is seen
            bot = A[2] - 0.28f * kidH;
        }
        if (Float.isNaN(zoneT)) {
            zoneT = top;
            zoneB = bot;
        } else if (fromBody ? still : !batterOn) {
            float k = fromBody ? 0.1f : 0.3f;
            zoneT += k * (top - zoneT);
            zoneB += k * (bot - zoneB);
        }
        float zh = zoneB - zoneT, bar = Float.NaN;
        if (batterOn && zh > 0.02f && !Float.isNaN(wy)) {
            boolean tip = tracker.hasColor() && tracker.found && !Float.isNaN(tipQ) && Math.abs(tipAt - t) < 100_000_000L;
            if (tip) {
                if (Math.abs(tipQ - wy) < 0.35f * zh) bar = (tipQ + wy) / 2;
            } else if (!tracker.hasColor()) {
                bar = wy; // no bat colour yet: the hands
            }
            if (bar < zoneT - 0.7f * zh || bar > zoneB + 0.7f * zh) bar = Float.NaN;
        }
        liveBar = bar;
    }

    /** the bat's height at the contact frame, in picture heights (tip and hands), NaN = not seen */
    private static float contactHeight(SwingMath.Swing s, int k) {
        float hy = SwingMath.mid(SwingMath.y(s, k, SwingMath.LWR), SwingMath.y(s, k, SwingMath.RWR));
        float ty = s.tip != null && k < s.tip.length && s.tip[k] != null && s.tip[k].length > 1 ? s.tip[k][1] : Float.NaN;
        if (Float.isNaN(ty)) return hy;
        if (Float.isNaN(hy)) return ty;
        return (hy + ty) / 2;
    }

    /**
     * 1.4.28: the bat's height where the swing comes lowest around the contact moment (0.25 s before to 0.15 s after).
     * The hands drop from the ready spot to the ball and rise again after it, so the lowest point is where the ball
     * is met; one fastest picture alone was often a little late, with the hands already rising. The second lowest
     * point is taken, so one wrong point (a knee read as a wrist) does not count.
     */
    private static float hitHeight(SwingMath.Swing s, int k) {
        float lo1 = Float.NaN, lo2 = Float.NaN;
        for (int f = 0; f < s.n(); f++) {
            float dt = s.t[f] - s.t[k];
            if (dt < -0.25f || dt > 0.15f) continue;
            float q = contactHeight(s, f);
            if (Float.isNaN(q)) continue;
            if (Float.isNaN(lo1) || q > lo1) {
                lo2 = lo1;
                lo1 = q;
            } else if (Float.isNaN(lo2) || q > lo2) lo2 = q;
        }
        if (!Float.isNaN(lo2)) return lo2;
        return Float.isNaN(lo1) ? contactHeight(s, k) : lo1;
    }

    /** what the game says about this swing (null in free swinging) */
    private String drillResult(SwingMath.Swing s) {
        if (drill == DRILL_TEE) {
            int k = s.contact;
            String want = ROW[teeRow];
            if (k < 0 || k >= s.n()) return "티 배팅 · 목표 " + want + " · 맞는 때를 못 찾았어요";
            float q = hitHeight(s, k), zh = zoneB - zoneT;
            if (Float.isNaN(q) || Float.isNaN(zh) || zh <= 0) return "티 배팅 · 목표 " + want + " · 배트 높이를 못 봤어요";
            float h = (zoneB - q) / zh;
            int row = h < 0 ? -1 : h < 1 / 3f ? 0 : h < 2 / 3f ? 1 : h <= 1 ? 2 : 3;
            String got = row < 0 ? "존보다 낮은 곳" : row > 2 ? "존보다 높은 곳" : ROW[row];
            String lv = TEE_LV[teeLv];
            String head = "티 배팅 · " + lv + " · 목표 " + want + " · ";
            // 1.4.28: how far from the middle of the yellow row (one row = 1/3 of the zone)
            float mid = (teeRow + 0.5f) / 3f, off = Math.abs(h - mid);
            String higher = h < mid ? "조금 더 높게!" : "조금 더 낮게!";
            boolean inRowWide = off <= 1 / 6f + 1 / 12f; // the yellow row and a quarter row above and below
            String r;
            if (teeLv == 0) {
                // easy: through the zone (and a fifth of it above and below) is a hit; the yellow row is the bonus
                if (inRowWide) r = head + "딱 맞았어요! 목표 칸까지";
                else if (h >= -0.2f && h <= 1.2f) r = head + "맞았어요! " + got + "을 지나갔어요";
                else r = head + got + "을 지나갔어요. " + higher;
            } else if (teeLv == 2) {
                // hard: inside the yellow row itself
                r = off <= 1 / 6f ? head + "딱 맞았어요!" : head + got + "을 지나갔어요. " + higher;
            } else {
                // normal: the yellow row, with a little room above and below
                r = inRowWide ? head + "딱 맞았어요!" : head + got + "을 지나갔어요. " + higher;
            }
            int next = (teeRow + 1 + (int) (Math.random() * 2)) % 3; // a different height next time
            teeRow = next;
            return r;
        }
        if (drill == DRILL_RHYTHM) {
            int k = s.contact;
            if (beatNano == 0 || k < 0 || k >= s.n() || t0Nanos < 0) return "리듬 타격 · 소리에 맞춘 스윙을 못 찾았어요";
            float beat = (beatNano + camClockOff - t0Nanos) / 1e9f;
            float d = s.t[k] - beat;
            if (d < -1.2f || d > 2.5f) return "리듬 타격 · 소리에 맞춘 스윙이 아니었어요. 서서 기다리면 소리가 나요";
            String sec = String.format(Locale.US, "%.2f초", Math.abs(d));
            if (Math.abs(d) <= 0.05f) return "리듬 타격 · 딱 맞았어요! (" + sec + (d < 0 ? " 빨랐어요)" : " 늦었어요)");
            return "리듬 타격 · '삐익'보다 " + sec + (d < 0 ? " 빨랐어요" : " 늦었어요");
        }
        return null;
    }

    /** rhythm: called from the screen tick; starts '삐, 삐, 삐익' when the batter stands ready */
    private void rhythmTick() {
        if (screen != S_CAM || drill != DRILL_RHYTHM || !resumed) {
            if (beatsStartNano != 0) stopBeats();
            return;
        }
        long now = System.nanoTime();
        if (beatsStartNano != 0 || !batterOn) return;
        if (now - lastSwingNano < 2_500_000_000L) return;
        if (beatNano != 0 && now - beatNano < 4_500_000_000L) return;
        beatsStartNano = now;
        beep(false);
        ui.postDelayed(beep2, 700);
        ui.postDelayed(beep3, 1400);
    }

    private final Runnable beep2 = () -> beep(false);
    private final Runnable beep3 = () -> {
        beatNano = System.nanoTime();
        beep(true);
        beatsStartNano = 0;
    };

    private void stopBeats() {
        ui.removeCallbacks(beep2);
        ui.removeCallbacks(beep3);
        beatsStartNano = 0;
    }

    private void beep(boolean longOne) {
        try {
            if (beeper == null) beeper = new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100);
            beeper.startTone(longOne ? android.media.ToneGenerator.TONE_DTMF_D : android.media.ToneGenerator.TONE_DTMF_1, longOne ? 450 : 130);
        } catch (RuntimeException e) {
            beeper = null;
        }
    }

    private String drillLine(int d, int row) {
        if (d == DRILL_TEE) return "티 배팅 · " + TEE_LV[teeLv] + " · 목표: " + ROW[row] + (teeLv == 0 ? " (존 안이면 맞아요, 빨간 칸이면 딱!)" : teeLv == 2 ? " (빨간 칸 안으로 쳐요)" : " (빨간 칸 높이로 쳐요)");
        if (d == DRILL_RHYTHM) return "리듬 타격 · 삐, 삐, 삐익! '삐익'에 맞춰 쳐요";
        return "";
    }

    /** 1.4.28: tee batting easy: a normal-speed swing counts (2/3 of the usual hand speed, one fast picture is enough) */
    private void applySwingSpeed() {
        boolean easy = drill == DRILL_TEE && teeLv == 0;
        catcher.trigger = easy ? 2.4f : 3.6f;
        catcher.minRun = easy ? 1 : 2;
    }

    private void setDrill(int d) {
        drill = d;
        applySwingSpeed();
        prefs.edit().putInt("sw_drill", d).apply();
        stopBeats();
        beatNano = 0;
        if (drillBs != null) for (int i = 0; i < drillBs.length; i++) Ui.setChoice(drillBs[i], i == d);
        if (teeLvRow != null) teeLvRow.setVisibility(d == DRILL_TEE ? View.VISIBLE : View.GONE);
        showDrillLine();
        if (live != null) live.invalidate();
    }

    /** 1.4.30: 45° or side; only the drawing and the swing's mark change, judging stays the same */
    private void setSide(boolean side) {
        sideView = side;
        prefs.edit().putBoolean("sw_side", side).apply();
        if (viewBs != null) for (int i = 0; i < viewBs.length; i++) Ui.setChoice(viewBs[i], (i == 1) == side);
        if (live != null) live.invalidate();
        toast(side ? "측면: 폰을 홈플레이트 건너편, 타자 가슴 쪽에 두세요" : "45°: 폰을 타자 앞쪽 대각선, 투수 쪽에 두세요");
    }

    private void setTeeLv(int lv) {
        teeLv = lv;
        prefs.edit().putInt("sw_teeLv", lv).apply();
        applySwingSpeed();
        if (teeLvBs != null) for (int i = 0; i < teeLvBs.length; i++) Ui.setChoice(teeLvBs[i], i == lv);
        showDrillLine();
        if (live != null) live.invalidate();
    }

    private void showDrillLine() {
        if (drillTv == null) return;
        drillTv.setText(drillLine(drill, teeRow));
        drillTv.setVisibility(drill == DRILL_FREE ? View.GONE : View.VISIBLE);
    }

    /** a swing to show: found by itself, or the last seconds asked for with '방금 것 보기' */
    private void caught(SwingMath.Swing s, String msg) {
        s.when = System.currentTimeMillis();
        s.side = sideView; // 1.4.30: which angle it was filmed from
        lastSwingNano = System.nanoTime();
        // 1.4.29: kept for the replay: the zone, where the bat went lowest and the target row (before it moves on)
        s.zt = zoneT;
        s.zb = zoneB;
        s.hitQ = s.contact >= 0 && s.contact < s.n() ? hitHeight(s, s.contact) : Float.NaN;
        s.teeRow = drill == DRILL_TEE ? teeRow : -1;
        s.drill = drillResult(s);
        if (s.drill != null) msg = s.drill;
        attachVideo(s);
        today.add(s);
        saveToday();
        // 1.4.7: the pictures stay in memory for the last few swings only (the best one too)
        int kept = 0;
        for (int i = today.size() - 1; i >= 0; i--) {
            SwingMath.Swing o = today.get(i);
            if (o.vid == null) continue;
            if (++kept > 3 && o != best) o.vid = null;
        }
        shown = s;
        toast(msg);
        autoBack = camera.frontOpen();
        autoLoops = 0;
        show(S_REPLAY);
    }

    /** 1.4.7: '방금 것 보기': the last seconds as a swing, even when it was not caught by itself */
    private void showLastSeconds() {
        SwingMath.Swing s = catcher.lastSeconds(rhb);
        if (s == null) {
            toast("방금 몇 초 동안 사람이 잘 안 보였어요. 회색 사람 안에 서서 다시 해 보세요");
            return;
        }
        caught(s, "방금 휘두른 것을 보여 드려요");
    }

    // ---------------------------------------------------------------- 1.4.7: the camera pictures of the last seconds

    private static final int VID_H = 216, VID_N = 110;
    private final Bitmap[] vidRing = new Bitmap[VID_N];
    private final long[] vidTs = new long[VID_N];
    private int vidHead;
    private long vidLastTs;
    private int[] vidPx;
    private final Object vidLock = new Object();

    /** camera thread: a small upright copy of the picture (about 30 a second), for showing a caught swing on its video */
    private void keepPicture(android.media.Image image, int rot) {
        if (screen != S_CAM) return;
        long ts = image.getTimestamp();
        if (ts - vidLastTs < 30_000_000L && ts > vidLastTs) return;
        try {
            int iw = image.getWidth(), ih = image.getHeight();
            boolean side = rot == 90 || rot == 270;
            float asp = side ? ih / (float) iw : iw / (float) ih;
            int oh = VID_H, ow = Math.max(2, Math.round(VID_H * asp));
            android.media.Image.Plane[] pl = image.getPlanes();
            java.nio.ByteBuffer Y = pl[0].getBuffer(), U = pl[1].getBuffer(), V = pl[2].getBuffer();
            int ys = pl[0].getRowStride(), yp = pl[0].getPixelStride();
            int us = pl[1].getRowStride(), up = pl[1].getPixelStride(), vs = pl[2].getRowStride(), vp = pl[2].getPixelStride();
            if (vidPx == null || vidPx.length != ow * oh) vidPx = new int[ow * oh];
            int[] px = vidPx;
            for (int oy = 0; oy < oh; oy++) {
                float q = (oy + 0.5f) / oh;
                for (int ox = 0; ox < ow; ox++) {
                    float pp = (ox + 0.5f) / ow, u, v;
                    switch (rot) {
                        case 90: u = q; v = 1 - pp; break;
                        case 180: u = 1 - pp; v = 1 - q; break;
                        case 270: u = 1 - q; v = pp; break;
                        default: u = pp; v = q;
                    }
                    int x = Math.min(iw - 1, (int) (u * iw)), y = Math.min(ih - 1, (int) (v * ih));
                    int yy = (Y.get(y * ys + x * yp) & 0xFF) - 16;
                    int cx = x >> 1, cy = y >> 1;
                    int uu = (U.get(cy * us + cx * up) & 0xFF) - 128, vv = (V.get(cy * vs + cx * vp) & 0xFF) - 128;
                    int y1 = 1192 * Math.max(0, yy);
                    int r = (y1 + 1634 * vv) >> 10, g = (y1 - 833 * vv - 400 * uu) >> 10, b = (y1 + 2066 * uu) >> 10;
                    r = r < 0 ? 0 : r > 255 ? 255 : r;
                    g = g < 0 ? 0 : g > 255 ? 255 : g;
                    b = b < 0 ? 0 : b > 255 ? 255 : b;
                    px[oy * ow + ox] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
            synchronized (vidLock) {
                Bitmap bm = vidRing[vidHead];
                if (bm == null || bm.getWidth() != ow || bm.getHeight() != oh) {
                    if (bm != null) bm.recycle();
                    bm = Bitmap.createBitmap(ow, oh, Bitmap.Config.RGB_565);
                    vidRing[vidHead] = bm;
                }
                bm.setPixels(px, 0, ow, 0, 0, ow, oh);
                vidTs[vidHead] = ts;
                vidHead = (vidHead + 1) % VID_N;
            }
            vidLastTs = ts;
        } catch (Throwable ignored) {
            // a picture that could not be read is simply not kept
        }
    }

    /** main thread: copies of the kept pictures nearest to each moment of the swing */
    private void attachVideo(SwingMath.Swing s) {
        if (t0Nanos < 0 || s.n() == 0) return;
        try {
            Bitmap[] out = new Bitmap[s.n()];
            java.util.HashMap<Integer, Bitmap> copies = new java.util.HashMap<Integer, Bitmap>();
            int got = 0;
            synchronized (vidLock) {
                for (int i = 0; i < s.n(); i++) {
                    long want = t0Nanos + (long) (s.t[i] * 1e9);
                    int k = -1;
                    long bestD = 45_000_000L;
                    for (int j = 0; j < VID_N; j++) {
                        if (vidRing[j] == null) continue;
                        long d = Math.abs(vidTs[j] - want);
                        if (d < bestD) {
                            bestD = d;
                            k = j;
                        }
                    }
                    if (k >= 0) {
                        Bitmap c = copies.get(k); // the same picture for two points is kept once
                        if (c == null) {
                            c = vidRing[k].copy(Bitmap.Config.RGB_565, false);
                            copies.put(k, c);
                        }
                        out[i] = c;
                        got++;
                    }
                }
            }
            if (got >= Math.max(3, s.n() / 3)) {
                s.vid = out;
                s.vidAspect = liveAspect;
            }
        } catch (Throwable e) {
            s.vid = null;
        }
    }

    @Override
    public void onFps(float fps, int targetFps) {
    }

    @Override
    public void onCameraError(String message) {
        toast(message);
    }

    @Override
    public void onMapChanged() {
        live.invalidate();
    }

    @Override
    public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long timestamp) {
    }

    @Override
    public void onHighSpeedFailed(String why) {
    }

    private float[] orient(float u, float v) {
        switch (camera.rot) {
            case 90: return new float[]{1 - v, u};
            case 180: return new float[]{1 - u, 1 - v};
            case 270: return new float[]{v, 1 - u};
            default: return new float[]{u, v};
        }
    }

    private float[] unorient(float p, float q) {
        switch (camera.rot) {
            case 90: return new float[]{q, 1 - p};
            case 180: return new float[]{1 - p, 1 - q};
            case 270: return new float[]{1 - q, p};
            default: return new float[]{p, q};
        }
    }

    // ---------------------------------------------------------------- saving (this phone only)

    private File dir() {
        File d = new File(getFilesDir(), "swing");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private File todayFile() {
        return new File(dir(), "day-" + new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()) + ".txt");
    }

    private void loadSwings() {
        File tf = todayFile();
        File[] all = dir().listFiles();
        if (all != null) for (File f : all) {
            // only today's swings are kept (the best swing and the reference have their own files)
            if (f.getName().startsWith("day-") && !f.getName().equals(tf.getName())) f.delete();
        }
        today.clear();
        for (String l : readLines(tf)) {
            SwingMath.Swing s = SwingMath.fromLine(l);
            if (s != null) today.add(s);
        }
        List<String> b = readLines(new File(dir(), "best.txt"));
        best = b.isEmpty() ? null : SwingMath.fromLine(b.get(0));
        loadRefs(); // 1.4.0: several references, each with its saved skeleton
    }

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<String>();
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) if (l.length() > 0) out.add(l);
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void writeLines(File f, List<String> lines) {
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8")) {
            for (String l : lines) w.write(l + "\n");
        } catch (Exception ignored) {
        }
    }

    private void saveToday() {
        List<String> l = new ArrayList<String>();
        for (SwingMath.Swing s : today) l.add(SwingMath.toLine(s));
        writeLines(todayFile(), l);
    }

    private void saveBest() {
        File f = new File(dir(), "best.txt");
        if (best == null) f.delete();
        else {
            List<String> l = new ArrayList<String>();
            l.add(SwingMath.toLine(best));
            writeLines(f, l);
        }
    }

    private void saveRef() {
        if (refSel == null || ref == null || refSel.s != ref) return;
        List<String> l = new ArrayList<String>();
        l.add(SwingMath.toLine(ref));
        writeLines(refFile(refSel.id), l);
    }

    /** after start or contact was moved by hand */
    private void saveSwing(SwingMath.Swing s) {
        if (s == ref) {
            saveRef();
            return;
        }
        if (today.contains(s)) saveToday();
        if (best != null && (s == best || s.when == best.when)) {
            if (s != best) {
                best.start = s.start;
                best.contact = s.contact;
                best.end = s.end;
            }
            saveBest();
            for (SwingMath.Swing o : today) if (o.when == best.when && o != s) {
                o.start = s.start;
                o.contact = s.contact;
                o.end = s.end;
                saveToday();
            }
        }
    }

    private boolean isBest(SwingMath.Swing s) {
        return best != null && s != null && s.when == best.when && !s.ref;
    }

    // ---------------------------------------------------------------- screens

    private void show(int s) {
        if (s != screen) Ui.forgetScroll("sw"); // 1.4.2: another screen starts from the top; a button press keeps the place
        if (s != S_REPLAY) autoBack = false;
        screen = s;
        hideBars();
        if (s != S_REF && s != S_COMPARE) dropRefFrames();
        else refBox = null;
        ownBoxes.clear();
        holdAtT = Float.NaN;
        views.clear();
        seek = null;
        playB = null;
        progTv = null;
        progBar = null;
        boolean cam = s == S_CAM;
        camBox.setVisibility(cam ? View.VISIBLE : View.GONE);
        if (cam) {
            applySwingSpeed();
            catcher.clear();
            t0Nanos = -1;
            startCamera();
        } else camera.stop();
        View v;
        switch (s) {
            case S_CAM: v = camScreen(); break;
            case S_REPLAY: v = replayScreen(); break;
            case S_COMPARE: v = compareScreen(); break;
            case S_LIST: v = listScreen(); break;
            case S_REF: v = refScreen(); break;
            default: v = placeScreen(); break;
        }
        page.removeAllViews();
        page.addView(v, new FrameLayout.LayoutParams(-1, -1));
        Ui.tidy(v);
    }

    private LinearLayout topBar(String title) {
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        int ib = land() ? 44 : 48; // 1.3.0: lying down the bar is a little lower so the page fits
        top.setPadding(Ui.dp(8), Ui.dp(land() ? 2 : 6), Ui.dp(8), Ui.dp(land() ? 2 : 6));
        top.addView(Ui.roundIcon(this, Icon.HOME, "홈으로", v -> finish()), new LinearLayout.LayoutParams(Ui.dp(ib), Ui.dp(ib)));
        TextView tt = Ui.text(this, title, 16, Ui.TEXT, true);
        tt.setSingleLine(true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        tp.leftMargin = Ui.dp(10);
        top.addView(tt, tp);
        top.addView(Ui.roundIcon(this, Icon.INFO, "스윙 연습 설명", v -> showHelp()), new LinearLayout.LayoutParams(Ui.dp(ib), Ui.dp(ib)));
        return top;
    }

    private LinearLayout chips(String label, String[] names, int sel, Ui.IntPick pick) {
        Button[] bs = new Button[names.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            bs[i] = Ui.choice(this, names[i], i == sel, v -> pick.pick(k));
        }
        return Ui.cell(this, label, bs);
    }

    private TextView hint(String s) {
        return Ui.text(this, s, 12, Ui.SUB2, false);
    }

    private LinearLayout panel() {
        LinearLayout c = Ui.vbox(this);
        c.setBackground(Ui.round(Ui.PANEL, Ui.LINE, 12, 1));
        c.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        return c;
    }

    /** tag of the main buttons that go under the left column when lying down */
    private static final String MAIN = "w2main";

    private static View main(View v) {
        v.setTag(MAIN);
        return v;
    }

    /** screen body: portrait = one column; landscape = left and right columns */
    private View frame(String title, View left, View right, boolean scrollRight) {
        LinearLayout outer = Ui.vbox(this);
        outer.setBackgroundColor(Ui.BG);
        outer.addView(topBar(title));
        LinearLayout body = new LinearLayout(this);
        body.setPadding(Ui.dp(12), 0, Ui.dp(12), Ui.dp(10));
        if (land()) {
            body.setOrientation(LinearLayout.HORIZONTAL);
            // 1.3.0: lying down, the main buttons at the end of the right column go under the left
            // column instead, so the right column fits the screen without scrolling
            if (right instanceof LinearLayout && left instanceof LinearLayout) {
                LinearLayout rl = (LinearLayout) right;
                int k = rl.getChildCount();
                while (k > 0 && MAIN.equals(rl.getChildAt(k - 1).getTag())) k--;
                java.util.List<View> moved = new java.util.ArrayList<>();
                while (rl.getChildCount() > k) {
                    View m = rl.getChildAt(k);
                    rl.removeViewAt(k);
                    moved.add(m);
                }
                for (View m : moved) ((LinearLayout) left).addView(m, m.getLayoutParams()); // same size and gap as before
            }
            body.addView(left, new LinearLayout.LayoutParams(0, -1, 1));
            View r = right;
            if (scrollRight) {
                ScrollView sv = new ScrollView(this);
                sv.setFillViewport(true);
                sv.addView(right);
                Ui.keepScroll(sv, "sw" + screen + "L");
                r = sv;
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(340), -1);
            rp.leftMargin = Ui.dp(12);
            body.addView(r, rp);
        } else {
            body.setOrientation(LinearLayout.VERTICAL);
            body.addView(left, new LinearLayout.LayoutParams(-1, 0, 1));
            if (scrollRight && right instanceof LinearLayout) {
                // 1.4.0: standing up, the controls scroll in at most about 4 tenths of the screen, so the
                // picture keeps its room; the main buttons stay under them, always in view
                LinearLayout rl = (LinearLayout) right;
                int k = rl.getChildCount();
                while (k > 0 && MAIN.equals(rl.getChildAt(k - 1).getTag())) k--;
                java.util.List<View> moved = new java.util.ArrayList<>();
                while (rl.getChildCount() > k) {
                    View m = rl.getChildAt(k);
                    rl.removeViewAt(k);
                    moved.add(m);
                }
                final int cap = Math.round(getResources().getDisplayMetrics().heightPixels * (moved.isEmpty() ? 0.46f : 0.38f));
                ScrollView sv = new ScrollView(this) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        int mode = View.MeasureSpec.getMode(h), size = View.MeasureSpec.getSize(h);
                        int lim = mode == View.MeasureSpec.UNSPECIFIED ? cap : Math.min(cap, size);
                        super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(lim, View.MeasureSpec.AT_MOST));
                    }
                };
                sv.addView(right);
                Ui.keepScroll(sv, "sw" + screen + "P");
                body.addView(sv, Ui.lpTop(-1, -2, 8));
                for (View m : moved) body.addView(m, m.getLayoutParams());
            } else if (right.getClass() == View.class) {
                // an empty right side takes no room (a bare View would fill the rest and hide the left)
            } else body.addView(right, Ui.lpTop(-1, -2, 8));
        }
        outer.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        return outer;
    }

    // ---------------------------------------------------------------- 1. placing the phone

    private View placeScreen() {
        LinearLayout left = Ui.vbox(this);
        left.addView(new PlaceView(), new LinearLayout.LayoutParams(-1, 0, 1));
        left.addView(hint((sideView
                ? "측면: 폰은 홈플레이트 건너편, 타자 가슴 쪽 정면으로 약 3m, 가슴 높이에 가로로 세워요. TV 타격 연습 자리와 같아요. "
                : "폰은 타자 앞쪽 대각선, 투수 쪽으로 45도 방향 약 3m, 가슴 높이에 가로로 세워요. "
                + "TV 타격 연습 자리(홈플레이트 건너편 정면)와는 달라요. ")
                + "TV는 없어도 되고, 공 없이 빈 스윙으로 해요."
                + (swFront ? " 앞 카메라는 폰 화면이 나를 보게 세워요. 내 모습이 거울처럼 보여요." : "")), Ui.lpTop(-1, -2, 6));
        LinearLayout right = Ui.vbox(this);
        LinearLayout cHand = chips("타자", new String[]{"우타", "좌타"}, rhb ? 0 : 1, i -> {
            rhb = i == 0;
            save();
            show(S_PLACE);
        });
        // 1.4.30: the phone's angle
        LinearLayout cView = chips("폰 각도", new String[]{"45° 대각선", "측면 (가슴 쪽)"}, sideView ? 1 : 0, i -> {
            sideView = i == 1;
            prefs.edit().putBoolean("sw_side", sideView).apply();
            show(S_PLACE);
        });
        LinearLayout cSlow = chips("느린 다시보기", new String[]{"0.25배", "0.5배", "1배"}, speedIdx, i -> {
            speedIdx = i;
            save();
            show(S_PLACE);
        });
        LinearLayout cBat = chips("배트 보기", new String[]{"전체 색", "끝 테이프"}, wholeBat ? 0 : 1, i -> {
            wholeBat = i == 0;
            tracker.wholeBat = wholeBat;
            save();
            show(S_PLACE);
        });
        LinearLayout cPlate = chips("플레이트 보이기", new String[]{"켬", "끔"}, plateOn ? 0 : 1, i -> {
            plateOn = i == 0;
            save();
            show(S_PLACE);
        });
        // 1.4.3: front camera to see yourself; the camera's speed (the same setting as TV batting)
        LinearLayout cCam = chips("카메라", new String[]{"뒤 카메라", "앞 카메라"}, swFront ? 1 : 0, i -> {
            swFront = i == 1;
            prefs.edit().putBoolean("sw_front", swFront).apply();
            show(S_PLACE);
        });
        LinearLayout cFps = chips("카메라 속도", new String[]{"보통 30", "60"}, camFps >= 60 ? 1 : 0, i -> {
            camFps = i == 1 ? 60 : 30;
            prefs.edit().putInt("batcam_fps", camFps).apply();
            show(S_PLACE);
        });
        // 1.3.4: which person engine (new MediaPipe / old ML Kit), to compare on the phone
        LinearLayout cEngine = chips("사람 인식", PoseHelper.ENGINE_NAMES_UI, PoseHelper.wanted(this) == 1 ? 0 : 1, i -> {
            poseWanted = i == 0 ? 1 : 0;
            prefs.edit().putInt(PoseHelper.PREF, poseWanted).apply();
            show(S_PLACE);
        });
        if (land()) {
            // lying down: two to a row so the column fits without scrolling
            right.addView(Ui.row(this, 8, cHand, cView));
            right.addView(Ui.row(this, 8, cCam, cFps), Ui.lpTop(-1, -2, 8));
            right.addView(Ui.row(this, 8, cSlow, cEngine), Ui.lpTop(-1, -2, 8));
            right.addView(Ui.row(this, 8, cBat, cPlate), Ui.lpTop(-1, -2, 8));
        } else {
            right.addView(cHand);
            right.addView(cView, Ui.lpTop(-1, -2, 8));
            right.addView(cCam, Ui.lpTop(-1, -2, 8));
            right.addView(cFps, Ui.lpTop(-1, -2, 8));
            right.addView(cSlow, Ui.lpTop(-1, -2, 8));
            right.addView(cBat, Ui.lpTop(-1, -2, 8));
            right.addView(cPlate, Ui.lpTop(-1, -2, 8));
            right.addView(cEngine, Ui.lpTop(-1, -2, 8));
        }
        right.addView(main(Ui.longButton(this, "다음: 카메라 보기", false, v -> show(S_CAM))), Ui.lpTop(-1, -2, 12));
        return frame("스윙 연습: 폰 놓기", left, right, true);
    }

    /** the top view: batter, plate, pitcher side, where the phone goes */
    private final class PlaceView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        PlaceView() {
            super(SwingActivity.this);
            setContentDescription(sideView ? "위에서 본 배치도: 스윙 연습 폰은 홈플레이트 건너편, 타자 가슴 쪽 정면, 약 3미터"
                    : "위에서 본 배치도: 스윙 연습 폰은 타자 앞쪽 대각선, 투수 쪽으로 45도, 약 3미터");
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = Math.min(getWidth() / 300f, getHeight() / 210f);
            c.save();
            c.translate((getWidth() - 300 * s) / 2, (getHeight() - 210 * s) / 2);
            c.scale(s, s);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.PANEL);
            c.drawRoundRect(new RectF(0, 0, 300, 210), 12, 12, p);
            float t = rhb ? 1 : -1, cx = 150, by = 58, py = 92;
            p.setTextSize(11);
            p.setColor(Ui.SUB);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1);
            p.setPathEffect(new DashPathEffect(new float[]{2, 5}, 0));
            c.drawLine(cx - t * 120, py, cx + t * 120, py, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(t > 0 ? Paint.Align.RIGHT : Paint.Align.LEFT);
            c.drawText(t > 0 ? "투수 쪽 →" : "← 투수 쪽", cx + t * 118, py - 6, p);
            p.setTextAlign(t > 0 ? Paint.Align.LEFT : Paint.Align.RIGHT);
            c.drawText("포수 쪽", cx - t * 118, py - 6, p);
            // plate: flat edge toward the pitcher, point toward the catcher
            float f = cx + t * 10, bk = cx - t * 10;
            Path pl = new Path();
            pl.moveTo(f, py - 10);
            pl.lineTo(f, py + 10);
            pl.lineTo(cx, py + 10);
            pl.lineTo(bk, py);
            pl.lineTo(cx, py - 10);
            pl.close();
            p.setColor(0xB3E8EDF3);
            c.drawPath(pl, p);
            // batter
            p.setColor(Ui.YELLOW);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3);
            c.drawOval(new RectF(cx - 24, by - 8, cx + 24, by + 8), p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx, by, 7, p);
            p.setColor(Ui.TEXT);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("타자 (" + (rhb ? "우타" : "좌타") + ")", cx - t * 34, by - 14, p);
            if (sideView) {
                // 1.4.30: side: straight across the plate, at the chest (the TV batting spot)
                float phx = cx, phy = 172;
                p.setColor(0x1A6FB3FF);
                Path cone = new Path();
                cone.moveTo(phx, phy);
                cone.lineTo(cx - 44, by - 26);
                cone.lineTo(cx + 44, by - 26);
                cone.close();
                c.drawPath(cone, p);
                p.setColor(0xFF6FB3FF);
                p.setStyle(Paint.Style.STROKE);
                p.setPathEffect(new DashPathEffect(new float[]{4, 4}, 0));
                c.drawLine(cx, by + 10, phx, phy - 8, p);
                p.setPathEffect(null);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.TEXT);
                p.setTextSize(11);
                p.setTextAlign(Paint.Align.LEFT);
                c.drawText("약 3m · 측면", cx + 8, by + 90, p);
                p.setColor(0xFF6FB3FF);
                c.drawRoundRect(new RectF(phx - 16, phy - 6, phx + 16, phy + 6), 3, 3, p);
                p.setColor(Ui.TEXT);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(10);
                c.drawText("스윙 연습 폰 (TV 타격 연습 자리와 같아요)", phx, phy + 22, p);
                c.restore();
                return;
            }
            // TV batting phone spot stays
            p.setColor(0xFF6B7685);
            p.setStyle(Paint.Style.STROKE);
            p.setPathEffect(new DashPathEffect(new float[]{3, 3}, 0));
            c.drawRoundRect(new RectF(cx - 20, 178, cx + 20, 192), 3, 3, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(10);
            c.drawText("TV 타격 연습 폰 자리 (그대로)", cx, 204, p);
            // swing phone on the diagonal
            float phx = cx + t * 82, phy = by + 82;
            p.setColor(0x1A6FB3FF);
            Path cone = new Path();
            cone.moveTo(phx, phy);
            cone.lineTo(cx - t * 26, by - 30);
            cone.lineTo(cx + t * 40, by + 40);
            cone.close();
            c.drawPath(cone, p);
            p.setColor(0xFF6FB3FF);
            p.setStyle(Paint.Style.STROKE);
            p.setPathEffect(new DashPathEffect(new float[]{4, 4}, 0));
            c.drawLine(cx + t * 8, by + 8, phx - t * 8, phy - 8, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.TEXT);
            p.setTextSize(11);
            p.setTextAlign(t > 0 ? Paint.Align.LEFT : Paint.Align.RIGHT);
            c.drawText("약 3m · 45°", cx + t * 58, by + 52, p);
            c.save();
            c.rotate(t * -45, phx, phy);
            p.setColor(0xFF6FB3FF);
            c.drawRoundRect(new RectF(phx - 16, phy - 6, phx + 16, phy + 6), 3, 3, p);
            c.restore();
            p.setColor(Ui.TEXT);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("스윙 연습 폰", phx, phy + 24, p);
            c.restore();
        }
    }

    // ---------------------------------------------------------------- 2. waiting for a swing

    private TextView camInfo;

    private View camScreen() {
        boolean land = land();
        FrameLayout f = new FrameLayout(this);
        LinearLayout top = topBar("스윙 기다리는 중");
        top.setBackgroundColor(0xE60E1116);
        if (land) {
            // 1.4.28: lying down the top bar sits over the strip only, so the picture gets the whole height
            top.setBackground(Ui.round(0xE60E1116, Ui.LINE, 14, 1));
            ((TextView) top.getChildAt(1)).setTextSize(13);
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(Ui.dp(CAM_STRIP), -2, Gravity.TOP | Gravity.END);
            tl.setMargins(0, Ui.dp(8), Ui.dp(8), 0);
            f.addView(top, tl);
        } else {
            f.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        }
        // 1.3.1: the words and buttons sit beside the camera picture (a strip on the right lying
        // down, a band at the bottom standing up), and the picture gets smaller to make room,
        // so nothing covers the gray person or the plate drawing
        camInfo = Ui.text(this, "", swFront ? 16 : 13, Ui.YELLOW, true); // 1.4.3: bigger with the front camera (read from afar)
        // 1.3.3: a fixed number of lines (what is missing, then why the last movement did or did not count)
        camInfo.setLineSpacing(0, 1f);
        camInfo.setMinLines(land ? 3 : 2); // 1.4.9: lying down 3 lines, to make room for the game buttons
        camInfo.setMaxLines(land ? 3 : 2);
        camInfo.setEllipsize(android.text.TextUtils.TruncateAt.END);

        LinearLayout bar = Ui.vbox(this);
        bar.setBackground(Ui.round(0xE6151A22, Ui.LINE, 14, 1));
        bar.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(10));
        bar.setClickable(true);
        // 1.4.28: the camera picture gets nearly the whole screen: only the status words, the game line and
        // two buttons stay under it; the rest opens with '메뉴'
        LinearLayout menu = Ui.vbox(this);
        // 1.4.9: three ways to swing, on one full row
        String[] dn = {"자유 스윙", "티 배팅", "리듬 타격"};
        LinearLayout dr = new LinearLayout(this);
        drillBs = new Button[dn.length];
        for (int i = 0; i < dn.length; i++) {
            final int d = i;
            drillBs[i] = Ui.choice(this, dn[i], drill == i, v -> setDrill(d));
            drillBs[i].setTextSize(land ? 12 : 13);
            dr.addView(drillBs[i], Ui.weight(1, i == 0 ? 0 : 6));
        }
        menu.addView(dr, new LinearLayout.LayoutParams(-1, Ui.dp(Ui.H)));
        // 1.4.27: tee batting level, on one full row, only while tee batting is picked
        teeLvRow = new LinearLayout(this);
        teeLvBs = new Button[TEE_LV.length];
        for (int i = 0; i < TEE_LV.length; i++) {
            final int lv = i;
            teeLvBs[i] = Ui.choice(this, "티 " + TEE_LV[i], teeLv == i, v -> setTeeLv(lv));
            teeLvBs[i].setTextSize(land ? 12 : 13);
            teeLvRow.addView(teeLvBs[i], Ui.weight(1, i == 0 ? 0 : 6));
        }
        teeLvRow.setVisibility(drill == DRILL_TEE ? View.VISIBLE : View.GONE);
        menu.addView(teeLvRow, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        // 1.4.30: the phone's angle, on one full row
        LinearLayout vr = new LinearLayout(this);
        String[] vn = {"각도 45° (대각선)", "각도 측면 (가슴 쪽)"};
        viewBs = new Button[2];
        for (int i = 0; i < 2; i++) {
            final boolean sd = i == 1;
            viewBs[i] = Ui.choice(this, vn[i], sideView == sd, v -> setSide(sd));
            viewBs[i].setTextSize(land ? 12 : 13);
            vr.addView(viewBs[i], Ui.weight(1, i == 0 ? 0 : 6));
        }
        menu.addView(vr, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        TextView how = Ui.text(this, "회색 사람 그림 근처에 서서 준비 자세로 잠깐 멈췄다가 스윙하면, 끝나자마자 느린 다시보기가 떠요. 안 뜨면 '방금 휘두른 것 보기'를 눌러요. "
                + "배트를 가로로 들고 있으면 존 위에 하늘색 배트 막대가 떠요. 오늘 한 스윙 " + today.size() + "번.",
                12, Ui.TEXT, false);
        if (land) {
            // lying down the words get what room is left and scroll if they need to
            ScrollView hs = new ScrollView(this);
            hs.addView(how, new ScrollView.LayoutParams(-1, -2));
            menu.addView(hs, Ui.lpTop(-1, 0, 4));
            ((LinearLayout.LayoutParams) hs.getLayoutParams()).weight = 1;
        } else {
            menu.addView(how, Ui.lpTop(-1, -2, 6));
        }
        Button colorB = Ui.secondary(this, tracker.hasColor() ? "배트 색 다시 잡기" : "배트 색 잡기", v -> {
            pickColorNext = true;
            toast(wholeBat ? "화면에서 배트를 눌러 주세요" : "화면에서 배트 끝 테이프를 눌러 주세요");
        });
        // 1.3.2: the switch changes the button and the drawing only; the camera picture stays as it is (no flash)
        final Button plateB = Ui.choice(this, plateOn ? "플레이트 켬" : "플레이트 끔", plateOn, null);
        plateB.setOnClickListener(v -> {
            plateOn = !plateOn;
            save();
            plateB.setText(plateOn ? "플레이트 켬" : "플레이트 끔");
            Ui.setChoice(plateB, plateOn);
            if (live != null) live.invalidate();
        });
        Button listB = Ui.secondary(this, "오늘 스윙 보기", v -> show(S_LIST));
        if (land) {
            colorB.setTextSize(12);
            colorB.setText(tracker.hasColor() ? "배트 색 다시" : "배트 색 잡기");
            plateB.setTextSize(12);
            listB.setTextSize(12);
            LinearLayout r0 = new LinearLayout(this);
            r0.addView(colorB, Ui.weight(1, 0));
            r0.addView(plateB, Ui.weight(1, 6));
            menu.addView(r0, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
            menu.addView(listB, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        } else {
            Button[] bs = {colorB, plateB, listB};
            LinearLayout r = new LinearLayout(this);
            for (int i = 0; i < bs.length; i++) {
                bs[i].setTextSize(12);
                r.addView(bs[i], Ui.weight(1, i == 0 ? 0 : 6));
            }
            menu.addView(r, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        }
        menu.setVisibility(camMenuOpen ? View.VISIBLE : View.GONE);

        drillTv = Ui.text(this, "", land ? 12 : swFront ? 16 : 14, Ui.YELLOW, true);
        drillTv.setMaxLines(2);
        showDrillLine();
        // 1.4.7: when a swing is not caught by itself, the last seconds can still be looked at
        Button lastB = Ui.secondary(this, land ? "▶ 방금 스윙" : "▶ 방금 휘두른 것 보기", v -> showLastSeconds());
        lastB.setTextColor(Ui.YELLOW);
        lastB.setTextSize(land ? 12 : 14);
        final Button menuB = Ui.secondary(this, menuLabel(land), null);
        menuB.setTextSize(land ? 12 : 13);
        final LinearLayout menuF = menu;
        menuB.setOnClickListener(v -> {
            camMenuOpen = !camMenuOpen;
            menuF.setVisibility(camMenuOpen ? View.VISIBLE : View.GONE);
            menuB.setText(menuLabel(land()));
        });
        LinearLayout r1 = new LinearLayout(this);
        r1.addView(lastB, Ui.weight(land ? 1 : 2, 0));
        r1.addView(menuB, Ui.weight(1, 6));
        LinearLayout.LayoutParams ml;
        if (land) {
            // lying down: words and the two buttons at the top of the strip, the menu under them
            bar.addView(camInfo, new LinearLayout.LayoutParams(-1, -2));
            bar.addView(drillTv, Ui.lpTop(-1, -2, 6));
            bar.addView(r1, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
            ml = Ui.lpTop(-1, 0, 8);
            ml.weight = 1;
            bar.addView(menu, ml);
        } else {
            // standing up: the menu opens above the words, so the words and buttons stay where they are
            ml = new LinearLayout.LayoutParams(-1, -2);
            ml.bottomMargin = Ui.dp(8);
            bar.addView(menu, ml);
            bar.addView(camInfo, new LinearLayout.LayoutParams(-1, -2));
            bar.addView(drillTv, Ui.lpTop(-1, -2, 6));
            bar.addView(r1, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        }
        final int strip = Ui.dp(CAM_STRIP);
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(land ? strip : -1, land ? -1 : -2, Gravity.BOTTOM | Gravity.END);
        bl.setMargins(Ui.dp(8), Ui.dp(land ? 52 : 0), Ui.dp(8), Ui.dp(8));
        f.addView(bar, bl);
        // the picture takes what is left: under the top bar and beside (or above) the strip
        final LinearLayout topF = top;
        final LinearLayout barF = bar;
        View.OnLayoutChangeListener fit = (v, l, t, r2, b2, ol, ot, or2, ob) -> {
            if (r2 - l == or2 - ol && b2 - t == ob - ot) return;
            v.post(() -> fitCamBox(topF, barF));
        };
        top.addOnLayoutChangeListener(fit);
        bar.addOnLayoutChangeListener(fit);
        f.setOnTouchListener((v, e) -> {
            // the picture no longer fills the screen, so move the touch into the picture's own place
            // (the box, not the drawing: the drawing is turned as a mirror with the front camera)
            int[] a = new int[2], b = new int[2];
            v.getLocationOnScreen(a);
            camBox.getLocationOnScreen(b);
            MotionEvent me = MotionEvent.obtain(e);
            me.offsetLocation(a[0] - b[0], a[1] - b[1]);
            if (live.getScaleX() < 0) me.setLocation(live.getWidth() - me.getX(), me.getY());
            boolean used = live.dispatchTouchEvent(me);
            me.recycle();
            return used;
        });
        return f;
    }

    /** 1.4.28: the camera screen's menu (ways to swing, tee level, bat colour, plate, today's swings) is open */
    private boolean camMenuOpen;
    /** 1.4.28: height of the bottom band with the menu shut, standing up */
    private int camBarShutH;

    private String menuLabel(boolean land) {
        if (camMenuOpen) return land ? "메뉴 닫기 ▲" : "메뉴 닫기 ▼";
        return land ? "메뉴 ▼" : "메뉴 ▲";
    }

    /** 1.3.1: width of the word and button strip beside the camera picture, lying down */
    private static final int CAM_STRIP = 230;

    /** the camera picture sits under the top bar and beside (lying down) or above (standing up) the strip */
    private void fitCamBox(View top, View bar) {
        if (screen != S_CAM) return;
        boolean land = land();
        int th = top.getHeight();
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) bar.getLayoutParams();
        if (land && blp.topMargin != th + Ui.dp(14)) {
            blp.topMargin = th + Ui.dp(14);
            bar.setLayoutParams(blp);
        }
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) camBox.getLayoutParams();
        // 1.4.28: lying down the picture takes the whole height; standing up it stays the size it has with
        // the menu shut (an open menu lies over the picture for a moment instead of shrinking it)
        int l = insL, t = land ? 0 : th, r = insR, b = insB;
        if (land) r += Ui.dp(CAM_STRIP) + Ui.dp(16);
        else {
            if (!camMenuOpen || camBarShutH <= 0) camBarShutH = bar.getHeight();
            b += camBarShutH + Ui.dp(16);
        }
        if (p.leftMargin != l || p.topMargin != t || p.rightMargin != r || p.bottomMargin != b) {
            p.setMargins(l, t, r, b);
            camBox.setLayoutParams(p);
        }
    }

    // ---------------------------------------------------------------- 1.3.2: the guide as seen from the front diagonal

    /**
     * Where things on the floor and the batter's own plane land on the picture, for a phone about
     * 3 m away on the pitcher side of the batter's front, about 45 degrees round, at about 1 m high.
     * u = metres along the pitch line toward the catcher, w = metres from the batter toward the
     * plate (the way his chest faces), v = metres up. A plain pinhole camera, nothing more.
     */
    private static final float VIEW_D = 3.0f, VIEW_CAM_H = 1.0f, VIEW_KID_H = 1.5f, VIEW_C = 0.7071f, VIEW_S = 0.7071f;
    /** the plate beside the batter (u, w): front edge toward the pitcher, the point toward the catcher */
    private static final float[][] PLATE_UW = {{-0.20f, 0.30f}, {-0.20f, 0.73f}, {0.016f, 0.73f}, {0.23f, 0.515f}, {0.016f, 0.30f}};

    private final class Guide {
        float cx, floorY, pxPerM, horizonY;
        int dir;
        // 1.4.30: the camera's direction: 45° front diagonal, or side (straight across the plate at the chest)
        final float vc = sideView ? 1f : VIEW_C, vs = sideView ? 0f : VIEW_S;

        Guide(float ox, float oy, float w, float h) {
            // 1.4.27: feet near the bottom of the picture, so a phone on a low stand needs no tilting down
            float H = 0.68f * h;
            cx = ox + w / 2;
            floorY = oy + 0.88f * h;
            pxPerM = H / VIEW_KID_H;
            horizonY = floorY - VIEW_CAM_H * pxPerM;
            dir = rhb ? -1 : 1; // toward the catcher on the picture
        }

        float[] at(float u, float w, float v) {
            float lat = dir * (u * vc + w * vs);
            float k = VIEW_D / (VIEW_D + u * vs - w * vc);
            return new float[]{cx + lat * pxPerM * k, horizonY + (VIEW_CAM_H - v) * pxPerM * k};
        }

        /** the flat batter drawing (BatterFigure, his own plane) turned to how it looks from the diagonal */
        android.graphics.Matrix turn() {
            float a = 0.5f, top = VIEW_KID_H;
            float[] src = {cx - dir * a * pxPerM, floorY, cx + dir * a * pxPerM, floorY,
                    cx + dir * a * pxPerM, floorY - top * pxPerM, cx - dir * a * pxPerM, floorY - top * pxPerM};
            float[] p0 = at(-a, 0, 0), p1 = at(a, 0, 0), p2 = at(a, 0, top), p3 = at(-a, 0, top);
            float[] dst = {p0[0], p0[1], p1[0], p1[1], p2[0], p2[1], p3[0], p3[1]};
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setPolyToPoly(src, 0, dst, 0, 4);
            return m;
        }
    }

    /**
     * 1.3.2: the area where the batter stands, in picture units (0..1): left, right, the floor line.
     * Only a person standing here is followed; anyone else on the picture is left out.
     */
    private float[] batterArea() {
        Guide g = new Guide(0, 0, 1, 1f / Math.max(0.3f, liveAspect));
        // liveAspect = width / height; in these units the width is 1 and the height 1 / aspect
        float[] a = g.at(-0.45f, 0, 0), b = g.at(0.45f, 0, 0), c2 = g.at(0, 0.4f, 0);
        float l = Math.min(Math.min(a[0], b[0]), c2[0]), r = Math.max(Math.max(a[0], b[0]), c2[0]);
        float hh = 1f / Math.max(0.3f, liveAspect);
        return new float[]{l, r, g.floorY / hh, (g.floorY - VIEW_KID_H * g.pxPerM) / hh};
    }

    /** the camera picture's lines: guide person, home plate, the live stick figure and the bat tip */
    private final class LiveOverlay extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        LiveOverlay() {
            super(SwingActivity.this);
            p.setStrokeCap(Paint.Cap.ROUND);
        }

        private float[] lastRaw, sm;

        /** 1.4.31: the live stick figure eased toward each new frame (half way), so it does not shake */
        private float[] smoothLive(float[] raw) {
            if (raw == null) return null;
            if (raw == lastRaw) return sm;
            lastRaw = raw;
            if (sm == null || sm.length != raw.length) sm = raw.clone();
            else for (int i = 0; i < raw.length; i++)
                sm[i] = Float.isNaN(raw[i]) ? Float.NaN : Float.isNaN(sm[i]) ? raw[i] : 0.5f * sm[i] + 0.5f * raw[i];
            return sm;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (screen != S_CAM || camera.dispW <= 0) return;
            // 1.4.3: the front camera's picture is a mirror; the whole drawing follows it
            float want = mirrorShown() ? -1f : 1f;
            if (getScaleX() != want) setScaleX(want);
            boolean fr = want < 0;
            float ox = camera.offX, oy = camera.offY, w = camera.dispW, h = camera.dispH;
            Guide g = new Guide(ox, oy, w, h);
            // guide person: the same see-through batter as TV batting (BatterFigure), turned the way
            // he looks from the front diagonal: the near (pitcher side) half bigger and lower,
            // the far (catcher side) half smaller, chest toward the plate.
            int sv = c.save();
            // 1.4.19: 원님's diagonal picture is already drawn from this angle, so it is not turned again
            // 1.4.30: from the side the chest faces the phone, so the front picture (as in TV batting), not turned
            int fv = sideView ? BatterFigure.VIEW_FRONT : BatterFigure.VIEW_DIAG;
            if (!sideView && BatterFigure.viewFor(fv) != fv) c.concat(g.turn());
            BatterFigure.draw(c, g.cx, g.floorY, VIEW_KID_H * g.pxPerM, g.dir, fv, rhb, 130);
            c.restoreToCount(sv);
            // (drawn after the person: the plate is nearer the phone than his feet)
            // home plate on the floor beside the batter's feet, as it looks from the front diagonal
            if (plateOn) {
                Path pl = new Path();
                float minX = 1e9f, maxX = -1e9f, maxY = -1e9f, sumY = 0;
                for (int i = 0; i < PLATE_UW.length; i++) {
                    float[] q = g.at(PLATE_UW[i][0], PLATE_UW[i][1], 0);
                    if (i == 0) pl.moveTo(q[0], q[1]);
                    else pl.lineTo(q[0], q[1]);
                    minX = Math.min(minX, q[0]);
                    maxX = Math.max(maxX, q[0]);
                    maxY = Math.max(maxY, q[1]);
                    sumY += q[1];
                }
                pl.close();
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x33E8EDF3);
                c.drawPath(pl, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(2));
                p.setColor(Ui.TEXT);
                c.drawPath(pl, p);
                p.setStyle(Paint.Style.FILL);
                p.setTextSize(Ui.dp(fr ? 15 : 11));
                p.setShadowLayer(Ui.dp(2), 0, 0, 0xFF000000);
                // the words on the open side of the plate (away from the batter), never off the picture
                float ly = sumY / PLATE_UW.length + Ui.dp(4);
                String away = (g.dir > 0) != fr ? "← 홈플레이트를 여기에" : "홈플레이트를 여기에 →";
                float tw = p.measureText(away);
                if (g.dir > 0 && maxX + Ui.dp(8) + tw <= ox + w - Ui.dp(4)) {
                    p.setTextAlign(Paint.Align.LEFT);
                    mtext(c, away, maxX + Ui.dp(8), ly, p);
                } else if (g.dir < 0 && minX - Ui.dp(8) - tw >= ox + Ui.dp(4)) {
                    p.setTextAlign(Paint.Align.RIGHT);
                    mtext(c, away, minX - Ui.dp(8), ly, p);
                } else {
                    p.setTextAlign(Paint.Align.CENTER);
                    float yy = Math.min(maxY + Ui.dp(16), oy + h - Ui.dp(4));
                    mtext(c, "홈플레이트를 여기에 맞춰요", (minX + maxX) / 2, yy, p);
                }
                p.clearShadowLayer();
            }
            drawZoneAndBar(c, g, ox, oy, w, h, fr);
            // live stick figure
            float[] b = smoothLive(liveBody);
            if (b != null) {
                p.setStyle(Paint.Style.STROKE);
                float lw = Ui.dp(fr ? 8 : 5);
                int lc = batterOn ? Ui.GREEN : 0x99A0AAB8;
                boolean gl = glowOn && batterOn; // 1.4.33: light around the lines (only for the batter)
                p.setStrokeWidth(lw); // 1.4.3: thicker with the front camera (seen from afar); 1.4.31 thicker
                p.setColor(lc); // grey: seen, but not the batter
                for (int[] bn : SwingMath.DRAW_BONES) { // 1.4.31: shoulders, elbows, wrists, hips only
                    float x1 = b[bn[0] * 2], y1 = b[bn[0] * 2 + 1], x2 = b[bn[1] * 2], y2 = b[bn[1] * 2 + 1];
                    if (Float.isNaN(x1) || Float.isNaN(x2)) continue;
                    if (gl) Glow.halo(c, p, ox + x1 * w, oy + y1 * h, ox + x2 * w, oy + y2 * h, lc, lw);
                    c.drawLine(ox + x1 * w, oy + y1 * h, ox + x2 * w, oy + y2 * h, p);
                }
                if (!Float.isNaN(b[0])) {
                    if (gl) {
                        p.setStrokeWidth(lw * 2.1f);
                        p.setColor(Glow.alpha(lc, 0.3f));
                        c.drawCircle(ox + b[0] * w, oy + b[1] * h, Ui.dp(fr ? 14 : 10), p);
                        p.setStrokeWidth(lw);
                        p.setColor(lc);
                    }
                    c.drawCircle(ox + b[0] * w, oy + b[1] * h, Ui.dp(fr ? 14 : 10), p);
                }
            }
            if (tracker.found && !Float.isNaN(tipP)) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.YELLOW);
                c.drawCircle(ox + tipP * w, oy + tipQ * h, Ui.dp(fr ? 10 : 6), p);
            }
        }

        /** 1.4.9: the strike zone over the plate at the batter's own height, the tee target, and the bat held level */
        private void drawZoneAndBar(Canvas c, Guide g, float ox, float oy, float w, float h, boolean fr) {
            float zt = zoneT, zb = zoneB;
            if (Float.isNaN(zt) || zb - zt < 0.02f) return;
            float minX = 1e9f, maxX = -1e9f;
            for (float[] uw : PLATE_UW) {
                float[] q = g.at(uw[0], uw[1], 0);
                minX = Math.min(minX, q[0]);
                maxX = Math.max(maxX, q[0]);
            }
            float y0 = oy + zt * h, y1 = oy + zb * h, ch = (y1 - y0) / 3;
            // 1.4.27: the width follows the batter too: the guide person's zone is 0.32 of his height; a batter
            // standing farther (a smaller zone) gets a narrower box, so it keeps its shape
            float gz = 0.32f * VIEW_KID_H * g.pxPerM;
            float k = gz > 0 ? Math.max(0.5f, Math.min(1.6f, (y1 - y0) / gz)) : 1f;
            float pcx = (minX + maxX) / 2, half = (maxX - minX) / 2 * k;
            minX = pcx - half;
            maxX = pcx + half;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x18FFFFFF);
            c.drawRect(minX, y0, maxX, y1, p);
            if (drill == DRILL_TEE) {
                // 1.4.27: three rows (위 · 중간 · 아래), the whole row lit
                float ry = y0 + (2 - teeRow) * ch;
                p.setColor(0x66FF3B3B); // 1.4.31: see-through red, easier to see over a yellow bat
                c.drawRect(minX, ry, maxX, ry + ch, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(1));
            p.setColor(0x88FFFFFF);
            for (int i = 1; i < 3; i++) c.drawLine(minX, y0 + i * ch, maxX, y0 + i * ch, p);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(0xDDFFFFFF);
            c.drawRect(minX, y0, maxX, y1, p);
            float bar = liveBar;
            if (Float.isNaN(bar)) return;
            float by = oy + bar * h, ext = 0.25f * (maxX - minX);
            float hh = (zb - bar) / (zb - zt);
            boolean in = hh >= 0 && hh <= 1;
            boolean onTarget = drill == DRILL_TEE && in && (teeLv == 0 || Math.min(2, (int) (hh * 3)) == teeRow);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Ui.dp(fr ? 12 : 8));
            p.setColor(0x99000000);
            c.drawLine(minX - ext, by, maxX + ext, by, p);
            p.setStrokeWidth(Ui.dp(fr ? 8 : 5));
            p.setColor(onTarget ? Ui.GREEN : in ? 0xFF7CF5FF : 0xFFB0BEC5);
            c.drawLine(minX - ext, by, maxX + ext, by, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(Ui.dp(fr ? 15 : 11));
            p.setShadowLayer(Ui.dp(2), 0, 0, 0xFF000000);
            p.setTextAlign(Paint.Align.CENTER);
            String lab = !in ? (hh < 0 ? "배트 · 존보다 낮아요" : "배트 · 존보다 높아요")
                    : onTarget ? (Math.min(2, (int) (hh * 3)) == teeRow ? "배트 · 목표 높이!" : "배트 · 존 안!") : "배트 · " + ROW[Math.min(2, (int) (hh * 3))];
            mtext(c, lab, (minX + maxX) / 2, by - Ui.dp(fr ? 12 : 8), p);
            p.setTextAlign(Paint.Align.LEFT);
            p.clearShadowLayer();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && pickColorNext && camera.mapReady()) {
                pickColorNext = false;
                PointF bp = camera.toBuf(e.getX(), e.getY());
                tracker.pick(bp.x, bp.y);
                return true;
            }
            return false;
        }
    }

    // ---------------------------------------------------------------- the three checks on screen

    static String[] gradeHead(SwingMath.Result m) {
        if (Float.isNaN(m.headCm)) return new String[]{"n", "못 봤어요", "머리가 안 보였어요"};
        int cm = Math.round(m.headCm);
        if (cm <= 5) return new String[]{"ok", "좋아요 · " + cm + "cm", "머리가 거의 그대로예요"};
        if (cm <= 9) return new String[]{"warn", "조금 움직여요 · " + cm + "cm", "공 쪽으로 머리가 따라가요"};
        return new String[]{"bad", "많이 움직여요 · " + cm + "cm", "머리를 그 자리에 두고 쳐 봐요"};
    }

    static String[] gradeHip(SwingMath.Result m) {
        if (Float.isNaN(m.lead)) return new String[]{"n", "못 봤어요", "엉덩이 도는 게 잘 안 보였어요"};
        String sec = String.format(Locale.US, "%.2f초", Math.abs(m.lead));
        if (m.lead >= 0.03f) return new String[]{"ok", sec + " 먼저", "엉덩이가 먼저 돌았어요"};
        if (m.lead >= 0) return new String[]{"warn", "거의 같이", "엉덩이를 조금 더 먼저 돌려요"};
        return new String[]{"bad", "손이 먼저", "손보다 엉덩이를 먼저 돌려요"};
    }

    static String[] gradePath(SwingMath.Result m) {
        if (Float.isNaN(m.angle)) return new String[]{"n", "못 봤어요", "배트와 손이 잘 안 보였어요"};
        String deg = (m.angle > 0 ? "+" : "") + Math.round(m.angle) + "°";
        if (Math.abs(m.angle) <= 12) return new String[]{"ok", "평평하게 · " + deg, "공이 오는 길과 잘 맞아요"};
        if (m.angle > 12) return new String[]{"warn", "올려 치기 · " + deg, "아래에서 위로 올라가요"};
        return new String[]{"warn", "내려 치기 · " + deg, "위에서 아래로 내려가요"};
    }

    private static int tone(String t) {
        switch (t) {
            case "ok": return Ui.GREEN;
            case "warn": return Ui.YELLOW;
            case "bad": return Ui.RED;
            default: return Ui.SUB;
        }
    }

    private View metrics(SwingMath.Swing s, boolean compact) {
        SwingMath.Result m = SwingMath.measure(s);
        LinearLayout c = Ui.vbox(this);
        String[][] rows = {gradeHead(m), gradeHip(m), gradePath(m)};
        String[] names = {"머리 움직임", "엉덩이가 손보다 먼저", m.angleFromBat || Float.isNaN(m.angle) ? "배트 길" : "배트 길 (손으로 봄)"};
        for (int i = 0; i < 3; i++) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setBackground(Ui.round(Ui.PANEL, Ui.LINE, 10, 1));
            r.setPadding(Ui.dp(10), Ui.dp(compact ? 4 : 6), Ui.dp(10), Ui.dp(compact ? 4 : 6));
            LinearLayout l = Ui.vbox(this);
            TextView n = Ui.text(this, names[i], 12, Ui.SUB, false);
            n.setSingleLine(true);
            l.addView(n);
            if (!compact) l.addView(Ui.text(this, rows[i][2], 11, Ui.SUB2, false));
            r.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
            TextView v = Ui.text(this, rows[i][1], 13, tone(rows[i][0]), true);
            v.setSingleLine(true);
            r.addView(v);
            c.addView(r, i == 0 ? new LinearLayout.LayoutParams(-1, -2) : Ui.lpTop(-1, -2, 4));
        }
        return c;
    }

    private static String sec(SwingMath.Swing s, int f) {
        return String.format(Locale.US, "%.2f초", s.t[f] - (s.ref ? 0 : s.t[0]));
    }

    /** start and contact, found by themselves, moved by hand one frame at a time */
    private View adjust(final SwingMath.Swing s) {
        LinearLayout c = panel();
        c.addView(Ui.text(this, "자동으로 찾았어요 (틀리면 살짝 옮겨요)", 12, Ui.SUB, false));
        for (int k = 0; k < 2; k++) {
            final boolean st = k == 0;
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView lab = Ui.text(this, st ? "스윙 시작" : "맞는 순간", 12, Ui.SUB2, false);
            r.addView(lab, new LinearLayout.LayoutParams(Ui.dp(64), -2));
            int f = st ? s.start : s.contact;
            boolean auto = f == (st ? s.autoStart : s.autoContact);
            final TextView val = Ui.text(this, sec(s, f) + (auto ? "" : " (옮김)"), 13, Ui.TEXT, true);
            val.setGravity(Gravity.CENTER);
            Button minus = Ui.cellButton(this, "－", v -> nudge(s, st, -1));
            Button plus = Ui.cellButton(this, "＋", v -> nudge(s, st, 1));
            minus.setContentDescription((st ? "스윙 시작" : "맞는 순간") + " 앞으로");
            plus.setContentDescription((st ? "스윙 시작" : "맞는 순간") + " 뒤로");
            r.addView(minus, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(40)));
            r.addView(val, new LinearLayout.LayoutParams(0, -2, 1));
            r.addView(plus, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(40)));
            c.addView(r, Ui.lpTop(-1, -2, 4));
        }
        return c;
    }

    private void nudge(SwingMath.Swing s, boolean start, int d) {
        if (start) s.start = Math.max(0, Math.min(s.contact - 1, s.start + d));
        else s.contact = Math.max(s.start + 1, Math.min(s.n() - 1, s.contact + d));
        if (s.end < s.contact) s.end = s.contact;
        saveSwing(s);
        // show the moved moment
        tm = s.t[start ? s.start : s.contact];
        playing = false;
        show(screen);
    }

    // ---------------------------------------------------------------- 3. slow replay

    private View replayScreen() {
        final SwingMath.Swing s = shown;
        if (s == null) return listScreen();
        startPlayback(s);
        if (autoBack) {
            tm = tFrom;
            playing = true;
        }
        LinearLayout left = Ui.vbox(this);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
        boolean onVid = hasVid(s) && refVideo;
        if (onVid) {
            // 1.4.7: the swing on its own camera pictures, the skeleton on top
            OwnVidBox ob = new OwnVidBox(s, s, Ui.TEXT);
            ob.sv.guides = true;
            ownBoxes.add(ob);
            views.add(ob.sv);
            box.addView(ob, new FrameLayout.LayoutParams(-1, -1));
        } else {
            SwingView sv = new SwingView();
            sv.guides = true;
            sv.add(s, s.ref ? Ui.GREEN : Ui.TEXT, true);
            views.add(sv);
            box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        }
        String lab = (isBest(s) ? "⭐ 최고 스윙" : s.ref ? "🎬 기준 영상" : "방금 스윙") + (onVid ? " · 영상 위에 뼈대" : "") + " · " + speedName();
        if (autoBack) lab = "방금 스윙 · 느리게 · 두 번 보고 카메라로";
        left.addView(labeled(box, lab, Ui.SEL), new LinearLayout.LayoutParams(-1, 0, 1));
        left.addView(controls(true), Ui.lpTop(-1, -2, 6));
        left.addView(Ui.text(this, (glowOn ? "배트와 배트 끝 길: 초록 맞음 · 빨강 헛스윙 · 주황 결과 없음 · 흰색: 팔과 손 길 · " : "배트 끝 길: 파랑 준비 · 노랑 맞는 구간 · 빨강 마무리 · 초록: 손 · ") + "초록 띠: 머리 좋은 범위(±5cm, 노란 점선 ±9cm) · 초록 부채꼴: 평평한 배트 길(±12°) · 아래 줄: 엉덩이와 손이 나간 때 · 흰 상자: 존(빨간 칸: 목표) · 굵은 선: 배트가 가장 낮게 지나간 높이(초록 맞음, 하늘색 안 맞음)", 11, Ui.SUB, false), Ui.lpTop(-1, -2, 4));

        // 1.4.24: standing up, the picture is as big as it can be with the results still under it on one screen;
        // from '보기' down it scrolls
        final boolean tall = !land();
        LinearLayout res = tall ? left : null;
        LinearLayout right = Ui.vbox(this);
        LinearLayout resTo = tall ? res : right;
        if (s.drill != null) {
            LinearLayout dp0 = panel();
            TextView dt = Ui.text(this, s.drill, 15, s.drill.contains("맞았어요!") ? Ui.GREEN : Ui.YELLOW, true);
            dp0.addView(dt);
            resTo.addView(dp0, Ui.lpTop(-1, -2, tall ? 6 : 0));
            resTo.addView(metrics(s, true), Ui.lpTop(-1, -2, 6));
        } else {
            resTo.addView(metrics(s, true), tall ? Ui.lpTop(-1, -2, 6) : new LinearLayout.LayoutParams(-1, -2));
        }
        if (hasVid(s)) {
            LinearLayout vo = panel();
            vo.addView(chips("보기", new String[]{"영상+뼈대", "뼈대만"}, refVideo ? 0 : 1, i -> {
                refVideo = i == 0;
                prefs.edit().putBoolean("sw_ref_video", refVideo).apply();
                show(S_REPLAY);
            }));
            right.addView(vo, Ui.lpTop(-1, -2, 6));
        } else if (!s.ref) {
            right.addView(Ui.text(this, "이 스윙은 영상 장면이 없어서 뼈대만 보여요 (영상은 앱을 켠 동안 방금 스윙 몇 개만 남아요)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 6));
        }
        // 1.4.33: one button for the glowing lines and trails (the same setting as pitching and TV batting)
        LinearLayout gp = panel();
        gp.addView(chips("빛·꼬리", new String[]{"켜기", "끄기"}, glowOn ? 0 : 1, i -> {
            glowOn = i == 0;
            Glow.set(this, glowOn);
            show(S_REPLAY);
        }));
        right.addView(gp, Ui.lpTop(-1, -2, 6));
        right.addView(adjust(s), Ui.lpTop(-1, -2, 6));
        Button star = Ui.secondary(this, isBest(s) ? "⭐ 최고 스윙이에요" : "⭐ 최고 스윙으로 저장", v -> {
            if (s.ref) return;
            best = copyOf(s);
            best.best = true;
            saveBest();
            toast("최고 스윙으로 저장했어요");
            show(S_REPLAY);
        });
        Button cmp = Ui.secondary(this, "최고 스윙과 비교", v -> show(S_COMPARE));
        LinearLayout r = new LinearLayout(this);
        r.addView(star, Ui.weight(1, 0));
        r.addView(cmp, Ui.weight(1, 6));
        if (!s.ref) right.addView(r, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        if (tall) {
            right.addView(Ui.longButton(this, "다시 스윙하기", false, v -> show(S_CAM)), Ui.lpTop(-1, -2, 8));
            return frame("느린 다시보기", tallScroll(left, right), new View(this), false);
        }
        right.addView(main(Ui.longButton(this, "다시 스윙하기", false, v -> show(S_CAM))), Ui.lpTop(-1, -2, 8));
        return frame("느린 다시보기", left, right, true);
    }

    /** 1.4.24: top fills exactly one screen (its picture takes what is left), rest comes under it by scrolling */
    private View tallScroll(final LinearLayout top, LinearLayout rest) {
        final ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout col = Ui.vbox(this);
        col.addView(top, new LinearLayout.LayoutParams(-1, Ui.dp(400)));
        col.addView(rest, Ui.lpTop(-1, -2, 6));
        sv.addView(col);
        sv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            ViewGroup.LayoutParams lp = top.getLayoutParams();
            if (h > 0 && lp.height != h) {
                lp.height = h;
                top.setLayoutParams(lp);
            }
        });
        Ui.keepScroll(sv, "sw" + screen + "T");
        return sv;
    }

    private static SwingMath.Swing copyOf(SwingMath.Swing s) {
        SwingMath.Swing o = SwingMath.fromLine(SwingMath.toLine(s));
        if (o == null) return s;
        o.vid = s.vid; // 1.4.7: the pictures (memory only) go along
        o.vidAspect = s.vidAspect;
        return o;
    }

    private String speedName() {
        return speedIdx == 0 ? "0.25배" : speedIdx == 1 ? "0.5배" : "1배";
    }

    private View controls(boolean speeds) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        playB = Ui.secondary(this, playing ? "멈춤" : "재생", v -> {
            playing = !playing;
            lastTick = SystemClock.uptimeMillis();
            playB.setText(playing ? "멈춤" : "재생");
        });
        playB.setTextSize(13);
        r.addView(playB, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(48)));
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setContentDescription("스윙 위치");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int v, boolean user) {
                if (!user) return;
                playing = false;
                tm = tFrom + (tTo - tFrom) * v / 1000f;
                for (SwingView sv : views) sv.invalidate();
            }

            public void onStartTrackingTouch(SeekBar sb) {
            }

            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
        r.addView(seek, new LinearLayout.LayoutParams(0, Ui.dp(48), 1));
        if (speeds) {
            for (int i = 0; i < 3; i++) {
                final int k = i;
                Button b = Ui.choice(this, i == 0 ? "0.25" : i == 1 ? "0.5" : "1배", i == speedIdx, v -> {
                    speedIdx = k;
                    save();
                    show(screen);
                });
                b.setTextSize(12);
                r.addView(b, new LinearLayout.LayoutParams(Ui.dp(46), Ui.dp(40)));
            }
        }
        return r;
    }

    private void startPlayback(SwingMath.Swing main) {
        tFrom = main.t[Math.max(0, main.start - Math.round(0.3f * Math.max(10, main.fps)))];
        tFrom = Math.max(main.t[0], Math.min(tFrom, main.t[main.start] - 0.25f));
        tTo = Math.min(main.t[main.n() - 1], main.t[main.end] + 0.3f);
        if (tTo <= tFrom) tTo = main.t[main.n() - 1];
        if (tm < tFrom || tm > tTo) tm = tFrom;
        lastTick = SystemClock.uptimeMillis();
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.1f, (now - lastTick) / 1000f);
            lastTick = now;
            if (!views.isEmpty()) {
                if (playing && now >= holdUntil) {
                    float before = tm;
                    // 1.4.3: the slow look by itself is never faster than 0.5x
                    tm += dt * (autoBack ? Math.min(0.5f, SPEEDS[speedIdx]) : SPEEDS[speedIdx]);
                    // 1.4.0: comparing, the playback rests a moment at the contact so both can be seen there
                    if (!Float.isNaN(holdAtT) && before < holdAtT && tm >= holdAtT) {
                        tm = holdAtT;
                        holdUntil = now + 700;
                    }
                    if (tm > tTo) {
                        tm = tFrom;
                        if (autoBack && screen == S_REPLAY && ++autoLoops >= 2) {
                            autoBack = false;
                            show(S_CAM);
                            ui.postDelayed(this, 16);
                            return;
                        }
                    }
                }
                followRefVideo();
                for (OwnVidBox ob : ownBoxes) ob.follow();
                for (SwingView sv : views) sv.invalidate();
                if (seek != null && tTo > tFrom) seek.setProgress(Math.round((tm - tFrom) / (tTo - tFrom) * 1000));
            }
            rhythmTick();
            if (screen == S_CAM) {
                live.invalidate();
                if (camInfo != null) {
                    float[] b = liveBody;
                    boolean body = b != null && batterOn;
                    String s = b == null ? "사람이 안 보여요" : batterOn ? "타자 보여요" : batterWhy;
                    s += tracker.hasColor() ? (tracker.found ? " · 배트 보여요" : " · 배트 안 보여요") : " · 배트 색 아직 안 잡음";
                    PoseHelper ph = pose;
                    boolean diag = Ui.diagOn(SwingActivity.this); // 1.4.8: the checking words only when asked for
                    if (ph != null && diag) s += " · " + ph.label(); // 1.3.4: which person engine, how fast
                    // 1.3.3: why the last movement was or was not counted as a swing
                    if (diag && batterOn && catcher.note != null && SystemClock.elapsedRealtime() - catcher.noteAtMs < 3000) s += "\n" + catcher.note;
                    camInfo.setText(s);
                    camInfo.setTextColor(body ? Ui.GREEN : Ui.YELLOW);
                }
            }
            if (extracting && progTv != null) {
                int pc = Math.min(99, Math.round(extractProg * 100));
                progTv.setText((refRedo != null ? "뼈대를 영상에 다시 맞추는 중 " : "뼈대 뽑는 중 ") + pc + "%");
                if (progBar != null) progBar.setProgress(pc);
            }
            ui.postDelayed(this, 16);
        }
    };

    // ---------------------------------------------------------------- 4. compare

    /** 1.4.0: a swing with too few seen points is not offered for comparing (it would show an empty screen) */
    private static boolean usable(SwingMath.Swing s) {
        if (s == null || s.n() < 6 || s.start < 0 || s.contact <= s.start || s.contact >= s.n()) return false;
        int seen = 0;
        for (int f = s.start; f <= s.contact; f++)
            if (!Float.isNaN(SwingMath.x(s, f, SwingMath.LSH)) || !Float.isNaN(SwingMath.x(s, f, SwingMath.RSH))) seen++;
        return seen >= 2;
    }

    private SwingMath.Swing compareOther() {
        // the swing to compare against the best or the reference: the one shown, or the newest that is not the best
        if (shown != null && !shown.ref && (compareRef || !isBest(shown)) && usable(shown)) return shown;
        for (int i = today.size() - 1; i >= 0; i--) if ((compareRef || !isBest(today.get(i))) && usable(today.get(i))) return today.get(i);
        if (compareRef && usable(best)) return best;
        return null;
    }

    private boolean compareRef;
    private static final int OWN_COLOR = 0xFF6FB3FF;

    private View compareScreen() {
        if (sideView) compareRef = false; // 1.4.30: the reference videos are filmed at 45°, so no comparing from the side
        SwingMath.Swing main = compareRef ? ref : best;
        SwingMath.Swing other = compareOther();
        String title = compareRef ? "기준 영상과 비교" : "최고 스윙과 비교";
        if (main == null || other == null || !usable(main)) {
            // 1.4.0: a clear message instead of an empty screen
            String head, sub, btn;
            int go;
            if (main == null || !usable(main)) {
                head = compareRef ? "아직 기준 영상이 없어요" : "아직 최고 스윙이 없어요";
                sub = compareRef ? "기준 영상을 넣으면 내 스윙과 나란히 보여 드려요." : "마음에 드는 스윙에서 ⭐를 누르면 여기서 비교할 수 있어요.";
                btn = compareRef ? "기준 영상 넣기" : "스윙하러 가기";
                go = compareRef ? S_REF : S_CAM;
            } else {
                head = compareRef ? "비교할 내 스윙이 아직 없어요" : "비교할 다른 스윙이 아직 없어요";
                sub = compareRef ? "스윙 연습에서 한 번 휘두르면, 기준 영상과 같은 순간끼리 맞춰서 같이 보여 드려요."
                        : "한 번 더 스윙하면 최고 스윙과 나란히 보여 드려요.";
                btn = "스윙하러 가기";
                go = S_CAM;
            }
            LinearLayout c = Ui.vbox(this);
            c.setGravity(Gravity.CENTER);
            c.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            c.setPadding(Ui.dp(24), Ui.dp(20), Ui.dp(24), Ui.dp(20));
            c.addView(Ui.text(this, compareRef ? "🎬" : "⚾", 40, Ui.TEXT, false));
            TextView t1 = Ui.text(this, head, 18, Ui.TEXT, true);
            t1.setGravity(Gravity.CENTER);
            c.addView(t1, Ui.lpTop(-2, -2, 10));
            TextView t2 = Ui.text(this, sub, 13, Ui.SUB2, false);
            t2.setGravity(Gravity.CENTER);
            c.addView(t2, Ui.lpTop(-2, -2, 6));
            final int target = go;
            c.addView(Ui.longButton(this, btn, false, v -> show(target)), Ui.lpTop(-1, -2, 16));
            LinearLayout left = Ui.vbox(this);
            left.addView(c, new LinearLayout.LayoutParams(-1, 0, 1));
            return frame(title, left, Ui.vbox(this), false);
        }
        startPlayback(main);
        if (syncContactOnly) {
            // the other swing may start earlier: begin early enough to see its start too
            float need = main.t[main.contact] - (other.t[other.contact] - other.t[other.start]) - 0.25f;
            tFrom = Math.min(tFrom, need);
            if (tm < tFrom || tm > tTo) tm = tFrom;
        }
        holdAtT = main.t[main.contact]; // playback rests a moment at the contact
        int mainColor = compareRef ? Ui.GREEN : Ui.YELLOW;
        String mainName = compareRef ? "기준 영상" : "최고 스윙";
        String flip = flipped(main) ? " (좌우 뒤집음)" : "";
        LinearLayout left = Ui.vbox(this);
        if (overlayMode) {
            FrameLayout box = new FrameLayout(this);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            SwingView sv = new SwingView();
            sv.add(main, mainColor, true, mainColor);
            sv.add(other, OWN_COLOR, false, OWN_COLOR);
            views.add(sv);
            box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            android.text.SpannableStringBuilder lg = new android.text.SpannableStringBuilder();
            legend(lg, "● " + mainName + flip, mainColor);
            lg.append("    ");
            legend(lg, "● 방금 스윙", OWN_COLOR);
            left.addView(labeled(box, lg, Ui.TEXT), new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            LinearLayout two = new LinearLayout(this);
            two.addView(pane(main, mainColor, (compareRef ? "🎬 " : "⭐ ") + mainName + flip, main), new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -1, 1);
            p2.leftMargin = Ui.dp(8);
            two.addView(pane(other, OWN_COLOR, "방금 스윙", main), p2);
            left.addView(two, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        left.addView(controls(true), Ui.lpTop(-1, -2, 6));

        LinearLayout right = Ui.vbox(this);
        // 1.4.0: the difference in one line, measured against each one's own body (never cm)
        TextView diff = Ui.text(this, diffLine(main, other, compareRef ? "기준" : "최고"), 14, Ui.YELLOW, true);
        diff.setBackground(Ui.round(Ui.PANEL, Ui.LINE, 12, 1));
        diff.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        right.addView(diff);
        // 1.4.30: two swings filmed from different angles do not line up
        if (main != null && other != null && main.side != other.side)
            right.addView(Ui.text(this, "두 스윙을 찍은 각도가 달라요 (" + (main.side ? "측면" : "45°") + " · " + (other.side ? "측면" : "45°")
                    + "). 같은 각도끼리 비교해야 잘 맞아요.", 12, Ui.YELLOW, false), Ui.lpTop(-1, -2, 6));
        LinearLayout opts = panel();
        opts.addView(chips("맞추기", new String[]{"시작·맞는 순간", "맞는 순간만"}, syncContactOnly ? 1 : 0, i -> {
            syncContactOnly = i == 1;
            prefs.edit().putBoolean("sw_sync_contact", syncContactOnly).apply();
            tm = -1;
            show(S_COMPARE);
        }));
        if (main.rhb != rhb || other.rhb != rhb) {
            opts.addView(chips("좌우", new String[]{"그대로", "뒤집기"}, flipLR ? 1 : 0, i -> {
                flipLR = i == 1;
                prefs.edit().putBoolean("sw_flip", flipLR).apply();
                show(S_COMPARE);
            }), Ui.lpTop(-1, -2, 6));
        }
        if (!overlayMode) {
            opts.addView(chips("보기", new String[]{"영상+뼈대", "뼈대만"}, refVideo ? 0 : 1, i -> {
                refVideo = i == 0;
                if (refVideo) refVideoFailId = -1;
                prefs.edit().putBoolean("sw_ref_video", refVideo).apply();
                show(S_COMPARE);
            }), Ui.lpTop(-1, -2, 6));
        }
        right.addView(opts, Ui.lpTop(-1, -2, 6));
        LinearLayout r = new LinearLayout(this);
        r.addView(Ui.secondary(this, overlayMode ? "나란히 보기" : "겹쳐 보기", v -> {
            overlayMode = !overlayMode;
            show(S_COMPARE);
        }), Ui.weight(1, 0));
        if (!sideView) r.addView(Ui.secondary(this, compareRef ? "⭐ 최고 스윙과 비교" : "🎬 기준 영상과 비교", v -> {
            compareRef = !compareRef;
            show(S_COMPARE);
        }), Ui.weight(1, 6));
        right.addView(r, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        if (land() && overlayMode) {
            right.addView(metricsTitled(mainName, main), Ui.lpTop(-1, -2, 6));
            right.addView(metricsTitled("방금 스윙", other), Ui.lpTop(-1, -2, 4));
        }
        return frame(title, left, right, true);
    }

    private static void legend(android.text.SpannableStringBuilder b, String s, int color) {
        int a = b.length();
        b.append(s);
        b.setSpan(new android.text.style.ForegroundColorSpan(color), a, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** hand height at contact: hips = 0, shoulders = 100 (so a child and an adult can be compared) */
    private static float handLevel(SwingMath.Swing s) {
        int f = s.contact;
        float hy = SwingMath.handY(s, f);
        float sy = SwingMath.shoulderMid(s, f)[1], py = SwingMath.hipMid(s, f)[1];
        if (Float.isNaN(hy) || Float.isNaN(sy) || Float.isNaN(py) || py - sy < 1e-4f) return Float.NaN;
        return (py - hy) / (py - sy) * 100;
    }

    private static String diffLine(SwingMath.Swing a, SwingMath.Swing b, String an) {
        StringBuilder sb = new StringBuilder();
        float ha = handLevel(a), hb = handLevel(b);
        if (!Float.isNaN(ha) && !Float.isNaN(hb)) {
            int pa = Math.round(ha), pb = Math.round(hb), d = pb - pa;
            sb.append("맞는 순간 손 높이 ").append(an).append(' ').append(pa).append(" · 나 ").append(pb)
                    .append(Math.abs(d) < 8 ? " (비슷)" : d > 0 ? " (더 높음)" : " (더 낮음)");
        }
        float ta = a.t[a.contact] - a.t[a.start], tb = b.t[b.contact] - b.t[b.start];
        if (sb.length() > 0) sb.append("  |  ");
        float d = tb - ta;
        sb.append(String.format(Locale.US, "시작→맞는 순간 %s %.2f초 · 나 %.2f초", an, ta, tb))
                .append(Math.abs(d) < 0.03f ? " (비슷)" : String.format(Locale.US, d > 0 ? " (%.2f초 느림)" : " (%.2f초 빠름)", Math.abs(d)));
        return sb.toString();
    }

    private View metricsTitled(String title, SwingMath.Swing s) {
        LinearLayout c = Ui.vbox(this);
        c.addView(Ui.text(this, title, 12, Ui.SUB, true));
        c.addView(metrics(s, true), Ui.lpTop(-1, -2, 4));
        return c;
    }

    private View pane(SwingMath.Swing s, int color, String label, SwingMath.Swing main) {
        LinearLayout c = Ui.vbox(this);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
        RefEntry e = refSel;
        boolean refVid = s.ref && s == ref && e != null && e.uri.length() > 0 && !Float.isNaN(e.aspect) && e.id != refVideoFailId;
        if (refVideo && !flipped(s) && s == main && refVid) {
            // 1.4.7: the reference video under its skeleton here too (it runs the playback clock)
            RefVideoBox vb = new RefVideoBox(s, e.aspect);
            views.add(vb.sv);
            openRefVideo(vb, Uri.parse(e.uri));
            box.addView(vb, new FrameLayout.LayoutParams(-1, -1));
        } else if (refVideo && !flipped(s) && hasVid(s)) {
            OwnVidBox ob = new OwnVidBox(s, main, color);
            ownBoxes.add(ob);
            views.add(ob.sv);
            box.addView(ob, new FrameLayout.LayoutParams(-1, -1));
        } else {
            SwingView sv = new SwingView();
            if (s != main) sv.syncTo = main;
            sv.add(s, color, s == main, color);
            views.add(sv);
            box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        }
        c.addView(labeled(box, label, color), new LinearLayout.LayoutParams(-1, 0, 1));
        c.addView(metrics(s, true), Ui.lpTop(-1, -2, 4));
        return c;
    }

    // ---------------------------------------------------------------- 5. today's swings

    private View listScreen() {
        LinearLayout c = Ui.vbox(this);
        c.addView(hint("누르면 느린 다시보기가 열려요. 스윙 기록(뼈대)은 이 폰에만 저장되고, 오늘 것과 최고 스윙만 남겨요."));
        LinearLayout list = Ui.vbox(this);
        for (int i = today.size() - 1; i >= 0; i--) {
            final SwingMath.Swing s = today.get(i);
            SwingMath.Result m = SwingMath.measure(s);
            String t = new SimpleDateFormat("a h:mm", Locale.KOREA).format(new Date(s.when));
            String[] h = gradeHead(m), hp = gradeHip(m), pa = gradePath(m);
            Button b = Ui.secondary(this, (isBest(s) ? "⭐ " : "▶ ") + (i + 1) + "번째 스윙 · " + t + "\n머리 " + h[1] + " · 엉덩이 " + hp[1] + " · 배트 " + pa[1].split(" · ")[0], v -> {
                shown = s;
                tm = -1;
                show(S_REPLAY);
            });
            b.setTextSize(12);
            b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            b.setAllCaps(false);
            b.setSingleLine(false); // 1.3.0: two or three lines, not cut with "…"
            b.setMaxLines(3);
            b.setLineSpacing(0, 1.05f);
            b.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
            b.setMinHeight(Ui.dp(60));
            // 1.3.3: each swing can be deleted (with a question first)
            final int no = i + 1;
            Button del = Ui.secondary(this, "지우기", v -> new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(no + "번째 스윙을 지울까요?")
                    .setMessage("이 스윙 기록(뼈대)이 지워지고 되돌릴 수 없어요. 최고 스윙으로 따로 저장한 것은 남아요.")
                    .setPositiveButton("지우기", (d, w) -> {
                        today.remove(s);
                        saveToday();
                        if (shown == s) shown = null;
                        show(S_LIST);
                    })
                    .setNegativeButton("그만두기", null)
                    .show());
            del.setTextSize(12);
            del.setTextColor(Ui.RED);
            del.setMinWidth(0);
            del.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(48));
            dl.leftMargin = Ui.dp(6);
            row.addView(del, dl);
            list.addView(row, Ui.lpTop(-1, -2, 6));
        }
        if (today.isEmpty()) list.addView(Ui.text(this, "오늘은 아직 스윙이 없어요.", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
        if (best != null && !today.isEmpty() && !containsBest()) {
            Button b = Ui.secondary(this, "⭐ 최고 스윙 (전에 저장한 것)", v -> {
                shown = best;
                tm = -1;
                show(S_REPLAY);
            });
            b.setTextSize(12);
            list.addView(b, Ui.lpTop(-1, Ui.dp(52), 6));
        }
        Button refB = Ui.secondary(this, "🎬 기준 영상 · " + (ref != null ? "넣어 둔 영상과 비교할 수 있어요" : "내가 만든 영상이나 직접 찍은 스윙을 넣어요"), v -> show(S_REF));
        refB.setTextSize(12);
        // 1.4.30: the reference videos are filmed at 45°; from the side they are not offered
        if (!sideView) list.addView(refB, Ui.lpTop(-1, Ui.dp(52), 10));
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        Ui.keepScroll(sv, "sw" + screen + "list" + (land() ? "L" : "P"));
        c.addView(sv, Ui.lpTop(-1, 0, 6));
        ((LinearLayout.LayoutParams) sv.getLayoutParams()).weight = 1;
        LinearLayout right = Ui.vbox(this);
        right.addView(Ui.longButton(this, "스윙하러 가기", false, v -> show(S_CAM)));
        if (!today.isEmpty()) {
            Button clr = Ui.outline(this, "오늘 스윙 모두 지우기", Ui.RED, v -> new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("오늘 스윙 기록을 지울까요?")
                    .setMessage("오늘 스윙 " + today.size() + "개가 모두 지워지고 되돌릴 수 없어요. 최고 스윙과 기준 영상은 남아요.")
                    .setPositiveButton("지우기", (d, w) -> {
                        today.clear();
                        saveToday();
                        shown = null;
                        show(S_LIST);
                    })
                    .setNegativeButton("그만두기", null)
                    .show());
            right.addView(clr, Ui.lpTop(-1, Ui.dp(44), 8));
        }
        return frame("오늘 스윙", c, right, false);
    }

    private boolean containsBest() {
        for (SwingMath.Swing s : today) if (isBest(s)) return true;
        return false;
    }

    // ---------------------------------------------------------------- 6. reference video

    private View refScreen() {
        LinearLayout left = Ui.vbox(this);
        LinearLayout right = Ui.vbox(this);
        if (extracting) {
            LinearLayout box = Ui.vbox(this);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            box.setPadding(Ui.dp(24), Ui.dp(16), Ui.dp(24), Ui.dp(16));
            progTv = Ui.text(this, refRedo != null ? "뼈대를 영상에 다시 맞추는 중" : "뼈대 뽑는 중", 15, Ui.TEXT, true);
            box.addView(progTv);
            progBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            progBar.setMax(100);
            box.addView(progBar, Ui.lpTop(-1, Ui.dp(14), 8));
            box.addView(Ui.text(this, "영상마다 처음 한 번만 해요. 뽑은 뼈대는 저장해 두고 다시 뽑지 않아요.", 12, Ui.SUB, false), Ui.lpTop(-2, -2, 8));
            left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
            right.addView(Ui.secondary(this, "그만두기", v -> cancelExtract = true), new LinearLayout.LayoutParams(-1, Ui.dp(Ui.H)));
        } else if (ref == null) {
            LinearLayout box = Ui.vbox(this);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            box.setPadding(Ui.dp(20), Ui.dp(16), Ui.dp(20), Ui.dp(16));
            box.addView(Ui.text(this, "🎬", 34, Ui.TEXT, false));
            TextView t = Ui.text(this, extractMsg != null ? extractMsg : "아직 기준 영상이 없어요", 15, extractMsg != null ? Ui.YELLOW : Ui.TEXT, true);
            t.setGravity(Gravity.CENTER);
            box.addView(t, Ui.lpTop(-2, -2, 6));
            TextView t2 = Ui.text(this, "좋은 영상 조건은 ⓘ 연습 설명에 있어요", 12, Ui.SUB2, false);
            t2.setGravity(Gravity.CENTER);
            box.addView(t2, Ui.lpTop(-2, -2, 6));
            left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
            right.addView(main(Ui.longButton(this, "폰에서 영상 고르기", false, v -> pickVideo())));
        } else if (refSel != null && refSel.ver < REF_VER && refSel.uri.length() > 0 && refSel.id != refRedoTried && refSel.id != refVideoFailId) {
            // 1.4.1: a skeleton taken by 1.4.0 can be a little off the video: take it again once, from the same video
            final RefEntry redo = refSel;
            refRedoTried = redo.id;
            ui.post(() -> extract(Uri.parse(redo.uri), redo));
            return Ui.vbox(this);
        } else {
            startPlayback(ref);
            RefEntry e = refSel;
            boolean flip = flipped(ref);
            boolean canVideo = e != null && e.uri.length() > 0 && !Float.isNaN(e.aspect) && e.id != refVideoFailId;
            View box;
            String label = "🎬 " + (e == null ? "기준 영상" : e.name);
            if (canVideo && refVideo) {
                RefVideoBox vb = new RefVideoBox(ref, e.aspect);
                views.add(vb.sv);
                openRefVideo(vb, Uri.parse(e.uri));
                box = vb;
                label += " · 영상 위에 뼈대";
            } else {
                FrameLayout fb = new FrameLayout(this);
                SwingView sv = new SwingView();
                sv.add(ref, Ui.GREEN, true);
                views.add(sv);
                fb.addView(sv, new FrameLayout.LayoutParams(-1, -1));
                box = fb;
                label += " · 뼈대" + (flip ? " (좌우 뒤집음)" : "");
            }
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            left.addView(labeled(box, label, Ui.SEL), new LinearLayout.LayoutParams(-1, 0, 1));
            left.addView(controls(true), Ui.lpTop(-1, -2, 6));
            if (refVideoMsg != null && e != null && e.id == refVideoFailId)
                left.addView(Ui.text(this, refVideoMsg, 12, Ui.YELLOW, false), Ui.lpTop(-1, -2, 4));

            // which reference: names to pick from, add another, remove this one
            String[] names = new String[refs.size()];
            int sel = 0;
            for (int i = 0; i < refs.size(); i++) {
                names[i] = refs.get(i).name;
                if (refs.get(i) == e) sel = i;
            }
            LinearLayout pickP = panel();
            pickP.addView(chips("기준 영상 고르기", names, sel, i -> {
                selectRef(refs.get(i));
                show(S_REF);
            }));
            LinearLayout r = new LinearLayout(this);
            r.addView(Ui.secondary(this, "＋ 영상 추가", v -> {
                if (refs.size() >= MAX_REFS) toast("기준 영상은 " + MAX_REFS + "개까지예요. 하나 지우고 넣어 주세요");
                else pickVideo();
            }), Ui.weight(1, 0));
            r.addView(Ui.secondary(this, "이 영상 지우기", v -> new AlertDialog.Builder(this)
                    .setMessage("'" + (e == null ? "기준 영상" : e.name) + "'의 뼈대를 지울까요? 폰에 있는 원래 영상은 그대로 있어요.")
                    .setPositiveButton("지우기", (d, w) -> {
                        deleteRef();
                        show(S_REF);
                    })
                    .setNegativeButton("취소", null).show()), Ui.weight(1, 6));
            pickP.addView(r, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
            right.addView(pickP);

            LinearLayout hand = panel();
            if (e != null && e.uri.length() > 0 && !Float.isNaN(e.aspect))
                hand.addView(chips("보기", new String[]{"영상+뼈대", "뼈대만"}, refVideo ? 0 : 1, i -> {
                    refVideo = i == 0;
                    if (refVideo) refVideoFailId = -1; // try opening the video again
                    prefs.edit().putBoolean("sw_ref_video", refVideo).apply();
                    show(S_REF);
                }), new LinearLayout.LayoutParams(-1, -2));
            hand.addView(chips("영상 속 타자", new String[]{"우타", "좌타"}, ref.rhb ? 0 : 1, i -> {
                ref.rhb = i == 0;
                saveRef();
                show(S_REF);
            }), Ui.lpTop(-1, -2, hand.getChildCount() > 0 ? 6 : 0));
            // 1.4.0: only a short warning stays here; how the angle is judged is in the ⓘ help
            SwingMath.Result rm = SwingMath.measure(ref);
            SwingMath.Swing mine = best != null ? best : today.isEmpty() ? null : today.get(today.size() - 1);
            if (mine != null && !Float.isNaN(rm.shoulderRatio) && Math.abs(rm.shoulderRatio - SwingMath.measure(mine).shoulderRatio) >= 0.18f)
                hand.addView(Ui.text(this, "각도가 내 폰 자리와 많이 달라요", 12, Ui.YELLOW, false), Ui.lpTop(-1, -2, 6));
            right.addView(hand, Ui.lpTop(-1, -2, 6));
            right.addView(adjust(ref), Ui.lpTop(-1, -2, 6));
            right.addView(main(Ui.longButton(this, "기준 영상과 비교", false, v -> {
                compareRef = true;
                show(S_COMPARE);
            })), Ui.lpTop(-1, -2, 8));
        }
        return frame("기준 영상", left, right, true);
    }

    /** 1.4.0: a picture box with its name in a strip above it, so the name never covers the figure */
    private LinearLayout labeled(View box, CharSequence label, int color) {
        LinearLayout c = Ui.vbox(this);
        TextView t = Ui.text(this, "", 12, color, true);
        t.setText(label);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setBackground(Ui.round(0xFF16263A, 0, 8, 0));
        t.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(4));
        c.addView(t, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams bl = Ui.lpTop(-1, 0, 4);
        bl.weight = 1;
        c.addView(box, bl);
        return c;
    }

    // ---------------------------------------------------------------- 1.4.0: several reference videos

    private static final int MAX_REFS = 8;

    /** one reference video: where it is on the phone (the video itself is never copied), and its skeleton */
    private static final class RefEntry {
        long id;
        String uri = "", name = "";
        float aspect = Float.NaN; // picture width / height, as the skeleton was taken
        SwingMath.Swing s;
        int ver; // 1.4.1: 2 = taken at each picture's own time (older ones may be a little off the video and are taken again)
    }

    private static final int REF_VER = 2;
    private long refRedoTried = -1;

    private final List<RefEntry> refs = new ArrayList<RefEntry>();
    private RefEntry refSel;
    private boolean refVideo = true, syncContactOnly;
    /** 1.4.33: glowing skeleton lines and trails (one setting, also on the live screen) */
    private boolean glowOn = true;

    /** 1.4.33: the bat's colour in the replay: green a hit, red a miss (tee and rhythm results), orange no result */
    static int batColor(SwingMath.Swing s) {
        if (s == null || s.drill == null) return Glow.BAT_NONE;
        return s.drill.contains("맞았어요!") ? Glow.BAT_HIT : Glow.BAT_MISS;
    }
    /** 1.4.7: a swing of the other hand is turned round to face the same way (off unless asked: it confused) */
    private boolean flipLR;

    private boolean flipped(SwingMath.Swing s) {
        return flipLR && s.rhb != rhb;
    }
    private long refVideoFailId = -1;
    private String refVideoMsg;

    private File refFile(long id) {
        return new File(dir(), "ref-" + id + ".txt");
    }

    private void loadRefs() {
        refs.clear();
        File idx = new File(dir(), "refs.txt");
        File old = new File(dir(), "ref.txt");
        if (!idx.exists() && old.exists()) {
            // from 1.3.x: one reference, skeleton only (where the video was is not known)
            List<String> r = readLines(old);
            SwingMath.Swing s = r.isEmpty() ? null : SwingMath.fromLine(r.get(0));
            if (s != null) {
                RefEntry e = new RefEntry();
                e.id = s.when > 0 ? s.when : System.currentTimeMillis();
                e.name = "기준 영상 1";
                e.s = s;
                refs.add(e);
                List<String> l = new ArrayList<String>();
                l.add(SwingMath.toLine(s));
                writeLines(refFile(e.id), l);
                saveRefIndex();
                prefs.edit().putLong("sw_ref_id", e.id).apply();
                refs.clear();
            }
            old.delete();
        }
        for (String l : readLines(idx)) {
            String[] f = l.split("\t", -1);
            if (f.length < 4) continue;
            RefEntry e = new RefEntry();
            e.id = parseLong(f[0], 0);
            e.uri = f[1];
            e.name = f[2];
            try {
                e.aspect = Float.parseFloat(f[3]);
            } catch (Exception ignored) {
            }
            e.ver = f.length > 4 ? (int) parseLong(f[4], 0) : 0;
            List<String> sl = readLines(refFile(e.id));
            e.s = sl.isEmpty() ? null : SwingMath.fromLine(sl.get(0));
            if (e.s == null) continue;
            e.s.ref = true;
            refs.add(e);
        }
        long sel = prefs.getLong("sw_ref_id", -1);
        refSel = null;
        for (RefEntry e : refs) if (e.id == sel) refSel = e;
        if (refSel == null && !refs.isEmpty()) refSel = refs.get(refs.size() - 1);
        ref = refSel == null ? null : refSel.s;
    }

    private void saveRefIndex() {
        List<String> l = new ArrayList<String>();
        for (RefEntry e : refs)
            l.add(e.id + "\t" + e.uri.replace('\t', ' ') + "\t" + e.name.replace('\t', ' ').replace('\n', ' ') + "\t" + (Float.isNaN(e.aspect) ? "" : String.valueOf(e.aspect)) + "\t" + e.ver);
        writeLines(new File(dir(), "refs.txt"), l);
    }

    private void selectRef(RefEntry e) {
        refSel = e;
        ref = e == null ? null : e.s;
        prefs.edit().putLong("sw_ref_id", e == null ? -1 : e.id).apply();
        tm = -1;
    }

    private void deleteRef() {
        RefEntry e = refSel;
        if (e == null) return;
        refs.remove(e);
        refFile(e.id).delete();
        if (e.uri.length() > 0) {
            try {
                getContentResolver().releasePersistableUriPermission(Uri.parse(e.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        saveRefIndex();
        extractMsg = null;
        selectRef(refs.isEmpty() ? null : refs.get(refs.size() - 1));
    }

    /** the file name of the picked video, shortened, to tell the references apart */
    private String videoName(Uri u) {
        String n = null;
        try (android.database.Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) n = c.getString(0);
        } catch (Exception ignored) {
        }
        if (n == null) n = "";
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        n = n.replace('\t', ' ').replace('\n', ' ').trim();
        if (n.length() > 14) n = n.substring(0, 14) + "…";
        if (n.isEmpty()) n = "기준 영상 " + (refs.size() + 1);
        return n;
    }

    // ---------------------------------------------------------------- 1.4.0: the original video under the skeleton

    /** The reference video with its skeleton on top, zoomed in on the batter. */
    private final class RefVideoBox extends FrameLayout {
        final FrameView fv;
        final SwingView sv;
        final float aspect;
        final float[] crop;

        RefVideoBox(SwingMath.Swing s, float aspect) {
            super(SwingActivity.this);
            this.aspect = aspect;
            fv = new FrameView();
            addView(fv, new FrameLayout.LayoutParams(-1, -1));
            sv = new SwingView();
            sv.vid = true;
            sv.add(s, Ui.GREEN, true);
            addView(sv, new FrameLayout.LayoutParams(-1, -1));
            crop = cropOf(s, aspect);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            float W = r - l, H = b - t;
            if (W <= 0 || H <= 0) return;
            float cw = crop[2] - crop[0], ch = crop[3] - crop[1];
            float k = Math.min(W / cw, H / ch);
            float ox = (W - cw * k) / 2 - crop[0] * k, oy = (H - ch * k) / 2 - crop[1] * k;
            fv.ox = ox;
            fv.oy = oy;
            fv.k = k;
            fv.invalidate();
            sv.vox = ox;
            sv.voy = oy;
            sv.vk = k;
            sv.invalidate();
        }
    }

    /** 1.4.7: the boxes showing a swing on its own camera pictures (updated from the tick) */
    private final List<OwnVidBox> ownBoxes = new ArrayList<OwnVidBox>();

    /** 1.4.7: a swing from this phone's camera on its own pictures, with its skeleton on top */
    private final class OwnVidBox extends FrameLayout {
        final FrameView fv;
        final SwingView sv;
        final SwingMath.Swing s, main;
        final float[] crop;

        /** main: the swing whose clock runs the playback (s itself, or the one it is compared with) */
        OwnVidBox(SwingMath.Swing s, SwingMath.Swing main, int color) {
            super(SwingActivity.this);
            this.s = s;
            this.main = main;
            fv = new FrameView();
            fv.showLoad = false;
            addView(fv, new FrameLayout.LayoutParams(-1, -1));
            sv = new SwingView();
            sv.vid = true;
            sv.add(s, color, true);
            addView(sv, new FrameLayout.LayoutParams(-1, -1));
            crop = cropOf(s, s.vidAspect);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            float W = r - l, H = b - t;
            if (W <= 0 || H <= 0) return;
            float cw = crop[2] - crop[0], ch = crop[3] - crop[1];
            float k = Math.min(W / cw, H / ch);
            float ox = (W - cw * k) / 2 - crop[0] * k, oy = (H - ch * k) / 2 - crop[1] * k;
            fv.ox = ox;
            fv.oy = oy;
            fv.k = k;
            sv.vox = ox;
            sv.voy = oy;
            sv.vk = k;
            follow();
        }

        void follow() {
            Bitmap[] v = s.vid;
            if (v == null) return;
            float t = main == null || main == s ? tm
                    : syncContactOnly ? s.t[s.contact] + (tm - main.t[main.contact]) : SwingMath.syncTime(main, tm, s);
            int i = nearestIndex(s, t), k = -1;
            for (int d = 0; d < v.length && k < 0; d++) {
                if (i - d >= 0 && v[i - d] != null) k = i - d;
                else if (i + d < v.length && v[i + d] != null) k = i + d;
            }
            Bitmap b = k < 0 ? null : v[k];
            float vt = k < 0 ? Float.NaN : s.t[k];
            if (b != fv.bmp || !(vt == sv.vidT)) {
                fv.bmp = b;
                sv.vidT = vt;
                fv.invalidate();
                sv.invalidate();
            }
        }
    }

    /** 1.4.7: the swing's own camera pictures can be shown under it */
    private static boolean hasVid(SwingMath.Swing s) {
        return s != null && s.vid != null && !Float.isNaN(s.vidAspect) && s.vid.length == s.n();
    }

    /** the part of the video the batter and bat move in, with some room around (video-height units) */
    private static float[] cropOf(SwingMath.Swing s, float aspect) {
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int f = 0; f < s.n(); f++) {
            for (int j = 0; j < SwingMath.JOINTS; j++) {
                float x = s.p[f][j * 2], y = s.p[f][j * 2 + 1];
                if (Float.isNaN(x) || Float.isNaN(y)) continue;
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                y0 = Math.min(y0, y);
                y1 = Math.max(y1, y);
            }
            float tx = s.tip[f][0], ty = s.tip[f][1];
            if (!Float.isNaN(tx) && !Float.isNaN(ty)) {
                x0 = Math.min(x0, tx);
                x1 = Math.max(x1, tx);
                y0 = Math.min(y0, ty);
                y1 = Math.max(y1, ty);
            }
        }
        if (x1 <= x0 || y1 <= y0) return new float[]{0, 0, aspect, 1};
        float px = (x1 - x0) * 0.22f + 0.04f, py = (y1 - y0) * 0.12f + 0.04f;
        x0 = Math.max(0, x0 - px);
        x1 = Math.min(aspect, x1 + px);
        y0 = Math.max(0, y0 - py);
        y1 = Math.min(1, y1 + py);
        if (y1 - y0 < 0.35f) {
            float c = (y0 + y1) / 2;
            y0 = Math.max(0, c - 0.175f);
            y1 = Math.min(1, c + 0.175f);
        }
        return new float[]{x0, y0, x1, y1};
    }

    /**
     * 1.4.2: the reference video is no longer played by the phone's player and followed. The player's own clock
     * and seeking could not be trusted to show the picture of the skeleton's time (on the phone the skeleton came
     * after the video). Now the very pictures the skeleton was read from are taken out of the video again, the same
     * way, kept in memory only while this screen is open, and each skeleton is drawn on its own picture.
     */
    private static final class RefFrames {
        RefEntry entry;
        SwingMath.Swing s;
        Bitmap[] img;
        volatile int loaded;
        volatile boolean done, failed;
    }

    private RefFrames refFrames;
    private RefVideoBox refBox;

    /** draws one taken-out picture, placed like the skeleton (video-height units at ox + x * k) */
    private final class FrameView extends View {
        Bitmap bmp;
        float ox, oy, k = 1;
        boolean showLoad = true;
        final Paint fp = new Paint(Paint.FILTER_BITMAP_FLAG);
        final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.Matrix m = new android.graphics.Matrix();

        FrameView() {
            super(SwingActivity.this);
            tp.setColor(Ui.SUB);
            tp.setTextSize(Ui.dp(12));
        }

        @Override
        protected void onDraw(Canvas c) {
            Bitmap b = bmp;
            if (b != null && !b.isRecycled()) {
                float sc = k / b.getHeight();
                m.setScale(sc, sc);
                m.postTranslate(ox, oy);
                c.drawBitmap(b, m, fp);
            }
            RefFrames rf = refFrames;
            if (showLoad && rf != null && !rf.done && rf.img != null)
                c.drawText("영상 장면 불러오는 중 " + rf.loaded + "/" + rf.img.length, Ui.dp(10), getHeight() - Ui.dp(10), tp);
        }
    }

    private void openRefVideo(final RefVideoBox box, final Uri uri) {
        refBox = box;
        RefFrames rf = refFrames;
        if (rf != null && rf.entry == refSel && rf.s == ref && rf.img != null && rf.img.length == ref.n()) {
            followRefVideo(); // drawn again after a button press: the pictures are already here
            return;
        }
        final RefFrames nf = new RefFrames();
        nf.entry = refSel;
        nf.s = ref;
        nf.img = new Bitmap[ref.n()];
        refFrames = nf;
        final float[] t = ref.t.clone();
        new Thread(() -> {
            Grabber g = null;
            try {
                g = new Grabber(uri);
                long budget = Math.min(64L << 20, Runtime.getRuntime().maxMemory() / 5);
                int th = 0, tw = 0;
                for (int i = 0; i < t.length && refFrames == nf; i++) {
                    long us = Math.round(t[i] * 1_000_000.0);
                    Bitmap b = g.grab(g.indexAt(us), us);
                    if (b == null) continue;
                    if (th == 0) {
                        // size: at most 720 high, and all the pictures together within the memory budget
                        float asp = b.getWidth() / (float) b.getHeight();
                        double per = budget / (double) Math.max(1, t.length);
                        th = (int) Math.min(Math.min(720, b.getHeight()), Math.sqrt(per / (2 * asp)));
                        th = Math.max(120, th);
                        tw = Math.max(1, Math.round(th * asp));
                    }
                    Bitmap o = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565);
                    new Canvas(o).drawBitmap(b, null, new android.graphics.Rect(0, 0, tw, th), new Paint(Paint.FILTER_BITMAP_FLAG));
                    b.recycle();
                    nf.img[i] = o;
                    nf.loaded++;
                }
                if (nf.loaded == 0) nf.failed = true;
            } catch (Throwable e) {
                nf.failed = true;
            } finally {
                if (g != null) g.release();
                nf.done = true;
                ui.post(() -> {
                    if (refFrames != nf) return;
                    if (nf.failed && (screen == S_REF || screen == S_COMPARE)) refVideoFail();
                    else if (refBox != null) refBox.fv.invalidate();
                });
            }
        }).start();
    }

    private void refVideoFail() {
        dropRefFrames();
        refVideoFailId = refSel == null ? -1 : refSel.id;
        refVideoMsg = "원본 영상을 못 열어서 뼈대만 보여요 (옮기거나 지웠을 수 있어요)";
        ui.post(() -> {
            if (screen == S_REF || screen == S_COMPARE) show(screen);
        });
    }

    private void dropRefFrames() {
        refFrames = null; // a loader still running sees this and stops
        refBox = null;
    }

    /** from the tick: show the skeleton's picture for the playback time, and draw the skeleton of that very picture */
    private void followRefVideo() {
        RefVideoBox box = refBox;
        RefFrames rf = refFrames;
        if (box == null || rf == null || rf.s != ref || (screen != S_REF && screen != S_COMPARE) || ref == null || rf.img.length != ref.n()) return;
        int i = nearestIndex(ref, tm);
        int k = -1; // while loading: the nearest picture already there, and its own skeleton
        for (int d = 0; d < rf.img.length && k < 0; d++) {
            if (i - d >= 0 && rf.img[i - d] != null) k = i - d;
            else if (i + d < rf.img.length && rf.img[i + d] != null) k = i + d;
        }
        Bitmap b = k < 0 ? null : rf.img[k];
        float vt = k < 0 ? Float.NaN : ref.t[k];
        if (b != box.fv.bmp || !(vt == box.sv.vidT)) {
            box.fv.bmp = b;
            box.sv.vidT = vt;
            box.fv.invalidate();
            box.sv.invalidate();
        } else if (!rf.done) box.fv.invalidate();
    }

    private static int nearestIndex(SwingMath.Swing s, float t) {
        int lo = 0, hi = s.t.length - 1;
        if (hi < 0) return 0;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (s.t[mid] < t) lo = mid + 1;
            else hi = mid;
        }
        if (lo > 0 && Math.abs(s.t[lo - 1] - t) <= Math.abs(s.t[lo] - t)) lo--;
        return lo;
    }

    /**
     * 1.4.2: takes pictures out of a video, one way for both the skeleton (when the video is picked) and the
     * picture shown under it (on the screen), so the two are always the same picture
     */
    private final class Grabber {
        final MediaMetadataRetriever mr = new MediaMetadataRetriever();
        final long[] pts;
        final long durMs;
        final int rot, vw, vh;
        int frames;
        float fps;
        java.lang.reflect.Method byIndex;

        Grabber(Uri uri) throws Exception {
            mr.setDataSource(SwingActivity.this, uri);
            durMs = parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0);
            rot = (int) parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION), 0);
            vw = (int) parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), 0);
            vh = (int) parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT), 0);
            frames = (int) parseLong(mr.extractMetadata(32 /* METADATA_KEY_VIDEO_FRAME_COUNT, Android 9+ */), 0);
            // 1.4.1: each picture's own time in the video (phone videos change speed now and then)
            pts = pictureTimes(uri);
            // picking by number is only safe when both count the same pictures; otherwise each picture is taken at its time
            boolean sameCount = pts == null || frames == pts.length;
            if (pts != null && pts.length > 1 && frames <= 0) frames = pts.length;
            fps = frames > 0 && durMs > 0 ? frames * 1000f / durMs : 30;
            if (pts != null && pts.length > 1 && pts[pts.length - 1] > pts[0])
                fps = (pts.length - 1) * 1_000_000f / (pts[pts.length - 1] - pts[0]);
            if (fps < 10 || fps > 240) fps = 30;
            if (android.os.Build.VERSION.SDK_INT >= 28 && frames > 0 && sameCount) {
                try {
                    byIndex = MediaMetadataRetriever.class.getMethod("getFrameAtIndex", int.class);
                } catch (Exception ignored) {
                }
            }
        }

        /** time of picture idx in microseconds */
        long timeOf(int idx) {
            return pts != null && idx >= 0 && idx < pts.length ? pts[idx] : (long) (idx / fps * 1_000_000L);
        }

        /** number of the picture shown at time us (the nearest one) */
        int indexAt(long us) {
            if (pts == null) return Math.max(0, Math.round(us / 1_000_000f * fps));
            int lo = 0, hi = pts.length - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (pts[mid] < us) lo = mid + 1;
                else hi = mid;
            }
            if (lo > 0 && Math.abs(pts[lo - 1] - us) <= Math.abs(pts[lo] - us)) lo--;
            return lo;
        }

        /** picture idx, turned the way the video is watched (null if it can't be read) */
        Bitmap grab(int idx, long fallbackUs) {
            Bitmap b = null;
            try {
                if (byIndex != null && idx >= 0 && idx < frames) b = (Bitmap) byIndex.invoke(mr, idx);
            } catch (Exception ignored) {
                b = null;
            }
            long at = pts != null && idx >= 0 && idx < pts.length ? pts[idx] : fallbackUs;
            if (b == null) b = mr.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST);
            if (b == null) return null;
            if ((rot == 90 || rot == 270) && vw != vh && b.getWidth() == vw && b.getHeight() == vh) {
                // 1.4.0: turn the picture the way the video is watched, so the skeleton fits the video
                android.graphics.Matrix mx = new android.graphics.Matrix();
                mx.postRotate(rot);
                Bitmap rb = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), mx, true);
                b.recycle();
                b = rb;
            }
            return b;
        }

        void release() {
            try {
                mr.release();
            } catch (Exception ignored) {
            }
        }
    }


    /** 1.4.1: the times (microseconds, in showing order) of all pictures of the video, or null */
    private long[] pictureTimes(Uri uri) {
        android.media.MediaExtractor ex = new android.media.MediaExtractor();
        try {
            ex.setDataSource(this, uri, null);
            int track = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    track = i;
                    break;
                }
            }
            if (track < 0) return null;
            ex.selectTrack(track);
            long[] t = new long[256];
            int n = 0;
            while (n < 20000) {
                long st = ex.getSampleTime();
                if (st < 0) break;
                if (n == t.length) t = java.util.Arrays.copyOf(t, n * 2);
                t[n++] = st;
                if (!ex.advance()) break;
            }
            if (n < 2) return null;
            t = java.util.Arrays.copyOf(t, n);
            java.util.Arrays.sort(t); // stored in decoding order, shown in time order
            return t;
        } catch (Exception e) {
            return null;
        } finally {
            ex.release();
        }
    }

    private void pickVideo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, PICK_VIDEO);
        } catch (Exception e) {
            toast("영상을 고를 수 있는 앱이 없어요");
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK_VIDEO || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try { // 1.4.0: keep the right to open the video later (it stays where it is on the phone)
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        extract(u);
    }

    /** Pulls the body points out of the picked video, once, on a background thread. The video is only read. */
    private void extract(final Uri uri) {
        extract(uri, null);
    }

    /** redo = an older entry whose skeleton is taken again from its own video (its name and place in the list stay) */
    private void extract(final Uri uri, final RefEntry redo) {
        if (extracting) return;
        extracting = true;
        cancelExtract = false;
        extractProg = 0;
        extractMsg = null;
        show(S_REF);
        final String name = redo != null ? redo.name : videoName(uri);
        final float[] asp = {Float.NaN};
        refRedo = redo;
        new Thread(() -> {
            String err = null;
            SwingMath.Swing out = null;
            Grabber g = null;
            PoseDetector det = null;
            try {
                // 1.4.2: the same picture-taker the screen uses later to show the video under the skeleton
                g = new Grabber(uri);
                long durMs = g.durMs;
                float fps = g.fps;
                long[] pts = g.pts;
                int step = fps > 45 ? Math.round(fps / 30f) : 1;
                float useFps = fps / step;
                long useMs = Math.min(durMs, 20_000);
                int n = Math.max(1, (int) (useMs / 1000f * useFps));
                if (pts != null && pts.length > 1) {
                    int inUse = 0;
                    while (inUse < pts.length && pts[inUse] - pts[0] <= useMs * 1000L) inUse++;
                    n = Math.max(1, (inUse + step - 1) / step);
                }
                det = PoseDetection.getClient(new PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build());
                List<float[]> pl = new ArrayList<float[]>();
                List<Float> ts = new ArrayList<Float>();
                for (int i = 0; i < n && !cancelExtract; i++) {
                    int idx = i * step;
                    long atUs = g.timeOf(idx);
                    Bitmap b = g.grab(idx, atUs);
                    extractProg = (i + 1f) / n;
                    if (b == null) continue;
                    if (Float.isNaN(asp[0])) asp[0] = b.getWidth() / (float) b.getHeight();
                    if (b.getHeight() > 720) {
                        Bitmap sb = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * 720f / b.getHeight()), 720, true);
                        b.recycle();
                        b = sb;
                    }
                    float h = b.getHeight();
                    Pose pose = Tasks.await(det.process(InputImage.fromBitmap(b, 0)));
                    float[] p = new float[SwingMath.JOINTS * 2];
                    for (int j = 0; j < SwingMath.JOINTS; j++) {
                        PoseLandmark lm = pose == null ? null : pose.getPoseLandmark(SwingMath.LANDMARK[j]);
                        if (lm == null || lm.getInFrameLikelihood() < 0.5f) {
                            p[j * 2] = Float.NaN;
                            p[j * 2 + 1] = Float.NaN;
                        } else {
                            p[j * 2] = lm.getPosition().x / h;
                            p[j * 2 + 1] = lm.getPosition().y / h;
                        }
                    }
                    b.recycle();
                    pl.add(p);
                    ts.add(atUs / 1_000_000f);
                }
                if (cancelExtract) err = "그만뒀어요";
                else {
                    SwingMath.Swing s = new SwingMath.Swing();
                    int m = pl.size();
                    s.t = new float[m];
                    s.p = new float[m][];
                    s.tip = new float[m][];
                    for (int i = 0; i < m; i++) {
                        s.t[i] = ts.get(i);
                        s.p[i] = pl.get(i);
                        s.tip[i] = new float[]{Float.NaN, Float.NaN};
                    }
                    SwingMath.fillGaps(s);
                    if (m < 6) err = "영상에서 사람을 거의 못 찾았어요";
                    else if (!SwingMath.find(s)) err = "영상에서 스윙을 못 찾았어요. 머리부터 발까지 다 보이는 영상인지 봐 주세요";
                    else {
                        out = SwingMath.trim(s, 0.5f, 0.5f);
                        out.ref = true;
                        out.rhb = rhb;
                        out.fps = useFps;
                        out.when = System.currentTimeMillis();
                        if (durMs > 20_000) out.note = "앞 20초만 봤어요";
                    }
                }
            } catch (Throwable e) {
                err = "영상을 읽지 못했어요";
            } finally {
                if (g != null) g.release();
                if (det != null) det.close();
            }
            final SwingMath.Swing res = out;
            final String msg = err;
            ui.post(() -> {
                extracting = false;
                refRedo = null;
                if (res != null && redo != null && refs.contains(redo)) {
                    redo.aspect = asp[0];
                    redo.s = res;
                    redo.ver = REF_VER;
                    selectRef(redo);
                    saveRef();
                    saveRefIndex();
                    extractMsg = null;
                    tm = -1;
                    toast("뼈대를 영상에 다시 맞췄어요");
                } else if (redo != null) {
                    // the video can't be read any more (or it was stopped): keep the old skeleton, as it was
                    if (res == null && !"그만뒀어요".equals(msg)) {
                        refVideoFailId = redo.id;
                        refVideoMsg = "원본 영상을 못 열어서 저장해 둔 뼈대만 보여요 (옮기거나 지웠을 수 있어요)";
                    }
                    selectRef(redo);
                } else if (res != null) {
                    RefEntry e = new RefEntry();
                    e.id = System.currentTimeMillis();
                    e.uri = uri.toString();
                    e.name = name;
                    e.aspect = asp[0];
                    e.s = res;
                    e.ver = REF_VER;
                    refs.add(e);
                    selectRef(e);
                    saveRef();
                    saveRefIndex();
                    extractMsg = null;
                    tm = -1;
                    toast(res.note.isEmpty() ? "기준 영상의 뼈대를 뽑았어요" : "기준 영상의 뼈대를 뽑았어요 (" + res.note + ")");
                } else extractMsg = msg;
                if (screen == S_REF) show(S_REF);
            });
        }, "swing-ref").start();
    }

    private static long parseLong(String s, long d) {
        try {
            return s == null ? d : Long.parseLong(s.trim());
        } catch (Exception e) {
            return d;
        }
    }

    // ---------------------------------------------------------------- help

    private void showHelp() {
        // 1.3.5: each item's name on its own line (highlighted), what it means on the line below
        Ui.helpDialog(this, "스윙 연습 설명", null,
                "#어떻게 알아보나요 (인식 기준)", "",
                "타자 그림", "사람 그림 모양은 TV 타격 연습 설정의 '타자 그림'에서 바꿔요.",
                "사람", "회색 사람 그림 안에 발까지 보이게 똑바로 서서 잠깐(약 0.4초) 있으면 '타자 보여요'가 돼요. 그림 밖에 있는 사람, 앉아 있는 사람, 옷걸이의 옷은 안 봐요.",
                "스윙", "손목이 짧은 시간에 빠르게, 그리고 길게(몸통 길이의 반 넘게) 움직이면 스윙 한 번으로 세요. 티 배팅 쉬움에서는 보통 세기로 휘둘러도 세요. 손만 까딱하면 안 세요. 스윙 바로 뒤(1.2초 안)의 움직임도 안 세요.",
                "배트", "'배트 색'으로 잡아 둔 색이 손 가까이에 있을 때만 배트로 봐요. 색을 못 잡았으면 손이 지나간 길로 봐요.",
                "화면 아래 글씨", "노란 글씨는 지금 무엇이 모자란지(발이 안 보여요, 손이 덜 빨랐어요 같은) 알려 줘요. 초록 글씨면 준비된 거예요.",
                "메뉴", "카메라 화면을 크게 보려고 놀이 고르기, 티 난이도, 배트 색, 플레이트, 오늘 스윙 보기는 '메뉴' 안에 있어요. '메뉴'를 누르면 열리고 다시 누르면 닫혀요.",
                "사람 인식 엔진", "'폰 놓기'에서 새 엔진·예전 엔진을 골라요. 새 엔진은 사람 윤곽까지 알아서 옷 색에 덜 속아요.",
                "카메라 (앞/뒤)", "앞 카메라는 폰 화면이 나를 보게 세우고, 내 모습을 거울처럼 보면서 연습해요. 뼈대와 글씨가 크게 나오고, 스윙하면 느린 다시보기가 두 번 나온 뒤 카메라로 돌아가요(화면을 누르면 멈춰요). 우타·좌타 계산은 뒤 카메라와 같아요.",
                "카메라 속도", "보통 30이 기본이에요. 폰이 넉넉하면 60으로 올려요. TV 타격 연습과 같은 설정이에요.",
                "#놀이 (자유 스윙 · 티 배팅 · 리듬 타격)", "",
                "스트라이크 존", "플레이트 위에 내 몸에 맞춘 존이 보여요. 위쪽은 어깨와 엉덩이의 가운데, 아래쪽은 무릎이에요. 멀리 서면 화면 속 몸이 작아지니 존도 높이와 폭이 같이 작아져요. 손을 멈추고 서 있을 때만 천천히 따라 움직여요.",
                "배트 높이 막대", "배트를 가로로 들고 있으면 그 높이에 하늘색 막대가 떠요. 배트 끝과 손이 비슷한 높이일 때만 보여요. 배트 색을 아직 안 잡았으면 손 높이로 보여요.",
                "티 배팅", "존이 위 · 중간 · 아래 세 칸으로 나뉘고, 한 칸이 반투명 빨간색으로 켜져요. 맞는 순간의 배트 높이가 다시보기에 나와요. 다시보기에는 존과 목표 칸이 같이 그려지고, 배트가 가장 낮게 지나간 높이가 굵은 선으로 보여요(맞으면 초록, 안 맞으면 하늘색). 그래서 헛스윙이 존보다 위였는지 아래였는지 바로 알 수 있어요. 한 번 치면 다른 칸으로 바뀌어요.",
                "티 배팅 난이도", "쉬움(기본)은 배트가 존 안을 지나면 맞은 거예요. 빨간 칸까지 맞히면 '딱 맞았어요'예요. 보통은 빨간 칸을 지나야 맞아요. 어려움은 빨간 칸 안을 지나야 맞아요. 쉬움은 존 위아래로 조금, 보통은 빨간 칸 위아래로 조금 넉넉하게 봐요. 쉬움에서는 보통 세기로 휘둘러도 스윙으로 세요. 배트 높이는 공을 맞히는 순간쯤 배트가 가장 낮게 내려온 곳으로 봐요.",
                "리듬 타격", "타자 자리에 서서 기다리면 '삐, 삐, 삐익' 소리가 나요. '삐익'이 시작되는 때에 맞춰 공을 친다는 느낌으로 휘둘러요. 다시보기에 몇 초 빨랐는지, 늦었는지 나와요. 0.05초 안이면 딱 맞은 거예요. 폰 소리가 늦게 나는 만큼 조금 늦게 나올 수 있어요.",
                "#결과 보는 법", "",
                "머리 움직임", "준비 자세 때 머리 자리(노란 점선)에서 공 맞는 순간까지 옆으로 얼마나 움직였는지예요. 5cm 안이면 좋아요.",
                "엉덩이가 손보다 먼저", "엉덩이(노란 선)가 돌기 시작한 때와 손이 나가기 시작한 때를 비교해요. 엉덩이가 조금 먼저면 좋아요.",
                "배트 길", "맞는 구간에서 배트 끝이 올라가는지, 평평한지, 내려가는지예요. 배트 색을 못 잡았으면 손이 지나간 길로 봐요.",
                "값의 정확도", "대략적인 값이에요. 카메라 한 대로 한쪽 각도에서 보는 거라, 카메라 쪽으로 움직인 건 잘 안 보여요. cm는 보통 몸통 길이로 어림한 값이에요. 같은 자리에 폰을 두고 찍은 내 스윙끼리 비교할 때 가장 쓸모 있어요.",
                "시작 · 맞는 순간 자동 찾기", "손목 뼈대가 가장 빨리 움직이는 때를 맞는 순간으로 잡고, 거기서 거꾸로 가며 손이 멈춰 있던 마지막 때를 스윙 시작으로 잡아요. 비교할 때는 두 스윙의 시작과 맞는 순간을 맞춰 같이 재생해요. 틀리게 잡혔으면 －/＋로 한 장면씩 옮길 수 있어요.",
                "#준비와 기록", "",
                "배트 색과 바닥", "움직이는 배트 색만 배트로 봐요. 바닥처럼 1.5초 넘게 가만히 있는 같은 색은 빼요. 손에 든 배트는 가만히 있어도 그대로 봐요. 배트는 손에서 배트 길이쯤 안쪽에서만 찾아요.",
                "뼈대 그림", "어깨 · 팔꿈치 · 손목 · 엉덩이만 굵게 그리고, 앞뒤 장면과 부드럽게 이어요. 배트가 어깨나 머리 뒤로 가서 애매하면 배트 선은 잠깐 숨기고 손만 보여요.",
                "플레이트 보이기", "카메라 화면에 홈플레이트 모양을 겹쳐 그려요. 진짜 플레이트가 그 모양에 겹치게 폰을 옮기면 매번 같은 자리, 같은 각도로 찍을 수 있어요.",
                "최고 스윙", "마음에 드는 스윙에 ⭐를 누르면 저장돼요. 비교 화면에서 방금 스윙과 나란히, 또는 겹쳐서 볼 수 있어요.",
                "폰 자리", "45°는 타자 앞쪽 대각선(투수 쪽으로 45도, 약 3m)이에요. 측면은 홈플레이트 건너편 정면(약 3m)으로, TV 타격 연습 자리와 같아요.",
                "각도 45° · 측면", "메뉴나 '폰 놓기'에서 골라요. 45°는 타자 앞쪽 대각선, 투수 쪽이에요. 측면은 홈플레이트 건너편에서 타자 가슴을 정면으로 봐요(TV 타격 연습 자리와 같아요). 측면에서는 사람 그림과 플레이트 모양이 그 자리에 맞게 바뀌고, 기준 영상은 45°로 찍은 거라 쓰지 않아요. 판정 계산은 둘 다 같아요. 측면에서는 공을 앞에서 맞혔는지 늦게 맞혔는지(앞뒤 깊이)는 잘 안 보이고, 배트가 몸에 가려 안 보일 때가 있어요.",
                "기록", "스윙은 영상이 아니라 뼈대로 이 폰에만 저장돼요. 오늘 것과 최고 스윙만 남아요.",
                "#기준 영상", "",
                "좋은 기준 영상", "스윙 연습 폰 자리와 같은 각도(타자 앞쪽 대각선, 투수 쪽)에서 찍은 영상이 좋아요. 머리부터 발, 배트 끝까지 다 보이게, 카메라는 고정하고 확대 없이, 스윙 한 번이 들어 있으면 돼요.",
                "여러 개 넣고 고르기", "기준 영상은 " + MAX_REFS + "개까지 넣어 두고 '기준 영상 고르기'에서 골라 써요. 뼈대는 영상마다 처음 넣을 때 한 번만 뽑아 저장해서, 바꿔 골라도 다시 뽑지 않아요.",
                "영상은 폰에 그대로", "영상은 이 폰 안 원래 자리에 그대로 있고, 앱은 그 위치와 뽑은 뼈대만 기억해요. 영상을 옮기거나 지우면 뼈대만 보여요. 인터넷으로 올라가는 것은 없어요.",
                "영상+뼈대 · 뼈대만", "영상+뼈대는 원래 영상 위에 뽑은 뼈대를 겹쳐서, 타자가 있는 쪽을 크게 보여 줘요. 뼈대만은 몸 크기를 맞춘 막대 그림만 보여요.",
                "영상 속 타자 · 좌우 뒤집기", "영상 속 타자가 지금 설정(우타·좌타)과 반대 손이면 비교할 때 좌우를 뒤집어서 같은 방향으로 맞춰요. 영상+뼈대 화면은 영상 그대로 보여요.",
                "각도 확인", "어깨가 보이는 폭으로 기준 영상과 내 폰 자리가 비슷한 각도인지 봐요. 많이 다르면 노란 글씨로 알려 줘요. 같은 각도로 찍은 영상이 비교에 좋아요.",
                "AI 영상", "AI로 만든 영상은 손이나 배트 움직임이 어색할 때가 있어서 값이 틀어질 수 있어요. 이상하면 직접 찍은 스윙을 기준으로 써 보세요.",
                "#비교 화면", "",
                "맞추기", "'시작·맞는 순간'은 두 스윙의 시작과 맞는 순간을 맞춰서 같은 단계끼리 보여 줘요. '맞는 순간만'은 맞는 순간만 맞추고 나머지는 실제 시간대로 보여서, 누가 더 일찍 시작했는지 보여요. 둘 다 맞는 순간에서 잠깐 멈춰요.",
                "차이 한 줄", "맞는 순간 손 높이는 엉덩이를 0, 어깨를 100으로 친 값이라 키가 달라도 비교돼요. 시작→맞는 순간은 걸린 시간(초)이에요. cm로는 비교하지 않아요.",
                "색", "기준 영상은 초록, 최고 스윙은 노랑, 방금 스윙은 파랑이에요. 배트 끝과 손이 지나간 길도 같은 색으로 그려요.",
                "#소리", "",
                "배트·미트·함성", "배트·미트 소리는 Kenney의 Impact Sounds(CC0, 무료)예요. 함성은 앱에서 직접 만든 소리예요. 설정의 음성 탭에서 내 파일로 바꿀 수 있어요.");
    }

    // ---------------------------------------------------------------- the stick figure player

    /** Draws one or more swings as stick figures, played together (starts and contacts lined up). */
    private final class SwingView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final List<SwingMath.Swing> sw = new ArrayList<SwingMath.Swing>();
        final List<Integer> colors = new ArrayList<Integer>();
        final List<Integer> trails = new ArrayList<Integer>();
        final List<Boolean> mains = new ArrayList<Boolean>();
        /** for a side-by-side pane: the swing whose clock runs the playback */
        SwingMath.Swing syncTo;
        /** 1.4.0: drawn over the original video (points in video-height units, put at vox + x * vk), at the shown picture's time */
        boolean vid;
        float vox, voy, vk = 1, vidT = Float.NaN;
        /** 1.4.24: draw what each result is compared with (head band, hips/hands timing, flat-path fan) */
        boolean guides;
        private SwingMath.Result gm;
        private SwingMath.Swing gmOf;

        SwingView() {
            super(SwingActivity.this);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void add(SwingMath.Swing s, int color, boolean main) {
            add(s, color, main, 0);
        }

        /** trail = colour of this swing's bat and hand paths (0 = by phase: getting ready, contact, finish) */
        void add(SwingMath.Swing s, int color, boolean main, int trail) {
            sw.add(s);
            colors.add(color);
            mains.add(main);
            trails.add(trail);
        }

        private SwingMath.Swing master() {
            if (syncTo != null) return syncTo;
            for (int i = 0; i < sw.size(); i++) if (mains.get(i)) return sw.get(i);
            return sw.isEmpty() ? null : sw.get(0);
        }

        @Override
        protected void onDraw(Canvas c) {
            SwingMath.Swing m = master();
            if (m == null) return;
            float W = getWidth(), H = getHeight();
            float now = vid && !Float.isNaN(vidT) ? vidT : tm;
            if (vid) {
                SwingMath.Swing s = sw.get(0);
                float L = SwingMath.frameOf(s)[2];
                drawOne(c, s, colors.get(0), trails.get(0), now, 0, 0, vox, voy, vk, vk * L, false, false);
            } else {
                float scale = Math.min(W / 6f, H / 5.4f);
                float ox = W / 2, oy = H * 0.42f;
                for (int i = 0; i < sw.size(); i++) {
                    SwingMath.Swing s = sw.get(i);
                    float ts = s == m ? now : syncContactOnly ? s.t[s.contact] + (now - m.t[m.contact]) : SwingMath.syncTime(m, now, s);
                    float[] fr = SwingMath.frameOf(s);
                    drawOne(c, s, colors.get(i), trails.get(i), ts, fr[0], fr[1], ox, oy, scale / fr[2], scale, flipped(s), sw.size() > 1 && i > 0);
                }
            }
            if (guides) guideTiming(c, sw.get(0), now);
            // where we are in the swing
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(Ui.dp(12));
            p.setTextAlign(Paint.Align.RIGHT);
            float rel = now - m.t[m.contact];
            String phase = now < m.t[m.start] ? "준비" : now < m.t[m.contact] - 0.02f ? "스윙" : Math.abs(rel) <= 0.04f ? "맞는 순간" : "마무리";
            p.setColor(Math.abs(rel) <= 0.04f ? Ui.YELLOW : Ui.SUB2);
            c.drawText(phase, W - Ui.dp(8), Ui.dp(20), p);
        }

        /**
         * 1.4.29: the zone in three rows (the target row yellow in tee batting) and a thick line where the bat went
         * lowest around contact, the same height the result is worked out from: green when it was a hit, orange
         * when not, so a miss shows at once whether the bat went above or below. Ld = one torso length in point units.
         */
        private void zoneShapes(Canvas c, SwingMath.Swing s, ToScreen mp, float Ld) {
            if (Float.isNaN(s.zt) || Float.isNaN(s.zb) || s.zb <= s.zt || Ld <= 0) return;
            int kk = Math.max(0, Math.min(s.n() - 1, s.contact));
            float[] hm = SwingMath.hipMid(s, kk);
            if (Float.isNaN(hm[0])) hm = SwingMath.hipMid(s, Math.max(0, s.start));
            if (Float.isNaN(hm[0])) return;
            float ax = mp.x(hm[0] - 1.2f * Ld), bx = mp.x(hm[0] + 1.2f * Ld);
            float x0 = Math.min(ax, bx), x1 = Math.max(ax, bx);
            float y0 = mp.y(s.zt), y1 = mp.y(s.zb), ch = (y1 - y0) / 3;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x18FFFFFF);
            c.drawRect(x0, y0, x1, y1, p);
            if (s.teeRow >= 0 && s.teeRow <= 2) {
                float ry = y0 + (2 - s.teeRow) * ch;
                p.setColor(0x55FF3B3B);
                c.drawRect(x0, ry, x1, ry + ch, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(1));
            p.setColor(0x88FFFFFF);
            for (int i = 1; i < 3; i++) c.drawLine(x0, y0 + i * ch, x1, y0 + i * ch, p);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(0xCCFFFFFF);
            c.drawRect(x0, y0, x1, y1, p);
            if (Float.isNaN(s.hitQ)) return;
            float h = (s.zb - s.hitQ) / (s.zb - s.zt);
            boolean hit = s.drill != null ? s.drill.contains("맞았어요!") : h >= 0 && h <= 1;
            int col = hit ? Ui.GREEN : 0xFF5AC8FA; // 1.4.31: a miss in sky blue (orange looked like the red target row)
            float by = mp.y(s.hitQ), ext = 0.15f * (x1 - x0);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Ui.dp(7));
            p.setColor(0x99000000);
            c.drawLine(x0 - ext, by, x1 + ext, by, p);
            p.setStrokeWidth(Ui.dp(4));
            p.setColor(col);
            c.drawLine(x0 - ext, by, x1 + ext, by, p);
            String where = h < 0 ? "존보다 아래" : h > 1 ? "존보다 위" : ROW[Math.min(2, (int) (h * 3))];
            label(c, "배트가 지나간 높이 · " + where, (x0 + x1) / 2, by - Ui.dp(8), col);
        }

        private SwingMath.Result gres(SwingMath.Swing s) {
            if (gm == null || gmOf != s) {
                gm = SwingMath.measure(s);
                gmOf = s;
            }
            return gm;
        }

        private int gradeColor(String t) {
            return "ok".equals(t) ? Ui.GREEN : "warn".equals(t) ? Ui.YELLOW : "bad".equals(t) ? Ui.RED : Ui.SUB;
        }

        private void label(Canvas c, String t, float x, float y, int color) {
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(Ui.dp(11));
            p.setTextAlign(Paint.Align.CENTER);
            p.setFakeBoldText(true);
            float tw = p.measureText(t);
            x = Math.max(tw / 2 + Ui.dp(4), Math.min(getWidth() - tw / 2 - Ui.dp(4), x));
            p.setColor(0xB0000000);
            c.drawRoundRect(x - tw / 2 - Ui.dp(4), y - Ui.dp(12), x + tw / 2 + Ui.dp(4), y + Ui.dp(4), Ui.dp(4), Ui.dp(4), p);
            p.setColor(color);
            c.drawText(t, x, y, p);
            p.setFakeBoldText(false);
        }

        /**
         * 1.4.24: the head's good range (5 cm each side of where it started) and how far it has gone so far,
         * and the flat-path fan (12 degrees up and down) with the measured path through contact.
         * Ld = one torso length in point units (= 48 cm).
         */
        private void guideShapes(Canvas c, SwingMath.Swing s, float ts, ToScreen mp, float Ld, float unit) {
            SwingMath.Result g = gres(s);
            if (Ld <= 0 || s.start < 0 || s.contact <= s.start) return;
            float cm = Ld / SwingMath.TORSO_CM;
            // head
            float hx0 = SwingMath.x(s, s.start, SwingMath.NOSE), hy0 = SwingMath.y(s, s.start, SwingMath.NOSE);
            if (!Float.isNaN(hx0)) {
                float Y = mp.y(hy0), top = Y - 0.55f * unit, bot = Y + 0.55f * unit;
                float a = mp.x(hx0 - 5 * cm), b = mp.x(hx0 + 5 * cm);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x2E3DDC84);
                c.drawRect(Math.min(a, b), top, Math.max(a, b), bot, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(1.5f));
                p.setPathEffect(new DashPathEffect(new float[]{Ui.dp(3), Ui.dp(3)}, 0));
                p.setColor(0xAAFFC93C);
                for (int sg = -1; sg <= 1; sg += 2) {
                    float xx = mp.x(hx0 + sg * 9 * cm);
                    c.drawLine(xx, top, xx, bot, p);
                }
                p.setPathEffect(null);
                if (ts >= s.t[s.start]) {
                    // furthest so far (up to contact): the same number the result shows at contact
                    float best = 0, bx = hx0;
                    for (int f = s.start; f <= s.contact && f < s.n() && s.t[f] <= ts; f++) {
                        float h = SwingMath.x(s, f, SwingMath.NOSE);
                        if (!Float.isNaN(h) && Math.abs(h - hx0) > best) {
                            best = Math.abs(h - hx0);
                            bx = h;
                        }
                    }
                    int v = Math.round(best / cm);
                    int col = v <= 5 ? Ui.GREEN : v <= 9 ? Ui.YELLOW : Ui.RED;
                    float ay = top - Ui.dp(4), x0 = mp.x(hx0), x1 = mp.x(bx);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Ui.dp(3));
                    p.setColor(col);
                    c.drawLine(x0, ay, x1, ay, p);
                    c.drawLine(x0, ay - Ui.dp(5), x0, ay + Ui.dp(5), p);
                    c.drawLine(x1, ay - Ui.dp(5), x1, ay + Ui.dp(5), p);
                    label(c, "머리 " + v + "cm", (x0 + x1) / 2, ay - Ui.dp(8), col);
                }
            }
            // bat path through contact
            if (g.pathA >= 0 && g.pathB > g.pathA && g.pathB < s.n() && !Float.isNaN(g.angle) && ts >= s.t[g.pathB]) {
                boolean bat = g.angleFromBat;
                float ax = bat ? s.tip[g.pathA][0] : SwingMath.handX(s, g.pathA), ay = bat ? s.tip[g.pathA][1] : SwingMath.handY(s, g.pathA);
                float bx = bat ? s.tip[g.pathB][0] : SwingMath.handX(s, g.pathB);
                if (!Float.isNaN(ax) && !Float.isNaN(bx)) {
                    float X = mp.x(ax), Y = mp.y(ay);
                    float dir = mp.x(bx) >= X ? 1 : -1;
                    float len = 1.3f * unit;
                    double t12 = Math.toRadians(12);
                    path.reset();
                    path.moveTo(X, Y);
                    path.lineTo(X + dir * len * (float) Math.cos(t12), Y - len * (float) Math.sin(t12));
                    path.lineTo(X + dir * len * (float) Math.cos(t12), Y + len * (float) Math.sin(t12));
                    path.close();
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0x333DDC84);
                    c.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Ui.dp(1.5f));
                    p.setColor(0xCCFFFFFF);
                    p.setPathEffect(new DashPathEffect(new float[]{Ui.dp(4), Ui.dp(4)}, 0));
                    c.drawLine(X, Y, X + dir * len, Y, p);
                    p.setPathEffect(null);
                    double ang = Math.toRadians(g.angle);
                    int col = gradeColor(SwingActivity.gradePath(g)[0]);
                    float ex = X + dir * len * (float) Math.cos(ang), ey = Y - len * (float) Math.sin(ang);
                    p.setStrokeWidth(Ui.dp(3.5f));
                    p.setColor(col);
                    c.drawLine(X, Y, ex, ey, p);
                    String deg = (g.angle > 0 ? "+" : "") + Math.round(g.angle) + "°";
                    label(c, (bat ? "배트 " : "손 ") + deg, ex, ey - Ui.dp(8), col);
                }
            }
        }

        /** 1.4.24: a strip at the bottom: when the hips started turning and when the hands got going, with the play head */
        private void guideTiming(Canvas c, SwingMath.Swing s, float now) {
            SwingMath.Result g = gres(s);
            if (s.start < 0 || s.contact <= s.start || s.contact >= s.n()) return;
            float W = getWidth(), H = getHeight();
            float t0 = s.t[s.start] - 0.15f, t1 = s.t[s.contact] + 0.05f;
            if (!Float.isNaN(g.hipT)) t0 = Math.min(t0, g.hipT - 0.05f);
            float L = Ui.dp(14), R = W - Ui.dp(14), y = H - Ui.dp(14);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x99000000);
            c.drawRoundRect(Ui.dp(4), y - Ui.dp(34), W - Ui.dp(4), y + Ui.dp(10), Ui.dp(6), Ui.dp(6), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(Ui.SUB);
            c.drawLine(L, y, R, y, p);
            float k = (R - L) / Math.max(0.05f, t1 - t0);
            float xc = L + (s.t[s.contact] - t0) * k;
            p.setColor(Ui.YELLOW);
            c.drawLine(xc, y - Ui.dp(6), xc, y + Ui.dp(6), p);
            if (!Float.isNaN(g.hipT) && !Float.isNaN(g.handT)) {
                float xh = L + (g.hipT - t0) * k, xn = L + (g.handT - t0) * k;
                int col = gradeColor(SwingActivity.gradeHip(g)[0]);
                p.setStrokeWidth(Ui.dp(5));
                p.setColor(col);
                c.drawLine(Math.min(xh, xn), y, Math.max(xh, xn) + 1, y, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.YELLOW);
                c.drawCircle(xh, y, Ui.dp(5), p);
                p.setColor(Ui.GREEN);
                c.drawCircle(xn, y, Ui.dp(5), p);
                boolean close = Math.abs(xh - xn) < Ui.dp(70);
                label(c, "엉덩이", xh - (close && xh <= xn ? Ui.dp(26) : close ? -Ui.dp(26) : 0), y - Ui.dp(12), Ui.YELLOW);
                label(c, "손", xn + (close && xh <= xn ? Ui.dp(18) : close ? -Ui.dp(18) : 0), y - Ui.dp(12), Ui.GREEN);
            } else {
                label(c, "엉덩이·손 시작 못 봤어요", W / 2, y - Ui.dp(12), Ui.SUB);
            }
            // play head
            if (now >= t0 && now <= t1) {
                float xp = L + (now - t0) * k;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(2));
                p.setColor(0xFFFFFFFF);
                c.drawLine(xp, y - Ui.dp(9), xp, y + Ui.dp(7), p);
            }
        }

        /**
         * One swing at time ts. A point (x, y) goes to (ox ± (x - fx) * k, oy + (y - fy) * k); unit = one torso length on
         * the screen (sizes of the head and the head box).
         */
        private SwingMath.Swing tOf;
        private float tLen = Float.NaN;

        /** 1.4.31: the swing's torso length (start to contact), kept for the swing shown */
        private float torsoOf(SwingMath.Swing s) {
            if (tOf != s) {
                tOf = s;
                tLen = SwingMath.torso(s, Math.max(0, s.start), Math.max(Math.max(0, s.start) + 1, Math.min(s.n(), s.contact + 1)));
            }
            return tLen;
        }

        private int nearestFrame(SwingMath.Swing s, float ts) {
            int best = 0;
            for (int f = 1; f < s.n(); f++) if (Math.abs(s.t[f] - ts) < Math.abs(s.t[best] - ts)) best = f;
            return best;
        }

        private float smooth3(float a, float b, float c) {
            if (Float.isNaN(b)) return b;
            float sm = 2 * b, w = 2;
            if (!Float.isNaN(a)) { sm += a; w++; }
            if (!Float.isNaN(c)) { sm += c; w++; }
            return sm / w;
        }

        private void drawOne(Canvas c, SwingMath.Swing s, int color, int trail, float ts, float fx, float fy, float ox, float oy,
                             float k, float unit, boolean mirror, boolean second) {
            ToScreen mp = new ToScreen(fx, fy, ox, oy, k, mirror);
            float[] tip = new float[2];
            float[] now = SwingMath.at(s, ts, tip);
            // 1.4.31: smoothed over the frames either side (1-2-1), so the lines do not shake
            float L = torsoOf(s);
            int fN = nearestFrame(s, ts);
            float dt = s.n() > 1 ? Math.max(0.005f, (s.t[s.n() - 1] - s.t[0]) / (s.n() - 1)) : 0;
            if (dt > 0) {
                float[] ta = new float[2], tb = new float[2];
                float[] a = SwingMath.at(s, ts - dt, ta), b2 = SwingMath.at(s, ts + dt, tb);
                for (int q = 0; q < now.length; q++) now[q] = smooth3(a[q], now[q], b2[q]);
                for (int q = 0; q < 2; q++) tip[q] = smooth3(ta[q], tip[q], tb[q]);
            }
            boolean batOk = SwingMath.batSure(s, fN, L);
            // head box at the start
            float hx0 = SwingMath.x(s, s.start, SwingMath.NOSE), hy0 = SwingMath.y(s, s.start, SwingMath.NOSE);
            if (!second && !Float.isNaN(hx0)) {
                float X = mp.x(hx0), Y = mp.y(hy0);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(1.5f));
                p.setColor(0x88FFC93C);
                p.setPathEffect(new DashPathEffect(new float[]{Ui.dp(4), Ui.dp(4)}, 0));
                float r = 0.3f * unit;
                c.drawRect(X - r, Y - r * 1.15f, X + r, Y + r * 1.15f, p);
                p.setPathEffect(null);
            }
            if (guides && !second) zoneShapes(c, s, mp, k > 0 ? unit / k : 0);
            if (guides && !second) guideShapes(c, s, ts, mp, k > 0 ? unit / k : 0, unit);
            // 1.4.33: with the glow on, arms white (the second swing keeps its colour), the bat in the result colour
            boolean gl = glowOn;
            int armC = gl && !second ? Glow.ARMS : color;
            trailBat = gl ? batColor(s) : 0;
            // paths up to now, smoothed: bat tip and hands
            trail(c, s, true, 0, ts, mp, trail, second, Ui.dp(trail != 0 ? 3.5f : 3));
            trail(c, s, false, Math.max(0, s.start), ts, mp, trail, second, Ui.dp(trail != 0 ? 2.5f : 1.5f));
            // body
            p.setStyle(Paint.Style.STROKE);
            float bw = Ui.dp(gl ? 5 : 6); // 1.4.31: thicker and simpler; 1.4.33 a little thinner under the light
            p.setStrokeWidth(bw);
            p.setColor(armC);
            for (int[] b : SwingMath.DRAW_BONES) {
                float x1 = now[b[0] * 2], y1 = now[b[0] * 2 + 1], x2 = now[b[1] * 2], y2 = now[b[1] * 2 + 1];
                if (Float.isNaN(x1) || Float.isNaN(x2)) continue;
                if (gl) Glow.halo(c, p, mp.x(x1), mp.y(y1), mp.x(x2), mp.y(y2), armC, bw);
                c.drawLine(mp.x(x1), mp.y(y1), mp.x(x2), mp.y(y2), p);
            }
            // hip line in yellow
            float hx1 = now[SwingMath.LHIP * 2], hx2 = now[SwingMath.RHIP * 2];
            if (!Float.isNaN(hx1) && !Float.isNaN(hx2) && !second) {
                p.setStrokeWidth(Ui.dp(6));
                p.setColor(Ui.YELLOW);
                c.drawLine(mp.x(hx1), mp.y(now[SwingMath.LHIP * 2 + 1]), mp.x(hx2), mp.y(now[SwingMath.RHIP * 2 + 1]), p);
            }
            // neck to head, and the head
            float nx = now[0], ny = now[1];
            float[] sh = {Float.NaN, Float.NaN};
            if (!Float.isNaN(now[SwingMath.LSH * 2]) && !Float.isNaN(now[SwingMath.RSH * 2])) {
                sh[0] = (now[SwingMath.LSH * 2] + now[SwingMath.RSH * 2]) / 2;
                sh[1] = (now[SwingMath.LSH * 2 + 1] + now[SwingMath.RSH * 2 + 1]) / 2;
            }
            if (!Float.isNaN(nx)) {
                // 1.4.31: the head stays as one circle (head movement is judged from it), no neck line
                p.setStrokeWidth(Ui.dp(3));
                p.setColor(armC);
                c.drawCircle(mp.x(nx), mp.y(ny), 0.22f * unit, p);
            }
            // bat from the hands to the tip
            float hx = (Float.isNaN(now[SwingMath.LWR * 2]) || Float.isNaN(now[SwingMath.RWR * 2])) ? Float.NaN
                    : (now[SwingMath.LWR * 2] + now[SwingMath.RWR * 2]) / 2;
            float hy = Float.isNaN(hx) ? Float.NaN : (now[SwingMath.LWR * 2 + 1] + now[SwingMath.RWR * 2 + 1]) / 2;
            // 1.4.31: only when the bat is sure; behind the shoulders or unclear only the hands show
            if (batOk && !Float.isNaN(tip[0]) && !Float.isNaN(hx)) {
                if (gl) {
                    Glow.line(c, p, mp.x(hx), mp.y(hy), mp.x(tip[0]), mp.y(tip[1]), second ? color : batColor(s), Ui.dp(6));
                } else {
                    p.setStrokeWidth(Ui.dp(6));
                    p.setColor(0xFFC98B4A);
                    c.drawLine(mp.x(hx), mp.y(hy), mp.x(tip[0]), mp.y(tip[1]), p);
                }
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.YELLOW);
                c.drawCircle(mp.x(tip[0]), mp.y(tip[1]), Ui.dp(5), p);
            }
            // joints
            p.setStyle(Paint.Style.FILL);
            p.setColor(armC);
            for (int j = SwingMath.LSH; j <= SwingMath.RHIP; j++) { // 1.4.31: shoulders, elbows, wrists, hips only
                if (Float.isNaN(now[j * 2])) continue;
                c.drawCircle(mp.x(now[j * 2]), mp.y(now[j * 2 + 1]), Ui.dp(3.5f), p);
            }
        }

        /**
         * 1.4.0: the bat tip (tip = true) or hands path from frame `from` up to time ts, smoothed (weighted average
         * of 5 frames) and drawn as curves through the middles of the points, so it does not zigzag.
         */
        /** 1.4.33: the bat's result colour for the trails being drawn (0 = glow off, the old colours) */
        private int trailBat;

        private void trail(Canvas c, SwingMath.Swing s, boolean tip, int from, float ts, ToScreen mp, int trail, boolean second, float width) {
            int n = s.n();
            int last = from - 1;
            while (last + 1 < n && s.t[last + 1] <= ts) last++;
            if (last <= from) return;
            int m = last - from + 1;
            float tL = tip ? torsoOf(s) : Float.NaN;
            boolean extra = last + 1 < n && s.t[last + 1] > s.t[last];
            float[] rx = new float[m + 1], ry = new float[m + 1];
            int[] fi = new int[m + 1];
            for (int i = 0; i < m; i++) {
                int f = from + i;
                rx[i] = tip ? s.tip[f][0] : SwingMath.handX(s, f);
                ry[i] = tip ? s.tip[f][1] : SwingMath.handY(s, f);
                if (tip && !SwingMath.batSure(s, f, tL)) rx[i] = ry[i] = Float.NaN; // 1.4.31: no jumps to lost spots
                fi[i] = f;
            }
            int cnt = m;
            if (extra) {
                // the bit from the last frame to now
                float a = (ts - s.t[last]) / (s.t[last + 1] - s.t[last]);
                float nx = tip ? s.tip[last + 1][0] : SwingMath.handX(s, last + 1);
                float ny = tip ? s.tip[last + 1][1] : SwingMath.handY(s, last + 1);
                if (a > 0.02f && !Float.isNaN(nx) && !Float.isNaN(rx[m - 1])) {
                    rx[m] = rx[m - 1] + (nx - rx[m - 1]) * a;
                    ry[m] = ry[m - 1] + (ny - ry[m - 1]) * a;
                    fi[m] = last;
                    cnt = m + 1;
                }
            }
            float[] xs = new float[cnt], ys = new float[cnt];
            int[] col = new int[cnt];
            final int[] w = {1, 2, 3, 2, 1};
            for (int i = 0; i < cnt; i++) {
                col[i] = trail != 0 ? (tip ? trail : (trail & 0x00FFFFFF) | 0xAA000000)
                        : trailBat != 0 ? (tip ? Glow.alpha(trailBat, 0.87f) : (second ? 0x886FB3FF : 0x99FFFFFF))
                        : tip ? (fi[i] < s.contact - 1 ? 0xAA6FB3FF : fi[i] <= s.contact + 1 ? 0xFFFFC93C : 0xAAFF6B5E)
                        : (second ? 0x886FB3FF : 0x883DDC84);
                if (Float.isNaN(rx[i]) || Float.isNaN(ry[i])) {
                    xs[i] = Float.NaN;
                    ys[i] = Float.NaN;
                    continue;
                }
                float sx = 0, sy = 0, sw = 0;
                for (int d = -2; d <= 2; d++) {
                    int q = i + d;
                    if (q < 0 || q >= cnt || Float.isNaN(rx[q]) || Float.isNaN(ry[q])) continue;
                    sx += rx[q] * w[d + 2];
                    sy += ry[q] * w[d + 2];
                    sw += w[d + 2];
                }
                if (i == cnt - 1) { // the newest point stays where it is, so the path reaches the bat
                    sx = rx[i];
                    sy = ry[i];
                    sw = 1;
                }
                xs[i] = mp.x(sx / sw);
                ys[i] = mp.y(sy / sw);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(width);
            int i = 0;
            while (i < cnt) {
                if (Float.isNaN(xs[i])) {
                    i++;
                    continue;
                }
                int j = i;
                while (j + 1 < cnt && !Float.isNaN(xs[j + 1]) && col[j + 1] == col[i]) j++;
                int e = j + 1 < cnt && !Float.isNaN(xs[j + 1]) ? j + 1 : j; // joined to the next colour's first point
                if (e > i) {
                    path.reset();
                    path.moveTo(xs[i], ys[i]);
                    for (int q = i + 1; q < e; q++) path.quadTo(xs[q], ys[q], (xs[q] + xs[q + 1]) / 2, (ys[q] + ys[q + 1]) / 2);
                    path.lineTo(xs[e], ys[e]);
                    if (trailBat != 0) Glow.haloPath(c, p, path, col[i] | 0xFF000000, width);
                    p.setColor(col[i]);
                    c.drawPath(path, p);
                }
                i = j + 1;
            }
        }
    }

    /** where a skeleton point goes on the screen */
    private static final class ToScreen {
        final float fx, fy, ox, oy, k;
        final boolean mirror;

        ToScreen(float fx, float fy, float ox, float oy, float k, boolean mirror) {
            this.fx = fx;
            this.fy = fy;
            this.ox = ox;
            this.oy = oy;
            this.k = k;
            this.mirror = mirror;
        }

        float x(float x) {
            float d = (x - fx) * k;
            return ox + (mirror ? -d : d);
        }

        float y(float y) {
            return oy + (y - fy) * k;
        }
    }
}
