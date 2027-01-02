package com.w2.pitch;

import java.io.File;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.Image;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 1.0.0 batting practice, its own module. The pitching screens (MainActivity) are not touched.
 *
 * One phone stands beside the batter. Its screen is the TV picture (sent with Smart View or
 * Google Cast): a pitcher throws a pitch the app makes up, so the app knows to the hundredth of a
 * second when the ball reaches the plate. The same phone's camera follows the bright tape on the
 * bat tip and sees when it passes the front of the plate. Both times are on this one phone's
 * clock, so nothing has to be matched between phones; the delay of the TV is measured once.
 *
 * A second phone can be the help camera (catcher spot or floor): it only sends how far across
 * the plate the bat tip reached, no video.
 */
public class BatActivity extends Activity implements CameraController.Listener, RemoteServer.Host, RemoteServer.BatAux {

    // ---------------------------------------------------------------- screens
    static final int S_SETUP = 0, S_PITCHER = 1, S_SIDE = 2, S_PLAY = 3, S_SUMMARY = 4, S_AUX = 5;
    private int screen = S_SETUP;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Voice voice;
    private FrameLayout root, camBox, page;
    private TextureView camTv, vidTv;
    private SideOverlay overlay;
    private BatView batView;
    private CameraController camera;
    private final BatTracker tracker = new BatTracker();
    private RemoteServer remote;
    private boolean resumed;

    // ---------------------------------------------------------------- settings (saved)
    private int mode;          // 0 fixed number of pitches, 1 at-bats
    private int countIdx;      // index into COUNTS / ABS
    private int pickMode;      // 0 app mixes, 1 set order, 2 picked on the remote
    private boolean rhb = true, previewKind, showInset = true;
    /** 1.4.3: front camera (see yourself on this phone); the batting camera's speed, 30 (default) or 60 */
    private boolean batFront;
    private int batFps = 30;
    private int insL, insR, insB;
    private int pitcherKind;   // 0 3D figure, 1 own video, 2 (1.4.8) the AI pitcher video inside the app
    private int auxKind;       // 0 none, 1 catcher spot, 2 floor
    private int tvLagMs = -1;  // -1 = not measured yet
    private float plateX = 0.5f, zTop = 0.35f, zBot = 0.65f;
    private boolean pitcherLeft = true, flip;
    /** 1.0.2: true = the whole bat is one colour (no tape needed); false = tape on the bat tip */
    private boolean wholeBat = true;
    private final BatPitch.Maker maker = new BatPitch.Maker();

    static final int[] COUNTS = {10, 20, 30, 0};
    static final int[] ABS = {3, 5, 9, 0};

    // ---------------------------------------------------------------- session
    private boolean running, paused, done;
    private int thrown, hits, misses, early, late, takes;
    // 1.1.3: batted-ball results
    private int bhHits, bhDoubles, bhHomers, bhOuts, bhFouls;
    private float lastDh = Float.NaN;
    /** the 3D model pitcher from the app (null = not in this build) */
    private Model3D model;
    private VidSprite spriteCache;
    private String spriteStamp;
    private boolean keyBusy;
    private int balls, strikes, outs, pas, walks, ks, abHits;
    private BatPitch cur, last;
    private long tArrive; // nanoTime the ball reaches the plate on this phone's screen
    private static final int P_IDLE = 0, P_COUNT = 1, P_WIND = 2, P_FLY = 3, P_RESULT = 4;
    private int phase = P_IDLE;
    private long countEnd;
    private String lastTitle, lastLine;
    private int lastColor = Ui.TEXT;
    private final List<float[]> log = new ArrayList<float[]>(); // type, kmh, result, dt, speed, strike
    private boolean waitingRemote;

    // ---------------------------------------------------------------- swing seen by the camera (camera thread)
    private static final int RING = 64;
    private final long[] rt = new long[RING];
    private final float[] rp = new float[RING], rq = new float[RING];
    private final boolean[] rf = new boolean[RING];
    private int rn;
    private volatile long judgeFrom, judgeUntil; // nanoTime window where a swing counts
    private volatile boolean judging;
    private int tsMode = -1; // 0 = same as nanoTime, 1 = elapsedRealtime, 2 = unknown (smallest delay)
    private int tsVotes0, tsVotes1, tsVotesN;
    private long minOff = Long.MAX_VALUE, minOffAt;
    private volatile long lastSwingAt;
    /** 1.1.0: wrist / arm points from on-device pose detection (ML Kit), side camera only */
    private boolean poseOn = true;
    private PoseHelper pose;
    /** 1.3.4: the person engine the user picked (PoseHelper.PREF) */
    private volatile int poseWanted = 1;
    private volatile float lastSwingKmh = Float.NaN;

    // help camera report (main phone)
    private volatile long auxAt;
    private volatile float auxR = Float.NaN;

    // TV lag test
    private boolean calib;
    private final List<long[]> calFlash = new ArrayList<long[]>();
    private final List<Long> calT = new ArrayList<Long>();
    private final List<float[]> calL = new ArrayList<float[]>();
    private volatile boolean calRecording;

    // video pitcher
    private MediaPlayer player;
    private boolean playerReady, videoFailed;
    private int vidRel;
    private Surface vidSurface;

    // help camera phone (this phone)
    private String auxTarget;
    private boolean auxLinked;
    private float auxIn = 0.35f, auxOut = 0.65f;
    private int auxSent;
    private String auxLast = "";
    private float swingMax = Float.NaN;
    private long swingLastMove;
    private boolean swingOn;

    private boolean pickColorNext;

    // ---------------------------------------------------------------- life cycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.forgetScroll("bat");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        Ui.fitScreen(this); // 1.4.11: a smaller phone shows the whole screen smaller, as one picture
        prefs = getSharedPreferences("w2pitch", MODE_PRIVATE);
        glowOn = Glow.on(this);
        BatterFigure.init(this, prefs);
        History.init(this, prefs);
        poseWanted = PoseHelper.wanted(this);
        Shot.prep(this, prefs); // test build only: the orientation the screen check asks for
        loadPrefs();
        applyOrientation();
        voice = new Voice(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        root.setKeepScreenOn(true);
        vidTv = new TextureView(this);
        vidTv.setVisibility(View.GONE);
        root.addView(vidTv, new FrameLayout.LayoutParams(-1, -1));
        batView = new BatView(this);
        batView.setVisibility(View.GONE);
        // 1.1.3: the 3D pitcher, put in at build time (missing in builds without the model)
        try {
            java.io.InputStream in = getAssets().open(Model3D.ASSET);
            model = Model3D.load(in);
            in.close();
        } catch (Exception | OutOfMemoryError e) {
            model = null;
        }
        root.addView(batView, new FrameLayout.LayoutParams(-1, -1));
        camBox = new FrameLayout(this);
        camBox.setBackgroundColor(Ui.CAM_BG);
        camTv = new TextureView(this);
        camBox.addView(camTv, new FrameLayout.LayoutParams(-1, -1));
        overlay = new SideOverlay();
        camBox.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        camBox.setVisibility(View.GONE);
        root.addView(camBox, new FrameLayout.LayoutParams(-1, -1));
        page = new FrameLayout(this);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets in) {
                page.setPadding(in.getSystemWindowInsetLeft(), 0, in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
                insL = in.getSystemWindowInsetLeft();
                insR = in.getSystemWindowInsetRight();
                insB = in.getSystemWindowInsetBottom();
                return in;
            }
        });

        camera = new CameraController(this, camTv, this);
        camera.flip180 = flip;

        vidTv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                vidSurface = new Surface(st);
                if (player != null) player.setSurface(vidSurface);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                fitVideo();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                if (player != null) {
                    try {
                        player.setSurface(null);
                    } catch (Exception ignored) {
                    }
                }
                vidSurface = null;
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });

        // 1.4.18: the app's one server (the same as in pitching): connected phones stay connected,
        // and the remote's screen changes to batting by itself
        remote = RemoteServer.shared(this);

        String open = getIntent().getStringExtra("open");
        openedFor = open;
        // 1.4.25: opened for the help camera: no settings screen behind the phone list, as in pitching
        if ("aux".equals(open)) showAuxWait();
        else showSetup();
        if ("side".equals(open)) showSide();
        else if ("qr".equals(open)) showRemoteQr();
        else if ("aux".equals(open)) askAuxTarget(getIntent().getBooleanExtra("auto", false));
        Shot.run(this, this::runShot);
    }

    /** test build only (screen check): opens one screen by name */
    private void runShot(String n) {
        switch (n) {
            case "setup_basic": setTab = 0; showSetup(); break;
            case "setup_adv": setTab = 1; showSetup(); break;
            case "setup_voice": setTab = 2; showSetup(); break;
            case "setup_help": setTab = 0; showSetup(); showSetupHelp(); break;
            case "qr": showRemoteQr(); break;
            case "pitcher": showPitcher(); break;
            case "side": showSide(); break;
            case "placement": showPlacement(); break;
            case "play": showPlay(); break;
            case "play_bar": // 1.4.9: the bat held level, as a bar on the zone
                showPlay();
                ui.postDelayed(new Runnable() {
                    public void run() {
                        batView.setLiveBat(0.55f);
                        ui.postDelayed(this, 200);
                    }
                }, 1200);
                break;
            case "play_fly": // 1.4.8: a ball on its way, frozen just inside the hit window
                showPlay();
                ui.postDelayed(new Runnable() {
                    public void run() {
                        BatPitch bp = maker.next(rhb, batView.figure.rightHanded);
                        bp.rx = -0.45f;
                        bp.ry = 1.75f;
                        batView.pitch = bp;
                        batView.tRelease = System.nanoTime() - (long) ((bp.flight - 0.05f) * 1e9);
                        batView.invalidate();
                        ui.postDelayed(new Runnable() {
                            public void run() {
                                batView.tRelease = System.nanoTime() - (long) ((bp.flight - 0.05f) * 1e9);
                                ui.postDelayed(this, 30);
                            }
                        }, 30);
                    }
                }, 1500);
                break;
            case "summary": showSummary(); break;
            case "aux": askAuxTarget(); break;
            case "calibrate": askCalibrate(); break;
            default: break;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.holdScreen(this, true); // 1.4.11
        resumed = true;
        applyOrientation();
        hideBars();
        if (needsCamera()) startCamera();
        updateGuideSensor();
        PairUi.resumed(this);
        if (screen != S_AUX && !askingAux) restartServer();
    }

    @Override
    protected void onPause() {
        Ui.holdScreen(this, false); // 1.4.11
        PairUi.paused(this);
        resumed = false;
        if (voice != null && voice.recording()) {
            voice.stopRecord(false);
            VoicePanel.refreshAll();
        }
        stopGuideSensor();
        if (running && !paused) setPaused(true);
        stopCamera();
        if (player != null && player.isPlaying()) player.pause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (pose != null) pose.close();
        if (voice != null) voice.release();
        // 1.4.18: the server is not stopped: the pitching screen under this one takes it back
        releasePlayer();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideBars();
    }

    @SuppressWarnings("deprecation")
    private void hideBars() {
        // 1.2.0: the phone's back/home buttons show; only while playing (the picture goes to the TV) they hide
        int f = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN;
        if (screen == S_PLAY) f |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        getWindow().getDecorView().setSystemUiVisibility(f);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        Ui.fitScreen(this);
        if (calib) return;
        redraw();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                camera.updateTransform();
                fitVideo();
            }
        }, 300);
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case S_PITCHER:
                showSetup();
                break;
            case S_SIDE:
                if ("side".equals(openedFor)) finish();
                else showSetup();
                break;
            case S_PLAY:
                endSession(true);
                break;
            case S_SUMMARY:
                showSetup();
                break;
            case S_AUX:
                auxTarget = null;
                if ("aux".equals(openedFor)) finish();
                else showSetup();
                break;
            default:
                super.onBackPressed();
        }
    }

    private void redraw() {
        switch (screen) {
            case S_PITCHER: showPitcher(); break;
            case S_SIDE: showSide(); break;
            case S_PLAY: showPlay(); break;
            case S_SUMMARY: showSummary(); break;
            case S_AUX: showAux(); break;
            default: showSetup();
        }
    }

    /**
     * 1.2.1: batting follows the home screen's 화면 방향 (자동 회전 / 가로 고정 / 세로 고정). Before, this
     * screen always went by the phone's own rotation setting, so with the home set to 가로 고정 and the
     * phone's rotation lock on, batting came up standing.
     */
    private void applyOrientation() {
        int o;
        switch (prefs.getInt("orient", 0)) {
            case 1: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; break;
            case 2: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT; break;
            default: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER; break;
        }
        if (getRequestedOrientation() != o) setRequestedOrientation(o);
    }

    private boolean landscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    // ---------------------------------------------------------------- prefs

    private void loadPrefs() {
        mode = prefs.getInt("bat_mode", 0);
        countIdx = prefs.getInt("bat_cnt", 1);
        pickMode = prefs.getInt("bat_pick", 0);
        rhb = prefs.getBoolean("bat_rhb", true);
        previewKind = prefs.getBoolean("bat_preview", false);
        showInset = prefs.getBoolean("bat_inset", true);
        batFront = prefs.getBoolean("bat_front", false);
        batFps = prefs.getInt("batcam_fps", 30) >= 60 ? 60 : 30;
        pitcherKind = prefs.getInt("bat_pitcher", 0);
        if (pitcherKind == 2 && !hasAiVideo()) pitcherKind = 0;
        // 1.4.8: the AI pitcher video is the pitcher once, the first time this version has it (it can be changed back)
        if (hasAiVideo() && !prefs.getBoolean("bat_ai_default", false)) {
            prefs.edit().putBoolean("bat_ai_default", true).apply();
            pitcherKind = 2;
            switchVideo(true);
            prefs.edit().putInt("bat_pitcher", 2).apply();
        }
        auxKind = prefs.getInt("bat_aux", 0);
        tvLagMs = prefs.getInt("bat_tvLag", -1);
        plateX = prefs.getFloat("bat_plateX", 0.5f);
        zTop = prefs.getFloat("bat_zt", 0.35f);
        zBot = prefs.getFloat("bat_zb", 0.65f);
        pitcherLeft = prefs.getBoolean("bat_pLeft", true);
        flip = prefs.getBoolean("bat_flip", false);
        wholeBat = prefs.getBoolean("bat_whole", true);
        poseOn = prefs.getBoolean("bat_pose", true);
        tracker.wholeBat = wholeBat;
        maker.speedLevel = prefs.getInt("bat_speed", 1);
        maker.speedAdd = prefs.getInt("bat_speedAdd", 0);
        int k = prefs.getInt("bat_kinds", 7);
        for (int i = 0; i < 4; i++) maker.kinds[i] = (k & (1 << i)) != 0;
        maker.order = parseOrder(prefs.getString("bat_order", "0,0,1,2"));
        maker.useOrder = pickMode == 1;
        auxIn = prefs.getFloat("bat_auxIn", 0.35f);
        auxOut = prefs.getFloat("bat_auxOut", 0.65f);
        vidRel = prefs.getInt("bat_vidRel", -1);
        if (prefs.contains("bat_cy")) tracker.setColor(prefs.getFloat("bat_cy", 0), prefs.getFloat("bat_cu", 0), prefs.getFloat("bat_cv", 0));
        PitcherFigure f = batView == null ? null : batView.figure;
        if (f != null) applyFigure(f);
    }

    private void applyFigure(PitcherFigure f) {
        f.rightHanded = prefs.getBoolean("bat_hand", true);
        f.setForm(prefs.getInt("bat_form", PitcherFigure.OVER));
        f.shirt = PitcherFigure.COLORS[Math.max(0, Math.min(3, prefs.getInt("bat_color", 0)))];
    }

    private static int[] parseOrder(String s) {
        List<Integer> l = new ArrayList<Integer>();
        for (String p : s.split(",")) {
            try {
                int v = Integer.parseInt(p.trim());
                if (v >= 0 && v <= 3) l.add(v);
            } catch (NumberFormatException ignored) {
            }
        }
        if (l.isEmpty()) l.add(0);
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    private static String orderText(int[] o) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < o.length; i++) {
            if (i > 0) sb.append(" → ");
            sb.append(BatPitch.NAMES[o[i]]);
        }
        return sb.toString();
    }

    private void save() {
        int k = 0;
        for (int i = 0; i < 4; i++) if (maker.kinds[i]) k |= 1 << i;
        StringBuilder o = new StringBuilder();
        for (int i = 0; i < maker.order.length; i++) o.append(i > 0 ? "," : "").append(maker.order[i]);
        prefs.edit().putInt("bat_mode", mode).putInt("bat_cnt", countIdx).putInt("bat_pick", pickMode)
                .putBoolean("bat_rhb", rhb).putBoolean("bat_preview", previewKind).putBoolean("bat_inset", showInset)
                .putInt("bat_pitcher", pitcherKind).putInt("bat_aux", auxKind)
                .putFloat("bat_plateX", plateX).putFloat("bat_zt", zTop).putFloat("bat_zb", zBot)
                .putBoolean("bat_pLeft", pitcherLeft).putBoolean("bat_flip", flip).putBoolean("bat_whole", wholeBat).putBoolean("bat_pose", poseOn)
                .putInt("bat_speed", maker.speedLevel).putInt("bat_speedAdd", maker.speedAdd)
                .putInt("bat_kinds", k).putString("bat_order", o.toString())
                .putFloat("bat_auxIn", auxIn).putFloat("bat_auxOut", auxOut).apply();
        maker.useOrder = pickMode == 1;
        tracker.wholeBat = wholeBat;
    }

    /** the plate line is white when the bat itself is yellow-ish, so the two are not mixed up */
    private String lineWord() {
        return wholeBat ? "흰" : "노란";
    }

    private int lineColor() {
        return wholeBat ? 0xFFFFFFFF : Ui.YELLOW;
    }

    /** what the camera looks for, in words */
    private String batWord() {
        return wholeBat ? "배트" : "테이프";
    }

    private String tapWhat() {
        return wholeBat ? "화면에서 배트(색이 잘 보이는 가운데쯤)를 눌러 주세요" : "화면에서 배트 끝 테이프를 눌러 주세요";
    }

    // ---------------------------------------------------------------- small ui helpers

    private View.OnClickListener click(final Runnable r) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        };
    }

    /** a row of choices, the chosen one in yellow; tapping one runs pick(i) */
    private interface Pick {
        void pick(int i);
    }

    private LinearLayout seg(String[] names, int sel, final Pick p) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            View.OnClickListener l = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    p.pick(idx);
                }
            };
            Button b = i == sel ? Ui.primary(this, names[i], l) : Ui.secondary(this, names[i], l);
            b.setTextSize(13);
            b.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
            r.addView(b, Ui.weight(1, i == 0 ? 0 : 4));
        }
        return r;
    }

    private LinearLayout optRow(String label, View right) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, label, 13, Ui.SUB2, true);
        t.setSingleLine(true);
        r.addView(t, new LinearLayout.LayoutParams(Ui.dp(84), -2));
        r.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
        return r;
    }

    private int pageScreen = -1;

    private void setPage(View v, boolean scroll) {
        hideBars();
        page.removeAllViews();
        // 1.4.2: drawn again after a button press = the same place; another screen = from the top
        if (screen != pageScreen) Ui.forgetScroll("bpg");
        pageScreen = screen;
        if (v == null) return;
        if (scroll) {
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            sv.addView(v);
            Ui.keepScroll(sv, "bpg" + screen + (getResources().getConfiguration().orientation == 2 ? "L" : "P"));
            v = sv;
        }
        page.addView(v, new FrameLayout.LayoutParams(-1, -1));
        Ui.tidy(v);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private boolean needsCamera() {
        return screen == S_SIDE || screen == S_AUX || (screen == S_PLAY && camUsedInPlay());
    }

    private boolean camUsedInPlay() {
        return true; // the side camera judges the swing; without it there is no result
    }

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

    /** 1.4.3: the batting camera's own speed (not the pitching one) and front or back, before it opens */
    private void applyCamChoice() {
        camera.setNormalMaxFps(batFps);
        camera.setFront(batFront && screen != S_AUX);
    }

    /** the picture on this phone is a mirror (front camera): the lines are flipped to match, the words are not */
    private boolean mirrorShown() {
        return camera.frontOpen();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (VoicePanel.onPermission(this, code, res)) return;
        if (code == 7 && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
            if (needsCamera()) {
                applyCamChoice();
                camera.start();
            }
        } else if (code == 7) {
            toast("카메라를 쓸 수 있게 허락해 주세요. 배트 끝을 보려면 카메라가 필요해요");
        }
    }

    private void stopCamera() {
        camera.stop();
    }

    /** where the camera picture sits: full screen, a small box in a corner, or not at all */
    private void placeCam(int how) {
        FrameLayout.LayoutParams lp;
        if (how == 0) {
            camBox.setVisibility(View.GONE);
            stopCamera();
            return;
        }
        if (how == 1) {
            lp = new FrameLayout.LayoutParams(-1, -1);
        } else {
            int sw = getResources().getDisplayMetrics().widthPixels;
            // 1.4.3: with the front camera the box is bigger: it is how you see yourself
            int w = Math.round(sw * (batFront ? (landscape() ? 0.36f : 0.62f) : (landscape() ? 0.24f : 0.42f)));
            lp = new FrameLayout.LayoutParams(w, Math.round(w * 0.75f), Gravity.BOTTOM | Gravity.LEFT);
            lp.leftMargin = Ui.dp(8);
            // 1.4.7: held upright, the box sits under the game band and above the buttons (it covered the plate)
            lp.bottomMargin = landscape() ? Ui.dp(8) : Ui.dp(72);
        }
        camBox.setLayoutParams(lp);
        camBox.setAlpha(how == 2 && !showInset && !batFront ? 0f : 1f);
        camBox.setVisibility(View.VISIBLE);
        overlay.small = how == 2;
        overlay.invalidate();
        startCamera();
    }

    // ---------------------------------------------------------------- SETUP

    /** 1.4.18: this screen takes the app's server (role, remote page, help camera) and keeps it listening */
    private void restartServer() {
        if (!resumed && Shot.name(this) == null) return;
        remote.attach(this, this, "타격", "bat_remote.html", this);
        if (!remote.running()) remote.start();
        ui.removeCallbacks(publish);
        ui.post(publish);
    }

    private int setTab;
    /** 1.2.0: which home tile opened this screen (side, qr, aux): back or close goes home then. */
    private String openedFor;

    /** Choice buttons for one setting (sky blue when chosen). */
    private Button[] segB(String[] names, int sel, final Pick p) {
        Button[] bs = new Button[names.length];
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            bs[i] = Ui.choice(this, names[i], i == sel, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    p.pick(idx);
                }
            });
        }
        return bs;
    }

    private void showSetup() {
        if (screen != S_SETUP) Ui.forgetScroll("bat"); // 1.4.1: opened anew = from the top; a button press keeps the place
        screen = S_SETUP;
        prepareAiKey(); // 1.4.8: the AI video's cut-out is made in the background while the settings are open
        restartServer();
        if (running) endSession(false);
        batView.setVisibility(View.GONE);
        vidTv.setVisibility(View.GONE);
        placeCam(0);
        boolean land = landscape();

        List<View> cells = new ArrayList<View>();
        List<Boolean> wide = new ArrayList<Boolean>();
        if (setTab != 2) VoicePanel.leave();
        if (setTab == 0) {
            cells.add(Ui.cell(this, "진행 방식", segB(new String[]{"개수", "타석 대결"}, mode, new Pick() {
                public void pick(int i) {
                    mode = i;
                    save();
                    showSetup();
                }
            })));
            String[] cn = mode == 0 ? new String[]{"10", "20", "30", "∞"} : new String[]{"3", "5", "9", "∞"};
            cells.add(Ui.cell(this, mode == 0 ? "공 개수" : "타석 수", segB(cn, countIdx, new Pick() {
                public void pick(int i) {
                    countIdx = i;
                    save();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "공 속도 (직구 " + maker.speedText() + ")", segB(new String[]{"느리게", "보통", "빠르게"}, maker.speedLevel, new Pick() {
                public void pick(int i) {
                    maker.speedLevel = i;
                    maker.speedAdd = 0;
                    save();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "타자", segB(new String[]{"우타", "좌타"}, rhb ? 0 : 1, new Pick() {
                public void pick(int i) {
                    rhb = i == 0;
                    save();
                    showSetup();
                }
            })));
            final int[] kinds = pitcherKinds();
            Button[] pk = segB(pitcherNames(), indexOf(kinds, pitcherKind), new Pick() {
                public void pick(int i) {
                    if (!pickPitcher(kinds[i])) showPitcher();
                    else showSetup();
                }
            });
            Button deco = Ui.cellButton(this, "꾸미기", click(new Runnable() {
                public void run() {
                    showPitcher();
                }
            }));
            cells.add(pk.length == 3 ? Ui.cell(this, "투수 모습", pk[0], pk[1], pk[2], deco) : Ui.cell(this, "투수 모습", pk[0], pk[1], deco));
            cells.add(Ui.cell(this, "카메라", segB(new String[]{"뒤 카메라", "앞 카메라"}, batFront ? 1 : 0, new Pick() {
                public void pick(int i) {
                    batFront = i == 1;
                    prefs.edit().putBoolean("bat_front", batFront).apply();
                    showSetup();
                    if (batFront) toast("앞 카메라: 폰 화면이 타자 쪽을 보게 세워요. 내 모습이 거울처럼 보여요");
                }
            })));
            cells.add(Ui.cell(this, auxKind == 0 ? "보조 카메라" : "보조 카메라 · " + (remote.auxConnected() ? "연결됨" : "연결 안 됨"),
                    segB(new String[]{"없음", "포수", "바닥"}, auxKind, new Pick() {
                public void pick(int i) {
                    auxKind = i;
                    save();
                    showSetup();
                    if (i != 0 && !remote.auxConnected()) {
                        toast("다른 폰의 W2-Ballpark 홈에서 타격 연습 탭 > 보조 카메라를 누르고 이 폰을 고르세요. 이 폰에 '허용' 창이 떠요");
                    }
                }
            })));
            cells.add(Ui.cell(this, "타구 화면", segB(new String[]{"보여줌", "숨김"}, prefs.getBoolean("bat_hitview", true) ? 0 : 1, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_hitview", i == 0).apply();
                    showSetup();
                }
            })));
            // 1.4.8: easier timing and height, and when the ball gets to the plate
            cells.add(Ui.cell(this, "난이도", segB(new String[]{"쉬움", "보통"}, easyMode() ? 0 : 1, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_easy", i == 0).apply();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "공 도착 표시", segB(new String[]{"보여줌", "숨김"}, prefs.getBoolean("bat_arrive", true) ? 0 : 1, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_arrive", i == 0).apply();
                    showSetup();
                }
            })));
            // 1.4.9: the bat held level shows as a bar on the zone
            // 1.4.33: glowing lines and trails (the same setting as swing practice and pitching)
            cells.add(Ui.cell(this, "빛·꼬리", segB(new String[]{"켜기", "끄기"}, Glow.on(this) ? 0 : 1, new Pick() {
                public void pick(int i) {
                    Glow.set(BatActivity.this, i == 0);
                    glowOn = i == 0;
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "배트 높이 막대", segB(new String[]{"보여줌", "숨김"}, prefs.getBoolean("bat_livebar", true) ? 0 : 1, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_livebar", i == 0).apply();
                    showSetup();
                }
            })));
            // 1.4.16: which see-through batter the side camera guide shows
            cells.add(Ui.cell(this, "타자 그림", segB(BatterFigure.NAMES, BatterFigure.style, new Pick() {
                public void pick(int i) {
                    BatterFigure.style = i;
                    prefs.edit().putInt(BatterFigure.PREF, i).apply();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "TV 지연", Ui.cellButton(this, tvLagMs < 0 ? "재기 · 아직 안 잼" : "다시 재기 · " + tvLagMs + "ms", click(new Runnable() {
                public void run() {
                    showSide();
                    ui.postDelayed(new Runnable() {
                        public void run() {
                            askCalibrate();
                        }
                    }, 400);
                }
            }))));
        } else if (setTab == 1) {
            cells.add(Ui.cell(this, "구종 고르기", segB(new String[]{"섞기", "순서", "리모컨"}, pickMode, new Pick() {
                public void pick(int i) {
                    pickMode = i;
                    save();
                    if (i == 1) editOrder();
                    else showSetup();
                }
            })));
            cells.add(Ui.cell(this, "구종 미리 보기", segB(new String[]{"숨김", "TV에"}, previewKind ? 1 : 0, new Pick() {
                public void pick(int i) {
                    previewKind = i == 1;
                    save();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "손목 보기", segB(new String[]{"켜기", "끄기"}, poseOn ? 0 : 1, new Pick() {
                public void pick(int i) {
                    poseOn = i == 0;
                    save();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "사람 인식", segB(PoseHelper.ENGINE_NAMES_UI, poseWanted == 1 ? 0 : 1, new Pick() {
                public void pick(int i) {
                    poseWanted = i == 0 ? 1 : 0;
                    prefs.edit().putInt(PoseHelper.PREF, poseWanted).apply();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "배트 보기", segB(new String[]{"전체 색", "끝 테이프"}, wholeBat ? 0 : 1, new Pick() {
                public void pick(int i) {
                    boolean w = i == 0;
                    if (w != wholeBat) {
                        wholeBat = w;
                        tracker.setColor(0, 0, 0); // the colour to look for changes too: pick it again
                        prefs.edit().remove("bat_cy").remove("bat_cu").remove("bat_cv").apply();
                    }
                    save();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "카메라 속도", segB(new String[]{"보통 30", "60"}, batFps >= 60 ? 1 : 0, new Pick() {
                public void pick(int i) {
                    batFps = i == 1 ? 60 : 30;
                    prefs.edit().putInt("batcam_fps", batFps).apply();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "화면 180도", segB(new String[]{"끔", "켬"}, flip ? 1 : 0, new Pick() {
                public void pick(int i) {
                    flip = i == 1;
                    save();
                    camera.flip180 = flip;
                    camera.updateTransform();
                    showSetup();
                }
            })));
            cells.add(Ui.cell(this, "점검 문구 보기", segB(new String[]{"끔", "켬"}, Ui.diagOn(this) ? 1 : 0, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean(Ui.DIAG_PREF, i == 1).apply();
                    showSetup();
                }
            })));
            for (int i = 0; i < cells.size(); i++) wide.add(false);
            View kindsCell;
            if (pickMode == 1) {
                kindsCell = Ui.cell(this, "던지는 순서", Ui.cellButton(this, orderText(maker.order), click(new Runnable() {
                    public void run() {
                        editOrder();
                    }
                })));
            } else {
                Button[] ks = new Button[4];
                for (int i = 0; i < 4; i++) {
                    final int k = i;
                    ks[i] = Ui.choice(this, (maker.kinds[i] ? "✓ " : "") + BatPitch.NAMES[i], maker.kinds[i], click(new Runnable() {
                        public void run() {
                            maker.kinds[k] = !maker.kinds[k];
                            boolean any = false;
                            for (boolean x : maker.kinds) any |= x;
                            if (!any) maker.kinds[0] = true;
                            save();
                            showSetup();
                        }
                    }));
                }
                kindsCell = Ui.cell(this, "넣을 구종", ks);
            }
            // standing up it sits under 구종 고르기 (third place), lying down at the end
            int at = land ? cells.size() : 2;
            cells.add(at, kindsCell);
            wide.add(at, true);
        }
        while (wide.size() < cells.size()) wide.add(false);

        Button home = Ui.roundIcon(this, Icon.HOME, "홈으로", click(new Runnable() {
            public void run() {
                VoicePanel.leave();
                finish();
            }
        }));
        Button help = Ui.roundIcon(this, Icon.INFO, "설정 설명", click(new Runnable() {
            public void run() {
                showSetupHelp();
            }
        }));
        TextView t = Ui.text(this, "타격 연습 설정", land ? 18 : 20, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout tabs = Ui.tabs(this, new String[]{"기본", "고급", "음성"}, null, setTab, false, land ? 44 : 46, new Ui.IntPick() {
            public void pick(int i) {
                setTab = i;
                showSetup();
            }
        });
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(home, new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        tp.leftMargin = Ui.dp(10);
        head.addView(t, tp);
        if (land) {
            LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(Ui.dp(300), -2);
            tbp.leftMargin = Ui.dp(10);
            head.addView(tabs, tbp);
        }
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48));
        hp.leftMargin = Ui.dp(10);
        head.addView(help, hp);

        View gs;
        if (setTab == 2) {
            gs = VoicePanel.build(this, voice, prefs, land, true);
        } else {
            LinearLayout grid = Ui.grid(this, land ? 4 : 2, cells, wide, land ? 6 : 10);
            ScrollView sv = new ScrollView(this);
            sv.addView(grid, new ScrollView.LayoutParams(-1, -2));
            Ui.fillGrid(sv, grid);
            Ui.keepScroll(sv, "bat" + setTab + (land ? "L" : "P"));
            gs = sv;
        }
        LinearLayout next = Ui.longButton(this, "다음: 옆 카메라 맞추기", land, click(new Runnable() {
            public void run() {
                VoicePanel.leave();
                showSide();
            }
        }));

        LinearLayout body = Ui.vbox(this);
        body.setPadding(Ui.dp(12), Ui.dp(land ? 8 : 12), Ui.dp(12), Ui.dp(land ? 8 : 12));
        body.addView(head);
        if (!land) body.addView(tabs, Ui.lpTop(-1, -2, 10));
        LinearLayout.LayoutParams gp = Ui.lpTop(-1, 0, land ? 8 : 10);
        gp.weight = 1;
        body.addView(gs, gp);
        body.addView(next, Ui.lpTop(-1, -2, land ? 8 : 10));
        setPage(body, false);
    }

    private void showSetupHelp() {
        // 1.3.5: each item's name on its own line (highlighted), what it does on the line below
        Ui.helpDialog(this, "설정 설명", null,
                "#기본", "",
                "진행 방식", "개수는 정한 공 수만큼, 타석 대결은 볼카운트로 타석을 겨뤄요.",
                "공 개수 · 타석 수", "한 번에 던질 공 수(개수) 또는 겨룰 타석 수(타석 대결)예요. ∞는 그만할 때까지 계속해요.",
                "공 속도", "직구 빠르기예요. 이름 옆 숫자가 지금 직구 속도 범위예요. 다른 구종은 직구에 맞춰 조금씩 느려요.",
                "타자", "우타·좌타를 골라요. 옆 카메라 가이드 그림과 몸쪽·바깥쪽이 따라 바뀌어요.",
                "투수 모습", "3D 투수, AI 영상(앱에 들어 있는 투수 영상), 내가 찍은 영상 중에서 골라요. 꾸미기에서 모습을 바꿔요.",
                "카메라", "뒤 카메라가 기본이에요. 앞 카메라는 폰 화면이 타자 쪽을 보게 세워서 내 모습을 거울처럼 보면서 쳐요. 판정 계산은 같아요. 스윙하면 방금 스윙이 작은 화면에 느리게 한 번 나와요.",
                "보조 카메라", "포수나 바닥 쪽에 다른 폰을 두면 공 높이를 더 잘 봐요.",
                "타구 화면", "친 뒤 공이 날아가는 화면을 보여 줄지 골라요. 숨기면 결과 글자만 나와요.",
                "난이도", "쉬움(기본)은 맞는 범위가 넓어요. 공이 온 때와 0.18초 안, 높이 22cm 안이면 맞아요. 보통은 0.11초, 14cm예요. 계산 방법은 같고 범위만 달라요.",
                "배트 높이 막대", "준비할 때 배트를 가로로 들고 있으면, 그 높이가 TV의 스트라이크 존 위에 하늘색 막대로 보여요. 옆 카메라 화면에도 같은 자리에 보여요. 어디로 휘두를지 미리 맞춰 볼 때 써요. 배트가 기울어 있거나 안 보이면 막대가 사라져요.",
                "공 도착 표시", "공이 던져지면 존 둘레에 노란 테두리가 생겨 점점 좁아지고, 공이 플레이트에 온 순간 존과 딱 겹쳐요. 테두리가 초록으로 바뀌고 '지금!'이 뜰 때 휘두르면 시간이 맞아요. TV 지연만큼 늦게 보여도 공과 같이 늦어서 그대로 맞춰 치면 돼요.",
                "타자 그림", "카메라 맞추기와 스윙 연습 화면에서 타자가 설 자리를 보여 주는 반투명 사람 그림이에요. 자동은 화면마다 알맞은 그림을 우타·좌타에 맞춰 골라요: 옆 카메라에 가슴이 보이면 앞모습, 등이 보이면 뒷모습, 보조 카메라(포수 자리·바닥)는 옆모습, 스윙 연습은 대각선 모습이에요. 앞·뒤·옆·대각을 고르면 어느 화면에서나 그 모습을 써요. 단순은 예전 그림이에요.",
                "TV 지연", "TV가 폰보다 늦게 보이는 시간을 재서 판정에서 빼요.",
                "#고급", "",
                "구종 고르기", "섞기, 정한 순서, 리모컨으로 고르기.",
                "넣을 구종 · 던지는 순서", "섞기면 넣을 구종을 고르고, 순서면 던질 순서를 정해요.",
                "구종 미리 보기", "TV에로 하면 던지기 전에 어떤 공이 올지 TV에 미리 보여 줘요.",
                "손목 보기", "손목 위치로 스윙 시작을 더 정확히 봐요.",
                "사람 인식", "새 엔진은 사람 모양(윤곽)까지 알아서 옷 색을 배트로 착각하는 일이 줄어요. 폰이 느리면 알아서 가벼운 쪽으로 바꿔요. 이상하면 예전 엔진으로 돌릴 수 있어요.",
                "배트 보기", "배트 전체가 한 색(노랑 등)이면 전체 색, 아니면 배트 끝에 형광 테이프(주황·연두·분홍)를 감고 끝 테이프를 골라요. 방 안에 같은 색 물건은 치워 주세요. 바닥처럼 가만히 있는 같은 색은 1.5초 뒤 빼고, 손에 든 배트는 그대로 봐요.",
                "카메라 속도", "타격 카메라만의 속도예요(투구 설정과 따로). 보통 30이 기본이고 화면이 덜 끊겨요. 폰이 넉넉하면 60으로 올려요.",
                "화면 180도", "폰을 거꾸로 세웠을 때 켜요.",
                "점검 문구 보기", "기본은 꺼짐이에요. 켜면 카메라 화면에 사람 인식 엔진 이름·속도 같은 점검용 글자가 더 나와요. 문제를 알려 줄 때만 켜요.",
                "#폰 자리", "",
                "옆 카메라", "홈플레이트 건너편, 타자 정면 2.5~3m에 가로로 세워요. 타자는 몸(가슴)이 폰 쪽, 얼굴은 TV 쪽을 보며 옆으로 서요. 옆 카메라 화면의 ⓘ에 위에서 본 배치도가 있어요.",
                "TV로 보기 · 리모컨", "홈 화면에 있어요.",
                "#음성", "",
                "판정 단어 · 효과음", "하나마다 ▶ 듣기, 녹음(최대 5초), 파일 변경, 기본으로가 있어요. 넣은 소리는 이 폰 안에만 저장돼요.");
    }

    private void editOrder() {
        final List<Integer> seq = new ArrayList<Integer>();
        for (int k : maker.order) seq.add(k);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), Ui.dp(4));
        final TextView shown = Ui.text(this, "", 15, Ui.YELLOW, true);
        final Runnable upd = new Runnable() {
            public void run() {
                int[] o = new int[seq.size()];
                for (int i = 0; i < o.length; i++) o[i] = seq.get(i);
                shown.setText(o.length == 0 ? "(비어 있어요)" : orderText(o));
            }
        };
        upd.run();
        box.addView(Ui.text(this, "누른 순서대로 던지고, 끝나면 처음부터 다시 해요.", 12, Ui.SUB2, false));
        box.addView(shown, Ui.lpTop(-1, -2, 8));
        LinearLayout r = new LinearLayout(this);
        for (int i = 0; i < 4; i++) {
            final int k = i;
            Button b = Ui.secondary(this, BatPitch.NAMES[i], click(new Runnable() {
                public void run() {
                    if (seq.size() < 12) seq.add(k);
                    upd.run();
                }
            }));
            b.setTextSize(13);
            r.addView(b, Ui.weight(1, i == 0 ? 0 : 4));
        }
        box.addView(r, Ui.lpTop(-1, -2, 10));
        box.addView(Ui.secondary(this, "하나 지우기", click(new Runnable() {
            public void run() {
                if (!seq.isEmpty()) seq.remove(seq.size() - 1);
                upd.run();
            }
        })), Ui.lpTop(-1, -2, 8));
        Ui.tidy(box);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("구종 순서 정하기")
                .setView(box)
                .setPositiveButton("저장", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (!seq.isEmpty()) {
                            int[] o = new int[seq.size()];
                            for (int i = 0; i < o.length; i++) o[i] = seq.get(i);
                            maker.order = o;
                            for (int k : o) maker.kinds[k] = true;
                        }
                        maker.orderPos = 0;
                        save();
                        showSetup();
                    }
                })
                .setNegativeButton("취소", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        showSetup();
                    }
                })
                .show();
    }

    private void showRemoteQr() {
        remote.attach(this, this, "타격", "bat_remote.html", this);
        if (!remote.running()) remote.start();
        String addr = remote.address();
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(22), Ui.dp(16), Ui.dp(22), Ui.dp(8));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        if (addr == null) {
            box.addView(Ui.text(this, "이 폰이 와이파이에 연결돼 있지 않아요. 와이파이나 이 폰의 핫스팟을 켠 뒤 다시 열어 주세요.", 14, Ui.SUB2, false));
        } else {
            QrCode q = QrCode.encode(addr);
            if (q != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(MainActivity.qrBitmap(q));
                int sz = Math.min(Ui.dp(220), (int) (Math.min(getResources().getDisplayMetrics().widthPixels,
                        getResources().getDisplayMetrics().heightPixels) * 0.5f));
                box.addView(iv, new LinearLayout.LayoutParams(sz, sz));
            }
            TextView t = Ui.text(this, addr.replace("http://", ""), 18, Ui.YELLOW, true);
            t.setGravity(Gravity.CENTER);
            t.setTextIsSelectable(true);
            box.addView(t, Ui.lpTop(-2, -2, 8));
            box.addView(Ui.text(this, "다른 폰 W2-Ballpark 홈의 '리모컨 연결'에서 이 폰을 누르면 이 폰에 '허용' 창이 떠요. 처음 한 번만 '허용'을 누르면 돼요. "
                    + "투구로 바꿔도 연결은 그대로고 리모컨 화면도 따라 바뀌어요. 앱이 없는 폰은 카메라로 QR을 찍으면 인터넷 창에서 열려요(번호 " + remote.code + "). 같은 와이파이여야 해요.",
                    12, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("타격 리모컨")
                .setView(Ui.scrollWrap(box))
                .setPositiveButton("닫기", null)
                .setNegativeButton("연결된 폰", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        openedFor = null; // stay here with the list open
                        PairUi.showPaired(BatActivity.this);
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    public void onDismiss(DialogInterface d) {
                        if ("qr".equals(openedFor)) {
                            openedFor = null;
                            finish();
                        }
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- PITCHER (look of the pitcher)

    private Bitmap vidFrame;
    private int vidPos, vidLen;
    private boolean vidBusy;
    private MediaMetadataRetriever retr;

    private void showPitcher() {
        screen = S_PITCHER;
        placeCam(0);
        batView.setVisibility(View.GONE);
        vidTv.setVisibility(View.GONE);
        boolean land = landscape();
        LinearLayout opts = Ui.vbox(this);
        TextView title = Ui.text(this, "투수 꾸미기", 20, Ui.TEXT, true);
        title.setSingleLine(true);
        opts.addView(title);
        final int[] kinds = pitcherKinds();
        String[] pn = pitcherNames();
        if (kinds[0] == 0) pn[0] = "3D 투수";
        opts.addView(optRow("투수 모습", seg(pn, indexOf(kinds, pitcherKind), new Pick() {
            public void pick(int i) {
                pickPitcher(kinds[i]);
                showPitcher();
            }
        })), Ui.lpTop(-1, -2, 8));
        final View preview;
        if (pitcherKind == 0 && model != null) {
            opts.addView(optRow("던지는 손", seg(new String[]{"오른손", "왼손"}, prefs.getBoolean("bat_hand", true) ? 0 : 1, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_hand", i == 0).apply();
                    showPitcher();
                }
            })), Ui.lpTop(-1, -2, 6));
            opts.addView(Ui.text(this, "3D 모델 투수예요. 실제 투구 동작으로 던져요. 왼손은 거울에 비친 모습이에요.", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
            TextView cr = Ui.text(this, "3D Baseball Kit by Coyotelikes · 투구 동작 CMU Motion Capture Database (124_01) · 눌러서 자세히", 11, Ui.SUB, false);
            cr.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    MainActivity.showCredits(BatActivity.this);
                }
            });
            opts.addView(cr, Ui.lpTop(-1, -2, 6));
            preview = new ModelPreview();
        } else if (pitcherKind == 0) {
            opts.addView(optRow("던지는 손", seg(new String[]{"오른손", "왼손"}, prefs.getBoolean("bat_hand", true) ? 0 : 1, new Pick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_hand", i == 0).apply();
                    showPitcher();
                }
            })), Ui.lpTop(-1, -2, 6));
            opts.addView(optRow("폼", seg(PitcherFigure.FORM_NAMES, prefs.getInt("bat_form", 0), new Pick() {
                public void pick(int i) {
                    prefs.edit().putInt("bat_form", i).apply();
                    showPitcher();
                }
            })), Ui.lpTop(-1, -2, 6));
            opts.addView(optRow("유니폼 색", seg(PitcherFigure.COLOR_NAMES, prefs.getInt("bat_color", 0), new Pick() {
                public void pick(int i) {
                    prefs.edit().putInt("bat_color", i).apply();
                    showPitcher();
                }
            })), Ui.lpTop(-1, -2, 6));
            opts.addView(Ui.text(this, "얼굴·이름 없는 기본 캐릭터예요. (이 앱에는 3D 모델이 들어 있지 않아요)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
            preview = new FigurePreview();
        } else {
            preview = videoMarker(opts);
        }
        Button ok = Ui.primary(this, "완료", click(new Runnable() {
            public void run() {
                releaseRetriever();
                showSetup();
            }
        }));
        opts.addView(ok, Ui.lpTop(-1, Ui.dp(Ui.H_MAIN), 12));
        View v;
        if (land) {
            LinearLayout row = new LinearLayout(this);
            row.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
            row.addView(preview, new LinearLayout.LayoutParams(0, -1, 1.2f));
            LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(0, -2, 1);
            ol.leftMargin = Ui.dp(14);
            ScrollView sv = new ScrollView(this);
            sv.addView(opts);
            Ui.keepScroll(sv, "bpgopts" + screen);
            row.addView(sv, ol);
            v = row;
            setPage(v, false);
        } else {
            LinearLayout col = Ui.vbox(this);
            col.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
            col.addView(preview, new LinearLayout.LayoutParams(-1, Ui.dp(260)));
            col.addView(opts, Ui.lpTop(-1, -2, 8));
            setPage(col, true);
        }
    }

    /** the plain pitcher throwing over and over, to see the choices */
    private final class FigurePreview extends View {
        final PitcherFigure f = new PitcherFigure();
        final long t0 = System.nanoTime();
        final float[] h = new float[2];

        FigurePreview() {
            super(BatActivity.this);
            applyFigure(f);
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawColor(0xFF1B2836);
            final float w = getWidth(), hh = getHeight();
            final float sc = hh / 2.6f;
            PitcherFigure.Projector pr = new PitcherFigure.Projector() {
                public void project(float x, float y, float z, float[] out) {
                    out[0] = w / 2f + x * sc + (PitcherFigure.RUBBER_Z - z) * 0.18f * sc;
                    out[1] = hh * 0.92f - y * sc + (PitcherFigure.RUBBER_Z - z) * 0.05f * sc;
                    out[2] = sc;
                }
            };
            float k = ((System.nanoTime() - t0) / 1e9f % 2.6f) / PitcherFigure.WINDUP;
            f.draw(c, pr, Math.min(1f, k), 1f, k < PitcherFigure.RELEASE_AT, h);
            postInvalidateOnAnimation();
        }
    }

    /** 1.1.3: the 3D model throwing over and over on the drawn field */
    private final class ModelPreview extends View {
        final long t0 = System.nanoTime();
        final float[] o = new float[3];

        ModelPreview() {
            super(BatActivity.this);
        }

        @Override
        protected void onDraw(Canvas c) {
            final float w = getWidth(), hh = getHeight();
            if (w <= 0 || hh <= 0 || model == null) return;
            // a closer camera than the TV, so he fills the box
            final float sc = hh * 0.30f;
            PitcherFigure.Projector pr = new PitcherFigure.Projector() {
                public void project(float x, float y, float z, float[] out) {
                    float d = Math.max(0.3f, z - (PitcherFigure.RUBBER_Z - 7f));
                    float ff = sc * 7f;
                    out[0] = w / 2f + ff * x / d;
                    out[1] = hh * 0.82f - ff * (y - PitcherFigure.MOUND - 0.2f) / d;
                    out[2] = ff / d;
                }
            };
            c.drawColor(0xFF1B2836);
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setColor(0xFF3C8A43);
            c.drawRect(0, hh * 0.62f, w, hh, g);
            g.setColor(0xFFC28E60);
            pr.project(0, PitcherFigure.MOUND, PitcherFigure.RUBBER_Z, o);
            c.drawOval(o[0] - o[2] * 2.7f, o[1] - o[2] * 0.5f, o[0] + o[2] * 2.7f, o[1] + o[2] * 0.5f, g);
            float len = model.motionLength() + 1.2f;
            float since = ((System.nanoTime() - t0) / 1e9f) % len - 0.6f;
            boolean rh = prefs.getBoolean("bat_hand", true);
            model.draw(c, pr, model.animTime(Math.max(0, since)), 1f, rh, since < model.releaseDelay(), 1.6f, PitcherFigure.RUBBER_Z - 7f);
            postInvalidateOnAnimation();
        }
    }

    /** the stamp of the video settings the cut-out frames were made for */
    private String keyStamp() {
        return VidSprite.stamp(prefs.getString("bat_vidUri", ""), vidRel, prefs.getFloat("bat_vidHX", 0.5f), prefs.getFloat("bat_vidHY", 0.4f),
                prefs.getInt("bat_vidKeyLv", 1));
    }

    /** the cut-out video frames for the current settings (loaded once), or null */
    private VidSprite sprite() {
        String st = keyStamp();
        if (spriteCache != null && st.equals(spriteStamp)) return spriteCache;
        spriteCache = null;
        spriteStamp = null;
        if (!VidSprite.ready(this, st)) return null;
        spriteCache = VidSprite.load(this, st);
        if (spriteCache != null) spriteStamp = st;
        return spriteCache;
    }

    private View videoMarker(LinearLayout opts) {
        final String uri = prefs.getString("bat_vidUri", null);
        Button pick = Ui.secondary(this, uri == null ? "폰에서 영상 고르기" : "다른 영상 고르기", click(new Runnable() {
            public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("video/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try {
                    startActivityForResult(i, 31);
                } catch (RuntimeException e) {
                    toast("영상을 고르는 창을 열지 못했어요");
                }
            }
        }));
        if (pitcherKind == 2) {
            // 1.4.8: the video inside the app: nothing to pick
            opts.addView(Ui.text(this, vidRel >= 0 ? "앱에 들어 있는 AI 투수 영상이에요. 공 놓는 순간과 손 자리는 미리 맞춰 두었어요. 공을 놓는 순간 영상이 멈추고 앱의 공이 날아가요."
                    : "앱에 들어 있는 AI 투수 영상이에요. 아래에서 공 놓는 순간과 손 자리를 한 번만 정해 주세요.", 12, Ui.SUB2, false), Ui.lpTop(-1, -2, 8));
        } else {
            opts.addView(pick, Ui.lpTop(-1, -2, 8));
        }
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(0xFF000000);
        if (uri == null) {
            opts.addView(Ui.text(this, "투수 뒤나 포수 쪽에서 찍은, 내 폰에 있는 영상을 골라요. 영상은 이 폰 안에서만 쓰고 어디에도 올리지 않아요.", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
            return iv;
        }
        if (retr == null) {
            try {
                retr = new MediaMetadataRetriever();
                retr.setDataSource(this, Uri.parse(uri));
                String d = retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                vidLen = d == null ? 0 : Integer.parseInt(d);
                vidPos = vidRel >= 0 ? vidRel : vidLen / 2;
            } catch (Exception e) {
                releaseRetriever();
                opts.addView(Ui.text(this, "이 영상을 열지 못했어요. 다른 영상을 골라 주세요.", 12, Ui.RED, false), Ui.lpTop(-1, -2, 8));
                return iv;
            }
        }
        final TextView posT = Ui.text(this, "", 13, Ui.SUB2, false);
        final SeekBar sb = new SeekBar(this);
        sb.setMax(Math.max(1, vidLen));
        sb.setProgress(vidPos);
        final Runnable load = new Runnable() {
            public void run() {
                posT.setText(String.format(Locale.US, "%.2f초 / %.2f초", vidPos / 1000f, vidLen / 1000f)
                        + (vidRel >= 0 ? String.format(Locale.US, " · 공 놓는 순간 %.2f초", vidRel / 1000f) : " · 공 놓는 순간 아직 안 정함"));
                grabFrame(iv);
            }
        };
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) {
                    vidPos = p;
                    load.run();
                }
            }

            public void onStartTrackingTouch(SeekBar s) {
            }

            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        opts.addView(posT, Ui.lpTop(-1, -2, 8));
        opts.addView(sb, Ui.lpTop(-1, Ui.dp(40), 2));
        LinearLayout step = new LinearLayout(this);
        Button prev = Ui.secondary(this, "한 장 뒤로", click(new Runnable() {
            public void run() {
                vidPos = Math.max(0, vidPos - 33);
                sb.setProgress(vidPos);
                load.run();
            }
        }));
        Button next = Ui.secondary(this, "한 장 앞으로", click(new Runnable() {
            public void run() {
                vidPos = Math.min(vidLen, vidPos + 33);
                sb.setProgress(vidPos);
                load.run();
            }
        }));
        step.addView(prev, Ui.weight(1, 0));
        step.addView(next, Ui.weight(1, 4));
        opts.addView(step, Ui.lpTop(-1, -2, 6));
        opts.addView(Ui.outline(this, "여기가 공 놓는 순간", Ui.YELLOW, click(new Runnable() {
            public void run() {
                vidRel = vidPos;
                prefs.edit().putInt("bat_vidRel", vidRel).apply();
                load.run();
                toast("공 놓는 순간을 정했어요. 그림에서 손(공) 자리를 한 번 눌러 주세요");
            }
        })), Ui.lpTop(-1, -2, 6));
        opts.addView(Ui.text(this, "그림에서 공을 쥔 손을 누르면 공이 거기서 출발해요.", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 6));
        // 1.1.3: take the green background out so the pitcher stands on the drawn mound
        final boolean keyOn = prefs.getBoolean("bat_vidKey", true);
        opts.addView(optRow("초록 배경 빼기", seg(new String[]{"켜기", "끄기"}, keyOn ? 0 : 1, new Pick() {
            public void pick(int i) {
                prefs.edit().putBoolean("bat_vidKey", i == 0).apply();
                showPitcher();
            }
        })), Ui.lpTop(-1, -2, 10));
        if (keyOn) {
            opts.addView(optRow("빼는 세기", seg(VidSprite.LEVEL_NAMES, prefs.getInt("bat_vidKeyLv", 1), new Pick() {
                public void pick(int i) {
                    prefs.edit().putInt("bat_vidKeyLv", i).apply();
                    showPitcher();
                }
            })), Ui.lpTop(-1, -2, 6));
            final TextView ks = Ui.text(this, "", 12, Ui.SUB2, false);
            boolean ready = vidRel >= 0 && prefs.contains("bat_vidHX") && VidSprite.ready(this, keyStamp());
            ks.setText(vidRel < 0 || !prefs.contains("bat_vidHX") ? "공 놓는 순간과 손 자리를 먼저 정해 주세요."
                    : ready ? "준비됐어요. 구장 마운드 위에서 던져요." : "아직 준비 안 됐어요. 아래 버튼을 눌러 주세요. (준비 전에는 영상을 그대로 틀어요)");
            opts.addView(ks, Ui.lpTop(-1, -2, 6));
            Button mk = Ui.outline(this, ready ? "다시 준비하기" : "초록 배경 빼고 준비하기", Ui.GREEN, click(new Runnable() {
                public void run() {
                    buildKey(ks, iv);
                }
            }));
            opts.addView(mk, Ui.lpTop(-1, -2, 6));
            if (!ready && pitcherKind == 2 && vidRel >= 0 && prefs.contains("bat_vidHX") && !keyBusy) {
                ui.post(new Runnable() {
                    public void run() {
                        buildKey(ks, iv);
                    }
                });
            } else if (keyBusy) ks.setText("준비하는 중…");
            opts.addView(Ui.text(this, "자른 그림은 이 폰의 앱 안에만 두고, 어디에도 올리지 않아요.", 11, Ui.SUB, false), Ui.lpTop(-1, -2, 4));
        }
        iv.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() != MotionEvent.ACTION_UP || vidFrame == null) return true;
                // where the picture sits inside the view (fit centre)
                float bw = vidFrame.getWidth(), bh = vidFrame.getHeight();
                float s = Math.min(v.getWidth() / bw, v.getHeight() / bh);
                float ox = (v.getWidth() - bw * s) / 2f, oy = (v.getHeight() - bh * s) / 2f;
                float hx = (e.getX() - ox) / (bw * s), hy = (e.getY() - oy) / (bh * s);
                if (hx < 0 || hx > 1 || hy < 0 || hy > 1) return true;
                prefs.edit().putFloat("bat_vidHX", hx).putFloat("bat_vidHY", hy).apply();
                drawHand(iv);
                toast("손 자리를 정했어요");
                return true;
            }
        });
        load.run();
        return iv;
    }

    /** cuts the pitcher out of the video in the background, then shows the release frame on grass */
    private void buildKey(final TextView status, final ImageView iv) {
        final String uri = prefs.getString("bat_vidUri", null);
        if (uri == null || vidRel < 0 || !prefs.contains("bat_vidHX")) {
            toast("공 놓는 순간과 손 자리를 먼저 정해 주세요");
            return;
        }
        if (keyBusy) return;
        keyBusy = true;
        final String st = keyStamp();
        final int rel = vidRel, lv = prefs.getInt("bat_vidKeyLv", 1);
        final float hx = prefs.getFloat("bat_vidHX", 0.5f), hy = prefs.getFloat("bat_vidHY", 0.4f);
        spriteCache = null;
        spriteStamp = null;
        status.setText("준비하는 중…");
        new Thread(new Runnable() {
            public void run() {
                final String err = VidSprite.build(BatActivity.this, Uri.parse(uri), st, rel, hx, hy, lv, new VidSprite.Progress() {
                    public void at(final int done, final int total) {
                        ui.post(new Runnable() {
                            public void run() {
                                status.setText("준비하는 중… " + (done * 100 / Math.max(1, total)) + "%");
                            }
                        });
                    }
                });
                final VidSprite v = err == null ? VidSprite.load(BatActivity.this, st) : null;
                ui.post(new Runnable() {
                    public void run() {
                        keyBusy = false;
                        if (err != null || v == null) {
                            status.setText((err != null ? err : "준비한 그림을 읽지 못했어요") + ". 영상을 그대로 틀어요.");
                            return;
                        }
                        spriteCache = v;
                        spriteStamp = st;
                        status.setText("준비됐어요. 구장 마운드 위에서 던져요.");
                        if (screen == S_PITCHER) iv.setImageBitmap(keyPreview(v));
                    }
                });
            }
        }, "w2-vidkey").start();
    }

    /** the release frame of the cut-out pitcher on a plain field, to check the edges */
    private Bitmap keyPreview(VidSprite v) {
        int w = 640, h = 360;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFF4F86C9);
        Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
        g.setColor(0xFF3C8A43);
        c.drawRect(0, h * 0.55f, w, h, g);
        final float fw = w, fh = h;
        PitcherFigure.Projector pr = new PitcherFigure.Projector() {
            public void project(float x, float y, float z, float[] out) {
                out[0] = fw / 2f;
                out[1] = fh * 0.92f;
                out[2] = fh * 0.8f / Model3D.TALL;
            }
        };
        float[] hand = new float[2];
        v.draw(c, pr, Math.max(0, v.releaseDelay() - 0.05f), 1f, hand);
        g.setStyle(Paint.Style.STROKE);
        g.setStrokeWidth(3);
        g.setColor(Ui.YELLOW);
        c.drawCircle(hand[0], hand[1], 10, g);
        return b;
    }

    private void grabFrame(final ImageView iv) {
        if (retr == null || vidBusy) return;
        vidBusy = true;
        final int at = vidPos;
        final MediaMetadataRetriever r = retr;
        new Thread(new Runnable() {
            public void run() {
                Bitmap bm = null;
                try {
                    bm = r.getFrameAtTime(at * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
                } catch (Exception ignored) {
                }
                final Bitmap fb = bm;
                ui.post(new Runnable() {
                    public void run() {
                        vidBusy = false;
                        if (fb != null) {
                            vidFrame = fb;
                            drawHand(iv);
                        }
                        if (vidPos != at && screen == S_PITCHER) grabFrame(iv);
                    }
                });
            }
        }, "w2-vidframe").start();
    }

    private void drawHand(ImageView iv) {
        if (vidFrame == null) return;
        Bitmap b = vidFrame.copy(Bitmap.Config.ARGB_8888, true);
        if (prefs.contains("bat_vidHX")) {
            Canvas c = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(3, b.getWidth() / 200f));
            p.setColor(Ui.YELLOW);
            float r = b.getWidth() / 30f;
            c.drawCircle(prefs.getFloat("bat_vidHX", 0.5f) * b.getWidth(), prefs.getFloat("bat_vidHY", 0.4f) * b.getHeight(), r, p);
        }
        iv.setImageBitmap(b);
    }

    private void releaseRetriever() {
        if (retr != null) {
            try {
                retr.release();
            } catch (Exception ignored) {
            }
            retr = null;
        }
        vidFrame = null;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (VoicePanel.onResult(this, req, res, data)) return;
        if (req != 31 || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // some pickers do not give a lasting permission; it still works until the app closes
        }
        releaseRetriever();
        releasePlayer();
        VidSprite.clear(this);
        spriteCache = null;
        spriteStamp = null;
        vidRel = -1;
        prefs.edit().putString("bat_vidUri", u.toString()).putInt("bat_vidRel", -1).remove("bat_vidHX").remove("bat_vidHY").apply();
        pitcherKind = 1;
        save();
        showPitcher();
    }

    // ---------------------------------------------------------------- 1.4.8: the AI pitcher video inside the app

    /** 1.4.8: easy mode's windows: seconds off the arrival, and centimetres off the ball, that still hit */
    static final float EASY_T = 0.18f, EASY_CM = 22f;

    private boolean easyMode() {
        return prefs.getBoolean("bat_easy", true);
    }

    private static final String AI_ASSET = "pitcher_ai.mp4";
    private Boolean aiAsset;

    /** the app was built with the AI pitcher video (it comes from the private assets repo at build time) */
    private boolean hasAiVideo() {
        if (aiAsset == null) {
            boolean has = false;
            try {
                android.content.res.AssetFileDescriptor fd = getAssets().openFd(AI_ASSET);
                has = fd.getLength() > 0;
                fd.close();
            } catch (Exception e) {
                try {
                    getAssets().open(AI_ASSET).close();
                    has = true;
                } catch (Exception ignored) {
                }
            }
            aiAsset = has;
        }
        return aiAsset;
    }

    private int[] pitcherKinds() {
        return hasAiVideo() ? new int[]{0, 2, 1} : new int[]{0, 1};
    }

    private String[] pitcherNames() {
        return hasAiVideo() ? new String[]{"3D", "AI 영상", "내 영상"} : new String[]{"3D", "내 영상"};
    }

    private static int indexOf(int[] a, int v) {
        for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
        return 0;
    }

    /** picks the pitcher; false = the own video is picked but none is chosen yet (the pitcher screen opens) */
    private boolean pickPitcher(int kind) {
        if (kind == pitcherKind) return true;
        if (kind == 2 || pitcherKind == 2) switchVideo(kind == 2);
        pitcherKind = kind;
        save();
        if (kind == 2) prepareAiKey();
        return kind != 1 || prefs.getString("bat_vidUri", null) != null;
    }

    /** the AI video copied out of the app once, so the player and the cut-out work on it like any video */
    private File aiFile() {
        File f = new File(getFilesDir(), AI_ASSET);
        try {
            android.content.res.AssetFileDescriptor fd = null;
            long want = -1;
            try {
                fd = getAssets().openFd(AI_ASSET);
                want = fd.getLength();
            } catch (Exception ignored) {
            } finally {
                if (fd != null) try {
                    fd.close();
                } catch (Exception ignored) {
                }
            }
            if (f.exists() && (want < 0 || f.length() == want)) return f;
            File tmp = new File(getFilesDir(), AI_ASSET + ".part");
            java.io.InputStream in = getAssets().open(AI_ASSET);
            java.io.OutputStream out = new java.io.FileOutputStream(tmp);
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            out.close();
            in.close();
            if (!tmp.renameTo(f)) return null;
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * swaps the video settings (video, release moment, hand place) between the user's own video and the AI video,
     * so each keeps its own; the AI video comes with its release moment and hand place already set
     */
    private void switchVideo(boolean toAi) {
        android.content.SharedPreferences.Editor ed = prefs.edit();
        String cur = prefs.getString("bat_vidUri", null);
        File f = aiFile();
        String aiUri = f == null ? null : Uri.fromFile(f).toString();
        boolean curIsAi = cur != null && cur.equals(aiUri);
        if (toAi) {
            if (f == null) {
                toast("앱 안의 AI 투수 영상을 열지 못했어요");
                return;
            }
            if (!curIsAi) {
                // keep the own video's settings for later
                if (cur != null) ed.putString("own_vidUri", cur);
                else ed.remove("own_vidUri");
                ed.putInt("own_vidRel", prefs.getInt("bat_vidRel", -1));
                if (prefs.contains("bat_vidHX")) ed.putFloat("own_vidHX", prefs.getFloat("bat_vidHX", 0.5f)).putFloat("own_vidHY", prefs.getFloat("bat_vidHY", 0.4f));
                else ed.remove("own_vidHX").remove("own_vidHY");
            }
            int rel = prefs.getInt("ai_vidRel", -2);
            ed.putString("bat_vidUri", aiUri);
            if (rel == -2) {
                // the release moment and hand place of the AI video made for this app (5.09 s, 1280x720)
                rel = -1;
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(f.getAbsolutePath());
                    String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    int len = d == null ? 0 : Integer.parseInt(d);
                    if (Math.abs(len - 5088) <= 80) {
                        rel = 2417;
                        ed.putFloat("ai_vidHX", 0.422f).putFloat("ai_vidHY", 0.236f);
                    }
                } catch (Exception ignored) {
                } finally {
                    try {
                        r.release();
                    } catch (Exception ignored) {
                    }
                }
                ed.putInt("ai_vidRel", rel);
            }
            ed.putInt("bat_vidRel", rel);
            if (prefs.contains("ai_vidHX") || rel >= 0) {
                ed.apply();
                ed = prefs.edit();
                ed.putFloat("bat_vidHX", prefs.getFloat("ai_vidHX", 0.5f)).putFloat("bat_vidHY", prefs.getFloat("ai_vidHY", 0.4f));
            } else ed.remove("bat_vidHX").remove("bat_vidHY");
            vidRel = rel;
        } else {
            if (curIsAi) {
                // the AI video's own marks (if the user moved them) are kept for next time
                ed.putInt("ai_vidRel", prefs.getInt("bat_vidRel", -1));
                if (prefs.contains("bat_vidHX")) ed.putFloat("ai_vidHX", prefs.getFloat("bat_vidHX", 0.5f)).putFloat("ai_vidHY", prefs.getFloat("bat_vidHY", 0.4f));
            }
            String own = prefs.getString("own_vidUri", null);
            if (own != null) ed.putString("bat_vidUri", own);
            else ed.remove("bat_vidUri");
            vidRel = prefs.getInt("own_vidRel", -1);
            ed.putInt("bat_vidRel", vidRel);
            if (prefs.contains("own_vidHX")) ed.putFloat("bat_vidHX", prefs.getFloat("own_vidHX", 0.5f)).putFloat("bat_vidHY", prefs.getFloat("own_vidHY", 0.4f));
            else ed.remove("bat_vidHX").remove("bat_vidHY");
        }
        ed.apply();
        releaseRetriever();
        releasePlayer();
        videoFailed = false;
        spriteCache = null;
        spriteStamp = null;
    }

    /** 1.4.8: the green background of the AI video is taken out by itself (once), so it stands on the mound */
    private void prepareAiKey() {
        if (pitcherKind != 2 || keyBusy || !prefs.getBoolean("bat_vidKey", true)) return;
        if (vidRel < 0 || !prefs.contains("bat_vidHX") || VidSprite.ready(this, keyStamp())) return;
        buildKey(new TextView(this), new ImageView(this));
    }

    // ---------------------------------------------------------------- SIDE camera setup

    private TextView sideInfo;

    /** 1.3.1: width of the word and button strip beside the camera picture, lying down */
    private static final int CAM_STRIP = 240;

    private LinearLayout camPanel() {
        LinearLayout bar = Ui.vbox(this);
        bar.setBackground(Ui.round(0xE6151A22, Ui.LINE, 14, 1));
        bar.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(10));
        bar.setClickable(true);
        return bar;
    }

    /** a long hint folded to a few lines; a tap shows all of it (and folds it again) */
    private TextView foldText(String s) {
        final TextView t = Ui.text(this, s, 12, Ui.SUB2, false);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setContentDescription(s);
        return t;
    }

    private void addHelp(LinearLayout bar, final TextView help, boolean land) {
        final int folded = land ? 4 : 2;
        help.setMaxLines(folded);
        help.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                help.setMaxLines(help.getMaxLines() == folded ? 30 : folded);
            }
        });
        if (land) {
            // lying down the hint gets the room that is left and scrolls when opened
            ScrollView sv = new ScrollView(this);
            sv.addView(help, new ScrollView.LayoutParams(-1, -2));
            bar.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) sv.getLayoutParams();
            p.topMargin = Ui.dp(6);
        } else {
            bar.addView(help, Ui.lpTop(-1, -2, 6));
        }
    }

    /** puts the panel beside (lying down) or under (standing up) the picture and makes the picture fit the rest */
    private void addCamPanel(final FrameLayout f, final View top, final LinearLayout bar) {
        boolean land = landscape();
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(land ? Ui.dp(CAM_STRIP) : -1, land ? -1 : -2, Gravity.BOTTOM | Gravity.END);
        bl.setMargins(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        f.addView(bar, bl);
        final int forScreen = screen;
        View.OnLayoutChangeListener fit = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l == or - ol && b - t == ob - ot) return;
                v.post(new Runnable() {
                    public void run() {
                        fitCamBox(forScreen, top, bar);
                    }
                });
            }
        };
        top.addOnLayoutChangeListener(fit);
        bar.addOnLayoutChangeListener(fit);
        // touches on the rest of the page go to the camera picture, moved into the picture's own place
        f.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                int[] a = new int[2], c = new int[2];
                v.getLocationOnScreen(a);
                overlay.getLocationOnScreen(c);
                MotionEvent me = MotionEvent.obtain(e);
                me.offsetLocation(a[0] - c[0], a[1] - c[1]);
                boolean used = overlay.dispatchTouchEvent(me);
                me.recycle();
                return used;
            }
        });
    }

    private void fitCamBox(int forScreen, View top, View bar) {
        if (screen != forScreen) return;
        boolean land = landscape();
        int th = top.getHeight();
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) bar.getLayoutParams();
        if (land && blp.topMargin != th + Ui.dp(8)) {
            blp.topMargin = th + Ui.dp(8);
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

    private void showSide() {
        screen = S_SIDE;
        if (running) endSession(false);
        batView.setVisibility(View.GONE);
        vidTv.setVisibility(View.GONE);
        camera.flip180 = flip;
        placeCam(1);
        boolean land = landscape();
        FrameLayout f = new FrameLayout(this);
        TextView help = foldText("폰은 홈플레이트 건너편 2.5~3m에 가로로 두고, 타자는 TV를 보며 옆으로 서요(배치도는 ⓘ). "
                        + lineWord() + " 선을 홈플레이트 앞쪽(공을 치는 자리)에, 초록 상자를 타자 무릎~가슴 높이에 맞춰요. "
                        + (wholeBat ? "배트를 화면에서 누르면 색을 잡아요." : "배트 끝 테이프를 화면에서 누르면 색을 잡아요."));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(0xE60E1116);
        top.setPadding(Ui.dp(8), Ui.dp(6), Ui.dp(8), Ui.dp(6));
        top.addView(Ui.roundIcon(this, Icon.HOME, "홈으로", click(new Runnable() {
            public void run() {
                finish();
            }
        })), new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));
        TextView tt = Ui.text(this, "옆 카메라 맞추기", 14, Ui.TEXT, true);
        tt.setSingleLine(true);
        LinearLayout.LayoutParams ttp = new LinearLayout.LayoutParams(0, -2, 1);
        ttp.leftMargin = Ui.dp(10);
        top.addView(tt, ttp);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48));
        ip.rightMargin = Ui.dp(8);
        top.addView(Ui.roundIcon(this, Icon.INFO, "폰과 타자 배치도", click(new Runnable() {
            public void run() {
                showPlacement();
            }
        })), ip);
        Button setB = Ui.secondary(this, "설정", click(new Runnable() {
            public void run() {
                openedFor = null;
                showSetup();
            }
        }));
        setB.setBackground(Ui.ripple(Ui.round(0xCC0E1116, Ui.BORDER, 999, 1)));
        setB.setTextSize(13);
        setB.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        // 1.3.0 플레이트 보이기: a home plate drawn on the picture, only to help place the phone (judging unchanged)
        // 1.3.2: the switch changes the button and the drawing only; the camera picture stays as it is (no flash)
        final boolean plateOn = prefs.getBoolean("plate_show", true);
        final Button plateB = Ui.choice(this, "플레이트", plateOn, null);
        plateB.setOnClickListener(click(new Runnable() {
            public void run() {
                boolean on = !prefs.getBoolean("plate_show", true);
                prefs.edit().putBoolean("plate_show", on).apply();
                Ui.setChoice(plateB, on);
                plateB.setContentDescription(on ? "플레이트 보이기 켜짐" : "플레이트 보이기 꺼짐");
                overlay.invalidate();
            }
        }));
        plateB.setContentDescription(plateOn ? "플레이트 보이기 켜짐" : "플레이트 보이기 꺼짐");
        plateB.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(-2, Ui.dp(Ui.H));
        pbp.rightMargin = Ui.dp(8);
        top.addView(plateB, pbp);
        top.addView(setB, new LinearLayout.LayoutParams(-2, Ui.dp(Ui.H)));
        f.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        sideInfo = Ui.text(this, "", 13, Ui.YELLOW, true);
        sideInfo.setMaxLines(2);
        sideInfo.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // 1.4.13: no extra space above/below the lines, so a 2-line warning is not cut at the bottom (S25+ portrait)
        sideInfo.setLineSpacing(0, 1f);
        sideInfo.setIncludeFontPadding(false);
        addGuideText(null, land);

        // 1.3.1: the words and buttons sit beside the picture (strip on the right lying down,
        // band at the bottom standing up), so the zone box, the plate and the warnings stay clear
        LinearLayout bar = camPanel();
        bar.addView(sideInfo, new LinearLayout.LayoutParams(-1, -2));
        bar.addView(guideTv, Ui.lpTop(-1, -2, 4));
        Button colorB = Ui.secondary(this, tracker.hasColor() ? "색 다시 잡기" : batWord() + " 색 잡기", click(new Runnable() {
            public void run() {
                pickColorNext = true;
                toast(tapWhat());
            }
        }));
        // 1.4.3: with the front camera the picture is a mirror, so the side is named as it looks
        Button sideB = Ui.secondary(this, pitcherLeft != batFront ? "공 오는 쪽: 왼쪽" : "공 오는 쪽: 오른쪽", click(new Runnable() {
            public void run() {
                pitcherLeft = !pitcherLeft;
                save();
                showSide();
            }
        }));
        Button handB = Ui.secondary(this, rhb ? "타자: 우타" : "타자: 좌타", click(new Runnable() {
            public void run() {
                rhb = !rhb;
                save();
                showSide();
            }
        }));
        Button startB = Ui.primary(this, "연습 시작", click(new Runnable() {
            public void run() {
                startSession();
            }
        }));
        Button[] all = {colorB, sideB, handB};
        for (Button b : all) {
            b.setTextSize(12);
            Ui.fit(b);
        }
        startB.setTextSize(17);
        addHelp(bar, help, land);
        if (land) {
            bar.addView(colorB, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
            bar.addView(Ui.row(this, 6, sideB, handB), Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        } else {
            LinearLayout r1 = new LinearLayout(this);
            for (int i = 0; i < all.length; i++) r1.addView(all[i], Ui.weight(1, i == 0 ? 0 : 6));
            bar.addView(r1, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        }
        bar.addView(startB, Ui.lpTop(-1, Ui.dp(Ui.H_MAIN), 8));
        addCamPanel(f, top, bar);
        setPage(f, false);
        ui.removeCallbacks(sideTick);
        ui.post(sideTick);
        updateGuideSensor();
    }

    private final Runnable sideTick = new Runnable() {
        public void run() {
            if (screen != S_SIDE || sideInfo == null) return;
            String s;
            if (!tracker.hasColor()) s = batWord() + " 색을 아직 안 잡았어요";
            else if (tracker.found) s = batWord() + " 보여요" + (poseOn ? (handsFresh() ? " · 손목 보여요" : " · 손목 안 보여요 (타자 상자 안에 서 주세요)") : "")
                    + (SystemClock.elapsedRealtime() - lastSwingAtMs() < 4000 && !Float.isNaN(lastSwingKmh)
                    ? String.format(Locale.US, " · 방금 스윙 배트 끝 약 %.0f km/h", lastSwingKmh) : "");
            else s = batWord() + "가 안 보여요 (타자 상자 근처에서 잡은 색이 안 보여요)" + (poseOn && handsFresh() ? " · 손목은 보여요" : "");
            PoseHelper ph = pose;
            if (poseOn && ph != null && Ui.diagOn(BatActivity.this)) s += " · " + ph.label(); // 1.3.4: which person engine, how fast
            sideInfo.setText(s);
            sideInfo.setTextColor(tracker.found ? Ui.GREEN : Ui.YELLOW);
            overlay.invalidate();
            ui.postDelayed(this, 150);
        }
    };

    private long lastSwingAtMs() {
        long t = lastSwingAt;
        return t == 0 ? 0 : SystemClock.elapsedRealtime() - (System.nanoTime() - t) / 1_000_000L;
    }

    /** The lines on the camera picture: plate line, zone top/bottom (main phone), or the two plate edges (help camera). */
    private final class SideOverlay extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean small;
        int drag = -1;

        SideOverlay() {
            super(BatActivity.this);
            tp.setColor(0xFFFFFFFF);
            tp.setTextSize(Ui.dp(12));
            tp.setFakeBoldText(true);
        }

        float sx(float pp) {
            return camera.offX + pp * camera.dispW;
        }

        float sy(float q) {
            return camera.offY + q * camera.dispH;
        }

        /**
         * 1.3.0 플레이트 보이기: the home plate as this phone sees it from across the plate. Its flat front
         * edge (pitcher side) stands on the line, the point goes toward the catcher, on the floor about
         * three quarters of the zone height below the knees. Only a drawing to place the phone by.
         */
        private void drawPlate(Canvas c, Paint p) {
            float zh = Math.max(Ui.dp(40), (zBot - zTop) * camera.dispH);
            float len = 0.72f * zh;            // 43 cm along the pitch line, about 0.72 of a knee-to-chest zone
            float th = 0.10f * zh;             // seen from about chest height: thin
            float gy = sy(zBot) + 0.75f * zh;  // the floor
            float dir = pitcherLeft ? 1 : -1;  // from the front edge toward the catcher
            float x0 = sx(plateX);
            Path pl = new Path();
            pl.moveTo(x0, gy - th);
            pl.lineTo(x0 + dir * len * 0.5f, gy - th);
            pl.lineTo(x0 + dir * len, gy);
            pl.lineTo(x0 + dir * len * 0.5f, gy + th);
            pl.lineTo(x0, gy + th);
            pl.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x40E8EDF3);
            c.drawPath(pl, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(0xFFE8EDF3);
            c.drawPath(pl, p);
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setShadowLayer(Ui.dp(2), 0, 0, 0xFF000000);
            mtext(c, "홈플레이트를 여기에 맞춰요", x0 + dir * len * 0.5f, gy + th + Ui.dp(16), tp);
            tp.clearShadowLayer();
            tp.setTextAlign(Paint.Align.LEFT);
        }

        /** shoulders, elbows and wrists as thin light lines, wrists as dots */
        private void drawArms(Canvas c, Paint p, boolean small) {
            PoseHelper ph = pose;
            float[] pts = ph.arms; // 6 points: l shoulder, l elbow, l wrist, r shoulder, r elbow, r wrist (p,q; NaN = not seen)
            p.setStyle(Paint.Style.STROKE);
            boolean fr = mirrorShown();
            float aw = small ? 2 : Ui.dp(fr ? 4 : 2);
            boolean gl = glowOn && !small; // 1.4.33: light around the arm lines (not in the small help picture)
            p.setStrokeWidth(aw);
            p.setColor(0xCC7FE7FF);
            for (int side = 0; side < 2; side++) {
                for (int k = 0; k < 2; k++) {
                    int a = (side * 3 + k) * 2, b = a + 2;
                    if (Float.isNaN(pts[a]) || Float.isNaN(pts[b])) continue;
                    if (gl) Glow.halo(c, p, sx(pts[a]), sy(pts[a + 1]), sx(pts[b]), sy(pts[b + 1]), 0xFF7FE7FF, aw);
                    c.drawLine(sx(pts[a]), sy(pts[a + 1]), sx(pts[b]), sy(pts[b + 1]), p);
                }
            }
            p.setStyle(Paint.Style.FILL);
            for (int side = 0; side < 2; side++) {
                int a = (side * 3 + 2) * 2;
                if (!Float.isNaN(pts[a])) c.drawCircle(sx(pts[a]), sy(pts[a + 1]), small ? 3 : Ui.dp(fr ? 7 : 5), p);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!camera.mapReady()) return;
            // 1.4.3: the front camera's picture on screen is a mirror; the lines follow it (touches too)
            float want = mirrorShown() ? -1f : 1f;
            if (getScaleX() != want) setScaleX(want);
            boolean fr = want < 0;
            float lw = small && !fr ? 2f : Ui.dp(2);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(lw);
            if (screen == S_AUX) {
                p.setColor(lineColor());
                c.drawLine(sx(auxIn), sy(0), sx(auxIn), sy(1), p);
                p.setColor(0xFF6FB3FF);
                c.drawLine(sx(auxOut), sy(0), sx(auxOut), sy(1), p);
                if (!small) {
                    mtext(c, "몸쪽", sx(auxIn) + Ui.dp(6), sy(0.5f), tp);
                    mtext(c, "바깥", sx(auxOut) + Ui.dp(6), sy(0.5f), tp);
                    float mid = (auxIn + auxOut) / 2f;
                    p.setColor(0x66FFFFFF);
                    c.drawLine(sx(mid), sy(0.3f), sx(mid), sy(0.7f), p);
                }
            } else {
                if (!small && screen == S_SIDE && prefs.getBoolean("plate_show", true)) drawPlate(c, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(lw);
                p.setColor(lineColor());
                c.drawLine(sx(plateX), sy(0), sx(plateX), sy(1), p);
                // zone height beside the line
                float zw = small ? camera.dispW * 0.08f : Ui.dp(70);
                float x0 = sx(plateX) - zw / 2f, x1 = sx(plateX) + zw / 2f;
                p.setColor(0xFF3DDC84);
                c.drawRect(x0, sy(zTop), x1, sy(zBot), p);
                if (!small) {
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(sx(plateX), sy(zTop), Ui.dp(9), p);
                    c.drawCircle(sx(plateX), sy(zBot), Ui.dp(9), p);
                    p.setColor(lineColor());
                    c.drawCircle(sx(plateX), sy(0.5f * (zTop + zBot)) + Ui.dp(60), Ui.dp(9), p);
                    tp.setTextAlign(Paint.Align.CENTER);
                    float ax = pitcherLeft ? sx(0) + Ui.dp(60) : sx(1) - Ui.dp(60);
                    mtext(c, pitcherLeft != fr ? "← 공이 오는 쪽 (TV)" : "공이 오는 쪽 (TV) →", ax, sy(0.08f) + Ui.dp(40), tp);
                    tp.setTextAlign(Paint.Align.LEFT);
                }
            }
            if (!small) drawGuide(c);
            if (screen != S_AUX && handsFresh()) drawArms(c, p, small && !fr);
            // the tape
            if (tracker.found && tracker.wholeBat && tracker.gripFound) {
                float[] a = orient(tracker.u, tracker.v), g = orient(tracker.gripU, tracker.gripV);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0xCCFF3D9A);
                p.setStrokeWidth(small ? 2 : Ui.dp(3));
                c.drawLine(sx(g[0]), sy(g[1]), sx(a[0]), sy(a[1]), p);
            }
            if (tracker.found) {
                float[] pq = orient(tracker.u, tracker.v);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFF3D9A);
                boolean sm = small && !fr;
                c.drawCircle(sx(pq[0]), sy(pq[1]), sm ? 4 : Ui.dp(7), p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0xFFFFFFFF);
                p.setStrokeWidth(sm ? 1 : Ui.dp(2));
                c.drawCircle(sx(pq[0]), sy(pq[1]), sm ? 6 : Ui.dp(11), p);
            }
            // 1.4.9: the bat held level, as a bar at that height over the plate
            float lb = liveBatH;
            if (screen != S_AUX && !Float.isNaN(lb) && prefs.getBoolean("bat_livebar", true) && camera.dispW > 0) {
                float q = zBot - lb * (zBot - zTop), zhp = (zBot - zTop) * camera.dispH;
                float y = sy(q), x = sx(plateX);
                boolean in = lb >= 0 && lb <= 1;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(small ? 3 : Ui.dp(5));
                p.setColor(in ? 0xFF7CF5FF : 0xFFB0BEC5);
                c.drawLine(x - 0.6f * zhp, y, x + 0.6f * zhp, y, p);
            }
            // the last swing path (main phone)
            if (screen != S_AUX) {
                synchronized (rt) {
                    p.setColor(0x99FF7A00);
                    p.setStrokeWidth(small ? 2 : Ui.dp(3));
                    long now = System.nanoTime();
                    float px = Float.NaN, py = 0;
                    for (int k = Math.max(0, rn - 40); k < rn; k++) {
                        int i = k % RING;
                        if (!rf[i] || now - rt[i] > 1_500_000_000L) {
                            px = Float.NaN;
                            continue;
                        }
                        float x = sx(rp[i]), y = sy(rq[i]);
                        if (!Float.isNaN(px)) {
                            if (glowOn && !small) Glow.halo(c, p, px, py, x, y, 0xFFFF7A00, Ui.dp(3)); // 1.4.33
                            c.drawLine(px, py, x, y, p);
                        }
                        px = x;
                        py = y;
                    }
                }
            }
            if (replayStartMs > 0) drawReplay(c);
        }

        /** 1.4.3 (front camera): the swing just made, slowly, over a darkened picture */
        private void drawReplay(Canvas c) {
            long el = SystemClock.uptimeMillis() - replayStartMs;
            long tNow = replayFrom + (long) (el * 1_000_000L * REPLAY_RATE);
            if (tNow > replayTo) {
                replayStartMs = 0;
                return;
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xD90E1116);
            c.drawRect(sx(0), sy(0), sx(1), sy(1), p);
            boolean gl = glowOn;
            int batC = replayBat != 0 ? replayBat : Glow.BAT_NONE;
            float rw = Ui.dp(small ? 3 : 4);
            synchronized (snT) {
                int from = Math.max(0, snN - SNAP), at = -1;
                float px = Float.NaN, py = 0;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(rw);
                p.setColor(gl ? batC : 0xFFFF7A00);
                for (int k = from; k < snN; k++) {
                    int i = k % SNAP;
                    if (snT[i] < replayFrom || snT[i] > tNow) continue;
                    at = i;
                    if (Float.isNaN(snP[i])) {
                        px = Float.NaN;
                        continue;
                    }
                    float x = sx(snP[i]), y = sy(snQ[i]);
                    if (!Float.isNaN(px)) {
                        if (gl) Glow.halo(c, p, px, py, x, y, batC, rw);
                        c.drawLine(px, py, x, y, p);
                    }
                    px = x;
                    py = y;
                }
                if (at >= 0) {
                    float[] pts = snA[at];
                    p.setStrokeWidth(rw);
                    int armC = gl ? Glow.ARMS : 0xFF7FE7FF; // 1.4.33: arms white with the glow on
                    p.setColor(armC);
                    for (int side = 0; side < 2; side++) {
                        for (int k = 0; k < 2; k++) {
                            int a = (side * 3 + k) * 2, b = a + 2;
                            if (Float.isNaN(pts[a]) || Float.isNaN(pts[b])) continue;
                            if (gl) Glow.halo(c, p, sx(pts[a]), sy(pts[a + 1]), sx(pts[b]), sy(pts[b + 1]), armC, rw);
                            c.drawLine(sx(pts[a]), sy(pts[a + 1]), sx(pts[b]), sy(pts[b + 1]), p);
                        }
                    }
                    p.setStyle(Paint.Style.FILL);
                    if (!Float.isNaN(snP[at])) {
                        p.setColor(0xFFFF3D9A);
                        c.drawCircle(sx(snP[at]), sy(snQ[at]), Ui.dp(small ? 5 : 8), p);
                    }
                }
            }
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setColor(Ui.YELLOW);
            mtext(c, "방금 스윙 · 느리게", (sx(0) + sx(1)) / 2f, sy(0) + Ui.dp(small ? 16 : 22), tp);
            tp.setColor(0xFFFFFFFF);
            tp.setTextAlign(Paint.Align.LEFT);
            postInvalidateOnAnimation();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (small || !camera.mapReady()) return false;
            float x = e.getX(), y = e.getY();
            float pp = (x - camera.offX) / camera.dispW, q = (y - camera.offY) / camera.dispH;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (pickColorNext) {
                        pickColorNext = false;
                        PointF b = camera.toBuf(x, y);
                        tracker.pick(b.x, b.y);
                        return true;
                    }
                    drag = -1;
                    float tol = Ui.dp(28);
                    if (screen == S_AUX) {
                        if (Math.abs(x - sx(auxIn)) < tol) drag = 3;
                        else if (Math.abs(x - sx(auxOut)) < tol) drag = 4;
                    } else {
                        if (Math.hypot(x - sx(plateX), y - sy(zTop)) < tol) drag = 1;
                        else if (Math.hypot(x - sx(plateX), y - sy(zBot)) < tol) drag = 2;
                        else if (Math.abs(x - sx(plateX)) < tol) drag = 0;
                    }
                    return drag >= 0;
                case MotionEvent.ACTION_MOVE:
                    if (drag == 0) plateX = clamp(pp, 0.05f, 0.95f);
                    else if (drag == 1) zTop = clamp(q, 0.02f, zBot - 0.05f);
                    else if (drag == 2) zBot = clamp(q, zTop + 0.05f, 0.98f);
                    else if (drag == 3) auxIn = clamp(pp, 0.02f, 0.98f);
                    else if (drag == 4) auxOut = clamp(pp, 0.02f, 0.98f);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (drag >= 0) save();
                    drag = -1;
                    return true;
                default:
                    return true;
            }
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** the wrists were seen in the last 0.3 s */
    private boolean handsFresh() {
        PoseHelper ph = pose;
        return poseOn && ph != null && ph.handsAt != 0 && System.nanoTime() - ph.handsAt < 300_000_000L;
    }

    /**
     * 1.1.0 timing help: called on the UI thread with each new hands point. When the hands come
     * through fast while the bat tip was not seen crossing, the hands' crossing gives the swing
     * time (a rough call). The hands cross a little behind the plate line (catcher side).
     */
    private float handPrevP = Float.NaN, handPrevQ;
    private long handPrevT;

    void onHands(long t, float hp, float hq) {
        float pp = handPrevP, pq0 = handPrevQ;
        long pt = handPrevT;
        handPrevP = hp;
        handPrevQ = hq;
        handPrevT = t;
        if (overlay != null) overlay.postInvalidate();
        if (Float.isNaN(pp) || t - pt > 250_000_000L || t <= pt || camera.dispW <= 0) return;
        float zh = (zBot - zTop) * camera.dispH;
        float line = plateX + (pitcherLeft ? 1 : -1) * 0.4f * zh / camera.dispW;
        boolean crossed = pitcherLeft ? (pp > line && hp <= line) : (pp < line && hp >= line);
        if (!crossed) return;
        float dtS = (t - pt) / 1e9f;
        if (Math.abs(hp - pp) / dtS < 0.35f) return;
        float a = (line - pp) / (hp - pp);
        final long tc = pt + (long) ((t - pt) * a);
        final float qc = pq0 + (hq - pq0) * a;
        if (!judging || tc < judgeFrom || tc > judgeUntil) return;
        // give the bat tip a moment to show up first
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!judging || Math.abs(lastSwingAt - tc) < 300_000_000L) return;
                judging = false;
                lastSwingAt = tc;
                lastSwingKmh = Float.NaN;
                byHands = true;
                onSwing(tc, qc, Float.NaN);
            }
        }, 150);
    }

    private boolean byHands;

    /** the upright picture point (0..1) back to the camera buffer */
    private float[] unorient(float p, float q) {
        switch (camera.rot) {
            case 90: return new float[]{q, 1 - p};
            case 180: return new float[]{1 - p, 1 - q};
            case 270: return new float[]{1 - q, p};
            default: return new float[]{p, q};
        }
    }

    /** Whole-bat mode: the batter's chest, so the far end of the bat is the tip. Camera thread. */
    /**
     * 1.3.2: only the person in the batter box counts (hands), and the bat colour only near his
     * hands, or near the box before the hands are seen. The judging itself is the same as before.
     */
    private void setBatterArea() {
        PoseHelper ph = pose;
        boolean side = screen == S_SIDE && camera.dispW > 0 && camera.dispH > 0 && zBot > zTop;
        if (!side) {
            if (ph != null) ph.gateL = -1;
            tracker.nearR = -1;
            return;
        }
        float zq = zBot - zTop, zh = zq * camera.dispH;
        float dir = pitcherLeft ? 1 : -1;
        float bcx = plateX + dir * 0.5f * zh / camera.dispW;
        float half = (0.65f + 0.6f) * zh / camera.dispW; // the drawn box and some room either side
        if (ph != null) {
            ph.gateL = bcx - half;
            ph.gateR = bcx + half;
            ph.gateT = zTop - 1.6f * zq;
            ph.gateB = zBot + 1.4f * zq;
        }
        float kid = zh / 0.44f; // the guide batter's height in screen pixels
        float longSide = Math.max(camera.dispW, camera.dispH);
        float p, q, r;
        if (handsFresh()) {
            p = ph.handP;
            q = ph.handQ;
            r = 0.6f * kid; // 1.4.31: about a bat's length from the hands (was 0.8), so the floor is not searched
            float[] hb = unorient(p, q);
            tracker.handU = hb[0];
            tracker.handV = hb[1];
            tracker.handAt = ph.handsAt;
        } else {
            p = bcx;
            q = (zTop + zBot) / 2;
            r = 1.0f * kid;
        }
        float[] b = unorient(p, q);
        tracker.moveOnly = true; // 1.4.31: still colour (a yellow floor) is not the bat unless it is in the hands
        tracker.nearU = b[0];
        tracker.nearV = b[1];
        tracker.nearR = r / longSide;
    }

    private void setAnchor() {
        setBatterArea();
        if (!tracker.wholeBat || camera.dispW <= 0 || camera.dispH <= 0) return;
        float p, q;
        if (screen != S_AUX && handsFresh()) {
            // 1.1.0: the hands themselves, so the far end of the bat is the tip
            p = pose.handP;
            q = pose.handQ;
        } else if (screen == S_AUX) {
            p = auxIn - (auxOut - auxIn) * 0.8f;
            q = 0.5f;
        } else {
            float zh = (zBot - zTop) * camera.dispH;
            p = plateX + (pitcherLeft ? 1 : -1) * 0.5f * zh / camera.dispW;
            q = zTop;
        }
        float[] b = unorient(p, q);
        tracker.anchorU = b[0];
        tracker.anchorV = b[1];
    }

    /** camera buffer point to the upright picture as shown (0..1) */
    private float[] orient(float u, float v) {
        switch (camera.rot) {
            case 90: return new float[]{1 - v, u};
            case 180: return new float[]{1 - u, 1 - v};
            case 270: return new float[]{v, 1 - u};
            default: return new float[]{u, v};
        }
    }


    // ---------------------------------------------------------------- placing guide (1.0.1)

    private SensorManager sensors;
    private boolean guideListening;
    private float tiltDeg = Float.NaN, rollDeg = Float.NaN;
    private TextView guideTv;

    private final SensorEventListener tiltListener = new SensorEventListener() {
        public void onSensorChanged(SensorEvent e) {
            float gx = e.values[0], gy = e.values[1], gz = e.values[2];
            float g = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
            if (g < 1f) return;
            // the back camera looks along the phone's -z: gravity along +z means it looks down
            float t = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, gz / g))));
            // turn within the screen: 0 when the picture's bottom edge is level
            int rot = 0;
            try {
                rot = getWindowManager().getDefaultDisplay().getRotation() * 90;
            } catch (Exception ignored) {
            }
            float r = (float) Math.toDegrees(Math.atan2(gx, gy)) - rot;
            if (screen == S_AUX ? prefs.getBoolean("bat_auxFlip", false) : flip) r += 180;
            while (r > 180) r -= 360;
            while (r < -180) r += 360;
            if (Float.isNaN(tiltDeg)) {
                tiltDeg = t;
                rollDeg = r;
            } else {
                tiltDeg = tiltDeg * 0.7f + t * 0.3f;
                float dr = r - rollDeg;
                if (dr > 180) dr -= 360;
                if (dr < -180) dr += 360;
                rollDeg += dr * 0.3f;
            }
        }

        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private void updateGuideSensor() {
        boolean want = resumed && (screen == S_SIDE || screen == S_AUX);
        if (want) {
            if (!guideListening) {
                if (sensors == null) sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
                Sensor sg = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
                if (sg == null && sensors != null) sg = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (sg != null) guideListening = sensors.registerListener(tiltListener, sg, SensorManager.SENSOR_DELAY_UI);
            }
            ui.removeCallbacks(guideTick);
            ui.post(guideTick);
        } else {
            stopGuideSensor();
        }
    }

    private void stopGuideSensor() {
        if (guideListening && sensors != null) sensors.unregisterListener(tiltListener);
        guideListening = false;
        tiltDeg = Float.NaN;
        rollDeg = Float.NaN;
        ui.removeCallbacks(guideTick);
    }

    private void addGuideText(FrameLayout f, boolean land) {
        guideTv = Ui.text(this, "", 13, Ui.YELLOW, true);
        guideTv.setMaxLines(2);
        guideTv.setGravity(Gravity.CENTER);
        guideTv.setBackground(Ui.round(0xD90E1116, 0, 10, 0));
        guideTv.setPadding(Ui.dp(10), Ui.dp(5), Ui.dp(10), Ui.dp(5));
        if (f == null) {
            // 1.3.1: goes into the panel beside the picture
            // a fixed number of lines, so the panel (and the picture beside it) does not jump as the advice changes
            guideTv.setLineSpacing(0, 1f); // 1.3.2: no extra space after the last line, so 2 lines fit their box
            guideTv.setMinLines(land ? 3 : 2);
            guideTv.setMaxLines(land ? 3 : 2);
            guideTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            guideTv.setGravity(Gravity.START);
            guideTv.setBackground(null);
            guideTv.setPadding(0, 0, 0, 0);
            return;
        }
        FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        gl.setMargins(Ui.dp(12), 0, Ui.dp(12), Ui.dp(land ? 70 : 118));
        f.addView(guideTv, gl);
    }

    private final Runnable guideTick = new Runnable() {
        public void run() {
            if (screen != S_SIDE && screen != S_AUX) {
                stopGuideSensor();
                return;
            }
            if (guideTv != null) {
                boolean[] ok = new boolean[1];
                guideTv.setText(guideAdvice(ok));
                guideTv.setTextColor(ok[0] ? Ui.GREEN : Ui.YELLOW);
            }
            overlay.invalidate();
            ui.postDelayed(this, 250);
        }
    };

    /** One line of advice on where the phone stands, the most important first. ok[0] = all good. */
    private String guideAdvice(boolean[] ok) {
        ok[0] = false;
        int t = Float.isNaN(tiltDeg) ? 0 : Math.round(tiltDeg);
        int r = Float.isNaN(rollDeg) ? 0 : Math.round(rollDeg);
        if (screen == S_AUX) {
            boolean floor = auxKind == 2;
            if (!floor && Math.abs(t) > 10)
                return t > 0 ? "폰이 아래로 " + t + "° 숙여졌어요. 똑바로 세워 주세요" : "폰이 위로 " + (-t) + "° 젖혀졌어요. 똑바로 세워 주세요";
            if (!floor && Math.abs(r) > 3) return "폰이 옆으로 " + Math.abs(r) + "° 기울었어요. 가운데 수평선이 초록이 되게 맞춰 주세요";
            float span = Math.abs(auxOut - auxIn), mid = (auxIn + auxOut) / 2f;
            if (span > 0.6f) return "폰이 너무 가까워요. 홈플레이트에서 1~1.5m 뒤로 떨어져 주세요";
            if (span < 0.12f) return "폰이 너무 멀어요. 홈플레이트 몸쪽·바깥 선이 더 벌어지게 가까이 와 주세요";
            if (mid < 0.3f || mid > 0.7f) return "홈플레이트가 화면 가운데 오게 폰 방향을 돌려 주세요";
            if (!tracker.hasColor()) return "자리 좋아요. 이제 " + (wholeBat ? "배트" : "배트 끝 테이프") + " 색을 잡아 주세요";
            ok[0] = true;
            return floor ? "보조 카메라(바닥) 자리 좋아요" : "보조 카메라(포수 자리) 자리 좋아요";
        }
        if (Math.abs(t) > 5)
            return t > 0 ? "폰이 아래로 " + t + "° 숙여졌어요. 똑바로 세워 주세요" : "폰이 위로 " + (-t) + "° 젖혀졌어요. 똑바로 세워 주세요";
        if (Math.abs(r) > 3) return "폰이 옆으로 " + Math.abs(r) + "° 기울었어요. 가운데 수평선이 초록이 되게 맞춰 주세요";
        float zh = zBot - zTop;
        float reach = swingReachW();
        if (plateX - reach < -0.03f || plateX + reach > 1.03f || zh > 0.5f)
            return "배트가 화면 밖으로 나갈 수 있어요. 타자에서 조금 더 멀리(2.5~3m) 놓아 주세요";
        if (zh < 0.15f) return "타자가 너무 작게 보여요. 조금 더 가까이(2.5m 안쪽) 놓아 주세요";
        if (plateX < 0.3f || plateX > 0.7f) return lineWord() + " 홈플레이트 선이 화면 가운데쯤 오게 폰 방향을 돌려 주세요";
        float d = ((zTop + zBot) / 2f - 0.5f) / Math.max(0.05f, zh);
        if (d < -0.5f) return "존 가운데가 파란 높이선보다 위예요. 폰을 조금 올려 주세요";
        if (d > 0.5f) return "존 가운데가 파란 높이선보다 아래예요. 폰을 조금 내려 주세요";
        if (!tracker.hasColor()) return "자리 좋아요. 이제 " + (wholeBat ? "배트" : "배트 끝 테이프") + " 색을 잡아 주세요";
        ok[0] = true;
        return "폰 자리 좋아요. 타자는 회색 사람 그림 자리에 서요";
    }

    /** How far the bat tip can go either side of the plate line, as a share of the picture width (about 1.1 m; the zone is about 0.6 m). */
    private float swingReachW() {
        float zh = (zBot - zTop) * camera.dispH;
        return camera.dispW > 0 ? zh * 1.8f / camera.dispW : 0.5f;
    }

    private final Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gt = new Paint(Paint.ANTI_ALIAS_FLAG);

    /**
     * 1.4.3: words on the camera lines. With the front camera the lines are drawn as a mirror (like
     * the picture); the words are turned back so they read the right way, at the mirrored place.
     */
    private void mtext(Canvas c, String s, float x, float y, Paint pt) {
        if (!mirrorShown()) {
            c.drawText(s, x, y, pt);
            return;
        }
        Paint.Align a = pt.getTextAlign();
        c.save();
        c.scale(-1, 1, x, y);
        pt.setTextAlign(a == Paint.Align.LEFT ? Paint.Align.RIGHT : a == Paint.Align.RIGHT ? Paint.Align.LEFT : a);
        c.drawText(s, x, y, pt);
        pt.setTextAlign(a);
        c.restore();
    }

    // 1.4.3: front camera: the last moments, for a slow look right after a swing
    private static final int SNAP = 150;
    private static final float REPLAY_RATE = 0.35f;
    private final long[] snT = new long[SNAP];
    private final float[][] snA = new float[SNAP][12];
    private final float[] snP = new float[SNAP], snQ = new float[SNAP];
    private int snN;
    private volatile long replayFrom, replayTo, replayStartMs;
    /** 1.4.33: the bat path's colour in the slow replay once the result is known (0 = not yet) */
    private volatile int replayBat;
    private boolean glowOn = true;

    /** camera thread: keep this moment (arms and bat tip) while the front camera is on */
    private void keepSnap(long t, float[] pq) {
        PoseHelper ph = pose;
        synchronized (snT) {
            int i = snN % SNAP;
            snT[i] = t;
            float[] a = snA[i];
            if (ph != null && handsFresh() && ph.arms != null && ph.arms.length >= 12) System.arraycopy(ph.arms, 0, a, 0, 12);
            else java.util.Arrays.fill(a, Float.NaN);
            snP[i] = pq == null ? Float.NaN : pq[0];
            snQ[i] = pq == null ? Float.NaN : pq[1];
            snN++;
        }
    }

    /** Height line, level line, the batter's box and where the swing goes. */
    private void drawGuide(Canvas c) {
        float x0 = camera.offX, y0 = camera.offY, w = camera.dispW, h = camera.dispH;
        float cx = x0 + w / 2f, cy = y0 + h / 2f;
        gt.setTextSize(Ui.dp(11));
        gt.setFakeBoldText(true);
        gt.setShadowLayer(Ui.dp(2), 0, 0, 0xFF000000);
        gp.setStyle(Paint.Style.STROKE);
        gp.setStrokeWidth(Ui.dp(1.5f));
        gp.setPathEffect(new DashPathEffect(new float[]{Ui.dp(6), Ui.dp(5)}, 0));
        // the camera's height line
        gp.setColor(0xCC4FD1E8);
        c.drawLine(x0, cy, x0 + w, cy, gp);
        gt.setColor(0xFF4FD1E8);
        if (screen != S_AUX) mtext(c, "폰 높이선: 존 가운데가 이 선 가까이", x0 + Ui.dp(8), cy - Ui.dp(6), gt);
        // level: the true horizontal as it looks on the screen
        if (!Float.isNaN(rollDeg)) {
            boolean lvl = Math.abs(rollDeg) <= 3;
            gp.setPathEffect(null);
            gp.setStrokeWidth(Ui.dp(3));
            gp.setColor(lvl ? 0xFF3DDC84 : 0xFFFFC93C);
            double a = Math.toRadians(-rollDeg);
            float L = Ui.dp(70);
            float dx = (float) Math.cos(a) * L, dy = (float) Math.sin(a) * L;
            c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, gp);
            c.drawCircle(cx, cy, Ui.dp(4), gp);
            gt.setColor(lvl ? 0xFF3DDC84 : 0xFFFFC93C);
            gt.setTextAlign(Paint.Align.CENTER);
            mtext(c, lvl ? "수평 OK" : "수평 " + Math.round(Math.abs(rollDeg)) + "°", cx, cy + Ui.dp(22), gt);
            gt.setTextAlign(Paint.Align.LEFT);
        }
        if (screen == S_AUX) {
            if (auxKind == 1 || auxKind == 2) {
                // a rough batter beyond the inside line, feet near the bottom. 1.4.19: from the catcher's spot and
                // from the floor the camera looks along the pitch line, so he is seen from the side, chest and face
                // toward the plate (also on the floor, which had no person before)
                float span = Math.abs(auxOut - auxIn) * w;
                float bxp = x0 + (auxIn - (auxOut - auxIn) * 0.8f) * w;
                float H = Math.min(h * 0.9f, span * 3.7f);
                drawBatter(c, bxp, y0 + h * 0.95f, H, auxOut > auxIn ? -1 : 1, BatterFigure.VIEW_SIDE, "타자 (대략)");
            }
            return;
        }
        float zh = (zBot - zTop) * h;
        float px = x0 + plateX * w;
        int dir = pitcherLeft ? 1 : -1; // toward the catcher
        // a person shape, sized so the green box runs knee to chest
        float H = zh / 0.44f;
        float bcx = px + dir * 0.5f * zh;
        float floorY = y0 + zBot * h + 0.28f * H;
        drawBatter(c, bcx, floorY, H, dir, sideSeesChest() ? BatterFigure.VIEW_FRONT : BatterFigure.VIEW_BACK, null);
        // 1.2.2: the batter's eyes go to the TV, not to this phone
        {
            float ex = bcx - dir * 0.08f * H, ey = floorY - 0.92f * H;
            float ex2 = ex - dir * Math.max(Ui.dp(28), 0.16f * H);
            gp.setPathEffect(null);
            gp.setStrokeWidth(Ui.dp(2));
            gp.setColor(0xDDFFC93C);
            c.drawLine(ex, ey, ex2, ey, gp);
            c.drawLine(ex2, ey, ex2 + dir * Ui.dp(8), ey - Ui.dp(6), gp);
            c.drawLine(ex2, ey, ex2 + dir * Ui.dp(8), ey + Ui.dp(6), gp);
            gt.setColor(0xFFFFC93C);
            gt.setTextAlign(dir > 0 ? Paint.Align.RIGHT : Paint.Align.LEFT);
            mtext(c, "TV를 봐요", ex2 - dir * Ui.dp(4), ey + Ui.dp(5), gt);
            gt.setTextAlign(Paint.Align.LEFT);
        }
        gp.setStrokeWidth(Ui.dp(1.5f));
        gp.setPathEffect(new DashPathEffect(new float[]{Ui.dp(6), Ui.dp(5)}, 0));
        // where the batter stands: around the person shape, just behind the plate line
        float boxW = zh * 1.3f;
        float bl = bcx - boxW / 2f, br = bcx + boxW / 2f;
        float bt = y0 + zTop * h - zh * 1.2f, bb = y0 + zBot * h + zh * 0.9f;
        gp.setStrokeWidth(Ui.dp(1.5f));
        gp.setPathEffect(new DashPathEffect(new float[]{Ui.dp(6), Ui.dp(5)}, 0));
        gp.setColor(0x99FFFFFF);
        c.drawRect(bl, bt, br, bb, gp);
        gt.setColor(0xDDFFFFFF);
        gt.setTextAlign(Paint.Align.CENTER);
        mtext(c, "타자 자리 · " + (rhb ? "우타" : "좌타") + (sideSeesChest() ? ", 카메라에 가슴이 보여요" : ", 카메라에 등이 보여요"),
                (bl + br) / 2f, Math.max(y0 + Ui.dp(14), bt - Ui.dp(4)), gt);
        // where the bat tip goes during the swing
        float rx = swingReachW() * w, ry = zh * 1.0f;
        float my = y0 + (zTop + zBot) / 2f * h;
        gp.setColor(0x99FF7A00);
        c.drawOval(px - rx, my - ry, px + rx, my + ry, gp);
        gt.setColor(0xFFFFA040);
        mtext(c, "배트가 지나가는 곳: 화면 안에 들어오게", px, Math.min(y0 + h - Ui.dp(6), my + ry + Ui.dp(14)), gt);
        gt.setTextAlign(Paint.Align.LEFT);
        gp.setPathEffect(null);
    }

    /**
     * 1.1.1: a see-through person in a batting stance (see BatterFigure): where and how big the
     * batter should look. dir points to the catcher side, where the hands and bat go; front = the
     * camera sees the chest (false = the back).
     */
    private void drawBatter(Canvas c, float cx, float floorY, float H, int dir, int view, String label) {
        BatterFigure.draw(c, cx, floorY, H, dir, view, rhb, 130);
        if (label == null) return;
        float top = floorY - H * 1.0f;
        gt.setColor(0xDDE0E6EE);
        gt.setTextAlign(Paint.Align.CENTER);
        mtext(c, label, cx, Math.max(camera.offY + Ui.dp(14), top - Ui.dp(4)), gt);
        gt.setTextAlign(Paint.Align.LEFT);
    }

    /** the side camera sees the batter's chest when it stands on the side he faces */
    /** 1.2.2: where the TV, the batter and this phone go, seen from above, for the settings now chosen. */
    private void showPlacement() {
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), 0);
        box.addView(new Placement(this, pitcherLeft, rhb, sideSeesChest()), new LinearLayout.LayoutParams(-1, -2));
        String now = "지금: " + (rhb ? "우타" : "좌타") + " · 공 오는 쪽 " + (pitcherLeft ? "왼쪽" : "오른쪽") + " → 폰에 타자 "
                + (sideSeesChest() ? "가슴이 보여요." : "등이 보여요.");
        // 1.3.5: the words below the drawing as items: name on its own line, meaning under it
        box.addView(Ui.helpList(this,
                "지금 배치", now,
                "바꾸는 법", "타자는 몸이 폰 쪽, 얼굴은 TV 쪽이에요. 타자 자리를 바꾸면 '타자' 버튼, 폰을 홈플레이트 반대편으로 옮기면 '공 오는 쪽' 버튼을 눌러요.",
                "#어떻게 알아보나요 (인식 기준)", "",
                "배트", "'배트 색'으로 잡은 색이 타자 상자 근처에 보이면 배트로 봐요. 다른 곳의 같은 색은 안 봐요.",
                "손목", "타자 상자 안에 선 사람의 손목만 봐요. 배트가 안 보이면 손목으로 대신 어림해요.",
                "스윙", "배트 끝(또는 손)이 홈플레이트 줄을 지나간 순간을 스윙으로 봐요.",
                "판정", "그 순간이 TV 공이 플레이트에 온 때와 0.035초 안이면 정타, 0.11초 안이면 빠름·늦음, 더 어긋나거나 높이가 14cm 넘게 어긋나면 헛스윙이에요. 난이도 '쉬움'은 이 범위를 0.06초 · 0.18초 · 22cm로 넓혀요.",
                "화면 아래 글씨", "지금 무엇이 안 보이는지 알려 줘요."), Ui.lpTop(-1, -2, 12));
        box.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), Ui.dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("배치도와 인식 기준")
                .setView(sv)
                .setPositiveButton("닫기", null)
                .show();
    }

    private boolean sideSeesChest() {
        // a right-handed batter faces the 1st base side with the pitcher on his left: from in front
        // of him the pitcher is on the right of the picture
        return rhb != pitcherLeft;
    }

    // ---------------------------------------------------------------- camera frames (camera thread)

    @Override
    public void onFrame(Image image) {
        long ts = image.getTimestamp();
        long now = System.nanoTime();
        long t = camToNano(ts, now);
        setAnchor();
        if (poseOn && screen != S_AUX) {
            if (pose != null && pose.engine() != poseWanted) {
                pose.close(); // 1.3.4: the user changed the engine
                pose = null;
            }
            if (pose == null) {
                PoseHelper ph = new PoseHelper(this);
                ph.setListener(new PoseHelper.HandsListener() {
                    public void onHands(long t, float p, float q) {
                        BatActivity.this.onHands(t, p, q);
                    }
                });
                pose = ph;
            }
            pose.offer(image, camera.rot, t);
            tracker.personCell = pose.personCell;
            tracker.personAt = pose.personAt;
        }
        boolean took = tracker.process(image, ts);
        if (took) {
            final float[] c = tracker.color();
            ui.post(new Runnable() {
                public void run() {
                    prefs.edit().putFloat("bat_cy", c[0]).putFloat("bat_cu", c[1]).putFloat("bat_cv", c[2]).apply();
                    toast(batWord() + " 색을 잡았어요");
                    if (screen == S_SIDE) showSide();
                    else if (screen == S_AUX) showAux();
                }
            });
        }
        if (calRecording) {
            synchronized (calT) {
                calT.add(t);
                calL.add(tracker.cellLuma.clone());
            }
        }
        float[] pq = tracker.found ? orient(tracker.u, tracker.v) : null;
        if (screen != S_AUX && camera.frontOpen()) keepSnap(t, pq);
        if (screen == S_AUX) {
            auxFrame(t, pq);
            return;
        }
        int prevIdx;
        synchronized (rt) {
            int i = rn % RING;
            rt[i] = t;
            rf[i] = pq != null;
            if (pq != null) {
                rp[i] = pq[0];
                rq[i] = pq[1];
            }
            prevIdx = rn;
            rn++;
        }
        checkCross(prevIdx);
        if (screen == S_PLAY || screen == S_SIDE) liveBat(pq);
    }

    /** 1.4.9: the bat held level, as a height in the zone (0 bottom, 1 top), smoothed; NaN = not level or not seen */
    private volatile float liveBatH = Float.NaN;
    private long liveBatPostAt;
    private float liveBatPosted = Float.NaN;

    /** camera thread: the bat tip with the other end (grip, or the hands) at about the same height */
    private void liveBat(float[] pq) {
        float zh = zBot - zTop, h = Float.NaN;
        if (pq != null && zh > 0.01f) {
            float other = Float.NaN;
            PoseHelper ph = pose;
            if (tracker.wholeBat && tracker.gripFound) other = orient(tracker.gripU, tracker.gripV)[1];
            else if (ph != null && handsFresh()) other = ph.handQ;
            float q = Float.NaN;
            if (Float.isNaN(other)) q = pq[1];
            else if (Math.abs(pq[1] - other) < 0.3f * zh) q = (pq[1] + other) / 2;
            if (!Float.isNaN(q)) h = (zBot - q) / zh;
            if (h < -0.7f || h > 1.7f) h = Float.NaN;
        }
        float o = liveBatH;
        liveBatH = Float.isNaN(h) ? Float.NaN : Float.isNaN(o) ? h : o + 0.5f * (h - o);
        long now = System.nanoTime();
        final float v = liveBatH;
        // only when it changes: a bar that goes away once, a bar that moves about 30 times a second
        boolean nanNow = Float.isNaN(v), nanWas = Float.isNaN(liveBatPosted);
        if (nanNow && nanWas) return;
        if (!nanNow && !nanWas && now - liveBatPostAt < 33_000_000L) return;
        liveBatPostAt = now;
        liveBatPosted = v;
        ui.post(new Runnable() {
            public void run() {
                if (batView != null) batView.setLiveBat(v);
                if (overlay != null) overlay.invalidate();
            }
        });
    }

    /** camera time to this phone's System.nanoTime */
    private long camToNano(long ts, long now) {
        if (tsMode < 0) {
            long r = SystemClock.elapsedRealtimeNanos();
            long offR = now - r;
            long d0 = now - ts, d1 = now - (ts + offR);
            if (d0 >= 0 && d0 < 300_000_000L) tsVotes0++;
            else if (d1 >= 0 && d1 < 300_000_000L) tsVotes1++;
            else tsVotesN++;
            if (tsVotes0 + tsVotes1 + tsVotesN >= 10) {
                tsMode = tsVotes0 >= 8 ? 0 : tsVotes1 >= 8 ? 1 : 2;
            }
        }
        if (tsMode == 0) return ts;
        if (tsMode == 1) return ts + (System.nanoTime() - SystemClock.elapsedRealtimeNanos());
        // unknown clock: the smallest delay seen in the last 3 seconds
        long off = now - ts;
        if (off < minOff || now - minOffAt > 3_000_000_000L) {
            minOff = off;
            minOffAt = now;
        }
        return ts + minOff;
    }

    /** a swing: the tape went from the catcher side of the plate line to the pitcher side */
    private void checkCross(int idx) {
        if (idx < 1) return;
        int i = idx % RING;
        if (!rf[i]) return;
        // the last frame where the tape was seen, at most 5 frames back
        int j = -1;
        for (int k = idx - 1; k >= Math.max(0, idx - 5); k--) {
            if (rf[k % RING]) {
                j = k % RING;
                break;
            }
        }
        if (j < 0) return;
        float p0 = rp[j], p1 = rp[i];
        boolean crossed = pitcherLeft ? (p0 > plateX && p1 <= plateX) : (p0 < plateX && p1 >= plateX);
        if (!crossed) return;
        float dtS = (rt[i] - rt[j]) / 1e9f;
        if (dtS <= 0) return;
        float speedW = Math.abs(p1 - p0) / dtS;
        if (speedW < 0.5f) return; // a slow move (getting ready), not a swing
        float a = (plateX - p0) / (p1 - p0);
        long tc = rt[j] + (long) ((rt[i] - rt[j]) * a);
        float qc = rq[j] + (rq[i] - rq[j]) * a;
        // swing speed: the zone height is about 0.6 m
        float zh = Math.max(0.05f, zBot - zTop) * camera.dispH;
        float mpp = zh > 0 ? 0.6f / zh : 0;
        float dx = (p1 - p0) * camera.dispW, dy = (rq[i] - rq[j]) * camera.dispH;
        float kmh = (float) Math.sqrt(dx * dx + dy * dy) * mpp / dtS * 3.6f;
        lastSwingAt = tc;
        lastSwingKmh = mpp > 0 ? kmh : Float.NaN;
        if (judging && tc >= judgeFrom && tc <= judgeUntil) {
            judging = false;
            final long ftc = tc;
            final float fq = qc, fk = lastSwingKmh;
            ui.post(new Runnable() {
                public void run() {
                    onSwing(ftc, fq, fk);
                }
            });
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
        overlay.invalidate();
    }

    @Override
    public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long timestamp) {
    }

    @Override
    public void onHighSpeedFailed(String why) {
    }

    // ---------------------------------------------------------------- TV lag test

    private void askCalibrate() {
        if (screen != S_SIDE) showSide();
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("TV 지연 재기")
                .setMessage("TV에 이 폰 화면이 나오게 한 뒤(TV로 보내기), 이 폰 카메라가 TV 화면을 보게 잠깐 들어 주세요.\n\n"
                        + "시작을 누르면 화면이 8번 깜빡여요. 그동안 폰을 움직이지 말아 주세요. 10초쯤 걸려요.")
                .setPositiveButton("시작", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        startCalibrate();
                    }
                })
                .setNeutralButton("직접 맞추기", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        manualLag();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void manualLag() {
        final int[] v = {tvLagMs < 0 ? 150 : tvLagMs};
        final TextView t = Ui.text(this, "", 22, Ui.YELLOW, true);
        t.setGravity(Gravity.CENTER);
        final Runnable upd = new Runnable() {
            public void run() {
                t.setText(v[0] + " ms");
            }
        };
        upd.run();
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), Ui.dp(4));
        box.addView(Ui.text(this, "공이 들어올 때 늘 '늦음'이 나오면 숫자를 키우고, '빠름'이 나오면 줄여요. 한 번에 10ms씩.", 12, Ui.SUB2, false));
        box.addView(t, Ui.lpTop(-1, -2, 10));
        LinearLayout r = new LinearLayout(this);
        r.addView(Ui.secondary(this, "−10", click(new Runnable() {
            public void run() {
                v[0] = Math.max(0, v[0] - 10);
                upd.run();
            }
        })), Ui.weight(1, 0));
        r.addView(Ui.secondary(this, "+10", click(new Runnable() {
            public void run() {
                v[0] = Math.min(900, v[0] + 10);
                upd.run();
            }
        })), Ui.weight(1, 6));
        box.addView(r, Ui.lpTop(-1, -2, 10));
        Ui.tidy(box);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("TV 지연 직접 맞추기")
                .setView(box)
                .setPositiveButton("저장", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        tvLagMs = v[0];
                        prefs.edit().putInt("bat_tvLag", tvLagMs).apply();
                        redraw();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static final int FLASHES = 8;

    private void startCalibrate() {
        calib = true;
        synchronized (calT) {
            calT.clear();
            calL.clear();
        }
        calFlash.clear();
        page.setVisibility(View.GONE);
        camBox.setAlpha(0f);
        batView.setVisibility(View.VISIBLE);
        batView.flash = 1;
        batView.invalidate();
        calRecording = true;
        final long start = SystemClock.uptimeMillis() + 1000;
        for (int k = 0; k < FLASHES; k++) {
            final int kk = k;
            ui.postAtTime(new Runnable() {
                public void run() {
                    if (!calib) return;
                    batView.flash = 2;
                    batView.invalidate();
                    // the time this white picture is drawn: the next frame
                    android.view.Choreographer.getInstance().postFrameCallback(new android.view.Choreographer.FrameCallback() {
                        public void doFrame(long frameTimeNanos) {
                            calFlash.add(new long[]{kk, frameTimeNanos});
                        }
                    });
                }
            }, start + k * 1000L);
            ui.postAtTime(new Runnable() {
                public void run() {
                    if (!calib) return;
                    batView.flash = 1;
                    batView.invalidate();
                }
            }, start + k * 1000L + 500);
        }
        ui.postAtTime(new Runnable() {
            public void run() {
                finishCalibrate();
            }
        }, start + FLASHES * 1000L + 700);
    }

    private void finishCalibrate() {
        calRecording = false;
        calib = false;
        batView.flash = 0;
        batView.setVisibility(View.GONE);
        page.setVisibility(View.VISIBLE);
        camBox.setAlpha(1f);
        long[] t;
        float[][] l;
        synchronized (calT) {
            t = new long[calT.size()];
            l = new float[calT.size()][];
            for (int i = 0; i < t.length; i++) {
                t[i] = calT.get(i);
                l[i] = calL.get(i);
            }
        }
        long[] flashAt = new long[calFlash.size()];
        for (int i = 0; i < flashAt.length; i++) flashAt[i] = calFlash.get(i)[1];
        int ms = measureLag(t, l, flashAt);
        if (ms < 0) {
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("TV 지연을 못 쟀어요")
                    .setMessage("카메라에서 TV 깜빡임을 충분히 못 봤어요. TV가 카메라 화면에 크게 보이게 하고 다시 해 주세요. 아니면 직접 맞추기로 숫자를 넣을 수 있어요.")
                    .setPositiveButton("다시 재기", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            startCalibrate();
                        }
                    })
                    .setNeutralButton("직접 맞추기", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            manualLag();
                        }
                    })
                    .setNegativeButton("닫기", null)
                    .show();
        } else {
            tvLagMs = ms;
            prefs.edit().putInt("bat_tvLag", ms).apply();
            toast("TV 지연은 약 " + ms + "ms예요. 판정에 넣었어요");
        }
        redraw();
    }

    /**
     * The TV's delay from the frames of the test: the cells of the picture that change most are
     * the TV; for each white flash, the time their brightness first goes past halfway, minus the
     * time the white picture was drawn. The middle of at least 4 good flashes, else -1.
     */
    static int measureLag(long[] t, float[][] l, long[] flashAt) {
        int n = t.length;
        if (n < 30 || flashAt.length < 4) return -1;
        int cells = l[0].length;
        float[] range = new float[cells];
        for (int c = 0; c < cells; c++) {
            float lo = 999, hi = -1;
            for (int i = 0; i < n; i++) {
                lo = Math.min(lo, l[i][c]);
                hi = Math.max(hi, l[i][c]);
            }
            range[c] = hi - lo;
        }
        float[] sorted = range.clone();
        Arrays.sort(sorted);
        float cut = sorted[Math.max(0, cells - 24)];
        if (cut < 12) return -1; // nothing really changed
        float[] sig = new float[n];
        for (int i = 0; i < n; i++) {
            float s = 0;
            int m = 0;
            for (int c = 0; c < cells; c++) {
                if (range[c] >= cut) {
                    s += l[i][c];
                    m++;
                }
            }
            sig[i] = s / Math.max(1, m);
        }
        float[] ss = sig.clone();
        Arrays.sort(ss);
        float low = ss[n / 10], high = ss[n * 9 / 10];
        if (high - low < 8) return -1;
        float mid = (low + high) / 2f;
        List<Float> lags = new ArrayList<Float>();
        for (long f : flashAt) {
            long from = f + 20_000_000L, to = f + 980_000_000L;
            for (int i = 1; i < n; i++) {
                if (t[i] < from) continue;
                if (t[i - 1] > to) break;
                if (sig[i - 1] < mid && sig[i] >= mid) {
                    float a = (mid - sig[i - 1]) / (sig[i] - sig[i - 1]);
                    float te = t[i - 1] + (t[i] - t[i - 1]) * a;
                    float lag = (te - f) / 1e9f;
                    if (lag >= 0.02f && lag <= 0.9f) lags.add(lag);
                    break;
                }
            }
        }
        if (lags.size() < 4) return -1;
        float[] la = new float[lags.size()];
        for (int i = 0; i < la.length; i++) la[i] = lags.get(i);
        Arrays.sort(la);
        float med = la[la.length / 2];
        return Math.round(med * 1000);
    }

    // ---------------------------------------------------------------- PLAY

    private LinearLayout playBar;

    private void showPlay() {
        screen = S_PLAY;
        hideBars();
        boolean haveVid = pitcherKind >= 1 && prefs.getString("bat_vidUri", null) != null && vidRel >= 0;
        VidSprite sp = haveVid && prefs.getBoolean("bat_vidKey", true) ? sprite() : null;
        boolean vid = haveVid && sp == null && !videoFailed;
        batView.videoPitcher = vid;
        batView.sprite = sp;
        batView.model = pitcherKind == 0 ? model : null;
        batView.hitView = prefs.getBoolean("bat_hitview", true);
        // 1.4.8: when the ball arrives, and the easy (wider) windows drawn on it
        batView.arriveOn = prefs.getBoolean("bat_arrive", true);
        batView.liveBarOn = prefs.getBoolean("bat_livebar", true);
        boolean easy = easyMode();
        batView.hitWin = easy ? EASY_T : 0.11f;
        batView.goodWin = easy ? 0.035f * EASY_T / 0.11f : 0.035f;
        batView.vidHandX = prefs.getFloat("bat_vidHX", 0.5f);
        batView.vidHandY = prefs.getFloat("bat_vidHY", 0.4f);
        applyFigure(batView.figure);
        batView.setVisibility(View.VISIBLE);
        batView.camUsed = true;
        vidTv.setVisibility(vid ? View.VISIBLE : View.GONE);
        if (vid) preparePlayer();
        camera.flip180 = flip;
        placeCam(2);
        FrameLayout f = new FrameLayout(this);
        playBar = new LinearLayout(this);
        playBar.setBackground(Ui.round(0xCC0E1116, 0, 14, 0));
        playBar.setPadding(Ui.dp(6), Ui.dp(4), Ui.dp(6), Ui.dp(4));
        Button pa = Ui.secondary(this, paused ? "다시" : "멈춤", click(new Runnable() {
            public void run() {
                setPaused(!paused);
            }
        }));
        Button th = Ui.primary(this, "던지기", click(new Runnable() {
            public void run() {
                throwNow(null);
            }
        }));
        Button cam = Ui.secondary(this, showInset ? "카메라 숨기기" : "카메라 보기", click(new Runnable() {
            public void run() {
                showInset = !showInset;
                save();
                camBox.setAlpha(showInset ? 1f : 0f);
                showPlay();
            }
        }));
        Button end = Ui.secondary(this, "끝내기", click(new Runnable() {
            public void run() {
                endSession(true);
            }
        }));
        Button[] bs = {th, pa, cam, end};
        for (int i = 0; i < bs.length; i++) {
            bs[i].setTextSize(12);
            playBar.addView(bs[i], new LinearLayout.LayoutParams(Ui.dp(i == 2 ? 96 : 72), -2));
            if (i > 0) ((LinearLayout.LayoutParams) bs[i].getLayoutParams()).leftMargin = Ui.dp(4);
        }
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        bl.setMargins(0, 0, Ui.dp(8), Ui.dp(8));
        f.addView(playBar, bl);
        // the buttons fade away so the TV shows only the game; a tap brings them back
        f.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) showBar();
                return true;
            }
        });
        setPage(f, false);
        showBar();
        updateTop();
        batView.invalidate();
    }

    private final Runnable hideBar = new Runnable() {
        public void run() {
            if (playBar != null) playBar.animate().alpha(0f).setDuration(400).start();
        }
    };

    private void showBar() {
        if (playBar == null) return;
        playBar.animate().cancel();
        playBar.setAlpha(1f);
        ui.removeCallbacks(hideBar);
        ui.postDelayed(hideBar, 4000);
    }

    private int target() {
        return mode == 0 ? COUNTS[countIdx] : ABS[countIdx];
    }

    private void startSession() {
        if (!tracker.hasColor()) {
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(batWord() + " 색을 먼저 잡아 주세요")
                    .setMessage("'" + batWord() + " 색 잡기'를 누르고 " + tapWhat().replace("눌러 주세요", "눌러 주세요.") + " 색을 알아야 스윙을 볼 수 있어요.")
                    .setPositiveButton("확인", null)
                    .show();
            return;
        }
        if (tvLagMs < 0) toast("TV 지연을 아직 안 재서, 보통 값(150ms)으로 해요. 'TV 지연 재기'로 재면 더 정확해요");
        running = true;
        paused = false;
        done = false;
        thrown = hits = misses = early = late = takes = 0;
        bhHits = bhDoubles = bhHomers = bhOuts = bhFouls = 0;
        batView.setHit(null, 0);
        balls = strikes = outs = pas = walks = ks = abHits = 0;
        log.clear();
        last = null;
        cur = null;
        lastTitle = null;
        lastLine = null;
        maker.orderPos = 0;
        batView.cardTitle = null;
        batView.showMark = false;
        showPlay();
        if (VoicePanel.batVoiceOn(prefs)) voice.say("플레이볼!", "playball"); // 1.2.3
        nextPitch(1500);
    }

    private void endSession(boolean summary) {
        running = false;
        judging = false;
        phase = P_IDLE;
        ui.removeCallbacks(phaseTick);
        ui.removeCallbacks(autoNext);
        if (player != null && player.isPlaying()) player.pause();
        batView.pitch = null;
        batView.windStart = 0;
        batView.poseStart = 0;
        batView.setHit(null, 0);
        if (summary && thrown > 0) {
            // 1.3.3: kept for 오늘 기록 (this phone only)
            BatLog.Session x = new BatLog.Session();
            x.when = System.currentTimeMillis();
            x.mode = mode;
            x.thrown = thrown;
            x.pas = pas;
            x.abHits = abHits;
            x.walks = walks;
            x.ks = ks;
            x.hits = hits;
            x.early = early;
            x.late = late;
            x.misses = misses;
            x.takes = takes;
            x.bhHits = bhHits;
            x.bhDoubles = bhDoubles;
            x.bhHomers = bhHomers;
            x.bhOuts = bhOuts;
            x.bhFouls = bhFouls;
            BatLog.add(prefs, x);
        }
        if (summary) {
            done = true;
            if (VoicePanel.batVoiceOn(prefs)) voice.say("경기 끝!", "end"); // 1.2.3
            showSummary();
        }
    }

    private void setPaused(boolean p) {
        if (!running) return;
        paused = p;
        if (p) {
            ui.removeCallbacks(autoNext);
            if (phase == P_COUNT) {
                phase = P_RESULT;
                batView.center = "잠깐 멈춤";
            } else if (phase == P_RESULT || phase == P_IDLE) {
                batView.center = "잠깐 멈춤";
            }
        } else {
            batView.center = null;
            if (phase == P_RESULT || phase == P_IDLE) nextPitch(800);
        }
        batView.invalidate();
        if (screen == S_PLAY) showPlay();
    }

    /** after a result: wait, then count down and throw (or wait for the remote when it picks) */
    private void nextPitch(long delayMs) {
        ui.removeCallbacks(autoNext);
        if (!running || paused) return;
        if (pickMode == 2) {
            waitingRemote = true;
            batView.center = "리모컨에서 구종을 고르고 던지기를 눌러 주세요";
            batView.invalidate();
            return;
        }
        ui.postDelayed(autoNext, delayMs);
    }

    private final Runnable autoNext = new Runnable() {
        public void run() {
            if (!running || paused) return;
            BatPitch p = maker.next(rhb, batView.figure.rightHanded);
            startCountdown(p);
        }
    };

    private BatPitch pendingPitch;

    private void startCountdown(BatPitch p) {
        pendingPitch = p;
        phase = P_COUNT;
        countEnd = SystemClock.uptimeMillis() + 3000;
        batView.setHit(null, 0);
        batView.cardTitle = null;
        batView.showMark = false;
        batView.timing = Float.NaN;
        batView.preview = previewKind ? "다음 공: " + BatPitch.NAMES[p.type] : null;
        ui.removeCallbacks(phaseTick);
        ui.post(phaseTick);
    }

    private final Runnable phaseTick = new Runnable() {
        public void run() {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            if (phase == P_COUNT) {
                if (paused) return;
                long left = countEnd - now;
                if (left <= 0) {
                    batView.center = null;
                    beginThrow(pendingPitch);
                } else {
                    batView.center = "투수 준비 중 · " + ((left + 999) / 1000) + "초 뒤 던져요";
                    batView.invalidate();
                    ui.postDelayed(this, 100);
                    return;
                }
            }
            if (phase == P_WIND && batView.videoPitcher) pollVideo();
            if (phase == P_WIND || phase == P_FLY) ui.postDelayed(this, 8);
            batView.invalidate();
        }
    };

    /** throw right away (remote or the button): p = null makes one up */
    private void throwNow(BatPitch p) {
        if (!running) {
            startSession();
            return;
        }
        if (phase == P_WIND || phase == P_FLY) return;
        if (paused) {
            paused = false;
            batView.center = null;
        }
        ui.removeCallbacks(autoNext);
        waitingRemote = false;
        if (p == null) p = maker.next(rhb, batView.figure.rightHanded);
        batView.center = null;
        // a short count so the batter can get ready
        pendingPitch = p;
        phase = P_COUNT;
        countEnd = SystemClock.uptimeMillis() + 1500;
        batView.setHit(null, 0);
        batView.cardTitle = null;
        batView.showMark = false;
        batView.timing = Float.NaN;
        batView.preview = previewKind ? "다음 공: " + BatPitch.NAMES[p.type] : null;
        ui.removeCallbacks(phaseTick);
        ui.post(phaseTick);
    }

    private void beginThrow(BatPitch p) {
        cur = p;
        phase = P_WIND;
        long now = System.nanoTime();
        if (batView.videoPitcher && playerReady) {
            // the video runs; the ball leaves when it reaches the marked moment (pollVideo)
            batView.pitch = null;
            batView.tRelease = 0;
            try {
                player.seekTo(Math.max(0, vidRel - 2200));
                player.start();
            } catch (Exception e) {
                videoFailed = true;
                batView.videoPitcher = false;
                vidTv.setVisibility(View.GONE);
            }
            p.rx = batView.figure.rightHanded ? -0.45f : 0.45f;
            p.ry = 1.75f;
            if (!videoFailed) {
                batView.pitch = p;
                ui.post(phaseTick);
                return;
            }
        }
        batView.setHit(null, 0);
        if (batView.sprite != null || batView.model != null) {
            // 1.1.3: the cut-out video or the 3D model: the ball leaves at their own release moment
            float delay = batView.startMotion(now);
            if (batView.sprite != null) {
                VidSprite v = batView.sprite;
                p.rx = v.handX < v.footX ? -0.45f : 0.45f;
                p.ry = 1.75f;
            } else {
                float[] rp = batView.modelRelease();
                p.rx = Math.max(-0.7f, Math.min(0.7f, rp[0]));
                p.ry = Math.max(1.5f, Math.min(2.1f, rp[1]));
            }
            batView.windStart = now;
            launch(p, now + (long) (delay * 1e9));
            ui.post(phaseTick);
            return;
        }
        // 3D pitcher (the plain figure)
        PitcherFigure f = batView.figure;
        float[] rpnt = f.releasePoint();
        p.rx = rpnt[0];
        p.ry = rpnt[1];
        batView.windStart = now;
        long rel = now + (long) (PitcherFigure.RELEASE_AT * PitcherFigure.WINDUP * 1e9);
        launch(p, rel);
        ui.post(phaseTick);
    }

    private void pollVideo() {
        if (player == null || cur == null || batView.tRelease != 0) return;
        int pos;
        try {
            pos = player.getCurrentPosition();
        } catch (Exception e) {
            return;
        }
        if (pos >= vidRel) {
            long rel = System.nanoTime() - (long) (pos - vidRel) * 1_000_000L;
            launch(cur, rel);
            // 1.4.7: the video stops at the release, so the ball in the video does not fly beside the app's ball
            try {
                if (player.isPlaying()) player.pause();
            } catch (Exception ignored) {
            }
        }
    }

    private void launch(BatPitch p, long rel) {
        batView.pitch = p;
        batView.tRelease = rel;
        tArrive = rel + (long) (p.flight * 1e9);
        long lag = (tvLagMs < 0 ? 150 : tvLagMs) * 1_000_000L;
        // a swing counts from shortly after the release until well after the ball went by (as seen on the TV)
        judgeFrom = rel + lag;
        judgeUntil = tArrive + lag + 600_000_000L;
        auxR = Float.NaN;
        auxAt = 0;
        judging = true;
        byHands = false;
        phase = P_FLY;
        thrown++;
        last = p.copy();
        updateTop();
        long waitMs = (judgeUntil - System.nanoTime()) / 1_000_000L + 20;
        ui.postDelayed(noSwing, Math.max(50, waitMs));
    }

    private final Runnable noSwing = new Runnable() {
        public void run() {
            if (!judging || cur == null) return;
            judging = false;
            result(4, Float.NaN, Float.NaN, Float.NaN, null);
        }
    };

    /** the camera saw the tape pass the plate line */
    private void onSwing(long tc, float q, float kmh) {
        if (cur == null || phase != P_FLY) return;
        if (camera.frontOpen()) {
            // 1.4.3: the front camera shows the swing just made, slowly, in the camera box
            replayFrom = tc - 900_000_000L;
            replayTo = tc + 400_000_000L;
            replayStartMs = SystemClock.uptimeMillis() + 150;
            replayBat = 0;
            overlay.postInvalidate();
        }
        ui.removeCallbacks(noSwing);
        final long lag = (tvLagMs < 0 ? 150 : tvLagMs) * 1_000_000L;
        final float dt = (tc - (tArrive + lag)) / 1e9f; // minus = early
        // height: where the ball was at the plate on the picture, against where the tape went through
        float ballQ = zBot - cur.zoneHeight() * (zBot - zTop);
        final float dh = (q - ballQ) / Math.max(0.02f, zBot - zTop); // plus = bat lower than the ball
        final float batH = (zBot - q) / Math.max(0.02f, zBot - zTop);
        final float fk = kmh;
        if (auxKind != 0 && remote.auxConnected()) {
            // wait a little for the help camera's reach
            final long swingAt = System.nanoTime();
            ui.postDelayed(new Runnable() {
                int n;

                public void run() {
                    long a = auxAt;
                    boolean got = a != 0 && a >= swingAt - 200_000_000L && a <= swingAt + 900_000_000L;
                    if (got || ++n > 16) {
                        judge(dt, dh, batH, fk, got ? auxR : Float.NaN);
                    } else {
                        ui.postDelayed(this, 50);
                    }
                }
            }, 50);
        } else {
            judge(dt, dh, batH, fk, Float.NaN);
        }
    }

    private void judge(float dtReal, float dhReal, float batH, float kmh, float reach) {
        // 1.4.8: easy mode widens the windows (0.18 s, 22 cm). The judging below is the same; the
        // differences are only made smaller in the same ratio before it.
        boolean easy = easyMode();
        float dt = easy ? dtReal * 0.11f / EASY_T : dtReal;
        float dh = easy ? dhReal * 14f / EASY_CM : dhReal;
        lastDh = dh;
        boolean heightOk = Math.abs(dh) <= 0.28f;
        String why = null;
        int res;
        float b = cur.zoneAcross();
        if (!Float.isNaN(reach) && reach < b - 0.1f) {
            res = 3;
            why = "배트 끝이 공까지 닿지 않았어요 (보조 카메라)";
        } else if (Math.abs(dt) > 0.11f) {
            res = 3;
            why = String.format(Locale.US, "%.2f초 %s", Math.abs(dtReal), dtReal < 0 ? "빨랐어요" : "늦었어요");
        } else if (!heightOk) {
            res = 3;
            why = dh < 0 ? "배트가 공보다 높게 지나갔어요" : "배트가 공보다 낮게 지나갔어요";
        } else if (Math.abs(dt) <= 0.035f) {
            res = 0;
            if (!Float.isNaN(reach) && reach > b + 0.75f) why = "먹힌 타구예요 (몸쪽, 보조 카메라)";
        } else {
            res = dt < 0 ? 1 : 2;
        }
        if (res != 3) {
            // 1.1.3 (rare): the batted-ball rules can still call a very thin touch a miss
            BatHit t = BatHit.judge(dt * 1000f, -dh / 0.28f * 14f, rhb);
            if (t.kind == BatHit.MISS) {
                res = 3;
                why = t.detail;
            }
        }
        if (byHands) {
            // the bat tip was not seen: time and height come from the hands, so it is rough
            String h = "손목 기준 추정";
            why = why == null ? h : why + " · " + h;
        }
        result(res, dt, batH, kmh, why);
    }

    /**
     * 1.2.3: the bat sound on contact, the crowd on a home run, and the result said out loud
     * (the user's own sounds from the 음성 tab, or the phone's voice).
     */
    private void resultSounds(int res, BatHit bh, boolean strikePitch, String abEnd, int outsBefore) {
        if (voice == null) return;
        boolean fx = VoicePanel.fxOn(prefs);
        if (fx && res <= 2) voice.fx(Voice.FX_BAT);
        // 1.4.0: the crowd for every hit (louder for a home run) and a strikeout
        if (fx && bh != null && "홈런".equals(bh.result)) voice.fx(Voice.FX_CROWD, 1f);
        else if (fx && bh != null && bh.kind != BatHit.FOUL && ("안타".equals(bh.result) || "2루타".equals(bh.result) || "3루타".equals(bh.result)))
            voice.fx(Voice.FX_CROWD, 0.6f);
        else if (fx && "삼진".equals(abEnd)) voice.fx(Voice.FX_CROWD, 0.8f);
        if (!VoicePanel.batVoiceOn(prefs)) return;
        final List<String> k = new ArrayList<String>();
        if ("볼넷".equals(abEnd)) k.add("bb");
        else if ("삼진".equals(abEnd)) k.add("so");
        else if (bh != null) {
            String r = bh.result;
            if ("홈런".equals(r)) k.add("hr");
            else if ("2루타".equals(r)) k.add("double");
            else if ("3루타".equals(r)) k.add("triple");
            else if ("안타".equals(r)) k.add("hit");
            else if (bh.kind == BatHit.FOUL) k.add("foul");
            else {
                if (r.contains("땅볼")) k.add("ground");
                else if (r.contains("라이너")) k.add("liner");
                else if (r.contains("뜬공")) k.add("fly");
                k.add("out");
            }
        } else if (res == 3) k.add("swing");
        else if (res == 1 || res == 2) k.add("foul");
        else if (res == 4) k.add(strikePitch ? "strike" : "ball");
        if (mode == 1 && outs > outsBefore && outs % 3 == 0) k.add("change");
        if (k.isEmpty()) return;
        final String[] keys = k.toArray(new String[0]);
        // a moment after the bat sound, so the two do not run into each other
        ui.postDelayed(new Runnable() {
            public void run() {
                if (voice != null) voice.say(null, keys);
            }
        }, res <= 2 ? 300 : 0);
    }

    /** 0 정타, 1 빠름, 2 늦음, 3 헛스윙, 4 그냥 보냄 */
    private void result(int res, float dt, float batH, float kmh, String why) {
        judging = false;
        BatPitch p = cur;
        if (p == null) return;
        phase = P_RESULT;
        String title, l1, l2 = null;
        int color;
        String pitchTxt = p.describe();
        boolean pull3b = rhb; // a right-handed batter pulls to the 3rd base side
        // 1.1.3: what the ball would have done (timing -> direction, bat height -> ground or air)
        BatHit bh = null;
        if (res <= 2 && !Float.isNaN(dt) && !Float.isNaN(lastDh)) {
            bh = BatHit.judge(dt * 1000f, -lastDh / 0.28f * 14f, rhb);
            if (bh.kind == BatHit.MISS) bh = null;
        }
        lastDh = Float.NaN;
        replayBat = res <= 2 ? Glow.BAT_HIT : res == 3 ? Glow.BAT_MISS : Glow.BAT_NONE; // 1.4.33: the replay's bat colour
        switch (res) {
            case 0:
                title = "정타";
                color = Ui.GREEN;
                hits++;
                l1 = pitchTxt + (Float.isNaN(dt) ? "" : String.format(Locale.US, " · %.2f초 %s", Math.abs(dt), dt < 0 ? "빠름" : "늦음"));
                l2 = why != null ? why : "좋아요! 타이밍이 딱 맞았어요";
                break;
            case 1:
                title = "빠름";
                color = Ui.YELLOW;
                early++;
                l1 = pitchTxt + String.format(Locale.US, " · %.2f초 빨랐어요", Math.abs(dt));
                l2 = "당겨친 파울 (" + (pull3b ? "3루" : "1루") + " 쪽)" + (byHands ? " · 손목 기준 추정" : "");
                break;
            case 2:
                title = "늦음";
                color = 0xFF6FB3FF;
                late++;
                l1 = pitchTxt + String.format(Locale.US, " · %.2f초 늦었어요", Math.abs(dt));
                l2 = "밀어친 파울 (" + (pull3b ? "1루" : "3루") + " 쪽)" + (byHands ? " · 손목 기준 추정" : "");
                break;
            case 3:
                title = "헛스윙";
                color = Ui.RED;
                misses++;
                l1 = pitchTxt;
                l2 = why;
                break;
            default:
                title = "그냥 보냄";
                color = Ui.SUB2;
                takes++;
                l1 = pitchTxt;
                l2 = p.isStrike() ? "스트라이크였어요 (" + BatPitch.COURSE_NAMES[p.course] + ")" : "볼이었어요, 잘 참았어요";
        }
        if (bh != null) {
            String timingWord = title;
            title = bh.result;
            color = bh.result.equals("홈런") ? 0xFFF2B233 : bh.isHit() ? Ui.GREEN : bh.kind == BatHit.FOUL ? Ui.YELLOW : Ui.RED;
            l2 = bh.detail + " · " + timingWord + (why != null && res == 0 ? " · " + why : "") + (byHands ? " · 손목 기준 추정" : "");
            if (bh.result.equals("홈런")) bhHomers++;
            else if (bh.result.equals("2루타")) bhDoubles++;
            else if (bh.isHit()) bhHits++;
            else if (bh.kind == BatHit.FOUL) bhFouls++;
            else bhOuts++;
        }
        if (res != 4 && !p.isStrike()) l2 = (l2 == null ? "" : l2 + " · ") + "볼에 손이 나갔어요";
        if (!Float.isNaN(kmh) && res != 4) l1 = l1 + String.format(Locale.US, " · 배트 약 %.0f km/h(추정)", kmh);

        // count (at-bat mode)
        String abEnd = null;
        int outsBefore = outs;
        if (mode == 1) {
            if (bh != null && bh.isHit()) {
                abHits++;
                abEnd = bh.result + "!";
            } else if (bh != null && bh.kind != BatHit.FOUL) {
                outs++;
                abEnd = bh.result;
            } else if (res == 4 && !p.isStrike()) {
                balls++;
            } else if (bh != null || res == 1 || res == 2) {
                if (strikes < 2) strikes++; // a foul
            } else {
                strikes++;
            }
            if (balls >= 4) {
                walks++;
                abEnd = "볼넷";
            } else if (strikes >= 3) {
                ks++;
                outs++;
                abEnd = "삼진";
            }
            if (abEnd != null) {
                pas++;
                balls = 0;
                strikes = 0;
                l2 = abEnd + (l2 != null ? " · " + l2 : "");
            }
        }
        log.add(new float[]{p.type, p.kmh, res, dt, kmh, p.isStrike() ? 1 : 0});
        resultSounds(res, bh, p.isStrike(), abEnd, outsBefore);
        lastTitle = title;
        lastLine = l1;
        lastColor = color;
        batView.cardTitle = title;
        batView.cardLine1 = l1;
        batView.cardLine2 = l2;
        batView.cardColor = color;
        batView.timing = res == 4 || Float.isNaN(dt) ? Float.NaN : dt;
        batView.batHeight = res == 4 ? Float.NaN : batH;
        batView.showMark = true;
        batView.preview = null;
        batView.windStart = 0;
        long extra = 0;
        if (bh != null && batView.hitView) {
            batView.hitLine = pitchTxt;
            batView.setHit(bh, System.nanoTime());
            extra = (long) ((0.15f + bh.seconds()) * 1000f);
        }
        ui.postDelayed(new Runnable() {
            public void run() {
                if (phase == P_RESULT) batView.pitch = null;
                batView.invalidate();
            }
        }, 600);
        updateTop();
        batView.invalidate();
        int tgt = target();
        boolean over = tgt > 0 && (mode == 0 ? thrown >= tgt : pas >= tgt);
        if (over) {
            ui.postDelayed(new Runnable() {
                public void run() {
                    if (running) endSession(true);
                }
            }, 3500 + extra);
        } else {
            nextPitch(3500 + extra);
        }
    }

    private String countText() {
        int tgt = target();
        if (mode == 0) {
            return "던진 공 " + thrown + (tgt > 0 ? " / " + tgt : "") + " · 안타 " + (bhHits + bhDoubles + bhHomers) + " · 정타 " + hits + " · 헛스윙 " + misses;
        }
        return balls + "볼 " + strikes + "스트 · " + outs + "아웃 · " + (pas + 1) + (tgt > 0 ? "/" + tgt : "") + "번째 타석";
    }

    private void updateTop() {
        batView.topLeft = countText();
        batView.topRight = last == null ? (rhb ? "우타" : "좌타") : last.describe();
        batView.invalidate();
    }

    // ---------------------------------------------------------------- video pitcher playback

    private void preparePlayer() {
        if (player != null || videoFailed) return;
        String u = prefs.getString("bat_vidUri", null);
        if (u == null) return;
        try {
            player = new MediaPlayer();
            player.setDataSource(this, Uri.parse(u));
            player.setVolume(0f, 0f);
            if (vidSurface != null) player.setSurface(vidSurface);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer mp) {
                    playerReady = true;
                    try {
                        mp.seekTo(Math.max(0, vidRel - 2200));
                    } catch (Exception ignored) {
                    }
                    fitVideo();
                }
            });
            player.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                public void onVideoSizeChanged(MediaPlayer mp, int w, int h) {
                    fitVideo();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    videoFailed = true;
                    toast("투수 영상을 틀지 못해서 3D 투수로 바꿨어요");
                    releasePlayer();
                    if (screen == S_PLAY) showPlay();
                    return true;
                }
            });
            player.prepareAsync();
        } catch (Exception e) {
            videoFailed = true;
            releasePlayer();
            toast("투수 영상을 열지 못해서 3D 투수로 바꿨어요");
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
        }
        player = null;
        playerReady = false;
    }

    /** the video sits in the middle of the screen without being stretched */
    private void fitVideo() {
        if (player == null || !playerReady) return;
        int vw, vh;
        try {
            vw = player.getVideoWidth();
            vh = player.getVideoHeight();
        } catch (Exception e) {
            return;
        }
        float w = vidTv.getWidth(), h = vidTv.getHeight();
        if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return;
        // 1.4.7: into the game band (on a phone held upright, the TV-shaped band; else the whole screen)
        float[] st = BatView.stageOf(w, h);
        float bh = st[1];
        float s = Math.min(w / vw, bh / vh);
        float dw = vw * s, dh = vh * s;
        float left = (w - dw) / 2f, top = (bh - dh) / 2f; // in the band
        Matrix m = new Matrix();
        m.setScale(dw / w, dh / h);
        m.postTranslate(left, st[0] + top);
        vidTv.setTransform(m);
        batView.videoRect.set(left, top, left + dw, top + dh);
    }

    // ---------------------------------------------------------------- SUMMARY

    private void showSummary() {
        screen = S_SUMMARY;
        batView.setVisibility(View.GONE);
        vidTv.setVisibility(View.GONE);
        placeCam(0);
        boolean land = landscape();
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(16), Ui.dp(12));
        TextView title = Ui.text(this, "오늘 타격 정리", 22, Ui.TEXT, true);
        title.setSingleLine(true);
        box.addView(title);
        String sub = mode == 0 ? "던진 공 " + thrown + "개" : pas + "타석 · 안타 " + abHits + " · 볼넷 " + walks + " · 삼진 " + ks;
        box.addView(Ui.text(this, sub, 13, Ui.SUB2, false), Ui.lpTop(-1, -2, 2));
        LinearLayout nums = new LinearLayout(this);
        String[] names = {"정타", "빠름", "늦음", "헛스윙", "그냥 보냄"};
        int[] vals = {hits, early, late, misses, takes};
        int[] cols = {Ui.GREEN, Ui.YELLOW, 0xFF6FB3FF, Ui.RED, Ui.SUB2};
        for (int i = 0; i < 5; i++) {
            LinearLayout c = Ui.vbox(this);
            c.setGravity(Gravity.CENTER);
            c.setBackground(Ui.round(Ui.PANEL, Ui.LINE, 12, 1));
            c.setPadding(0, Ui.dp(6), 0, Ui.dp(6));
            TextView n = Ui.text(this, String.valueOf(vals[i]), 26, cols[i], true);
            n.setGravity(Gravity.CENTER);
            TextView l = Ui.text(this, names[i], 12, Ui.SUB2, false);
            l.setSingleLine(true);
            l.setGravity(Gravity.CENTER);
            c.addView(n);
            c.addView(l);
            nums.addView(c, Ui.weight(1, i == 0 ? 0 : 6));
        }
        box.addView(nums, Ui.lpTop(-1, -2, 10));
        TextView bhLine = Ui.text(this, "타구: 안타 " + bhHits + " · 2루타 " + bhDoubles + " · 홈런 " + bhHomers + " · 아웃 " + bhOuts + " · 파울 " + bhFouls, 13, Ui.SUB2, false);
        bhLine.setSingleLine(true);
        box.addView(bhLine, Ui.lpTop(-1, -2, 8));

        // per kind: swings and the average timing
        StringBuilder tab = new StringBuilder();
        String tip = null;
        float worst = 0;
        int worstK = -1;
        box.addView(Ui.text(this, "구종별 스윙 타이밍", 14, Ui.TEXT, true), Ui.lpTop(-1, -2, 12));
        for (int k = 0; k < 4; k++) {
            int n = 0, sw = 0, hit = 0;
            float sum = 0;
            for (float[] r : log) {
                if ((int) r[0] != k) continue;
                n++;
                if (r[2] != 4) sw++;
                if (r[2] == 0) hit++;
                if (!Float.isNaN(r[3]) && r[2] != 4 && Math.abs(r[3]) <= 0.3f) sum += r[3];
            }
            if (n == 0) continue;
            int cnt = 0;
            for (float[] r : log) if ((int) r[0] == k && !Float.isNaN(r[3]) && r[2] != 4 && Math.abs(r[3]) <= 0.3f) cnt++;
            float avg = cnt > 0 ? sum / cnt : Float.NaN;
            String t = String.format(Locale.US, "%s · 공 %d · 스윙 %d · 정타 %d · 평균 %s", BatPitch.NAMES[k], n, sw, hit,
                    Float.isNaN(avg) ? "-" : String.format(Locale.US, "%.2f초 %s", Math.abs(avg), avg < 0 ? "빠름" : "늦음"));
            TextView row = Ui.text(this, t, 13, Ui.SUB2, false);
            row.setSingleLine(true);
            box.addView(row, Ui.lpTop(-1, -2, 4));
            if (cnt >= 2 && !Float.isNaN(avg) && Math.abs(avg) > Math.abs(worst)) {
                worst = avg;
                worstK = k;
            }
        }
        if (log.isEmpty()) box.addView(Ui.text(this, "아직 던진 공이 없어요", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 4));
        if (worstK >= 0 && Math.abs(worst) > 0.03f) {
            tip = worst < 0 ? BatPitch.NAMES[worstK] + "에서 스윙이 빨랐어요. 느린 공은 한 박자 더 기다려 보기."
                    : BatPitch.NAMES[worstK] + "에서 스윙이 늦었어요. 조금 더 일찍 준비해 보기.";
        } else if (!log.isEmpty()) {
            tip = "구종마다 타이밍이 고르게 맞았어요.";
        }
        if (tip != null) {
            TextView tt = Ui.text(this, tip, 14, Ui.YELLOW, true);
            tt.setBackground(Ui.round(Ui.PANEL, Ui.LINE, 12, 1));
            tt.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8));
            box.addView(tt, Ui.lpTop(-1, -2, 10));
        }
        LinearLayout btns = new LinearLayout(this);
        btns.addView(Ui.primary(this, "한 번 더 하기", click(new Runnable() {
            public void run() {
                showSide();
            }
        })), Ui.weight(1.3f, 0));
        btns.addView(Ui.secondary(this, "설정", click(new Runnable() {
            public void run() {
                showSetup();
            }
        })), Ui.weight(1, 6));
        box.addView(btns, Ui.lpTop(-1, -2, 12));
        setPage(box, true);
        if (land) box.setPadding(Ui.dp(40), Ui.dp(10), Ui.dp(40), Ui.dp(10));
    }

    // ---------------------------------------------------------------- remote (other phone)

    @Override
    public void onRemoteCommand(final String a) {
        ui.post(new Runnable() {
            public void run() {
                remoteCommand(a);
            }
        });
    }

    private void remoteCommand(String a) {
        if (a.equals("go")) {
            if (!running) remoteStart();
            else throwNow(null);
        } else if (a.startsWith("gp_")) {
            String[] s = a.split("_");
            if (s.length < 4) return;
            int t, c, k;
            try {
                t = Integer.parseInt(s[1]);
                c = Integer.parseInt(s[2]);
                k = Integer.parseInt(s[3]);
            } catch (NumberFormatException e) {
                return;
            }
            if (!running) {
                remoteStart();
                return;
            }
            boolean rh = batView.figure.rightHanded;
            int type = t >= 0 && t <= 3 ? t : maker.pickKind();
            int course = c >= 0 && c <= 12 ? c : maker.pickCourse();
            float kmh = k >= 30 ? k : maker.pickFastSpeed() * BatPitch.SPEED_MUL[type];
            BatPitch p = maker.picked(type, course, Math.round(kmh), rhb, rh);
            throwNow(p);
        } else if (a.equals("again")) {
            if (running && last != null) {
                BatPitch p = last.copy();
                p.build();
                throwNow(p);
            }
        } else if (a.equals("pause")) {
            setPaused(true);
        } else if (a.equals("resume")) {
            setPaused(false);
        } else if (a.equals("sp_u") || a.equals("sp_d")) {
            maker.speedAdd = Math.max(-20, Math.min(20, maker.speedAdd + (a.equals("sp_u") ? 2 : -2)));
            save();
        } else if (a.equals("start")) {
            if (!running) remoteStart();
        } else if (a.equals("restart")) {
            if (running) endSession(false);
            remoteStart();
        }
    }

    private void remoteStart() {
        if (screen == S_AUX) return;
        if (screen != S_SIDE && screen != S_PLAY) {
            showSide();
        }
        startSession();
    }

    private final Runnable publish = new Runnable() {
        public void run() {
            if (!remote.ownedBy(BatActivity.this)) return;
            StringBuilder sb = new StringBuilder("{\"ok\":true");
            sb.append(",\"run\":").append(running);
            sb.append(",\"done\":").append(done);
            sb.append(",\"pa\":").append(paused);
            sb.append(",\"n\":").append(thrown);
            sb.append(",\"tot\":").append(mode == 0 ? target() : 0);
            sb.append(",\"hit\":").append(hits);
            sb.append(",\"miss\":").append(misses);
            sb.append(",\"cnt\":").append(RemoteServer.q(running || done ? countText() : "타격 폰에서 시작을 눌러 주세요"));
            sb.append(",\"lt\":").append(RemoteServer.q(lastTitle));
            sb.append(",\"ll\":").append(RemoteServer.q(lastLine));
            sb.append(",\"lc\":").append(RemoteServer.color(lastColor));
            sb.append(",\"mode\":\"").append(pickMode == 2 ? "r" : pickMode == 1 ? "o" : "m").append('"');
            sb.append(",\"kinds\":[");
            for (int i = 0; i < 4; i++) sb.append(i > 0 ? "," : "").append(maker.kinds[i]);
            sb.append("]");
            sb.append(",\"kmh\":").append(maker.baseSpeed());
            sb.append(",\"has\":").append(last != null);
            String ph = !running ? "idle" : phase == P_COUNT ? "count" : phase == P_WIND ? "wind" : phase == P_FLY ? "fly" : "result";
            sb.append(",\"ph\":\"").append(ph).append('"');
            sb.append(",\"aux\":").append(remote.auxConnected());
            sb.append('}');
            remote.state = sb.toString();
            ui.postDelayed(this, 400);
        }
    };

    // ---------------------------------------------------------------- help camera report (main phone, server thread)

    @Override
    public void onAuxEvent(boolean hello, float ny, boolean bounce, boolean inZone) {
        // the pitching side camera's message; not used here
    }

    @Override
    public void onBatAux(boolean hello, float r) {
        if (hello) return;
        auxR = r;
        auxAt = System.nanoTime();
    }

    // ---------------------------------------------------------------- AUX: this phone is the help camera

    private boolean askingAux;

    private void askAuxTarget() {
        askAuxTarget(false);
    }

    /** 1.4.18: auto = the app was just opened on a phone used as the help camera: connect to the last batting phone by itself. */
    private void askAuxTarget(boolean auto) {
        // this phone is not the batting phone now: its own server must not answer the search
        askingAux = true;
        remote.stop();
        ui.removeCallbacks(publish);
        final EditText codeIn = new EditText(this);
        codeIn.setSingleLine(true);
        codeIn.setTextColor(Ui.TEXT);
        codeIn.setTextSize(22);
        codeIn.setHint("타격 폰의 4자리 번호");
        codeIn.setHintTextColor(Ui.SUB);
        codeIn.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeIn.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        final EditText hostIn = new EditText(this);
        hostIn.setSingleLine(true);
        hostIn.setTextColor(Ui.TEXT);
        hostIn.setHint("예: 192.168.0.12:8765");
        hostIn.setHintTextColor(Ui.SUB);
        String saved = prefs.getString("bat_auxAddr", "");
        int sl = saved.indexOf('/');
        if (sl > 0) {
            hostIn.setText(saved.substring(0, sl));
            String c0 = saved.substring(sl + 1);
            if (c0.matches("[0-9]{4}")) codeIn.setText(c0); // 1.4.18: a pairing key is not typed here
        }
        final TextView status = Ui.text(this, "같은 와이파이에서 타격 폰을 찾는 중이에요…", 13, Ui.YELLOW, false);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(22), Ui.dp(8), Ui.dp(22), Ui.dp(4));
        box.addView(status);
        // 1.4.11: every batting phone on the Wi-Fi as a button; a tap connects (the number is remembered)
        final LinearLayout phones = Ui.vbox(this);
        box.addView(phones, Ui.lpTop(-1, -2, 2));
        box.addView(Ui.text(this, "타격 폰(타자 옆 폰)의 타격 연습 설정에서 보조 카메라를 '포수'나 '바닥'으로 하면 위에 나와요. 처음 한 번은 폰을 누르면 타격 폰에 '허용' 창이 떠요. 거기서 '허용'을 누르면 다음부터는 누르기만 하면 돼요. 이 폰은 공 결과만 보내고 영상은 안 보내요.",
                12, Ui.SUB2, false), Ui.lpTop(-1, -2, 6));
        // 1.4.18: the number and the address only when the list cannot help (an older app on the other phone)
        final LinearLayout manual = Ui.vbox(this);
        manual.addView(codeIn, Ui.lpTop(-1, -2, 4));
        manual.addView(Ui.text(this, "타격 폰 주소", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
        manual.addView(hostIn, Ui.lpTop(-1, -2, 2));
        manual.setVisibility(View.GONE);
        final Button manualB = Ui.secondary(this, "번호로 직접 연결 (목록에 안 나올 때)", null);
        manualB.setTextSize(12);
        manualB.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                manual.setVisibility(View.VISIBLE);
                manualB.setVisibility(View.GONE);
                if (codeIn.getText().length() == 0) codeIn.requestFocus();
            }
        });
        box.addView(manualB, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        box.addView(manual, Ui.lpTop(-1, -2, 4));
        final AlertDialog dlg = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("이 폰은 보조 카메라")
                .setView(Ui.scrollWrap(box))
                .setPositiveButton("연결", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String h = hostIn.getText().toString().trim().replace("http://", "");
                        String c = codeIn.getText().toString().trim();
                        int s = h.indexOf('/');
                        if (s >= 0) {
                            if (c.isEmpty()) c = h.substring(s + 1);
                            h = h.substring(0, s);
                        }
                        if (h.isEmpty() || !c.matches("[0-9a-z]{4,16}")) {
                            toast("위 목록에서 폰을 누르거나, 주소와 4자리 번호를 넣어 주세요");
                            return;
                        }
                        prefs.edit().remove("bat_auxId").apply();
                        connectAux(h + "/" + c, null);
                    }
                })
                .setNegativeButton("취소", null)
                .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                askingAux = false;
                if (screen != S_AUX && "aux".equals(openedFor)) {
                    openedFor = null;
                    finish();
                    return;
                }
                if (screen != S_AUX) restartServer();
            }
        });
        dlg.show();
        PhonePicker.autoId = auto ? prefs.getString("bat_auxId", null) : null;
        PhonePicker.run(this, dlg, phones, status, "타격 폰", "타격", prefs.getString("bat_auxId", null), prefs, new PhonePicker.Pick() {
            public void picked(RemoteServer.Found f, String key) {
                connectAux(f.addr + "/" + key, f.id);
                dlg.dismiss();
            }
        });
    }

    /** 1.4.18: this phone becomes the help camera of host/key; remembered, so it reconnects when the app opens. */
    private void connectAux(String a, String id) {
        auxTarget = a;
        SharedPreferences.Editor e = prefs.edit().putString("bat_auxAddr", a).putString("client_last", "bataux");
        if (id != null) e.putString("bat_auxId", id);
        e.apply();
        showAux();
    }

    /** 1.4.18: 연결 해제 on the help camera: the batting phone forgets it, and it stops reconnecting by itself. */
    private void unpairAux() {
        String a = auxTarget != null ? auxTarget : prefs.getString("bat_auxAddr", "");
        int sl = a.indexOf('/');
        if (sl > 0) {
            final String url = "http://" + a.substring(0, sl) + "/bye/" + a.substring(sl + 1) + "?id=" + RemoteServer.phoneId(this);
            new Thread(new Runnable() {
                public void run() {
                    RemoteServer.getText(url, 1500);
                }
            }, "w2-bye").start();
        }
        PhonePicker.forget(prefs, prefs.getString("bat_auxId", null));
        prefs.edit().remove("client_last").apply();
        toast("연결을 해제했어요. 다시 연결하면 타격 폰에서 '허용'을 한 번 더 눌러야 해요");
        auxTarget = null;
        if ("aux".equals(openedFor)) finish();
        else showSetup();
    }

    private TextView auxStatus;

    /** 1.4.25: what sits behind the 'pick the batting phone' window when 보조 카메라 was pressed on the home screen */
    private void showAuxWait() {
        batView.setVisibility(View.GONE);
        vidTv.setVisibility(View.GONE);
        LinearLayout b = Ui.vbox(this);
        b.setGravity(android.view.Gravity.CENTER);
        b.setPadding(Ui.dp(24), Ui.dp(24), Ui.dp(24), Ui.dp(24));
        b.addView(Ui.text(this, "보조 카메라", 20, Ui.TEXT, true));
        b.addView(Ui.text(this, "연결할 타격 폰을 고르는 중이에요", 13, Ui.SUB, false), Ui.lpTop(-2, -2, 8));
        setPage(b, false);
    }

    private void showAux() {
        screen = S_AUX;
        batView.setVisibility(View.GONE);
        vidTv.setVisibility(View.GONE);
        camera.flip180 = prefs.getBoolean("bat_auxFlip", false);
        placeCam(1);
        boolean land = landscape();
        FrameLayout f = new FrameLayout(this);
        TextView help = foldText("보조 카메라 · " + (auxKind == 2 ? "바닥" : "포수 자리") + " · " + lineWord() + " 선을 홈플레이트 몸쪽 끝, 파란 선을 바깥쪽 끝에 맞춰요. 영상은 안 보내고 결과만 보내요.");
        auxStatus = Ui.text(this, "", 13, Ui.YELLOW, true);
        auxStatus.setMaxLines(2);
        addGuideText(null, land);
        // 1.3.1: words and buttons beside the picture, as on the side camera screen
        LinearLayout bar = camPanel();
        bar.addView(auxStatus, new LinearLayout.LayoutParams(-1, -2));
        bar.addView(guideTv, Ui.lpTop(-1, -2, 4));
        addHelp(bar, help, land);
        Button colorB = Ui.secondary(this, tracker.hasColor() ? "색 다시 잡기" : batWord() + " 색 잡기", click(new Runnable() {
            public void run() {
                pickColorNext = true;
                toast(tapWhat());
            }
        }));
        Button swapB = Ui.secondary(this, "선 바꾸기", click(new Runnable() {
            public void run() {
                float t = auxIn;
                auxIn = auxOut;
                auxOut = t;
                save();
                overlay.invalidate();
            }
        }));
        Button flipB = Ui.secondary(this, "화면 180도", click(new Runnable() {
            public void run() {
                boolean fl = !prefs.getBoolean("bat_auxFlip", false);
                prefs.edit().putBoolean("bat_auxFlip", fl).apply();
                camera.flip180 = fl;
                camera.updateTransform();
            }
        }));
        Button endB = Ui.secondary(this, "끝내기", click(new Runnable() {
            public void run() {
                auxTarget = null;
                showSetup();
            }
        }));
        Button placeB = Ui.secondary(this, auxKind == 2 ? "자리: 바닥" : "자리: 포수 자리", click(new Runnable() {
            public void run() {
                auxKind = auxKind == 2 ? 1 : 2;
                save();
                showAux();
            }
        }));
        Button byeB = Ui.secondary(this, "연결 해제", click(new Runnable() {
            public void run() {
                unpairAux();
            }
        }));
        Button[] bs = {colorB, placeB, swapB, flipB, byeB, endB};
        for (Button b : bs) {
            b.setTextSize(12);
            Ui.fit(b);
        }
        if (land) {
            bar.addView(Ui.row(this, 6, colorB, placeB), Ui.lpTop(-1, Ui.dp(Ui.H), 8));
            bar.addView(Ui.row(this, 6, swapB, flipB), Ui.lpTop(-1, Ui.dp(Ui.H), 6));
            bar.addView(Ui.row(this, 6, byeB, endB), Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        } else {
            // 1.4.18: two rows of three (연결 해제 added)
            LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
            for (int i = 0; i < bs.length; i++) (i < 3 ? r1 : r2).addView(bs[i], Ui.weight(1, i % 3 == 0 ? 0 : 4));
            bar.addView(r1, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
            bar.addView(r2, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        }
        View topSpace = new View(this); // no top bar here: the picture starts at the top
        f.addView(topSpace, new FrameLayout.LayoutParams(-1, 0, Gravity.TOP));
        addCamPanel(f, topSpace, bar);
        setPage(f, false);
        updateGuideSensor();
        ui.removeCallbacks(auxHello);
        ui.post(auxHello);
        refreshAux();
    }

    private void refreshAux() {
        if (auxStatus == null || screen != S_AUX) return;
        String s = (auxLinked ? "타격 폰 연결됨" : "타격 폰 연결 안 됨") + " · 보낸 스윙 " + auxSent + (auxLast.isEmpty() ? "" : " · " + auxLast)
                + (tracker.hasColor() ? (tracker.found ? " · " + batWord() + " 보임" : " · " + batWord() + " 안 보임") : " · 색을 잡아 주세요");
        auxStatus.setText(s);
        auxStatus.setTextColor(auxLinked ? Ui.GREEN : Ui.YELLOW);
        overlay.invalidate();
    }

    private String auxUrl(String q) {
        String t = auxTarget;
        int sl = t.indexOf('/');
        return "http://" + t.substring(0, sl) + "/y/" + t.substring(sl + 1) + "?id=" + Long.toHexString(new java.util.Random().nextLong()) + q;
    }

    private final Runnable auxHello = new Runnable() {
        public void run() {
            if (screen != S_AUX || auxTarget == null) return;
            final String url = auxUrl("&hello=1");
            new Thread(new Runnable() {
                public void run() {
                    final boolean ok = RemoteServer.get(url, 1500);
                    ui.post(new Runnable() {
                        public void run() {
                            auxLinked = ok;
                            refreshAux();
                        }
                    });
                }
            }, "w2-bat-hello").start();
            refreshAux();
            ui.postDelayed(this, 2000);
        }
    };

    /** help camera, camera thread: a swing is a burst of fast tape moves; its reach is the farthest point toward the outside line */
    private float prevAuxP = Float.NaN;
    private long prevAuxT;

    private void auxFrame(long t, float[] pq) {
        if (pq == null) {
            maybeEndSwing(t);
            return;
        }
        float span = auxOut - auxIn;
        if (Math.abs(span) < 0.02f) return;
        float r = (pq[0] - auxIn) / span;
        if (!Float.isNaN(prevAuxP)) {
            float dts = (t - prevAuxT) / 1e9f;
            float v = dts > 0 ? Math.abs(pq[0] - prevAuxP) / dts : 0;
            if (v > 1.0f) {
                if (!swingOn) {
                    swingOn = true;
                    swingMax = r;
                }
                swingLastMove = t;
            }
        }
        if (swingOn) swingMax = Math.max(swingMax, r);
        prevAuxP = pq[0];
        prevAuxT = t;
        maybeEndSwing(t);
    }

    private void maybeEndSwing(long t) {
        if (!swingOn || t - swingLastMove < 250_000_000L) return;
        swingOn = false;
        final float r = swingMax;
        prevAuxP = Float.NaN;
        ui.post(new Runnable() {
            public void run() {
                sendAuxSwing(r);
            }
        });
    }

    private void sendAuxSwing(float r) {
        if (auxTarget == null) return;
        auxSent++;
        auxLast = r < 0.1f ? "몸쪽까지만" : r > 0.9f ? "바깥까지" : "가운데까지";
        refreshAux();
        final String url = auxUrl(String.format(Locale.US, "&r=%.3f", r));
        new Thread(new Runnable() {
            public void run() {
                boolean ok = false;
                for (int i = 0; i < 3 && !ok; i++) ok = RemoteServer.get(url, 600);
                final boolean sent = ok;
                ui.post(new Runnable() {
                    public void run() {
                        auxLinked = sent;
                        if (!sent) auxLast += " (못 보냄)";
                        refreshAux();
                    }
                });
            }
        }, "w2-bat-send").start();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (screen == S_PLAY && e.getAction() == MotionEvent.ACTION_DOWN) showBar();
        return super.dispatchTouchEvent(e);
    }

    @SuppressWarnings("unused")
    private static ViewGroup.LayoutParams none() {
        return null;
    }
}
