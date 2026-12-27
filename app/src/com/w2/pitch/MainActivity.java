package com.w2.pitch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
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
        OverlayView.Host, TextToSpeech.OnInitListener, Updater.Listener {

    private static final int SCR_START = 0, SCR_ZONE = 1, SCR_LIVE = 2, SCR_STATS = 3;
    private static final int REQ_CAMERA = 7;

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
    private Button voiceBtn, pauseBtn;
    private LinearLayout manualBox;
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
        detector.threshold = BallDetector.thresholdFor(sensitivity);
        loadZone();
        loadColor();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);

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
        right.addView(cards, Ui.lpTop(-1, -2, 10));
        Button go = Ui.primary(this, "새 경기 시작", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                game.newGame();
                game.save(prefs);
                openCamScreen(SCR_ZONE);
            }
        });
        go.setTextSize(16);
        right.addView(go, Ui.lpTop(-1, Ui.dp(50), 12));
        right.addView(Ui.secondary(this, "오늘 기록 보기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStats();
            }
        }), Ui.lpTop(-1, Ui.dp(48), 10));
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
        screen = mode;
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

        chip = Ui.text(this, "", 12, Ui.TEXT, false);
        chip.setBackground(Ui.round(0xCC0E1116, 0, 999, 0));
        chip.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        cp.leftMargin = Ui.dp(12);
        cp.topMargin = Ui.dp(12);
        camFrame.addView(chip, cp);

        LinearLayout topRight = new LinearLayout(this);
        voiceBtn = pill("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                voiceOn = !voiceOn;
                prefs.edit().putBoolean("voice", voiceOn).apply();
                updateTopButtons();
            }
        });
        pauseBtn = pill("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                paused = !paused;
                detector.paused = paused;
                updateTopButtons();
                updateChip();
            }
        });
        topRight.addView(pauseBtn, new LinearLayout.LayoutParams(-2, Ui.dp(40)));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, Ui.dp(40));
        vp.leftMargin = Ui.dp(8);
        topRight.addView(voiceBtn, vp);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        tp.rightMargin = Ui.dp(12);
        tp.topMargin = Ui.dp(8);
        camFrame.addView(topRight, tp);

        callView = new TextView(this);
        callView.setGravity(Gravity.CENTER);
        callView.setPadding(Ui.dp(26), Ui.dp(10), Ui.dp(26), Ui.dp(12));
        callView.setVisibility(View.GONE);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        clp.topMargin = Ui.dp(60);
        camFrame.addView(callView, clp);

        manualBox = Ui.vbox(this);
        TextView ml = Ui.text(this, "직접 넣기", 12, Ui.SUB2, false);
        ml.setGravity(Gravity.CENTER);
        ml.setBackground(Ui.round(0xCC0E1116, 0, 8, 0));
        ml.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
        manualBox.addView(ml);
        manualBox.addView(Ui.primary(this, "스트라이크", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addPitch(true, Float.NaN, Float.NaN);
            }
        }), Ui.lpTop(-1, Ui.dp(44), 8));
        manualBox.addView(Ui.outline(this, "볼", Ui.GREEN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addPitch(false, Float.NaN, Float.NaN);
            }
        }), Ui.lpTop(-1, Ui.dp(44), 8));
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(Ui.dp(112), -2, Gravity.BOTTOM | Gravity.START);
        mp.leftMargin = Ui.dp(12);
        mp.bottomMargin = Ui.dp(12);
        camFrame.addView(manualBox, mp);

        panelScroll = new ScrollView(this);
        panelScroll.setBackgroundColor(Ui.PANEL);

        camScreen.addView(camFrame);
        camScreen.addView(panelScroll);

        camera = new CameraController(this, texture, this);
    }

    private Button pill(String s, View.OnClickListener l) {
        Button b = Ui.secondary(this, s, l);
        b.setBackground(Ui.ripple(Ui.round(0xCC0E1116, Ui.BORDER, 999, 1)));
        b.setMinHeight(Ui.dp(40));
        b.setMinimumHeight(Ui.dp(40));
        b.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        b.setTextSize(13);
        return b;
    }

    private void updateTopButtons() {
        voiceBtn.setText(voiceOn ? "소리 켬" : "소리 끔");
        pauseBtn.setText(paused ? "다시 보기" : "잠깐 멈춤");
        pauseBtn.setTextColor(paused ? Ui.YELLOW : Ui.TEXT);
    }

    private void layoutCamScreen() {
        if (camScreen == null) return;
        boolean land = landscape();
        camScreen.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        camFrame.setLayoutParams(land ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        int portraitH = (int) (getResources().getDisplayMetrics().heightPixels * (screen == SCR_ZONE ? 0.46f : 0.40f));
        panelScroll.setLayoutParams(land ? new LinearLayout.LayoutParams(Ui.dp(250), -1) : new LinearLayout.LayoutParams(-1, portraitH));

        panelScroll.removeAllViews();
        View panel = screen == SCR_ZONE ? buildZonePanel() : buildLivePanel();
        panelScroll.addView(panel, new ScrollView.LayoutParams(-1, -2));

        boolean live = screen == SCR_LIVE;
        overlay.mode = live ? OverlayView.MODE_LIVE : OverlayView.MODE_ZONE;
        manualBox.setVisibility(live ? View.VISIBLE : View.GONE);
        voiceBtn.setVisibility(live ? View.VISIBLE : View.GONE);
        pauseBtn.setVisibility(live ? View.VISIBLE : View.GONE);
        if (!live) {
            callView.setVisibility(View.GONE);
            paused = false;
            detector.paused = false;
        }
        updateTopButtons();
        updateChip();
        if (live) refreshLive();
        overlay.invalidate();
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
        p.addView(Ui.text(this, "사각형을 끌어 홈플레이트 바로 위에 놓고, 노란 점을 끌어 크기를 맞추세요.", 13, Ui.SUB, false), Ui.lpTop(-1, -2, 6));

        p.addView(Ui.text(this, "버튼으로 맞추기", 12, Ui.SUB, false), Ui.lpTop(-1, -2, 12));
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
                prefs.edit().remove("zone_" + cam).apply();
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

    private View buildLivePanel() {
        LinearLayout p = Ui.vbox(this);
        p.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(16));
        inningText = Ui.text(this, "", 13, Ui.SUB, false);
        p.addView(inningText);
        countView = new BoardViews.CountView(this);
        p.addView(countView, Ui.lpTop(-1, -2, 10));
        View line = new View(this);
        line.setBackgroundColor(Ui.LINE);
        p.addView(line, Ui.lpTop(-1, Ui.dp(1), 10));
        totalsText = Ui.text(this, "", 13, Ui.SUB2, false);
        p.addView(totalsText, Ui.lpTop(-1, -2, 8));

        fixBtn = Ui.secondary(this, "마지막 공 판정 바꾸기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Game.Call c = game.flipLast();
                if (c == null) return;
                game.save(prefs);
                announce(c);
                refreshLive();
            }
        });
        p.addView(fixBtn, Ui.lpTop(-1, Ui.dp(44), 14));
        delBtn = Ui.secondary(this, "잘못 잡힌 공 지우기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!game.removeLast()) return;
                game.save(prefs);
                announce(new Game.Call("지웠어요", "마지막 공을 뺐어요", Ui.SUB2, null));
                refreshLive();
            }
        });
        p.addView(delBtn, Ui.lpTop(-1, Ui.dp(44), 8));
        Button stats = Ui.secondary(this, "기록 보기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStats();
            }
        });
        Button reZone = Ui.secondary(this, "존 다시", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openCamScreen(SCR_ZONE);
            }
        });
        p.addView(Ui.row(this, 8, stats, reZone), Ui.lpTop(-1, -2, 8));
        return p;
    }

    private void refreshLive() {
        if (inningText == null || screen != SCR_LIVE) return;
        List<Game.Pitch> cur = game.current();
        Game.Tally t = Game.tally(cur);
        inningText.setText(game.gameNo + "경기 · " + t.inning + "회 · " + (t.events.size() + 1) + "번째 타석");
        countView.set(t.b, t.s, t.o);
        String ratio = t.total > 0 ? Math.round(t.strikes * 100f / t.total) + "%" : "-";
        totalsText.setText("투구 " + t.total + " · 스트라이크 " + ratio + "\n삼진 " + t.k + " · 볼넷 " + t.bb);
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
        String where = "pitcher".equals(cam) ? "투수 뒤 구도" : "바닥 구도";
        String what;
        if (screen == SCR_ZONE) {
            what = "존 맞추는 중";
        } else if (paused) {
            what = "멈춤";
        } else {
            switch (detState) {
                case BallDetector.ST_TRACKING: what = "공 보는 중"; break;
                case BallDetector.ST_REST: what = "다음 공 준비 중"; break;
                case BallDetector.ST_READY: what = "판정 대기 중"; break;
                default: what = "카메라 준비 중"; break;
            }
        }
        String f = fps > 0 ? " · " + Math.round(fps) + "fps" : "";
        chip.setText(where + " · " + what + f);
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
        if (ttsReady) {
            tts.speak(c.say, TextToSpeech.QUEUE_FLUSH, null, "call");
            return;
        }
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
            tone.startTone(c.color == Ui.YELLOW || c.color == Ui.RED ? ToneGenerator.TONE_PROP_BEEP2 : ToneGenerator.TONE_PROP_BEEP, 300);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS) return;
        int r = tts.setLanguage(Locale.KOREAN);
        ttsReady = r >= TextToSpeech.LANG_AVAILABLE;
        if (ttsReady) tts.setSpeechRate(1.1f);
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
        camera.start();
    }

    private void stopCamera() {
        if (camera != null) camera.stop();
        fps = 0;
    }

    // ---------------------------------------------------------------- zone

    @Override
    public RectF zoneOnView() {
        if (zone == null || camera == null || !camera.mapReady()) return null;
        PointF a = camera.toView(zone[0], zone[1]);
        PointF b = camera.toView(zone[2], zone[3]);
        return new RectF(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.max(a.x, b.x), Math.max(a.y, b.y));
    }

    @Override
    public void setZoneFromView(RectF r, boolean done) {
        if (camera == null || !camera.mapReady()) return;
        PointF a = camera.toBuf(r.left, r.top);
        PointF b = camera.toBuf(r.right, r.bottom);
        zone = new float[]{Math.min(a.x, b.x), Math.min(a.y, b.y), Math.max(a.x, b.x), Math.max(a.y, b.y)};
        detector.setZone(zone[0], zone[1], zone[2], zone[3]);
        if (done) saveZone();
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
        if (zone != null) detector.setZone(zone[0], zone[1], zone[2], zone[3]);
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
