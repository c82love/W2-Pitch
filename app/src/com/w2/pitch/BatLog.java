package com.w2.pitch;

import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 1.3.3: today's TV batting sessions, one line each, kept on this phone only (SharedPreferences),
 * so 오늘 기록 can show them and each one or the whole day can be deleted. A new day starts empty.
 */
final class BatLog {

    static final class Session {
        long when;
        int mode, thrown, pas, abHits, walks, ks, hits, early, late, misses, takes, bhHits, bhDoubles, bhHomers, bhOuts, bhFouls;

        String line() {
            int[] v = {mode, thrown, pas, abHits, walks, ks, hits, early, late, misses, takes, bhHits, bhDoubles, bhHomers, bhOuts, bhFouls};
            StringBuilder b = new StringBuilder().append(when);
            for (int x : v) b.append(',').append(x);
            return b.toString();
        }

        static Session parse(String l) {
            String[] f = l.split(",");
            if (f.length != 17) return null;
            try {
                Session s = new Session();
                s.when = Long.parseLong(f[0]);
                int[] v = new int[16];
                for (int i = 0; i < 16; i++) v[i] = Integer.parseInt(f[i + 1]);
                s.mode = v[0];
                s.thrown = v[1];
                s.pas = v[2];
                s.abHits = v[3];
                s.walks = v[4];
                s.ks = v[5];
                s.hits = v[6];
                s.early = v[7];
                s.late = v[8];
                s.misses = v[9];
                s.takes = v[10];
                s.bhHits = v[11];
                s.bhDoubles = v[12];
                s.bhHomers = v[13];
                s.bhOuts = v[14];
                s.bhFouls = v[15];
                return s;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    static List<Session> load(SharedPreferences p) {
        List<Session> out = new ArrayList<Session>();
        if (!today().equals(p.getString("bat_log_day", ""))) return out;
        return parse(p.getString("bat_log", ""));
    }

    /** 1.4.14: sessions from their saved text (also for earlier days in 기록). */
    static List<Session> parse(String s) {
        List<Session> out = new ArrayList<Session>();
        if (s == null || s.length() == 0) return out;
        for (String l : s.split(";")) {
            Session x = Session.parse(l);
            if (x != null) out.add(x);
        }
        return out;
    }

    static void save(SharedPreferences p, List<Session> list) {
        StringBuilder b = new StringBuilder();
        for (Session s : list) {
            if (b.length() > 0) b.append(';');
            b.append(s.line());
        }
        p.edit().putString("bat_log_day", today()).putString("bat_log", b.toString()).apply();
        History.write("bat", today(), b.toString()); // 1.4.14
    }

    static void add(SharedPreferences p, Session s) {
        List<Session> l = load(p);
        l.add(s);
        save(p, l);
    }
}
