package com.w2.pitch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Looks at the newest GitHub release of W2-Ballpark when the app starts. If it is
 * newer than this app, asks the user, downloads the APK and opens the system
 * installer. If the repository is private or there is no internet, it quietly
 * does nothing.
 */
final class Updater {

    interface Listener {
        void onUpdateStatus(String status);
    }

    private static final String LATEST = "https://api.github.com/repos/c82love/W2-Pitch-Releases/releases/latest";

    private final Activity act;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean checked;
    private boolean waitingForPermission;

    Updater(Activity act, Listener listener) {
        this.act = act;
        this.listener = listener;
    }

    String currentVersion() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    void checkOnce() {
        if (checked) return;
        checked = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                check();
            }
        }, "w2-update-check").start();
    }

    private void check() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(LATEST).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "W2-Pitch-App");
            if (c.getResponseCode() != 200) {
                status("");
                return;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            JSONObject o = new JSONObject(bo.toString("UTF-8"));
            final String tag = o.optString("tag_name", "");
            String url = null;
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.optString("name", "").toLowerCase().endsWith(".apk")) {
                        url = a.optString("browser_download_url", null);
                        break;
                    }
                }
            }
            if (url == null || !newer(tag, currentVersion())) {
                status("최신 버전이에요");
                return;
            }
            final String apkUrl = url;
            main.post(new Runnable() {
                @Override
                public void run() {
                    ask(tag, apkUrl);
                }
            });
        } catch (Exception e) {
            status("");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void status(final String s) {
        main.post(new Runnable() {
            @Override
            public void run() {
                listener.onUpdateStatus(s);
            }
        });
    }

    static boolean newer(String tag, String current) {
        int[] a = parse(tag), b = parse(current);
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) return a[i] > b[i];
        }
        return false;
    }

    private static int[] parse(String v) {
        int[] r = new int[3];
        if (v == null) return r;
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        String[] parts = s.split("[.\\-+]");
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                r[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                break;
            }
        }
        return r;
    }

    private void ask(String tag, final String url) {
        if (act.isFinishing()) return;
        listener.onUpdateStatus("새 버전 " + tag + " 있음");
        new AlertDialog.Builder(act, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("새 버전이 있어요")
                .setMessage("W2-Ballpark " + tag + " 버전이 나왔어요. 지금 업데이트할까요?\n(지금 버전: " + currentVersion() + ")")
                .setPositiveButton("업데이트", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        download(url);
                    }
                })
                .setNegativeButton("나중에", null)
                .show();
    }

    private void download(final String url) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(20);
        box.setPadding(pad, pad, pad, pad);
        final TextView label = new TextView(act);
        label.setText("내려받는 중...");
        label.setTextColor(Ui.TEXT);
        final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        box.addView(label);
        box.addView(bar);
        final AlertDialog dlg = new AlertDialog.Builder(act, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("업데이트")
                .setView(box)
                .setCancelable(false)
                .show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final File out = ApkProvider.file(act);
                boolean ok = false;
                HttpURLConnection c = null;
                try {
                    out.getParentFile().mkdirs();
                    File tmp = new File(out.getParentFile(), "update.part");
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(20000);
                    c.setRequestProperty("User-Agent", "W2-Pitch-App");
                    int total = c.getContentLength();
                    InputStream in = c.getInputStream();
                    OutputStream os = new FileOutputStream(tmp);
                    byte[] buf = new byte[16384];
                    int n, done = 0, lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        os.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            final int pct = (int) (done * 100L / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        bar.setProgress(pct);
                                    }
                                });
                            }
                        }
                    }
                    os.close();
                    in.close();
                    if (out.exists()) out.delete();
                    ok = tmp.renameTo(out);
                } catch (Exception e) {
                    ok = false;
                } finally {
                    if (c != null) c.disconnect();
                }
                final boolean success = ok;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            dlg.dismiss();
                        } catch (Exception ignored) {
                        }
                        if (success) install();
                        else Toast.makeText(act, "내려받지 못했어요. 잠시 뒤에 다시 해 주세요.", Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "w2-update-download").start();
    }

    private boolean canInstall() {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            Object r = PackageManager.class.getMethod("canRequestPackageInstalls").invoke(act.getPackageManager());
            return Boolean.TRUE.equals(r);
        } catch (Exception e) {
            return true;
        }
    }

    void install() {
        if (!ApkProvider.file(act).exists()) return;
        if (!canInstall()) {
            new AlertDialog.Builder(act, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("설치 허용이 한 번 필요해요")
                    .setMessage("다음 화면에서 'W2-Ballpark'의 '이 출처 허용'을 켜고 뒤로 돌아와 주세요. 그러면 바로 설치 화면이 떠요.")
                    .setPositiveButton("설정 열기", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            waitingForPermission = true;
                            try {
                                act.startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES",
                                        Uri.parse("package:" + act.getPackageName())));
                            } catch (Exception e) {
                                waitingForPermission = false;
                            }
                        }
                    })
                    .setNegativeButton("나중에", null)
                    .show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(ApkProvider.URI, ApkProvider.MIME);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, "설치 화면을 열지 못했어요", Toast.LENGTH_LONG).show();
        }
    }

    /** Call from onResume: continues the update after the user allowed installs. */
    void onResume() {
        if (!waitingForPermission) return;
        waitingForPermission = false;
        if (canInstall()) install();
        else Toast.makeText(act, "설치가 허용되지 않아 업데이트를 멈췄어요", Toast.LENGTH_LONG).show();
    }
}
