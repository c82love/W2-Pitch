package com.w2.pitch;

import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Today's pitches. Each pitch belongs to a game number; the count board
 * (ball / strike / out, inning) is worked out from the current game only.
 * Counts are always recomputed from the list, so changing or removing the
 * last call simply replays everything.
 */
final class Game {

    static final class Pitch {
        int game;
        boolean strike;
        float nx = Float.NaN; // position relative to the zone (0..1 inside), NaN when typed in by hand
        float ny = Float.NaN;
        /** called from a short sighting of the ball: a guess, shown with a dashed ring */
        boolean est;
        /** 1.4.0: rough speed in km/h, NaN when not measured */
        float kmh = Float.NaN;

        boolean hasPos() {
            return !Float.isNaN(nx) && !Float.isNaN(ny);
        }
    }

    static final class Tally {
        int b, s, o, inning = 1, k, bb, strikes, total, curStart;
        final ArrayList<String> events = new ArrayList<String>();
    }

    static final class Call {
        final String text;
        final String sub;
        final int color;
        final String say;

        Call(String text, String sub, int color, String say) {
            this.text = text;
            this.sub = sub;
            this.color = color;
            this.say = say;
        }
    }

    final ArrayList<Pitch> all = new ArrayList<Pitch>();
    int gameNo = 1;
    String day = "";

    static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    List<Pitch> current() {
        ArrayList<Pitch> r = new ArrayList<Pitch>();
        for (Pitch p : all) if (p.game == gameNo) r.add(p);
        return r;
    }

    List<Pitch> ofGame(int g) {
        ArrayList<Pitch> r = new ArrayList<Pitch>();
        for (Pitch p : all) if (p.game == g) r.add(p);
        return r;
    }

    int gameCount() {
        int max = 0;
        for (Pitch p : all) max = Math.max(max, p.game);
        return max;
    }

    static Tally tally(List<Pitch> ps) {
        Tally t = new Tally();
        for (int i = 0; i < ps.size(); i++) {
            Pitch p = ps.get(i);
            t.total++;
            if (p.strike) {
                t.strikes++;
                t.s++;
                if (t.s == 3) {
                    t.k++;
                    t.o++;
                    t.b = 0;
                    t.s = 0;
                    t.events.add("삼진");
                    t.curStart = i + 1;
                    if (t.o == 3) {
                        t.o = 0;
                        t.inning++;
                    }
                }
            } else {
                t.b++;
                if (t.b == 4) {
                    t.bb++;
                    t.b = 0;
                    t.s = 0;
                    t.events.add("볼넷");
                    t.curStart = i + 1;
                }
            }
        }
        return t;
    }

    static Call callFor(Tally before, Tally after, boolean strike) {
        if (after.k > before.k) {
            String sub = after.inning > before.inning ? "3아웃, 다음 회로" : after.o + "아웃";
            return new Call("삼진 아웃!", sub, Ui.RED, after.inning > before.inning ? "삼진 아웃! 쓰리 아웃!" : "삼진 아웃!");
        }
        if (after.bb > before.bb) return new Call("볼넷!", "타자 1루로", Ui.GREEN, "볼넷!");
        if (strike) return new Call("스트라이크!", after.s + "스트라이크", Ui.YELLOW, "스트라이크!");
        return new Call("볼!", after.b + "볼", Ui.GREEN, "볼!");
    }

    Call add(Pitch p) {
        p.game = gameNo;
        Tally before = tally(current());
        all.add(p);
        return callFor(before, tally(current()), p.strike);
    }

    Pitch last() {
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).game == gameNo) return all.get(i);
        return null;
    }

    Call flipLast() {
        Pitch last = last();
        if (last == null) return null;
        all.remove(last);
        Tally before = tally(current());
        last.strike = !last.strike;
        all.add(last);
        Call c = callFor(before, tally(current()), last.strike);
        return new Call(c.text, "판정을 바꿨어요", c.color, "판정 변경, " + c.say);
    }

    boolean removeLast() {
        Pitch last = last();
        if (last == null) return false;
        all.remove(last);
        return true;
    }

    void newGame() {
        if (!current().isEmpty()) gameNo++;
    }

    /** 1.3.3: deletes one game; the later games move up one number */
    void removeGame(int g) {
        for (int i = all.size() - 1; i >= 0; i--) {
            Pitch p = all.get(i);
            if (p.game == g) all.remove(i);
            else if (p.game > g) p.game--;
        }
        if (gameNo > g) gameNo--;
        gameNo = Math.max(1, Math.min(gameNo, gameCount() + 1));
        if (all.isEmpty()) gameNo = 1;
    }

    void clearToday() {
        all.clear();
        gameNo = 1;
    }

    /** Starts fresh when the date has changed since the last save. Returns true if it did. */
    boolean rollDay() {
        String t = today();
        if (!t.equals(day)) {
            day = t;
            clearToday();
            return true;
        }
        return false;
    }

    void save(SharedPreferences prefs) {
        StringBuilder sb = new StringBuilder();
        for (Pitch p : all) {
            if (sb.length() > 0) sb.append(';');
            sb.append(p.game).append(',').append(p.strike ? 'S' : 'B').append(',');
            sb.append(p.hasPos() ? Float.toString(p.nx) : "n").append(',');
            sb.append(p.hasPos() ? Float.toString(p.ny) : "n");
            if (p.est) sb.append(",e");
            if (!Float.isNaN(p.kmh)) sb.append(",v").append(Math.round(p.kmh * 10f) / 10f);
        }
        prefs.edit().putString("day", day).putInt("gameNo", gameNo).putString("pitches", sb.toString()).apply();
        History.write("pitch", day, sb.toString()); // 1.4.14: the day's own file, for 지난 기록
    }

    static Game load(SharedPreferences prefs) {
        Game g = parse(prefs.getString("day", ""), prefs.getString("pitches", ""));
        g.gameNo = prefs.getInt("gameNo", 1);
        g.rollDay();
        return g;
    }

    /** 1.4.14: one day's pitches from their saved text (also for earlier days in 기록). */
    static Game parse(String day, String s) {
        Game g = new Game();
        g.day = day;
        if (s != null && s.length() > 0) {
            for (String part : s.split(";")) {
                String[] f = part.split(",");
                if (f.length < 4) continue;
                try {
                    Pitch p = new Pitch();
                    p.game = Integer.parseInt(f[0]);
                    p.strike = "S".equals(f[1]);
                    for (int k = 4; k < f.length; k++) {
                        if ("e".equals(f[k])) p.est = true;
                        else if (f[k].startsWith("v")) p.kmh = Float.parseFloat(f[k].substring(1));
                    }
                    if (!"n".equals(f[2]) && !"n".equals(f[3])) {
                        p.nx = Float.parseFloat(f[2]);
                        p.ny = Float.parseFloat(f[3]);
                    }
                    g.all.add(p);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        int top = 1;
        for (Pitch p : g.all) top = Math.max(top, p.game);
        g.gameNo = top;
        return g;
    }
}
