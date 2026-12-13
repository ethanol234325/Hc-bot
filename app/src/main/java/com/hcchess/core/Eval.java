package com.hcchess.core;

import static com.hcchess.core.Position.*;

/**
 * Tapered evaluation with an "aggression" knob.
 * botSide's attacks on the enemy king, its pawn storms and its initiative are weighted up by aggro.
 */
public final class Eval {
    public int botSide = WHITE;
    public double aggro = 1.4;      // 1.0 solid, 1.4 aggressive, 1.9 berserk
    public int noise = 0;           // centipawns of deterministic per-position noise (weaker levels)
    public long seed = 0;           // per-game seed so games differ

    static final int[] MG_VAL = {0, 90, 320, 335, 480, 960, 0};
    static final int[] EG_VAL = {0, 115, 300, 315, 525, 950, 0};
    static final int[] PHASE = {0, 0, 1, 1, 2, 4, 0};

    // Tables printed rank 8 -> rank 1, from White's point of view.
    static final int[] P_MG = {
        0, 0, 0, 0, 0, 0, 0, 0,
        50, 50, 50, 50, 50, 50, 50, 50,
        10, 10, 20, 30, 30, 20, 10, 10,
        5, 5, 10, 25, 25, 10, 5, 5,
        0, 0, 0, 20, 20, 0, 0, 0,
        5, -5, -10, 0, 0, -10, -5, 5,
        5, 10, 10, -20, -20, 10, 10, 5,
        0, 0, 0, 0, 0, 0, 0, 0};
    static final int[] P_EG = {
        0, 0, 0, 0, 0, 0, 0, 0,
        70, 70, 70, 70, 70, 70, 70, 70,
        40, 40, 40, 40, 40, 40, 40, 40,
        22, 22, 22, 22, 22, 22, 22, 22,
        10, 10, 10, 10, 10, 10, 10, 10,
        3, 3, 3, 3, 3, 3, 3, 3,
        0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0};
    static final int[] N_T = {
        -50, -40, -30, -30, -30, -30, -40, -50,
        -40, -20, 0, 0, 0, 0, -20, -40,
        -30, 0, 10, 15, 15, 10, 0, -30,
        -30, 5, 15, 20, 20, 15, 5, -30,
        -30, 0, 15, 20, 20, 15, 0, -30,
        -30, 5, 10, 15, 15, 10, 5, -30,
        -40, -20, 0, 5, 5, 0, -20, -40,
        -50, -40, -30, -30, -30, -30, -40, -50};
    static final int[] B_T = {
        -20, -10, -10, -10, -10, -10, -10, -20,
        -10, 0, 0, 0, 0, 0, 0, -10,
        -10, 0, 5, 10, 10, 5, 0, -10,
        -10, 5, 5, 10, 10, 5, 5, -10,
        -10, 0, 10, 10, 10, 10, 0, -10,
        -10, 10, 10, 10, 10, 10, 10, -10,
        -10, 5, 0, 0, 0, 0, 5, -10,
        -20, -10, -10, -10, -10, -10, -10, -20};
    static final int[] R_T = {
        0, 0, 0, 0, 0, 0, 0, 0,
        5, 10, 10, 10, 10, 10, 10, 5,
        -5, 0, 0, 0, 0, 0, 0, -5,
        -5, 0, 0, 0, 0, 0, 0, -5,
        -5, 0, 0, 0, 0, 0, 0, -5,
        -5, 0, 0, 0, 0, 0, 0, -5,
        -5, 0, 0, 0, 0, 0, 0, -5,
        0, 0, 0, 5, 5, 0, 0, 0};
    static final int[] Q_T = {
        -20, -10, -10, -5, -5, -10, -10, -20,
        -10, 0, 0, 0, 0, 0, 0, -10,
        -10, 0, 5, 5, 5, 5, 0, -10,
        -5, 0, 5, 5, 5, 5, 0, -5,
        0, 0, 5, 5, 5, 5, 0, -5,
        -10, 5, 5, 5, 5, 5, 0, -10,
        -10, 0, 5, 0, 0, 0, 0, -10,
        -20, -10, -10, -5, -5, -10, -10, -20};
    static final int[] K_MG = {
        -30, -40, -40, -50, -50, -40, -40, -30,
        -30, -40, -40, -50, -50, -40, -40, -30,
        -30, -40, -40, -50, -50, -40, -40, -30,
        -30, -40, -40, -50, -50, -40, -40, -30,
        -20, -30, -30, -40, -40, -30, -30, -20,
        -10, -20, -20, -20, -20, -20, -20, -10,
        20, 20, 0, 0, 0, 0, 20, 20,
        20, 30, 10, 0, 0, 10, 30, 20};
    static final int[] K_EG = {
        -50, -40, -30, -20, -20, -30, -40, -50,
        -30, -20, -10, 0, 0, -10, -20, -30,
        -30, -10, 20, 30, 30, 20, -10, -30,
        -30, -10, 30, 40, 40, 30, -10, -30,
        -30, -10, 30, 40, 40, 30, -10, -30,
        -30, -10, 20, 30, 30, 20, -10, -30,
        -30, -30, 0, 0, 0, 0, -30, -30,
        -50, -30, -30, -30, -30, -30, -30, -50};
    static final int[][] MG_T = {null, P_MG, N_T, B_T, R_T, Q_T, K_MG};
    static final int[][] EG_T = {null, P_EG, N_T, B_T, R_T, Q_T, K_EG};
    static final int[] PASSED = {0, 5, 10, 20, 35, 60, 100, 0};
    static final int[] ATT_W = {0, 0, 2, 2, 3, 5, 0};

    // scratch
    private final int[][] pawnCount = new int[2][10];     // index file+1
    private final int[][] pawnMinRank = new int[2][10];   // lowest rank of a pawn on file
    private final int[][] pawnMaxRank = new int[2][10];

    static int tIdx(int s, int col) {
        int r = s >> 4, f = s & 7;
        return col == WHITE ? (7 - r) * 8 + f : r * 8 + f;
    }

    /** Score in centipawns from the side to move's point of view. */
    public int evaluate(Position p) {
        int[] b = p.b;
        for (int c = 0; c < 2; c++) for (int f = 0; f < 10; f++) { pawnCount[c][f] = 0; pawnMinRank[c][f] = 8; pawnMaxRank[c][f] = -1; }
        int phase = 0;
        int bishops0 = 0, bishops1 = 0;
        for (int s = 0; s < 128; s++) {
            if ((s & 0x88) != 0) { s += 7; continue; }
            int q = b[s];
            if (q == 0) continue;
            int t = q & 7, c = q >> 3;
            phase += PHASE[t];
            if (t == PAWN) {
                int f = (s & 7) + 1, r = s >> 4;
                pawnCount[c][f]++;
                if (r < pawnMinRank[c][f]) pawnMinRank[c][f] = r;
                if (r > pawnMaxRank[c][f]) pawnMaxRank[c][f] = r;
            } else if (t == BISHOP) { if (c == 0) bishops0++; else bishops1++; }
        }
        if (phase > 24) phase = 24;

        int[] mg = new int[2], eg = new int[2];
        int[] attUnits = new int[2], attackers = new int[2];
        int k0 = p.kingSq[0], k1 = p.kingSq[1];

        for (int s = 0; s < 128; s++) {
            if ((s & 0x88) != 0) { s += 7; continue; }
            int q = b[s];
            if (q == 0) continue;
            int t = q & 7, c = q >> 3, ti = tIdx(s, c);
            mg[c] += MG_VAL[t] + MG_T[t][ti];
            eg[c] += EG_VAL[t] + EG_T[t][ti];
            int f = (s & 7) + 1, r = s >> 4;
            int enemyK = c == 0 ? k1 : k0;

            if (t == PAWN) {
                int o = c ^ 1;
                if (pawnCount[c][f] > 1) { mg[c] -= 10; eg[c] -= 15; }
                if (pawnCount[c][f - 1] == 0 && pawnCount[c][f + 1] == 0) { mg[c] -= 10; eg[c] -= 12; }
                boolean passed = true;
                for (int ff = f - 1; ff <= f + 1 && passed; ff++) {
                    if (pawnCount[o][ff] == 0) continue;
                    if (c == WHITE ? pawnMaxRank[o][ff] > r : pawnMinRank[o][ff] < r) passed = false;
                }
                if (passed) {
                    int rel = c == WHITE ? r : 7 - r;
                    mg[c] += PASSED[rel] / 2; eg[c] += PASSED[rel] + PASSED[rel] / 2;
                }
                // pawn storm toward the enemy king (aggressive play)
                if (c == botSide && Math.abs((enemyK & 7) - (s & 7)) <= 1) {
                    int rel = c == WHITE ? r : 7 - r;
                    if (rel >= 3) mg[c] += (int) ((rel - 2) * 4 * aggro);
                }
                continue;
            }
            if (t == KING) continue;

            // mobility + king-zone attacks
            int mob = 0, units = 0;
            int cb = c << 3;
            if (t == KNIGHT) {
                for (int d : KNIGHT_D) {
                    int a = s + d;
                    if ((a & 0x88) != 0) continue;
                    int x = b[a];
                    if (x == 0 || (x >> 3) != c) mob++;
                    if (near(a, enemyK)) units++;
                }
            } else {
                int[] ds = t == BISHOP ? BISHOP_D : t == ROOK ? ROOK_D : KING_D;
                for (int d : ds) {
                    int a = s + d;
                    while ((a & 0x88) == 0) {
                        int x = b[a];
                        if (near(a, enemyK)) units++;
                        if (x == 0) mob++;
                        else { if ((x >> 3) != c) mob++; if (x != (QUEEN | cb) && x != (ROOK | cb) && x != (BISHOP | cb)) break; }
                        a += d;
                    }
                }
            }
            switch (t) {
                case KNIGHT: mg[c] += (mob - 4) * 4; eg[c] += (mob - 4) * 4; break;
                case BISHOP: mg[c] += (mob - 6) * 5; eg[c] += (mob - 6) * 5; break;
                case ROOK: {
                    mg[c] += (mob - 7) * 2; eg[c] += (mob - 7) * 4;
                    if (pawnCount[c][f] == 0) {
                        if (pawnCount[c ^ 1][f] == 0) { mg[c] += 25; eg[c] += 10; } else { mg[c] += 12; eg[c] += 5; }
                    }
                    int rel = c == WHITE ? r : 7 - r;
                    if (rel == 6) { mg[c] += 15; eg[c] += 25; }
                    break;
                }
                case QUEEN: mg[c] += (mob - 13); eg[c] += (mob - 13) * 2; break;
            }
            if (units > 0) { attUnits[c] += units * ATT_W[t]; attackers[c]++; }
        }

        // king attack (middlegame)
        for (int c = 0; c < 2; c++) {
            if (attackers[c] >= 2) {
                int u = attUnits[c];
                int danger = Math.min(u * u / 3, 350);
                if (c == botSide) danger = (int) (danger * aggro);
                mg[c] += danger;
            }
        }
        // pawn shield
        for (int c = 0; c < 2; c++) {
            int k = p.kingSq[c], kf = k & 7, kr = k >> 4;
            int back = c == WHITE ? 0 : 7, dir = c == WHITE ? 1 : -1;
            if (kr != back || (kf >= 3 && kf <= 4)) { if (kr != back) mg[c] -= 15; continue; }
            int shield = 0;
            for (int ff = Math.max(0, kf - 1); ff <= Math.min(7, kf + 1); ff++) {
                int s1 = (kr + dir) * 16 + ff, s2 = (kr + 2 * dir) * 16 + ff;
                if (b[s1] == (PAWN | (c << 3))) shield += 12;
                else if (b[s2] == (PAWN | (c << 3))) shield += 6;
                else shield -= 15;
            }
            mg[c] += shield;
        }
        if (bishops0 >= 2) { mg[0] += 35; eg[0] += 50; }
        if (bishops1 >= 2) { mg[1] += 35; eg[1] += 50; }

        int mgS = mg[0] - mg[1], egS = eg[0] - eg[1];
        int score = (mgS * phase + egS * (24 - phase)) / 24;
        // drag toward a draw in pawnless low-material endgames
        if (pawnCount(0) == 0 && pawnCount(1) == 0 && Math.abs(score) < 400) score /= 4;
        if (p.side == BLACK) score = -score;
        score += 12;   // tempo
        if (noise > 0) {
            long h = (p.hash ^ seed) * 0x9E3779B97F4A7C15L;
            score += (int) ((h >>> 40) % (2 * noise + 1)) - noise;
        }
        return score;
    }

    private int pawnCount(int c) { int n = 0; for (int f = 1; f <= 8; f++) n += pawnCount[c][f]; return n; }

    private static boolean near(int a, int k) {
        int df = (a & 7) - (k & 7), dr = (a >> 4) - (k >> 4);
        return df <= 1 && df >= -1 && dr <= 1 && dr >= -1;
    }
}
