package com.hcchess.core;

import static com.hcchess.core.Position.*;

/**
 * Iterative-deepening alpha-beta (PVS) with a transposition table, quiescence search,
 * null-move pruning, late-move reductions, killer and history move ordering.
 */
public final class Search {
    public static final int INF = 32000, MATE = 30000;

    public interface Listener { void info(int depth, int score, long nodes, String pv); }

    public static final class Result {
        public int move, score, depth; public long nodes; public String pv = "";
    }

    public final Eval eval = new Eval();
    public volatile boolean stop;
    public int contempt = 25;       // aggressive bots avoid draws

    private final int ttMask;
    private final long[] ttKey;
    private final long[] ttData;

    private Position pos;
    private long nodes, deadline;
    private int rootSide;
    private static final int MAXPLY = 64;
    private final int[][] killers = new int[MAXPLY + 1][2];
    private final int[][] history = new int[128][128];
    private final int[][] moveBuf = new int[MAXPLY + 8][256];
    private final int[][] scoreBuf = new int[MAXPLY + 8][256];
    private final int[][] pv = new int[MAXPLY + 1][MAXPLY + 1];
    private final int[] pvLen = new int[MAXPLY + 1];

    public Search(int ttBits) {
        ttMask = (1 << ttBits) - 1;
        ttKey = new long[1 << ttBits];
        ttData = new long[1 << ttBits];
    }

    public void clear() {
        java.util.Arrays.fill(ttKey, 0); java.util.Arrays.fill(ttData, 0);
        for (int[] h : history) java.util.Arrays.fill(h, 0);
    }

    // ---- TT ----
    private static final int EXACT = 1, LOWER = 2, UPPER = 3;
    private void ttStore(long key, int move, int depth, int flag, int score, int ply) {
        if (score > MATE - 200) score += ply; else if (score < -MATE + 200) score -= ply;
        int i = (int) key & ttMask;
        long old = ttData[i];
        if (ttKey[i] == key && ((old >>> 20) & 0xff) > depth && flag != EXACT && move == 0) return;
        ttKey[i] = key;
        ttData[i] = (move & 0xfffffL) | ((long) (depth & 0xff) << 20) | ((long) flag << 28) | ((long) (score & 0xffff) << 32);
    }

    /** Returns the root move to play. maxDepth caps depth; timeMs caps time. */
    public Result think(Position root, long timeMs, int maxDepth, Listener listener) {
        pos = root.copy();
        stop = false;
        nodes = 0;
        rootSide = pos.side;
        long start = System.currentTimeMillis();
        deadline = start + timeMs;
        for (int[] k : killers) { k[0] = 0; k[1] = 0; }
        for (int[] h : history) for (int j = 0; j < 128; j++) h[j] >>= 2;

        Result res = new Result();
        int[] legal = new int[256];
        int nLegal = pos.legalMoves(legal);
        if (nLegal == 0) return res;
        res.move = legal[0];
        if (nLegal == 1) { res.depth = 1; res.pv = uci(legal[0]); return res; }

        int prevScore = 0, sameBest = 0, lastBest = 0;
        for (int d = 1; d <= Math.min(maxDepth, MAXPLY - 4); d++) {
            int alpha = -INF, beta = INF;
            if (d >= 5) { alpha = prevScore - 40; beta = prevScore + 40; }
            int sc;
            rootIterBest = 0;
            while (true) {
                sc = negamax(d, 0, alpha, beta, true);
                if (stop) break;
                if (sc <= alpha) { alpha = Math.max(-INF, alpha - 150); }
                else if (sc >= beta) { beta = Math.min(INF, beta + 150); }
                else break;
                if (alpha <= -INF + 1 && beta >= INF - 1) { /* full window next */ }
            }
            if (stop && d > 1) {
                // a root move that fully finished searching and beat the others is safe to play
                if (rootIterBest != 0) res.move = rootIterBest;
                break;
            }
            int scoreJump = Math.abs(sc - prevScore);
            prevScore = sc;
            if (pvLen[0] > 0 && pv[0][0] != 0) res.move = pv[0][0];
            res.score = sc; res.depth = d; res.nodes = nodes;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < pvLen[0]; i++) sb.append(uci(pv[0][i])).append(' ');
            res.pv = sb.toString().trim();
            if (listener != null) listener.info(d, sc, nodes, res.pv);
            long el = System.currentTimeMillis() - start;
            if (Math.abs(sc) > MATE - 100 && d >= 6) break;
            if (el > timeMs * 0.55) break;   // next iteration would not finish
            // easy move: same best move for several depths and a stable score -> stop early
            sameBest = res.move == lastBest ? sameBest + 1 : 0;
            lastBest = res.move;
            if (d >= 8 && sameBest >= 4 && scoreJump < 30 && el > timeMs * 0.25) break;
        }
        res.nodes = nodes;
        return res;
    }

    private int rootIterBest;

    private boolean timeUp() {
        if ((nodes & 2047) == 0 && System.currentTimeMillis() > deadline) stop = true;
        return stop;
    }

    private int drawScore() { return pos.side == rootSide ? -contempt : contempt; }

    private int negamax(int depth, int ply, int alpha, int beta, boolean allowNull) {
        pvLen[ply] = 0;
        if (ply > 0) {
            if (pos.halfmove >= 100 || pos.isRepetition() || pos.insufficientMaterial()) return drawScore();
            // mate distance pruning
            alpha = Math.max(alpha, -MATE + ply); beta = Math.min(beta, MATE - ply - 1);
            if (alpha >= beta) return alpha;
        }
        boolean inCheck = pos.inCheck();
        if (inCheck) depth++;
        if (depth <= 0) return quiesce(ply, alpha, beta);
        nodes++;
        if (timeUp()) return 0;
        if (ply >= MAXPLY) return eval.evaluate(pos);

        boolean pvNode = beta - alpha > 1;
        long key = pos.hash;
        int i = (int) key & ttMask;
        int ttMove = 0;
        if (ttKey[i] == key) {
            long d = ttData[i];
            ttMove = (int) (d & 0xfffff);
            int td = (int) ((d >>> 20) & 0xff), fl = (int) ((d >>> 28) & 3);
            int ts = (short) ((d >>> 32) & 0xffff);
            if (ts > MATE - 200) ts -= ply; else if (ts < -MATE + 200) ts += ply;
            if (!pvNode && td >= depth && ply > 0) {
                if (fl == EXACT) return ts;
                if (fl == LOWER && ts >= beta) return ts;
                if (fl == UPPER && ts <= alpha) return ts;
            }
        }

        int staticEval = inCheck ? -INF : eval.evaluate(pos);

        // reverse futility pruning
        if (!pvNode && !inCheck && depth <= 3 && Math.abs(beta) < MATE - 200 && staticEval - 90 * depth >= beta) return staticEval;

        // null move
        if (allowNull && !pvNode && !inCheck && depth >= 3 && staticEval >= beta && hasPieces(pos.side)) {
            int R = depth >= 6 ? 3 : 2;
            pos.makeNull();
            int sc = -negamax(depth - 1 - R, ply + 1, -beta, -beta + 1, false);
            pos.unmakeNull();
            if (stop) return 0;
            if (sc >= beta) return sc >= MATE - 200 ? beta : sc;
        }

        int[] ms = moveBuf[ply], ss = scoreBuf[ply];
        int n = pos.gen(ms, false);
        scoreMoves(ms, ss, n, ttMove, ply);

        int best = -INF, bestMove = 0, legal = 0, origAlpha = alpha;
        for (int k = 0; k < n; k++) {
            pickNext(ms, ss, k, n);
            int m = ms[k];
            boolean isCap = pos.b[to(m)] != 0 || (flags(m) & F_EP) != 0;
            boolean quiet = !isCap && promo(m) == 0;
            if (!pos.make(m)) continue;
            legal++;
            boolean givesCheck = pos.inCheck();
            int sc;
            if (legal == 1) {
                sc = -negamax(depth - 1, ply + 1, -beta, -alpha, true);
            } else {
                // futility: skip late quiet moves near the leaves
                if (!pvNode && !inCheck && !givesCheck && quiet && depth <= 2 && staticEval + 120 * depth <= alpha && legal > 3) {
                    pos.unmake(); continue;
                }
                int red = 0;
                if (depth >= 3 && quiet && !inCheck && !givesCheck && legal > 3) {
                    red = 1 + (legal > 8 ? 1 : 0) + (depth >= 8 ? 1 : 0);
                    if (pvNode) red--;
                    if (m == killers[ply][0] || m == killers[ply][1]) red = Math.max(0, red - 1);
                }
                sc = -negamax(depth - 1 - red, ply + 1, -alpha - 1, -alpha, true);
                if (sc > alpha && red > 0) sc = -negamax(depth - 1, ply + 1, -alpha - 1, -alpha, true);
                if (sc > alpha && sc < beta) sc = -negamax(depth - 1, ply + 1, -beta, -alpha, true);
            }
            pos.unmake();
            if (stop) return 0;
            if (sc > best) {
                best = sc; bestMove = m;
                if (sc > alpha) {
                    alpha = sc;
                    pv[ply][0] = m;
                    System.arraycopy(pv[ply + 1], 0, pv[ply], 1, pvLen[ply + 1]);
                    pvLen[ply] = pvLen[ply + 1] + 1;
                    if (ply == 0 && sc < beta) rootIterBest = m;
                    if (sc >= beta) {
                        if (quiet) {
                            if (killers[ply][0] != m) { killers[ply][1] = killers[ply][0]; killers[ply][0] = m; }
                            history[from(m)][to(m)] += depth * depth;
                            if (history[from(m)][to(m)] > 1_000_000) for (int[] h : history) for (int j = 0; j < 128; j++) h[j] >>= 1;
                        }
                        break;
                    }
                }
            }
        }
        if (legal == 0) return inCheck ? -MATE + ply : drawScore();
        int flag = best >= beta ? LOWER : best > origAlpha ? EXACT : UPPER;
        ttStore(key, bestMove, depth, flag, best, ply);
        return best;
    }

    private int quiesce(int ply, int alpha, int beta) {
        nodes++;
        pvLen[ply] = 0;
        if (timeUp()) return 0;
        int stand = eval.evaluate(pos);
        if (ply >= MAXPLY) return stand;
        if (stand >= beta) return stand;
        if (stand > alpha) alpha = stand;
        int[] ms = moveBuf[ply], ss = scoreBuf[ply];
        int n = pos.gen(ms, true);
        scoreMoves(ms, ss, n, 0, ply);
        for (int k = 0; k < n; k++) {
            pickNext(ms, ss, k, n);
            int m = ms[k];
            int victim = pos.b[to(m)] & 7;
            if ((flags(m) & F_EP) != 0) victim = PAWN;
            // delta pruning
            if (promo(m) == 0 && stand + Eval.MG_VAL[victim] + 200 < alpha) continue;
            if (!pos.make(m)) continue;
            int sc = -quiesce(ply + 1, -beta, -alpha);
            pos.unmake();
            if (stop) return 0;
            if (sc > alpha) {
                alpha = sc;
                if (sc >= beta) return sc;
            }
        }
        return alpha;
    }

    private boolean hasPieces(int side) {
        for (int s = 0; s < 128; s++) {
            if ((s & 0x88) != 0) { s += 7; continue; }
            int p = pos.b[s];
            if (p != 0 && (p >> 3) == side) { int t = p & 7; if (t != PAWN && t != KING) return true; }
        }
        return false;
    }

    private void scoreMoves(int[] ms, int[] ss, int n, int ttMove, int ply) {
        for (int k = 0; k < n; k++) {
            int m = ms[k];
            if (m == ttMove) { ss[k] = 10_000_000; continue; }
            int victim = pos.b[to(m)] & 7;
            if ((flags(m) & F_EP) != 0) victim = PAWN;
            if (victim != 0) ss[k] = 1_000_000 + victim * 100 - (pos.b[from(m)] & 7);
            else if (promo(m) == QUEEN) ss[k] = 900_000;
            else if (m == killers[ply][0]) ss[k] = 800_000;
            else if (m == killers[ply][1]) ss[k] = 700_000;
            else ss[k] = history[from(m)][to(m)];
        }
    }

    private static void pickNext(int[] ms, int[] ss, int k, int n) {
        int bi = k;
        for (int j = k + 1; j < n; j++) if (ss[j] > ss[bi]) bi = j;
        if (bi != k) {
            int t = ms[k]; ms[k] = ms[bi]; ms[bi] = t;
            t = ss[k]; ss[k] = ss[bi]; ss[bi] = t;
        }
    }
}
