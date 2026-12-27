package com.w2.pitch;

import java.util.Random;

/**
 * 1.0.0 batting practice: one pitch the app makes up. Speed, course and kind are known
 * exactly, so the app knows when the ball reaches the plate and how high it is there.
 *
 * Distances in metres. x: across the plate, + to the right as seen from behind the plate.
 * y: height above the ground. z: distance from the front of the plate toward the pitcher.
 */
final class BatPitch {
    static final int FAST = 0, CURVE = 1, CHANGE = 2, SLIDER = 3;
    static final String[] NAMES = {"직구", "커브", "체인지업", "슬라이더"};
    static final String[] SHORT = {"직", "커", "체", "슬"};
    /** speed of each kind against the fastball */
    static final float[] SPEED_MUL = {1f, 0.80f, 0.84f, 0.90f};

    /** release point to the front of the plate */
    static final float D = 17.0f;
    /** strike zone: bottom, top, half width (the plate is 43 cm) */
    static final float ZB = 0.50f, ZT = 1.10f, ZW = 0.215f;

    /** course 0..8: rows high, middle, low; columns inside, middle, outside (for this batter). 9..12: balls high, low, inside, outside. */
    static final int C_HIGH_BALL = 9, C_LOW_BALL = 10, C_IN_BALL = 11, C_OUT_BALL = 12;
    static final String[] COURSE_NAMES = {"높은 몸쪽", "높은 가운데", "높은 바깥쪽", "가운데 몸쪽", "한가운데", "가운데 바깥쪽",
            "낮은 몸쪽", "낮은 가운데", "낮은 바깥쪽", "높은 볼", "낮은 볼", "몸쪽 볼", "바깥쪽 볼"};

    int type;
    float kmh;
    int course;
    boolean rightBatter;
    boolean rightPitcher;
    /** where it crosses the front of the plate */
    float tx, ty;
    /** release point (set when it is thrown) */
    float rx, ry;
    /** curve of the path: bulge in the middle, sideways and up */
    float bx, by;
    /** seconds from the hand to the plate */
    float flight;

    BatPitch copy() {
        BatPitch p = new BatPitch();
        p.type = type;
        p.kmh = kmh;
        p.course = course;
        p.rightBatter = rightBatter;
        p.rightPitcher = rightPitcher;
        p.tx = tx;
        p.ty = ty;
        p.rx = rx;
        p.ry = ry;
        p.bx = bx;
        p.by = by;
        p.flight = flight;
        return p;
    }

    boolean isStrike() {
        return course < 9;
    }

    /** height at the plate as a part of the zone: 0 bottom, 1 top (below 0 or above 1 = outside) */
    float zoneHeight() {
        return (ty - ZB) / (ZT - ZB);
    }

    /** across the plate for this batter: 0 inside edge, 1 outside edge */
    float zoneAcross() {
        float a = (tx + ZW) / (2 * ZW);
        // for a right-handed batter (standing on the left as seen from behind the plate) inside is on the left
        return rightBatter ? a : 1f - a;
    }

    /** row 0 high .. 2 low, col 0 inside .. 2 outside, or -1 for a ball outside */
    int row() {
        return course < 9 ? course / 3 : -1;
    }

    int col() {
        return course < 9 ? course % 3 : -1;
    }

    String describe() {
        return NAMES[type] + " " + Math.round(kmh) + " km/h";
    }

    /** Sets target and path from type, course, speed and hands. */
    void build() {
        float side = rightBatter ? 1f : -1f; // inside is toward -x for a right-handed batter
        float cx, cy;
        if (course < 9) {
            int row = course / 3, col = course % 3;
            cx = (col - 1) * 0.14f * side;
            cy = row == 0 ? 0.98f : row == 1 ? 0.80f : 0.62f;
        } else if (course == C_HIGH_BALL) {
            cx = 0;
            cy = 1.30f;
        } else if (course == C_LOW_BALL) {
            cx = 0;
            cy = 0.30f;
        } else if (course == C_IN_BALL) {
            cx = -0.34f * side;
            cy = 0.80f;
        } else {
            cx = 0.34f * side;
            cy = 0.80f;
        }
        tx = cx;
        ty = cy;
        float glove = rightPitcher ? 1f : -1f; // a right-hander's breaking ball goes to the right (seen from the plate)
        switch (type) {
            case CURVE:
                by = 0.95f;
                bx = -0.16f * glove;
                break;
            case CHANGE:
                by = 0.50f;
                bx = 0.06f * glove;
                break;
            case SLIDER:
                by = 0.32f;
                bx = -0.34f * glove;
                break;
            default:
                by = 0.22f;
                bx = 0f;
        }
        flight = D / (kmh / 3.6f);
    }

    /** Ball position at s = 0 (hand) .. 1 (front of the plate): {x, y, z}. */
    void at(float s, float[] out) {
        float hump = s * (1f - s) * 4f;
        out[0] = rx + (tx - rx) * s + bx * hump;
        out[1] = ry + (ty - ry) * s + by * hump;
        out[2] = D * (1f - s);
    }

    // ---------------------------------------------------------------- making up pitches

    static final class Maker {
        final Random rnd = new Random();
        /** which kinds may come */
        boolean[] kinds = {true, true, true, false};
        /** 0 slow 60-70, 1 normal 70-85, 2 fast 85-100 km/h */
        int speedLevel = 1;
        /** added by the remote's - / + */
        int speedAdd;
        /** part of pitches outside the zone */
        float ballShare = 0.15f;
        /** fixed order of kinds (0 fast 1 curve 2 change 3 slider) for "순서 정하기" */
        int[] order = {FAST, FAST, CURVE, CHANGE};
        int orderPos;
        boolean useOrder;

        static float speedLow(int level) {
            return level == 0 ? 60 : level == 2 ? 85 : 70;
        }

        static float speedHigh(int level) {
            return level == 0 ? 70 : level == 2 ? 100 : 85;
        }

        String speedText() {
            return Math.round(speedLow(speedLevel) + speedAdd) + "~" + Math.round(speedHigh(speedLevel) + speedAdd) + " km/h";
        }

        /** the fastball speed the remote shows (middle of the range) */
        int baseSpeed() {
            return Math.round((speedLow(speedLevel) + speedHigh(speedLevel)) / 2f + speedAdd);
        }

        int pickKind() {
            if (useOrder && order.length > 0) {
                for (int tries = 0; tries < order.length; tries++) {
                    int k = order[orderPos % order.length];
                    orderPos++;
                    if (kinds[k]) return k;
                }
            }
            int n = 0;
            for (boolean b : kinds) if (b) n++;
            if (n == 0) return FAST;
            // fastballs a little more often, like a real pitcher
            float[] w = new float[4];
            float sum = 0;
            for (int i = 0; i < 4; i++) {
                w[i] = kinds[i] ? (i == FAST ? 1.6f : 1f) : 0f;
                sum += w[i];
            }
            float r = rnd.nextFloat() * sum;
            for (int i = 0; i < 4; i++) {
                r -= w[i];
                if (r <= 0 && kinds[i]) return i;
            }
            return FAST;
        }

        int pickCourse() {
            if (rnd.nextFloat() < ballShare) return 9 + rnd.nextInt(4);
            return rnd.nextInt(9);
        }

        float pickFastSpeed() {
            float lo = speedLow(speedLevel) + speedAdd, hi = speedHigh(speedLevel) + speedAdd;
            return lo + rnd.nextFloat() * (hi - lo);
        }

        BatPitch next(boolean rightBatter, boolean rightPitcher) {
            BatPitch p = new BatPitch();
            p.type = pickKind();
            p.course = pickCourse();
            p.kmh = Math.max(30, pickFastSpeed() * SPEED_MUL[p.type]);
            p.rightBatter = rightBatter;
            p.rightPitcher = rightPitcher;
            p.build();
            return p;
        }

        /** a pitch picked on the remote: kind, course 0..12, fastball-equivalent speed */
        BatPitch picked(int type, int course, int kmh, boolean rightBatter, boolean rightPitcher) {
            BatPitch p = new BatPitch();
            p.type = Math.max(0, Math.min(3, type));
            p.course = course < 0 || course > 12 ? pickCourse() : course;
            p.kmh = Math.max(30, Math.min(140, kmh));
            p.rightBatter = rightBatter;
            p.rightPitcher = rightPitcher;
            p.build();
            return p;
        }
    }
}
