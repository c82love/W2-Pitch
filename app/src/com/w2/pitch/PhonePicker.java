package com.w2.pitch;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.4.11: in the "connect to the camera phone" window, list every camera phone on the same Wi-Fi
 * (its name and what it is doing), so with two camera phones the user taps one instead of typing.
 * 1.4.18: no number to type: the first time, the picked phone shows '허용'; its key is remembered, so a tap connects at once.
 */
final class PhonePicker {

    interface Pick {
        /** UI thread. savedCode is the number used last time with this phone, or null. */
        void picked(RemoteServer.Found f, String savedCode);
    }

    private PhonePicker() {}

    static String savedCode(SharedPreferences p, String id) {
        return id == null ? null : p.getString("phoneCode_" + id, null);
    }

    static void saveCode(SharedPreferences p, String id, String code) {
        if (id != null && code != null && code.matches("[0-9a-z]{4,16}")) p.edit().putString("phoneCode_" + id, code).apply();
    }

    static void forget(SharedPreferences p, String id) {
        if (id != null) p.edit().remove("phoneCode_" + id).apply();
    }

    /** 1.4.18: set just before run(): when this phone (the one used last time) is heard, connect to it at once. */
    static String autoId;
    private static volatile boolean busy;

    /**
     * 1.4.18: connect to the picked phone. With a key it still accepts, at once; otherwise ask it to pair
     * (its screen shows '허용') and wait up to a minute for the answer. No number to type.
     */
    static void connect(final Activity a, final RemoteServer.Found f, final SharedPreferences prefs, final String kind,
                        final Pick pick, final Dialog dlg, final TextView status) {
        if (busy) return;
        busy = true;
        final Handler ui = new Handler(Looper.getMainLooper());
        status.setText(f.name + "에 연결하는 중…");
        status.setTextColor(Ui.YELLOW);
        final String me = RemoteServer.phoneId(a), name = RemoteServer.phoneName(a);
        new Thread(new Runnable() {
            void say(final String t, final int color) {
                ui.post(new Runnable() {
                    public void run() {
                        if (!dlg.isShowing()) return;
                        status.setText(t);
                        status.setTextColor(color);
                    }
                });
            }

            void done(final String key) {
                ui.post(new Runnable() {
                    public void run() {
                        if (dlg.isShowing()) pick.picked(f, key);
                    }
                });
            }

            public void run() {
                try {
                    String key = savedCode(prefs, f.id);
                    if (key != null && RemoteServer.getText("http://" + f.addr + "/s/" + key, 2000) != null) {
                        done(key);
                        return;
                    }
                    if (key != null) forget(prefs, f.id); // the other phone said 연결 해제: ask again
                    String url = "http://" + f.addr + "/p?id=" + me + "&name=" + RemoteServer.enc(name) + "&kind=" + RemoteServer.enc(kind);
                    long end = System.currentTimeMillis() + 60000;
                    int none = 0;
                    while (dlg.isShowing() && !a.isFinishing() && System.currentTimeMillis() < end) {
                        String r = RemoteServer.getText(url, 2000);
                        if (r != null && r.startsWith("ok ")) {
                            String k = r.substring(3).trim();
                            saveCode(prefs, f.id, k);
                            done(k);
                            return;
                        }
                        if ("no".equals(r)) {
                            say(f.name + "에서 '거절'을 눌렀어요. 다시 연결하려면 폰을 다시 누르세요.", Ui.RED);
                            return;
                        }
                        if (r == null) none++;
                        if ("away".equals(r)) say(f.name + "에서 W2-Ballpark가 뒤로 가 있어요. 그 폰에서 앱을 화면에 띄우면 '허용' 창이 떠요.", Ui.YELLOW);
                        else if (r == null && none >= 3) say(f.name + "에 닿지 않아요. 그 폰의 앱이 1.4.18보다 예전이면 업데이트하거나, 아래 '번호로 직접 연결'을 써 주세요.", Ui.RED);
                        else if (r != null) say(f.name + " 화면에 '연결하려고 해요' 창이 떴어요. 거기서 '허용'을 눌러 주세요.", Ui.YELLOW);
                        Thread.sleep(1000);
                    }
                    say("'허용'을 기다리다 멈췄어요. 다시 연결하려면 폰을 다시 누르세요.", Ui.SUB2);
                } catch (InterruptedException ignored) {
                } finally {
                    busy = false;
                }
            }
        }, "w2-pair").start();
    }

    /**
     * Keeps listening while the window is open and shows one button per phone in list.
     * wantRole: phones doing this come first (null = any). lastId: the phone used last time comes first.
     */
    static void run(final Activity a, final Dialog dlg, final LinearLayout list, final TextView status,
                    final String what, final String wantRole, final String lastId, final SharedPreferences prefs, final Pick pick) {
        final Handler ui = new Handler(Looper.getMainLooper());
        final android.content.Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            String shown = null;
            int rounds = 0;

            public void run() {
                while (dlg.isShowing() && !a.isFinishing()) {
                    final List<RemoteServer.Found> found = RemoteServer.findAll(app, 2500);
                    rounds++;
                    final List<RemoteServer.Found> sorted = sort(found, wantRole, lastId);
                    StringBuilder key = new StringBuilder();
                    for (RemoteServer.Found f : sorted) key.append(f.addr).append(f.id).append(f.role).append(';');
                    final boolean changed = !key.toString().equals(shown);
                    shown = key.toString();
                    final boolean first = rounds == 1;
                    ui.post(new Runnable() {
                        public void run() {
                            if (!dlg.isShowing()) return;
                            if (changed || first) show(a, list, status, what, sorted, lastId, prefs, pick, dlg, wantRole == null ? "리모컨" : "보조 카메라");
                        }
                    });
                }
            }
        }, "w2-pick").start();
    }

    private static List<RemoteServer.Found> sort(List<RemoteServer.Found> in, String wantRole, String lastId) {
        List<RemoteServer.Found> out = new ArrayList<RemoteServer.Found>();
        for (int pass = 0; pass < 3; pass++) {
            for (RemoteServer.Found f : in) {
                boolean last = f.id.equals(lastId);
                boolean want = wantRole == null || wantRole.equals(f.role);
                int rank = last && want ? 0 : want ? 1 : 2;
                if (rank == pass) out.add(f);
            }
        }
        return out;
    }

    private static void show(final Activity a, LinearLayout list, TextView status, String what,
                             List<RemoteServer.Found> found, String lastId, final SharedPreferences prefs,
                             final Pick pick, final Dialog dlg, final String kind) {
        list.removeAllViews();
        if (found.isEmpty()) {
            status.setText("같은 와이파이에서 " + what + "을 못 찾았어요. " + what + "이 켜져 있는지, 같은 와이파이인지 확인해 주세요. 계속 찾고 있어요.");
            status.setTextColor(Ui.SUB2);
            return;
        }
        if (!busy) {
            status.setText(found.size() == 1 ? what + "을 찾았어요. 눌러서 연결해요." : what + " " + found.size() + "대를 찾았어요. 연결할 폰을 누르세요.");
            status.setTextColor(Ui.GREEN);
        }
        for (final RemoteServer.Found f : found) {
            final String code = savedCode(prefs, f.id);
            String label = f.name + (f.role.isEmpty() ? "" : " · " + f.role) + (f.id.equals(lastId) ? " · 지난번" : "");
            Button b = Ui.secondary(a, label, new View.OnClickListener() {
                public void onClick(View v) {
                    if (dlg.isShowing()) connect(a, f, prefs, kind, pick, dlg, status);
                }
            });
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setAllCaps(false);
            list.addView(b, Ui.lpTop(-1, Ui.dp(Ui.H), 6));
            TextView note = Ui.text(a, code != null ? "연결한 적 있어요: 누르면 바로 연결돼요" : "처음이에요: 누르면 그 폰에 '허용' 창이 떠요", 11, Ui.SUB, false);
            list.addView(note, Ui.lpTop(-1, -2, 2));
        }
        // 1.4.18: the phone used last time connects by itself (once)
        if (autoId != null && !busy) {
            for (RemoteServer.Found f : found) {
                if (f.id.equals(autoId) && savedCode(prefs, f.id) != null) {
                    autoId = null;
                    connect(a, f, prefs, kind, pick, dlg, status);
                    break;
                }
            }
        }
    }
}
