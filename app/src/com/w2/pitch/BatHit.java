package com.w2.pitch;

/**
 * 1.1.3: a game-style batted ball made from the swing timing and the bat height at the plate.
 * It is an estimate, not a measured ball: early = pulled, late = pushed, bat under the ball =
 * high, bat over it = on the ground, closer to perfect = harder.
 */
final class BatHit {
    static final int MISS = 0, FOUL = 1, GROUND = 2, LINER = 3, FLY = 4, POP = 5;
    static final String[] KIND = {"헛스윙", "파울", "땅볼", "라이너", "뜬공", "내야 뜬공"};
    static final float WALL_H = 3.25f, G = 9.8f, DRAG = 0.0032f;

    int kind;
    float spray, launch, speed, quality; // degrees (+ = right field), degrees, m/s, 0..1
    String result, detail;
    float dist;      // where it stopped or landed, metres from home
    boolean over;    // went over the wall
    boolean wall;    // hit the wall
    float[][] path;  // sampled every 1/30 s: x, y, z
    float dtMs, dhCm;

    /** dtMs: bat at the plate minus ball at the plate (minus = early). dhCm: bat minus ball (plus = bat above). */
    static BatHit judge(float dtMs, float dhCm, boolean rhb) {
        BatHit h = new BatHit();
        h.dtMs = dtMs;
        h.dhCm = dhCm;
        if (Math.abs(dtMs) > 110 || Math.abs(dhCm) > 14) {
            h.kind = MISS;
            h.result = "헛스윙";
            h.detail = (Math.abs(dtMs) > 110 ? (dtMs < 0 ? "너무 빨라요" : "너무 늦어요") : (dhCm > 0 ? "공 위로 지나감" : "공 아래로 지나감")) + " · 스트라이크";
            h.path = new float[0][];
            return h;
        }
        h.quality = Math.max(0.25f, 1f - 0.5f * Math.abs(dtMs) / 110f - 0.4f * Math.abs(dhCm) / 14f);
        h.speed = (70f + 115f * h.quality) / 3.6f;
        float sp = dtMs * 0.55f;
        h.spray = rhb ? sp : -sp;
        h.launch = 12f - 3f * dhCm;
        if (h.launch > 30) h.speed *= 1f - 0.012f * (h.launch - 30); // under the ball: steep and weak
        h.fly();
        h.decide();
        return h;
    }

    private void fly() {
        double s = Math.toRadians(spray), l = Math.toRadians(launch);
        float vx = (float) (speed * Math.cos(l) * Math.sin(s)), vy = (float) (speed * Math.sin(l)), vz = (float) (speed * Math.cos(l) * Math.cos(s));
        float x = 0, y = 0.8f, z = 0.2f;
        java.util.ArrayList<float[]> pts = new java.util.ArrayList<float[]>();
        float dt = 1f / 240f;
        int bounces = 0;
        boolean landed = false;
        float stopAt = launch < 6 ? (quality >= 0.8f ? 55f : 30f) : 9999f; // fielder for a ground ball
        for (int i = 0; i < 240 * 8; i++) {
            if (i % 8 == 0) pts.add(new float[]{x, y, z});
            float v = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
            vx -= DRAG * v * vx * dt;
            vz -= DRAG * v * vz * dt;
            vy -= (G + DRAG * v * vy) * dt;
            x += vx * dt; y += vy * dt; z += vz * dt;
            float r = (float) Math.sqrt(x * x + z * z);
            float ang = (float) Math.toDegrees(Math.atan2(x, z));
            float wr = Ballpark.wallR(ang);
            if (over) { // into the stands
                if (r > wr + 32 || y < 2.5f + (r - wr) * 0.65f) { pts.add(new float[]{x, y, z}); break; }
                continue;
            }
            if (r >= wr && Math.abs(ang) <= 45) {
                if (y > WALL_H && !over) { over = true; dist = r; }
                if (!wall && !landed) { wall = true; dist = r; } vx = -vx * 0.3f; vz = -vz * 0.3f; // off the wall
            }
            if (y <= 0.04f && vy == 0) {
                // rolling on the grass
                y = 0.04f;
                float hv = (float) Math.sqrt(vx * vx + vz * vz), nv = Math.max(0, hv - 3.5f * dt);
                if (hv > 0) { vx *= nv / hv; vz *= nv / hv; }
            } else if (y <= 0.04f && vy > -1.2f) {
                y = 0.04f; vy = 0; if (!landed) { landed = true; dist = r; }
            } else if (y <= 0.04f) {
                y = 0.04f;
                if (!landed) { landed = true; dist = r; }
                if (launch >= 6 && launch <= 48 && bounces == 0 && Math.abs(ang) <= 45 && kindFor() == FLY && !wall && r < wr && r >= 45f) {
                    // a fielder catches a fly ball before it lands: stop just above the grass
                    pts.add(new float[]{x, 1.6f, z});
                    break;
                }
                vy = -vy * 0.35f; vx *= 0.75f; vz *= 0.75f; bounces++;
                if (Math.abs(vy) < 0.6f) vy = 0;
            }
            if (r >= stopAt && launch < 6) { dist = r; pts.add(new float[]{x, y, z}); break; }
            if (landed && v < 1.5f) break;
            if (Math.abs(ang) > 46 && landed) break;
        }
        if (launch < 6 && !pts.isEmpty()) { float[] e = pts.get(pts.size() - 1); dist = (float) Math.sqrt(e[0] * e[0] + e[2] * e[2]); }
        path = pts.toArray(new float[0][]);
    }

    private int kindFor() {
        if (launch < 6) return GROUND;
        if (launch <= 22) return LINER;
        if (launch <= 48) return FLY;
        return POP;
    }

    private void decide() {
        kind = kindFor();
        String side = Math.abs(spray) < 12 ? "가운데" : dtMs < 0 ? "당겨침" : "밀어침";
        if (Math.abs(spray) > 45) {
            kind = FOUL;
            result = "파울";
            detail = (dtMs < 0 ? "너무 빨라서 " : "너무 늦어서 ") + "라인 밖";
            return;
        }
        int m = Math.round(over ? dist : dist);
        switch (kind) {
            case GROUND: result = quality >= 0.8f ? "안타" : "땅볼 아웃"; break;
            case LINER: result = over ? "홈런" : (wall || dist >= 75) ? "2루타" : "안타"; break;
            case FLY: result = over ? "홈런" : wall ? "2루타" : dist < 45 ? "안타" : "뜬공 아웃"; break;
            default: result = "내야 뜬공 아웃";
        }
        detail = KIND[kind] + " · " + side + " · " + m + "m";
    }

    boolean isHit() {
        return "안타".equals(result) || "2루타".equals(result) || "홈런".equals(result);
    }

    boolean isOut() {
        return result != null && result.contains("아웃");
    }

    /** seconds the flight takes on the screen */
    float seconds() {
        return path.length / 30f;
    }
}
