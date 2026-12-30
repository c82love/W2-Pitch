package com.w2.pitch;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.2.3: the 음성 tab of both settings screens. One row per word or sound effect:
 * "▶ 듣기 | 녹음 | 파일 변경 | 기본으로". Rows update in place, so the list keeps its scroll position.
 */
final class VoicePanel {
    static final int REQ_FILE = 61, REQ_MIC = 62;

    private static String pendingKey;
    private static Activity act;
    private static Voice voice;
    private static final List<Runnable> rows = new ArrayList<Runnable>();

    private VoicePanel() {
    }

    static boolean fxOn(SharedPreferences p) {
        return p.getBoolean("fx_on", true);
    }

    static boolean batVoiceOn(SharedPreferences p) {
        return p.getBoolean("bat_voice", true);
    }

    /** The tab's whole content (it scrolls). */
    static View build(final Activity a, final Voice v, final SharedPreferences prefs, boolean land, boolean batting) {
        act = a;
        voice = v;
        rows.clear();

        LinearLayout box = Ui.vbox(a);

        // switches at the top
        List<View> top = new ArrayList<View>();
        top.add(Ui.cell(a, "효과음 (미트·배트·관중)", seg(a, new String[]{"켬", "끔"}, fxOn(prefs) ? 0 : 1, new Ui.IntPick() {
            public void pick(int i) {
                prefs.edit().putBoolean("fx_on", i == 0).apply();
            }
        })));
        if (batting) {
            top.add(Ui.cell(a, "결과 외치기", seg(a, new String[]{"켬", "끔"}, batVoiceOn(prefs) ? 0 : 1, new Ui.IntPick() {
                public void pick(int i) {
                    prefs.edit().putBoolean("bat_voice", i == 0).apply();
                }
            })));
        }
        box.addView(Ui.grid(a, 2, top, null, 8));

        TextView hint = Ui.text(a, "단어마다 내 목소리로 녹음하거나 소리 파일을 넣을 수 있어요. 넣은 소리는 이 폰 안에만 저장돼요. 파일은 mp3·m4a·wav·ogg, 8초·4MB까지예요. "
                + "아무것도 안 넣으면 폰 목소리가 읽어요.", 12, Ui.SUB, false);
        box.addView(hint, Ui.lpTop(-1, -2, 10));

        int cols = land ? 2 : 1;
        addGroup(a, box, "투구", 0, Voice.GROUP_BAT, cols);
        addGroup(a, box, "타격", Voice.GROUP_BAT, Voice.GROUP_GAME, cols);
        addGroup(a, box, "경기", Voice.GROUP_GAME, Voice.KEYS.length, cols);
        List<View> fx = new ArrayList<View>();
        for (int i = 0; i < Voice.FX_KEYS.length; i++) fx.add(row(a, Voice.FX_KEYS[i], true));
        box.addView(header(a, "효과음"), Ui.lpTop(-1, -2, 14));
        box.addView(Ui.grid(a, cols, fx, null, 8), Ui.lpTop(-1, -2, 6));

        ScrollView sv = new ScrollView(a);
        sv.addView(box, new ScrollView.LayoutParams(-1, -2));
        Ui.keepScroll(sv, (batting ? "bat" : "set") + "V" + (land ? "L" : "P")); // 1.4.2: a button press keeps the place
        return sv;
    }

    private static void addGroup(Activity a, LinearLayout box, String name, int from, int to, int cols) {
        List<View> cells = new ArrayList<View>();
        for (int i = from; i < to; i++) cells.add(row(a, Voice.KEYS[i], false));
        box.addView(header(a, name), Ui.lpTop(-1, -2, 14));
        box.addView(Ui.grid(a, cols, cells, null, 8), Ui.lpTop(-1, -2, 6));
    }

    private static TextView header(Activity a, String s) {
        return Ui.text(a, s, 14, Ui.YELLOW, true);
    }

    private static Button[] seg(Activity a, String[] names, int sel, final Ui.IntPick pick) {
        final Button[] bs = new Button[names.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            bs[i] = Ui.choice(a, names[i], i == sel, new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    for (int j = 0; j < bs.length; j++) Ui.setChoice(bs[j], j == k);
                    pick.pick(k);
                }
            });
        }
        return bs;
    }

    /** One word or effect: its name and what plays now, then the four buttons. */
    private static View row(final Activity a, final String key, final boolean effect) {
        LinearLayout card = Ui.vbox(a);
        card.setBackground(Ui.round(Ui.PANEL, Ui.LINE, 14, 1));
        card.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(a, Voice.word(key), 15, Ui.TEXT, true);
        name.setSingleLine(true);
        head.addView(name, new LinearLayout.LayoutParams(-2, -2));
        final TextView state = Ui.text(a, "", 12, Ui.SUB, false);
        state.setSingleLine(true);
        state.setEllipsize(android.text.TextUtils.TruncateAt.END);
        state.setGravity(Gravity.END);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, -2, 1);
        sp.leftMargin = Ui.dp(8);
        head.addView(state, sp);
        card.addView(head);

        final Button play = Ui.cellButton(a, "▶ 듣기", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (voice.recording()) {
                    voice.stopRecord(true);
                    refreshAll();
                }
                boolean ok = effect ? voice.fx(key) : voice.say(null, key);
                if (!ok) toast(effect ? "아직 소리가 없어요. 녹음하거나 파일을 넣어 주세요" : "폰 목소리를 아직 준비하는 중이에요. 잠시 뒤에 눌러 주세요");
            }
        });
        final Button recB = Ui.cellButton(a, "녹음", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (voice.recording() && key.equals(voice.recordingKey())) {
                    boolean kept = voice.stopRecord(true);
                    toast(kept ? "녹음했어요. ▶ 듣기로 들어 보세요" : "너무 짧아서 저장하지 못했어요");
                    refreshAll();
                    return;
                }
                if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingKey = key;
                    a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                    return;
                }
                startRec(key);
            }
        });
        final Button pick = Ui.cellButton(a, "파일 변경", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (voice.recording()) {
                    voice.stopRecord(false);
                    refreshAll();
                }
                pendingKey = key;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                try {
                    a.startActivityForResult(i, REQ_FILE);
                } catch (Exception e) {
                    toast("파일을 고를 수 있는 앱이 없어요");
                }
            }
        });
        final Button reset = Ui.cellButton(a, "기본으로", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (voice.recording() && key.equals(voice.recordingKey())) voice.stopRecord(false);
                voice.reset(key);
                toast(Voice.word(key) + ": 기본 소리로 돌렸어요");
                refreshAll();
            }
        });
        LinearLayout br = new LinearLayout(a);
        Button[] all = {play, recB, pick, reset};
        for (int i = 0; i < all.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
            if (i > 0) p.leftMargin = Ui.dp(5);
            br.addView(all[i], p);
        }
        card.addView(br, Ui.lpTop(-1, Ui.dp(44), 6));

        Runnable r = new Runnable() {
            @Override
            public void run() {
                int src = voice.source(key);
                boolean recNow = voice.recording() && key.equals(voice.recordingKey());
                String s;
                if (recNow) s = "녹음 중… (최대 5초)";
                else if (src == 1) s = "내 녹음";
                else if (src == 2) s = "내 파일";
                else if (effect) s = Voice.FX_CROWD.equals(key) ? "기본: 앱 함성 (안타·홈런·삼진)" : "기본: 실제 녹음 (무료 CC0)";
                else s = "기본: 폰 목소리";
                if (!recNow && Voice.notYet(key)) s += " · 앱에 아직 이 결과가 없어요";
                state.setText(s);
                state.setTextColor(recNow ? Ui.RED : src > 0 ? Ui.GREEN : Ui.SUB);
                recB.setText(recNow ? "■ 멈춤" : "녹음");
                recB.setTextColor(recNow ? Ui.RED : Ui.TEXT);
                reset.setEnabled(src > 0);
                reset.setAlpha(src > 0 ? 1f : 0.4f);
            }
        };
        rows.add(r);
        r.run();
        return card;
    }

    private static void startRec(String key) {
        boolean ok = voice.startRecord(key, new Runnable() {
            @Override
            public void run() {
                toast("5초가 되어 녹음을 멈췄어요");
                refreshAll();
            }
        });
        toast(ok ? Voice.word(key) + ": 지금 말해 주세요. 다 말하면 ■ 멈춤을 눌러요" : "녹음을 시작하지 못했어요");
        refreshAll();
    }

    static void refreshAll() {
        for (Runnable r : rows) r.run();
    }

    private static void toast(String s) {
        if (act != null) Toast.makeText(act, s, Toast.LENGTH_SHORT).show();
    }

    /** From the activity's onActivityResult. True when it was ours. */
    static boolean onResult(Activity a, int req, int res, Intent data) {
        if (req != REQ_FILE) return false;
        String key = pendingKey;
        pendingKey = null;
        if (res != Activity.RESULT_OK || data == null || data.getData() == null || key == null || voice == null) return true;
        Uri u = data.getData();
        String err = voice.importFrom(u, key);
        Toast.makeText(a, err == null ? Voice.word(key) + ": 고른 파일로 바꿨어요" : err, Toast.LENGTH_LONG).show();
        refreshAll();
        return true;
    }

    /** From the activity's onRequestPermissionsResult. True when it was ours. */
    static boolean onPermission(Activity a, int req, int[] res) {
        if (req != REQ_MIC) return false;
        String key = pendingKey;
        pendingKey = null;
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED && key != null && voice != null) startRec(key);
        else Toast.makeText(a, "마이크를 허용해야 녹음할 수 있어요", Toast.LENGTH_LONG).show();
        return true;
    }

    /** Leaving the tab or the screen: an unfinished recording is dropped. */
    static void leave() {
        if (voice != null && voice.recording()) voice.stopRecord(false);
        rows.clear();
        act = null;
    }
}
