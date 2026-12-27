package com.w2.pitch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.os.Bundle;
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
        OverlayView.Host, TextToSpeech.OnInitListener, Updater.Listener, RemoteServer.Host, ReplayView.Host {

    private static final int SCR_START = 0, SCR_ZONE = 1, SCR_LIVE = 2, SCR_STATS = 3, SCR_VIEW = 4;
    private static final int REQ_CAMERA = 7, REQ_STORAGE = 8;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Game game;
    private int screen = SCR_START;
    private int pendingCamScreen = -1;
    private String cam = "pitcher";
    private float[] zone; // u0,v0,u1,v1 on the camera picture, null until placed
    private boolean voiceOn = true;
    private int sensitivity = 60;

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
    private TextView callView;
    private Button voiceBtn, pauseBtn, startBtn, castBtn, menuBtn, qrPill;
    private LinearLayout topBar, board;
    private TextView zoomText, modeText;
    private Button modeBtn;
    private boolean buttonMode;
    private CameraController camera;
    private final BallDetector detector = new BallDetector(this);
    private float fps;
    private int fpsTarget;
    private int detState = BallDetector.ST_WARMUP;
    private boolean paused;

    // live panel parts
    private TextView inningText, totalsText;
    private BoardViews.CountView countView;
    private Button fixBtn, delBtn;
    // zone panel parts
    private TextView colorStatus;
    private Button colorBtn;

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
    // replay, debug view, saving clips, calls out loud
    private FrameLayout replayBox;
    private ReplayView replayView;
    private boolean replayOn, debugOn, callVoice;
    private boolean lastStrike;
    private Clips.Clip lastClip, pendingSave;
    private final java.util.concurrent.atomic.AtomicBoolean dbgPosted = new java.util.concurrent.atomic.AtomicBoolean();

    private TextToSpeech tts;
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
        Ui.density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("w2pitch", MODE_PRIVATE);
        game = Game.load(prefs);
        game.save(prefs);
        cam = prefs.getString("cam", "pitcher");
        voiceOn = prefs.getBoolean("voice", true);
        sensitivity = prefs.getInt("sensitivity", 60);
        buttonMode = prefs.getBoolean("buttonMode", false);
        replayOn = prefs.getBoolean("replay", true);
        debugOn = prefs.getBoolean("debug", false);
        callVoice = prefs.getBoolean("callVoice", true);
        detector.debugOn = debugOn;
        detector.threshold = BallDetector.thresholdFor(sensitivity);
        loadZone();
        loadColor();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);

        String rc = prefs.getString("remoteCode", null);
        if (rc == null) {
            rc = String.valueOf(1000 + new java.security.SecureRandom().nextInt(9000));
            prefs.edit().putString("remoteCode", rc).apply();
        }
        remote = new RemoteServer(this, this, rc);

        tts = new TextToSpeech(this, this);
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
                if (camera != null && isCamScreen()) camera.updateTransform();
            }
        };
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displayListener, ui);

        showStart();
        updater.checkOnce();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (game.rollDay()) game.save(prefs);
        hideSystemBars();
        if (isCamScreen()) startCamera();
        if (screen == SCR_START) showStart();
        updater.onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener);
        if (remote != null) remote.stop();
        ui.removeCallbacks(publish);
        if (viewer != null) viewer.destroy();
        if (tts != null) tts.shutdown();
        if (tone != null) tone.release();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        switch (screen) {
            case SCR_START: showStart(); break;
            case SCR_STATS: showStats(); break;
            case SCR_VIEW: break;
            default:
                layoutCamScreen();
                break;
        }
    }

    @Override
    public void onBackPressed() {
        if (overlay != null && overlay.sampling) {
            setSampling(false);
            return;
        }
        if (screen == SCR_VIEW && viewer != null && viewer.canGoBack()) {
            viewer.goBack();
            return;
        }
        if (screen == SCR_START) {
            super.onBackPressed();
        } else {
            showStart();
        }
    }

    private boolean landscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean isCamScreen() {
        return screen == SCR_ZONE || screen == SCR_LIVE;
    }

    // ---------------------------------------------------------------- start screen

    private void showStart() {
        stopCamera();
        if (replayBox != null) hideReplay();
        closeViewer();
        screen = SCR_START;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean land = landscape();

        LinearLayout left = Ui.vbox(this);
        left.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, "W2-Pitch", 46, Ui.YELLOW, true);
        title.setTypeface(Ui.heavy());
        title.setIncludeFontPadding(false);
        titleRow.addView(title);
        left.addView(titleRow);
        TextView tag = Ui.text(this, "아이와 하는 투구 놀이,\n스트라이크·볼을 폰이 불러 줘요", 20, Ui.TEXT, true);
        left.addView(tag, Ui.lpTop(-2, -2, 14));
        TextView desc = Ui.text(this, "폰을 투수 뒤 삼각대에 세우거나 포수 앞 바닥에 두고, 포수와 홈플레이트가 화면에 다 보이게 놓아 주세요.", 13, Ui.SUB, false);
        left.addView(desc, Ui.lpTop(-1, -2, 12));

        LinearLayout right = Ui.vbox(this);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.addView(Ui.text(this, "카메라 위치", 13, Ui.SUB, true));
        LinearLayout cards = Ui.row(this, 10,
                camCard("pitcher", "투수 뒤 (삼각대)", "투수 머리 위 뒤에서 포수와 홈플레이트를 내려다봐요"),
                camCard("floor", "바닥 (포수 앞)", "폰을 바닥에 두고 포수와 홈플레이트를 크게 찍어요"));
        // both cards as tall as the taller one
        for (int i = 0; i < cards.getChildCount(); i++) {
            ViewGroup.LayoutParams lp = cards.getChildAt(i).getLayoutParams();
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            cards.getChildAt(i).setLayoutParams(lp);
        }
        cards.setBaselineAligned(false);
        right.addView(cards, Ui.lpTop(-1, -2, 10));
        final boolean haveZone = zone != null;
        Button go = Ui.primary(this, haveZone ? "지난번 존으로 바로 시작" : "새 경기 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                game.newGame();
                game.save(prefs);
                openCamScreen(haveZone ? SCR_LIVE : SCR_ZONE);
            }
        });
        go.setTextSize(16);
        right.addView(go, Ui.lpTop(-1, Ui.dp(50), 12));
        if (haveZone) {
            right.addView(Ui.secondary(this, "존 다시 맞추고 시작", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    game.newGame();
                    game.save(prefs);
                    openCamScreen(SCR_ZONE);
                }
            }), Ui.lpTop(-1, Ui.dp(46), 8));
        }
        right.addView(Ui.secondary(this, "오늘 기록 보기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStats();
            }
        }), Ui.lpTop(-1, Ui.dp(48), 10));
        right.addView(Ui.secondary(this, "TV로 보기 (화면 전송)", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCast();
            }
        }), Ui.lpTop(-1, Ui.dp(48), 10));
        right.addView(Ui.text(this, "두 폰으로 하기 (같은 와이파이)", 13, Ui.SUB, true), Ui.lpTop(-1, -2, 16));
        Button qrBtn = Ui.outline(this, "QR 보여주기\n카메라 폰에서", Ui.YELLOW, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRemoteDialog();
            }
        });
        qrBtn.setContentDescription("QR 보여주기, 카메라로 쓰는 폰에서 누르기");
        Button viewBtn = Ui.outline(this, "화면 보기·리모컨\n다른 폰에서", Ui.YELLOW, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askViewerAddress();
            }
        });
        viewBtn.setContentDescription("화면 보기와 리모컨, 다른 폰에서 누르기");
        Button[] two = {qrBtn, viewBtn};
        for (Button b2 : two) {
            b2.setTextSize(14);
            b2.setAllCaps(false);
            b2.setPadding(Ui.dp(6), Ui.dp(4), Ui.dp(6), Ui.dp(4));
        }
        LinearLayout twoRow = Ui.row(this, 10, qrBtn, viewBtn);
        for (Button b2 : two) {
            ViewGroup.LayoutParams lp2 = b2.getLayoutParams();
            lp2.height = ViewGroup.LayoutParams.MATCH_PARENT;
            b2.setLayoutParams(lp2);
        }
        right.addView(twoRow, Ui.lpTop(-1, Ui.dp(64), 8));
        versionView = Ui.text(this, versionLine(), 12, Ui.SUB, false);
        versionView.setGravity(Gravity.CENTER);
        right.addView(versionView, Ui.lpTop(-1, -2, 10));

        LinearLayout body = new LinearLayout(this);
        if (land) {
            body.setOrientation(LinearLayout.HORIZONTAL);
            body.setPadding(Ui.dp(36), Ui.dp(24), Ui.dp(36), Ui.dp(24));
            body.addView(left, new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.dp(360), -1);
            rp.leftMargin = Ui.dp(32);
            body.addView(right, rp);
        } else {
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(Ui.dp(24), Ui.dp(48), Ui.dp(24), Ui.dp(32));
            body.addView(left, Ui.lp(-1, -2));
            body.addView(right, Ui.lpTop(-1, -2, 32));
        }
        setScreen(scroll(body, land));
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

    private View camCard(final String id, String label, String desc) {
        boolean on = id.equals(cam);
        LinearLayout c = Ui.vbox(this);
        c.setPadding(Ui.dp(12), Ui.dp(12), Ui.dp(12), Ui.dp(12));
        c.setBackground(Ui.ripple(Ui.round(on ? Ui.CARD_ON : Ui.PANEL, on ? Ui.YELLOW : Ui.BORDER, 14, 2)));
        c.addView(Ui.text(this, label, 15, Ui.TEXT, true));
        c.addView(Ui.text(this, desc, 12, Ui.SUB, false), Ui.lpTop(-1, -2, 4));
        c.setClickable(true);
        c.setContentDescription(label + (on ? ", 선택됨" : ""));
        c.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cam = id;
                prefs.edit().putString("cam", cam).apply();
                loadZone();
                showStart();
            }
        });
        return c;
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

    private void setScreen(View v) {
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
    }

    // ---------------------------------------------------------------- stats screen

    private void showStats() {
        stopCamera();
        screen = SCR_STATS;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean land = landscape();

        int total = 0, strikes = 0, k = 0, bb = 0;
        SpannableStringBuilder results = new SpannableStringBuilder();
        int games = game.gameCount();
        Game.Tally curT = null;
        for (int g = 1; g <= games; g++) {
            List<Game.Pitch> ps = game.ofGame(g);
            if (ps.isEmpty()) continue;
            Game.Tally t = Game.tally(ps);
            total += t.total;
            strikes += t.strikes;
            k += t.k;
            bb += t.bb;
            if (games > 1) appendChip(results, g + "경기:", Ui.SUB);
            for (String e : t.events) appendChip(results, e, "삼진".equals(e) ? Ui.RED : Ui.GREEN);
            if (t.total > t.curStart) appendChip(results, "진행 중 " + t.b + "볼 " + t.s + "스트", Ui.SUB);
            if (g == game.gameNo) curT = t;
            if (games > 1 && g < games) results.append("\n");
        }

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.text(this, "오늘 기록", 22, Ui.TEXT, true));
        String sub = new SimpleDateFormat("M월 d일", Locale.KOREA).format(new Date());
        if (games > 0) sub += " · " + Math.max(1, countGames()) + "경기";
        if (curT != null) sub += " · 지금 " + curT.inning + "회";
        TextView subT = Ui.text(this, sub, 13, Ui.SUB, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1);
        sp.leftMargin = Ui.dp(10);
        header.addView(subT, sp);
        TextView brand = Ui.text(this, "W2-Pitch", 16, Ui.YELLOW, true);
        brand.setTypeface(Ui.heavy());
        header.addView(brand);

        String ratio = total > 0 ? Math.round(strikes * 100f / total) + "%" : "-";
        LinearLayout cards = Ui.vbox(this);
        cards.addView(Ui.row(this, 10, statCard("던진 공", String.valueOf(total), Ui.TEXT),
                statCard("스트라이크 비율", ratio, Ui.YELLOW)));
        cards.addView(Ui.row(this, 10, statCard("삼진", String.valueOf(k), Ui.RED),
                statCard("볼넷", String.valueOf(bb), Ui.GREEN)), Ui.lpTop(-1, -2, 10));
        cards.addView(Ui.text(this, "타석 결과", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        TextView res = Ui.text(this, "", 13, Ui.TEXT, false);
        res.setLineSpacing(Ui.dp(4), 1f);
        if (results.length() == 0) {
            res.setText("아직 던진 공이 없어요");
            res.setTextColor(Ui.SUB);
        } else {
            res.setText(results);
        }
        cards.addView(res, Ui.lpTop(-1, -2, 6));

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
        Button home = Ui.secondary(this, "처음 화면", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStart();
            }
        });
        LinearLayout buttons = new LinearLayout(this);
        buttons.addView(cont, new LinearLayout.LayoutParams(0, Ui.dp(46), 2));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, Ui.dp(46), 1);
        bp.leftMargin = Ui.dp(10);
        buttons.addView(newG, bp);
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(0, Ui.dp(46), 1);
        bp2.leftMargin = Ui.dp(10);
        buttons.addView(home, bp2);

        TextView clear = Ui.text(this, "오늘 기록 지우기", 13, Ui.SUB, false);
        clear.setPadding(Ui.dp(8), Ui.dp(12), Ui.dp(8), Ui.dp(12));
        clear.setGravity(Gravity.CENTER);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClear();
            }
        });

        LinearLayout body = Ui.vbox(this);
        body.setPadding(Ui.dp(24), Ui.dp(land ? 18 : 36), Ui.dp(24), Ui.dp(18));
        body.addView(header);
        if (land) {
            LinearLayout mid = new LinearLayout(this);
            mid.addView(cards, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.dp(320), -2);
            cp.leftMargin = Ui.dp(20);
            mid.addView(chartBox, cp);
            body.addView(mid, Ui.lpTop(-1, -2, 14));
        } else {
            body.addView(cards, Ui.lpTop(-1, -2, 16));
            body.addView(chartBox, Ui.lpTop(-1, -2, 16));
        }
        body.addView(buttons, Ui.lpTop(-1, -2, 16));
        body.addView(clear, Ui.lpTop(-1, -2, 4));
        setScreen(scroll(body, false));
    }

    private int countGames() {
        int n = 0;
        for (int g = 1; g <= game.gameCount(); g++) if (!game.ofGame(g).isEmpty()) n++;
        return n;
    }

    private void confirmClear() {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("오늘 기록을 지울까요?")
                .setMessage("오늘 던진 공 기록이 모두 지워지고 되돌릴 수 없어요.")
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
        c.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        c.setBackground(Ui.round(Ui.PANEL, 0, 14, 0));
        c.addView(Ui.text(this, label, 12, Ui.SUB, false));
        TextView v = Ui.text(this, value, 28, color, true);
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
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQ_STORAGE) {
            Clips.Clip c = pendingSave;
            pendingSave = null;
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && c != null) saveClip(c);
            else Toast.makeText(this, "저장 공간을 허용해야 영상을 저장할 수 있어요", Toast.LENGTH_LONG).show();
            return;
        }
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

    private void buildCamScreen() {
        camScreen = new LinearLayout(this);
        camScreen.setBackgroundColor(Ui.BG);

        camFrame = new FrameLayout(this);
        camFrame.setBackgroundColor(Ui.CAM_BG);
        texture = new TextureView(this);
        camFrame.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        overlay = new OverlayView(this, this);
        camFrame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        overlay.debugOn = debugOn;

        // slow replay of the last pitch, over the camera picture
        replayBox = new FrameLayout(this);
        replayView = new ReplayView(this, this);
        replayBox.addView(replayView, new FrameLayout.LayoutParams(-1, -1));
        replayView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideReplay();
            }
        });
        LinearLayout rb = new LinearLayout(this);
        rb.setGravity(Gravity.CENTER);
        Button replayAgain = pill("다시", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (replayView.clip() != null) replayView.play(replayView.clip());
            }
        });
        replayAgain.setContentDescription("느린 화면 다시 보기");
        Button save = pill("영상 저장", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (replayView.clip() != null) saveClip(replayView.clip());
            }
        });
        save.setContentDescription("이 투구 영상을 갤러리에 저장");
        Button close = pill("닫기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideReplay();
            }
        });
        Button[] rbs = {replayAgain, save, close};
        for (Button b : rbs) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(40));
            lp.leftMargin = lp.rightMargin = Ui.dp(4);
            rb.addView(b, lp);
        }
        FrameLayout.LayoutParams rblp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        rblp.bottomMargin = Ui.dp(14);
        replayBox.addView(rb, rblp);
        replayBox.setVisibility(View.GONE);
        camFrame.addView(replayBox, new FrameLayout.LayoutParams(-1, -1));

        // top bar: state on the left, buttons in one row on the right
        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xB30E1116);
        topBar.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(8), Ui.dp(6));
        chip = Ui.text(this, "", 13, Ui.TEXT, false);
        chip.setSingleLine(true);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topBar.addView(chip, new LinearLayout.LayoutParams(0, -2, 1));
        startBtn = Ui.primary(this, "투구 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                armPitch();
            }
        });
        startBtn.setTextSize(13);
        startBtn.setMinHeight(Ui.dp(38));
        startBtn.setMinimumHeight(Ui.dp(38));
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
        Button[] bs = {startBtn, pauseBtn, voiceBtn, castBtn, qrPill, menuBtn};
        for (Button b : bs) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, Ui.dp(38));
            lp.leftMargin = Ui.dp(6);
            topBar.addView(b, lp);
        }
        camFrame.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        callView = new TextView(this);
        callView.setGravity(Gravity.CENTER);
        callView.setPadding(Ui.dp(26), Ui.dp(10), Ui.dp(26), Ui.dp(12));
        callView.setVisibility(View.GONE);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        clp.topMargin = Ui.dp(64);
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
    }

    private Button pill(String s, View.OnClickListener l) {
        Button b = Ui.secondary(this, s, l);
        b.setBackground(Ui.ripple(Ui.round(0xCC0E1116, Ui.BORDER, 999, 1)));
        b.setMinHeight(Ui.dp(38));
        b.setMinimumHeight(Ui.dp(38));
        b.setMinWidth(Ui.dp(44));
        b.setMinimumWidth(Ui.dp(44));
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
        boolean live = screen == SCR_LIVE;
        startBtn.setVisibility(live && buttonMode ? View.VISIBLE : View.GONE);
        pauseBtn.setVisibility(live ? View.VISIBLE : View.GONE);
        voiceBtn.setVisibility(live ? View.VISIBLE : View.GONE);
        menuBtn.setVisibility(live ? View.VISIBLE : View.GONE);
        castBtn.setVisibility(View.VISIBLE);
        qrPill.setVisibility(View.VISIBLE);
    }

    private void layoutCamScreen() {
        if (camScreen == null) return;
        boolean land = landscape();
        boolean live = screen == SCR_LIVE;
        camScreen.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        camFrame.setLayoutParams(land ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        int portraitH = (int) (getResources().getDisplayMetrics().heightPixels * 0.46f);
        panelScroll.setLayoutParams(land ? new LinearLayout.LayoutParams(Ui.dp(250), -1) : new LinearLayout.LayoutParams(-1, portraitH));
        panelScroll.removeAllViews();
        if (live) {
            panelScroll.setVisibility(View.GONE);
            buildBoard(land);
            board.setVisibility(View.VISIBLE);
        } else {
            panelScroll.setVisibility(View.VISIBLE);
            panelScroll.addView(buildZonePanel(), new ScrollView.LayoutParams(-1, -2));
            board.setVisibility(View.GONE);
            callView.setVisibility(View.GONE);
            hideReplay();
            paused = false;
            detector.paused = false;
        }
        detector.buttonMode = live && buttonMode;
        overlay.mode = live ? OverlayView.MODE_LIVE : OverlayView.MODE_ZONE;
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
        View[] vs = {texture, overlay, replayBox};
        for (View v : vs) {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) v.getLayoutParams();
            if (p.rightMargin != right || p.bottomMargin != bottom || p.topMargin != top) {
                p.rightMargin = right;
                p.bottomMargin = bottom;
                p.topMargin = top;
                v.setLayoutParams(p);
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
        p.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(16));
        p.addView(Ui.text(this, "스트라이크 존 맞추기", 17, Ui.TEXT, true));
        p.addView(Ui.text(this, "두 손가락으로 벌려 확대하고, 사각형을 끌어 홈플레이트 바로 위에 놓으세요. 노란 점을 끌면 크기가 바뀌어요.", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 6));

        p.addView(Ui.text(this, "화면 확대", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        zoomText = Ui.text(this, "", 14, Ui.TEXT, true);
        zoomText.setGravity(Gravity.CENTER);
        Button out = Ui.secondary(this, "축소", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomStep(1f / 1.25f);
            }
        });
        Button in = Ui.secondary(this, "확대", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomStep(1.25f);
            }
        });
        p.addView(Ui.row(this, 6, out, zoomText, in), Ui.lpTop(-1, -2, 6));
        updateZoomText();

        p.addView(Ui.text(this, "존을 버튼으로 맞추기", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
        p.addView(Ui.row(this, 6, nudge("위로", 0, -1, 0), nudge("아래로", 0, 1, 0), nudge("크게", 0, 0, 1)), Ui.lpTop(-1, -2, 6));
        p.addView(Ui.row(this, 6, nudge("왼쪽", -1, 0, 0), nudge("오른쪽", 1, 0, 0), nudge("작게", 0, 0, -1)), Ui.lpTop(-1, -2, 6));

        p.addView(Ui.text(this, "공 찾는 민감도", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 14));
        SeekBar sb = new SeekBar(this);
        sb.setMax(100);
        sb.setProgress(sensitivity);
        sb.setProgressTintList(ColorStateList.valueOf(Ui.YELLOW));
        sb.setThumbTintList(ColorStateList.valueOf(Ui.YELLOW));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                sensitivity = v;
                detector.threshold = BallDetector.thresholdFor(v);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                prefs.edit().putInt("sensitivity", sensitivity).apply();
            }
        });
        p.addView(sb, Ui.lpTop(-1, -2, 2));
        p.addView(Ui.text(this, "공을 자주 놓치면 오른쪽, 엉뚱한 게 잡히면 왼쪽으로", 11, Ui.SUB, false));

        p.addView(Ui.text(this, "투구 시작 방법", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 14));
        modeText = Ui.text(this, "", 12, Ui.SUB2, false);
        p.addView(modeText, Ui.lpTop(-1, -2, 4));
        modeBtn = Ui.secondary(this, "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setButtonMode(!buttonMode);
            }
        });
        p.addView(modeBtn, Ui.lpTop(-1, Ui.dp(44), 6));
        updateModeUi();

        p.addView(Ui.text(this, "공 색 (선택)", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 14));
        colorStatus = Ui.text(this, "", 12, Ui.SUB2, false);
        p.addView(colorStatus, Ui.lpTop(-1, -2, 4));
        colorBtn = Ui.secondary(this, "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (detector.colorOn) {
                    detector.colorOn = false;
                    prefs.edit().putBoolean("colorOn", false).apply();
                    updateColorUi();
                } else {
                    setSampling(true);
                }
            }
        });
        p.addView(colorBtn, Ui.lpTop(-1, Ui.dp(44), 6));
        updateColorUi();

        p.addView(Ui.secondary(this, "처음 위치로", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zone = null;
                prefs.edit().remove("zone_" + cam).remove("zoom_" + cam).apply();
                if (camera != null) camera.setZoom(1f, 0.5f, 0.5f);
                updateZoomText();
                ensureZone();
                overlay.invalidate();
            }
        }), Ui.lpTop(-1, Ui.dp(44), 16));
        p.addView(Ui.primary(this, "완료, 판정 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (zone == null) {
                    Toast.makeText(MainActivity.this, "카메라 화면이 뜬 뒤에 눌러 주세요", Toast.LENGTH_SHORT).show();
                    return;
                }
                saveZone();
                saveZoom();
                openCamScreen(SCR_LIVE);
            }
        }), Ui.lpTop(-1, Ui.dp(46), 8));
        return p;
    }

    private Button nudge(String label, final int dx, final int dy, final int ds) {
        Button b = Ui.secondary(this, label, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RectF z = zoneOnView();
                if (z == null) return;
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
        });
        b.setTextSize(13);
        b.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        return b;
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
        String s = prefs.getString("zoom_" + cam, null);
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
        prefs.edit().putString("zoom_" + cam, camera.zoom() + "," + (c[0] + c[2] / 2f) + "," + (c[1] + c[3] / 2f)).apply();
    }

    // ---------------------------------------------------------------- start button (remote)

    private void setButtonMode(boolean on) {
        buttonMode = on;
        prefs.edit().putBoolean("buttonMode", on).apply();
        detector.buttonMode = on && screen == SCR_LIVE;
        updateModeUi();
        updateTopButtons();
        updateChip();
    }

    private void updateModeUi() {
        if (modeText == null) return;
        if (buttonMode) {
            modeText.setText("버튼 모드 · 블루투스 리모컨이나 볼륨 버튼, 화면의 투구 시작 버튼을 누른 뒤 4초 동안만 공을 봐요");
            modeBtn.setText("자동으로 바꾸기");
        } else {
            modeText.setText("자동 · 공이 오면 알아서 판정해요");
            modeBtn.setText("리모컨 버튼으로 시작하기");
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
    private void openCast() {
        Intent[] tries = {
                new Intent().setClassName("com.samsung.android.smartmirroring", "com.samsung.android.smartmirroring.CastingDialog"),
                new Intent("android.settings.CAST_SETTINGS"),
                new Intent("android.settings.WIFI_DISPLAY_SETTINGS"),
        };
        for (Intent i : tries) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (RuntimeException ignored) {
            }
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("TV로 보기")
                .setMessage("화면 위에서 아래로 두 번 내려 빠른 설정을 열고, 스마트뷰(화면 전송)를 눌러 TV를 고르세요.")
                .setPositiveButton("확인", null)
                .show();
    }

    private void showLiveMenu(View anchor) {
        String[] items = {"기록 보기", "존·확대 다시 맞추기",
                buttonMode ? "투구 시작: 자동으로 바꾸기" : "투구 시작: 리모컨 버튼으로 바꾸기",
                "다른 폰으로 보기·리모컨",
                "직전 투구 다시 보기",
                "방금 3초 영상 저장",
                "판정 후 다시 보기: " + (replayOn ? "켜짐 (누르면 끄기)" : "꺼짐 (누르면 켜기)"),
                "감지 확인 모드: " + (debugOn ? "켜짐 (누르면 끄기)" : "꺼짐 (누르면 켜기)"),
                "판정 외치기: " + (callVoice ? "켜짐 (누르면 끄기)" : "꺼짐 (누르면 켜기)"),
                "처음 화면"};
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: showStats(); break;
                            case 1: openCamScreen(SCR_ZONE); break;
                            case 2: setButtonMode(!buttonMode); break;
                            case 3: showRemoteDialog(); break;
                            case 4:
                                if (lastClip != null) showReplay(lastClip);
                                else Toast.makeText(MainActivity.this, "아직 다시 볼 투구가 없어요", Toast.LENGTH_SHORT).show();
                                break;
                            case 5:
                                detector.requestManualClip();
                                Toast.makeText(MainActivity.this, "방금 3초를 저장하는 중이에요", Toast.LENGTH_SHORT).show();
                                break;
                            case 6:
                                replayOn = !replayOn;
                                prefs.edit().putBoolean("replay", replayOn).apply();
                                break;
                            case 7:
                                debugOn = !debugOn;
                                prefs.edit().putBoolean("debug", debugOn).apply();
                                detector.debugOn = debugOn;
                                overlay.debugOn = debugOn;
                                overlay.invalidate();
                                break;
                            case 8:
                                callVoice = !callVoice;
                                prefs.edit().putBoolean("callVoice", callVoice).apply();
                                break;
                            default: showStart(); break;
                        }
                    }
                })
                .show();
    }

    private void updateColorUi() {
        if (colorStatus == null) return;
        if (detector.colorOn) {
            SpannableStringBuilder sb = new SpannableStringBuilder("● ");
            sb.setSpan(new ForegroundColorSpan(yuvToRgb(detector.ballY, detector.ballU, detector.ballV)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append("이 색 공만 봐요");
            colorStatus.setText(sb);
            colorBtn.setText("공 색 끄기");
        } else {
            colorStatus.setText("꺼짐 · 움직이는 것만 봐요. 색이 또렷한 공이면 알려 주세요.");
            colorBtn.setText("공 색 알려 주기");
        }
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
        overlay.sampling = on;
        overlay.invalidate();
    }

    @Override
    public void onSampleTap(float x, float y) {
        setSampling(false);
        if (camera == null || !camera.mapReady()) return;
        PointF b = camera.toBuf(x, y);
        if (b.x < 0 || b.y < 0 || b.x > 1 || b.y > 1) return;
        detector.requestSample(b.x, b.y);
    }

    @Override
    public void onColorSampled(int y, int u, int v) {
        prefs.edit().putBoolean("colorOn", true).putInt("ballY", y).putInt("ballU", u).putInt("ballV", v).apply();
        ui.post(new Runnable() {
            @Override
            public void run() {
                updateColorUi();
            }
        });
    }

    // ---------------------------------------------------------------- score board (play mode)

    private void buildBoard(boolean land) {
        board.removeAllViews();
        FrameLayout.LayoutParams bp;
        if (land) {
            bp = new FrameLayout.LayoutParams(Ui.dp(270), -2, Gravity.END | Gravity.CENTER_VERTICAL);
            bp.rightMargin = Ui.dp(10);
            bp.topMargin = Ui.dp(56);
            bp.bottomMargin = Ui.dp(10);
        } else {
            bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            bp.leftMargin = bp.rightMargin = bp.bottomMargin = Ui.dp(10);
        }
        board.setLayoutParams(bp);

        inningText = Ui.text(this, "", 14, Ui.SUB2, true);
        board.addView(inningText);
        countView = new BoardViews.CountView(this);
        countView.scale = land ? 1.3f : 1.25f;
        LinearLayout.LayoutParams cp = Ui.lpTop(-2, -2, 10);
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        board.addView(countView, cp);
        totalsText = Ui.text(this, "", 13, Ui.SUB2, false);
        board.addView(totalsText, Ui.lpTop(-1, -2, 8));

        Button s = Ui.primary(this, "스트라이크", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addPitch(true, Float.NaN, Float.NaN);
            }
        });
        Button b = Ui.outline(this, "볼", Ui.GREEN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addPitch(false, Float.NaN, Float.NaN);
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
        TextView hint = Ui.text(this, "직접 넣기", 11, Ui.SUB, false);
        board.addView(hint, Ui.lpTop(-1, -2, 10));
        board.addView(Ui.row(this, 8, s, b), Ui.lpTop(-1, Ui.dp(46), 4));
        board.addView(Ui.row(this, 8, fixBtn, delBtn), Ui.lpTop(-1, Ui.dp(44), 8));
    }

    private void refreshLive() {
        if (inningText == null || screen != SCR_LIVE) return;
        List<Game.Pitch> cur = game.current();
        Game.Tally t = Game.tally(cur);
        inningText.setText(game.gameNo + "경기 · " + t.inning + "회 · " + (t.events.size() + 1) + "번째 타석");
        countView.set(t.b, t.s, t.o);
        String ratio = t.total > 0 ? Math.round(t.strikes * 100f / t.total) + "%" : "-";
        totalsText.setText("투구 " + t.total + " · 스트라이크 " + ratio + " · 삼진 " + t.k + " · 볼넷 " + t.bb);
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
        Game.Tally t = Game.tally(cur);
        return new ArrayList<Game.Pitch>(cur.subList(Math.min(t.curStart, cur.size()), cur.size()));
    }

    private void updateChip() {
        if (chip == null) return;
        String what;
        int color = Ui.TEXT;
        if (screen == SCR_ZONE) {
            what = ("pitcher".equals(cam) ? "투수 뒤 구도" : "바닥 구도") + " · 존 맞추는 중";
        } else if (paused) {
            what = "멈춤";
            color = Ui.YELLOW;
        } else {
            switch (detState) {
                case BallDetector.ST_TRACKING: what = "공 보는 중"; color = Ui.YELLOW; break;
                case BallDetector.ST_REST: what = "다음 공 준비 중"; break;
                case BallDetector.ST_READY: what = "자동 판정 대기"; color = Ui.GREEN; break;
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
        chipWhat = what;
        chipColor = color;
        String f = fps > 0 ? "   " + Math.round(fps) + "fps" : "";
        if (remote != null && remote.viewerConnected()) f += "   다른 폰 연결됨";
        chip.setText(what + f);
        chip.setTextColor(color);
    }

    // ---------------------------------------------------------------- pitches

    private void addPitch(boolean strike, float nx, float ny) {
        Game.Pitch p = new Game.Pitch();
        p.strike = strike;
        p.nx = nx;
        p.ny = ny;
        Game.Call c = game.add(p);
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
        callView.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideCall);
        ui.postDelayed(hideCall, 1800);
        if (voiceOn && c.say != null) speak(c);
    }

    private void speak(Game.Call c) {
        if (ttsReady && callVoice) {
            Bundle b = new Bundle();
            b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
            tts.speak(c.say, TextToSpeech.QUEUE_FLUSH, b, "call");
            return;
        }
        beep(c.color == Ui.YELLOW || c.color == Ui.RED ? ToneGenerator.TONE_PROP_BEEP2 : ToneGenerator.TONE_PROP_BEEP, 300);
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

    // ---------------------------------------------------------------- replay, debug view, saving clips

    @Override
    public void onClip(final Clips.Clip clip) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (clip.manual) {
                    saveClip(clip);
                    return;
                }
                clip.strike = lastStrike;
                lastClip = clip;
                if (replayOn && screen == SCR_LIVE && movedPanel.getVisibility() != View.VISIBLE) showReplay(clip);
            }
        });
    }

    private void showReplay(Clips.Clip c) {
        if (screen != SCR_LIVE || camera == null || !camera.mapReady()) return;
        replayBox.setVisibility(View.VISIBLE);
        replayView.play(c);
    }

    private void hideReplay() {
        if (replayBox == null) return;
        replayView.stop();
        replayBox.setVisibility(View.GONE);
    }

    @Override
    public void onReplayDone() {
        hideReplay();
    }

    private void saveClip(final Clips.Clip c) {
        if (android.os.Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingSave = c;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        Toast.makeText(this, "영상을 저장하는 중이에요", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    String name = ClipSaver.save(getApplicationContext(), c);
                    msg = "갤러리의 Movies/W2-Pitch 폴더에 저장했어요\n" + name;
                } catch (Throwable e) {
                    msg = "영상을 저장하지 못했어요" + (e.getMessage() != null ? ": " + e.getMessage() : "");
                }
                final String m = msg;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "w2-save").start();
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
                hideReplay();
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
                if (screen != SCR_LIVE) return;
                if ("arm".equals(a)) armPitch();
                else if ("flip".equals(a)) flipLastCall();
                else if ("undo".equals(a)) removeLastCall();
                else if ("resume".equals(a) && detector.isMoved()) resumeAfterMove();
            }
        });
    }

    private final Runnable publish = new Runnable() {
        @Override
        public void run() {
            if (remote == null || !remote.running()) return;
            remote.state = buildState();
            ui.postDelayed(this, 300);
        }
    };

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
        sb.append(",\"arm\":").append(String.format(Locale.US, "%.1f", detector.armLeft));
        sb.append(",\"pts\":[");
        List<Game.Pitch> ab = cur.subList(Math.min(t.curStart, cur.size()), cur.size());
        boolean first = true;
        for (Game.Pitch p : ab) {
            if (!p.hasPos()) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append(String.format(Locale.US, "[%.3f,%.3f,%d]", p.nx, p.ny, p.strike ? 1 : 0));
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
                    + "· 다른 폰의 카메라로 이 QR을 찍으면 인터넷 창에서 바로 열려요.\n"
                    + "· 또는 다른 폰의 W2-Pitch 시작 화면에서 '화면 보기·리모컨'을 누르고 위 주소를 넣어도 돼요.\n"
                    + "이 폰은 새 경기 시작 > 존 맞추기 > 완료로 판정 화면까지 가 주세요. 그래야 다른 폰에 판정이 나와요. 인터넷은 필요 없어요.", 13, Ui.SUB, false);
            box.addView(how, Ui.lpTop(-1, -2, 10));
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("다른 폰으로 보기·리모컨")
                .setView(scroll(box, false))
                .setPositiveButton("닫기", null)
                .setNegativeButton("연결 끊기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        remote.stop();
                        ui.removeCallbacks(publish);
                        updateChip();
                    }
                })
                .show();
    }

    private static android.graphics.Bitmap qrBitmap(QrCode qr) {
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

    /** Second phone: ask for the address the camera phone shows, then open it. */
    private void askViewerAddress() {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        in.setTextColor(Ui.TEXT);
        in.setHint("예: 192.168.0.12:8765/1234");
        in.setHintTextColor(Ui.SUB);
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        in.setText(prefs.getString("viewerAddr", ""));
        in.setSelection(in.getText().length());
        LinearLayout box = Ui.vbox(this);
        box.setPadding(Ui.dp(22), Ui.dp(8), Ui.dp(22), Ui.dp(4));
        box.addView(Ui.text(this, "카메라 폰에서 메뉴 > 다른 폰으로 보기·리모컨을 열면 나오는 주소를 넣어 주세요. "
                + "QR은 이 폰의 카메라 앱으로 찍어도 돼요. 두 폰이 같은 와이파이에 있어야 해요.", 13, Ui.SUB2, false));
        box.addView(in, Ui.lpTop(-1, -2, 10));
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("다른 폰 화면 보기")
                .setView(box)
                .setPositiveButton("연결", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String a = in.getText().toString().trim();
                        if (a.isEmpty()) return;
                        prefs.edit().putString("viewerAddr", a).apply();
                        if (!a.startsWith("http://") && !a.startsWith("https://")) a = "http://" + a;
                        openViewer(a);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void openViewer(String url) {
        stopCamera();
        closeViewer();
        screen = SCR_VIEW;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        viewer = new android.webkit.WebView(this);
        viewer.setBackgroundColor(Ui.BG);
        viewer.getSettings().setJavaScriptEnabled(true);
        viewer.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public void onReceivedError(android.webkit.WebView v, int code, String desc, String failing) {
                Toast.makeText(MainActivity.this, "카메라 폰에 연결하지 못했어요. 주소와 와이파이를 확인해 주세요", Toast.LENGTH_LONG).show();
            }
        });
        viewer.loadUrl(url);
        setScreen(viewer);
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
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (screen != SCR_LIVE || zone == null || camera == null || !camera.mapReady()) return;
                hideReplay();
                RectF z = zoneOnView();
                PointF pt = camera.toView(u, v);
                float nx = (pt.x - z.left) / z.width();
                float ny = (pt.y - z.top) / z.height();
                // the ball counts if any part of it touches the zone
                boolean strike = nx >= -0.08f && nx <= 1.08f && ny >= -0.06f && ny <= 1.06f;
                float[] tv = new float[track.length];
                for (int i = 0; i + 1 < track.length; i += 2) {
                    PointF q = camera.toView(track[i], track[i + 1]);
                    tv[i] = q.x;
                    tv[i + 1] = q.y;
                }
                overlay.showTrack(tv);
                lastStrike = strike;
                addPitch(strike, nx, ny);
            }
        });
    }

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
        if (camera == null || !isCamScreen()) return;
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
        pushZoneToDetector();
        if (done) saveZone();
    }

    private void pushZoneToDetector() {
        if (zone == null || camera == null) return;
        PointF a = camera.fieldToBuf(zone[0], zone[1]);
        PointF b = camera.fieldToBuf(zone[2], zone[3]);
        detector.setZone(a.x, a.y, b.x, b.y);
    }

    /** Puts the zone where the mockup had it for this camera spot, the first time. */
    private void ensureZone() {
        if (zone != null || camera == null || !camera.mapReady()) return;
        float p0, q0, p1, q1;
        if ("pitcher".equals(cam)) {
            p0 = 0.454f; q0 = 0.477f; p1 = 0.547f; q1 = 0.662f;
        } else {
            p0 = 0.409f; q0 = 0.431f; p1 = 0.591f; q1 = 0.821f;
        }
        float l = camera.offX + p0 * camera.dispW, t = camera.offY + q0 * camera.dispH;
        float r = camera.offX + p1 * camera.dispW, b = camera.offY + q1 * camera.dispH;
        setZoneFromView(new RectF(l, t, r, b), true);
    }

    private void loadZone() {
        String s = prefs.getString("zone_" + cam, null);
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
        prefs.edit().putString("zone_" + cam, zone[0] + "," + zone[1] + "," + zone[2] + "," + zone[3]).apply();
    }

    private void loadColor() {
        detector.colorOn = prefs.getBoolean("colorOn", false);
        detector.ballY = prefs.getInt("ballY", 128);
        detector.ballU = prefs.getInt("ballU", 128);
        detector.ballV = prefs.getInt("ballV", 128);
    }

    @SuppressWarnings("unused")
    private static void removeFromParent(View v) {
        if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }
}
