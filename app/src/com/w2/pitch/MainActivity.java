package com.w2.pitch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Size;
import java.io.File;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.PointF;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.Image;
import android.media.ToneGenerator;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity implements BallDetector.Callback, CameraController.Listener,
        OverlayView.Host, TextToSpeech.OnInitListener, Updater.Listener, RemoteServer.Host, TestLog.Host {

    private static final int SCR_START = 0, SCR_ZONE = 1, SCR_LIVE = 2, SCR_STATS = 3, SCR_VIEW = 4, SCR_SET = 5;
    private static final int REQ_CAMERA = 7;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Game game;
    private int screen = SCR_START;
    private int pendingCamScreen = -1;
    private String cam = "pitcher";
    private float[] zone; // u0,v0,u1,v1 on the camera picture, null until placed
    private boolean voiceOn = true;

    private FrameLayout root;
    private Updater updater;
    private String updateStatus = "";
    private TextView versionView;

    // camera screen (built once, kept across rotations)
    private LinearLayout camScreen;
    private FrameLayout camFrame;
    private TextureView texture;
    private OverlayView overlay;
    private ScrollView panelScroll;
    private TextView chip;
    /** Test recording in progress (null when off). */
    private TestLog testLog;
    private String lastReject;
    private long rejectUntil;
    private TextView callView;
    private Button voiceBtn, pauseBtn, startBtn, castBtn, menuBtn, qrPill, rotBtn;
    /** Screen turning: 0 follows the phone, 1 stays landscape, 2 stays portrait (0.8.4: always a button for it). */
    private int orientMode;
    /** Judging phone: use the side camera phone's height and bounce (option, off by default). */
    private boolean auxOn;
    /** This phone is the side camera: it sends what it sees to the judging phone and keeps no score. */
    private boolean auxMode;
    private String auxTarget; // "host:port/code" of the judging phone
    private int auxSeen;
    private String auxLast = "";
    private boolean auxLinked;
    /** Judging phone: the side camera's last pitch, waiting to be matched with this phone's call. */
    private long auxAt = -1;
    private float auxNy = Float.NaN;
    private boolean auxBounce, auxIn, auxUsed = true;
    /** When the last pitch was added: the ended at-bat's dots stay a moment, then the board starts fresh. */
    private long lastAddAt;
    private TextView pitchBig;
    private LinearLayout topBar, board;
    private TextView zoomText, modeText;
    private Button modeBtn;
    private boolean buttonMode;
    private CameraController camera;
    private final BallDetector detector = new BallDetector(this);
    /** 1.4.33: the slow replay of the pitch just thrown */
    private PitchReplay pitchReplay;
    private float fps;
    private int fpsTarget;
    private int detState = BallDetector.ST_WARMUP;
    private boolean paused;

    // live panel parts
    private TextView inningText, totalsText;
    private BoardViews.CountView countView;
    private Button fixBtn, delBtn;
    /** 1.4.8: how far the zone was moved up (+) or down (-) for this game, in half ABS cells (1/6 of the zone) */
    private int heightAdj, heightAdjGame = -1;
    private TextView heightTv;
    private Button heightDown, heightUp;
    /** the zone as set (kept and saved while the height is moved) */
    private float[] zoneBase;
    // zone panel parts
    private TextView colorStatus;
    private Button colorBtn;
    private TextView ignoreStatus;
    private Button ignoreClearBtn;

    // camera moved notice
    private LinearLayout movedPanel;
    private TextView movedSub;
    // second phone
    private RemoteServer remote;
    private Game.Call lastCall;
    private int callId;
    private String chipWhat = "";
    private int chipColor = Ui.TEXT;
    private android.webkit.WebView viewer;
    // debug view, calls out loud
    private boolean debugOn, callVoice;
    // zone screen tools over the camera picture
    private TextView zoneHint;
    private LinearLayout zoomCol;
    private Button zoneDone, setPill, platePill;
    private boolean zonePanelOpen;
    // camera picture for the other phone
    private final java.util.concurrent.atomic.AtomicBoolean frameBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private long lastFrameAt;
    private final java.util.concurrent.atomic.AtomicBoolean dbgPosted = new java.util.concurrent.atomic.AtomicBoolean();

    private TextToSpeech tts;
    private Voice voice;
    private boolean ttsReady;
    private ToneGenerator tone;

    private final Runnable hideCall = new Runnable() {
        @Override
        public void run() {
            if (callView != null) callView.setVisibility(View.GONE);
        }
    };

    private DisplayManager.DisplayListener displayListener;

    // ---------------------------------------------------------------- life cycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.forgetScroll("set");
        // the screen stays on the whole time the app is open (camera phone and remote phone)
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Ui.fitScreen(this); // 1.4.11: a smaller phone shows the whole screen smaller, as one picture
        prefs = getSharedPreferences("w2pitch", MODE_PRIVATE);
        Shot.prep(this, prefs); // test build only: the orientation the screen check asks for
        History.init(this, prefs); // 1.4.14: keep each day's records for 지난 기록
        FieldFigure.init(this); // 1.4.22: people on the zone screen to place the phone by
        pitchReplay = new PitchReplay(this); // 1.4.33
        pitchReplay.armed = Glow.on(this);
        detector.tap = pitchReplay;
        game = Game.load(prefs);
        game.save(prefs);
        cam = prefs.getString("cam", "pitcher");
        voiceOn = prefs.getBoolean("voice", true);
        level = prefs.getInt("level", BallDetector.LV_NORMAL);
        judgeCross = prefs.getBoolean("judgeCross", false);
        calOn = prefs.getBoolean("calOn", false);
        flip180 = prefs.getBoolean("flip180", false);
        gateOn = prefs.getBoolean("gateOn", true);
        watchAll = prefs.getBoolean("watchAll", false);
        autoZone = prefs.getBoolean("autoZone", false);
        buttonMode = prefs.getBoolean("buttonMode", false);
        debugOn = prefs.getBoolean("debug", false);
        callVoice = prefs.getBoolean("callVoice", true);
        orientMode = prefs.getInt("orient", 0);
        auxOn = prefs.getBoolean("auxOn", false);
        hs120 = prefs.getBoolean("hs120", false);
        hsFps = prefs.getInt("hs_fps", 120) == 240 ? 240 : 120;
        loadSpeedPrefs();
        applyOrientation();
        detector.debugOn = debugOn;
        applyOptions();
        loadZone();
        loadColor();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(0xFF000000);
        outer = new FrameLayout(this);
        outer.setBackgroundColor(Ui.BG);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        outer.addView(root, new FrameLayout.LayoutParams(-1, -1));
        // 1.2.0: no app button row at the bottom; the phone's own back/home buttons show there
        setContentView(outer);
        outer.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets in) {
                // 1.2.0: what really covers the window (0 when the window stops above the phone's buttons)
                insetL = in.getSystemWindowInsetLeft();
                insetR = in.getSystemWindowInsetRight();
                insetB = in.getSystemWindowInsetBottom();
                layoutBars();
                return in;
            }
        });
        keepAwake();

        // 1.4.18: one server for the whole app (pitching and batting), so other phones stay connected
        remote = RemoteServer.shared(this);

        tts = new TextToSpeech(this, this);
        voice = new Voice(this);
        updater = new Updater(this, this);

        displayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int id) {
            }

            @Override
            public void onDisplayRemoved(int id) {
            }

            @Override
            public void onDisplayChanged(int id) {
                // a half turn (one landscape side to the other) doesn't change the layout, only the picture
                if (camera != null && isCamScreen()) {
                    camera.updateTransform();
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (camera != null && isCamScreen()) camera.updateTransform();
                        }
                    }, 350);
                }
            }
        };
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displayListener, ui);

        showStart();
        if (Shot.name(this) == null) updater.checkOnce();
        boolean link = getIntent() != null && getIntent().getData() != null;
        handleLink(getIntent());
        // 1.4.18: a phone used as a remote or side camera connects to its camera phone again by itself
        if (!link && Shot.name(this) == null && state == null) autoReconnect();
        Shot.run(this, this::runShot);
    }

    /** test build only (screen check): a few made-up records so the record screens show their rows */
    private void shotSampleRecords() {
        if (prefs.getBoolean("shotSamples", false)) return;
        prefs.edit().putBoolean("shotSamples", true).commit();
        try {
            for (int g = 0; g < 2; g++) {
                for (int i = 0; i < 6; i++) {
                    Game.Pitch p = new Game.Pitch();
                    p.strike = i % 3 != 0;
                    p.nx = 0.2f + 0.1f * i;
                    p.ny = 0.5f;
                    game.add(p);
                }
                if (g == 0) game.newGame();
            }
            game.save(prefs);
            for (int i = 0; i < 2; i++) {
                BatLog.Session x = new BatLog.Session();
                x.when = System.currentTimeMillis() - (2 - i) * 600_000L;
                x.thrown = 10 + i * 5;
                x.hits = 3 + i;
                x.early = 2;
                x.late = 2;
                x.misses = 3;
                BatLog.add(prefs, x);
            }
            List<String> lines = swingLines();
            for (int k = 0; k < 2; k++) {
                SwingMath.Swing sw = new SwingMath.Swing();
                int n = 20;
                sw.t = new float[n];
                sw.p = new float[n][];
                sw.tip = new float[n][];
                for (int f = 0; f < n; f++) {
                    sw.t[f] = f / 30f;
                    sw.p[f] = new float[SwingMath.JOINTS * 2];
                    for (int c = 0; c < sw.p[f].length; c++) sw.p[f][c] = 0.3f + 0.02f * c + (c % 2 == 0 ? 0.01f * f * f / 20f : 0);
                    sw.tip[f] = new float[]{Float.NaN, Float.NaN};
                }
                sw.start = 4;
                sw.contact = 14;
                sw.end = 19;
                sw.autoStart = 4;
                sw.autoContact = 14;
                sw.fps = 30;
                sw.when = System.currentTimeMillis() - (2 - k) * 300_000L;
                lines.add(SwingMath.toLine(sw));
            }
            writeSwingLines(lines);
        } catch (Exception ignored) {
        }
    }

    /** test build only (screen check): opens one screen by name */
    private void runShot(String n) {
        if (n.startsWith("bat:")) {
            startActivity(Shot.forward(this, BatActivity.class, n.substring(4)));
            return;
        }
        if (n.startsWith("swing:")) {
            startActivity(Shot.forward(this, SwingActivity.class, n.substring(6)));
            return;
        }
        CameraController.debugGlView = n.equals("live_gl");
        CameraController.debugCodec = n.equals("live_codec");
        debugChipF = n.equals("live_chip") ? "고속 120 · 받음 120 · 처리 118fps · 놓침 2/초 · 폰이 뜨거워요 · 옆 카메라 없음"
                : n.equals("live_hsfail") || n.equals("zone_hsfail") ? "보통 30fps · 고속 안 됨: 폰이 고속 방법 3가지를 모두 거절했어요" : null;
        if (n.endsWith("_hsfail")) {
            hs120 = true;
            hsLive = false;
        }
        debugAux = n.equals("set_aux") ? "등록됨 · 끊김" : null;
        switch (n) {
            case "home_pitch": prefs.edit().putInt("homeMode", 0).commit(); showStart(); break;
            case "home_bat": prefs.edit().putInt("homeMode", 1).commit(); showStart(); break;
            case "pitch_start": showPitchStart(); break;
            case "remote_choice": showRemoteChoice(); break;
            case "set_basic": setTab = 0; showSettings(false); break;
            case "set_adv": setTab = 1; showSettings(false); break;
            case "set_voice": setTab = 2; showSettings(false); break;
            case "set_help": setTab = 0; showSettings(false); showSettingsHelp(); break;
            case "hs_check": setTab = 1; showSettings(false); showHighSpeedCheck(); break;
            case "stats_pitch": shotSampleRecords(); statsTab = 0; showStats(); break;
            case "stats_bat": shotSampleRecords(); statsTab = 1; showStats(); break;
            case "stats_swing": shotSampleRecords(); statsTab = 2; showStats(); break;
            case "zone_pitcher": case "zone_floor": case "zone_catcher":
                prefs.edit().putString("cam", n.substring(5)).commit();
                cam = n.substring(5);
                loadZone();
                openCamScreen(SCR_ZONE);
                break;
            case "zone_tools":
                zonePanelOpen = true;
                openCamScreen(SCR_ZONE);
                break;
            case "live": openCamScreen(SCR_LIVE); break;
            case "live_gl": openCamScreen(SCR_LIVE); break;
            case "live_codec": openCamScreen(SCR_LIVE); break;
            case "live_chip": openCamScreen(SCR_LIVE); break;
            case "live_hsfail": openCamScreen(SCR_LIVE); break;
            case "zone_hsfail": openCamScreen(SCR_ZONE); break;
            case "set_aux": setTab = 0; auxOn = true; showSettings(false); break;
            case "options": showOptionsDialog(); break;
            case "remote": showRemoteDialog(); break;
            case "viewer_addr": askViewerAddress(true); break;
            default: break;
        }
    }

    private void autoReconnect() {
        String last = prefs.getString("client_last", null);
        if ("view".equals(last)) askViewerAddress(false, true);
        else if ("aux".equals(last)) askViewerAddress(true, true);
        else if ("bataux".equals(last)) startActivity(new Intent(this, BatActivity.class).putExtra("open", "aux").putExtra("auto", true));
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleLink(i);
    }

    /** w2pitch://host:port/code from the camera phone's page or QR: open its remote screen in the app. */
    private void handleLink(Intent i) {
        if (i == null || !Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        Uri u = i.getData();
        if (!"w2pitch".equals(u.getScheme())) return;
        String host = u.getHost();
        int port = u.getPort();
        String path = u.getPath() == null ? "" : u.getPath();
        // only a phone on the same home network, and only our own remote page
        if (host == null || !host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") || port < 8765 || port > 8774
                || !path.matches("/[0-9]{4}/?")) {
            Toast.makeText(this, "리모컨 주소가 올바르지 않아요", Toast.LENGTH_LONG).show();
            return;
        }
        String a = host + ":" + port + "/" + path.replace("/", "");
        prefs.edit().putString("viewerAddr", a).apply();
        setIntent(new Intent());
        openViewer("http://" + a);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.holdScreen(this, true); // 1.4.11
        resumed = true;
        if (game.rollDay()) game.save(prefs);
        hideSystemBars();
        keepAwake();
        if (isCamScreen()) startCamera();
        updateGuideSensor();
        PairUi.resumed(this);
        syncServer();
        if (screen == SCR_START) showStart();
        updater.onResume();
        updater.checkAgainIfOld();
    }

    @Override
    protected void onPause() {
        Ui.holdScreen(this, false); // 1.4.11
        PairUi.paused(this);
        super.onPause();
        resumed = false;
        if (voice != null && voice.recording()) {
            voice.stopRecord(false);
            VoicePanel.refreshAll();
        }
        if (calStep > 0) calCancel();
        stopGuideSensor();
        stopCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener);
        if (remote != null && remote.ownedBy(this)) remote.stop();
        ui.removeCallbacks(publish);
        ui.removeCallbacksAndMessages(null); // 1.4.4: every repeating refresh (screen, aux status, recording) stops with the app, as in batting and swing practice
        if (viewer != null) viewer.destroy();
        detector.tap = null;
        if (pitchReplay != null) pitchReplay.close();
        final StillPose sp = stillPose;
        stillPose = null;
        if (sp != null) new Thread(new Runnable() {
            @Override
            public void run() {
                sp.close();
            }
        }, "w2-still-close").start();
        if (tts != null) tts.shutdown();
        if (voice != null) voice.release();
        if (tone != null) tone.release();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        // 1.2.0: only the status bar is hidden; the phone's back/home buttons stay (no app row there)
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        Ui.fitScreen(this);
        if (calStep > 0) {
            // the still pictures and lines were for the old screen shape
            calCancel();
            Toast.makeText(this, "화면이 돌아가서 미트 높이 맞추기를 멈췄어요. 다시 시작해 주세요", Toast.LENGTH_LONG).show();
        }
        switch (screen) {
            case SCR_START: showStart(); break;
            case SCR_STATS: showStats(); break;
            case SCR_SET: showSettings(settingsFromLive); break;
            case SCR_VIEW: break;
            default:
                layoutCamScreen();
                break;
        }
    }

    @Override
    public void onBackPressed() {
        if (calStep > 0) {
            calCancel();
            return;
        }
        if (overlay != null && overlay.sampling) {
            setSampling(false);
            if (sampleMode >= 0) endColorPick();
            return;
        }
        if (sampleMode >= 0 && screen == SCR_ZONE) {
            endColorPick();
            return;
        }
        if (screen == SCR_VIEW && viewer != null && viewer.canGoBack()) {
            viewer.goBack();
            return;
        }
        // 1.2.0: back goes one screen back
        if (screen == SCR_START) {
            super.onBackPressed();
        } else if (screen == SCR_SET && settingsFromLive) {
            openCamScreen(zone != null ? SCR_LIVE : SCR_ZONE);
        } else if (screen == SCR_SET && settingsFromZone) {
            settingsFromZone = false;
            VoicePanel.leave();
            openCamScreen(SCR_ZONE);
        } else if (screen == SCR_ZONE && !auxMode) {
            if (zone != null) {
                saveZone();
                saveZoom();
            }
            zonePanelOpen = false;
            if (zoneFrom == SCR_SET) showSettings(false);
            else showStart();
        } else if (screen == SCR_LIVE && !auxMode && liveFromZone) {
            openCamScreen(SCR_ZONE);
        } else {
            showStart();
        }
    }

    /** 1.3.1: width of the button strip beside the picture on the zone screen, lying down */
    private static final int ZONE_STRIP = 220;

    private boolean landscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean isCamScreen() {
        return screen == SCR_ZONE || screen == SCR_LIVE;
    }

    // ---------------------------------------------------------------- start screen (1.2.0: home with 투구 | 타격 tabs)

    // 1.2.4: a third spot, behind the catcher and above his head, looking at the pitcher (test).
    // It only picks settings for the same judging (zone, entry side, no entry band); nothing in
    // the judging itself changes, and the two old spots keep exactly what they had.
    private static final String[] CAM_LONG = {"투수 뒤 (삼각대)", "바닥 (투수·포수 사이)", "포수 뒤 (머리 위)"};
    private static final String[] CAM_SHORT = {"투수 뒤", "바닥", "포수 뒤"};
    private static final String CAM_OVER = "catcher";
    private static final String OVER_SAFETY = "폰은 포수 머리보다 충분히 높게(손을 뻗어도 안 닿게), 포수보다 조금 뒤에 단단히 고정해 주세요. "
            + "공이나 배트가 닿지 않는 곳이어야 해요. 이 자리는 공 높이를 잘 못 봐서, 바닥 보조 카메라와 같이 쓰는 걸 권해요. "
            + "포수 얼굴이 안 보여서 자동 존은 안 될 수 있어요. 존은 손으로 맞춰 주세요.";
    private int homeMode;

    private int camIndex() {
        return "floor".equals(cam) ? 1 : CAM_OVER.equals(cam) ? 2 : 0;
    }

    private void setCam(int i) {
        cam = i == 1 ? "floor" : i == 2 ? CAM_OVER : "pitcher";
        prefs.edit().putString("cam", cam).apply();
        if (i == 2) Toast.makeText(this, "폰은 포수 머리보다 충분히 높게, 조금 뒤에 단단히 고정해 주세요.", Toast.LENGTH_LONG).show();
        loadZone();
        applyOptions();
    }

    private void showStart() {
        settingsFromZone = false;
        if (calStep > 0) calCancel();
        stopAux();
        stopCamera();
        closeViewer();
        sampleMode = -1;
        screen = SCR_START;
        final boolean land = landscape();
        homeMode = prefs.getInt("homeMode", 0);
        final boolean bat = homeMode == 1;

        // 1.2.1: a big title in the middle, the version under it (tap the version for the credits)
        LinearLayout titleRow = Ui.vbox(this);
        titleRow.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView title = Ui.text(this, "W2-Ballpark", land ? 34 : 42, Ui.YELLOW, true);
        title.setSingleLine(true);
        title.setTypeface(Ui.heavy());
        title.setIncludeFontPadding(false);
        title.setGravity(Gravity.CENTER);
        title.setShadowLayer(Ui.dp(10), 0, Ui.dp(2), 0xCC000000);
        // 1.4.20: a small share sign at the top right of the title sends the latest version's page (KakaoTalk etc.);
        // an empty place of the same size on the left keeps the title in the middle
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.TOP);
        int shareW = Ui.dp(34);
        head.addView(new View(this), new LinearLayout.LayoutParams(shareW, 1));
        head.addView(title, new LinearLayout.LayoutParams(-2, -2));
        final android.widget.ImageView shareB = new android.widget.ImageView(this);
        shareB.setImageDrawable(new Icon(Icon.SHARE, Ui.SUB, 20));
        shareB.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        shareB.setContentDescription("최신 버전 링크 보내기");
        shareB.setBackground(Ui.ripple(Ui.round(0x00000000, 0x00000000, 17, 0)));
        shareB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLatest();
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(shareW, shareW);
        sp.leftMargin = Ui.dp(2);
        head.addView(shareB, sp);
        titleRow.addView(head, new LinearLayout.LayoutParams(-2, -2));
        versionView = Ui.text(this, versionLine(), 11, Ui.SUB, false);
        versionView.setPaintFlags(versionView.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        versionView.setSingleLine(true);
        versionView.setGravity(Gravity.CENTER);
        versionView.setPadding(Ui.dp(10), Ui.dp(6), Ui.dp(10), Ui.dp(6));
        versionView.setMinHeight(Ui.dp(36)); // 1.4.13: it is a button now (update check), so easier to tap
        versionView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkUpdateNow();
            }
        });
        titleRow.addView(versionView, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout tabs = Ui.tabs(this, new String[]{"투구 연습", "타격 연습"}, new int[]{Icon.BALL, Icon.BAT}, homeMode, land, land ? 56 : 72,
                new Ui.IntPick() {
                    public void pick(int i) {
                        prefs.edit().putInt("homeMode", i).apply();
                        showStart();
                    }
                });

        // 1.2.3: the tab strip is see-through too, so the ballpark shows behind it
        tabs.setBackground(Ui.round(Ui.glass(Ui.PANEL, 0x99), Ui.glass(Ui.LINE, 0xD9), 16, 1));

        // one line on what starts, with 바꾸기
        String infoText;
        if (bat) {
            boolean match = prefs.getInt("bat_mode", 0) == 1;
            String[] cn = match ? new String[]{"3타석", "5타석", "9타석", "끝없이"} : new String[]{"공 10개", "공 20개", "공 30개", "끝없이"};
            infoText = "타자 " + (prefs.getBoolean("bat_rhb", true) ? "우타" : "좌타") + " · " + cn[Math.max(0, Math.min(3, prefs.getInt("bat_cnt", 1)))]
                    + " · " + new String[]{"느리게", "보통", "빠르게"}[Math.max(0, Math.min(2, prefs.getInt("bat_speed", 1)))];
        } else {
            // 1.3.2: the short camera name, so the line never goes to two lines and the box keeps its size
            infoText = "카메라: " + CAM_SHORT[camIndex()] + " · " + (zone != null ? "지난 존 있음" : "존 아직 없음");
        }
        LinearLayout info = new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        info.setBackground(Ui.ripple(Ui.round(Ui.glass(Ui.PANEL, 0x99), Ui.glass(Ui.BORDER, 0xD9), 12, 1)));
        info.setMinimumHeight(Ui.dp(48));
        TextView it = Ui.text(this, infoText, 13, Ui.TEXT, false);
        it.setSingleLine(true);
        it.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(it, new LinearLayout.LayoutParams(0, -2, 1));
        TextView ch = Ui.text(this, "바꾸기", 12, Ui.YELLOW, true);
        LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(-2, -2);
        chp.leftMargin = Ui.dp(8);
        info.addView(ch, chp);
        info.setClickable(true);
        info.setContentDescription(infoText + ", 바꾸기");
        info.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (bat) openBatting("setup");
                else showPitchStart();
            }
        });

        // six tiles: 2 across standing up, 3 across lying down
        List<View> ts = new ArrayList<View>();
        ts.add(Ui.tile(this, Icon.ROT, ORIENT_NAMES[orientMode], "화면 방향", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setOrient((orientMode + 1) % 3);
                showStart();
            }
        }));
        ts.add(Ui.tile(this, Icon.STATS, "오늘 기록", bat ? "타격 기록이 먼저 열려요" : "투구 기록이 먼저 열려요", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                statsTab = homeMode;
                statsDay = null; // 1.4.14: the tile always opens today
                showStats();
            }
        }));
        // 1.4.24: like 보조 카메라: this phone becomes the remote, straight to the list of main phones
        ts.add(Ui.tile(this, Icon.REMOTE, "리모컨 연결", "이 폰을 리모컨으로", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askViewerAddress(false);
            }
        }));
        ts.add(Ui.tile(this, Icon.TV, "TV로 보기", "폰 화면을 TV에", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCast();
            }
        }));
        ts.add(Ui.tile(this, Icon.AUX, "보조 카메라", bat ? "이 폰을 포수 쪽 카메라로" : "이 폰을 옆 카메라로", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (bat) openBatting("aux");
                else askViewerAddress(true);
            }
        }));
        ts.add(Ui.tile(this, Icon.SET, "연습 설정", bat ? "설정 → 옆 카메라 → 시작" : "설정 → 존 맞추기 → 시작", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (bat) openBatting("setup");
                else showSettings(false);
            }
        }));
        int cols = land ? 3 : 2;
        LinearLayout grid = Ui.vbox(this);
        for (int i = 0; i < ts.size(); i += cols) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setBaselineAligned(false);
            for (int k = 0; k < cols; k++) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
                if (k > 0) p.leftMargin = Ui.dp(land ? 8 : 10);
                r.addView(ts.get(i + k), p);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, Ui.dp(land ? 104 : 108));
            if (i > 0) rp.topMargin = Ui.dp(land ? 8 : 10);
            grid.addView(r, rp);
        }

        Button go = Ui.primary(this, "연습 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (bat) openBatting("side");
                else showPitchStart();
            }
        });
        go.setTextSize(18);
        go.setCompoundDrawables(new Icon(Icon.PLAY, Ui.DARK_TEXT, 18), null, null, null);
        go.setCompoundDrawablePadding(Ui.dp(8));
        Ui.centerIcon(go);
        int goH = Ui.dp(land ? 56 : 60);
        // 1.3.0: batting has two ways to practise: the swing alone (front diagonal phone, no TV) and the TV batting
        View goView = go;
        if (bat) {
            go.setText("TV 타격 연습");
            go.setTextSize(land ? 15 : 16);
            go.setCompoundDrawables(null, null, null, null);
            Button sw = Ui.primary(this, "스윙 연습", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startActivity(new Intent(MainActivity.this, SwingActivity.class));
                }
            });
            sw.setTextSize(land ? 15 : 16);
            sw.setCompoundDrawables(new Icon(Icon.BAT, Ui.DARK_TEXT, 18), null, null, null);
            sw.setCompoundDrawablePadding(Ui.dp(6));
            Ui.centerIcon(sw);
            LinearLayout two = new LinearLayout(this);
            two.setOrientation(LinearLayout.HORIZONTAL);
            two.addView(sw, new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams gp2 = new LinearLayout.LayoutParams(0, -1, 1);
            gp2.leftMargin = Ui.dp(land ? 8 : 10);
            two.addView(go, gp2);
            goView = two;
        }

        // small line for test recordings, only when there are some
        TextView rec = null;
        if (!TestLog.recordings(this).isEmpty()) {
            rec = Ui.text(this, "판정 녹화 보내기", 12, Ui.SUB, false);
            rec.setPaintFlags(rec.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            rec.setGravity(Gravity.CENTER);
            rec.setPadding(0, Ui.dp(6), 0, Ui.dp(6));
            rec.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showRecordings();
                }
            });
        }

        // 1.2.1: everything sits in the middle of the screen, over a faint ballpark
        LinearLayout body = new LinearLayout(this);
        if (land) {
            // 1.3.1: title line across the top, then two columns that start and end on the same lines:
            // the tabs, the info line and 연습 시작 on the left, the six tiles stretched to the same height on the right
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(10));
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.BOTTOM);
            title.setGravity(Gravity.START | Gravity.BOTTOM);
            titleRow.removeView(versionView);
            // 1.4.21: the title and its share sign come out of their centred row (1.4.20 moved only the title,
            // which was still in that row, so the home screen stopped when lying down)
            head.removeView(title);
            head.removeView(shareB);
            top.addView(title, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(Ui.dp(34), Ui.dp(34));
            sl.gravity = Gravity.TOP;
            sl.leftMargin = Ui.dp(2);
            top.addView(shareB, sl);
            versionView.setPadding(Ui.dp(10), 0, Ui.dp(8), Ui.dp(4));
            top.addView(versionView, new LinearLayout.LayoutParams(-2, -2));
            top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            if (rec != null) {
                rec.setPadding(Ui.dp(8), 0, 0, Ui.dp(4));
                top.addView(rec, new LinearLayout.LayoutParams(-2, -2));
            }
            body.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
            body.addView(top, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout cols2 = new LinearLayout(this);
            cols2.setOrientation(LinearLayout.HORIZONTAL);
            cols2.setBaselineAligned(false);
            LinearLayout left = Ui.vbox(this);
            left.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
            left.addView(info, Ui.lpTop(-1, -2, 8));
            left.addView(goView, Ui.lpTop(-1, goH, 8));
            cols2.addView(left, new LinearLayout.LayoutParams(Ui.dp(250), -2));
            // the tile rows share the height of the left column
            for (int i = 0; i < grid.getChildCount(); i++) {
                LinearLayout.LayoutParams rp = (LinearLayout.LayoutParams) grid.getChildAt(i).getLayoutParams();
                rp.height = 0;
                rp.weight = 1;
            }
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(0, -1, 1);
            gp.leftMargin = Ui.dp(14);
            cols2.addView(grid, gp);
            body.addView(cols2, Ui.lpTop(-1, -2, 8));
            body.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(16), Ui.dp(12));
            body.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
            body.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));
            body.addView(tabs, Ui.lpTop(-1, -2, 16));
            body.addView(info, Ui.lpTop(-1, -2, 10));
            body.addView(grid, Ui.lpTop(-1, -2, 10));
            body.addView(goView, Ui.lpTop(-1, goH, 12));
            if (rec != null) body.addView(rec);
            body.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
        }
        FrameLayout page = new FrameLayout(this);
        page.setBackground(new HomeBg());
        int screenW = getResources().getDisplayMetrics().widthPixels - insetL - insetR;
        int w = Math.min(screenW, Ui.dp(land ? 800 : 540));
        page.addView(body, new FrameLayout.LayoutParams(w, -1, Gravity.CENTER_HORIZONTAL));
                setScreen(page);
    }

    /** A dark sheet with a title and a close button, used for the small choices on the home screen. */
    private android.app.Dialog sheet(String titleText, View content) {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        LinearLayout box = Ui.vbox(this);
        box.setBackground(Ui.round(Ui.PANEL, Ui.BORDER, 18, 1));
        box.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(16), Ui.dp(12));
        box.addView(Ui.text(this, titleText, 18, Ui.TEXT, true));
        box.addView(content, Ui.lpTop(-1, -2, 10));
        Button close = Ui.secondary(this, "닫기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        box.addView(close, Ui.lpTop(-1, Ui.dp(Ui.H), 12));
        Ui.tidy(box);
        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            int w = Math.min(getResources().getDisplayMetrics().widthPixels - Ui.dp(24), Ui.dp(460));
            d.getWindow().setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
            // 1.3.3: sit low on the screen so the title and version at the top stay visible
            boolean wide = getResources().getDisplayMetrics().widthPixels > getResources().getDisplayMetrics().heightPixels;
            d.getWindow().setGravity(Gravity.BOTTOM | (wide ? Gravity.END : Gravity.CENTER_HORIZONTAL));
            d.getWindow().getAttributes().y = Ui.dp(12);
            if (wide) d.getWindow().getAttributes().x = Ui.dp(16);
        }
        return d;
    }

    /** 투구 연습 · 연습 시작: camera spot, then straight on with the last zone or set the zone first. */
    private void showPitchStart() {
        LinearLayout c = Ui.vbox(this);
        c.addView(Ui.text(this, "카메라 위치", 12, Ui.SUB, true));
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        // 1.3.3: three buttons of the same size in one row; the part in brackets on its own line
        LinearLayout cards = new LinearLayout(this);
        cards.setBaselineAligned(false);
        for (int i = 0; i < 3; i++) {
            final int k = i;
            boolean on = camIndex() == i;
            LinearLayout cc = Ui.vbox(this);
            cc.setGravity(Gravity.CENTER);
            cc.setPadding(Ui.dp(4), Ui.dp(6), Ui.dp(4), Ui.dp(6));
            cc.setBackground(Ui.ripple(Ui.round(on ? Ui.SEL_BG : Ui.BTN, on ? Ui.SEL : Ui.BORDER, 14, 2)));
            TextView name = Ui.text(this, CAM_SHORT[i], 15, on ? Ui.SEL_TEXT : Ui.TEXT, true);
            name.setSingleLine(true);
            name.setGravity(Gravity.CENTER);
            cc.addView(name);
            String paren = CAM_LONG[i].substring(CAM_SHORT[i].length()).trim();
            TextView sub = Ui.text(this, paren, 12, on ? Ui.SEL_TEXT : Ui.SUB, false);
            sub.setSingleLine(true);
            sub.setGravity(Gravity.CENTER);
            cc.addView(sub, Ui.lpTop(-1, -2, 2));
            cc.setClickable(true);
            cc.setContentDescription(CAM_LONG[i] + (on ? ", 선택됨" : ""));
            cc.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (camIndex() != k) {
                        setCam(k);
                        if (k == 2) toast("포수 뒤: 폰은 포수 머리보다 충분히 높게, 단단히 고정해 주세요");
                    }
                    if (holder[0] != null) holder[0].dismiss();
                    if (screen == SCR_START) showStart();
                    showPitchStart();
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Ui.dp(64), 1);
            if (i > 0) p.leftMargin = Ui.dp(8);
            cards.addView(cc, p);
        }
        c.addView(cards, Ui.lpTop(-1, -2, 6));
        // (the safety words for 포수 뒤 are in ⓘ and the options, not here)
        final boolean haveZone = zone != null;
        Button last = Ui.primary(this, haveZone ? "지난 존으로 시작" : "지난 존 없음", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                game.newGame();
                game.save(prefs);
                zoneFrom = SCR_START;
                openCamScreen(SCR_LIVE);
            }
        });
        Button fresh = (haveZone ? Ui.secondary(this, "존 맞추기부터", null) : Ui.primary(this, "존 맞추기부터", null));
        fresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                game.newGame();
                game.save(prefs);
                zoneFrom = SCR_START;
                openCamScreen(SCR_ZONE);
            }
        });
        if (!haveZone) {
            last.setEnabled(false);
            last.setAlpha(0.4f);
        }
        last.setTextSize(15);
        fresh.setTextSize(15);
        for (Button bb : new Button[]{last, fresh}) {
            bb.setSingleLine(false);
            bb.setMaxLines(2);
            bb.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        }
        LinearLayout row = new LinearLayout(this);
        row.addView(last, new LinearLayout.LayoutParams(0, Ui.dp(Ui.H_MAIN), 1));
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, Ui.dp(Ui.H_MAIN), 1);
        fp.leftMargin = Ui.dp(8);
        row.addView(fresh, fp);
        c.addView(row, Ui.lpTop(-1, -2, 12));
        c.addView(Ui.text(this, "고른 위치는 기억해요. 다음부터는 '연습 시작'만 누르면 이 창이 이 위치로 열려요.", 11, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
        holder[0] = sheet("투구 연습", c);
        holder[0].show();
    }

    /** 리모컨 연결: this phone shows the QR, or this phone becomes the remote. */
    private void showRemoteChoice() {
        final boolean bat = homeMode == 1;
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        LinearLayout c = Ui.vbox(this);
        c.addView(Ui.text(this, "두 폰은 같은 와이파이(또는 이 폰의 핫스팟)에 연결해 주세요.", 12, Ui.SUB2, false));
        c.addView(choiceRow("이 폰에 QR 보여주기", bat ? "이 폰이 타격 폰이에요. 다른 폰이 찍어요" : "이 폰이 카메라 폰이에요. 다른 폰이 찍어요", new Runnable() {
            public void run() {
                holder[0].dismiss();
                if (bat) openBatting("qr");
                else showRemoteDialog();
            }
        }), Ui.lpTop(-1, -2, 10));
        c.addView(choiceRow("이 폰을 리모컨으로", "같은 와이파이의 메인 폰을 골라요. 처음 한 번만 메인 폰에서 '허용'", new Runnable() {
            public void run() {
                holder[0].dismiss();
                askViewerAddress(false);
            }
        }), Ui.lpTop(-1, -2, 8));
        holder[0] = sheet("리모컨 연결", c);
        holder[0].show();
    }

    private View choiceRow(String title, String sub, final Runnable r) {
        LinearLayout b = Ui.vbox(this);
        b.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        b.setBackground(Ui.ripple(Ui.round(Ui.BTN, Ui.BORDER, 12, 1)));
        b.setMinimumHeight(Ui.dp(56));
        b.addView(Ui.text(this, title, 15, Ui.TEXT, true));
        b.addView(Ui.text(this, sub, 12, Ui.SUB, false), Ui.lpTop(-1, -2, 2));
        b.setClickable(true);
        b.setContentDescription(title);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
        return b;
    }

    // ---------------------------------------------------------------- 1.2.0: 투구 연습 설정 (one screen, 기본 | 고급)

    private int setTab;
    private boolean settingsFromLive;
    /** 1.4.3: the settings were opened with the 설정 button on the zone screen (they go back there) */
    private boolean settingsFromZone;
    /** Where the zone screen was opened from (back goes there): the home screen or the settings. */
    private int zoneFrom = SCR_START;
    /** -1 no colour picking; 0 ball colour, 1 a colour to ignore (then back to the settings). */
    private int sampleMode = -1;

    private void showSettings(boolean fromLive) {
        if (calStep > 0) calCancel();
        stopAux();
        stopCamera();
        sampleMode = -1;
        settingsFromLive = fromLive;
        if (screen != SCR_SET) Ui.forgetScroll("set"); // 1.4.1: opened anew = from the top; a button press keeps the place
        screen = SCR_SET;
        final boolean land = landscape();
        optRefresh.clear();

        List<View> cells = new ArrayList<View>();
        List<Boolean> wide = new ArrayList<Boolean>();
        if (setTab != 2) VoicePanel.leave();
        if (setTab == 0) {
            cells.add(optCell("카메라 위치", CAM_SHORT, new Opt() {
                public int get() {
                    return camIndex();
                }

                public void set(int i) {
                    setCam(i);
                    refreshOptions();
                }
            }));
            // 1.4.22: only which pitcher picture the zone screen shows behind the catcher
            cells.add(optCell("투수 던지는 손", new String[]{"오른손", "왼손"}, new Opt() {
                public int get() {
                    return prefs.getBoolean("pitch_hand_r", true) ? 0 : 1;
                }

                public void set(int i) {
                    prefs.edit().putBoolean("pitch_hand_r", i == 0).apply();
                    applyPlateGuide();
                    refreshOptions();
                }
            }));
            cells.add(optCell("판정 강도", LEVEL_NAMES, new Opt() {
                public int get() {
                    return level;
                }

                public void set(int i) {
                    setLevel(i);
                }
            }));
            // 1.4.33: the pitch just thrown, slowly, with glowing arms and ball trail (the same setting as batting)
            cells.add(optCell("빛·꼬리", new String[]{"켜기", "끄기"}, new Opt() {
                public int get() {
                    return Glow.on(MainActivity.this) ? 0 : 1;
                }

                public void set(int i) {
                    Glow.set(MainActivity.this, i == 0);
                    if (pitchReplay != null) pitchReplay.armed = i == 0;
                    if (overlay != null) overlay.glowOn = i == 0;
                    refreshOptions();
                }
            }));
            cells.add(optCell("투구 시작", new String[]{"자동", "버튼+4초"}, new Opt() {
                public int get() {
                    return buttonMode ? 1 : 0;
                }

                public void set(int i) {
                    setButtonMode(i == 1);
                    refreshOptions();
                }
            }));
            // 1.4.3: the item says whether a side phone is set up and linked now, and opens the
            // screen with the QR code and number to link one
            final View auxCell = optCell("보조 카메라", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return auxOn ? 1 : 0;
                }

                public void set(int i) {
                    setAuxOn(i == 1);
                }
            }, Ui.cellButton(this, "등록 화면", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showRemoteDialog();
                }
            }));
            Runnable auxLabel = new Runnable() {
                @Override
                public void run() {
                    if (auxCell instanceof LinearLayout && ((LinearLayout) auxCell).getChildAt(0) instanceof TextView)
                        ((TextView) ((LinearLayout) auxCell).getChildAt(0)).setText("보조 카메라 · " + auxStatus());
                }
            };
            optRefresh.add(auxLabel);
            auxLabel.run();
            cells.add(auxCell);
            cells.add(Ui.cell(this, "공 색", Ui.cellButton(this, detector.colorOn ? "다시 잡기 · 잡음" : "잡기 · 아직 안 잡음", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startColorPick(0);
                }
            })));
            Button clr = Ui.cellButton(this, "지우기", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    detector.clearIgnoreColors();
                    saveIgnoreColors();
                    showSettings(settingsFromLive);
                }
            });
            clr.setEnabled(detector.ignoreCount() > 0);
            clr.setAlpha(detector.ignoreCount() > 0 ? 1f : 0.4f);
            cells.add(Ui.cell(this, "무시할 색 (글러브)", Ui.cellButton(this, "추가 · " + detector.ignoreCount() + "/4", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startColorPick(1);
                }
            }), clr));
            cells.add(optCell("판정 외치기", new String[]{"켬", "끔"}, new Opt() {
                public int get() {
                    return callVoice ? 0 : 1;
                }

                public void set(int i) {
                    setCallVoice(i == 0);
                    refreshOptions();
                }
            }));
            Button calB = Ui.cellButton(this, "맞추기", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (zone == null) {
                        Toast.makeText(MainActivity.this, "존을 먼저 맞춰 주세요", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    openCamScreen(SCR_LIVE);
                    ui.postDelayed(new Runnable() {
                        public void run() {
                            startCal();
                        }
                    }, 600);
                }
            });
            cells.add(optCell("미트 높이로 판정", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return calOn ? 1 : 0;
                }

                public void set(int i) {
                    setCalOn(i == 1);
                }
            }, calB));
            // 1.4.0: pitch speed
            cells.add(optCell("속도 표시", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return speedOn ? 1 : 0;
                }

                public void set(int i) {
                    speedOn = i == 1;
                    prefs.edit().putBoolean("speed_on", speedOn).apply();
                    applySpeed();
                    refreshOptions();
                    if (speedOn && !hs120)
                        Toast.makeText(MainActivity.this, "속도는 고급 탭 '카메라 속도'를 120fps로 했을 때만 재요", Toast.LENGTH_LONG).show();
                }
            }));
            final Button distB = Ui.cellButton(this, "", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    editPitchDist();
                }
            });
            distB.setContentDescription("투구 거리 직접 넣기");
            Button measB = Ui.cellButton(this, "거리 재기", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startMeasure();
                }
            });
            Runnable dr = new Runnable() {
                public void run() {
                    distB.setText(fmtDist(pitchDist) + " m");
                }
            };
            optRefresh.add(dr);
            dr.run();
            cells.add(Ui.cell(this, "투구 거리", distB, measB));
        } else {
            cells.add(optCell("입구 띠", new String[]{"켬", "끔"}, new Opt() {
                public int get() {
                    return gateOn ? 0 : 1;
                }

                public void set(int i) {
                    setGateOn(i == 0);
                }
            }));
            cells.add(optCell("지켜보는 범위", new String[]{"존 주변", "화면 전체"}, new Opt() {
                public int get() {
                    return watchAll ? 1 : 0;
                }

                public void set(int i) {
                    setWatchAll(i == 1);
                }
            }));
            cells.add(optCell("판정 위치", new String[]{"잡은 곳", "지날 때"}, new Opt() {
                public int get() {
                    return judgeCross ? 1 : 0;
                }

                public void set(int i) {
                    setJudgeCross(i == 1);
                }
            }));
            Button hsCheck = Ui.secondary(this, "고속 확인", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showHighSpeedCheck();
                }
            });
            hsCheck.setContentDescription("고속 지원 확인");
            // 1.4.1: the cell now has a whole row, so the words fit on one line
            hsCheck.setText("고속 확인");
            hsCheck.setSingleLine(true);
            hsCheck.setTextSize(13);
            hsCheck.setLineSpacing(0, 1f);
            cells.add(optCell("카메라 속도", new String[]{"보통", "120fps"}, new Opt() {
                public int get() {
                    return hs120 ? 1 : 0;
                }

                public void set(int i) {
                    setHighSpeed(i == 1);
                }
            }, hsCheck));
            cells.add(optCell("고속 속도", new String[]{"120fps", "240fps"}, new Opt() {
                public int get() {
                    return hsFps == 240 ? 1 : 0;
                }

                public void set(int i) {
                    setHsFps(i == 1 ? 240 : 120);
                }
            }));
            cells.add(optCell("존 자동 그리기", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return autoZone ? 1 : 0;
                }

                public void set(int i) {
                    setAutoZone(i == 1);
                    refreshOptions();
                }
            }));
            cells.add(optCell("화면 180도", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return flip180 ? 1 : 0;
                }

                public void set(int i) {
                    setFlip(i == 1);
                }
            }));
            cells.add(optCell("감지 확인 모드", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return debugOn ? 1 : 0;
                }

                public void set(int i) {
                    setDebug(i == 1);
                    refreshOptions();
                }
            }));
            cells.add(optCell("점검 문구 보기", new String[]{"끔", "켬"}, new Opt() {
                public int get() {
                    return Ui.diagOn(MainActivity.this) ? 1 : 0;
                }

                public void set(int i) {
                    prefs.edit().putBoolean(Ui.DIAG_PREF, i == 1).apply();
                    infoShown = null;
                    updateChip();
                }
            }));
            // 1.4.0: pitch speed details
            cells.add(optCell("속도 단위", new String[]{"km/h", "mph"}, new Opt() {
                public int get() {
                    return speedUnit;
                }

                public void set(int i) {
                    setSpeedPref("speed_unit", i);
                }
            }));
            cells.add(optCell("속도 시작 기준", new String[]{"공이 처음 보일 때", "투수 팔 동작"}, new Opt() {
                public int get() {
                    return speedStart;
                }

                public void set(int i) {
                    setSpeedPref("speed_start", i);
                }
            }));
            final Button corrV = Ui.cellButton(this, "", null);
            corrV.setClickable(false);
            Button corrM = Ui.cellButton(this, "－", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setSpeedPref("speed_corr", Math.max(-30, speedCorr - 2));
                }
            });
            corrM.setContentDescription("속도 보정 줄이기");
            Button corrP = Ui.cellButton(this, "＋", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setSpeedPref("speed_corr", Math.min(30, speedCorr + 2));
                }
            });
            corrP.setContentDescription("속도 보정 늘리기");
            Runnable cr = new Runnable() {
                public void run() {
                    corrV.setText(speedCorr == 0 ? "보정 없음" : (speedCorr > 0 ? "+" : "") + speedCorr + "%");
                }
            };
            optRefresh.add(cr);
            cr.run();
            cells.add(Ui.cell(this, "속도 보정", corrM, corrV, corrP));
            cells.add(optCell("속도를 못 잴 때", new String[]{"— 표시", "숨기기"}, new Opt() {
                public int get() {
                    return speedNone;
                }

                public void set(int i) {
                    setSpeedPref("speed_none", i);
                }
            }));
            for (int i = 0; i < cells.size(); i++) wide.add(false);
            cells.add(optCell("공 들어오는 쪽", new String[]{"아래", "위", "왼쪽", "오른쪽"}, new Opt() {
                public int get() {
                    return entrySide();
                }

                public void set(int i) {
                    prefs.edit().putInt("entry_" + cam, i).apply();
                    pushZoneToDetector();
                    refreshOptions();
                }
            }));
            wide.add(true);
        }
        while (wide.size() < cells.size()) wide.add(false);

        Button home = Ui.roundIcon(this, Icon.HOME, "홈으로", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VoicePanel.leave();
                showStart();
            }
        });
        Button help = Ui.roundIcon(this, Icon.INFO, "설정 설명", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsHelp();
            }
        });
        TextView t = Ui.text(this, "투구 연습 설정", land ? 18 : 20, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout tabs = Ui.tabs(this, new String[]{"기본", "고급", "음성"}, null, setTab, false, land ? 44 : 46, new Ui.IntPick() {
            public void pick(int i) {
                setTab = i;
                showSettings(settingsFromLive);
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
            gs = VoicePanel.build(this, voice, prefs, land, false);
        } else {
            LinearLayout grid = Ui.grid(this, land ? 4 : 2, cells, wide, land ? 6 : 10);
            ScrollView sv = new ScrollView(this);
            sv.addView(grid, new ScrollView.LayoutParams(-1, -2));
            Ui.fillGrid(sv, grid);
            Ui.keepScroll(sv, "set" + setTab + (land ? "L" : "P"));
            gs = sv;
        }

        ui.removeCallbacks(auxTick);
        ui.postDelayed(auxTick, 2000);
        LinearLayout next = Ui.longButton(this, fromLive ? "저장하고 판정으로" : settingsFromZone ? "저장하고 존 맞추기로" : "다음: 존 맞추기", land, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VoicePanel.leave();
                if (settingsFromLive) {
                    openCamScreen(zone != null ? SCR_LIVE : SCR_ZONE);
                } else if (settingsFromZone) {
                    // 1.4.3: opened with the zone screen's 설정 button: back to the zone, the game kept
                    settingsFromZone = false;
                    openCamScreen(SCR_ZONE);
                } else {
                    game.newGame();
                    game.save(prefs);
                    zoneFrom = SCR_SET;
                    openCamScreen(SCR_ZONE);
                }
            }
        });

        LinearLayout body = Ui.vbox(this);
        body.setPadding(Ui.dp(land ? 12 : 12), Ui.dp(land ? 8 : 12), Ui.dp(12), Ui.dp(land ? 8 : 12));
        body.addView(head);
        if (!land) body.addView(tabs, Ui.lpTop(-1, -2, 10));
        body.addView(gs, Ui.lpTop(-1, 0, land ? 8 : 10));
        ((LinearLayout.LayoutParams) gs.getLayoutParams()).weight = 1;
        body.addView(next, Ui.lpTop(-1, -2, land ? 8 : 10));
        setScreen(body);
    }

    /** One setting with choice buttons (sky blue when chosen), plus any extra buttons after them. */
    private View optCell(String label, String[] names, final Opt o, Button... extra) {
        final Button[] bs = new Button[names.length];
        View[] all = new View[names.length + extra.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            bs[i] = Ui.choice(this, names[i], false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    o.set(k);
                    refreshOptions();
                }
            });
            all[i] = bs[i];
        }
        for (int i = 0; i < extra.length; i++) all[names.length + i] = extra[i];
        Runnable r = new Runnable() {
            @Override
            public void run() {
                int cur = o.get();
                for (int i = 0; i < bs.length; i++) Ui.setChoice(bs[i], i == cur);
            }
        };
        optRefresh.add(r);
        r.run();
        return Ui.cell(this, label, all);
    }

    private void showSettingsHelp() {
        // 1.3.5: each item's name on its own line (highlighted), what it does on the line below
        Ui.helpDialog(this, "설정 설명", null,
                "#기본", "",
                "카메라 위치", "투수 뒤는 투수 뒤 삼각대에서 포수 쪽을, 바닥은 투수와 포수 사이 바닥의 작은 삼각대에서 포수 쪽을 봐요. 존은 자리마다 따로 기억해요.",
                "카메라 위치 '포수 뒤 (머리 위)'", OVER_SAFETY,
                "투수 던지는 손", "존 화면의 자리 그림에서 투수 모습만 바꿔요. 판정에는 아무 영향이 없어요.",
                "그림자 가이드", "존 화면에 사람 그림이 반투명으로 나와요. 존 설정의 '그림자 가이드'에서 켜고 끌 수 있어요. 투수 뒤·바닥은 포수 앞모습, 포수 뒤는 포수 뒷모습(던지는 손 쪽 어깨 너머)과 먼 투수, 옆 보조 카메라는 투수 쪽을 보는 포수 옆모습이에요. 실제 사람이 그림과 비슷하게 겹치면 폰 자리가 맞은 거예요. 오른쪽 '숙임' 막대는 폰이 숙여진 정도이고 초록 칸 안이면 좋아요 (포수 뒤는 5~10° 아래). 판정 계산은 그대로예요.",
                "판정 강도", "엄격은 헛판정이 적고 가끔 놓쳐요. 관대는 반대예요.",
                "투구 시작", "버튼+4초는 리모컨·볼륨 버튼·화면의 투구 시작을 누른 뒤 4초만 공을 봐요.",
                "판정 외치기", "켜면 판정이 나올 때마다 '스트라이크', '볼'을 소리로 말해요. 소리는 음성 탭에서 바꿔요.",
                "보조 카메라", "옆에 세운 다른 폰이 본 공 높이를 판정에 써요. 이름 옆에 등록됨 · 연결됨/끊김이 나오고, 옆 폰에서 이 폰을 고르면 이 폰에 '허용' 창이 떠요. '등록 화면'에서 '연결된 폰'을 누르면 허용한 폰을 보고 연결 해제할 수 있어요.",
                "보조 카메라 판정면 2개", "옆 폰은 홈플레이트 앞끝(주황 띠)과 뒤끝(파란 띠) 두 곳에서 공 높이를 재요. 두 곳 모두 존 높이 안이어야 스트라이크예요. 좌우는 지금처럼 이 폰이 봐요. 30fps에서는 공이 플레이트 위에서 잘 안 찍혀서, 앞뒤로 찍힌 공을 잇는 선으로 두 곳의 높이를 구해요. 두 곳을 다 못 구하면 예전처럼 플레이트 가운데 한 곳으로 판정해요. 옆 폰은 플레이트를 정면 옆에서(직각으로) 봐야 하고, 화면이 수평이어야 해요. 옆 폰이 60fps를 쓸 수 있으면 더 정확해요.",
                "보조 카메라 존 높이", "옆 폰의 존 화면에 타자 자리 그림(타자 가슴이 폰 쪽)이 나와요. 타자가 그 자리에 서면 존 위는 가슴·엉덩이 가운데, 아래는 무릎에 맞춰요. 존을 손으로 맞추면 그대로 두고, '타자 몸으로 존 높이 다시 맞추기'로 다시 켤 수 있어요.",
                "공 색 · 무시할 색", "누르면 카메라 화면이 잠깐 떠요. 화면에서 공이나 글러브를 누르면 돌아와요.",
                "미트 높이", "포수 미트로 잰 높이로 높고 낮음을 판정해요. 맞추기는 판정 화면에서 해요.",
                "속도 표시", "켜면 판정 화면 점수판 옆에 방금 공의 속도가 나와요. 재미로 보는 대략의 값이에요 (보통 ±5km/h쯤 틀려요). 고급 탭 '카메라 속도'가 120fps일 때만 재고, 처리한 장수가 1초에 100장보다 적었던 공은 '—'로 둬요. 판정에는 아무 영향이 없어요.",
                "투구 거리 · 거리 재기", "투수가 공을 놓는 곳부터 홈플레이트 앞까지의 거리예요 (기본 4.5m). 숫자를 눌러 직접 넣거나, '거리 재기'로 폰 카메라(AR)를 써서 바닥의 두 곳을 눌러 잴 수 있어요. AR을 못 쓰는 폰은 줄자로 잰 값을 넣어 주세요.",
                "#고급", "",
                "입구 띠", "켜면 초록 띠에서 나타난 것만 공으로 봐요.",
                "지켜보는 범위", "존 주변(기본) 또는 화면 전체. 화면 전체는 사람이 움직이면 헛판정이 늘 수 있어요.",
                "판정 위치", "잡은 곳(바닥 구도에 맞아요) 또는 네모를 지날 때.",
                "카메라 속도", "120fps는 이 폰이 못 하면 알아서 보통으로 돌아와요. '고속 확인'을 누르면 이 폰이 앱에 열어 주는 빠른 모드와, 고속을 어떤 방법으로 요청했고 무엇이 거절됐는지 보여요.",
                "고속 속도", "카메라 속도가 120fps(고속)일 때 실제로 몇 fps로 받을지예요. 기본은 120fps예요. 240fps는 공을 더 촘촘히 보지만 화면이 어두워지고 폰이 더 뜨거워질 수 있어요. 240이 안 되면 알아서 120으로 받아요.",
                "존 자동 그리기", "포수 얼굴 위치로 존을 먼저 그려요.",
                "화면 180도", "폰을 거꾸로 붙였을 때 켜요.",
                "감지 확인 모드", "공을 어떻게 찾는지 화면에 표시해요. 점검할 때만 켜요. 판정 계산은 같아요.",
                "점검 문구 보기", "기본은 꺼짐이에요. 켜면 카메라 화면 위에 카메라 속도(보통 30fps, 고속 120 등)·폰 온도·연결 상태 한 줄과, 공으로 안 본 까닭('큰 움직임(사람)이라 버림' 등)이 나와요. 꺼도 고속이 안 될 때는 '고속 안 됨'과 다시 시도 버튼은 나와요.",
                "공 들어오는 쪽", "이쪽에서 존까지 날아온 공만 판정해요.",
                "속도 단위", "km/h 또는 mph.",
                "속도 시작 기준", "'공이 처음 보일 때'는 판정이 끝난 뒤 지난 장면을 거꾸로 따라가 공이 손을 떠나 처음 보인 때부터 재요. '투수 팔 동작'은 사람 인식으로 투수 손목이 가장 빨리 움직인 때부터 재요 (투수 몸이 화면에 다 보여야 해요).",
                "속도 보정", "늘 조금 빠르거나 느리게 나오면 2%씩 맞춰요.",
                "속도를 못 잴 때", "'— 표시' 또는 아예 숨기기.",
                "#음성", "",
                "판정 단어 · 효과음", "하나마다 ▶ 듣기, 녹음(최대 5초), 파일 변경, 기본으로가 있어요. 넣은 소리는 이 폰 안에만 저장돼요.",
                "기본 소리 출처", "배트·미트 소리는 Kenney의 Impact Sounds(CC0, 누구나 무료로 쓸 수 있음)예요. 관중 함성은 이 앱에서 직접 만든 소리예요. 모두 내 파일로 바꿀 수 있어요.",
                "거리 재기", "Google ARCore(무료)를 써요. 폰에 'Google Play 서비스(AR)'가 없으면 설치나 업데이트를 물어볼 수 있어요.");
    }

    /** 1.3.5: what fast camera modes this phone gives the app, and how the 120fps request went. */
    private void showHighSpeedCheck() {
        String now = fpsInfo();
        String log = camera == null ? "" : camera.highSpeedLog();
        if (!hs120) log = "카메라 속도가 '보통'이라 고속을 요청하지 않았어요." + (log.length() > 0 ? "\n" + log : "");
        else if (log.length() == 0) log = isCamScreen() ? "아직 결과가 없어요. 몇 초 뒤 다시 눌러 보세요." : "카메라 화면(존 맞추기·판정)을 한 번 연 뒤에 보여요.";
        final String report = CameraController.highSpeedReport(this);
        final String all = "W2-Ballpark " + updater.currentVersion() + " 고속 지원 확인\n\n[지금]\n" + now + "\n\n[고속(" + hsFps + "fps) 요청 결과]\n" + log + "\n\n[이 폰이 앱에 알려 준 카메라 속도]\n" + report;
        android.app.AlertDialog d = Ui.helpBuilder(this, "고속 지원 확인", null,
                "지금", now,
                "고속(" + hsFps + "fps) 요청 결과", log,
                "이 폰이 앱에 알려 준 카메라 속도", report,
                "읽는 법", "'압축기가 받음'은 녹화 통로로 실제 들어온 장 수, '앱이 처리'는 공 찾기가 본 장 수예요. 둘이 비슷하면 잘 되는 거예요. "
                        + "'녹화 통로'는 고속 모드의 모든 장을 영상 압축기를 거쳐 받는 방식이고, '화면 통로'는 화면용 그림을 받는 방식이에요(폰이 화면용은 1/4만 줄 수 있어요). "
                        + "'고속(슬로모션) 모드: 있음'이고 1280×720에 120이 있으면 앱도 120fps를 쓸 수 있어요. "
                        + "'다른 앱에는 안 열어 줌'이면 이 폰은 120fps를 자기 카메라 앱(프로 동영상 등)에서만 쓰게 해 둔 거예요. 그때는 W2-Ballpark에서 바꿀 방법이 없고 보통 모드의 가장 빠른 속도를 써요. "
                        + "이 화면을 캡처해서 보내 주시면 원인을 같이 볼 수 있어요.")
                .setNeutralButton("글자 복사", null)
                .show();
        Button copy = d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
        if (copy != null) {
            copy.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("W2-Ballpark 고속 지원 확인", all));
                    Toast.makeText(MainActivity.this, "복사했어요", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    /** 공 색 잡기 / 무시할 색 추가: the camera picture opens for a moment, a tap on the screen picks it. */
    private void startColorPick(int kind) {
        sampleMode = kind;
        openCamScreen(SCR_ZONE);
    }

    /** After a colour was picked (or the pick was left): back to the settings. */
    private void endColorPick() {
        if (sampleMode < 0) return;
        sampleMode = -1;
        if (screen == SCR_ZONE) showSettings(settingsFromLive);
    }

    private View tidied(View v) {
        Ui.tidy(v);
        return v;
    }

    /** credits for what the app uses (also opened from the batting pitcher setup) */
    static void showCredits(android.app.Activity a) {
        new android.app.AlertDialog.Builder(a)
                .setTitle("만든 사람·자료")
                .setMessage("3D 투수 모델: 3D Baseball Kit by Coyotelikes\n"
                        + "투구 동작: CMU Motion Capture Database (124_01)\n"
                        + "사람 인식 (새 엔진): Google MediaPipe Pose Landmarker\n"
                        + "  Copyright Google LLC, Apache License 2.0\n"
                        + "  https://www.apache.org/licenses/LICENSE-2.0\n"
                        + "사람 인식 (예전 엔진): Google ML Kit 포즈 인식\n\n"
                        + "구장·선수 그림은 앱이 직접 그린 거예요. 실제 구단·선수와는 관계없어요.")
                .setPositiveButton("닫기", null)
                .show();
    }

    /** 1.4.12: tapping the version line looks for an update now and always says what it found. */
    private void checkUpdateNow() {
        onUpdateStatus("업데이트 확인 중...");
        updater.check(true, new Updater.Result() {
            @Override
            public void done(String text, String tag, String url) {
                if (isFinishing()) return;
                onUpdateStatus(text);
                if (tag != null && url != null) {
                    updater.askNow(tag, url);
                    return;
                }
                new android.app.AlertDialog.Builder(MainActivity.this, android.app.AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("업데이트 확인")
                        .setMessage("지금 버전: " + updater.currentVersion() + "\n" + text)
                        .setPositiveButton("닫기", null)
                        .setNeutralButton("앱 정보", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                showCredits(MainActivity.this);
                            }
                        })
                        .show();
            }
        });
    }

    private String versionLine() {
        String v = "버전 " + updater.currentVersion();
        return updateStatus.length() > 0 ? v + " · " + updateStatus : v;
    }

    @Override
    public void onUpdateStatus(String status) {
        updateStatus = status;
        if (versionView != null) versionView.setText(versionLine());
    }

    /** 1.4.2: a whole screen that scrolls and keeps its place when drawn again after a button press */
    private View pageScroll(View body) {
        View v = scroll(body, false);
        if (v instanceof ScrollView) Ui.keepScroll((ScrollView) v, "mpg" + screen + "t" + statsTab + (getResources().getConfiguration().orientation == 2 ? "L" : "P"));
        return v;
    }

    private View scroll(View body, boolean center) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        FrameLayout wrap = new FrameLayout(this);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2);
        p.gravity = center ? Gravity.CENTER_VERTICAL : Gravity.TOP;
        wrap.addView(body, p);
        sv.addView(wrap, new ScrollView.LayoutParams(-1, -1));
        return sv;
    }

    private int pageScreen = -1;

    private void setScreen(View v) {
        if (screen != pageScreen) Ui.forgetScroll("mpg"); // 1.4.2: another screen starts from the top
        pageScreen = screen;
        syncServer();
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        Ui.tidy(v);
        keepAwake();
    }

    // the screen must never go dark while the app is open (0.7.2 test: it did). Set it three ways,
    // every time a screen changes or the app comes back: the window flag, and keep-screen-on on the
    // root view and on the screen shown in it.
    private void keepAwake() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (root != null) {
            root.setKeepScreenOn(true);
            for (int i = 0; i < root.getChildCount(); i++) root.getChildAt(i).setKeepScreenOn(true);
        }
    }

    // ---------------------------------------------------------------- stats screen

    private int statsTab;
    /** 1.4.14: the day shown in 기록 (yyyyMMdd), null = today */
    private String statsDay;

    private static String todayKey() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    private boolean pastDay() {
        return statsDay != null && !statsDay.equals(todayKey());
    }

    private static Date dayDate(String day) {
        try {
            return new SimpleDateFormat("yyyyMMdd", Locale.US).parse(day);
        } catch (Exception e) {
            return new Date();
        }
    }

    /** "M월 d일" of the day shown */
    private String statsDayText() {
        return new SimpleDateFormat("M월 d일", Locale.KOREA).format(pastDay() ? dayDate(statsDay) : new Date());
    }

    /** 1.4.14: days with records (today always first), newest first */
    private List<String> recordDays() {
        List<String> out = new ArrayList<String>();
        String t = todayKey();
        out.add(t);
        for (String d : History.days()) if (d.compareTo(t) < 0) out.add(d);
        return out;
    }

    /** 1.4.14: ◀ day ▶ under the tabs; tapping the day lists every day that has records */
    private View dayPicker() {
        final List<String> days = recordDays();
        final String cur = pastDay() ? statsDay : todayKey();
        int at = Math.max(0, days.indexOf(cur));
        final String older = at + 1 < days.size() ? days.get(at + 1) : null;
        final String newer = at > 0 ? days.get(at - 1) : null;
        Button prev = Ui.secondary(this, "◀ 전날", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (older != null) {
                    statsDay = older;
                    showStats();
                }
            }
        });
        prev.setMinWidth(0);
        prev.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        prev.setEnabled(older != null);
        prev.setAlpha(older != null ? 1f : 0.4f);
        Button next = Ui.secondary(this, "다음 날 ▶", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (newer != null) {
                    statsDay = newer.equals(todayKey()) ? null : newer;
                    showStats();
                }
            }
        });
        next.setMinWidth(0);
        next.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        next.setEnabled(newer != null);
        next.setAlpha(newer != null ? 1f : 0.4f);
        Button pick = Ui.secondary(this, new SimpleDateFormat("M월 d일 (E)", Locale.KOREA).format(dayDate(cur)) + " ▾",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String[] names = new String[days.size()];
                        for (int i = 0; i < days.size(); i++) {
                            names[i] = (i == 0 ? "오늘 · " : "") + new SimpleDateFormat("yyyy년 M월 d일 (E)", Locale.KOREA).format(dayDate(days.get(i)));
                        }
                        new AlertDialog.Builder(MainActivity.this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                                .setTitle("기록을 볼 날")
                                .setItems(names, new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int w) {
                                        statsDay = w == 0 ? null : days.get(w);
                                        showStats();
                                    }
                                })
                                .setNegativeButton("닫기", null)
                                .show();
                    }
                });
        pick.setSingleLine(true);
        pick.setMinWidth(0);
        pick.setPadding(Ui.dp(4), 0, Ui.dp(4), 0); // 1.4.15: the whole date fits on a narrow phone
        pick.setTextColor(pastDay() ? Ui.YELLOW : Ui.TEXT);
        LinearLayout row = new LinearLayout(this);
        row.addView(prev, new LinearLayout.LayoutParams(0, Ui.dp(44), 1));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, Ui.dp(44), 1.4f);
        mp.leftMargin = Ui.dp(8);
        row.addView(pick, mp);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, Ui.dp(44), 1);
        np.leftMargin = Ui.dp(8);
        row.addView(next, np);
        return row;
    }

    /** 오늘 기록 top: home button, title and the 투구 | 타격 tabs. */
    private View statsHead(boolean land, String sub) {
        LinearLayout box = Ui.vbox(this);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.roundIcon(this, Icon.HOME, "홈으로", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStart();
            }
        }), new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48)));
        TextView t = Ui.text(this, pastDay() ? "지난 기록" : "오늘 기록", 20, Ui.TEXT, true);
        t.setSingleLine(true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(land ? -2 : 0, -2, land ? 0 : 1);
        tp.leftMargin = Ui.dp(10);
        header.addView(t, tp);
        LinearLayout tabs = Ui.tabs(this, new String[]{"투구", "TV 타격", "스윙"}, null, statsTab, false, 44, new Ui.IntPick() {
            public void pick(int i) {
                statsTab = i;
                showStats();
            }
        });
        if (land) {
            header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            header.addView(tabs, new LinearLayout.LayoutParams(Ui.dp(300), -2));
        }
        box.addView(header);
        if (!land) box.addView(tabs, Ui.lpTop(-1, -2, 8));
        box.addView(dayPicker(), Ui.lpTop(-1, -2, 8));
        if (sub != null) box.addView(Ui.text(this, sub, 12, Ui.SUB2, false), Ui.lpTop(-1, -2, 8));
        return box;
    }

    private void showStats() {
        stopCamera();
        screen = SCR_STATS;
        boolean land = landscape();
        if (statsTab == 1) {
            showBatStats(land);
            return;
        }
        if (statsTab == 2) {
            showSwingStats(land);
            return;
        }

        // 1.4.14: an earlier day is read from its own file and only shown (no delete, no 이어서 던지기)
        final boolean past = pastDay();
        final Game game = past ? Game.parse(statsDay, History.read("pitch", statsDay)) : this.game;
        int total = 0, strikes = 0, k = 0, bb = 0;
        int games = game.gameCount();
        int played = 0;
        Game.Tally curT = null;
        // 1.3.3: one line per game, each with its own 지우기
        LinearLayout gameRows = Ui.vbox(this);
        for (int g = 1; g <= games; g++) {
            List<Game.Pitch> ps = game.ofGame(g);
            if (ps.isEmpty()) continue;
            Game.Tally t = Game.tally(ps);
            played++;
            total += t.total;
            strikes += t.strikes;
            k += t.k;
            bb += t.bb;
            SpannableStringBuilder results = new SpannableStringBuilder();
            appendChip(results, g + "경기 · 공 " + t.total + "개", Ui.SUB2);
            for (String e : t.events) appendChip(results, e, "삼진".equals(e) ? Ui.RED : Ui.GREEN);
            if (t.total > t.curStart) appendChip(results, "진행 중 " + t.b + "볼 " + t.s + "스트", Ui.SUB);
            if (g == game.gameNo && !past) curT = t;
            final int gg = g;
            gameRows.addView(recordRow(results, past ? null : () -> confirmDelete(gg + "경기 기록을 지울까요?",
                    gg + "경기에 던진 공 " + t.total + "개가 지워지고 되돌릴 수 없어요.", () -> {
                        game.removeGame(gg);
                        game.save(prefs);
                        showStats();
                    })), Ui.lpTop(-1, -2, 6));
        }

        String sub = statsDayText();
        if (games > 0) sub += " · " + Math.max(1, played) + "경기";
        if (curT != null) sub += " · 지금 " + curT.inning + "회";
        View header = statsHead(land, sub);

        String ratio = total > 0 ? Math.round(strikes * 100f / total) + "%" : "-";
        LinearLayout cards = Ui.vbox(this);
        // 1.3.0: the four numbers in one row (two rows of two made the page longer than the screen)
        cards.addView(Ui.row(this, 8, statCard("던진 공", String.valueOf(total), Ui.TEXT),
                statCard("스트 비율", ratio, Ui.YELLOW), statCard("삼진", String.valueOf(k), Ui.RED),
                statCard("볼넷", String.valueOf(bb), Ui.GREEN)));
        // 1.4.0: rough speeds of today's pitches
        float[] spd = speedStats(game.all);
        if (spd != null) {
            cards.addView(Ui.text(this, "속도 (대략)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
            cards.addView(Ui.row(this, 8, statCard("평균", speedText(spd[1], true), Ui.YELLOW),
                    statCard("최고", speedText(spd[2], true), Ui.YELLOW),
                    statCard("잰 공", (int) spd[0] + "개", Ui.TEXT)), Ui.lpTop(-1, -2, 6));
            SpannableStringBuilder per = new SpannableStringBuilder();
            for (int g = 1; g <= games; g++) {
                List<Game.Pitch> ps = game.ofGame(g);
                boolean any = false;
                for (Game.Pitch p : ps) if (!Float.isNaN(p.kmh)) any = true;
                if (!any) continue;
                if (per.length() > 0) per.append("\n");
                int st = per.length();
                per.append(g + "경기  ");
                per.setSpan(new ForegroundColorSpan(Ui.SUB), st, per.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int i = 0;
                for (Game.Pitch p : ps) {
                    i++;
                    if (Float.isNaN(p.nx)) continue;
                    per.append(i + "구 " + (Float.isNaN(p.kmh) ? "—" : speedText(p.kmh, false)) + "  ");
                }
            }
            TextView pt = Ui.text(this, "", 12, Ui.SUB2, false);
            pt.setText(per);
            cards.addView(pt, Ui.lpTop(-1, -2, 6));
        }
        cards.addView(Ui.text(this, "타석 결과", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        if (gameRows.getChildCount() == 0) {
            cards.addView(Ui.text(this, past ? "이날은 던진 공 기록이 없어요" : "아직 던진 공이 없어요", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 6));
        } else {
            cards.addView(gameRows, Ui.lpTop(-1, -2, 0));
        }

        LinearLayout chartBox = Ui.vbox(this);
        chartBox.setPadding(Ui.dp(12), Ui.dp(12), Ui.dp(12), Ui.dp(12));
        chartBox.setBackground(Ui.round(Ui.PANEL, 0, 14, 0));
        chartBox.addView(Ui.text(this, "공이 들어간 위치", 13, Ui.TEXT, true));
        BoardViews.ChartView chart = new BoardViews.ChartView(this);
        chart.set(game.all);
        chartBox.addView(chart, Ui.lpTop(-1, -2, 6));
        SpannableStringBuilder legend = new SpannableStringBuilder();
        appendChip(legend, "● 스트라이크 " + strikes, Ui.YELLOW);
        appendChip(legend, "○ 볼 " + (total - strikes), Ui.GREEN);
        chartBox.addView(Ui.text(this, "", 12, Ui.SUB2, false), Ui.lpTop(-1, -2, 4));
        ((TextView) chartBox.getChildAt(2)).setText(legend);
        TextView note = Ui.text(this, "직접 넣은 공은 위치 없이 숫자에만 들어가요", 11, Ui.SUB, false);
        chartBox.addView(note, Ui.lpTop(-1, -2, 2));

        Button cont = Ui.primary(this, "이어서 던지기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCamScreen(zone != null ? SCR_LIVE : SCR_ZONE);
            }
        });
        Button newG = Ui.secondary(this, "새 경기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                game.newGame();
                game.save(prefs);
                openCamScreen(zone != null ? SCR_LIVE : SCR_ZONE);
            }
        });
        LinearLayout buttons = new LinearLayout(this);
        buttons.addView(cont, new LinearLayout.LayoutParams(0, Ui.dp(Ui.H), 1));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, Ui.dp(Ui.H), 1);
        bp.leftMargin = Ui.dp(10);
        buttons.addView(newG, bp);

        Button clear = Ui.outline(this, "오늘 투구 기록 모두 지우기", Ui.RED, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClear();
            }
        });
        clear.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
        if (past) {
            buttons.setVisibility(View.GONE);
            clear.setVisibility(View.GONE);
        }

        LinearLayout body = Ui.vbox(this);
        body.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        body.addView(header);
        if (land) {
            // 1.3.0: lying down, the buttons go under the numbers (left) so the page fits the screen
            cards.addView(buttons, Ui.lpTop(-1, -2, 14));
            cards.addView(clear, Ui.lpTop(-1, Ui.dp(44), 10));
            LinearLayout mid = new LinearLayout(this);
            mid.addView(cards, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.dp(300), -2);
            cp.leftMargin = Ui.dp(16);
            mid.addView(chartBox, cp);
            body.addView(mid, Ui.lpTop(-1, -2, 12));
        } else {
            body.addView(cards, Ui.lpTop(-1, -2, 12));
            body.addView(chartBox, Ui.lpTop(-1, -2, 12));
            body.addView(buttons, Ui.lpTop(-1, -2, 12));
            body.addView(clear, Ui.lpTop(-1, Ui.dp(44), 10));
        }
        setScreen(pageScroll(body));
    }

    /** 1.3.3: one record line with its own 지우기 button on the right */
    private View recordRow(CharSequence text, final Runnable onDelete) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(Ui.round(Ui.PANEL, 0, 12, 0));
        r.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        TextView t = Ui.text(this, "", 13, Ui.TEXT, false);
        t.setText(text);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (onDelete == null) {
            r.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8));
            return r; // 1.4.14: earlier days are only shown
        }
        Button d = Ui.secondary(this, "지우기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onDelete.run();
            }
        });
        d.setTextSize(12);
        d.setTextColor(Ui.RED);
        d.setMinWidth(0);
        d.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(40));
        dp.leftMargin = Ui.dp(8);
        r.addView(d, dp);
        return r;
    }

    private void confirmDelete(String title, String msg, final Runnable yes) {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("지우기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        yes.run();
                    }
                })
                .setNegativeButton("그만두기", null)
                .show();
    }

    /** 1.3.3: today's TV batting sessions (kept when a session ends with its summary) */
    private void showBatStats(boolean land) {
        final boolean past = pastDay();
        final List<BatLog.Session> list = past ? BatLog.parse(History.read("bat", statsDay)) : BatLog.load(prefs);
        LinearLayout body = Ui.vbox(this);
        body.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        String sub = statsDayText() + " · TV 타격 연습 " + list.size() + "번";
        body.addView(statsHead(land, sub));
        int thrown = 0, hits = 0, early = 0, late = 0, miss = 0;
        for (BatLog.Session x : list) {
            thrown += x.thrown;
            hits += x.hits;
            early += x.early;
            late += x.late;
            miss += x.misses;
        }
        body.addView(Ui.row(this, 8, statCard("본 공", String.valueOf(thrown), Ui.TEXT), statCard("정타", String.valueOf(hits), Ui.GREEN),
                statCard("빠름·늦음", early + "·" + late, Ui.YELLOW), statCard("헛스윙", String.valueOf(miss), Ui.RED)), Ui.lpTop(-1, -2, 12));
        body.addView(Ui.text(this, "연습별 기록", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        if (list.isEmpty()) {
            body.addView(Ui.text(this, past ? "이날은 TV 타격 기록이 없어요." : "오늘은 아직 TV 타격 기록이 없어요. 연습을 끝내고 정리 화면이 나오면 여기에 모여요.", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 6));
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            final BatLog.Session x = list.get(i);
            final int idx = i;
            String when = new SimpleDateFormat("a h:mm", Locale.KOREA).format(new Date(x.when));
            String line = (i + 1) + "번째 · " + when + " · 공 " + x.thrown + "개\n정타 " + x.hits + " · 빠름 " + x.early + " · 늦음 " + x.late
                    + " · 헛스윙 " + x.misses + (x.mode == 1 ? "\n" + x.pas + "타석 · 안타 " + x.abHits + " · 볼넷 " + x.walks + " · 삼진 " + x.ks : "");
            body.addView(recordRow(line, past ? null : () -> confirmDelete((idx + 1) + "번째 타격 기록을 지울까요?", when + "에 한 연습 기록이 지워지고 되돌릴 수 없어요.", () -> {
                List<BatLog.Session> l = BatLog.load(prefs);
                if (idx < l.size()) l.remove(idx);
                BatLog.save(prefs, l);
                showStats();
            })), Ui.lpTop(-1, -2, 6));
        }
        body.addView(Ui.primary(this, "TV 타격 연습 열기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBatting("setup");
            }
        }), Ui.lpTop(-1, Ui.dp(Ui.H), 16));
        if (!list.isEmpty() && !past) {
            body.addView(Ui.outline(this, "오늘 타격 기록 모두 지우기", Ui.RED, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDelete("오늘 타격 기록을 지울까요?", "오늘 TV 타격 연습 기록 " + list.size() + "개가 모두 지워지고 되돌릴 수 없어요.", () -> {
                        BatLog.save(prefs, new ArrayList<BatLog.Session>());
                        showStats();
                    });
                }
            }), Ui.lpTop(-1, Ui.dp(44), 10));
        }
        setScreen(pageScroll(body));
    }

    private File swingToday() {
        return swingFile(todayKey());
    }

    private File swingFile(String day) {
        return new File(new File(getFilesDir(), "swing"), "day-" + day + ".txt");
    }

    private List<String> swingLines() {
        return swingLines(todayKey());
    }

    private List<String> swingLines(String day) {
        List<String> out = new ArrayList<String>();
        File f = swingFile(day);
        if (!f.exists()) return out;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) if (l.length() > 0) out.add(l);
        } catch (Exception ignored) {
        }
        return out;
    }

    private void writeSwingLines(List<String> lines) {
        File f = swingToday();
        if (lines.isEmpty()) {
            f.delete();
            return;
        }
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        try (java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(f), "UTF-8")) {
            for (String l : lines) w.write(l + "\n");
        } catch (Exception ignored) {
        }
    }

    /** 1.3.3: today's swings from swing practice (body points only, this phone only) */
    private void showSwingStats(boolean land) {
        final boolean past = pastDay();
        final List<String> lines = past ? swingLines(statsDay) : swingLines();
        LinearLayout body = Ui.vbox(this);
        body.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        String sub = statsDayText() + " · 스윙 " + lines.size() + "번";
        body.addView(statsHead(land, sub));
        int okHead = 0, okHip = 0, okPath = 0, n = 0;
        List<String[]> rows = new ArrayList<String[]>();
        for (String l : lines) {
            SwingMath.Swing s = SwingMath.fromLine(l);
            if (s == null) {
                rows.add(null);
                continue;
            }
            SwingMath.Result m = SwingMath.measure(s);
            String[] h = SwingActivity.gradeHead(m), hp = SwingActivity.gradeHip(m), pa = SwingActivity.gradePath(m);
            n++;
            if ("ok".equals(h[0])) okHead++;
            if ("ok".equals(hp[0])) okHip++;
            if ("ok".equals(pa[0])) okPath++;
            rows.add(new String[]{new SimpleDateFormat("a h:mm", Locale.KOREA).format(new Date(s.when)),
                    "머리 " + h[1] + " · 엉덩이 " + hp[1] + " · 배트 " + pa[1].split(" · ")[0]});
        }
        body.addView(Ui.row(this, 8, statCard("스윙", String.valueOf(n), Ui.TEXT), statCard("머리 좋음", String.valueOf(okHead), Ui.GREEN),
                statCard("엉덩이 먼저", String.valueOf(okHip), Ui.GREEN), statCard("평평하게", String.valueOf(okPath), Ui.YELLOW)), Ui.lpTop(-1, -2, 12));
        body.addView(Ui.text(this, "스윙별 기록 (느린 다시보기는 스윙 연습 > 오늘 스윙 보기)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        if (lines.isEmpty()) {
            body.addView(Ui.text(this, past ? "이날은 스윙 연습 기록이 없어요." : "오늘은 아직 스윙 연습 기록이 없어요.", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 6));
        }
        for (int i = rows.size() - 1; i >= 0; i--) {
            String[] r = rows.get(i);
            if (r == null) continue;
            final int idx = i;
            body.addView(recordRow((i + 1) + "번째 스윙 · " + r[0] + "\n" + r[1], past ? null : () -> confirmDelete((idx + 1) + "번째 스윙을 지울까요?",
                    "이 스윙 기록(뼈대)이 지워지고 되돌릴 수 없어요. 최고 스윙으로 따로 저장한 것은 남아요.", () -> {
                        List<String> l = swingLines();
                        if (idx < l.size()) l.remove(idx);
                        writeSwingLines(l);
                        showStats();
                    })), Ui.lpTop(-1, -2, 6));
        }
        body.addView(Ui.primary(this, "스윙 연습 열기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SwingActivity.class));
            }
        }), Ui.lpTop(-1, Ui.dp(Ui.H), 16));
        if (!lines.isEmpty() && !past) {
            body.addView(Ui.outline(this, "오늘 스윙 기록 모두 지우기", Ui.RED, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDelete("오늘 스윙 기록을 지울까요?", "오늘 스윙 " + lines.size() + "개가 모두 지워지고 되돌릴 수 없어요. 최고 스윙과 기준 영상은 남아요.", () -> {
                        writeSwingLines(new ArrayList<String>());
                        showStats();
                    });
                }
            }), Ui.lpTop(-1, Ui.dp(44), 10));
        }
        setScreen(pageScroll(body));
    }

    private void confirmClear() {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("오늘 기록을 지울까요?")
                .setMessage("오늘 던진 공 기록이 모두 지워지고 되돌릴 수 없어요. 타격·스윙 기록은 그대로예요.")
                .setPositiveButton("지우기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        game.clearToday();
                        game.save(prefs);
                        showStats();
                    }
                })
                .setNegativeButton("그만두기", null)
                .show();
    }

    private static void appendChip(SpannableStringBuilder sb, String s, int color) {
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append("   ");
        int st = sb.length();
        sb.append(s);
        sb.setSpan(new ForegroundColorSpan(color), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private View statCard(String label, String value, int color) {
        LinearLayout c = Ui.vbox(this);
        c.setPadding(Ui.dp(10), Ui.dp(10), Ui.dp(8), Ui.dp(10));
        c.setBackground(Ui.round(Ui.PANEL, 0, 14, 0));
        TextView lt = Ui.text(this, label, 12, Ui.SUB, false);
        lt.setSingleLine(true);
        c.addView(lt);
        TextView v = Ui.text(this, value, 24, color, true);
        v.setSingleLine(true);
        v.setIncludeFontPadding(false);
        c.addView(v, Ui.lpTop(-2, -2, 4));
        return c;
    }

    // ---------------------------------------------------------------- camera screens

    private void openCamScreen(int mode) {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingCamScreen = mode;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        if (camScreen == null) buildCamScreen();
        boolean wasCam = isCamScreen();
        closeViewer();
        if (calStep > 0 && mode != screen) calCancel();
        if (mode == SCR_LIVE) liveFromZone = screen == SCR_ZONE;
        if (mode != SCR_ZONE) sampleMode = -1;
        screen = mode;
        movedPanel.setVisibility(View.GONE);
        detector.guardOn = mode == SCR_LIVE;
        if (mode == SCR_LIVE) detector.restartGuard();
        if (!wasCam || camScreen.getParent() == null) {
            root.removeAllViews();
            root.addView(camScreen, new FrameLayout.LayoutParams(-1, -1));
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (overlay.sampling) setSampling(false);
        layoutCamScreen();
        startCamera();
        // 1.2.0: picking a colour from the settings: the screen waits for a tap on the ball or glove
        if (mode == SCR_ZONE && sampleMode >= 0) setSampling(true, sampleMode == 1);
        ui.removeCallbacks(autoZoneRun);
        if (mode == SCR_ZONE && autoZone && sampleMode < 0) ui.postDelayed(autoZoneRun, 1500);
        // 1.4.32: the side camera's zone height from the batter's body
        ui.removeCallbacks(auxBodyRun);
        if (mode == SCR_ZONE && auxMode && sampleMode < 0) ui.postDelayed(auxBodyRun, 1500);
        if (mode == SCR_LIVE) remindGloveHeight();
        if (mode == SCR_LIVE) playBall();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEASURE) {
            if (resultCode == RESULT_OK && data != null) {
                float m = data.getFloatExtra(MeasureActivity.EXTRA_METERS, Float.NaN);
                if (!Float.isNaN(m)) {
                    setPitchDist(m);
                    Toast.makeText(this, "투구 거리를 " + fmtDist(pitchDist) + "m로 맞췄어요", Toast.LENGTH_LONG).show();
                }
            }
            return;
        }
        VoicePanel.onResult(this, requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (VoicePanel.onPermission(this, requestCode, results)) return;
        if (requestCode != REQ_CAMERA) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && pendingCamScreen >= 0) {
            int m = pendingCamScreen;
            pendingCamScreen = -1;
            openCamScreen(m);
        } else {
            pendingCamScreen = -1;
            Toast.makeText(this, "카메라를 허용해야 공을 볼 수 있어요", Toast.LENGTH_LONG).show();
        }
    }

    /** Judging was opened from the zone screen (back goes there). */
    private boolean liveFromZone;
    private Button homeBtn, zoneSetPill;
    private LinearLayout zoneBottom;
    private View zoneSpacer;
    private Button zoomIn, zoomOut;

    private void goHomeFromCam() {
        if (screen == SCR_ZONE && zone != null && !auxMode && sampleMode < 0) {
            saveZone();
            saveZoom();
            Toast.makeText(this, "지금 설정은 그대로 기억해요", Toast.LENGTH_SHORT).show();
        }
        zonePanelOpen = false;
        showStart();
    }

    private void pickCamOnZone() {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("카메라 위치")
                .setSingleChoiceItems(CAM_LONG, camIndex(), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        if (which == camIndex()) return;
                        stopCamera();
                        setCam(which);
                        openCamScreen(SCR_ZONE);
                    }
                })
                .setNegativeButton("닫기", null)
                .show();
    }

    private void buildCamScreen() {
        camScreen = new LinearLayout(this);
        camScreen.setBackgroundColor(Ui.BG);

        camFrame = new FrameLayout(this);
        camFrame.setBackgroundColor(Ui.CAM_BG);
        texture = new TextureView(this);
        camFrame.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        freezeView = new ImageView(this);
        freezeView.setScaleType(ImageView.ScaleType.FIT_XY);
        freezeView.setVisibility(View.GONE);
        camFrame.addView(freezeView, new FrameLayout.LayoutParams(-1, -1));
        overlay = new OverlayView(this, this);
        overlay.glowOn = Glow.on(this);
        camFrame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        overlay.debugOn = debugOn;


        // top bar: state on the left, buttons in one row on the right
        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xB30E1116);
        topBar.setPadding(Ui.dp(8), Ui.dp(6), Ui.dp(8), Ui.dp(6));
        homeBtn = Ui.roundIcon(this, Icon.HOME, "홈으로", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goHomeFromCam();
            }
        });
        LinearLayout.LayoutParams hbp = new LinearLayout.LayoutParams(Ui.dp(48), Ui.dp(48));
        hbp.rightMargin = Ui.dp(8);
        topBar.addView(homeBtn, hbp);
        chip = Ui.text(this, "", 13, Ui.TEXT, false);
        // 1.3.8: the state on the first line, the camera speed on its own smaller line(s) under it
        // 1.3.9: two lines at most and a fixed height, so a new number never makes the screen lay out again
        chip.setMaxLines(2);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setLineSpacing(0, 0.95f);
        chip.setMinHeight(Ui.dp(48));
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (screen == SCR_ZONE && !auxMode && sampleMode < 0) pickCamOnZone();
            }
        });
        topBar.addView(chip, new LinearLayout.LayoutParams(0, Ui.dp(48), 1));
        startBtn = Ui.primary(this, "투구 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                armPitch();
            }
        });
        startBtn.setTextSize(13);
        startBtn.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        pauseBtn = pill("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                paused = !paused;
                detector.paused = paused;
                updateTopButtons();
                updateChip();
            }
        });
        voiceBtn = pill("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                voiceOn = !voiceOn;
                prefs.edit().putBoolean("voice", voiceOn).apply();
                updateTopButtons();
            }
        });
        castBtn = pill("TV", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCast();
            }
        });
        qrPill = pill("QR", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRemoteDialog();
            }
        });
        qrPill.setContentDescription("다른 폰 연결 QR 보여주기");
        menuBtn = pill("메뉴", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLiveMenu(v);
            }
        });
        setPill = pill("존 도구", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zonePanelOpen = !zonePanelOpen;
                layoutCamScreen();
            }
        });
        setPill.setContentDescription("존 도구 열기·닫기");
        // 1.4.3: the settings from the zone screen, as on the batting zone screen
        zoneSetPill = pill("설정", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (zone != null) {
                    saveZone();
                    saveZoom();
                }
                zonePanelOpen = false;
                settingsFromZone = true;
                showSettings(false);
            }
        });
        zoneSetPill.setContentDescription("투구 연습 설정 열기");
        // 1.3.2: 플레이트 보이기 in the top row of the zone screen, as on the batting screens
        platePill = pill("플레이트", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPlateShow(!prefs.getBoolean("plate_show", true));
            }
        });
        stylePlatePill();
        rotBtn = pill("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setOrient((orientMode + 1) % 3);
            }
        });
        Button[] bs = {startBtn, pauseBtn, voiceBtn, castBtn, qrPill, rotBtn, platePill, setPill, zoneSetPill, menuBtn};
        // 1.2.0: TV, QR and the screen turn live on the home screen and in the menu now
        castBtn.setVisibility(View.GONE);
        qrPill.setVisibility(View.GONE);
        rotBtn.setVisibility(View.GONE);
        for (Button b : bs) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(Ui.H));
            lp.leftMargin = Ui.dp(6);
            topBar.addView(b, lp);
        }
        camFrame.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        // 1.4.3: the camera speed and links on one short line at the top edge of the picture
        // (before, a second line in the state box, which was cut); when the fast mode fell back to
        // normal, the reason stays here with a button to try the fast mode again
        infoRow = new LinearLayout(this);
        // the line on top, the button under it (side by side the button was squeezed)
        infoRow.setOrientation(LinearLayout.VERTICAL);
        infoRow.setGravity(Gravity.START);
        infoLine = Ui.text(this, "", 11, Ui.SUB2, false);
        infoLine.setSingleLine(true);
        infoLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoLine.setBackground(Ui.round(0x990E1116, 0, 6, 0));
        infoLine.setPadding(Ui.dp(6), Ui.dp(2), Ui.dp(6), Ui.dp(2));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-2, -2);
        ilp.weight = 0;
        infoRow.addView(infoLine, ilp);
        hsRetryBtn = pill("고속 다시 시도", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                retryHighSpeed();
            }
        });
        hsRetryBtn.setTextSize(12);
        hsRetryBtn.setTextColor(Ui.YELLOW);
        hsRetryBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, Ui.dp(40));
        rlp.topMargin = Ui.dp(4);
        infoRow.addView(hsRetryBtn, rlp);
        FrameLayout.LayoutParams irp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        irp.leftMargin = Ui.dp(6);
        irp.rightMargin = Ui.dp(6);
        camFrame.addView(infoRow, irp);
        Ui.fitRow(topBar);
        Ui.fitLine(chip);

        // zone screen: one short hint line, zoom buttons and the main button over the picture
        zoneHint = Ui.text(this, "두 손가락으로 확대 · 사각형을 끌어 홈플레이트 위로 · 노란 점으로 크기", 11, Ui.SUB2, false);
        zoneHint.setBackground(Ui.round(0xB30E1116, 0, 8, 0));
        zoneHint.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
        zoneHint.setMaxLines(4);


        // 0.8.5: how to place the phone (level and height), on the zone screen
        guideText = Ui.text(this, "", 12, Ui.TEXT, true);
        guideText.setBackground(Ui.round(0xB30E1116, 0, 8, 0));
        guideText.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
        guideText.setMaxLines(3);
        guideText.setVisibility(View.GONE);

        // 1.3.1: one row "− | 2.0배 | +" above one long 연습 시작 button
        zoomCol = new LinearLayout(this);
        zoomCol.setOrientation(LinearLayout.HORIZONTAL);
        zoomCol.setGravity(Gravity.CENTER);
        Button zin = pill("+", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomStep(1.25f);
            }
        });
        zin.setTextSize(22);
        zin.setContentDescription("화면 확대");
        Button zout = pill("−", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomStep(1f / 1.25f);
            }
        });
        zout.setTextSize(22);
        zout.setContentDescription("화면 축소");
        zoomText = Ui.text(this, "", 14, Ui.TEXT, true);
        zoomText.setGravity(Gravity.CENTER);
        zoomText.setBackground(Ui.round(0xB30E1116, 0, 8, 0));
        zoomText.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        zoomText.setMinWidth(Ui.dp(64));
        zoomOut = zout;
        zoomIn = zin;
        zoomCol.addView(zout, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(48)));
        LinearLayout.LayoutParams ztp = new LinearLayout.LayoutParams(-2, -2);
        ztp.leftMargin = ztp.rightMargin = Ui.dp(8);
        zoomCol.addView(zoomText, ztp);
        zoomCol.addView(zin, new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(48)));

        zoneDone = Ui.primary(this, "연습 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sampleMode >= 0) {
                    setSampling(false);
                    endColorPick();
                    return;
                }
                if (zone == null) {
                    Toast.makeText(MainActivity.this, "카메라 화면이 뜬 뒤에 눌러 주세요", Toast.LENGTH_SHORT).show();
                    return;
                }
                saveZone();
                saveZoom();
                zonePanelOpen = false;
                openCamScreen(SCR_LIVE);
            }
        });
        zoneDone.setTextSize(17);
        // 1.3.1: the hint, the phone-height line, the zoom row and 연습 시작 sit together in one block
        // beside the picture (a strip on the right lying down, a band at the bottom standing up),
        // and the picture is made smaller so nothing covers the zone or the plate drawing
        zoneBottom = Ui.vbox(this);
        zoneBottom.setBackground(Ui.round(0xE6151A22, Ui.LINE, 16, 1));
        zoneBottom.setPadding(Ui.dp(10), Ui.dp(10), Ui.dp(10), Ui.dp(10));
        zoneBottom.setClickable(true);
        zoneBottom.addView(zoneHint, new LinearLayout.LayoutParams(-1, -2));
        zoneBottom.addView(guideText, Ui.lpTop(-1, -2, 6));
        zoneSpacer = new View(this);
        zoneBottom.addView(zoneSpacer, new LinearLayout.LayoutParams(-1, 0, 1));
        zoneBottom.addView(zoomCol, Ui.lpTop(-1, -2, 8));
        zoneBottom.addView(zoneDone, Ui.lpTop(-1, Ui.dp(Ui.H_MAIN), 8));
        camFrame.addView(zoneBottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        zoneBottom.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l != or - ol || b - t != ob - ot) {
                    v.post(new Runnable() {
                        @Override
                        public void run() {
                            fitPictureBesideBoard();
                        }
                    });
                }
            }
        });

        callView = new TextView(this);
        callView.setGravity(Gravity.CENTER);
        callView.setPadding(Ui.dp(26), Ui.dp(10), Ui.dp(26), Ui.dp(12));
        callView.setVisibility(View.GONE);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        clp.topMargin = Ui.dp(72);
        camFrame.addView(callView, clp);

        movedPanel = Ui.vbox(this);
        movedPanel.setBackground(Ui.round(0xF21E1414, Ui.RED, 16, 2));
        movedPanel.setPadding(Ui.dp(20), Ui.dp(16), Ui.dp(20), Ui.dp(16));
        movedPanel.setClickable(true);
        movedPanel.addView(Ui.text(this, "카메라가 움직였어요", 22, Ui.RED, true));
        movedSub = Ui.text(this, "", 14, Ui.SUB2, false);
        movedPanel.addView(movedSub, Ui.lpTop(-1, -2, 6));
        Button again = Ui.primary(this, "존 다시 맞추기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCamScreen(SCR_ZONE);
            }
        });
        Button keep = Ui.secondary(this, "그대로 계속", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resumeAfterMove();
            }
        });
        keep.setContentDescription("폰이 제자리에 있으면 그대로 계속하기");
        movedPanel.addView(Ui.row(this, 8, again, keep), Ui.lpTop(-1, Ui.dp(48), 14));
        movedPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(Ui.dp(340), -2, Gravity.CENTER);
        camFrame.addView(movedPanel, mlp);

        // 0.8.5: glove height check, step by step
        calPanel = Ui.vbox(this);
        calPanel.setBackground(Ui.round(0xF2151A22, Ui.YELLOW, 14, 2));
        calPanel.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(12));
        calPanel.setClickable(true);
        calTitle = Ui.text(this, "", 15, Ui.YELLOW, true);
        calTitle.setSingleLine(true);
        calPanel.addView(calTitle);
        calText = Ui.text(this, "", 13, Ui.TEXT, false);
        calText.setMaxLines(4);
        calPanel.addView(calText, Ui.lpTop(-1, -2, 4));
        calBtns = new LinearLayout(this);
        calBtns.setOrientation(LinearLayout.HORIZONTAL);
        calPanel.addView(calBtns, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        calPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams cpl = new FrameLayout.LayoutParams(Ui.dp(380), -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cpl.bottomMargin = Ui.dp(10);
        cpl.leftMargin = cpl.rightMargin = Ui.dp(8);
        camFrame.addView(calPanel, cpl);

        board = Ui.vbox(this);
        board.setBackground(Ui.round(0xE6151A22, Ui.LINE, 16, 1));
        board.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(16), Ui.dp(14));
        View.OnLayoutChangeListener refit = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l != or - ol || b - t != ob - ot) {
                    v.post(new Runnable() {
                        @Override
                        public void run() {
                            fitPictureBesideBoard();
                        }
                    });
                }
            }
        };
        board.addOnLayoutChangeListener(refit);
        topBar.addOnLayoutChangeListener(refit);
        camFrame.addView(board);
        movedPanel.bringToFront();

        panelScroll = new ScrollView(this);
        panelScroll.setBackgroundColor(Ui.PANEL);

        camScreen.addView(camFrame);
        camScreen.addView(panelScroll);

        camera = new CameraController(this, texture, this);
        camera.flip180 = flip180;
        camera.setHighSpeedFps(hsFps);
        camera.setHighSpeed(hs120);
        hsLive = hs120;
    }

    // ---------------------------------------------------------------- 120-frame mode (0.8.4)

    private boolean hs120, hsLive;
    /** screen check only: the longest speed line, to see that it is not cut */
    private String debugChipF;
    private LinearLayout infoRow;
    private TextView infoLine;
    private Button hsRetryBtn;
    private String infoShown = "";

    /** 1.4.3: '고속 다시 시도': ask for the fast mode again now (also after the phone refused it) */
    private void retryHighSpeed() {
        if (!hs120 || camera == null) return;
        hsLive = true;
        CameraController.allowHighSpeedAgain(); // 1.4.7
        camera.setHighSpeed(true);
        if (isCamScreen()) {
            stopCamera();
            loadZone();
            startCamera();
            if (zone == null && screen == SCR_LIVE) openCamScreen(SCR_ZONE);
        }
        updateChip();
    }
    /** 1.3.6: how fast the fast mode goes, 120 (default) or 240 */
    private int hsFps = 120;

    private void setHsFps(int f) {
        if (f == hsFps) return;
        hsFps = f;
        prefs.edit().putInt("hs_fps", f).apply();
        if (camera != null) camera.setHighSpeedFps(f);
        if (hs120) {
            // ask again at the new speed
            hs120 = false;
            setHighSpeed(true);
        } else {
            refreshOptions();
        }
    }

    /** The 120-frame picture has another shape (16:9), so it keeps its own zone and zoom. */
    private String zoneKey(String what) {
        return what + cam + (hsLive ? "_hs" : "");
    }

    private void setHighSpeed(boolean on) {
        if (hs120 == on) return;
        hs120 = on;
        hsLive = on;
        if (on) CameraController.allowHighSpeedAgain(); // 1.4.7: the user asked for it again
        prefs.edit().putBoolean("hs120", on).apply();
        if (camera != null) camera.setHighSpeed(on);
        if (isCamScreen()) {
            stopCamera();
            loadZone();
            startCamera();
            if (zone == null && screen == SCR_LIVE) openCamScreen(SCR_ZONE);
        } else {
            loadZone();
        }
        Toast.makeText(this, on ? hsFps + "fps 고속으로 바꿔요. 화면 모양이 달라서 처음엔 존을 한 번 맞춰야 해요" : "보통 속도로 바꿨어요",
                Toast.LENGTH_LONG).show();
        refreshOptions();
    }

    @Override
    public void onGlFrame(BallDetector.Plane[] planes, int w, int h, long timestamp) {
        detector.process(planes, w, h, timestamp);
    }

    @Override
    public void onHighSpeedFailed(String why) {
        hsLive = false;
        loadZone();
        loadZoom();
        // 1.4.3: the reason stays on the line at the top of the picture (was a toast that went away)
        if (zone == null && screen == SCR_LIVE) openCamScreen(SCR_ZONE);
        updateChip();
        refreshOptions();
    }

    private Button pill(String s, View.OnClickListener l) {
        Button b = Ui.secondary(this, s, l);
        b.setBackground(Ui.ripple(Ui.round(0xCC0E1116, Ui.BORDER, 999, 1)));
        b.setMinWidth(Ui.dp(48));
        b.setMinimumWidth(Ui.dp(48));
        b.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        b.setTextSize(13);
        return b;
    }

    private void updateTopButtons() {
        if (voiceBtn == null) return;
        voiceBtn.setText(voiceOn ? "소리" : "무음");
        voiceBtn.setContentDescription(voiceOn ? "소리 켜짐, 누르면 끄기" : "소리 꺼짐, 누르면 켜기");
        voiceBtn.setTextColor(voiceOn ? Ui.TEXT : Ui.SUB);
        pauseBtn.setText(paused ? "다시" : "멈춤");
        pauseBtn.setContentDescription(paused ? "판정 다시 시작" : "판정 잠깐 멈춤");
        pauseBtn.setTextColor(paused ? Ui.YELLOW : Ui.TEXT);
        castBtn.setContentDescription("TV로 보기, 화면 전송 열기");
        rotBtn.setText(ORIENT_SHORT[orientMode]);
        rotBtn.setContentDescription("화면 방향: " + ORIENT_NAMES[orientMode] + ", 누르면 바꾸기");
        rotBtn.setTextColor(orientMode == 0 ? Ui.TEXT : Ui.YELLOW);
        boolean live = screen == SCR_LIVE;
        startBtn.setVisibility(live && buttonMode && !auxMode ? View.VISIBLE : View.GONE);
        pauseBtn.setVisibility(live ? View.VISIBLE : View.GONE);
        voiceBtn.setVisibility(live && !auxMode ? View.VISIBLE : View.GONE);
        menuBtn.setVisibility(live && !auxMode ? View.VISIBLE : View.GONE);
        setPill.setVisibility(live || sampleMode >= 0 ? View.GONE : View.VISIBLE);
        zoneSetPill.setVisibility(live || sampleMode >= 0 || auxMode ? View.GONE : View.VISIBLE);
        platePill.setVisibility(live || sampleMode >= 0 || auxMode ? View.GONE : View.VISIBLE);
        setPill.setText(zonePanelOpen ? "도구 닫기" : "존 도구");
        setPill.setTextColor(zonePanelOpen ? Ui.YELLOW : Ui.TEXT);
        castBtn.setVisibility(View.GONE);
        qrPill.setVisibility(View.GONE);
        rotBtn.setVisibility(View.GONE);
    }

    static final String[] ORIENT_NAMES = {"자동 회전", "가로 고정", "세로 고정"};
    static final String[] ORIENT_SHORT = {"화면 자동", "화면 가로", "화면 세로"};

    /** 0.8.4: the screen's way up is a button (before, the turn only showed when the phone was turned). */
    private void setOrient(int m) {
        orientMode = Math.max(0, Math.min(2, m));
        prefs.edit().putInt("orient", orientMode).apply();
        applyOrientation();
        updateTopButtons();
        Toast.makeText(this, "화면: " + ORIENT_NAMES[orientMode], Toast.LENGTH_SHORT).show();
    }

    private void applyOrientation() {
        int o;
        switch (orientMode) {
            case 1: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; break;
            case 2: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT; break;
            default: o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER; break;
        }
        if (getRequestedOrientation() != o) setRequestedOrientation(o);
    }

    private void layoutCamScreen() {
        if (camScreen == null) return;
        boolean land = landscape();
        boolean live = screen == SCR_LIVE;
        camScreen.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        camFrame.setLayoutParams(land ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        int portraitH = (int) (getResources().getDisplayMetrics().heightPixels * 0.40f);
        panelScroll.setLayoutParams(land ? new LinearLayout.LayoutParams(Ui.dp(250), -1) : new LinearLayout.LayoutParams(-1, portraitH));
        int zv = live ? View.GONE : View.VISIBLE;
        zoneHint.setVisibility(zv);
        // lying down with the tools open, the tools take the side and the strip steps aside, so the picture keeps its room
        zoneBottom.setVisibility(land && zonePanelOpen ? View.GONE : zv);
        zoomCol.setVisibility(sampleMode >= 0 ? View.GONE : View.VISIBLE);
        FrameLayout.LayoutParams zbp = new FrameLayout.LayoutParams(land ? Ui.dp(ZONE_STRIP) : -1, land ? -1 : -2, Gravity.BOTTOM | Gravity.END);
        zbp.leftMargin = zbp.rightMargin = zbp.bottomMargin = Ui.dp(8);
        zoneBottom.setLayoutParams(zbp);
        zoneHint.setBackground(null);
        zoneHint.setPadding(0, 0, 0, 0);
        zoneHint.setGravity(land ? Gravity.START : Gravity.CENTER_HORIZONTAL);
        guideText.setBackground(null);
        guideText.setPadding(0, 0, 0, 0);
        guideText.setGravity(land ? Gravity.START : Gravity.CENTER_HORIZONTAL);
        zoneSpacer.setVisibility(land ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams zop = new LinearLayout.LayoutParams(land ? 0 : Ui.dp(64), Ui.dp(48), land ? 1 : 0);
        LinearLayout.LayoutParams zip = new LinearLayout.LayoutParams(land ? 0 : Ui.dp(64), Ui.dp(48), land ? 1 : 0);
        zoomOut.setLayoutParams(zop);
        zoomIn.setLayoutParams(zip);
        final int panelY = panelScroll.getScrollY(); // 1.4.2: the zone panel keeps its place when drawn again
        panelScroll.removeAllViews();
        if (live) {
            panelScroll.setVisibility(View.GONE);
            buildBoard(land);
            board.setVisibility(View.VISIBLE);
        } else {
            panelScroll.setVisibility(zonePanelOpen ? View.VISIBLE : View.GONE);
            panelScroll.addView(buildZonePanel(), new ScrollView.LayoutParams(-1, -2));
            if (panelY > 0) panelScroll.post(() -> panelScroll.scrollTo(0, panelY));
            updateZoomText();
            board.setVisibility(View.GONE);
            callView.setVisibility(View.GONE);
            paused = false;
            detector.paused = false;
        }
        detector.buttonMode = live && buttonMode && !auxMode;
        zoneHint.setText(sampleMode == 1 ? "글러브를 존 근처에 들고 화면에서 글러브를 눌러 주세요. 최대 4개까지 넣어요."
                : sampleMode == 0 ? "공을 존 근처에 들고 화면에서 공을 눌러 주세요."
                : auxMode ? "옆에서 본 존: 가로는 홈플레이트 앞끝(주황)~뒤끝(파랑), 세로는 무릎~가슴·엉덩이 가운데. 폰은 플레이트를 직각으로 옆에서"
                : "두 손가락으로 확대 · 사각형을 끌어 홈플레이트 위로 · 노란 점으로 크기");
        zoneDone.setText(sampleMode >= 0 ? "취소하고 설정으로" : auxMode ? "보조 카메라 시작" : "연습 시작");
        overlay.mode = live ? OverlayView.MODE_LIVE : OverlayView.MODE_ZONE;
        applyPlateGuide();
        if (auxMode) overlay.plateCam = -1; // the side camera has its own guide lines
        updateGuideSensor();
        applyCalUi();
        updateTopButtons();
        updateChip();
        if (live) refreshLive();
        fitPictureBesideBoard();
        overlay.invalidate();
        ui.removeCallbacks(tick);
        if (live) ui.post(tick);
    }

    /** In play mode the camera picture uses the space the score board leaves free. */
    private void fitPictureBesideBoard() {
        if (texture == null) return;
        int right = 0, bottom = 0;
        boolean land = landscape();
        if (screen == SCR_LIVE && board.getVisibility() == View.VISIBLE) {
            if (land) right = board.getWidth() + Ui.dp(12);
            else bottom = board.getHeight() + Ui.dp(12);
        }
        int top = screen == SCR_LIVE && !land ? topBar.getHeight() : 0;
        // 1.3.1: on the zone screen the picture stays clear of the top bar and of the button block
        if (screen == SCR_ZONE) top = topBar.getHeight();
        if (screen == SCR_ZONE && zoneBottom != null && zoneBottom.getVisibility() != View.GONE) {
            if (land) {
                right = Ui.dp(ZONE_STRIP) + Ui.dp(12);
                FrameLayout.LayoutParams zb = (FrameLayout.LayoutParams) zoneBottom.getLayoutParams();
                if (zb.topMargin != top + Ui.dp(4)) {
                    zb.topMargin = top + Ui.dp(4);
                    zoneBottom.setLayoutParams(zb);
                }
            } else {
                bottom = zoneBottom.getHeight() + Ui.dp(12);
            }
        }
        View[] vs = {texture, freezeView, overlay};
        for (View v : vs) {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) v.getLayoutParams();
            if (p.rightMargin != right || p.bottomMargin != bottom || p.topMargin != top) {
                p.rightMargin = right;
                p.bottomMargin = bottom;
                p.topMargin = top;
                v.setLayoutParams(p);
            }
        }
        if (infoRow != null) {
            // the top edge of the picture, under the top bar when the bar lies over the picture
            FrameLayout.LayoutParams ip = (FrameLayout.LayoutParams) infoRow.getLayoutParams();
            int it = Math.max(top, topBar.getHeight()) + Ui.dp(4);
            int ir = right + Ui.dp(6);
            if (ip.topMargin != it || ip.rightMargin != ir) {
                ip.topMargin = it;
                ip.rightMargin = ir;
                infoRow.setLayoutParams(ip);
            }
        }
        camFrame.post(new Runnable() {
            @Override
            public void run() {
                if (camera != null) camera.updateTransform();
            }
        });
    }

    private View buildZonePanel() {
        LinearLayout p = Ui.vbox(this);
        p.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(8));
        p.addView(Ui.text(this, "팁: 확대는 2배쯤이 좋아요. 존 위로 화면의 절반쯤 여유를 두면 머리 위로 오는 높은 공도 찍혀요.", 11, Ui.SUB2, false));
        if (auxMode) p.addView(buildAuxBodyBox(), Ui.lpTop(-1, -2, 10));
        autoZoneBox = Ui.vbox(this);
        autoZoneStatus = Ui.text(this, "", 11, Ui.SUB, false);
        autoZoneBox.addView(Ui.secondary(this, "포수 보고 존 자동", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAutoZone();
            }
        }), Ui.lpTop(-1, Ui.dp(Ui.H), 0));
        autoZoneBox.addView(autoZoneStatus, Ui.lpTop(-1, -2, 4));
        p.addView(autoZoneBox, Ui.lpTop(-1, -2, 10));
        updateAutoZoneUi();
        p.addView(Ui.text(this, "존을 버튼으로 맞추기", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        p.addView(Ui.row(this, 6, nudge("위로", 0, -1, 0), nudge("아래로", 0, 1, 0), nudge("크게", 0, 0, 1)), Ui.lpTop(-1, -2, 6));
        p.addView(Ui.row(this, 6, nudge("왼쪽", -1, 0, 0), nudge("오른쪽", 1, 0, 0), nudge("작게", 0, 0, -1)), Ui.lpTop(-1, -2, 6));
        // 1.3.4: the gap between the zone and the plate drawing (the zone's bottom over the floor)
        p.addView(Ui.text(this, "존과 플레이트 사이 간격 (존 아래 끝 높이)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        plateGapText = Ui.text(this, plateGapCm() + "cm", 15, Ui.TEXT, true);
        plateGapText.setGravity(Gravity.CENTER);
        Button gm = Ui.secondary(this, "－", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPlateGap(plateGapCm() - 5);
            }
        });
        gm.setContentDescription("플레이트 간격 줄이기");
        Button gp = Ui.secondary(this, "＋", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPlateGap(plateGapCm() + 5);
            }
        });
        gp.setContentDescription("플레이트 간격 늘리기");
        p.addView(Ui.row(this, 6, gm, plateGapText, gp), Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        // 1.4.23: the people drawn to place the phone by, on or off
        p.addView(Ui.text(this, "그림자 가이드 (폰 자리 맞추기용 사람 그림)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        final Button figOn = Ui.choice(this, "켬", false, null), figOff = Ui.choice(this, "끔", false, null);
        final Runnable figUi = new Runnable() {
            @Override
            public void run() {
                boolean on = prefs.getBoolean("fig_show", true);
                Ui.setChoice(figOn, on);
                Ui.setChoice(figOff, !on);
            }
        };
        View.OnClickListener figL = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit().putBoolean("fig_show", v == figOn).apply();
                figUi.run();
                applyPlateGuide();
            }
        };
        figOn.setOnClickListener(figL);
        figOff.setOnClickListener(figL);
        figUi.run();
        p.addView(Ui.row(this, 6, figOn, figOff), Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        Button resetB = Ui.secondary(this, "처음 위치로", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zone = null;
                prefs.edit().remove(zoneKey("zone_")).remove(zoneKey("zoom_")).apply();
                if (camera != null) camera.setZoom(1f, 0.5f, 0.5f);
                updateZoomText();
                ensureZone();
                overlay.invalidate();
            }
        });
        p.addView(resetB, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        p.addView(Ui.text(this, "판정 옵션, 공 색, 공 들어오는 쪽은 홈 > 연습 설정에 있어요.", 11, Ui.SUB, false), Ui.lpTop(-1, -2, 6));
        return p;
    }

    /** 1.3.2: only the drawing and the button change, nothing is laid out again (no flash on the picture) */
    private void setPlateShow(boolean on) {
        prefs.edit().putBoolean("plate_show", on).apply();
        applyPlateGuide();
        stylePlatePill();
    }

    private void stylePlatePill() {
        if (platePill == null) return;
        boolean on = prefs.getBoolean("plate_show", true);
        platePill.setBackground(Ui.ripple(on ? Ui.round(Ui.SEL_BG, Ui.SEL, 999, 2) : Ui.round(0xCC0E1116, Ui.BORDER, 999, 1)));
        platePill.setTextColor(on ? Ui.SEL_TEXT : Ui.SUB);
        platePill.setContentDescription("플레이트 보이기, 폰 자리 맞추기용 홈플레이트 그림, 지금 " + (on ? "켬" : "끔"));
    }

    /** the zone screen's home plate drawing: on or off, and for which camera spot */
    private void applyPlateGuide() {
        if (overlay == null) return;
        boolean show = prefs.getBoolean("plate_show", true);
        overlay.plateCam = show && !auxMode ? camIndex() : -1;
        overlay.plateGapM = plateGapCm() / 100f;
        // 1.4.22: the people drawn with the plate, to place the phone by
        overlay.figCam = prefs.getBoolean("fig_show", true) ? (auxMode ? 3 : camIndex()) : -1;
        overlay.figRightHand = prefs.getBoolean("pitch_hand_r", true);
        overlay.figPitcherLeft = prefs.getInt("entry_side", 2) != 3;
        overlay.figBatterRhb = prefs.getBoolean("bat_rhb", true);
        overlay.sidePlanes = auxMode;
        overlay.figPitchM = pitchDist;
        overlay.invalidate();
    }

    /** 1.3.4: the gap between the zone and the plate drawing, per camera spot (cm the zone's bottom is over the floor) */
    private int plateGapCm() {
        return prefs.getInt("plate_gap_" + camIndex(), 40);
    }

    private TextView plateGapText;

    private void setPlateGap(int cm) {
        cm = Math.max(0, Math.min(80, cm));
        prefs.edit().putInt("plate_gap_" + camIndex(), cm).apply();
        if (plateGapText != null) plateGapText.setText(cm + "cm");
        applyPlateGuide();
    }

    private Button nudge(String label, final int dx, final int dy, final int ds) {
        Button b = Ui.secondary(this, label, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                nudgeZone(dx, dy, ds);
            }
        });
        b.setTextSize(13);
        b.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        return b;
    }

    private void nudgeZone(int dx, int dy, int ds) {
        RectF z = zoneOnView();
        if (z == null || overlay == null) return;
        float step = Ui.dp(6);
        RectF r = new RectF(z);
        r.offset(dx * step, dy * step);
        if (ds != 0) {
            float gw = ds * step, gh = ds * step * 1.3f;
            if (r.width() + gw < Ui.dp(24) || r.height() + gh < Ui.dp(24)) return;
            r.inset(-gw / 2, -gh / 2);
        }
        overlay.clampAndSet(r, true);
    }

    // ---------------------------------------------------------------- zoom

    private void zoomStep(float factor) {
        if (camera == null) return;
        float[] c = camera.crop();
        camera.setZoom(camera.zoom() * factor, c[0] + c[2] / 2f, c[1] + c[3] / 2f);
        afterZoom();
    }

    @Override
    public void onPinch(float factor, float fx, float fy, float pfx, float pfy) {
        if (camera == null || !camera.mapReady()) return;
        // the scene point under the fingers stays under the fingers
        PointF bPrev = camera.toBuf(pfx, pfy);
        PointF field = camera.bufToField(bPrev.x, bPrev.y);
        float z = Math.max(1f, Math.min(camera.maxZoom(), camera.zoom() * factor));
        PointF bNow = camera.toBuf(fx, fy);
        float cw = 1f / z;
        float left = field.x - bNow.x * cw, top = field.y - bNow.y * cw;
        camera.setZoom(z, left + cw / 2f, top + cw / 2f);
        afterZoom();
    }

    private void afterZoom() {
        lastFace = null; // the face was found at the old zoom
        detector.reset();
        pushZoneToDetector();
        updateZoomText();
        saveZoom();
        overlay.invalidate();
    }

    private void updateZoomText() {
        if (zoomText == null) return;
        float z = camera == null ? 1f : camera.zoom();
        zoomText.setText(String.format(Locale.KOREA, "%.1f배", z));
    }

    private void loadZoom() {
        if (camera == null) return;
        String s = prefs.getString(zoneKey("zoom_"), null);
        float z = 1f, cx = 0.5f, cy = 0.5f;
        if (s != null) {
            String[] f = s.split(",");
            try {
                z = Float.parseFloat(f[0]);
                cx = Float.parseFloat(f[1]);
                cy = Float.parseFloat(f[2]);
            } catch (RuntimeException ignored) {
                z = 1f;
                cx = cy = 0.5f;
            }
        }
        camera.setZoom(z, cx, cy);
    }

    private void saveZoom() {
        if (camera == null) return;
        float[] c = camera.crop();
        prefs.edit().putString(zoneKey("zoom_"), camera.zoom() + "," + (c[0] + c[2] / 2f) + "," + (c[1] + c[3] / 2f)).apply();
    }

    // ---------------------------------------------------------------- start button (remote)

    private void setButtonMode(boolean on) {
        buttonMode = on;
        prefs.edit().putBoolean("buttonMode", on).apply();
        detector.buttonMode = on && screen == SCR_LIVE;
        updateModeUi();
        refreshOptions();
        updateTopButtons();
        updateChip();
    }

    // ---------------------------------------------------------------- auto zone (0.8.1, option)

    private boolean autoZone, autoPlacing, autoBusy;
    private AutoZone.Face lastFace;
    private LinearLayout autoZoneBox;
    private TextView autoZoneStatus;
    private String autoZoneMsg = "";

    private final Runnable autoZoneRun = new Runnable() {
        @Override
        public void run() {
            if (screen == SCR_ZONE && autoZone) runAutoZone();
        }
    };

    private void setAutoZone(boolean on) {
        autoZone = on;
        prefs.edit().putBoolean("autoZone", on).apply();
        autoZoneMsg = on ? "포수가 카메라를 보고 앉으면 '포수 보고 존 다시 그리기'를 눌러 주세요." : "";
        updateAutoZoneUi();
        refreshOptions();
        if (on && screen == SCR_ZONE) runAutoZone();
    }

    private void updateAutoZoneUi() {
        if (autoZoneBox == null) return;
        autoZoneBox.setVisibility(autoZone && !auxMode ? View.VISIBLE : View.GONE);
        autoZoneStatus.setText(autoZoneMsg);
        autoZoneStatus.setVisibility(autoZoneMsg.length() > 0 ? View.VISIBLE : View.GONE);
    }

    private float[] autoK() {
        float[] k = AutoZone.defaultK("pitcher".equals(cam));
        String st = prefs.getString("autoK_" + cam, null);
        if (st != null) {
            String[] f = st.split(",");
            if (f.length == 4) {
                try {
                    for (int i = 0; i < 4; i++) k[i] = Float.parseFloat(f[i]);
                } catch (NumberFormatException ignored) {
                    k = AutoZone.defaultK("pitcher".equals(cam));
                }
            }
        }
        return k;
    }

    /** Takes one camera picture, looks for the catcher's face off the camera thread, then draws the zone from it. */
    private void runAutoZone() {
        if (auxMode || autoBusy || auxBodyBusy || camera == null || !camera.mapReady()) return;
        autoBusy = true;
        autoZoneMsg = "포수를 찾는 중…";
        updateAutoZoneUi();
        final int rot = camera.rot;
        RectF z = zoneOnView();
        final PointF hint = z == null ? null
                : new PointF((z.centerX() - camera.offX) / camera.dispW, (z.top - camera.offY) / camera.dispH);
        detector.snap = new BallDetector.Snap() {
            @Override
            public void onSnap(final byte[] y, final int w, final int h) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final AutoZone.Face f = AutoZone.find(y, w, h, rot, hint);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                autoBusy = false;
                                applyFace(f);
                            }
                        });
                    }
                }, "autozone").start();
            }
        };
        // no picture comes while the camera is stopped: give up after a few seconds
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!autoBusy) return;
                detector.snap = null;
                autoBusy = false;
                autoZoneMsg = "카메라 화면을 받지 못했어요. 다시 눌러 주세요.";
                updateAutoZoneUi();
            }
        }, 4000);
    }

    private void applyFace(AutoZone.Face f) {
        if (screen != SCR_ZONE || camera == null || !camera.mapReady()) return;
        if (f == null) {
            lastFace = null;
            autoZoneMsg = "포수 얼굴을 못 찾았어요. 포수가 카메라 쪽을 보고 앉아 있는지, 너무 작게 보이지 않는지 확인하고 다시 눌러 주세요. 존은 손으로도 맞출 수 있어요.";
            updateAutoZoneUi();
            return;
        }
        float[] k = autoK();
        float sx = camera.dispW / f.w, sy = camera.dispH / f.h;
        RectF r = new RectF(camera.offX + (f.x + k[0] * f.eyes) * sx, camera.offY + (f.y + k[1] * f.eyes) * sy,
                camera.offX + (f.x + k[2] * f.eyes) * sx, camera.offY + (f.y + k[3] * f.eyes) * sy);
        autoPlacing = true;
        overlay.clampAndSet(r, true);
        autoPlacing = false;
        lastFace = f;
        autoZoneMsg = "포수 얼굴 위치로 존을 그렸어요. 손으로 맞추면 그 모양을 기억해요.";
        updateAutoZoneUi();
        overlay.invalidate();
    }

    /** After the zone was fixed by hand: remember its shape against the face found last. */
    private void learnAutoZone(RectF r) {
        AutoZone.Face f = lastFace;
        if (!autoZone || autoPlacing || f == null || f.eyes <= 0 || camera == null || !camera.mapReady()) return;
        float sx = camera.dispW / f.w, sy = camera.dispH / f.h;
        float fx = camera.offX + f.x * sx, fy = camera.offY + f.y * sy;
        float[] k = {(r.left - fx) / (f.eyes * sx), (r.top - fy) / (f.eyes * sy), (r.right - fx) / (f.eyes * sx), (r.bottom - fy) / (f.eyes * sy)};
        for (float v : k) if (Float.isNaN(v) || Math.abs(v) > 30) return;
        prefs.edit().putString("autoK_" + cam, k[0] + "," + k[1] + "," + k[2] + "," + k[3]).apply();
    }

    // ---------------------------------------------------------------- 1.4.32: side camera zone height from the batter's body

    private static final long AUX_BODY_MS = 2500;
    private StillPose stillPose;
    private boolean auxBodyBusy, auxBodyManual;
    private String auxBodyMsg = "";
    private TextView auxBodyStatus;
    private Button auxRhbB, auxLhbB;

    private View buildAuxBodyBox() {
        LinearLayout b = Ui.vbox(this);
        b.addView(Ui.text(this, "타자", 12, Ui.SUB, false));
        boolean rhb = prefs.getBoolean("bat_rhb", true);
        auxRhbB = Ui.choice(this, "우타", rhb, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setAuxRhb(true);
            }
        });
        auxLhbB = Ui.choice(this, "좌타", !rhb, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setAuxRhb(false);
            }
        });
        b.addView(Ui.row(this, 6, auxRhbB, auxLhbB), Ui.lpTop(-1, -2, 6));
        b.addView(Ui.secondary(this, "타자 몸으로 존 높이 다시 맞추기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                auxBodyManual = false;
                auxBodyMsg = "타자를 찾는 중…";
                updateAuxBodyUi();
                ui.removeCallbacks(auxBodyRun);
                ui.post(auxBodyRun);
            }
        }), Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        auxBodyStatus = Ui.text(this, "", 11, Ui.SUB, false);
        b.addView(auxBodyStatus, Ui.lpTop(-1, -2, 4));
        b.addView(Ui.text(this, "타자가 그림 자리에 서면 존 위는 가슴·엉덩이 가운데, 아래는 무릎에 맞춰요. 존 가로(플레이트 앞끝~뒤끝)는 그대로예요.", 11, Ui.SUB2, false), Ui.lpTop(-1, -2, 4));
        updateAuxBodyUi();
        return b;
    }

    private void setAuxRhb(boolean rhb) {
        prefs.edit().putBoolean("bat_rhb", rhb).apply();
        if (auxRhbB != null) {
            Ui.setChoice(auxRhbB, rhb);
            Ui.setChoice(auxLhbB, !rhb);
        }
        applyPlateGuide();
    }

    private void updateAuxBodyUi() {
        if (auxBodyStatus == null) return;
        auxBodyStatus.setText(auxBodyMsg);
        auxBodyStatus.setVisibility(auxBodyMsg.length() > 0 ? View.VISIBLE : View.GONE);
    }

    /** every few seconds on the side camera's zone screen: one still picture, the person in the batter's place */
    private final Runnable auxBodyRun = new Runnable() {
        @Override
        public void run() {
            if (!auxMode || screen != SCR_ZONE || sampleMode >= 0 || calStep != 0) return;
            ui.postDelayed(this, AUX_BODY_MS);
            if (auxBodyManual || auxBodyBusy || autoBusy || camera == null || !camera.mapReady()) return;
            if (zoneOnView() == null) {
                auxBodyMsg = "먼저 존 가로를 홈플레이트 앞끝~뒤끝에 맞춰 주세요.";
                updateAuxBodyUi();
                return;
            }
            auxBodyBusy = true;
            final int rot = camera.rot;
            detector.snap = new BallDetector.Snap() {
                @Override
                public void onSnap(final byte[] y, final int w, final int h) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            if (stillPose == null) stillPose = new StillPose(MainActivity.this);
                            final List<float[]> people = stillPose.find(y, w, h, rot);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    auxBodyBusy = false;
                                    applyAuxBody(people);
                                }
                            });
                        }
                    }, "w2-aux-body").start();
                }
            };
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (auxBodyBusy && detector.snap != null) {
                        detector.snap = null;
                        auxBodyBusy = false;
                    }
                }
            }, 4000);
        }
    };

    private static boolean ptSeen(float[] p, int k) {
        return !Float.isNaN(p[k * 3]) && p[k * 3 + 2] >= 0.5f;
    }

    /** the middle height of the points seen (upright 0..1), NaN when none */
    private static float midY(float[] p, int a, int b) {
        boolean sa = ptSeen(p, a), sb = ptSeen(p, b);
        if (sa && sb) return (p[a * 3 + 1] + p[b * 3 + 1]) / 2;
        return sa ? p[a * 3 + 1] : sb ? p[b * 3 + 1] : Float.NaN;
    }

    private void applyAuxBody(List<float[]> people) {
        if (!auxMode || screen != SCR_ZONE || auxBodyManual || camera == null || !camera.mapReady()) return;
        RectF z = zoneOnView();
        if (z == null) return;
        float best = Float.MAX_VALUE, top = Float.NaN, bot = Float.NaN;
        for (float[] p : people) {
            float sy = midY(p, 11, 12), hy = midY(p, 23, 24), ky = midY(p, 25, 26);
            if (Float.isNaN(sy) || Float.isNaN(hy) || Float.isNaN(ky) || !(sy < hy && hy < ky)) continue;
            if (ky - hy < 0.04f) continue; // knees well below the hips: standing, not sitting
            float hx = Float.NaN;
            if (ptSeen(p, 23) && ptSeen(p, 24)) hx = (p[23 * 3] + p[24 * 3]) / 2;
            else if (ptSeen(p, 23)) hx = p[23 * 3];
            else if (ptSeen(p, 24)) hx = p[24 * 3];
            if (Float.isNaN(hx)) continue;
            float vx = camera.offX + hx * camera.dispW;
            // the batter stands across the plate: his hips over the plate, give or take a plate and a half
            float d = Math.abs(vx - z.centerX());
            if (d > z.width() * 2f || d >= best) continue;
            best = d;
            top = camera.offY + (sy + hy) / 2 * camera.dispH;
            bot = camera.offY + ky * camera.dispH;
        }
        if (Float.isNaN(top)) {
            auxBodyMsg = "타자 자리에 선 사람을 못 찾았어요. 타자가 서면 높이를 맞춰요. 손으로 맞춰도 돼요.";
            updateAuxBodyUi();
            return;
        }
        // steady: half the way each time, and nothing for a change of under 2%
        float nt = z.top + (top - z.top) * 0.5f, nb = z.bottom + (bot - z.bottom) * 0.5f;
        if (nb - nt < Ui.dp(10)) return;
        if (Math.abs(nt - z.top) + Math.abs(nb - z.bottom) > z.height() * 0.02f) {
            autoPlacing = true;
            overlay.clampAndSet(new RectF(z.left, nt, z.right, nb), true);
            autoPlacing = false;
        }
        auxBodyMsg = "타자 몸으로 존 높이를 맞췄어요 (가슴·엉덩이 가운데 ~ 무릎).";
        updateAuxBodyUi();
        overlay.invalidate();
    }

    // ---------------------------------------------------------------- judging options (0.8.0)

    private int level;
    private boolean judgeCross, gateOn, watchAll;
    private final ArrayList<Runnable> optRefresh = new ArrayList<Runnable>();

    private interface Opt {
        int get();

        void set(int i);
    }

    private void applyOptions() {
        detector.sideJudge = auxMode;
        detector.level = level;
        detector.threshold = BallDetector.thresholdForLevel(level);
        detector.judgeCross = judgeCross;
        detector.watchAll = watchAll;
        pushGate();
        applySpeed();
    }

    // ---------------------------------------------------------------- 1.4.0: pitch speed

    static final int REQ_MEASURE = 41;
    private boolean speedOn;
    private float pitchDist = 4.5f;
    private int speedUnit, speedStart, speedCorr, speedNone;
    private SpeedMeter speedMeter;
    /** the last pitch's speed (km/h, NaN = could not measure) */
    private float lastKmh = Float.NaN;
    /** UI thread: the speed of the pitch just detected, for the next addPitch */
    private float nextKmh = Float.NaN;
    private TextView speedBig;

    private void loadSpeedPrefs() {
        speedOn = prefs.getBoolean("speed_on", false);
        pitchDist = prefs.getFloat("pitch_dist", 4.5f);
        speedUnit = prefs.getInt("speed_unit", 0);
        speedStart = prefs.getInt("speed_start", 0);
        speedCorr = prefs.getInt("speed_corr", 0);
        speedNone = prefs.getInt("speed_none", 0);
    }

    private void applySpeed() {
        if (speedOn && !auxMode) {
            if (speedMeter == null) speedMeter = new SpeedMeter();
            speedMeter.startMode = speedStart;
            speedMeter.rotation = camera == null ? 90 : camera.rot;
            detector.speed = speedMeter;
        } else {
            detector.speed = null;
            if (speedMeter != null) {
                final SpeedMeter old = speedMeter;
                speedMeter = null;
                // the camera thread may still be using it for a moment
                ui.postDelayed(new Runnable() {
                    public void run() {
                        old.close();
                    }
                }, 500);
            }
        }
    }

    private void setSpeedPref(String key, int v) {
        prefs.edit().putInt(key, v).apply();
        loadSpeedPrefs();
        applySpeed();
        refreshOptions();
        refreshLive();
    }

    /** km/h in the unit the user picked, as text ("62km/h", "39mph"), or the '—' / "" when there is none. */
    private String speedText(float kmh, boolean withUnit) {
        if (Float.isNaN(kmh)) return speedNone == 0 ? "—" : "";
        int v = Math.round(speedUnit == 1 ? kmh / 1.609344f : kmh);
        return withUnit ? v + (speedUnit == 1 ? "mph" : "km/h") : String.valueOf(v);
    }

    private String unitName() {
        return speedUnit == 1 ? "mph" : "km/h";
    }

    /** Camera thread, right after a call: the speed from the flight the detector timed, or NaN. */
    private float flightKmh() {
        if (!speedOn || detector.speed == null) return Float.NaN;
        long st = detector.lastFlightStart, en = detector.lastFlightEnd;
        float fps = detector.lastFlightFps;
        if (st <= 0 || en <= st) return Float.NaN;
        // too few pictures: the time is too rough to mean anything
        if (fps < 100f) return Float.NaN;
        float secs = (en - st) / 1e9f;
        if (secs < 0.06f || secs > 2.5f) return Float.NaN;
        float kmh = pitchDist / secs * 3.6f * (1f + speedCorr / 100f);
        if (kmh < 8f || kmh > 180f) return Float.NaN;
        return kmh;
    }

    private void editPitchDist() {
        final android.widget.EditText e = new android.widget.EditText(this);
        e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setText(fmtDist(pitchDist));
        e.setSelectAllOnFocus(true);
        e.setTextColor(Ui.TEXT);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), 0);
        box.addView(Ui.text(this, "투수가 공을 놓는 곳부터 홈플레이트 앞까지 (m)", 13, Ui.SUB2, false));
        box.addView(e, Ui.lpTop(-1, -2, 6));
        new android.app.AlertDialog.Builder(this)
                .setTitle("투구 거리")
                .setView(box)
                .setPositiveButton("저장", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            setPitchDist(Float.parseFloat(e.getText().toString().trim().replace(',', '.')));
                        } catch (NumberFormatException ex) {
                            Toast.makeText(MainActivity.this, "숫자로 넣어 주세요 (예: 4.5)", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void setPitchDist(float m) {
        if (Float.isNaN(m) || m < 1f || m > 25f) {
            Toast.makeText(this, "1m에서 25m 사이로 넣어 주세요", Toast.LENGTH_SHORT).show();
            return;
        }
        pitchDist = Math.round(m * 100f) / 100f;
        prefs.edit().putFloat("pitch_dist", pitchDist).apply();
        refreshOptions();
    }

    static String fmtDist(float m) {
        float r = Math.round(m * 100f) / 100f;
        if (r == Math.round(r * 10f) / 10f) return String.valueOf(Math.round(r * 10f) / 10f);
        return String.valueOf(r);
    }

    private void startMeasure() {
        if (!MeasureActivity.supported(this)) {
            Toast.makeText(this, "이 폰은 AR 거리 재기를 못 써요. 줄자로 잰 거리를 넣어 주세요", Toast.LENGTH_LONG).show();
            editPitchDist();
            return;
        }
        stopCamera();
        try {
            startActivityForResult(new Intent(this, MeasureActivity.class), REQ_MEASURE);
        } catch (Exception ex) {
            Toast.makeText(this, "거리 재기를 열지 못했어요. 직접 넣어 주세요", Toast.LENGTH_LONG).show();
            editPitchDist();
        }
    }

    /** today's measured pitches: {count, average, max} in km/h, or null when none */
    private float[] speedStats(List<Game.Pitch> ps) {
        int n = 0;
        float sum = 0, max = 0;
        for (Game.Pitch p : ps) {
            if (Float.isNaN(p.kmh)) continue;
            n++;
            sum += p.kmh;
            max = Math.max(max, p.kmh);
        }
        return n == 0 ? null : new float[]{n, sum / n, max};
    }

    private void refreshSpeedBig() {
        if (speedBig == null) return;
        if (!speedOn) {
            speedBig.setVisibility(View.GONE);
            return;
        }
        List<Game.Pitch> cur = game.current();
        float last = cur.isEmpty() ? Float.NaN : cur.get(cur.size() - 1).kmh;
        String big = cur.isEmpty() ? "" : speedText(last, false);
        if (big.isEmpty() && speedNone == 1) {
            speedBig.setVisibility(View.GONE);
            return;
        }
        speedBig.setVisibility(View.VISIBLE);
        float[] st = speedStats(game.all);
        SpannableStringBuilder sb = new SpannableStringBuilder(big.isEmpty() ? "—" : big);
        sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int a = sb.length();
        sb.append("\n").append(unitName());
        if (st != null) sb.append("\n최고 ").append(speedText(st[2], false));
        sb.setSpan(new android.text.style.RelativeSizeSpan(0.42f), a, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(Ui.SUB2), a, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        speedBig.setText(sb);
    }

    /** Entry band depth for this camera spot: part of the shown picture from the pitcher's edge (0..1). */
    private float gateDepthPref() {
        return prefs.getFloat("gate_" + cam, "pitcher".equals(cam) ? 0.35f : CAM_OVER.equals(cam) ? 0f : 0.15f);
    }

    /** The band is set on the screen, from the picture's edge on the pitcher's side: turn it into the camera picture. */
    private void pushGate() {
        if (!gateOn || camera == null || !camera.mapReady()) {
            detector.clearGate();
            return;
        }
        detector.gateShare = gateShare();
        float d = gateDepthPref();
        float l = camera.offX, t = camera.offY, w = camera.dispW, h = camera.dispH;
        float x0, y0, x1, y1;
        switch (entrySide()) {
            case 1: x0 = l + w / 2; y0 = t; x1 = x0; y1 = t + d * h; break;
            case 2: x0 = l; y0 = t + h / 2; x1 = l + d * w; y1 = y0; break;
            case 3: x0 = l + w; y0 = t + h / 2; x1 = l + w - d * w; y1 = y0; break;
            default: x0 = l + w / 2; y0 = t + h; x1 = x0; y1 = t + h - d * h; break;
        }
        PointF b0 = camera.toBuf(x0, y0), b1 = camera.toBuf(x1, y1);
        float du = b1.x - b0.x, dv = b1.y - b0.y;
        if (Math.abs(du) > Math.abs(dv)) detector.setGate(Math.abs(du), 0, b0.x < 0.5f);
        else detector.setGate(Math.abs(dv), 1, b0.y < 0.5f);
    }

    @Override
    public float gateDepth() {
        if (!gateOn) return -1f;
        // shown as the detector uses it: never more than its share of the way to the zone
        float d = gateDepthPref();
        RectF z = zoneOnView();
        if (z != null && camera != null && camera.mapReady()) {
            float l = camera.offX, t = camera.offY, w = camera.dispW, h = camera.dispH, gap;
            switch (entrySide()) {
                case 1: gap = (z.top - t) / h; break;
                case 2: gap = (z.left - l) / w; break;
                case 3: gap = (l + w - z.right) / w; break;
                default: gap = (t + h - z.bottom) / h; break;
            }
            d = Math.min(d, Math.max(0.03f, gap * gateShare()));
        }
        return d;
    }

    @Override
    public float gateShare() {
        // floor view: the catcher's arm after a throw back reached the zone's top edge (0.8.0 test),
        // so the band keeps to the outer half of the gap
        return "pitcher".equals(cam) ? 0.9f : 0.5f;
    }

    @Override
    public void setGateDepth(float d, boolean done) {
        prefs.edit().putFloat("gate_" + cam, d).apply();
        pushGate();
    }

    /** 1.4.3: in a few words: is a side phone set up (it has linked once), and is it linked now */
    private String auxStatus() {
        boolean conn = remote != null && remote.auxConnected();
        long seen = prefs.getLong("aux_last_seen", 0);
        if (conn && System.currentTimeMillis() - seen > 30000) {
            seen = System.currentTimeMillis();
            prefs.edit().putLong("aux_last_seen", seen).apply();
        }
        if (debugAux != null) return debugAux;
        if (!auxOn) return seen > 0 ? "등록됨 · 꺼 둠" : "꺼 둠";
        if (conn) return "등록됨 · 연결됨";
        return seen > 0 ? "등록됨 · 끊김" : "아직 등록 안 됨";
    }

    /** screen check only */
    private String debugAux;

    /** 1.4.3: while the settings are open, the side phone's state is read again every 2 s */
    private final Runnable auxTick = new Runnable() {
        @Override
        public void run() {
            if (screen != SCR_SET) return;
            refreshOptions();
            ui.postDelayed(this, 2000);
        }
    };

    private void setAuxOn(boolean on) {
        auxOn = on;
        prefs.edit().putBoolean("auxOn", on).apply();
        if (on) {
            // the side camera reaches this phone over the same little server as the remote
            syncServer();
        }
        refreshOptions();
    }

    private static final String[] LEVEL_NAMES = {"엄격", "보통", "관대"};

    private void setGateOn(boolean on) {
        gateOn = on;
        prefs.edit().putBoolean("gateOn", on).apply();
        pushGate();
        if (overlay != null) overlay.invalidate();
        refreshOptions();
    }

    private void setWatchAll(boolean on) {
        watchAll = on;
        prefs.edit().putBoolean("watchAll", on).apply();
        detector.watchAll = on;
        if (overlay != null) overlay.invalidate();
        refreshOptions();
    }

    private void setJudgeCross(boolean on) {
        judgeCross = on;
        prefs.edit().putBoolean("judgeCross", on).apply();
        detector.judgeCross = on;
        refreshOptions();
    }

    private void setLevel(int lv) {
        level = Math.max(0, Math.min(2, lv));
        prefs.edit().putInt("level", level).apply();
        applyOptions();
        refreshOptions();
    }

    /** The four judging options as rows of buttons, with a line of help under each when hints is on. */
    private View buildOptions(boolean hints) {
        LinearLayout p = Ui.vbox(this);
        addOptRow(p, "입구 띠 (공이 처음 나타나는 곳)", hints ? "켜면 이 띠에서 나타난 것만 공으로 봐요. 존 맞추기 화면의 초록 띠 안쪽 선을 끌어 넓이를 맞춰요." : null,
                new String[]{"켬", "끔"}, new Opt() {
                    public int get() {
                        return gateOn ? 0 : 1;
                    }

                    public void set(int i) {
                        setGateOn(i == 0);
                    }
                }, true);
        addOptRow(p, "지켜보는 범위", hints ? "존 주변: 존 둘레만 봐요(기본). 화면 전체: 존에서 멀리 빠진 공도 봐요. 사람이 화면 가장자리에서 움직이면 헛판정이 늘 수 있어요." : null,
                new String[]{"존 주변", "화면 전체"}, new Opt() {
                    public int get() {
                        return watchAll ? 1 : 0;
                    }

                    public void set(int i) {
                        setWatchAll(i == 1);
                    }
                }, false);
        addOptRow(p, "판정 위치", hints ? "잡은 자리: 공을 잡은 곳으로 판정(바닥 구도에 맞아요). 네모 지날 때: 날아오다 네모를 지나면 스트라이크." : null,
                new String[]{"잡은 자리", "네모 지날 때"}, new Opt() {
                    public int get() {
                        return judgeCross ? 1 : 0;
                    }

                    public void set(int i) {
                        setJudgeCross(i == 1);
                    }
                }, false);
        addOptRow(p, "미트 높이로 판정", hints ? "켜면 포수가 공 잡는 자리에서 잰 미트 높이(존 맨 위·맨 아래)로 높고 낮음을 판정해요. 판정 위치가 잡은 자리일 때만 써요. 카메라나 존이 바뀌면 다시 맞춰요." : null,
                new String[]{"끔", "켬", "다시 맞추기"}, new Opt() {
                    public int get() {
                        return calOn ? 1 : 0;
                    }

                    public void set(int i) {
                        if (i == 2) {
                            if (isCamScreen() && !auxMode) startCal();
                            else Toast.makeText(MainActivity.this, "카메라 화면에서 맞춰 주세요", Toast.LENGTH_SHORT).show();
                        } else setCalOn(i == 1);
                    }
                }, false);
        addOptRow(p, "판정 강도", hints ? "엄격: 헛판정이 적고 가끔 놓쳐요. 관대: 놓치는 게 적고 가끔 헛판정해요." : null,
                LEVEL_NAMES, new Opt() {
                    public int get() {
                        return level;
                    }

                    public void set(int i) {
                        setLevel(i);
                    }
                }, false);
        addOptRow(p, "존 자동 그리기", hints ? "켜면 존 맞추기 화면에서 포수 얼굴 위치로 존을 먼저 그려요. 손으로 맞추면 그 모양을 기억해서 다음부터 그대로 그려요." : null,
                new String[]{"끔", "켬"}, new Opt() {
                    public int get() {
                        return autoZone ? 1 : 0;
                    }

                    public void set(int i) {
                        setAutoZone(i == 1);
                    }
                }, false);
        addOptRow(p, "왼쪽 보조 카메라", hints ? "켜면 홈플레이트 옆에 세운 다른 폰(시작 화면 > 보조 카메라로 쓰기)이 본 공 높이와 원바운드를 판정에 써요." : null,
                new String[]{"끔", "켬"}, new Opt() {
                    public int get() {
                        return auxOn ? 1 : 0;
                    }

                    public void set(int i) {
                        setAuxOn(i == 1);
                    }
                }, false);
        addOptRow(p, "카메라 속도", hints ? "120프레임: 갤럭시 프로 동영상의 빠른 화면을 판정에 써 봐요. 이 폰이 못 하면 알아서 보통 속도로 돌아와요. 이 모드에서는 판정 녹화를 못 해요." : null,
                new String[]{"보통", "120프레임"}, new Opt() {
                    public int get() {
                        return hs120 ? 1 : 0;
                    }

                    public void set(int i) {
                        setHighSpeed(i == 1);
                    }
                }, false);
        addOptRow(p, "투구 시작", hints ? "버튼 후 4초: 리모컨·볼륨 버튼·화면의 투구 시작을 누른 뒤 4초 동안만 공을 봐요." : null,
                new String[]{"자동", "버튼 후 4초"}, new Opt() {
                    public int get() {
                        return buttonMode ? 1 : 0;
                    }

                    public void set(int i) {
                        setButtonMode(i == 1);
                    }
                }, false);
        return p;
    }

    private void addOptRow(LinearLayout p, String title, String hint, String[] names, final Opt o, boolean first) {
        TextView tl = Ui.text(this, title, 12, Ui.SUB, false);
        tl.setSingleLine(true);
        p.addView(tl, Ui.lpTop(-1, -2, first ? 0 : 10));
        final Button[] bs = new Button[names.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            bs[i] = Ui.secondary(this, names[i], new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    o.set(k);
                }
            });
            bs[i].setTextSize(13);
            Ui.fit(bs[i]); // 1.3.0: "120fps", "다시 맞추기" in a narrow column: two lines / smaller, not "다시…"
        }
        p.addView(Ui.row(this, 6, bs), Ui.lpTop(-1, Ui.dp(Ui.H), 4));
        if (hint != null) p.addView(Ui.text(this, hint, 11, Ui.SUB, false), Ui.lpTop(-1, -2, 3));
        Runnable r = new Runnable() {
            @Override
            public void run() {
                int cur = o.get();
                for (int i = 0; i < bs.length; i++) {
                    boolean sel = i == cur;
                    bs[i].setBackground(Ui.ripple(Ui.round(sel ? Ui.YELLOW : Ui.BTN, sel ? 0 : Ui.BORDER, 12, sel ? 0 : 1)));
                    bs[i].setTextColor(sel ? Ui.DARK_TEXT : Ui.TEXT);
                    bs[i].setTypeface(sel ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
                }
            }
        };
        optRefresh.add(r);
        r.run();
    }

    private void refreshOptions() {
        for (Runnable r : optRefresh) r.run();
    }

    /** What frame rate this phone gives, in one line (0.8.4: asked about 120 fps). */
    private String fpsInfo() {
        if (camera == null || camera.normalMaxFps() == 0) return "카메라 속도: 카메라가 켜진 뒤에 보여요";
        if (!isCamScreen()) return "카메라 화면이 닫혀 있어요. 아래 숫자는 마지막으로 켰을 때 잰 값이에요. · 보통 최대 " + camera.normalMaxFps() + "fps"
                + (camera.highSpeedOffered() ? " · 고속 모드 있음" : " · 이 폰은 고속 모드 없음");
        int n = camera.normalMaxFps();
        String s = "지금 앱이 처리 " + Math.round(fps) + "fps" + (camera.highSpeedActive() ? " (" + camera.highSpeedFps() + "fps 고속 모드)" : "") + " · 보통 최대 " + n + "fps";
        if (camera.highSpeedOffered()) s += " · 고속 모드 있음";
        else s += " · 이 폰은 고속 모드 없음";
        return s;
    }

    /** 0.8.4: one full screen, no scrolling; lying down the rows go in two columns. */
    private void showOptionsDialog() {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        boolean land = landscape();
        LinearLayout box = Ui.vbox(this);
        box.setBackgroundColor(Ui.BG);
        box.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(12));
        LinearLayout opts = (LinearLayout) buildOptions(false);
        // the option rows come as (title, buttons) pairs: deal them into one or two columns
        List<View> parts = new ArrayList<View>();
        while (opts.getChildCount() > 0) {
            parts.add(opts.getChildAt(0));
            opts.removeViewAt(0);
        }
        int cols = land ? (parts.size() / 2 > 8 ? 3 : 2) : (parts.size() / 2 > 9 ? 2 : 1);
        LinearLayout cols2 = new LinearLayout(this);
        cols2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout[] col = new LinearLayout[cols];
        for (int c = 0; c < cols; c++) {
            col[c] = Ui.vbox(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
            if (c > 0) lp.leftMargin = Ui.dp(18);
            cols2.addView(col[c], lp);
        }
        int pairs = parts.size() / 2, per = (pairs + cols - 1) / cols;
        for (int k = 0; k < pairs; k++) {
            LinearLayout cc = col[Math.min(cols - 1, k / per)];
            View title = parts.get(k * 2), row = parts.get(k * 2 + 1);
            cc.addView(title, Ui.lpTop(-1, -2, cc.getChildCount() == 0 ? 0 : 8));
            cc.addView(row, Ui.lpTop(-1, Ui.dp(Ui.H), 4));
        }
        TextView t = Ui.text(this, "판정 옵션", 16, Ui.SUB2, true);
        box.addView(t);
        box.addView(cols2, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView info = Ui.text(this, fpsInfo(), 11, Ui.SUB, false);
        info.setMaxLines(2);
        box.addView(info, Ui.lpTop(-1, -2, 6));
        Button close = Ui.primary(this, "닫기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        box.addView(close, Ui.lpTop(-1, Ui.dp(Ui.H_MAIN), 8));
        Ui.tidy(box);
        d.setContentView(box);
        optionsDialog = d;
        d.show();
    }

    private void updateModeUi() {
        if (modeText == null) return;
        if (buttonMode) {
            modeText.setText("버튼 모드 · 블루투스 리모컨이나 볼륨 버튼, 화면의 투구 시작 버튼을 누른 뒤 4초 동안만 공을 봐요");
            modeBtn.setText("자동 모드로");
        } else {
            modeText.setText("자동 · 공이 오면 알아서 판정해요");
            modeBtn.setText("버튼 모드로");
        }
    }

    private void armPitch() {
        if (screen != SCR_LIVE || !buttonMode || paused) return;
        detector.arm();
        if (voiceOn) beep(ToneGenerator.TONE_PROP_ACK, 120);
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    private static boolean isRemoteKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_CAMERA:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (screen == SCR_LIVE && buttonMode && isRemoteKey(e.getKeyCode())) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) armPitch();
            return true; // the volume does not change while the button starts pitches
        }
        return super.dispatchKeyEvent(e);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (screen != SCR_LIVE) return;
            updateChip();
            ui.postDelayed(this, 250);
        }
    };

    // ---------------------------------------------------------------- TV (screen mirroring)

    /**
     * Apps can't start screen mirroring themselves, so this opens the phone's own
     * screen-sharing picker (Smart View on Samsung) and the user picks the TV.
     */
    /** TV button: Samsung Smart View (Miracast) or Google Cast. */
    private void openCast() {
        Cast.open(this);
    }

    /**
     * 0.8.4: the play-screen menu is one full screen of big buttons, with no scrolling (scrolling on the
     * tripod phone turned the camera).
     */
    private void showLiveMenu(View anchor) {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        final List<String> labels = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        menuItem(labels, acts, "놓친 공 볼로 넣기", new Runnable() {
            public void run() {
                addPitch(false, Float.NaN, Float.NaN, false);
            }
        });
        menuItem(labels, acts, "스트라이크 넣기", new Runnable() {
            public void run() {
                addPitch(true, Float.NaN, Float.NaN, false);
            }
        });
        menuItem(labels, acts, "마지막 판정 지우기", new Runnable() {
            public void run() {
                removeLastCall();
            }
        });
        menuItem(labels, acts, "직전 판정 S↔B 바꾸기", new Runnable() {
            public void run() {
                flipLastCall();
            }
        });
        menuItem(labels, acts, "판정 설정", new Runnable() {
            public void run() {
                showSettings(true);
            }
        });
        menuItem(labels, acts, "미트 높이 맞추기", new Runnable() {
            public void run() {
                startCal();
            }
        });
        menuItem(labels, acts, "존·확대 다시 맞추기", new Runnable() {
            public void run() {
                openCamScreen(SCR_ZONE);
            }
        });
        menuItem(labels, acts, "새 경기", new Runnable() {
            public void run() {
                startNewGame();
            }
        });
        menuItem(labels, acts, "기록 보기", new Runnable() {
            public void run() {
                showStats();
            }
        });
        menuItem(labels, acts, "화면 180도: " + (flip180 ? "켜짐" : "꺼짐"), new Runnable() {
            public void run() {
                setFlip(!flip180);
            }
        });
        menuItem(labels, acts, "화면: " + ORIENT_NAMES[orientMode], new Runnable() {
            public void run() {
                setOrient((orientMode + 1) % 3);
            }
        });
        menuItem(labels, acts, "다른 폰으로 보기·리모컨", new Runnable() {
            public void run() {
                showRemoteDialog();
            }
        });
        menuItem(labels, acts, "TV로 보기", new Runnable() {
            public void run() {
                openCast();
            }
        });
        menuItem(labels, acts, "감지 확인 모드: " + (debugOn ? "켜짐" : "꺼짐"), new Runnable() {
            public void run() {
                setDebug(!debugOn);
            }
        });
        menuItem(labels, acts, "판정 외치기: " + (callVoice ? "켜짐" : "꺼짐"), new Runnable() {
            public void run() {
                setCallVoice(!callVoice);
            }
        });
        menuItem(labels, acts, testLog != null ? "판정 녹화 끝내기" : "판정 녹화 시작", new Runnable() {
            public void run() {
                toggleTestRec();
            }
        });
        menuItem(labels, acts, "판정 녹화 보내기", new Runnable() {
            public void run() {
                showRecordings();
            }
        });
        menuItem(labels, acts, "홈 화면", new Runnable() {
            public void run() {
                showStart();
            }
        });
        menuItem(labels, acts, "닫기", null);
        d.setContentView(bigGrid(labels, acts, d, "메뉴"));
        d.show();
    }

    private static void menuItem(List<String> labels, List<Runnable> acts, String label, Runnable r) {
        labels.add(label);
        acts.add(r);
    }

    /** Big buttons that fill the screen in rows, no scrolling: 4 across lying down, 3 standing up. */
    private View bigGrid(List<String> labels, final List<Runnable> acts, final android.app.Dialog d, String title) {
        boolean land = landscape();
        int cols = land ? 4 : 3;
        int n = labels.size();
        int rows = (n + cols - 1) / cols;
        LinearLayout box = Ui.vbox(this);
        box.setBackgroundColor(Ui.BG);
        box.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(12));
        TextView t = Ui.text(this, title, 16, Ui.SUB2, true);
        t.setSingleLine(true);
        box.addView(t, new LinearLayout.LayoutParams(-1, -2));
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                final int k = r * cols + c;
                View cell;
                if (k < n) {
                    boolean close = acts.get(k) == null;
                    Button b = close ? Ui.outline(this, labels.get(k), Ui.SUB2, null) : Ui.secondary(this, labels.get(k), null);
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            d.dismiss();
                            Runnable a = acts.get(k);
                            if (a != null) a.run();
                        }
                    });
                    b.setTextSize(land ? 16 : 17);
                    b.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
                    cell = b;
                } else {
                    cell = new View(this);
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
                if (c > 0) lp.leftMargin = Ui.dp(8);
                row.addView(cell, lp);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, 0, 1);
            rp.topMargin = Ui.dp(8);
            box.addView(row, rp);
        }
        Ui.tidy(box);
        return box;
    }

    private void startNewGame() {
        game.newGame();
        game.save(prefs);
        lastCall = null;
        refreshLive();
        Toast.makeText(this, game.gameNo + "경기를 새로 시작해요", Toast.LENGTH_SHORT).show();
        if (screen == SCR_LIVE) playBall();
    }

    private void setDebug(boolean on) {
        debugOn = on;
        prefs.edit().putBoolean("debug", debugOn).apply();
        detector.debugOn = debugOn;
        if (overlay != null) {
            overlay.debugOn = debugOn;
            overlay.invalidate();
        }
    }

    private void setCallVoice(boolean on) {
        callVoice = on;
        prefs.edit().putBoolean("callVoice", callVoice).apply();
    }

    private void setVoice(boolean on) {
        voiceOn = on;
        prefs.edit().putBoolean("voice", voiceOn).apply();
        updateTopButtons();
    }

    private void updateColorUi() {
        if (colorStatus == null) return;
        if (detector.colorOn) {
            SpannableStringBuilder sb = new SpannableStringBuilder("● ");
            sb.setSpan(new ForegroundColorSpan(yuvToRgb(detector.ballY, detector.ballU, detector.ballV)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append("이 색을 공 찾는 데 참고해요 (안 맞아도 버리지 않아요)");
            colorStatus.setText(sb);
            colorBtn.setText("공 색 끄기");
        } else {
            colorStatus.setText("꺼짐 · 공을 존 근처에 들고 버튼을 누른 뒤 화면에서 공을 누르면 그 색을 참고해요. 방 안에 없는 밝은 색 공일수록 도움이 돼요.");
            colorBtn.setText("공 색 알려 주기");
        }
        if (ignoreStatus != null) {
            int n = detector.ignoreCount();
            if (n == 0) {
                ignoreStatus.setText("없음 · 글러브를 존 근처에 들고 화면에서 누르면 그 색은 공으로 안 봐요. 최대 4개.");
            } else {
                SpannableStringBuilder sb = new SpannableStringBuilder();
                for (int k = 0; k < n; k++) {
                    int[] c = detector.ignoreColor(k);
                    int at = sb.length();
                    sb.append("● ");
                    sb.setSpan(new ForegroundColorSpan(yuvToRgb(c[0], c[1], c[2])), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                sb.append(n + "개 색은 공으로 안 봐요");
                ignoreStatus.setText(sb);
            }
            ignoreClearBtn.setEnabled(n > 0);
            ignoreClearBtn.setAlpha(n > 0 ? 1f : 0.4f);
        }
    }

    @Override
    public int entrySide() {
        return prefs.getInt("entry_" + cam, "floor".equals(cam) || CAM_OVER.equals(cam) ? 1 : 0);
    }

    private void saveIgnoreColors() {
        SharedPreferences.Editor e = prefs.edit();
        int n = detector.ignoreCount();
        e.putInt("ignN", n);
        for (int k = 0; k < n; k++) {
            int[] c = detector.ignoreColor(k);
            e.putInt("ignY" + k, c[0]).putInt("ignU" + k, c[1]).putInt("ignV" + k, c[2]);
        }
        e.apply();
    }

    private static int yuvToRgb(int y, int u, int v) {
        float yf = y, uf = u - 128, vf = v - 128;
        int r = clamp((int) (yf + 1.402f * vf));
        int g = clamp((int) (yf - 0.344f * uf - 0.714f * vf));
        int b = clamp((int) (yf + 1.772f * uf));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private void setSampling(boolean on) {
        setSampling(on, false);
    }

    private void setSampling(boolean on, boolean ignore) {
        overlay.sampling = on;
        overlay.samplingIgnore = on && ignore;
        overlay.invalidate();
    }

    @Override
    public void onSampleTap(float x, float y) {
        boolean ignore = overlay.samplingIgnore;
        setSampling(false);
        boolean ready = camera != null && camera.mapReady();
        PointF b = ready ? camera.toBuf(x, y) : null;
        if (b == null || b.x < 0 || b.y < 0 || b.x > 1 || b.y > 1) {
            if (sampleMode >= 0) {
                setSampling(true, ignore);
                Toast.makeText(this, "카메라 화면 안을 눌러 주세요", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (ignore) detector.requestIgnoreSample(b.x, b.y);
        else detector.requestSample(b.x, b.y);
    }

    @Override
    public void onIgnoreSampled(int n) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                saveIgnoreColors();
                updateColorUi();
                Toast.makeText(MainActivity.this, "이 색은 공으로 보지 않을게요", Toast.LENGTH_SHORT).show();
                endColorPick();
            }
        });
    }

    @Override
    public void onColorSampled(int y, int u, int v) {
        prefs.edit().putBoolean("colorOn", true).putInt("ballY", y).putInt("ballU", u).putInt("ballV", v).apply();
        ui.post(new Runnable() {
            @Override
            public void run() {
                updateColorUi();
                if (sampleMode >= 0) Toast.makeText(MainActivity.this, "이 색을 공 찾는 데 참고할게요", Toast.LENGTH_SHORT).show();
                endColorPick();
            }
        });
    }

    // ---------------------------------------------------------------- score board (play mode)

    private void buildBoard(boolean land) {
        board.removeAllViews();
        if (auxMode) {
            inningText = null;
            buildAuxBoard(land);
            return;
        }
        FrameLayout.LayoutParams bp;
        // everything on the board has to fit without scrolling: size the count to the room left
        float dens = getResources().getDisplayMetrics().density;
        float screenH = getResources().getDisplayMetrics().heightPixels / dens;
        float topH = Math.max(46, topBar.getHeight() / dens);
        float scale;
        if (land) {
            bp = new FrameLayout.LayoutParams(Ui.dp(270), -2, Gravity.END | Gravity.BOTTOM);
            bp.rightMargin = Ui.dp(8);
            bp.topMargin = Math.round((topH + 6) * dens);
            bp.bottomMargin = Ui.dp(8);
            // room = screen - top bar - margins - (texts + buttons + padding ~ 170dp)
            scale = (screenH - topH - 14 - 170) / 90f;
        } else {
            bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            bp.leftMargin = bp.rightMargin = bp.bottomMargin = Ui.dp(8);
            // leave at least half the screen for the camera picture
            scale = (screenH * 0.48f - 170) / 90f;
        }
        scale = Math.max(0.7f, Math.min(1.3f, scale));
        board.setLayoutParams(bp);
        board.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));

        inningText = Ui.text(this, "", 13, Ui.SUB2, true);
        inningText.setSingleLine(true);
        board.addView(inningText);
        countView = new BoardViews.CountView(this);
        countView.scale = scale;
        // 1.4.0: the last pitch's speed beside the count
        LinearLayout cr = new LinearLayout(this);
        cr.setOrientation(LinearLayout.HORIZONTAL);
        cr.setGravity(Gravity.CENTER_VERTICAL);
        cr.addView(countView, new LinearLayout.LayoutParams(-2, -2));
        speedBig = Ui.text(this, "", Math.round(30 * scale), Ui.YELLOW, true);
        speedBig.setGravity(Gravity.CENTER);
        speedBig.setIncludeFontPadding(false);
        speedBig.setLineSpacing(0, 0.95f);
        speedBig.setMinWidth(Ui.dp(64));
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-2, -2);
        sbp.leftMargin = Ui.dp(14);
        cr.addView(speedBig, sbp);
        LinearLayout.LayoutParams cp = Ui.lpTop(-2, -2, 6);
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        board.addView(cr, cp);
        // 0.8.4: the pitch count is big; the rest of today's numbers are one small line beside it
        LinearLayout pr = new LinearLayout(this);
        pr.setOrientation(LinearLayout.HORIZONTAL);
        pr.setGravity(Gravity.CENTER_VERTICAL);
        pitchBig = Ui.text(this, "", Math.round(24 * scale), Ui.TEXT, true);
        pitchBig.setSingleLine(true);
        pitchBig.setIncludeFontPadding(false);
        pr.addView(pitchBig, new LinearLayout.LayoutParams(-2, -2));
        totalsText = Ui.text(this, "", 12, Ui.SUB2, false);
        totalsText.setSingleLine(false); // 1.3.0: lying down the board is narrow, so up to two lines
        totalsText.setMaxLines(2);
        totalsText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1);
        tlp.leftMargin = Ui.dp(10);
        pr.addView(totalsText, tlp);
        board.addView(pr, Ui.lpTop(-1, -2, 6));

        Button s = Ui.primary(this, "스트라이크 넣기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addPitch(true, Float.NaN, Float.NaN, false);
            }
        });
        Button b = Ui.outline(this, "볼 넣기", Ui.GREEN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addPitch(false, Float.NaN, Float.NaN, false);
            }
        });
        fixBtn = Ui.secondary(this, "판정 바꾸기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                flipLastCall();
            }
        });
        fixBtn.setContentDescription("마지막 공 판정 바꾸기");
        delBtn = Ui.secondary(this, "마지막 공 지우기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                removeLastCall();
            }
        });
        Button[] all = {s, b, fixBtn, delBtn};
        for (Button x : all) {
            x.setTextSize(14);
            x.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        }
        s.setContentDescription("스트라이크 직접 넣기");
        b.setContentDescription("볼 직접 넣기");
        board.addView(Ui.row(this, 6, s, b), Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        board.addView(Ui.row(this, 6, fixBtn, delBtn), Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        // 1.4.8: the judged height moved by hand for this game (back to 0 at a new game)
        Button down = Ui.secondary(this, "▼ 낮추기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                nudgeHeight(-1);
            }
        });
        Button up = Ui.secondary(this, "▲ 높이기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                nudgeHeight(1);
            }
        });
        down.setTextSize(13);
        up.setTextSize(13);
        down.setContentDescription("판정 높이 반 칸 낮추기");
        up.setContentDescription("판정 높이 반 칸 높이기");
        if (land) {
            // lying down the board has no room for another row: the two height buttons join the row above
            // and what is set shows on the line of totals
            heightTv = null;
            heightDown = down;
            heightUp = up;
            down.setText("▼");
            up.setText("▲");
            LinearLayout r2 = (LinearLayout) fixBtn.getParent();
            fixBtn.setText("판정 바꾸기");
            delBtn.setText("공 지우기");
            for (Button x : new Button[]{fixBtn, delBtn, down, up}) {
                x.setTextSize(12);
                x.setPadding(Ui.dp(2), 0, Ui.dp(2), 0);
            }
            r2.addView(down, new LinearLayout.LayoutParams(Ui.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
            r2.addView(up, new LinearLayout.LayoutParams(Ui.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
            ((LinearLayout.LayoutParams) fixBtn.getLayoutParams()).setMargins(0, 0, 0, 0);
            for (int i = 1; i < 4; i++) ((LinearLayout.LayoutParams) r2.getChildAt(i).getLayoutParams()).leftMargin = Ui.dp(4);
            showHeightAdj();
            Ui.tidy(board);
            return;
        }
        heightDown = heightUp = null;
        heightTv = Ui.text(this, "", 12, Ui.SUB2, true);
        heightTv.setGravity(Gravity.CENTER);
        heightTv.setMaxLines(2);
        LinearLayout hr = new LinearLayout(this);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        hr.addView(down, Ui.weight(1, 0));
        hr.addView(heightTv, Ui.weight(1, 6));
        hr.addView(up, Ui.weight(1, 6));
        board.addView(hr, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
        showHeightAdj();
        Ui.tidy(board);
    }

    private void showHeightAdj() {
        int a = Math.abs(heightAdj);
        String amt = a == 0 ? "" : (a / 2 > 0 ? (a / 2) + (a % 2 == 1 ? "칸 반" : "칸") : "반 칸");
        if (heightTv == null) {
            // lying down the two buttons say how far it is moved
            if (heightDown != null) {
                String sh = a / 2 > 0 ? (a / 2) + (a % 2 == 1 ? "½" : "") : "½";
                heightDown.setText(heightAdj < 0 ? "▼" + sh : "▼");
                heightUp.setText(heightAdj > 0 ? "▲" + sh : "▲");
                heightDown.setTextColor(heightAdj < 0 ? Ui.YELLOW : Ui.TEXT);
                heightUp.setTextColor(heightAdj > 0 ? Ui.YELLOW : Ui.TEXT);
            }
            return;
        }
        heightTv.setText(heightAdj == 0 ? "판정 높이\n그대로" : "판정 높이\n" + amt + (heightAdj < 0 ? " 낮춤" : " 높임"));
        heightTv.setTextColor(heightAdj == 0 ? Ui.SUB2 : Ui.YELLOW);
    }

    /**
     * 1.4.8: moves the zone up or down by half an ABS cell (a sixth of its height) for this game only. The judging
     * itself is the same; it is only done on the moved box. A new game, or setting the zone again, starts from 0.
     */
    private void nudgeHeight(int d) {
        if (d != 0 && Math.abs(heightAdj + d) > 6) {
            toast("더는 못 움직여요 (위아래 3칸까지)");
            return;
        }
        float[] before = zone == null ? null : zone.clone();
        if (!moveZone(d)) {
            if (d != 0) toast("존이 아직 없어요");
            return;
        }
        if (heightAdj == 0) zoneBase = before;
        heightAdj += d;
        if (heightAdj == 0 && zoneBase != null) {
            zone = zoneBase.clone(); // exactly back where it was set
            pushZoneToDetector();
        }
        heightAdjGame = game.gameNo;
        showHeightAdj();
    }

    private boolean moveZone(int halfCells) {
        RectF z = zoneOnView();
        if (z == null || camera == null || !camera.mapReady()) return false;
        if (halfCells == 0) return true;
        z.offset(0, -halfCells * z.height() / 6f);
        PointF a = camera.toBuf(z.left, z.top);
        PointF b = camera.toBuf(z.right, z.bottom);
        PointF fa = camera.bufToField(Math.min(a.x, b.x), Math.min(a.y, b.y));
        PointF fb = camera.bufToField(Math.max(a.x, b.x), Math.max(a.y, b.y));
        zone = new float[]{fa.x, fa.y, fb.x, fb.y};
        pushZoneToDetector();
        if (overlay != null) overlay.invalidate();
        return true;
    }

    private void refreshLive() {
        if (inningText == null || screen != SCR_LIVE) return;
        if (heightAdj != 0 && heightAdjGame != game.gameNo && zoneBase != null) {
            zone = zoneBase.clone(); // 1.4.8: a new game starts from the zone as it was set
            pushZoneToDetector();
            heightAdj = 0;
            showHeightAdj();
            toast("새 경기라 판정 높이를 처음대로 돌렸어요");
        }
        List<Game.Pitch> cur = game.current();
        Game.Tally t = Game.tally(cur);
        inningText.setText(game.gameNo + "경기 · " + t.inning + "회 · " + (t.events.size() + 1) + "번째 타석");
        countView.set(t.b, t.s, t.o);
        String ratio = t.total > 0 ? Math.round(t.strikes * 100f / t.total) + "%" : "-";
        pitchBig.setText("투구 " + t.total);
        int abN = cur.size() - Math.min(t.curStart, cur.size());
        totalsText.setText("이 타석 " + abN + "구 · 스트라이크 " + ratio + " · 삼진 " + t.k + " · 볼넷 " + t.bb);
        refreshSpeedBig();
        boolean any = !cur.isEmpty();
        fixBtn.setEnabled(any);
        fixBtn.setAlpha(any ? 1f : 0.45f);
        delBtn.setEnabled(any);
        delBtn.setAlpha(any ? 1f : 0.45f);
        overlay.invalidate();
    }

    @Override
    public List<Game.Pitch> currentAtBat() {
        List<Game.Pitch> cur = game.current();
        return new ArrayList<Game.Pitch>(cur.subList(shownStart(cur), cur.size()));
    }

    /**
     * First pitch whose dot is shown: the at-bat going on, or, right after a strikeout or a walk,
     * the at-bat that just ended for a few seconds, so its last dot can be seen (0.8.0 test: it vanished
     * at once). 0.8.4: after that the board starts fresh for the next batter (before, the old dots
     * stayed until the next pitch).
     */
    private int shownStart(List<Game.Pitch> cur) {
        int n = cur.size();
        Game.Tally t = Game.tally(cur);
        if (n > 0 && t.curStart >= n && SystemClock.uptimeMillis() - lastAddAt < AT_BAT_HOLD_MS) {
            return Math.min(Game.tally(cur.subList(0, n - 1)).curStart, n);
        }
        return Math.min(t.curStart, n);
    }

    private static final long AT_BAT_HOLD_MS = 3000;

    private final Runnable freshBoard = new Runnable() {
        @Override
        public void run() {
            if (screen == SCR_LIVE) refreshLive();
            if (overlay != null) overlay.invalidate();
        }
    };

    private void updateChip() {
        if (chip == null) return;
        String what;
        int color = Ui.TEXT;
        if (screen == SCR_ZONE) {
            what = sampleMode == 1 ? "무시할 색 추가" : sampleMode == 0 ? "공 색 잡기"
                    : auxMode ? "보조 카메라 · 존 맞추는 중" : "카메라: " + CAM_SHORT[camIndex()] + " ▾";
        } else if (paused) {
            what = "멈춤";
            color = Ui.YELLOW;
        } else {
            switch (detState) {
                case BallDetector.ST_TRACKING: what = "공 보는 중"; color = Ui.YELLOW; break;
                case BallDetector.ST_REST: what = "다음 공 준비 중"; break;
                case BallDetector.ST_READY: what = "투구 기다리는 중"; color = Ui.GREEN; break;
                case BallDetector.ST_WAIT_BUTTON: what = "투구 시작 버튼을 눌러 주세요"; break;
                case BallDetector.ST_ARMED:
                    what = String.format(Locale.KOREA, "공 기다리는 중 %.0f초", Math.ceil(detector.armLeft));
                    color = Ui.GREEN;
                    break;
                case BallDetector.ST_SHAKY: what = "폰이 흔들려요"; color = Ui.RED; break;
                case BallDetector.ST_MOVED: what = "카메라가 움직였어요 · 판정 멈춤"; color = Ui.RED; break;
                default: what = "카메라 준비 중"; break;
            }
        }
        boolean diag = Ui.diagOn(this); // 1.4.8: the checking words only when asked for
        if (diag && screen == SCR_LIVE && !paused && lastReject != null && SystemClock.uptimeMillis() < rejectUntil
                && detState != BallDetector.ST_TRACKING && detState != BallDetector.ST_SHAKY && detState != BallDetector.ST_MOVED) {
            what = "버림: " + lastReject;
            color = Ui.SUB2;
        }
        if (testLog != null) {
            long sec = (System.currentTimeMillis() - testLog.startedAt) / 1000;
            what = String.format(Locale.KOREA, "● 녹화 %d:%02d · ", sec / 60, sec % 60) + what;
        }
        chipWhat = what;
        chipColor = color;
        chip.setText(what);
        // 1.3.5: the frames that really arrive; with 120 asked for, whether that mode is on
        // 1.4.3: on one line at the top of the picture: mode · frames · heat · links
        String f;
        String reason = null;
        String starting = camera != null ? camera.startingNote() : null;
        if (starting != null) f = starting;
        else if (fps <= 0) f = isCamScreen() ? "카메라 화면 기다리는 중" : "";
        else if (!hs120) f = "보통 " + Math.round(fps) + "fps";
        else if (hsLive && camera != null && camera.highSpeedActive()) {
            float cf = camera.cameraFps();
            int lost = camera.lostPerSecond();
            f = "고속 " + camera.highSpeedFps() + (cf > 0 ? " · 받음 " + Math.round(cf) : "") + " · 처리 " + Math.round(fps) + "fps"
                    + (lost > 0 ? " · 놓침 " + lost + "/초" : "");
        } else {
            reason = camera != null ? camera.normalReason() : null;
            f = "보통 " + Math.round(fps) + "fps · 고속 안 됨" + (reason != null ? ": " + reason : "");
        }
        if (camera != null && f.length() > 0 && (reason == null || !reason.contains("뜨거"))) f += camera.thermalNote();
        if (remote != null && remote.viewerConnected()) f += (f.length() > 0 ? " · " : "") + "다른 폰 연결됨";
        if (auxOn && !auxMode && remote != null) f += (f.length() > 0 ? " · " : "") + (remote.auxConnected() ? "옆 카메라 연결됨" : "옆 카메라 없음");
        if (debugChipF != null) f = debugChipF;
        if (!diag && debugChipF == null) {
            // 1.4.8: off: only what the user can act on (the fast camera failing, a side camera missing)
            String g = "";
            if (starting != null) g = starting;
            else if (hs120 && f.contains("고속 안 됨")) g = "고속 안 됨";
            if (auxOn && !auxMode && remote != null && !remote.auxConnected()) g += (g.length() > 0 ? " · " : "") + "옆 카메라 없음";
            f = g;
        }
        if (infoLine != null) {
            if (!f.equals(infoShown)) {
                infoShown = f;
                infoLine.setText(f);
            }
            int iv = f.length() == 0 || !isCamScreen() ? View.GONE : View.VISIBLE;
            if (infoRow.getVisibility() != iv) infoRow.setVisibility(iv);
            boolean retry = hs120 && !auxMode && (f.contains("고속 안 됨"));
            int rv = retry ? View.VISIBLE : View.GONE;
            if (hsRetryBtn.getVisibility() != rv) hsRetryBtn.setVisibility(rv);
        }
        chip.setTextColor(color);
    }

    // ---------------------------------------------------------------- pitches

    private void addPitch(boolean strike, float nx, float ny, boolean est) {
        addPitch(strike, nx, ny, est, null);
    }

    private void addPitch(boolean strike, float nx, float ny, boolean est, String note) {
        Game.Pitch p = new Game.Pitch();
        p.strike = strike;
        p.est = est;
        p.nx = nx;
        p.ny = ny;
        // 1.4.0: the speed timed for this pitch (none for one typed in by hand)
        p.kmh = Float.isNaN(nx) ? Float.NaN : nextKmh;
        nextKmh = Float.NaN;
        lastKmh = p.kmh;
        Game.Call c = game.add(p);
        if (voiceOn && voice != null && VoicePanel.fxOn(prefs)) voice.fx(Voice.FX_MITT); // 1.2.3
        lastAddAt = SystemClock.uptimeMillis();
        ui.removeCallbacks(freshBoard);
        ui.postDelayed(freshBoard, AT_BAT_HOLD_MS + 50);
        if (note != null) c = new Game.Call(c.text, (c.sub == null ? "" : c.sub + " · ") + note, c.color, c.say);
        if (est) c = new Game.Call(c.text, (c.sub == null ? "" : c.sub + " · ") + "추정 (공이 잠깐 보임)", c.color, c.say);
        if (speedOn && !Float.isNaN(nx)) {
            String sp = speedText(p.kmh, true);
            if (!sp.isEmpty()) c = new Game.Call(c.text, (c.sub == null ? "" : c.sub + " · ") + "약 " + sp, c.color, c.say);
        }
        game.save(prefs);
        announce(c);
        refreshLive();
    }

    private void announce(Game.Call c) {
        lastCall = c;
        callId++;
        SpannableStringBuilder sb = new SpannableStringBuilder(c.text);
        sb.setSpan(new android.text.style.AbsoluteSizeSpan(Ui.dp(40)), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (c.sub != null) {
            int st = sb.length();
            sb.append("\n").append(c.sub);
            sb.setSpan(new android.text.style.AbsoluteSizeSpan(Ui.dp(14)), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ForegroundColorSpan(Ui.TEXT), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        callView.setText(sb);
        callView.setTextColor(c.color);
        callView.setBackground(Ui.round(0xE00E1116, c.color, 16, 2));
        placeCall();
        callView.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideCall);
        ui.postDelayed(hideCall, 1800);
        if (voiceOn && c.say != null) speak(c);
    }

    // put the call card next to the strike zone, never over it, so the pitch dots stay visible.
    // Only the camera picture counts as free room: the count board (right in landscape, bottom in
    // portrait) and the top bar are not (0.7.2 test: the card sat half over the count).
    private void placeCall() {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) callView.getLayoutParams();
        RectF z0 = zoneOnView();
        int fw = camFrame.getWidth(), fh = camFrame.getHeight();
        // the picture's area inside camFrame (zone coordinates are relative to the picture view)
        int px0 = texture.getLeft(), py0 = texture.getTop(), px1 = texture.getRight(), py1 = texture.getBottom();
        if (px1 <= px0 || py1 <= py0) {
            px0 = 0;
            py0 = 0;
            px1 = fw;
            py1 = fh;
        }
        int top = py0;
        if (topBar != null && topBar.getVisibility() == View.VISIBLE) top = Math.max(top, topBar.getBottom());
        if (board != null && board.getVisibility() == View.VISIBLE && screen == SCR_LIVE) {
            if (landscape()) px1 = Math.min(px1, board.getLeft());
            else py1 = Math.min(py1, board.getTop());
        }
        int gap = Ui.dp(12), edge = Ui.dp(8);
        int lb = px0;
        if (z0 == null || fw <= 0 || fh <= 0 || px1 - px0 < Ui.dp(80)) {
            lp.gravity = Gravity.TOP | Gravity.START;
            callView.measure(View.MeasureSpec.makeMeasureSpec(Math.max(1, px1 - px0), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(Math.max(1, fh), View.MeasureSpec.AT_MOST));
            lp.leftMargin = Math.max(0, px0 + (px1 - px0 - callView.getMeasuredWidth()) / 2);
            lp.topMargin = top + edge;
            callView.setLayoutParams(lp);
            return;
        }
        RectF z = new RectF(z0.left + px0, z0.top + py0, z0.right + px0, z0.bottom + py0);
        callView.measure(View.MeasureSpec.makeMeasureSpec(px1 - px0, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(Math.max(1, py1 - top), View.MeasureSpec.AT_MOST));
        int cw = callView.getMeasuredWidth(), ch = callView.getMeasuredHeight();
        float left = z.left - lb, right = px1 - z.right, above = z.top - top, below = py1 - z.bottom;
        int x, y;
        if (Math.max(left, right) >= cw + gap + edge) {
            // beside the zone, on the roomier side, level with it
            x = right >= left ? Math.round(z.right + gap) : Math.round(z.left - gap - cw);
            y = Math.round(z.centerY() - ch / 2f);
        } else if (Math.max(above, below) >= ch + gap + edge) {
            x = Math.round(z.centerX() - cw / 2f);
            y = below >= above ? Math.round(z.bottom + gap) : Math.round(z.top - gap - ch);
        } else {
            // no free side: the corner of the picture farthest from the zone
            x = z.centerX() > (px0 + px1) / 2f ? lb + edge : px1 - cw - edge;
            y = z.centerY() > (top + py1) / 2f ? top + edge : py1 - ch - edge;
        }
        x = Math.max(lb + edge, Math.min(px1 - cw - edge, x));
        y = Math.max(top + edge, Math.min(py1 - ch - edge, y));
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = x;
        lp.topMargin = y;
        callView.setLayoutParams(lp);
    }

    private void speak(Game.Call c) {
        // 1.4.0: the crowd cheers a strikeout
        if (c.text != null && c.text.startsWith("삼진") && voiceOn && voice != null && VoicePanel.fxOn(prefs))
            voice.fx(Voice.FX_CROWD, 0.8f);
        if (callVoice) {
            // 1.2.3: the user's own sounds for these words, or the phone's voice reading the same line as before
            if (voice != null && voice.say(c.say, callKeys(c))) return;
            if (ttsReady) {
                Bundle b = new Bundle();
                b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
                tts.speak(c.say, TextToSpeech.QUEUE_FLUSH, b, "call");
                return;
            }
        }
        beep(c.color == Ui.YELLOW || c.color == Ui.RED ? ToneGenerator.TONE_PROP_BEEP2 : ToneGenerator.TONE_PROP_BEEP, 300);
    }

    /** The words of a call, for the 음성 tab's sounds ("#..." is read by the phone's voice). */
    private static String[] callKeys(Game.Call c) {
        if (c.say == null) return null;
        List<String> k = new ArrayList<String>();
        if (c.say.startsWith("판정 변경")) k.add("#판정 변경");
        if (c.text.startsWith("삼진")) {
            k.add("so");
            if (c.say.contains("쓰리 아웃")) k.add("change");
        } else if (c.text.startsWith("볼넷")) k.add("bb");
        else if (c.text.startsWith("스트라이크")) k.add("strike");
        else if (c.text.startsWith("볼")) k.add("ball");
        else return null;
        return k.toArray(new String[0]);
    }

    /** 1.2.3: 플레이볼 when judging starts on a game with no pitches yet. */
    private void playBall() {
        if (voiceOn && callVoice && voice != null && game.current().isEmpty()) voice.say("플레이볼!", "playball");
    }

    private void beep(int toneType, int ms) {
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
            tone.startTone(toneType, ms);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS) return;
        int r = tts.setLanguage(Locale.KOREAN);
        ttsReady = r >= TextToSpeech.LANG_AVAILABLE;
        if (ttsReady) {
            tts.setSpeechRate(1.05f);
            tts.setPitch(1.15f);
        }
    }

    // ---------------------------------------------------------------- corrections (board, second phone)

    /** 직전 판정 취소: the last call the other way round (strike <-> ball), count worked out again. */
    private void flipLastCall() {
        Game.Call c = game.flipLast();
        if (c == null) return;
        game.save(prefs);
        announce(c);
        refreshLive();
    }

    /** 오동작 취소: the last pitch was not a real pitch, so it leaves the count and the record. */
    private void removeLastCall() {
        if (!game.removeLast()) return;
        game.save(prefs);
        announce(new Game.Call("지웠어요", "마지막 공을 뺐어요", Ui.SUB2, null));
        refreshLive();
    }

    // ---------------------------------------------------------------- debug view


    @Override
    public void onLog(String line) {
        TestLog l = testLog;
        if (l != null) l.line(line);
    }

    @Override
    public void onRejected(final String why) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                lastReject = why;
                rejectUntil = SystemClock.uptimeMillis() + 2500;
                updateChip();
                ui.removeCallbacks(chipRefresh);
                ui.postDelayed(chipRefresh, 2600);
            }
        });
    }

    private final Runnable chipRefresh = new Runnable() {
        @Override
        public void run() {
            updateChip();
        }
    };

    // ---------------------------------------------------------------- test recording

    /** Start or stop the test recording: camera clips plus a log of what the detector saw. */
    private void toggleTestRec() {
        if (testLog != null) {
            if (camera != null && camera.isRecording()) {
                camera.stopRecording();
            } else {
                onTestRecStopped(null);
            }
            return;
        }
        if (screen != SCR_LIVE || camera == null || !camera.mapReady()) {
            toast("판정 화면에서 켤 수 있어요");
            return;
        }
        try {
            testLog = new TestLog(this, this, recHeader());
        } catch (Exception e) {
            testLog = null;
            toast("녹화 폴더를 만들지 못했어요");
            return;
        }
        detector.logOn = true;
        camera.startRecording(testLog);
        ui.removeCallbacks(recTick);
        ui.post(recTick);
        speak("판정 녹화를 시작해요");
        updateChip();
    }

    private final Runnable recTick = new Runnable() {
        @Override
        public void run() {
            if (testLog == null) return;
            updateChip();
            ui.postDelayed(this, 1000);
        }
    };

    private String recHeader() {
        StringBuilder sb = new StringBuilder("{\"ev\":\"start\"");
        sb.append(",\"app\":").append(RemoteServer.q(updater.currentVersion()));
        sb.append(",\"phone\":").append(RemoteServer.q(Build.MANUFACTURER + " " + Build.MODEL + " Android " + Build.VERSION.RELEASE));
        sb.append(",\"cam\":").append(RemoteServer.q(cam));
        sb.append(",\"wall\":").append(System.currentTimeMillis());
        sb.append(",\"boot\":").append(SystemClock.elapsedRealtimeNanos());
        sb.append(",\"lastFrame\":").append(camera.lastFrameTs());
        Size a = camera.analysisSize();
        if (a != null) sb.append(",\"analysis\":[").append(a.getWidth()).append(',').append(a.getHeight()).append(']');
        sb.append(",\"sensorDeg\":").append(camera.sensorOrientation());
        sb.append(",\"rot\":").append(camera.rot);
        sb.append(",\"display\":").append(getWindowManager().getDefaultDisplay().getRotation() * 90);
        sb.append(",\"land\":").append(getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
        sb.append(",\"fpsTarget\":").append(camera.targetFps());
        sb.append(",\"fpsNow\":").append(Math.round(fps));
        float[] c = camera.crop();
        sb.append(String.format(Locale.US, ",\"crop\":[%.4f,%.4f,%.4f,%.4f]", c[0], c[1], c[2], c[3]));
        if (zone != null) sb.append(String.format(Locale.US, ",\"zoneField\":[%.4f,%.4f,%.4f,%.4f]", zone[0], zone[1], zone[2], zone[3]));
        sb.append(",\"entrySide\":").append(prefs.getInt("entry_" + cam, "pitcher".equals(cam) ? 0 : 1));
        sb.append(',').append(detector.settingsJson());
        sb.append(",\"units\":\"zone, c[x,y], at, u,v: 0..1 of the analysed picture (same as the video); t: camera timestamp ns\"");
        sb.append(",\"c\":\"x,y,pixels,boxW,boxH,fgPixels,ballColour,ignoreColour,ballLike\"");
        return sb.append('}').toString();
    }

    @Override
    public void onTestRecClip(int index) {
        if (index > 1) toast("녹화 " + index + "번째 조각 시작");
    }

    @Override
    public void onTestRecStopped(String error) {
        TestLog l = testLog;
        testLog = null;
        detector.logOn = false;
        if (l != null) l.close();
        ui.removeCallbacks(recTick);
        updateChip();
        if (error != null) {
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("판정 녹화")
                    .setMessage(error + "\n판정 기록은 남아 있어서 보내기는 할 수 있어요.")
                    .setPositiveButton("확인", null)
                    .show();
        } else if (l != null) {
            speak("판정 녹화를 끝냈어요");
            toast("판정 녹화 저장됨 · 메뉴의 '판정 녹화 보내기'로 보낼 수 있어요");
        }
    }

    private void speak(String text) {
        if (voiceOn && ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rec");
    }

    private void toast(String text) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
    }

    /** List the recordings on the phone: tap one to send it, or delete them. */
    private void showRecordings() {
        final List<File> recs = TestLog.recordings(this);
        if (recs.isEmpty()) {
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("판정 녹화 보내기")
                    .setMessage("아직 판정 녹화가 없어요. 판정 화면 메뉴나 리모컨의 '판정 녹화'로 먼저 찍어 주세요.")
                    .setPositiveButton("확인", null)
                    .show();
            return;
        }
        String[] items = new String[recs.size()];
        for (int i = 0; i < recs.size(); i++) {
            File r = recs.get(i);
            boolean now = testLog != null && testLog.dir.equals(r);
            items[i] = TestLog.label(r) + " · 영상 " + TestLog.clipCount(r) + "개 · "
                    + String.format(Locale.KOREA, "%.1fMB", TestLog.size(r) / 1048576f) + (now ? " (녹화 중)" : "");
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("보낼 판정 녹화 고르기")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        File r = recs.get(which);
                        if (testLog != null && testLog.dir.equals(r)) {
                            toast("녹화를 먼저 끝내 주세요");
                            return;
                        }
                        exportRecording(r);
                    }
                })
                .setNeutralButton("모두 지우기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        confirmDeleteRecordings(recs);
                    }
                })
                .setNegativeButton("닫기", null)
                .show();
    }

    private void confirmDeleteRecordings(final List<File> recs) {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("판정 녹화 모두 지우기")
                .setMessage("폰에 있는 판정 녹화 " + recs.size() + "개를 지워요. 되돌릴 수 없어요.")
                .setPositiveButton("지우기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        for (File r : recs) {
                            if (testLog != null && testLog.dir.equals(r)) continue;
                            TestLog.delete(r);
                        }
                        if (screen == SCR_START) showStart();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    /** Pack the recording into zip(s) under 28 MB each, then open the share sheet. */
    private void exportRecording(final File rec) {
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK);
        pd.setMessage("묶는 중…");
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<File> zips = null;
                try {
                    zips = TestLog.makeZips(MainActivity.this, rec);
                } catch (Exception ignored) {
                }
                final List<File> done = zips;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            pd.dismiss();
                        } catch (Exception ignored) {
                        }
                        if (done == null || done.isEmpty()) {
                            toast("묶지 못했어요");
                            return;
                        }
                        share(done);
                    }
                });
            }
        }, "w2-zip").start();
    }

    /** 1.4.20: the latest version's download page, for another phone (KakaoTalk, messages, mail ...) */
    private void shareLatest() {
        String url = "https://github.com/c82love/W2-Pitch-Releases/releases/latest";
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "W2-Ballpark 최신 버전");
        i.putExtra(Intent.EXTRA_TEXT, "W2-Ballpark 최신 버전 받기\n" + url
                + "\n처음 설치할 때는 '출처를 알 수 없는 앱' 설치를 허용해 주세요.");
        try {
            startActivity(Intent.createChooser(i, "최신 버전 링크 보내기"));
        } catch (Exception e) {
            Toast.makeText(this, "보낼 수 있는 앱이 없어요", Toast.LENGTH_SHORT).show();
        }
    }

    private void share(List<File> zips) {
        ArrayList<Uri> uris = new ArrayList<Uri>();
        for (File z : zips) uris.add(ApkProvider.exportUri(z));
        Intent i;
        if (uris.size() == 1) {
            i = new Intent(Intent.ACTION_SEND);
            i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            i = new Intent(Intent.ACTION_SEND_MULTIPLE);
            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_SUBJECT, "W2-Ballpark 판정 녹화");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // the share sheet passes the read permission on to the app the user picks
        android.content.ClipData cd = android.content.ClipData.newRawUri("zip", uris.get(0));
        for (int k = 1; k < uris.size(); k++) cd.addItem(new android.content.ClipData.Item(uris.get(k)));
        i.setClipData(cd);
        String title = zips.size() == 1 ? "판정 녹화 보내기" : "판정 녹화 보내기 (" + zips.size() + "개로 나눴어요)";
        try {
            startActivity(Intent.createChooser(i, title));
        } catch (RuntimeException e) {
            toast("보낼 앱을 찾지 못했어요");
        }
    }

    @Override
    public void onDebug(final float[] d, final int n, final String why) {
        if (!dbgPosted.compareAndSet(false, true)) return;
        ui.post(new Runnable() {
            @Override
            public void run() {
                dbgPosted.set(false);
                if (overlay != null && screen == SCR_LIVE) overlay.showDebug(d, n, why);
            }
        });
    }

    // ---------------------------------------------------------------- camera moved

    @Override
    public void onCameraMoved(final int reason) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (screen != SCR_LIVE) return;
                movedSub.setText(reason == BallDetector.MOVED_SHAKE
                        ? "폰이 계속 흔들려서 판정을 멈췄어요. 삼각대와 폰을 확인한 뒤 존을 다시 맞춰 주세요."
                        : "처음 맞춘 화면과 많이 달라져서 판정을 멈췄어요. 삼각대가 넘어졌거나 폰이 공에 맞았는지 확인해 주세요.");
                movedPanel.setVisibility(View.VISIBLE);
                movedPanel.bringToFront();
                beep(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 400);
                if (voiceOn && ttsReady) {
                    tts.speak("카메라가 움직였어요. 존을 다시 맞춰 주세요", TextToSpeech.QUEUE_FLUSH, null, "moved");
                }
                updateChip();
            }
        });
    }

    /** The user says the phone is fine where it is: take a new reference picture and go on. */
    private void resumeAfterMove() {
        movedPanel.setVisibility(View.GONE);
        detector.restartGuard();
        updateChip();
    }

    // ---------------------------------------------------------------- second phone (viewer + remote)

    @Override
    public void onRemoteCommand(final String a) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                remoteCommand(a);
            }
        });
    }

    /**
     * Everything the phone's own buttons do, by word from the other phone (0.8.4: all of it). Only TV
     * casting, the QR code and sending a recording stay on the camera phone, because they open the
     * phone's own system screens.
     */
    private void remoteCommand(String a) {
        if (a.startsWith("o_") && a.length() == 4) {
            int v = a.charAt(3) - '0';
            switch (a.charAt(2)) {
                case 'g': setGateOn(v == 1); break;
                case 'j': setJudgeCross(v == 1); break;
                case 'w': setWatchAll(v == 1); break;
                case 'l': setLevel(v); break;
                case 'b': setButtonMode(v == 1); break;
                case 'a': setAutoZone(v == 1); break;
                case 'x': setAuxOn(v == 1); break;
                case 'c': setCallVoice(v == 1); break;
                case 'd': setDebug(v == 1); break;
                case 'v': setVoice(v == 1); break;
                case 'r': setOrient(v); break;
                case 'h': setHighSpeed(v == 1); break;
                case 'm': setCalOn(v == 1); break;
                case 'f': setFlip(v == 1); break;
                default: break;
            }
            return;
        }
        boolean cam = isCamScreen();
        switch (a) {
            case "zone":
                if (calStep == 0) navTo(1);
                return;
            case "play":
                // from the start screen or the zone screen to judging, with the zone as it is
                if (calStep == 0) navTo(2);
                return;
            case "home":
                if (calStep > 0) calCancel();
                navTo(0);
                return;
            case "zu": if (cam) nudgeZone(0, -1, 0); return;
            case "zd": if (cam) nudgeZone(0, 1, 0); return;
            case "zl": if (cam) nudgeZone(-1, 0, 0); return;
            case "zr": if (cam) nudgeZone(1, 0, 0); return;
            case "zb": if (cam) nudgeZone(0, 0, 1); return;
            case "zs": if (cam) nudgeZone(0, 0, -1); return;
            case "zi": if (screen == SCR_ZONE) zoomStep(1.25f); return;
            case "zo": if (screen == SCR_ZONE) zoomStep(1f / 1.25f); return;
            case "auto": if (screen == SCR_ZONE) runAutoZone(); return;
            case "cal": if (cam) startCal(); return;
            case "cal_shot": if (cam) calShoot(); return;
            case "cal_x": if (calStep > 0) calCancel(); return;
            default: break;
        }
        if (a.startsWith("zset_") && cam) {
            zoneFromRemote(a);
            return;
        }
        if (a.startsWith("caly_") && cam) {
            calLineFromRemote(a);
            return;
        }
        if (screen != SCR_LIVE) return;
        if ("go".equals(a) || "pause".equals(a)) {
            paused = "pause".equals(a);
            detector.paused = paused;
            updateTopButtons();
            updateChip();
        } else if ("arm".equals(a)) armPitch();
        else if ("flip".equals(a)) flipLastCall();
        else if ("undo".equals(a)) removeLastCall();
        else if ("ball".equals(a)) addPitch(false, Float.NaN, Float.NaN, false);
        else if ("strike".equals(a)) addPitch(true, Float.NaN, Float.NaN, false);
        else if ("newgame".equals(a)) startNewGame();
        else if ("resume".equals(a) && detector.isMoved()) resumeAfterMove();
        else if ("rec".equals(a)) toggleTestRec();
    }

    /**
     * 1.4.18: this phone listens all the time, so a remote or side camera phone finds it and stays connected
     * (before, it listened only while the remote window or the side camera was on). It does not listen while it
     * is itself a remote or side camera, or while it waits on the home screen as a phone used as a remote.
     */
    private void syncServer() {
        if (remote == null || !resumed) return;
        boolean client = auxMode || screen == SCR_VIEW;
        boolean remotePhone = screen == SCR_START && !auxOn && prefs.getString("client_last", null) != null;
        if (client || remotePhone) {
            if (remote.ownedBy(this) && remote.running()) remote.stop();
            ui.removeCallbacks(publish);
            return;
        }
        // this phone films and judges now: it is a camera phone, not a remote, so it doesn't reconnect as one
        if ((screen == SCR_ZONE || screen == SCR_LIVE) && prefs.getString("client_last", null) != null) prefs.edit().remove("client_last").apply();
        remote.attach(this, this, "투구 판정", "remote.html", null);
        if (!remote.running()) remote.start();
        ui.removeCallbacks(publish);
        ui.post(publish);
    }

    private final Runnable publish = new Runnable() {
        @Override
        public void run() {
            if (remote == null || !remote.running() || !remote.ownedBy(MainActivity.this)) return;
            remote.state = buildState();
            grabFrameForRemote();
            ui.postDelayed(this, 300);
        }
    };

    /** A small picture of what the camera phone shows, made only while the other phone asks for it. */
    private void grabFrameForRemote() {
        if (!remote.wantsVideo()) {
            remote.frame = null;
            return;
        }
        if (!isCamScreen() || texture == null || !texture.isAvailable() || texture.getWidth() < 10) return;
        long t = SystemClock.uptimeMillis();
        if (t - lastFrameAt < 280 || !frameBusy.compareAndSet(false, true)) return;
        lastFrameAt = t;
        int fw = remote.wantsBig() ? 960 : 360;
        int fh = Math.max(10, Math.round(fw * texture.getHeight() / (float) texture.getWidth()));
        final Bitmap bm;
        try {
            Bitmap shot = calStep == 3 ? calShotTop : calStep == 4 ? calShotBot : null;
            if (shot != null && !shot.isRecycled()) {
                // placing the glove line: the other phone sees the still picture, like this phone
                Bitmap sc = Bitmap.createScaledBitmap(shot, fw, fh, true);
                bm = sc == shot ? shot.copy(Bitmap.Config.ARGB_8888, false) : sc;
            } else {
                bm = texture.getBitmap(fw, fh);
            }
        } catch (Throwable e) {
            frameBusy.set(false);
            return;
        }
        if (bm == null) {
            frameBusy.set(false);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.io.ByteArrayOutputStream os = new java.io.ByteArrayOutputStream(24000);
                    bm.compress(Bitmap.CompressFormat.JPEG, bm.getWidth() > 500 ? 72 : 55, os);
                    remote.frame = os.toByteArray();
                } catch (Throwable ignored) {
                } finally {
                    bm.recycle();
                    frameBusy.set(false);
                }
            }
        }, "w2-frame").start();
    }

    private String buildState() {
        StringBuilder sb = new StringBuilder("{");
        boolean live = screen == SCR_LIVE;
        sb.append("\"ok\":").append(live);
        if (live) updateChip();
        sb.append(",\"st\":").append(RemoteServer.q(live ? (paused ? "멈춤" : chipWhat) : ""));
        sb.append(",\"sc\":").append(RemoteServer.color(paused ? Ui.YELLOW : chipColor));
        sb.append(",\"mv\":").append(live && detector.isMoved());
        List<Game.Pitch> cur = game.current();
        Game.Tally t = Game.tally(cur);
        sb.append(",\"b\":").append(t.b).append(",\"s\":").append(t.s).append(",\"o\":").append(t.o);
        sb.append(",\"inn\":").append(RemoteServer.q(game.gameNo + "경기 · " + t.inning + "회 · " + (t.events.size() + 1) + "번째 타석"));
        String ratio = t.total > 0 ? Math.round(t.strikes * 100f / t.total) + "%" : "-";
        sb.append(",\"tot\":").append(RemoteServer.q("투구 " + t.total + " · 스트라이크 " + ratio + " · 삼진 " + t.k + " · 볼넷 " + t.bb));
        sb.append(",\"any\":").append(!cur.isEmpty());
        sb.append(",\"bm\":").append(buttonMode);
        sb.append(",\"pa\":").append(paused);
        sb.append(",\"op\":[").append(gateOn ? 1 : 0).append(',').append(judgeCross ? 1 : 0).append(',').append(level).append(',').append(buttonMode ? 1 : 0).append(',').append(watchAll ? 1 : 0)
                .append(',').append(autoZone ? 1 : 0).append(',').append(auxOn ? 1 : 0).append(',').append(callVoice ? 1 : 0)
                .append(',').append(debugOn ? 1 : 0).append(',').append(voiceOn ? 1 : 0).append(',').append(orientMode).append(',').append(hs120 ? 1 : 0).append(',').append(calOn ? 1 : 0).append(',').append(flip180 ? 1 : 0).append(']');
        sb.append(",\"cal\":").append(calStep).append(",\"calt\":").append(RemoteServer.q(calStateText()));
        if ((calStep == 3 || calStep == 4) && texture != null && texture.getHeight() > 0 && !Float.isNaN(overlay.calLineY))
            sb.append(String.format(Locale.US, ",\"cly\":%.4f", overlay.calLineY / texture.getHeight()));
        sb.append(",\"scr\":").append(screen == SCR_LIVE ? 2 : screen == SCR_ZONE ? 1 : 0);
        sb.append(",\"hz\":").append(zone != null);
        sb.append(",\"n\":").append(t.total);
        sb.append(",\"ab\":").append(cur.size() - Math.min(t.curStart, cur.size()));
        sb.append(",\"aux\":").append(auxOn ? (remote.auxConnected() ? 2 : 1) : 0);
        sb.append(",\"arm\":").append(String.format(Locale.US, "%.1f", detector.armLeft));
        sb.append(",\"rec\":").append(testLog != null);
        if (testLog != null) sb.append(",\"recs\":").append((System.currentTimeMillis() - testLog.startedAt) / 1000);
        // zone and last pitch on the camera picture (0..1 of the picture), for the picture view
        RectF zr = isCamScreen() && texture != null && texture.getWidth() > 0 ? zoneOnView() : null;
        if (zr != null) {
            float tw = texture.getWidth(), th = texture.getHeight();
            sb.append(String.format(Locale.US, ",\"zr\":[%.4f,%.4f,%.4f,%.4f],\"va\":%.4f",
                    zr.left / tw, zr.top / th, zr.right / tw, zr.bottom / th, tw / th));
        }
        sb.append(",\"pts\":[");
        List<Game.Pitch> ab = cur.subList(shownStart(cur), cur.size());
        boolean first = true;
        for (Game.Pitch p : ab) {
            if (!p.hasPos()) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(String.format(Locale.US, "[%.3f,%.3f,%d,%d]", p.nx, p.ny, p.strike ? 1 : 0, p.est ? 1 : 0));
        }
        sb.append("]");
        if (lastCall != null) {
            sb.append(",\"call\":{\"id\":").append(callId)
                    .append(",\"t\":").append(RemoteServer.q(lastCall.text))
                    .append(",\"sub\":").append(RemoteServer.q(lastCall.sub))
                    .append(",\"c\":").append(RemoteServer.color(lastCall.color)).append('}');
        }
        return sb.append('}').toString();
    }

    /** Camera phone: start the little server and show the QR code for the second phone. */
    private void showRemoteDialog() {
        remote.attach(this, this, "투구 판정", "remote.html", null);
        remote.start();
        if (!remote.running()) {
            Toast.makeText(this, "연결을 열지 못했어요. 앱을 다시 켜 주세요", Toast.LENGTH_LONG).show();
            return;
        }
        ui.removeCallbacks(publish);
        ui.post(publish);
        String addr = remote.address();

        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(22), Ui.dp(16), Ui.dp(22), Ui.dp(8));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        if (addr == null) {
            box.addView(Ui.text(this, "이 폰이 와이파이에 연결돼 있지 않아요. 와이파이에 연결하거나 이 폰의 핫스팟을 켠 뒤 다시 열어 주세요.", 14, Ui.SUB2, false));
        } else {
            QrCode qr = QrCode.encode(addr);
            if (qr != null) {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageBitmap(qrBitmap(qr));
                iv.setContentDescription("다른 폰으로 찍을 QR 코드");
                int sz = Math.min(Ui.dp(240), (int) (Math.min(getResources().getDisplayMetrics().widthPixels,
                        getResources().getDisplayMetrics().heightPixels) * 0.55f));
                box.addView(iv, new LinearLayout.LayoutParams(sz, sz));
            }
            TextView a = Ui.text(this, addr.replace("http://", ""), 18, Ui.YELLOW, true);
            a.setGravity(Gravity.CENTER);
            a.setTextIsSelectable(true);
            box.addView(a, Ui.lpTop(-2, -2, 10));
            TextView how = Ui.text(this, "다른 폰은 같은 와이파이(또는 이 폰의 핫스팟)에 연결해 주세요.\n"
                    + "· 다른 폰에 W2-Ballpark가 있으면: 그 폰 홈의 '리모컨 연결'에서 이 폰을 누르세요. 이 폰에 '허용' 창이 뜨면 '허용'을 누르면 돼요. 번호는 필요 없어요.\n"
                    + "· 앱이 없으면: 다른 폰 카메라로 이 QR을 찍으면 인터넷 창에서 열려요(번호 " + remote.code + "가 QR에 들어 있어요). 앱이 있는데 인터넷 창으로 열리면 위쪽 '앱으로 열기'를 누르세요.\n"
                    + "이 폰은 새 경기 시작 > 존 맞추기 > 완료로 판정 화면까지 가 주세요. 그래야 다른 폰에 판정이 나와요. 인터넷은 필요 없어요.", 13, Ui.SUB, false);
            box.addView(how, Ui.lpTop(-1, -2, 10));
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("다른 폰으로 보기·리모컨")
                .setView(tidied(scroll(box, false)))
                .setPositiveButton("닫기", null)
                .setNegativeButton("연결된 폰", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        PairUi.showPaired(MainActivity.this);
                    }
                })
                .show();
    }

    static android.graphics.Bitmap qrBitmap(QrCode qr) {
        int quiet = 3, scale = 8;
        int n = (qr.size + quiet * 2) * scale;
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
        int[] px = new int[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                boolean dark = qr.get(x / scale - quiet, y / scale - quiet);
                px[y * n + x] = dark ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        bm.setPixels(px, 0, n, 0, 0, n, n);
        return bm;
    }

    /** Second phone: find the camera phone on the same Wi-Fi (or take its address), ask the 4-digit number, open the remote. */
    private void askViewerAddress(final boolean asAux) {
        askViewerAddress(asAux, false);
    }

    /** 1.4.18: auto = the app was just opened on a phone used as a remote or side camera: connect to the last phone by itself. */
    private void askViewerAddress(final boolean asAux, boolean auto) {
        String saved = prefs.getString("viewerAddr", "");
        String savedHost = saved, savedCode = "";
        int slash = saved.indexOf('/');
        if (slash >= 0) {
            savedHost = saved.substring(0, slash);
            savedCode = saved.substring(slash + 1);
        }
        final android.widget.EditText hostIn = new android.widget.EditText(this);
        hostIn.setSingleLine(true);
        hostIn.setTextColor(Ui.TEXT);
        hostIn.setHint("예: 192.168.0.12:8765");
        hostIn.setHintTextColor(Ui.SUB);
        hostIn.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        hostIn.setText(savedHost);
        final android.widget.EditText codeIn = new android.widget.EditText(this);
        codeIn.setSingleLine(true);
        codeIn.setTextColor(Ui.TEXT);
        codeIn.setTextSize(22);
        codeIn.setHint("4자리 번호");
        codeIn.setHintTextColor(Ui.SUB);
        codeIn.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        codeIn.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        codeIn.setText(savedCode.matches("[0-9]{4}") ? savedCode : ""); // 1.4.18: a pairing key is not typed here
        final TextView status = Ui.text(this, "같은 와이파이에서 " + (asAux ? "판정 폰" : "메인 폰") + "을 찾는 중이에요…", 13, Ui.YELLOW, false);
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(22), Ui.dp(8), Ui.dp(22), Ui.dp(4));
        box.addView(status);
        // 1.4.11: every camera phone on the Wi-Fi as a button; a tap fills the address (and the number, if known)
        final LinearLayout phones = Ui.vbox(this);
        box.addView(phones, Ui.lpTop(-1, -2, 2));
        box.addView(Ui.text(this, asAux
                ? "판정 폰에서 W2-Ballpark를 켜 두면 위에 나와요. 처음 한 번은 폰을 누르면 판정 폰에 '허용' 창이 떠요. 거기서 '허용'을 누르면 다음부터는 누르기만 하면 돼요. "
                + "이 폰은 홈플레이트 왼쪽 옆, 무릎~허리 높이에 가로로 세워 주세요."
                : "메인 폰(투구 판정이나 타격을 하는 폰)에서 W2-Ballpark를 켜 두면 위에 나와요. 처음 한 번은 폰을 누르면 메인 폰에 '허용' 창이 떠요. 거기서 '허용'을 누르면 다음부터는 누르기만 하면 돼요.",
                12, Ui.SUB2, false), Ui.lpTop(-1, -2, 6));
        // 1.4.18: the number and the address only when the list cannot help (an older app on the other phone)
        final LinearLayout manual = Ui.vbox(this);
        manual.addView(codeIn, Ui.lpTop(-1, -2, 4));
        manual.addView(Ui.text(this, asAux ? "판정 폰 주소" : "메인 폰 주소", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 8));
        manual.addView(hostIn, Ui.lpTop(-1, -2, 2));
        manual.setVisibility(View.GONE);
        final Button manualB = Ui.secondary(this, "번호로 직접 연결 (목록에 안 나올 때)", null);
        manualB.setTextSize(12);
        manualB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                manual.setVisibility(View.VISIBLE);
                manualB.setVisibility(View.GONE);
                if (codeIn.getText().length() == 0) codeIn.requestFocus();
            }
        });
        box.addView(manualB, Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        box.addView(manual, Ui.lpTop(-1, -2, 4));
        final AlertDialog dlg = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(asAux ? "보조 카메라: 판정 폰에 연결" : "리모컨: 메인 폰에 연결")
                .setView(tidied(scroll(box, false)))
                .setPositiveButton("연결", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String h = hostIn.getText().toString().trim().replace("http://", "");
                        String c = codeIn.getText().toString().trim();
                        int sl = h.indexOf('/');
                        if (sl >= 0) {
                            // a whole address was typed or pasted
                            if (c.isEmpty()) c = h.substring(sl + 1);
                            h = h.substring(0, sl);
                        }
                        if (h.isEmpty() || c.isEmpty()) {
                            Toast.makeText(MainActivity.this, "위 목록에서 폰을 누르거나, 주소와 4자리 번호를 넣어 주세요", Toast.LENGTH_LONG).show();
                            return;
                        }
                        prefs.edit().remove("viewerId").apply();
                        connectAsClient(asAux, h + "/" + c, null);
                    }
                })
                .setNegativeButton("취소", null)
                .create();
        dlg.show();
        PhonePicker.autoId = auto ? prefs.getString("viewerId", null) : null;
        PhonePicker.run(this, dlg, phones, status, asAux ? "판정 폰" : "메인 폰", asAux ? "투구 판정" : null,
                prefs.getString("viewerId", null), prefs, new PhonePicker.Pick() {
                    @Override
                    public void picked(RemoteServer.Found f, String key) {
                        dlg.dismiss();
                        connectAsClient(asAux, f.addr + "/" + key, f.id);
                    }
                });
    }

    /** 1.4.18: this phone becomes the remote (or side camera) of host/key; remembered, so it reconnects when the app opens. */
    private void connectAsClient(boolean asAux, String a, String id) {
        SharedPreferences.Editor e = prefs.edit().putString("viewerAddr", a).putString("client_last", asAux ? "aux" : "view");
        if (id != null) e.putString("viewerId", id);
        e.apply();
        if (asAux) startAux(a);
        else openViewer("http://" + a);
    }

    /** 1.4.18: 연결 해제 on this phone (remote or side camera): the camera phone forgets it, and it stops reconnecting by itself. */
    private void unpairAsClient() {
        final String a = prefs.getString("viewerAddr", "");
        final String id = prefs.getString("viewerId", null);
        final String me = RemoteServer.phoneId(this);
        int sl = a.indexOf('/');
        if (sl > 0) {
            final String url = "http://" + a.substring(0, sl) + "/bye/" + a.substring(sl + 1) + "?id=" + me;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    RemoteServer.getText(url, 1500);
                }
            }, "w2-bye").start();
        }
        PhonePicker.forget(prefs, id);
        prefs.edit().remove("client_last").apply();
        Toast.makeText(this, "연결을 해제했어요. 다시 연결하면 그 폰에서 '허용'을 한 번 더 눌러야 해요", Toast.LENGTH_LONG).show();
        if (auxMode) {
            stopAux();
            showStart();
        } else if (screen == SCR_VIEW) {
            closeViewer();
            showStart();
        }
    }

    // ---------------------------------------------------------------- side camera (this phone is it)

    /** 0.8.4: this phone becomes the side camera beside the plate and sends each pitch to the judging phone. */
    private void startAux(final String addr) {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("이 폰 화면에서 투수는 어느 쪽에 있나요?")
                .setItems(new String[]{"왼쪽에 있어요", "오른쪽에 있어요"}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        prefs.edit().putInt("entry_side", which == 0 ? 2 : 3).apply();
                        auxTarget = addr;
                        auxMode = true;
                        auxSeen = 0;
                        auxLast = "";
                        auxLinked = false;
                        cam = "side";
                        loadZone();
                        applyOptions();
                        openCamScreen(zone != null ? SCR_LIVE : SCR_ZONE);
                        ui.removeCallbacks(auxHello);
                        ui.post(auxHello);
                    }
                })
                .show();
    }

    private void stopAux() {
        if (!auxMode) return;
        auxMode = false;
        ui.removeCallbacks(auxHello);
        cam = prefs.getString("cam", "pitcher");
        loadZone();
        applyOptions();
    }

    private String auxUrl(String q) {
        String t = auxTarget;
        int sl = t.indexOf('/');
        return "http://" + t.substring(0, sl) + "/x/" + t.substring(sl + 1) + "?id=" + Long.toHexString(new java.util.Random().nextLong()) + q;
    }

    private final Runnable auxHello = new Runnable() {
        @Override
        public void run() {
            if (!auxMode || auxTarget == null) return;
            final String url = auxUrl("&hello=1");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final boolean ok = RemoteServer.get(url, 1500);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            auxLinked = ok;
                            auxMiss = ok ? 0 : auxMiss + 1;
                            if (auxMiss == 3 || auxMiss % 10 == 0 && auxMiss > 0) refindCameraPhone();
                            refreshAuxPanel();
                        }
                    });
                }
            }, "w2-aux-hello").start();
            ui.postDelayed(this, 2000);
        }
    };

    /** Side camera: send the height where the ball crossed the plate (0 top .. 1 bottom of the box). */
    /** the ball counts if any part of it touches the zone (the same allowance as before) */
    private static boolean inHeight(float ny) {
        return ny >= -0.06f && ny <= 1.06f;
    }

    private static String heightWord(float ny) {
        return inHeight(ny) ? "안" : ny < 0 ? "높음" : "낮음";
    }

    /**
     * 1.4.32 (원님's rule): the side camera looks at the plate's front edge and back edge; a strike only when the
     * ball is within the zone's height at both. When the path could not be drawn through both edges, the old way
     * (the height where it crosses the middle of the plate) is used.
     */
    private void sendAuxPitch(float ny, float nf, float nb, boolean bounce) {
        boolean two = !Float.isNaN(nf) && !Float.isNaN(nb);
        boolean in = two ? inHeight(nf) && inHeight(nb) : inHeight(ny);
        auxSeen++;
        auxLast = bounce ? "원바운드"
                : two ? "앞 " + heightWord(nf) + " · 뒤 " + heightWord(nb) + (in ? " → 높이 안" : " → 높이 밖")
                : (in ? "높이 안" : ny < 0 ? "높음" : "낮음") + " (가운데 한 곳만 봄)";
        refreshAuxPanel();
        String extra = two ? String.format(Locale.US, "&nf=%.3f&nb=%.3f", nf, nb) : "";
        final String url = auxUrl(String.format(Locale.US, "&ny=%.3f&b=%d&in=%d", ny, bounce ? 1 : 0, in ? 1 : 0) + extra);
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                // the same id each time, so the judging phone counts it once however often it arrives
                for (int i = 0; i < 3 && !ok; i++) ok = RemoteServer.get(url, 600);
                final boolean sent = ok;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        auxLinked = sent;
                        if (!sent) auxLast += " (못 보냄)";
                        refreshAuxPanel();
                    }
                });
            }
        }, "w2-aux-send").start();
    }

    private TextView auxStatusText, auxSeenText;
    private int auxMiss;

    private void buildAuxBoard(boolean land) {
        FrameLayout.LayoutParams bp = land ? new FrameLayout.LayoutParams(Ui.dp(240), -2, Gravity.END | Gravity.BOTTOM)
                : new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bp.rightMargin = bp.bottomMargin = Ui.dp(8);
        if (!land) bp.leftMargin = Ui.dp(8);
        board.setLayoutParams(bp);
        TextView t = Ui.text(this, "보조 카메라", 15, Ui.YELLOW, true);
        t.setSingleLine(true);
        board.addView(t);
        auxStatusText = Ui.text(this, "", 13, Ui.TEXT, false);
        auxStatusText.setSingleLine(true);
        board.addView(auxStatusText, Ui.lpTop(-1, -2, 6));
        auxSeenText = Ui.text(this, "", 13, Ui.SUB2, false);
        auxSeenText.setSingleLine(true);
        board.addView(auxSeenText, Ui.lpTop(-1, -2, 4));
        Button zoneB = Ui.secondary(this, "존 다시", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCamScreen(SCR_ZONE);
            }
        });
        Button end = Ui.secondary(this, "끝내기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStart();
            }
        });
        Button bye = Ui.secondary(this, "연결 해제", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unpairAsClient();
            }
        });
        board.addView(Ui.row(this, 6, zoneB, bye, end), Ui.lpTop(-1, Ui.dp(Ui.H), 8));
        Ui.tidy(board);
        refreshAuxPanel();
    }

    private void refreshAuxPanel() {
        if (!auxMode || auxStatusText == null) return;
        auxStatusText.setText(auxLinked ? "판정 폰에 연결됨" : "판정 폰 찾는 중… (같은 와이파이, 보조 카메라 '켬')");
        auxStatusText.setTextColor(auxLinked ? Ui.GREEN : Ui.RED);
        auxSeenText.setText("본 공 " + auxSeen + "개" + (auxLast.isEmpty() ? "" : " · 마지막: " + auxLast));
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void openViewer(String url) {
        stopCamera();
        closeViewer();
        screen = SCR_VIEW;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        viewer = new android.webkit.WebView(this);
        Ui.fitScreen(this); // making a WebView can put the phone's own screen scale back
        viewer.setBackgroundColor(Ui.BG);
        viewer.getSettings().setJavaScriptEnabled(true);
        viewer.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public void onReceivedError(android.webkit.WebView v, int code, String desc, String failing) {
                Toast.makeText(MainActivity.this, "카메라 폰에 연결하지 못했어요. 주소와 와이파이를 확인해 주세요", Toast.LENGTH_LONG).show();
            }
        });
        viewer.addJavascriptInterface(new Object() {
            /** The page lost the camera phone for a while: look for it again (its address may have changed). */
            @android.webkit.JavascriptInterface
            public void refind() {
                refindCameraPhone();
            }

            /** 1.4.18: the page's 연결 해제 button */
            @android.webkit.JavascriptInterface
            public void unpair() {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        new AlertDialog.Builder(MainActivity.this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                                .setTitle("연결을 해제할까요?")
                                .setMessage("카메라 폰이 이 폰을 잊어요. 다시 연결하려면 카메라 폰에서 '허용'을 한 번 더 눌러야 해요. 잠깐 나가려면 뒤로 가기를 누르면 돼요.")
                                .setPositiveButton("연결 해제", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int w) {
                                        unpairAsClient();
                                    }
                                })
                                .setNegativeButton("취소", null)
                                .show();
                    }
                });
            }
        }, "W2App");
        viewer.loadUrl(url + (url.contains("?") ? "&" : "?") + "app=1");
        setScreen(viewer);
    }

    private volatile boolean refinding;

    private void refindCameraPhone() {
        if (refinding) return;
        refinding = true;
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String found = RemoteServer.find(app, 3000, prefs.getString("viewerId", null));
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        refinding = false;
                        if (found == null) return;
                        String saved = prefs.getString("viewerAddr", "");
                        int sl = saved.indexOf('/');
                        if (sl < 0) return;
                        String a = found + saved.substring(sl);
                        if (a.equals(saved)) return;
                        prefs.edit().putString("viewerAddr", a).apply();
                        if (auxMode) auxTarget = a;
                        else if (viewer != null && screen == SCR_VIEW) viewer.loadUrl("http://" + a + "?app=1");
                    }
                });
            }
        }, "w2-refind").start();
    }

    private void closeViewer() {
        if (viewer != null) {
            viewer.stopLoading();
            viewer.destroy();
            viewer = null;
        }
    }

    // ---------------------------------------------------------------- detector + camera callbacks

    @Override
    public void onFrame(Image image) {
        detector.process(image);
    }

    @Override
    public void onPitchDetected(final float u, final float v, final float[] track) {
        final boolean est = detector.lastEstimated; // same thread, set just before this call
        final boolean bounce = detector.lastBounce;
        final float kmh = flightKmh(); // 1.4.0, same thread, timed just before this call
        final float[] planes = detector.lastPlanes; // 1.4.32, side camera: front and back edge of the plate
        final long[] trackT = detector.lastTrackTimes; // 1.4.33, for the slow replay only
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (screen != SCR_LIVE || zone == null || camera == null || !camera.mapReady()) return;
                nextKmh = kmh;
                RectF z = zoneOnView();
                PointF pt = camera.toView(u, v);
                float nx = (pt.x - z.left) / z.width();
                float ny = (pt.y - z.top) / z.height();
                float[] tv = new float[track.length];
                for (int i = 0; i + 1 < track.length; i += 2) {
                    PointF q = camera.toView(track[i], track[i + 1]);
                    tv[i] = q.x;
                    tv[i + 1] = q.y;
                }
                overlay.showTrack(tv);
                if (!auxMode && pitchReplay != null && pitchReplay.armed && trackT != null && trackT.length * 2 == track.length) {
                    // 1.4.33: after the call, in the background; the call below does not wait for it
                    pitchReplay.start(tv, trackT, camera, new PitchReplay.Listener() {
                        public void onClip(PitchReplay.Clip c) {
                            if (screen == SCR_LIVE && overlay != null) overlay.showClip(c);
                            else c.recycle();
                        }
                    });
                }
                if (auxMode) {
                    float nf = Float.NaN, nb = Float.NaN;
                    if (planes != null) {
                        PointF pf = camera.toView(planes[0], planes[1]);
                        PointF pb = camera.toView(planes[2], planes[3]);
                        nf = (pf.y - z.top) / z.height();
                        nb = (pb.y - z.top) / z.height();
                        overlay.showPlanes(pf.x, pf.y, inHeight(nf), pb.x, pb.y, inHeight(nb));
                    }
                    sendAuxPitch(ny, nf, nb, bounce);
                    return;
                }
                // the side camera already called this pitch on its own: count it once
                if (auxOn && SystemClock.uptimeMillis() - lastAuxAloneAt < AUX_BEFORE_MS) return;
                // glove heights (0.8.5): high and low against where the glove really is at the catch spot
                if (calOn && !judgeCross) {
                    float[] cd = calData();
                    if (cd != null) ny = (ny - cd[0]) / (cd[1] - cd[0]);
                }
                if (auxOn && remote.auxConnected()) {
                    // wait a moment for the side camera's height of the same pitch
                    pendNx = nx;
                    pendNy = ny;
                    pendEst = est;
                    pendBounce = bounce;
                    pendAt = SystemClock.uptimeMillis();
                    ui.removeCallbacks(resolvePending);
                    if (auxFresh()) resolvePending.run();
                    else ui.postDelayed(resolvePending, AUX_WAIT_MS);
                    return;
                }
                callFromMain(nx, ny, est, bounce, Float.NaN, false, false);
            }
        });
    }



    // ---------------------------------------------------------------- 0.8.5: moving between screens, zone from the remote, upside down

    private FrameLayout outer;
    private int insetL, insetR, insetB;
    private boolean flip180;
    /** Between onResume and onPause: the camera and sensors run only then. */
    private boolean resumed;
    private Button flipBtn;

    private String flipText() {
        return flip180 ? "화면 180도 돌림 끄기" : "화면 180도 돌리기 (폰을 거꾸로 붙였을 때)";
    }

    /** 0 start screen, 1 zone screen, 2 judging: the same three places from every screen. */
    private void navTo(int k) {
        if (k == 0) {
            if (screen != SCR_START) showStart();
        } else if (k == 1) {
            if (screen != SCR_ZONE) openCamScreen(SCR_ZONE);
        } else {
            if (screen == SCR_LIVE) return;
            if (screen == SCR_ZONE && zone != null) {
                saveZone();
                saveZoom();
                zonePanelOpen = false;
                openCamScreen(SCR_LIVE);
            } else {
                openCamScreen(zone != null ? SCR_LIVE : SCR_ZONE);
                if (zone == null) Toast.makeText(this, "존을 먼저 맞춰 주세요", Toast.LENGTH_SHORT).show();
            }
        }
    }

    /** The content stops above the phone's own buttons (the window insets). */
    private void layoutBars() {
        if (root == null) return;
        FrameLayout.LayoutParams rp = (FrameLayout.LayoutParams) root.getLayoutParams();
        if (rp != null && (rp.leftMargin != insetL || rp.rightMargin != insetR || rp.bottomMargin != insetB)) {
            rp.leftMargin = insetL;
            rp.rightMargin = insetR;
            rp.bottomMargin = insetB;
            root.setLayoutParams(rp);
        }
    }

    /** 1.0.0: batting practice runs in its own screen. */
    private void openBatting() {
        openBatting("setup");
    }

    /** 1.2.0: the home tiles open batting at the right screen: setup, side (start), qr or aux. */
    private void openBatting(String open) {
        // 1.4.18: the server keeps running; the batting screen takes it over, so connected phones stay connected
        ui.removeCallbacks(publish);
        startActivity(new Intent(this, BatActivity.class).putExtra("open", open));
    }

    private void setFlip(boolean on) {
        if (flip180 == on) return;
        flip180 = on;
        SharedPreferences.Editor e = prefs.edit().putBoolean("flip180", on);
        // saved glove lines are measured down the screen inside the zone: a half turn swaps top and bottom
        for (java.util.Map.Entry<String, ?> en : prefs.getAll().entrySet()) {
            if (!en.getKey().startsWith("cal_") || !(en.getValue() instanceof String)) continue;
            String[] f = ((String) en.getValue()).split(",");
            if (f.length != 6) continue;
            try {
                float t = Float.parseFloat(f[0]), b = Float.parseFloat(f[1]);
                e.putString(en.getKey(), String.format(Locale.US, "%.4f,%.4f", 1f - b, 1f - t) + "," + f[2] + "," + f[3] + "," + f[4] + "," + f[5]);
            } catch (NumberFormatException ignored) {
            }
        }
        e.apply();
        if (camera != null) {
            camera.flip180 = on;
            camera.updateTransform();
        }
        if (flipBtn != null) flipBtn.setText(flipText());
        Toast.makeText(this, on ? "화면을 180도 돌렸어요 (폰을 거꾸로 붙였을 때)" : "화면을 원래대로 돌렸어요", Toast.LENGTH_SHORT).show();
        refreshOptions();
    }

    /** "zset_LLLL_TTTT_RRRR_BBBB": a zone the other phone drew on the camera picture (parts of 10000). */
    private void zoneFromRemote(String a) {
        String[] f = a.split("_");
        if (f.length != 5 || texture == null || texture.getWidth() < 10 || calStep > 0) return;
        try {
            float tw = texture.getWidth(), th = texture.getHeight();
            float l = Integer.parseInt(f[1]) / 10000f * tw, t = Integer.parseInt(f[2]) / 10000f * th;
            float r = Integer.parseInt(f[3]) / 10000f * tw, b = Integer.parseInt(f[4]) / 10000f * th;
            if (camera == null || !camera.mapReady()) return;
            // keep it on the picture (the other phone's picture can include the dark edges)
            PointF p0 = camera.toView(0, 0), p1 = camera.toView(1, 1);
            float x0 = Math.min(p0.x, p1.x), x1 = Math.max(p0.x, p1.x), y0 = Math.min(p0.y, p1.y), y1 = Math.max(p0.y, p1.y);
            l = Math.max(l, x0);
            r = Math.min(r, x1);
            t = Math.max(t, y0);
            b = Math.min(b, y1);
            if (r - l < Ui.dp(16) || b - t < Ui.dp(16)) return;
            setZoneFromView(new RectF(l, t, r, b), true);
            overlay.invalidate();
            refreshGuide();
            Toast.makeText(this, "리모컨에서 그린 존으로 바꿨어요", Toast.LENGTH_SHORT).show();
            if (screen == SCR_LIVE) remindGloveHeight();
        } catch (NumberFormatException ignored) {
        }
    }

    /** "caly_NNNN": the glove line placed on the other phone (part of 10000 of the picture's height), then the next step. */
    private void calLineFromRemote(String a) {
        if ((calStep != 3 && calStep != 4) || texture == null) return;
        try {
            overlay.calLineY = Integer.parseInt(a.substring(5)) / 10000f * texture.getHeight();
            calNext();
        } catch (NumberFormatException ignored) {
        }
    }
    // ---------------------------------------------------------------- placing guide (0.8.5)

    private TextView guideText;
    private SensorManager sensors;
    private float tiltDeg = Float.NaN;
    /** 1.4.32: the phone's lean to the left or right (degrees, as the screen shows), NaN when lying flat */
    private float rollDeg = Float.NaN;
    private long guideAt;
    private boolean guideListening;

    private final SensorEventListener tiltListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            float gx = e.values[0], gy = e.values[1], gz = e.values[2];
            float g = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
            if (g < 1f) return;
            // the back camera looks along the phone's -z: gravity along +z means it looks down
            float t = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, gz / g))));
            tiltDeg = Float.isNaN(tiltDeg) ? t : tiltDeg * 0.7f + t * 0.3f;
            // 1.4.32: the lean to the side, as the screen is turned (the picture's up and down must stay upright)
            float sx, sy;
            switch (getWindowManager().getDefaultDisplay().getRotation()) {
                case android.view.Surface.ROTATION_90: sx = -gy; sy = gx; break;
                case android.view.Surface.ROTATION_180: sx = -gx; sy = -gy; break;
                case android.view.Surface.ROTATION_270: sx = gy; sy = -gx; break;
                default: sx = gx; sy = gy; break;
            }
            float r = Math.abs(gz / g) > 0.9f ? Float.NaN : (float) Math.toDegrees(Math.atan2(sx, sy));
            rollDeg = Float.isNaN(r) || Float.isNaN(rollDeg) ? r : rollDeg * 0.7f + r * 0.3f;
            long now = SystemClock.uptimeMillis();
            if (now - guideAt > 200) {
                guideAt = now;
                refreshGuide();
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    /** The guide is on the zone screen for every camera spot (1.4.22: also the floor and behind the catcher). */
    private boolean guideWanted() {
        return screen == SCR_ZONE && calStep == 0;
    }

    private void updateGuideSensor() {
        if (guideWanted() && resumed) {
            if (!guideListening) {
                if (sensors == null) sensors = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
                Sensor sg = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
                if (sg == null && sensors != null) sg = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (sg != null) guideListening = sensors.registerListener(tiltListener, sg, SensorManager.SENSOR_DELAY_UI);
            }
            refreshGuide();
        } else {
            stopGuideSensor();
        }
    }

    private void stopGuideSensor() {
        if (guideListening && sensors != null) sensors.unregisterListener(tiltListener);
        guideListening = false;
        tiltDeg = Float.NaN;
        rollDeg = Float.NaN;
        if (overlay != null) {
            overlay.tiltNow = Float.NaN;
            overlay.guideY = Float.NaN;
            overlay.guideSide = false;
        }
        if (guideText != null) guideText.setVisibility(View.GONE);
    }

    /** The camera's level line on the screen and one line of advice: level, height, and for the side camera distance. */
    private void refreshGuide() {
        if (guideText == null || overlay == null) return;
        if (!guideWanted() || camera == null || !camera.mapReady()) {
            guideText.setVisibility(View.GONE);
            overlay.guideY = Float.NaN;
            overlay.guideSide = false;
            overlay.tiltNow = Float.NaN;
            overlay.invalidate();
            return;
        }
        if (!auxMode && !"pitcher".equals(cam)) {
            refreshGuideOther();
            return;
        }
        overlay.tiltLo = -4;
        overlay.tiltHi = 4;
        overlay.tiltNow = tiltDeg;
        PointF cb = camera.fieldToBuf(0.5f, 0.5f);
        PointF cv = camera.toView(cb.x, cb.y);
        overlay.guideY = cv.y;
        overlay.guideSide = auxMode;
        RectF z = zoneOnView();
        String msg;
        boolean ok = false;
        int t = Float.isNaN(tiltDeg) ? 0 : Math.round(tiltDeg);
        float vw = overlay.getWidth() > 0 ? overlay.getWidth() : 1;
        int roll = Float.isNaN(rollDeg) ? 0 : Math.round(rollDeg);
        if (Math.abs(t) > 4) {
            msg = t > 0 ? "폰이 아래로 " + t + "° 숙여졌어요. 똑바로 세워 주세요" : "폰이 위로 " + (-t) + "° 젖혀졌어요. 똑바로 세워 주세요";
        } else if (auxMode && Math.abs(roll) > 3) {
            // 1.4.32: the two height planes stand upright only when the picture is level
            msg = "폰이 옆으로 " + Math.abs(roll) + "° 기울었어요. 화면이 수평이 되게 맞춰 주세요";
        } else if (z == null) {
            msg = "존을 먼저 그려 주세요";
        } else if (auxMode && z.width() / vw > 0.25f) {
            msg = "폰이 너무 가까워요. 홈플레이트에서 옆으로 1.5~2m 떨어져 주세요";
        } else if (auxMode && z.width() / vw < 0.06f) {
            msg = "폰이 너무 멀어요. 홈플레이트에서 옆으로 1.5~2m가 좋아요";
        } else if (auxMode && (z.centerX() / vw < 0.3f || z.centerX() / vw > 0.7f)) {
            msg = "홈플레이트가 화면 가운데 오게 폰 방향을 돌려 주세요";
        } else {
            float d = (z.centerY() - cv.y) / Math.max(1f, z.height());
            if (d < -0.4f) msg = "존 가운데가 점선보다 위예요. 폰을 조금 올려 주세요";
            else if (d > 0.4f) msg = "존 가운데가 점선보다 아래예요. 폰을 조금 내려 주세요";
            else {
                ok = true;
                msg = auxMode ? "보조 카메라 자리 좋아요. 폰이 홈플레이트를 정면 옆에서 보는지(앞끝·뒤끝 띠가 플레이트 양 끝에) 봐 주세요"
                        : "폰 높이 좋아요. 높이 판정이 가장 정확한 자리예요";
            }
        }
        if (!auxMode && !ok) msg += " (투수 몸에 가리면 투수 옆으로 조금 비켜서)";
        guideText.setText(msg);
        guideText.setTextColor(ok ? Ui.GREEN : Ui.YELLOW);
        guideText.setVisibility(View.VISIBLE);
        overlay.invalidate();
    }

    /**
     * 1.4.22: the floor and behind-the-catcher spots. No level line there: behind the catcher the
     * phone looks down 5~10 degrees over the catcher's throwing-arm shoulder, and the floor phone
     * only has to see the catcher like the drawing.
     */
    private void refreshGuideOther() {
        overlay.guideY = Float.NaN;
        overlay.guideSide = false;
        boolean over = CAM_OVER.equals(cam);
        int t = Float.isNaN(tiltDeg) ? 0 : Math.round(tiltDeg);
        RectF z = zoneOnView();
        float vh = overlay.getHeight() > 0 ? overlay.getHeight() : 1;
        String msg;
        boolean ok = false;
        if (over) {
            overlay.tiltLo = 5;
            overlay.tiltHi = 10;
            overlay.tiltNow = tiltDeg;
            if (t < 5) msg = "폰을 아래로 조금 더 숙여 주세요 (5~10°, 지금 " + t + "°)";
            else if (t > 10) msg = "폰이 너무 숙여졌어요 (5~10°, 지금 " + t + "°)";
            else if (z == null) msg = "존을 먼저 그려 주세요";
            else if (z.bottom / vh < 0.5f) msg = "플레이트가 화면 아래쪽 3분의 1쯤 오게 폰을 조금 더 숙이거나 내려 주세요";
            else if (z.top / vh > 0.85f) msg = "플레이트가 너무 아래예요. 폰을 조금 들어 주세요";
            else {
                ok = true;
                msg = "자리 좋아요 · 숙임 " + t + "°. 투수가 화면 위에 다 보이는지 봐 주세요";
            }
        } else {
            overlay.tiltNow = Float.NaN;
            if (z == null) msg = "존을 먼저 그려 주세요";
            else {
                ok = true;
                msg = "포수가 그림과 비슷하게 보이면 자리 좋아요";
            }
        }
        guideText.setText(msg);
        guideText.setTextColor(ok ? Ui.GREEN : Ui.YELLOW);
        guideText.setVisibility(View.VISIBLE);
        overlay.invalidate();
    }

    // ---------------------------------------------------------------- glove heights (0.8.5)
    // The catcher holds the glove at the top and at the bottom of the zone where the ball is caught.
    // Those two heights (kept against the zone, so zooming keeps them) then say high and low
    // instead of the zone box, which sits at the plate and looks higher or lower at the catch spot.

    private boolean calOn;
    private int calStep; // 0 off, 1 shoot top, 2 shoot bottom, 3 place top, 4 place bottom
    private boolean calWasPaused;
    private Bitmap calShotTop, calShotBot;
    private float calTopY = Float.NaN, calBotY = Float.NaN;
    private ImageView freezeView;
    private LinearLayout calPanel, calBtns;
    private TextView calTitle, calText;
    private android.app.Dialog optionsDialog;

    /** Saved glove top and bottom (parts of the zone height), only while the zone is the one they were measured on. */
    private float[] calData() {
        String s = prefs.getString(zoneKey("cal_"), null);
        if (s == null || zone == null) return null;
        String[] f = s.split(",");
        if (f.length != 6) return null;
        try {
            float[] v = new float[6];
            for (int i = 0; i < 6; i++) v[i] = Float.parseFloat(f[i]);
            for (int i = 0; i < 4; i++) if (Math.abs(v[2 + i] - zone[i]) > 0.002f) return null;
            if (v[1] - v[0] < 0.2f) return null;
            return new float[]{v[0], v[1]};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean calSavedAny() {
        return prefs.getString(zoneKey("cal_"), null) != null;
    }

    /** Saved glove lines on the screen, for drawing. */
    @Override
    public float[] calLinesOnView() {
        float[] cd = calData();
        RectF z = zoneOnView();
        if (cd == null || z == null) return null;
        return new float[]{z.top + cd[0] * z.height(), z.top + cd[1] * z.height()};
    }

    private void setCalOn(boolean on) {
        calOn = on;
        prefs.edit().putBoolean("calOn", on).apply();
        refreshOptions();
        if (on && calData() == null) {
            if (isCamScreen() && !auxMode) startCal();
            else Toast.makeText(this, "판정 화면에서 미트 높이를 맞춰 주세요 (메뉴 > 미트 높이 맞추기)", Toast.LENGTH_LONG).show();
        }
    }

    /** Going to judging with glove heights on but not measured for this zone: say so once. */
    private void remindGloveHeight() {
        if (!calOn || auxMode || calData() != null) return;
        Toast.makeText(this, calSavedAny()
                ? "존이나 카메라가 바뀌었어요. 미트 높이를 다시 맞춰 주세요 (메뉴 > 미트 높이 맞추기). 그 전까지는 존 높이로 판정해요"
                : "미트 높이를 아직 안 맞췄어요 (메뉴 > 미트 높이 맞추기). 그 전까지는 존 높이로 판정해요", Toast.LENGTH_LONG).show();
    }

    private void startCal() {
        if (!isCamScreen() || auxMode) return;
        if (zone == null) {
            Toast.makeText(this, "존을 먼저 맞춰 주세요", Toast.LENGTH_SHORT).show();
            return;
        }
        if (optionsDialog != null && optionsDialog.isShowing()) optionsDialog.dismiss();
        if (zonePanelOpen) {
            zonePanelOpen = false;
            layoutCamScreen();
        }
        if (calStep == 0) calWasPaused = paused;
        calStep = 1;
        overlay.calLineY = Float.NaN;
        recycleShots();
        applyCalUi();
    }

    /** Remote or phone: take the picture for the current step. */
    private void calShoot() {
        if (calStep != 1 && calStep != 2) return;
        Bitmap b = grabShot();
        if (b == null) {
            Toast.makeText(this, "사진을 못 찍었어요. 다시 눌러 주세요", Toast.LENGTH_SHORT).show();
            return;
        }
        if (voiceOn) beep(ToneGenerator.TONE_PROP_ACK, 120);
        if (calStep == 1) {
            calShotTop = b;
            calStep = 2;
        } else {
            calShotBot = b;
            RectF z = zoneOnView();
            calTopY = z != null ? z.top : overlay.getHeight() * 0.4f;
            calBotY = z != null ? z.bottom : overlay.getHeight() * 0.6f;
            overlay.calLineY = calTopY;
            calStep = 3;
        }
        applyCalUi();
    }

    private Bitmap grabShot() {
        if (texture == null || !texture.isAvailable() || texture.getWidth() < 10) return null;
        try {
            return texture.getBitmap(Math.max(8, texture.getWidth() / 2), Math.max(8, texture.getHeight() / 2));
        } catch (Throwable e) {
            return null;
        }
    }

    private void calNext() {
        if (calStep == 3) {
            calTopY = overlay.calLineY;
            overlay.calLineY = calBotY;
            calStep = 4;
            applyCalUi();
        } else if (calStep == 4) {
            calBotY = overlay.calLineY;
            calSave();
        }
    }

    private void calSave() {
        RectF z = zoneOnView();
        if (z == null || zone == null) {
            calCancel();
            return;
        }
        float top = (calTopY - z.top) / z.height(), bot = (calBotY - z.top) / z.height();
        if (bot - top < 0.2f) {
            Toast.makeText(this, "아래 선이 위 선보다 충분히 아래에 있어야 해요. 다시 맞춰 주세요", Toast.LENGTH_LONG).show();
            calStep = 3;
            applyCalUi();
            return;
        }
        prefs.edit().putString(zoneKey("cal_"), String.format(Locale.US, "%.4f,%.4f,%.5f,%.5f,%.5f,%.5f",
                top, bot, zone[0], zone[1], zone[2], zone[3])).apply();
        calOn = true;
        prefs.edit().putBoolean("calOn", true).apply();
        endCal();
        refreshOptions();
        Toast.makeText(this, "미트 높이를 맞췄어요. 이제 높이는 하늘색 선으로 판정해요", Toast.LENGTH_LONG).show();
    }

    private void calCancel() {
        endCal();
    }

    private void endCal() {
        calStep = 0;
        recycleShots();
        paused = calWasPaused;
        detector.paused = paused;
        applyCalUi();
        updateTopButtons();
        updateChip();
    }

    private void recycleShots() {
        if (freezeView != null) freezeView.setImageBitmap(null);
        if (calShotTop != null) calShotTop.recycle();
        if (calShotBot != null) calShotBot.recycle();
        calShotTop = calShotBot = null;
    }

    /** Puts the panel, the still picture and the line in place for the current step. */
    private void applyCalUi() {
        if (calPanel == null || overlay == null) return;
        boolean on = calStep > 0 && isCamScreen();
        boolean live = screen == SCR_LIVE;
        if (!on) {
            calPanel.setVisibility(View.GONE);
            freezeView.setVisibility(View.GONE);
            overlay.calMode = 0;
            int zv = live ? View.GONE : View.VISIBLE;
            zoneHint.setVisibility(zv);
            zoomCol.setVisibility(zv);
            zoneDone.setVisibility(zv);
            zoneBottom.setVisibility(landscape() && zonePanelOpen ? View.GONE : zv);
            layoutBars();
            updateGuideSensor();
            overlay.invalidate();
            return;
        }
        detector.paused = true;
        stopGuideSensor();
        layoutBars();
        zoneHint.setVisibility(View.GONE);
        zoomCol.setVisibility(View.GONE);
        zoneDone.setVisibility(View.GONE);
        // keeps its room, so the picture doesn't change size in the middle of the glove steps
        if (!live) zoneBottom.setVisibility(View.INVISIBLE);
        callView.setVisibility(View.GONE);
        calPanel.setVisibility(View.VISIBLE);
        calPanel.bringToFront();
        calBtns.removeAllViews();
        Button cancel = Ui.outline(this, "취소", Ui.SUB2, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                calCancel();
            }
        });
        if (calStep <= 2) {
            freezeView.setVisibility(View.GONE);
            overlay.calMode = 1;
            boolean top = calStep == 1;
            calTitle.setText(top ? "미트 높이 맞추기 1/4 · 위" : "미트 높이 맞추기 2/4 · 아래");
            calText.setText(top
                    ? "포수가 공 잡는 자리에 앉아 미트를 존 맨 위(가슴 높이)에 대 주세요. 준비되면 찍기를 눌러요. 리모컨 더 보기에서도 찍을 수 있어요."
                    : "이번엔 미트를 존 맨 아래(무릎 높이)에 대고 찍기를 눌러요.");
            Button shoot = Ui.primary(this, "찍기", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    calShoot();
                }
            });
            addCalBtn(shoot, true);
            if (!top) addCalBtn(Ui.secondary(this, "위부터 다시", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startCal();
                }
            }), false);
            addCalBtn(cancel, false);
        } else {
            boolean top = calStep == 3;
            freezeView.setImageBitmap(top ? calShotTop : calShotBot);
            freezeView.setVisibility(View.VISIBLE);
            overlay.calMode = 2;
            overlay.calLabel = top ? "미트 가운데 (위)" : "미트 가운데 (아래)";
            if (Float.isNaN(overlay.calLineY)) overlay.calLineY = top ? calTopY : calBotY;
            calTitle.setText(top ? "미트 높이 맞추기 3/4 · 위 선" : "미트 높이 맞추기 4/4 · 아래 선");
            calText.setText("사진에서 미트 가운데(공이 들어가는 곳)를 누르거나 노란 선을 끌어 맞춘 뒤 " + (top ? "다음" : "저장") + "을 눌러요.");
            addCalBtn(Ui.primary(this, top ? "다음" : "저장", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    calNext();
                }
            }), true);
            addCalBtn(Ui.secondary(this, "다시 찍기", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startCal();
                }
            }), false);
            addCalBtn(cancel, false);
        }
        Ui.tidy(calPanel);
        overlay.invalidate();
    }

    private void addCalBtn(Button b, boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, first ? 1.3f : 1f);
        if (calBtns.getChildCount() > 0) lp.leftMargin = Ui.dp(6);
        calBtns.addView(b, lp);
    }

    private String calStateText() {
        switch (calStep) {
            case 1: return "1/4 미트를 존 맨 위에 대고 찍기";
            case 2: return "2/4 미트를 존 맨 아래에 대고 찍기";
            case 3: return "3/4 폰에서 위 선 맞추기";
            case 4: return "4/4 폰에서 아래 선 맞추기";
            default: return calOn ? (calData() != null ? "맞춰 둠" : "아직 안 맞춤") : "꺼짐";
        }
    }

    // ---------------------------------------------------------------- side camera (judging phone)

    private static final long AUX_WAIT_MS = 700, AUX_BEFORE_MS = 1500, AUX_ALONE_MS = 1300;
    /** When this phone last called a pitch without the side camera, and when the side camera last called one alone. */
    private long lastSoloCallAt = -100000, lastAuxAloneAt = -100000;
    private float pendNx = Float.NaN, pendNy;
    private boolean pendEst, pendBounce;
    private long pendAt = -1;

    /** The side camera's last pitch is recent and not used for a call yet. */
    private boolean auxFresh() {
        return !auxUsed && auxAt > 0 && SystemClock.uptimeMillis() - auxAt < AUX_BEFORE_MS;
    }

    private final Runnable resolvePending = new Runnable() {
        @Override
        public void run() {
            if (pendAt < 0) return;
            pendAt = -1;
            if (auxFresh()) {
                auxUsed = true;
                callFromMain(pendNx, pendNy, pendEst, pendBounce, auxNy, auxIn, auxBounce);
            } else {
                callFromMain(pendNx, pendNy, pendEst, pendBounce, Float.NaN, false, false);
            }
        }
    };

    /**
     * One call from this phone's sighting, with the side camera's height when there is one: this phone
     * says left and right, the side camera says high and low, and a bounce seen by either is a ball.
     */
    private void callFromMain(float nx, float ny, boolean est, boolean bounce, float sideNy, boolean sideIn, boolean sideBounce) {
        boolean side = !Float.isNaN(sideNy);
        if (!side && auxOn) lastSoloCallAt = SystemClock.uptimeMillis();
        boolean across = nx >= -0.08f && nx <= 1.08f;
        // the ball counts if any part of it touches the zone
        boolean high = side ? sideIn : ny >= -0.06f && ny <= 1.06f;
        boolean bounced = bounce || (side && sideBounce);
        boolean strike = across && high && !bounced;
        String note = bounced ? "원바운드" : side ? "높이는 옆 카메라" : null;
        addPitch(strike, nx, side ? Math.max(-0.4f, Math.min(1.4f, sideNy)) : ny, est, note);
    }

    @Override
    public void onAuxEvent(final boolean hello, final float ny, final boolean bounce, final boolean inZone) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (hello || !auxOn || Float.isNaN(ny)) {
                    updateChip();
                    return;
                }
                auxAt = SystemClock.uptimeMillis();
                auxNy = ny;
                auxBounce = bounce;
                auxIn = inZone;
                auxUsed = false;
                if (pendAt >= 0) {
                    ui.removeCallbacks(resolvePending);
                    resolvePending.run();
                    return;
                }
                // late for a pitch this phone already called alone: the same pitch, so it is not counted again
                if (SystemClock.uptimeMillis() - lastSoloCallAt < AUX_BEFORE_MS) {
                    auxUsed = true;
                    return;
                }
                // only the side camera saw it: still a call (no pitch without one), marked as a guess
                ui.removeCallbacks(auxAlone);
                ui.postDelayed(auxAlone, AUX_ALONE_MS);
            }
        });
    }

    private final Runnable auxAlone = new Runnable() {
        @Override
        public void run() {
            if (auxUsed || screen != SCR_LIVE || paused || !auxOn) return;
            auxUsed = true;
            lastAuxAloneAt = SystemClock.uptimeMillis();
            addPitch(auxIn && !auxBounce, Float.NaN, Float.NaN, false, auxBounce ? "원바운드 · 옆 카메라만 봄" : "옆 카메라만 봄");
        }
    };

    @Override
    public void onDetectorState(final int state) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                detState = state;
                updateChip();
            }
        });
    }

    @Override
    public void onFps(float f, int target) {
        fps = f;
        detector.fps = f;
        fpsTarget = target;
        updateChip();
    }

    @Override
    public void onCameraError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onMapChanged() {
        // which way the screen's down is in the camera picture (for the bounce check)
        int r = camera == null ? 0 : camera.rot;
        detector.downAxis = r == 90 ? 2 : r == 180 ? 1 : r == 270 ? 3 : 0;
        if (speedMeter != null) speedMeter.rotation = r;
        ensureZone();
        pushZoneToDetector();
        updateZoomText();
        overlay.invalidate();
    }

    @Override
    public CameraController camera() {
        return camera;
    }

    private void startCamera() {
        // not while the app is in the background (a press on the other phone can change the screen then)
        if (camera == null || !isCamScreen() || !resumed) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        detector.reset();
        loadZoom();
        camera.start();
    }

    private void stopCamera() {
        if (camera != null) camera.stop();
        fps = 0;
    }

    // ---------------------------------------------------------------- zone
    // The zone is kept on the camera's full field (0..1), so zooming keeps it on the same spot.

    @Override
    public RectF zoneOnView() {
        if (zone == null || camera == null || !camera.mapReady()) return null;
        PointF ba = camera.fieldToBuf(zone[0], zone[1]);
        PointF bb = camera.fieldToBuf(zone[2], zone[3]);
        PointF a = camera.toView(ba.x, ba.y);
        PointF b = camera.toView(bb.x, bb.y);
        return new RectF(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.max(a.x, b.x), Math.max(a.y, b.y));
    }

    @Override
    public void setZoneFromView(RectF r, boolean done) {
        if (r == null || camera == null || !camera.mapReady()) return;
        PointF a = camera.toBuf(r.left, r.top);
        PointF b = camera.toBuf(r.right, r.bottom);
        PointF fa = camera.bufToField(Math.min(a.x, b.x), Math.min(a.y, b.y));
        PointF fb = camera.bufToField(Math.max(a.x, b.x), Math.max(a.y, b.y));
        zone = new float[]{fa.x, fa.y, fb.x, fb.y};
        heightAdj = 0; // 1.4.8: a zone set anew has no height correction
        showHeightAdj();
        pushZoneToDetector();
        if (done) {
            saveZone();
            learnAutoZone(r);
            // 1.4.32: a zone fixed by hand on the side camera stays as it is (the body no longer moves it)
            if (auxMode && !autoPlacing && !auxBodyManual) {
                auxBodyManual = true;
                auxBodyMsg = "손으로 맞춘 존을 써요. 타자 몸으로 다시 맞추려면 아래 버튼을 눌러 주세요.";
                updateAuxBodyUi();
            }
        }
    }

    private void pushZoneToDetector() {
        if (zone == null || camera == null) return;
        PointF a = camera.fieldToBuf(zone[0], zone[1]);
        PointF b = camera.fieldToBuf(zone[2], zone[3]);
        detector.setZone(a.x, a.y, b.x, b.y);
        pushGate();
        // which way the pitcher is, turned from the screen into the camera picture
        if (camera.mapReady()) {
            RectF z = zoneOnView();
            if (z != null) {
                float d = Math.max(z.width(), z.height());
                float dx = 0, dy = 0;
                switch (entrySide()) {
                    case 1: dy = -d; break;
                    case 2: dx = -d; break;
                    case 3: dx = d; break;
                    default: dy = d; break;
                }
                PointF c0 = camera.toBuf(z.centerX(), z.centerY());
                PointF c1 = camera.toBuf(z.centerX() + dx, z.centerY() + dy);
                detector.setEntry(c1.x - c0.x, c1.y - c0.y);
            }
        }
    }

    /** Puts the zone where the mockup had it for this camera spot, the first time. */
    private void ensureZone() {
        if (zone != null || camera == null || !camera.mapReady()) return;
        float p0, q0, p1, q1;
        if ("pitcher".equals(cam)) {
            p0 = 0.454f; q0 = 0.477f; p1 = 0.547f; q1 = 0.662f;
        } else if ("side".equals(cam)) {
            p0 = 0.44f; q0 = 0.34f; p1 = 0.56f; q1 = 0.72f;
        } else if (CAM_OVER.equals(cam)) {
            p0 = 0.42f; q0 = 0.52f; p1 = 0.58f; q1 = 0.78f;
        } else {
            p0 = 0.409f; q0 = 0.431f; p1 = 0.591f; q1 = 0.821f;
        }
        float l = camera.offX + p0 * camera.dispW, t = camera.offY + q0 * camera.dispH;
        float r = camera.offX + p1 * camera.dispW, b = camera.offY + q1 * camera.dispH;
        setZoneFromView(new RectF(l, t, r, b), true);
    }

    private void loadZone() {
        String s = prefs.getString(zoneKey("zone_"), null);
        zone = null;
        if (s != null) {
            String[] f = s.split(",");
            if (f.length == 4) {
                try {
                    zone = new float[]{Float.parseFloat(f[0]), Float.parseFloat(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3])};
                } catch (NumberFormatException e) {
                    zone = null;
                }
            }
        }
        pushZoneToDetector();
    }

    private void saveZone() {
        if (zone == null) return;
        float[] z = heightAdj != 0 && zoneBase != null ? zoneBase : zone; // 1.4.8: the moved height is for this game only
        prefs.edit().putString(zoneKey("zone_"), z[0] + "," + z[1] + "," + z[2] + "," + z[3]).apply();
    }

    private void loadColor() {
        detector.colorOn = prefs.getBoolean("colorOn", false);
        detector.ballY = prefs.getInt("ballY", 128);
        detector.ballU = prefs.getInt("ballU", 128);
        detector.ballV = prefs.getInt("ballV", 128);
        detector.clearIgnoreColors();
        int n = Math.min(4, prefs.getInt("ignN", 0));
        for (int k = 0; k < n; k++) {
            detector.addIgnoreColor(prefs.getInt("ignY" + k, 128), prefs.getInt("ignU" + k, 128), prefs.getInt("ignV" + k, 128));
        }
    }

}
