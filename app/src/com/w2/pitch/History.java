package com.w2.pitch;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * 1.4.14: keeps each day's pitching and TV batting records in their own small file (files/history),
 * so earlier days can be looked at in 기록. Swing practice already keeps one file per day (files/swing).
 * Everything stays on this phone.
 */
final class History {
    private History() {
    }

    static File dir, swingDir;

    /** Call before Game.load: copies the records still in the settings (from before 1.4.14) into files. */
    static void init(Context c, SharedPreferences prefs) {
        dir = new File(c.getFilesDir(), "history");
        swingDir = new File(c.getFilesDir(), "swing");
        dir.mkdirs();
        if (prefs == null) return;
        String d = prefs.getString("day", ""), p = prefs.getString("pitches", "");
        if (d.length() == 8 && p.length() > 0 && !file("pitch", d).exists()) write("pitch", d, p);
        String bd = prefs.getString("bat_log_day", ""), b = prefs.getString("bat_log", "");
        if (bd.length() == 8 && b.length() > 0 && !file("bat", bd).exists()) write("bat", bd, b);
    }

    static File file(String kind, String day) {
        return new File(dir, kind + "-" + day + ".txt");
    }

    static void write(String kind, String day, String s) {
        if (dir == null || day == null || day.length() != 8) return;
        File f = file(kind, day);
        if (s == null || s.length() == 0) {
            f.delete();
            return;
        }
        dir.mkdirs();
        File tmp = new File(dir, kind + "-" + day + ".tmp");
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8")) {
            w.write(s);
        } catch (Exception e) {
            return;
        }
        if (!tmp.renameTo(f)) {
            f.delete();
            tmp.renameTo(f);
        }
    }

    static String read(String kind, String day) {
        if (dir == null || day == null) return "";
        File f = file(kind, day);
        if (!f.exists()) return "";
        StringBuilder sb = new StringBuilder();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(f), "UTF-8")) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    /** Every day that has a pitching, TV batting or swing record, newest first (yyyyMMdd). */
    static List<String> days() {
        TreeSet<String> set = new TreeSet<String>();
        if (dir != null) {
            String[] names = dir.list();
            if (names != null) for (String n : names) {
                if (!n.endsWith(".txt")) continue;
                int k = n.indexOf('-');
                if (k > 0 && n.length() == k + 1 + 8 + 4) set.add(n.substring(k + 1, k + 9));
            }
        }
        if (swingDir != null) {
            String[] names = swingDir.list();
            if (names != null) for (String n : names) {
                if (n.startsWith("day-") && n.endsWith(".txt") && n.length() == 4 + 8 + 4) {
                    File f = new File(swingDir, n);
                    if (f.length() > 0) set.add(n.substring(4, 12));
                }
            }
        }
        List<String> out = new ArrayList<String>(set);
        Collections.reverse(out);
        return out;
    }
}
