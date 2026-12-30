package com.w2.pitch;

import android.content.Context;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Test recording: one folder per recording with the camera clips (clip01.mp4, clip02.mp4 ...)
 * and log.jsonl, one JSON object per line: the settings first, then what the detector saw
 * on every frame, every call and every thrown-away track. Kept in the app's own folder;
 * nothing leaves the phone until the user shares the zip.
 */
final class TestLog implements CameraController.RecListener {

    interface Host {
        /** Main thread: the recording ended (error = null when the user stopped it). */
        void onTestRecStopped(String error);

        /** Main thread: a clip started. */
        void onTestRecClip(int index);
    }

    /** Zips stay under the chat's 30 MB limit. */
    private static final long ZIP_MAX = 28L * 1024 * 1024;
    private static final String END = "\u0000end";

    private final Host host;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    final File dir;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<String>();
    private final Thread writer;
    private volatile boolean open = true;
    final long startedAt = System.currentTimeMillis();

    TestLog(Context ctx, Host host, String header) throws java.io.IOException {
        this.host = host;
        dir = new File(root(ctx), "rec-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()));
        if (!dir.mkdirs() && !dir.isDirectory()) throw new java.io.IOException("no folder");
        final BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(new File(dir, "log.jsonl")), "UTF-8"), 64 * 1024);
        queue.add(header);
        writer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        String l = queue.take();
                        if (l == END) break;
                        out.write(l);
                        out.write('\n');
                        if (queue.isEmpty()) out.flush();
                    }
                } catch (Exception ignored) {
                } finally {
                    try {
                        out.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "w2-testlog");
        writer.setDaemon(true);
        writer.start();
    }

    static File root(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        return new File(base, "tests");
    }

    void line(String l) {
        if (open) queue.add(l);
    }

    /** Stop taking lines and let the writer finish. */
    void close() {
        if (!open) return;
        open = false;
        queue.add(END);
    }

    // ---- camera recording events (camera thread)

    @Override
    public void onRecClip(File file, final int index, long sensorTs) {
        line("{\"ev\":\"clip\",\"i\":" + index + ",\"file\":" + RemoteServer.q(file.getName()) + ",\"t\":" + sensorTs
                + ",\"wall\":" + System.currentTimeMillis() + "}");
        main.post(new Runnable() {
            @Override
            public void run() {
                host.onTestRecClip(index);
            }
        });
    }

    @Override
    public void onRecStopped(final String error) {
        line("{\"ev\":\"stop\",\"wall\":" + System.currentTimeMillis()
                + (error == null ? "" : ",\"err\":" + RemoteServer.q(error)) + "}");
        close();
        main.post(new Runnable() {
            @Override
            public void run() {
                host.onTestRecStopped(error);
            }
        });
    }

    @Override
    public File nextRecFile(int index) {
        return new File(dir, String.format(Locale.US, "clip%02d.mp4", index));
    }

    // ---- the recordings kept on the phone

    /** Newest first. */
    static List<File> recordings(Context ctx) {
        File[] fs = root(ctx).listFiles();
        List<File> out = new ArrayList<File>();
        if (fs == null) return out;
        for (File f : fs) if (f.isDirectory() && f.getName().startsWith("rec-")) out.add(f);
        java.util.Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        return out;
    }

    static long size(File dir) {
        long n = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) n += f.length();
        return n;
    }

    static int clipCount(File dir) {
        int n = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".mp4") && f.length() > 0) n++;
        return n;
    }

    /** "12월 27일 17:30" from the folder name. */
    static String label(File dir) {
        try {
            Date d = new SimpleDateFormat("'rec-'yyyyMMdd-HHmmss", Locale.US).parse(dir.getName());
            return new SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(d);
        } catch (Exception e) {
            return dir.getName();
        }
    }

    static void delete(File dir) {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dir.delete();
    }

    /**
     * Pack a recording into zips for the share sheet: the log goes in every zip, the clips are
     * spread so each zip stays under 28 MB. Returns the zip files (in the cache export folder).
     */
    static List<File> makeZips(Context ctx, File rec) throws java.io.IOException {
        File out = ApkProvider.exportDir(ctx);
        out.mkdirs();
        File[] old = out.listFiles();
        if (old != null) for (File f : old) f.delete();
        File log = new File(rec, "log.jsonl");
        File[] clips = rec.listFiles(new java.io.FileFilter() {
            @Override
            public boolean accept(File f) {
                return f.getName().endsWith(".mp4") && f.length() > 0;
            }
        });
        if (clips == null) clips = new File[0];
        Arrays.sort(clips);
        // the log compresses well; count it as a quarter of its size
        long logCost = log.exists() ? log.length() / 4 + 1024 : 0;
        List<List<File>> groups = new ArrayList<List<File>>();
        List<File> cur = new ArrayList<File>();
        long curSize = logCost;
        for (File c : clips) {
            if (!cur.isEmpty() && curSize + c.length() > ZIP_MAX) {
                groups.add(cur);
                cur = new ArrayList<File>();
                curSize = logCost;
            }
            cur.add(c);
            curSize += c.length();
        }
        if (!cur.isEmpty() || groups.isEmpty()) groups.add(cur);
        List<File> zips = new ArrayList<File>();
        String base = "W2-Ballpark-" + rec.getName().replace("rec-", "test-");
        for (int g = 0; g < groups.size(); g++) {
            File z = new File(out, base + (groups.size() > 1 ? "-" + (g + 1) + "of" + groups.size() : "") + ".zip");
            ZipOutputStream zo = new ZipOutputStream(new FileOutputStream(z));
            try {
                if (log.exists()) add(zo, log, true);
                for (File c : groups.get(g)) add(zo, c, false);
            } finally {
                zo.close();
            }
            zips.add(z);
        }
        return zips;
    }

    private static void add(ZipOutputStream zo, File f, boolean compress) throws java.io.IOException {
        ZipEntry e = new ZipEntry(f.getName());
        zo.setLevel(compress ? 6 : 0);
        zo.putNextEntry(e);
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) zo.write(buf, 0, n);
        } finally {
            in.close();
        }
        zo.closeEntry();
    }
}
