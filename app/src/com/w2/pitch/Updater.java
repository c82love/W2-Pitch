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
 * installer. 1.4.12: tapping the version line checks again and says why when it can't
 * (no internet, secure-connection problem on old Android, GitHub limit), and old phones
 * also trust a few public root certificates the app carries.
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

    /** 1.4.12: when the last check ran, so a phone that keeps the app open still looks again later. */
    private long lastCheckAt;
    private volatile boolean busy;
    private static final String PAGE = "https://github.com/c82love/W2-Pitch-Releases/releases/latest";

    void checkOnce() {
        if (checked) return;
        checked = true;
        check(false, null);
    }

    /** 1.4.12: what the user sees after pressing the version line. */
    interface Result {
        /** UI thread. text: one line for the user. tag/url: set when a newer version is there. */
        void done(String text, String tag, String url);
    }

    /**
     * 1.4.12: look for a newer version. manual = the user pressed the version line, so every outcome is
     * told; otherwise only a newer version is shown. Tries the GitHub API first, then the release page
     * itself (that also works when the API's hourly limit for this Wi-Fi is used up).
     */
    void check(final boolean manual, final Result result) {
        if (busy && !manual) return;
        busy = true;
        lastCheckAt = System.currentTimeMillis();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String[] r;
                String err;
                try {
                    r = fromApi();
                    err = null;
                } catch (Exception e) {
                    r = null;
                    err = reason(e);
                }
                if (r == null) {
                    try {
                        r = fromPage();
                        err = null;
                    } catch (Exception e) {
                        if (err == null) err = reason(e);
                    }
                }
                busy = false;
                final String text;
                final String tag = r == null ? null : r[0], url = r == null ? null : r[1];
                final boolean newer = tag != null && url != null && newer(tag, currentVersion());
                if (r == null) text = "업데이트 확인 못 함 (" + err + ")";
                else if (newer) text = "새 버전 " + tag + " 있음";
                else text = "최신 버전이에요";
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (newer) {
                            if (result != null) result.done(text, tag, url);
                            else ask(tag, url);
                        } else {
                            listener.onUpdateStatus(tag == null && !manual ? "업데이트 확인 못 함 · 눌러서 다시" : text);
                            if (result != null) result.done(text, null, null);
                        }
                    }
                });
            }
        }, "w2-update-check").start();
    }

    /** 1.4.12: from onResume: if the app has stayed open a long time, look again (once an hour at most). */
    void checkAgainIfOld() {
        if (checked && System.currentTimeMillis() - lastCheckAt > 60 * 60 * 1000L) check(false, null);
    }

    void askNow(String tag, String url) {
        ask(tag, url);
    }

    private static String reason(Exception e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof java.net.UnknownHostException) return "인터넷 연결이 없어요";
            if (t instanceof java.net.SocketTimeoutException) return "인터넷이 느려서 시간이 지났어요";
            if (t instanceof javax.net.ssl.SSLException || t instanceof java.security.cert.CertificateException) return "보안 연결 문제: " + t.getClass().getSimpleName();
            if (t.getMessage() != null && t.getMessage().startsWith("HTTP ")) {
                String m = t.getMessage();
                if (m.equals("HTTP 403") || m.equals("HTTP 429")) return "GitHub 확인 횟수가 잠시 찼어요. 조금 뒤에 다시 눌러 주세요";
                return "GitHub 응답 " + m.substring(5);
            }
            t = t.getCause();
        }
        return e.getClass().getSimpleName();
    }

    /** [tag, apk url] from the GitHub API. */
    private String[] fromApi() throws Exception {
        HttpURLConnection c = null;
        try {
            c = open(act, LATEST);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            JSONObject o = new JSONObject(bo.toString("UTF-8"));
            String tag = o.optString("tag_name", "");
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
            return new String[]{tag, url};
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 1.4.12: [tag, apk url] from where the release page's "latest" address points (no API limit). */
    private String[] fromPage() throws Exception {
        HttpURLConnection c = null;
        try {
            c = open(act, PAGE);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            String loc = c.getHeaderField("Location");
            if (code / 100 != 3 || loc == null) throw new java.io.IOException("HTTP " + code);
            int k = loc.lastIndexOf("/tag/");
            if (k < 0) throw new java.io.IOException("HTTP " + code);
            String tag = Uri.decode(loc.substring(k + 5)).trim();
            if (!tag.matches("v?[0-9]+(\\.[0-9]+)*")) throw new java.io.IOException("HTTP " + code);
            String ver = tag.startsWith("v") ? tag.substring(1) : tag;
            // the build names the file W2-Pitch-<version>.apk
            return new String[]{tag, "https://github.com/c82love/W2-Pitch-Releases/releases/download/" + tag + "/W2-Pitch-" + ver + ".apk"};
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static javax.net.ssl.SSLSocketFactory extraTrust;

    /**
     * 1.4.12: a connection to GitHub. Old Android (7.x) lacks some newer root certificates that GitHub's
     * servers can use, so there the app also trusts a few well-known public roots it carries (assets/roots.pem).
     */
    static HttpURLConnection open(android.content.Context ctx, String url) throws java.io.IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "W2-Pitch-App");
        if (Build.VERSION.SDK_INT < 26 && c instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.SSLSocketFactory f = trust(ctx);
            if (f != null) ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(f);
        }
        return c;
    }

    private static synchronized javax.net.ssl.SSLSocketFactory trust(android.content.Context ctx) {
        if (extraTrust != null) return extraTrust;
        try {
            java.security.KeyStore ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
            ks.load(null, null);
            // the phone's own roots
            java.security.KeyStore sys = java.security.KeyStore.getInstance("AndroidCAStore");
            sys.load(null, null);
            java.util.Enumeration<String> al = sys.aliases();
            int n = 0;
            while (al.hasMoreElements()) {
                String a = al.nextElement();
                java.security.cert.Certificate cert = sys.getCertificate(a);
                if (cert != null) ks.setCertificateEntry("s" + (n++), cert);
            }
            // plus the carried ones
            java.security.cert.CertificateFactory cf = java.security.cert.CertificateFactory.getInstance("X.509");
            InputStream in = new java.io.BufferedInputStream(ctx.getAssets().open("roots.pem"));
            int k = 0;
            for (java.security.cert.Certificate cert : cf.generateCertificates(in)) ks.setCertificateEntry("w2root" + (k++), cert);
            in.close();
            javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
            sc.init(null, tmf.getTrustManagers(), null);
            extraTrust = sc.getSocketFactory();
        } catch (Exception e) {
            extraTrust = null;
        }
        return extraTrust;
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
                    c = open(act, url);
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(20000);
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
