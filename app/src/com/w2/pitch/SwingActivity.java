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

    // playback
    private float tm, tFrom, tTo;
    private boolean playing = true, overlayMode;
    private long lastTick;
    private final List<SwingView> views = new ArrayList<SwingView>();
    private SeekBar seek;
    private Button playB;

    // reference video
    private volatile boolean extracting, cancelExtract;
    private volatile float extractProg;
    private String extractMsg;
    private TextView progTv;
    private ProgressBar progBar;

    // ---------------------------------------------------------------- life cycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        Ui.density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("w2pitch", MODE_PRIVATE);
        poseWanted = PoseHelper.wanted(this);
        Shot.prep(this, prefs); // test build only: the orientation the screen check asks for
        rhb = prefs.getBoolean("bat_rhb", true);
        plateOn = prefs.getBoolean("plate_show", true);
        wholeBat = prefs.getBoolean("bat_whole", true);
        speedIdx = prefs.getInt("sw_speed", 1);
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
            ref = Shot.fakeSwing(!rhb);
            ref.ref = true;
        }
        switch (n) {
            case "place": show(S_PLACE); break;
            case "cam": show(S_CAM); break;
            case "replay": show(S_REPLAY); break;
            case "compare": compareRef = false; overlayMode = false; show(S_COMPARE); break;
            case "compare_over": compareRef = false; overlayMode = true; show(S_COMPARE); break;
            case "compare_ref": compareRef = true; overlayMode = false; show(S_COMPARE); break;
            case "list": show(S_LIST); break;
            case "ref": ref = null; show(S_REF); break;
            case "ref_done": show(S_REF); break;
            case "help": showHelp(); break;
            default: break;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        applyOrientation();
        hideBars();
        if (screen == S_CAM) startCamera();
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        resumed = false;
        camera.stop();
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        cancelExtract = true;
        ui.removeCallbacksAndMessages(null);
        if (pose != null) pose.close();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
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
        if (resumed) camera.start();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 7 && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
            if (screen == S_CAM && resumed) camera.start();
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
            r = 0.85f * kidH;
        } else {
            cp = (A[0] + A[1]) / 2;
            cq = (A[2] + A[3]) / 2;
            r = 0.95f * kidH;
        }
        float[] b = unorient(cp, cq);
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
        boolean upright = feetSeen && sy < hy && hy < ay && (Float.isNaN(ky) || (ky > hy && ky < ay))
                && (ky - hy > 0.06f * kidH || Float.isNaN(ky)); // knees well below the hips: not sitting
        boolean feetOnLine = feetSeen && ay > A[2] - 0.18f && ay < A[2] + 0.15f;
        boolean small = feetSeen && ay - sy <= 0.40f * kidH, big = feetSeen && ay - sy >= 1.4f * kidH;
        boolean standing = inPlace && upright && feetOnLine && !small && !big;
        // 1.3.3: what is missing, in plain words, for the status line
        batterWhy = !seen ? "사람이 안 보여요" : !inPlace ? "회색 사람 안에 서 주세요"
                : !feetSeen ? "발까지 보이게 서 주세요 (폰을 조금 뒤로)" : !upright ? "앉거나 숙이면 안 세요. 똑바로 서 주세요"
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
        return batterOn && near;
    }

    private static float nz(float v) {
        return Float.isNaN(v) ? -1 : v;
    }

    /** main thread: a new set of body points from the live camera */
    private void onBody(long t, float[] body, float aspect) {
        liveBody = body;
        liveAspect = aspect;
        if (screen != S_CAM) return;
        if (t0Nanos < 0) t0Nanos = t;
        float ts = (t - t0Nanos) / 1e9f;
        if (!followBatter(body, ts)) return;
        float[] p = new float[body.length];
        for (int i = 0; i < SwingMath.JOINTS; i++) {
            p[i * 2] = body[i * 2] * aspect;  // picture-height units
            p[i * 2 + 1] = body[i * 2 + 1];
        }
        float[] tip = null;
        if (tracker.hasColor() && Math.abs(tipAt - t) < 45_000_000L && !Float.isNaN(tipP)) tip = new float[]{tipP * aspect, tipQ};
        SwingMath.Swing s = catcher.add(ts, p, tip, rhb);
        if (s != null) {
            s.when = System.currentTimeMillis();
            today.add(s);
            saveToday();
            shown = s;
            toast("스윙을 찾았어요");
            show(S_REPLAY);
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
        List<String> r = readLines(new File(dir(), "ref.txt"));
        ref = r.isEmpty() ? null : SwingMath.fromLine(r.get(0));
        if (ref != null) ref.ref = true;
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
        File f = new File(dir(), "ref.txt");
        if (ref == null) f.delete();
        else {
            List<String> l = new ArrayList<String>();
            l.add(SwingMath.toLine(ref));
            writeLines(f, l);
        }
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
        screen = s;
        hideBars();
        views.clear();
        seek = null;
        playB = null;
        progTv = null;
        progBar = null;
        boolean cam = s == S_CAM;
        camBox.setVisibility(cam ? View.VISIBLE : View.GONE);
        if (cam) {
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
                r = sv;
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(340), -1);
            rp.leftMargin = Ui.dp(12);
            body.addView(r, rp);
        } else {
            body.setOrientation(LinearLayout.VERTICAL);
            body.addView(left, new LinearLayout.LayoutParams(-1, 0, 1));
            body.addView(right, Ui.lpTop(-1, -2, 8));
        }
        outer.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        return outer;
    }

    // ---------------------------------------------------------------- 1. placing the phone

    private View placeScreen() {
        LinearLayout left = Ui.vbox(this);
        left.addView(new PlaceView(), new LinearLayout.LayoutParams(-1, 0, 1));
        left.addView(hint("폰은 타자 앞쪽 대각선, 투수 쪽으로 45도 방향 약 3m, 가슴 높이에 가로로 세워요. "
                + "TV 타격 연습 자리(홈플레이트 건너편 정면)와는 달라요. TV는 없어도 되고, 공 없이 빈 스윙으로 해요."), Ui.lpTop(-1, -2, 6));
        LinearLayout right = Ui.vbox(this);
        LinearLayout cHand = chips("타자", new String[]{"우타", "좌타"}, rhb ? 0 : 1, i -> {
            rhb = i == 0;
            save();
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
        // 1.3.4: which person engine (new MediaPipe / old ML Kit), to compare on the phone
        LinearLayout cEngine = chips("사람 인식", PoseHelper.ENGINE_NAMES_UI, PoseHelper.wanted(this) == 1 ? 0 : 1, i -> {
            poseWanted = i == 0 ? 1 : 0;
            prefs.edit().putInt(PoseHelper.PREF, poseWanted).apply();
            show(S_PLACE);
        });
        if (land()) {
            // lying down: two to a row so the column fits without scrolling
            right.addView(Ui.row(this, 8, cHand, cEngine));
            right.addView(cSlow, Ui.lpTop(-1, -2, 8));
            right.addView(Ui.row(this, 8, cBat, cPlate), Ui.lpTop(-1, -2, 8));
        } else {
            right.addView(cHand);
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
            setContentDescription("위에서 본 배치도: 스윙 연습 폰은 타자 앞쪽 대각선, 투수 쪽으로 45도, 약 3미터");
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
        f.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        // 1.3.1: the words and buttons sit beside the camera picture (a strip on the right lying
        // down, a band at the bottom standing up), and the picture gets smaller to make room,
        // so nothing covers the gray person or the plate drawing
        camInfo = Ui.text(this, "", 13, Ui.YELLOW, true);
        // 1.3.3: a fixed number of lines (what is missing, then why the last movement did or did not count)
        camInfo.setLineSpacing(0, 1f);
        camInfo.setMinLines(land ? 4 : 2);
        camInfo.setMaxLines(land ? 4 : 2);
        camInfo.setEllipsize(android.text.TextUtils.TruncateAt.END);

        LinearLayout bar = Ui.vbox(this);
        bar.setBackground(Ui.round(0xE6151A22, Ui.LINE, 14, 1));
        bar.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(10));
        bar.setClickable(true);
        bar.addView(camInfo, new LinearLayout.LayoutParams(-1, -2));
        TextView how = Ui.text(this, "회색 사람 그림에 몸을 맞춰 서서 준비 자세로 1초 멈췄다가 스윙하면, 끝나자마자 느린 다시보기가 떠요. 오늘 한 스윙 " + today.size() + "번.",
                12, Ui.TEXT, false);
        if (land) {
            // lying down the words get what room is left and scroll if they need to
            ScrollView hs = new ScrollView(this);
            hs.addView(how, new ScrollView.LayoutParams(-1, -2));
            bar.addView(hs, Ui.lpTop(-1, 0, 4));
            ((LinearLayout.LayoutParams) hs.getLayoutParams()).weight = 1;
        } else {
            bar.addView(how, Ui.lpTop(-1, -2, 4));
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
        Button[] bs = {colorB, plateB, listB};
        if (land) {
            for (int i = 0; i < bs.length; i++) {
                bs[i].setTextSize(13);
                bar.addView(bs[i], Ui.lpTop(-1, Ui.dp(Ui.H), i == 0 ? 8 : 6));
            }
        } else {
            LinearLayout r = new LinearLayout(this);
            for (int i = 0; i < bs.length; i++) {
                bs[i].setTextSize(12);
                r.addView(bs[i], Ui.weight(1, i == 0 ? 0 : 6));
            }
            bar.addView(r, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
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
            int[] a = new int[2], b = new int[2];
            v.getLocationOnScreen(a);
            live.getLocationOnScreen(b);
            MotionEvent me = MotionEvent.obtain(e);
            me.offsetLocation(a[0] - b[0], a[1] - b[1]);
            boolean used = live.dispatchTouchEvent(me);
            me.recycle();
            return used;
        });
        return f;
    }

    /** 1.3.1: width of the word and button strip beside the camera picture, lying down */
    private static final int CAM_STRIP = 230;

    /** the camera picture sits under the top bar and beside (lying down) or above (standing up) the strip */
    private void fitCamBox(View top, View bar) {
        if (screen != S_CAM) return;
        boolean land = land();
        int th = top.getHeight();
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) bar.getLayoutParams();
        if (land && blp.topMargin != th + Ui.dp(6)) {
            blp.topMargin = th + Ui.dp(6);
            bar.setLayoutParams(blp);
        }
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) camBox.getLayoutParams();
        int l = insL, t = th, r = insR, b = insB;
        if (land) r += Ui.dp(CAM_STRIP) + Ui.dp(16);
        else b += bar.getHeight() + Ui.dp(16);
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

        Guide(float ox, float oy, float w, float h) {
            float H = 0.64f * h;
            cx = ox + w / 2;
            floorY = oy + 0.74f * h;
            pxPerM = H / VIEW_KID_H;
            horizonY = floorY - VIEW_CAM_H * pxPerM;
            dir = rhb ? -1 : 1; // toward the catcher on the picture
        }

        float[] at(float u, float w, float v) {
            float lat = dir * (u * VIEW_C + w * VIEW_S);
            float k = VIEW_D / (VIEW_D + u * VIEW_S - w * VIEW_C);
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

        @Override
        protected void onDraw(Canvas c) {
            if (screen != S_CAM || camera.dispW <= 0) return;
            float ox = camera.offX, oy = camera.offY, w = camera.dispW, h = camera.dispH;
            Guide g = new Guide(ox, oy, w, h);
            // guide person: the same see-through batter as TV batting (BatterFigure), turned the way
            // he looks from the front diagonal: the near (pitcher side) half bigger and lower,
            // the far (catcher side) half smaller, chest toward the plate.
            int sv = c.save();
            c.concat(g.turn());
            BatterFigure.draw(c, g.cx, g.floorY, VIEW_KID_H * g.pxPerM, g.dir, true, 130);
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
                p.setTextSize(Ui.dp(11));
                p.setShadowLayer(Ui.dp(2), 0, 0, 0xFF000000);
                // the words on the open side of the plate (away from the batter), never off the picture
                float ly = sumY / PLATE_UW.length + Ui.dp(4);
                String away = g.dir > 0 ? "← 홈플레이트를 여기에" : "홈플레이트를 여기에 →";
                float tw = p.measureText(away);
                if (g.dir > 0 && maxX + Ui.dp(8) + tw <= ox + w - Ui.dp(4)) {
                    p.setTextAlign(Paint.Align.LEFT);
                    c.drawText(away, maxX + Ui.dp(8), ly, p);
                } else if (g.dir < 0 && minX - Ui.dp(8) - tw >= ox + Ui.dp(4)) {
                    p.setTextAlign(Paint.Align.RIGHT);
                    c.drawText(away, minX - Ui.dp(8), ly, p);
                } else {
                    p.setTextAlign(Paint.Align.CENTER);
                    float yy = Math.min(maxY + Ui.dp(16), oy + h - Ui.dp(4));
                    c.drawText("홈플레이트를 여기에 맞춰요", (minX + maxX) / 2, yy, p);
                }
                p.clearShadowLayer();
            }
            // live stick figure
            float[] b = liveBody;
            if (b != null) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(3));
                p.setColor(batterOn ? Ui.GREEN : 0x99A0AAB8); // grey: seen, but not the batter
                for (int[] bn : SwingMath.BONES) {
                    float x1 = b[bn[0] * 2], y1 = b[bn[0] * 2 + 1], x2 = b[bn[1] * 2], y2 = b[bn[1] * 2 + 1];
                    if (Float.isNaN(x1) || Float.isNaN(x2)) continue;
                    c.drawLine(ox + x1 * w, oy + y1 * h, ox + x2 * w, oy + y2 * h, p);
                }
                if (!Float.isNaN(b[0])) c.drawCircle(ox + b[0] * w, oy + b[1] * h, Ui.dp(10), p);
            }
            if (tracker.found && !Float.isNaN(tipP)) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.YELLOW);
                c.drawCircle(ox + tipP * w, oy + tipQ * h, Ui.dp(6), p);
            }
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
        LinearLayout left = Ui.vbox(this);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
        SwingView sv = new SwingView();
        sv.add(s, s.ref ? Ui.GREEN : Ui.TEXT, true);
        views.add(sv);
        box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        TextView tag = Ui.text(this, (isBest(s) ? "⭐ 최고 스윙" : s.ref ? "🎬 기준 영상" : "방금 스윙") + " · " + speedName(), 12, Ui.TEXT, true);
        tag.setBackground(Ui.round(0xCC0E1116, 0, 8, 0));
        tag.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        tl.setMargins(Ui.dp(8), Ui.dp(8), 0, 0);
        box.addView(tag, tl);
        left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        left.addView(controls(true), Ui.lpTop(-1, -2, 6));
        left.addView(Ui.text(this, "파랑: 배트 끝(준비) · 노랑: 맞는 구간 · 빨강: 마무리 · 초록: 손 · 노란 점선: 처음 머리 자리", 11, Ui.SUB, false), Ui.lpTop(-1, -2, 4));

        LinearLayout right = Ui.vbox(this);
        right.addView(metrics(s, true));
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
        right.addView(main(Ui.longButton(this, "다시 스윙하기", false, v -> show(S_CAM))), Ui.lpTop(-1, -2, 8));
        return frame("느린 다시보기", left, right, true);
    }

    private static SwingMath.Swing copyOf(SwingMath.Swing s) {
        SwingMath.Swing o = SwingMath.fromLine(SwingMath.toLine(s));
        return o == null ? s : o;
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
                if (playing) {
                    tm += dt * SPEEDS[speedIdx];
                    if (tm > tTo) tm = tFrom;
                }
                for (SwingView sv : views) sv.invalidate();
                if (seek != null && tTo > tFrom) seek.setProgress(Math.round((tm - tFrom) / (tTo - tFrom) * 1000));
            }
            if (screen == S_CAM) {
                live.invalidate();
                if (camInfo != null) {
                    float[] b = liveBody;
                    boolean body = b != null && batterOn;
                    String s = b == null ? "사람이 안 보여요" : batterOn ? "타자 보여요" : batterWhy;
                    s += tracker.hasColor() ? (tracker.found ? " · 배트 보여요" : " · 배트 안 보여요") : " · 배트 색 아직 안 잡음";
                    PoseHelper ph = pose;
                    if (ph != null) s += " · " + ph.label(); // 1.3.4: which person engine, how fast
                    // 1.3.3: why the last movement was or was not counted as a swing
                    if (batterOn && catcher.note != null && SystemClock.elapsedRealtime() - catcher.noteAtMs < 3000) s += "\n" + catcher.note;
                    camInfo.setText(s);
                    camInfo.setTextColor(body ? Ui.GREEN : Ui.YELLOW);
                }
            }
            if (extracting && progTv != null) {
                int pc = Math.min(99, Math.round(extractProg * 100));
                progTv.setText("뼈대 뽑는 중 " + pc + "%");
                if (progBar != null) progBar.setProgress(pc);
            }
            ui.postDelayed(this, 16);
        }
    };

    // ---------------------------------------------------------------- 4. compare

    private SwingMath.Swing compareOther() {
        // the swing to compare against the best: the one shown, or the newest that is not the best
        if (shown != null && !shown.ref && !isBest(shown)) return shown;
        for (int i = today.size() - 1; i >= 0; i--) if (!isBest(today.get(i))) return today.get(i);
        return null;
    }

    private boolean compareRef;

    private View compareScreen() {
        SwingMath.Swing main = compareRef ? ref : best;
        SwingMath.Swing other = compareOther();
        String title = compareRef ? "기준 영상과 비교" : "최고 스윙과 비교";
        if (main == null || other == null) {
            LinearLayout c = Ui.vbox(this);
            c.setGravity(Gravity.CENTER);
            String msg = compareRef ? (ref == null ? "아직 기준 영상이 없어요. 먼저 영상을 넣어 주세요." : "아직 오늘 스윙이 없어요. 먼저 스윙해 주세요.")
                    : (best == null ? "아직 최고 스윙이 없어요. 마음에 드는 스윙에서 ⭐를 눌러 주세요." : "비교할 다른 스윙이 아직 없어요. 한 번 더 스윙해 주세요.");
            TextView t = Ui.text(this, msg, 14, Ui.SUB2, false);
            t.setGravity(Gravity.CENTER);
            c.addView(t);
            c.addView(Ui.longButton(this, compareRef && ref == null ? "기준 영상 넣기" : "스윙하러 가기", false,
                    v -> show(compareRef && ref == null ? S_REF : S_CAM)), Ui.lpTop(-1, -2, 12));
            return frame(title, c, new View(this), false);
        }
        startPlayback(main);
        int mainColor = compareRef ? Ui.GREEN : Ui.YELLOW;
        LinearLayout left = Ui.vbox(this);
        if (overlayMode) {
            FrameLayout box = new FrameLayout(this);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            SwingView sv = new SwingView();
            sv.add(main, mainColor, true);
            sv.add(other, 0xFF6FB3FF, false);
            views.add(sv);
            box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            TextView tag = Ui.text(this, (compareRef ? "초록: 기준 영상" : "노랑: 최고") + " · 파랑: 방금", 12, Ui.TEXT, true);
            tag.setBackground(Ui.round(0xCC0E1116, 0, 8, 0));
            tag.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
            tl.setMargins(Ui.dp(8), Ui.dp(8), 0, 0);
            box.addView(tag, tl);
            left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            LinearLayout two = new LinearLayout(this);
            two.addView(pane(main, mainColor, compareRef ? "🎬 기준 영상" : "⭐ 최고 스윙", main), new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -1, 1);
            p2.leftMargin = Ui.dp(8);
            two.addView(pane(other, 0xFF6FB3FF, "방금 스윙", main), p2);
            left.addView(two, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        left.addView(controls(false), Ui.lpTop(-1, -2, 6));

        LinearLayout right = Ui.vbox(this);
        LinearLayout r = new LinearLayout(this);
        r.addView(Ui.secondary(this, overlayMode ? "나란히 보기" : "겹쳐 보기", v -> {
            overlayMode = !overlayMode;
            show(S_COMPARE);
        }), Ui.weight(1, 0));
        r.addView(Ui.secondary(this, compareRef ? "⭐ 최고 스윙과 비교" : "🎬 기준 영상과 비교", v -> {
            compareRef = !compareRef;
            show(S_COMPARE);
        }), Ui.weight(1, 6));
        right.addView(r, new LinearLayout.LayoutParams(-1, Ui.dp(Ui.H)));
        SwingMath.Result mm = SwingMath.measure(main), mo = SwingMath.measure(other);
        String times = String.format(Locale.US, "스윙 시간(시작→맞는 순간): %s %.2f초 · 방금 %.2f초",
                compareRef ? "기준" : "최고", mm.swingTime, mo.swingTime);
        right.addView(hint(land() && overlayMode ? times
                : "두 스윙의 시작과 맞는 순간을 맞춰서 같이 재생해요. 스윙이 더 빠르거나 느려도 같은 단계끼리 보여요. "
                + "몸 크기는 어깨~엉덩이 길이로 맞췄어요. " + times), Ui.lpTop(-1, -2, 8));
        if (compareRef) {
            String flip = ref.rhb != rhb ? " 영상 속 타자가 " + (ref.rhb ? "우타" : "좌타") + "라서 좌우를 뒤집었어요." : "";
            right.addView(hint("AI 영상은 손이나 배트 움직임이 어색할 때가 있어요. 값이 이상하면 직접 찍은 스윙을 기준으로 써 보세요." + flip), Ui.lpTop(-1, -2, 6));
        }
        if (land() && overlayMode) {
            right.addView(metricsTitled(compareRef ? "기준 영상" : "최고 스윙", main), Ui.lpTop(-1, -2, 4));
            right.addView(metricsTitled("방금 스윙", other), Ui.lpTop(-1, -2, 4));
        }
        return frame(title, left, right, true);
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
        SwingView sv = new SwingView();
        if (s != main) sv.syncTo = main;
        sv.add(s, color, s == main);
        views.add(sv);
        box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        TextView tag = Ui.text(this, label, 12, color, true);
        tag.setBackground(Ui.round(0xCC0E1116, 0, 8, 0));
        tag.setPadding(Ui.dp(6), Ui.dp(2), Ui.dp(6), Ui.dp(2));
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        tl.setMargins(Ui.dp(6), Ui.dp(6), 0, 0);
        box.addView(tag, tl);
        c.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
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
        list.addView(refB, Ui.lpTop(-1, Ui.dp(52), 10));
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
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
        LinearLayout req = panel();
        req.addView(Ui.text(this, "이런 영상이 좋아요", 12, Ui.SUB, false));
        req.addView(Ui.text(this, "스윙 연습 폰 자리와 같은 각도(타자 앞쪽 대각선, 투수 쪽)에서. 머리부터 발, 배트 끝까지 다 보이게. 카메라는 고정, 확대 없이. 스윙 한 번.",
                12, Ui.TEXT, false), Ui.lpTop(-1, -2, 4));
        if (extracting) {
            LinearLayout box = Ui.vbox(this);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            box.setPadding(Ui.dp(24), Ui.dp(16), Ui.dp(24), Ui.dp(16));
            progTv = Ui.text(this, "뼈대 뽑는 중", 15, Ui.TEXT, true);
            box.addView(progTv);
            progBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            progBar.setMax(100);
            box.addView(progBar, Ui.lpTop(-1, Ui.dp(14), 8));
            box.addView(Ui.text(this, "처음 한 번만 해요. 다 되면 영상 대신 뼈대만 써요.", 12, Ui.SUB, false), Ui.lpTop(-2, -2, 8));
            left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
            right.addView(req);
            right.addView(Ui.secondary(this, "그만두기", v -> cancelExtract = true), Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        } else if (ref == null) {
            LinearLayout box = Ui.vbox(this);
            box.setGravity(Gravity.CENTER);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            TextView em = Ui.text(this, "🎬", 34, Ui.TEXT, false);
            box.addView(em);
            box.addView(Ui.text(this, extractMsg != null ? extractMsg : "아직 기준 영상이 없어요", 13, extractMsg != null ? Ui.YELLOW : Ui.SUB, false), Ui.lpTop(-2, -2, 6));
            left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
            right.addView(req);
            right.addView(hint("영상은 이 폰 안에만 두고, 앱이나 인터넷으로 올라가지 않아요. 뽑은 뼈대만 이 앱 안에 저장해요."), Ui.lpTop(-1, -2, 8));
            right.addView(main(Ui.longButton(this, "폰에서 영상 고르기", false, v -> pickVideo())), Ui.lpTop(-1, -2, 10));
        } else {
            startPlayback(ref);
            FrameLayout box = new FrameLayout(this);
            box.setBackground(Ui.round(Ui.CAM_BG, Ui.LINE, 12, 1));
            SwingView sv = new SwingView();
            sv.add(ref, Ui.GREEN, true);
            views.add(sv);
            box.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            TextView tag = Ui.text(this, "🎬 기준 영상에서 뽑은 뼈대", 12, Ui.GREEN, true);
            tag.setBackground(Ui.round(0xCC0E1116, 0, 8, 0));
            tag.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
            tl.setMargins(Ui.dp(8), Ui.dp(8), 0, 0);
            box.addView(tag, tl);
            left.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
            left.addView(controls(true), Ui.lpTop(-1, -2, 6));

            LinearLayout hand = panel();
            hand.addView(chips("영상 속 타자", new String[]{"우타", "좌타"}, ref.rhb ? 0 : 1, i -> {
                ref.rhb = i == 0;
                saveRef();
                show(S_REF);
            }));
            hand.addView(Ui.text(this, "지금 설정은 " + (rhb ? "우타" : "좌타") + "라서 " + (ref.rhb == rhb ? "그대로 써요." : "좌우를 뒤집어서 써요."), 12, Ui.SUB2, false), Ui.lpTop(-1, -2, 6));
            SwingMath.Result rm = SwingMath.measure(ref);
            SwingMath.Swing mine = best != null ? best : today.isEmpty() ? null : today.get(today.size() - 1);
            String angle;
            int ac = Ui.SUB2;
            if (mine == null || Float.isNaN(rm.shoulderRatio)) angle = "각도: 내 스윙을 찍으면 내 폰 자리와 비교해 알려줘요";
            else {
                float d = Math.abs(rm.shoulderRatio - SwingMath.measure(mine).shoulderRatio);
                if (d < 0.18f) {
                    angle = "각도: 내 폰 자리와 비슷해요 (어깨가 보이는 폭으로 비교)";
                    ac = Ui.GREEN;
                } else {
                    angle = "각도: 내 폰 자리와 많이 달라요. 같은 각도로 찍은 영상이 비교에 좋아요";
                    ac = Ui.YELLOW;
                }
            }
            hand.addView(Ui.text(this, angle, 12, ac, false), Ui.lpTop(-1, -2, 4));
            right.addView(hand);
            right.addView(adjust(ref), Ui.lpTop(-1, -2, 6));
            if (!land()) // lying down there is no room; the same words are in the ⓘ help
                right.addView(hint("손이 가장 빨라지는 때를 맞는 순간으로, 거기서 거꾸로 가며 손이 멈춰 있던 마지막 때를 시작으로 잡아요. "
                        + "앞의 기다리는 시간과 편집으로 끊긴 부분은 빼요."), Ui.lpTop(-1, -2, 6));
            LinearLayout r = new LinearLayout(this);
            r.addView(Ui.secondary(this, "다른 영상으로", v -> pickVideo()), Ui.weight(1, 0));
            r.addView(Ui.secondary(this, "지우기", v -> {
                ref = null;
                saveRef();
                extractMsg = null;
                show(S_REF);
            }), Ui.weight(1, 6));
            right.addView(main(r), Ui.lpTop(-1, Ui.dp(Ui.H), 8));
            right.addView(main(Ui.longButton(this, "기준 영상과 비교", false, v -> {
                compareRef = true;
                show(S_COMPARE);
            })), Ui.lpTop(-1, -2, 8));
        }
        return frame("기준 영상", left, right, true);
    }

    private void pickVideo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("video/*");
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
        extract(data.getData());
    }

    /** Pulls the body points out of the picked video, once, on a background thread. The video is only read. */
    private void extract(final Uri uri) {
        if (extracting) return;
        extracting = true;
        cancelExtract = false;
        extractProg = 0;
        extractMsg = null;
        show(S_REF);
        new Thread(() -> {
            String err = null;
            SwingMath.Swing out = null;
            MediaMetadataRetriever mr = new MediaMetadataRetriever();
            PoseDetector det = null;
            try {
                mr.setDataSource(SwingActivity.this, uri);
                long durMs = parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0);
                int frames = (int) parseLong(mr.extractMetadata(32 /* METADATA_KEY_VIDEO_FRAME_COUNT, Android 9+ */), 0);
                float fps = frames > 0 && durMs > 0 ? frames * 1000f / durMs : 30;
                if (fps < 10 || fps > 240) fps = 30;
                int step = fps > 45 ? Math.round(fps / 30f) : 1;
                float useFps = fps / step;
                long useMs = Math.min(durMs, 20_000);
                int n = Math.max(1, (int) (useMs / 1000f * useFps));
                det = PoseDetection.getClient(new PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build());
                java.lang.reflect.Method byIndex = null;
                if (android.os.Build.VERSION.SDK_INT >= 28 && frames > 0) {
                    try {
                        byIndex = MediaMetadataRetriever.class.getMethod("getFrameAtIndex", int.class);
                    } catch (Exception ignored) {
                    }
                }
                List<float[]> pts = new ArrayList<float[]>();
                List<Float> ts = new ArrayList<Float>();
                for (int i = 0; i < n && !cancelExtract; i++) {
                    Bitmap b = null;
                    int idx = i * step;
                    try {
                        if (byIndex != null && idx < frames) b = (Bitmap) byIndex.invoke(mr, idx);
                    } catch (Exception ignored) {
                        b = null;
                    }
                    if (b == null) b = mr.getFrameAtTime((long) (idx / fps * 1_000_000L), MediaMetadataRetriever.OPTION_CLOSEST);
                    extractProg = (i + 1f) / n;
                    if (b == null) continue;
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
                    pts.add(p);
                    ts.add(idx / fps);
                }
                if (cancelExtract) err = "그만뒀어요";
                else {
                    SwingMath.Swing s = new SwingMath.Swing();
                    int m = pts.size();
                    s.t = new float[m];
                    s.p = new float[m][];
                    s.tip = new float[m][];
                    for (int i = 0; i < m; i++) {
                        s.t[i] = ts.get(i);
                        s.p[i] = pts.get(i);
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
                try {
                    mr.release();
                } catch (Exception ignored) {
                }
                if (det != null) det.close();
            }
            final SwingMath.Swing res = out;
            final String msg = err;
            ui.post(() -> {
                extracting = false;
                if (res != null) {
                    ref = res;
                    saveRef();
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
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("스윙 연습 설명")
                .setMessage("어떻게 알아보나요 (인식 기준)\n"
                        + "· 사람: 회색 사람 그림 안에 발까지 보이게 똑바로 서서 잠깐(약 0.4초) 있으면 '타자 보여요'가 돼요. 그림 밖에 있는 사람, 앉아 있는 사람, 옷걸이의 옷은 안 봐요.\n"
                        + "· 스윙: 손목이 짧은 시간에 아주 빠르게, 그리고 길게(몸통 길이의 반 넘게) 움직이면 스윙 한 번으로 세요. 천천히 휘두르거나 손만 까딱하면 안 세요. 스윙 바로 뒤(1.2초 안)의 움직임도 안 세요.\n"
                        + "· 배트: '배트 색'으로 잡아 둔 색이 손 가까이에 있을 때만 배트로 봐요. 색을 못 잡았으면 손이 지나간 길로 봐요.\n"
                        + "· 화면 아래 노란 글씨가 지금 무엇이 모자란지(발이 안 보여요, 손이 덜 빨랐어요 같은) 알려 줘요. 초록 글씨면 준비된 거예요.\n\n"
                        + "머리 움직임: 준비 자세 때 머리 자리(노란 점선)에서 공 맞는 순간까지 옆으로 얼마나 움직였는지예요. 5cm 안이면 좋아요.\n\n"
                        + "엉덩이가 손보다 먼저: 엉덩이(노란 선)가 돌기 시작한 때와 손이 나가기 시작한 때를 비교해요. 엉덩이가 조금 먼저면 좋아요.\n\n"
                        + "배트 길: 맞는 구간에서 배트 끝이 올라가는지, 평평한지, 내려가는지예요. 배트 색을 못 잡았으면 손이 지나간 길로 봐요.\n\n"
                        + "대략적인 값이에요. 카메라 한 대로 한쪽 각도에서 보는 거라, 카메라 쪽으로 움직인 건 잘 안 보여요. cm는 보통 몸통 길이로 어림한 값이에요. "
                        + "같은 자리에 폰을 두고 찍은 내 스윙끼리 비교할 때 가장 쓸모 있어요.\n\n"
                        + "시작·맞는 순간 자동 찾기: 손목 뼈대가 가장 빨리 움직이는 때를 맞는 순간으로 잡고, 거기서 거꾸로 가며 손이 멈춰 있던 마지막 때를 스윙 시작으로 잡아요. "
                        + "비교할 때는 두 스윙의 시작과 맞는 순간을 맞춰 같이 재생해요. 틀리게 잡혔으면 －/＋로 한 장면씩 옮길 수 있어요.\n\n"
                        + "플레이트 보이기: 카메라 화면에 홈플레이트 모양을 겹쳐 그려요. 진짜 플레이트가 그 모양에 겹치게 폰을 옮기면 매번 같은 자리, 같은 각도로 찍을 수 있어요.\n\n"
                        + "최고 스윙: 마음에 드는 스윙에 ⭐를 누르면 저장돼요. 비교 화면에서 방금 스윙과 나란히, 또는 겹쳐서 볼 수 있어요.\n\n"
                        + "폰 자리: 타자 앞쪽 대각선(투수 쪽으로 45도, 약 3m)이에요. TV 타격 연습은 지금처럼 홈플레이트 건너편 정면이에요.\n\n"
                        + "기준 영상: 스윙 연습과 같은 각도로 찍은 영상이어야 해요. 폰에서 골라 넣으면 처음 한 번 뼈대를 뽑아 두고, 영상은 이 폰 안 원래 자리에 그대로 있어요. "
                        + "영상 속 타자가 반대 손이면 좌우를 뒤집어요. AI 영상은 손이나 배트 움직임이 어색할 때가 있어서 값이 틀어질 수 있어요.\n\n"
                        + "기록: 스윙은 영상이 아니라 뼈대로 이 폰에만 저장돼요. 오늘 것과 최고 스윙만 남아요.")
                .setPositiveButton("닫기", null)
                .show();
    }

    // ---------------------------------------------------------------- the stick figure player

    /** Draws one or more swings as stick figures, played together (starts and contacts lined up). */
    private final class SwingView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final List<SwingMath.Swing> sw = new ArrayList<SwingMath.Swing>();
        final List<Integer> colors = new ArrayList<Integer>();
        final List<Boolean> mains = new ArrayList<Boolean>();
        /** for a side-by-side pane: the swing whose clock runs the playback */
        SwingMath.Swing syncTo;

        SwingView() {
            super(SwingActivity.this);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void add(SwingMath.Swing s, int color, boolean main) {
            sw.add(s);
            colors.add(color);
            mains.add(main);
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
            float scale = Math.min(W / 6f, H / 5.4f);
            float ox = W / 2, oy = H * 0.42f;
            for (int i = 0; i < sw.size(); i++) {
                SwingMath.Swing s = sw.get(i);
                float ts = s == m ? tm : SwingMath.syncTime(m, tm, s);
                drawOne(c, s, colors.get(i), ts, ox, oy, scale, sw.size() > 1 && i > 0);
            }
            // where we are in the swing
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(Ui.dp(12));
            p.setTextAlign(Paint.Align.RIGHT);
            float rel = tm - m.t[m.contact];
            String phase = tm < m.t[m.start] ? "준비" : tm < m.t[m.contact] - 0.02f ? "스윙" : Math.abs(rel) <= 0.04f ? "맞는 순간" : "마무리";
            p.setColor(Math.abs(rel) <= 0.04f ? Ui.YELLOW : Ui.SUB2);
            c.drawText(phase, W - Ui.dp(8), Ui.dp(20), p);
        }

        private void drawOne(Canvas c, SwingMath.Swing s, int color, float ts, float ox, float oy, float scale, boolean second) {
            float[] fr = SwingMath.frameOf(s);
            boolean mirror = s.rhb != rhb;
            float k = scale / fr[2];
            // to the screen
            float[] tip = new float[2];
            float[] now = SwingMath.at(s, ts, tip);
            // head box at the start
            float hx0 = SwingMath.x(s, s.start, SwingMath.NOSE), hy0 = SwingMath.y(s, s.start, SwingMath.NOSE);
            if (!second && !Float.isNaN(hx0)) {
                float X = sx(hx0, fr, ox, k, mirror), Y = sy(hy0, fr, oy, k);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dp(1.5f));
                p.setColor(0x88FFC93C);
                p.setPathEffect(new DashPathEffect(new float[]{Ui.dp(4), Ui.dp(4)}, 0));
                float r = 0.3f * scale;
                c.drawRect(X - r, Y - r * 1.15f, X + r, Y + r * 1.15f, p);
                p.setPathEffect(null);
            }
            // paths up to now: bat tip (by phase) and hands
            p.setStyle(Paint.Style.STROKE);
            for (int f = 1; f < s.n() && s.t[f] <= ts; f++) {
                float ax = s.tip[f - 1][0], ay = s.tip[f - 1][1], bx = s.tip[f][0], by = s.tip[f][1];
                if (Float.isNaN(ax) || Float.isNaN(bx)) continue;
                p.setStrokeWidth(Ui.dp(3));
                p.setColor(f < s.contact - 1 ? 0xAA6FB3FF : f <= s.contact + 1 ? 0xFFFFC93C : 0xAAFF6B5E);
                c.drawLine(sx(ax, fr, ox, k, mirror), sy(ay, fr, oy, k), sx(bx, fr, ox, k, mirror), sy(by, fr, oy, k), p);
            }
            p.setStrokeWidth(Ui.dp(1.5f));
            p.setColor(second ? 0x886FB3FF : 0x883DDC84);
            for (int f = Math.max(1, s.start); f < s.n() && s.t[f] <= ts; f++) {
                float ax = SwingMath.handX(s, f - 1), ay = SwingMath.handY(s, f - 1), bx = SwingMath.handX(s, f), by = SwingMath.handY(s, f);
                if (Float.isNaN(ax) || Float.isNaN(bx)) continue;
                c.drawLine(sx(ax, fr, ox, k, mirror), sy(ay, fr, oy, k), sx(bx, fr, ox, k, mirror), sy(by, fr, oy, k), p);
            }
            // body
            p.setStrokeWidth(Ui.dp(4));
            p.setColor(color);
            for (int[] b : SwingMath.BONES) {
                float x1 = now[b[0] * 2], y1 = now[b[0] * 2 + 1], x2 = now[b[1] * 2], y2 = now[b[1] * 2 + 1];
                if (Float.isNaN(x1) || Float.isNaN(x2)) continue;
                c.drawLine(sx(x1, fr, ox, k, mirror), sy(y1, fr, oy, k), sx(x2, fr, ox, k, mirror), sy(y2, fr, oy, k), p);
            }
            // hip line in yellow
            float hx1 = now[SwingMath.LHIP * 2], hx2 = now[SwingMath.RHIP * 2];
            if (!Float.isNaN(hx1) && !Float.isNaN(hx2) && !second) {
                p.setStrokeWidth(Ui.dp(6));
                p.setColor(Ui.YELLOW);
                c.drawLine(sx(hx1, fr, ox, k, mirror), sy(now[SwingMath.LHIP * 2 + 1], fr, oy, k), sx(hx2, fr, ox, k, mirror), sy(now[SwingMath.RHIP * 2 + 1], fr, oy, k), p);
            }
            // neck to head, and the head
            float nx = now[0], ny = now[1];
            float[] sh = {Float.NaN, Float.NaN};
            if (!Float.isNaN(now[SwingMath.LSH * 2]) && !Float.isNaN(now[SwingMath.RSH * 2])) {
                sh[0] = (now[SwingMath.LSH * 2] + now[SwingMath.RSH * 2]) / 2;
                sh[1] = (now[SwingMath.LSH * 2 + 1] + now[SwingMath.RSH * 2 + 1]) / 2;
            }
            if (!Float.isNaN(nx)) {
                p.setStrokeWidth(Ui.dp(3));
                p.setColor(color);
                float HX = sx(nx, fr, ox, k, mirror), HY = sy(ny, fr, oy, k);
                if (!Float.isNaN(sh[0])) c.drawLine(sx(sh[0], fr, ox, k, mirror), sy(sh[1], fr, oy, k), HX, HY + 0.15f * scale, p);
                c.drawCircle(HX, HY, 0.22f * scale, p);
            }
            // bat from the hands to the tip
            float hx = (Float.isNaN(now[SwingMath.LWR * 2]) || Float.isNaN(now[SwingMath.RWR * 2])) ? Float.NaN
                    : (now[SwingMath.LWR * 2] + now[SwingMath.RWR * 2]) / 2;
            float hy = Float.isNaN(hx) ? Float.NaN : (now[SwingMath.LWR * 2 + 1] + now[SwingMath.RWR * 2 + 1]) / 2;
            if (!Float.isNaN(tip[0]) && !Float.isNaN(hx)) {
                p.setStrokeWidth(Ui.dp(6));
                p.setColor(0xFFC98B4A);
                c.drawLine(sx(hx, fr, ox, k, mirror), sy(hy, fr, oy, k), sx(tip[0], fr, ox, k, mirror), sy(tip[1], fr, oy, k), p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.YELLOW);
                c.drawCircle(sx(tip[0], fr, ox, k, mirror), sy(tip[1], fr, oy, k), Ui.dp(5), p);
            }
            // joints
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            for (int j = 1; j < SwingMath.JOINTS; j++) {
                if (Float.isNaN(now[j * 2])) continue;
                c.drawCircle(sx(now[j * 2], fr, ox, k, mirror), sy(now[j * 2 + 1], fr, oy, k), Ui.dp(3.5f), p);
            }
        }

        private float sx(float x, float[] fr, float ox, float k, boolean mirror) {
            float d = (x - fr[0]) * k;
            return ox + (mirror ? -d : d);
        }

        private float sy(float y, float[] fr, float oy, float k) {
            return oy + (y - fr[1]) * k;
        }
    }
}
