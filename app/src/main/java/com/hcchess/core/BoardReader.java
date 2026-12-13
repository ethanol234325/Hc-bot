package com.hcchess.core;

import java.util.ArrayList;

/**
 * Reads the chess position from a screenshot.
 *
 * Each square is cut into a 16x16 grid. The square's own background colour is taken from its border
 * (median), so highlighted / tinted squares still work. Grid cells that differ from that colour are
 * "piece" cells. Pieces are recognised by nearest match against samples learned from the starting
 * position (calibration), comparing only the piece cells, so the square colour doesn't matter.
 */
public final class BoardReader {
    public static final int G = 16;
    static final int DIFF_T = 60;

    public static final class Feat {
        final boolean[] mask = new boolean[G * G];
        final int[] rgb = new int[G * G];
        int count;
        double lum;   // mean luminance of the piece cells
    }

    private static final class Sample { final Feat f; final int piece; Sample(Feat f, int p) { this.f = f; this.piece = p; } }

    private final ArrayList<Sample> samples = new ArrayList<>();
    public volatile boolean calibrated;
    public boolean flipped;          // true = black pieces at the bottom of the screen
    public int occThreshold = 18;    // piece cells needed to call a square occupied
    public String lastError = "";

    // board rectangle as fractions of the captured image
    public double left, top, right, bottom;

    public void setRect(double l, double t, double r, double b) { left = l; top = t; right = r; bottom = b; }

    /** Screen-space column/row (0..7, top-left origin) of a square index (a1 = 0). */
    public int col(int sq) { int f = sq & 7; return flipped ? 7 - f : f; }
    public int row(int sq) { int r = sq >> 3; return flipped ? r : 7 - r; }

    /** Centre of a square as fractions of the image. */
    public double[] center(int sq) {
        double w = (right - left) / 8, h = (bottom - top) / 8;
        return new double[]{left + (col(sq) + 0.5) * w, top + (row(sq) + 0.5) * h};
    }

    // ---------------- features ----------------
    Feat feature(int[] px, int w, int h, int c, int r) {
        double sw = (right - left) * w / 8.0, sh = (bottom - top) * h / 8.0;
        double sx = left * w + c * sw, sy = top * h + r * sh;
        // background = median of the border band
        int ns = 16, k = 0;
        int[] rr = new int[ns * 4], gg = new int[ns * 4], bb = new int[ns * 4];
        for (int i = 0; i < ns; i++) {
            double t = 0.1 + 0.8 * i / (ns - 1);
            double[][] pts = {{t, 0.06}, {t, 0.94}, {0.06, t}, {0.94, t}};
            for (double[] pt : pts) {
                int v = px(px, w, h, sx + pt[0] * sw, sy + pt[1] * sh);
                rr[k] = (v >> 16) & 255; gg[k] = (v >> 8) & 255; bb[k] = v & 255; k++;
            }
        }
        java.util.Arrays.sort(rr); java.util.Arrays.sort(gg); java.util.Arrays.sort(bb);
        int br = rr[k / 2], bg = gg[k / 2], bbv = bb[k / 2];

        Feat f = new Feat();
        double lumSum = 0;
        double cw = 0.76 / G;
        for (int gy = 0; gy < G; gy++) for (int gx = 0; gx < G; gx++) {
            double fx = 0.12 + (gx + 0.5) * cw, fy = 0.12 + (gy + 0.5) * cw;
            int sr = 0, sg = 0, sb = 0;
            for (int j = 0; j < 4; j++) {
                double ox = ((j & 1) == 0 ? -0.25 : 0.25) * cw, oy = ((j & 2) == 0 ? -0.25 : 0.25) * cw;
                int v = px(px, w, h, sx + (fx + ox) * sw, sy + (fy + oy) * sh);
                sr += (v >> 16) & 255; sg += (v >> 8) & 255; sb += v & 255;
            }
            sr >>= 2; sg >>= 2; sb >>= 2;
            int d = Math.abs(sr - br) + Math.abs(sg - bg) + Math.abs(sb - bbv);
            int i = gy * G + gx;
            if (d > DIFF_T) {
                f.mask[i] = true; f.rgb[i] = (sr << 16) | (sg << 8) | sb; f.count++;
                lumSum += 0.299 * sr + 0.587 * sg + 0.114 * sb;
            }
        }
        f.lum = f.count > 0 ? lumSum / f.count : 0;
        return f;
    }

    private static int px(int[] px, int w, int h, double x, double y) {
        int xi = (int) x, yi = (int) y;
        if (xi < 0) xi = 0; if (yi < 0) yi = 0; if (xi >= w) xi = w - 1; if (yi >= h) yi = h - 1;
        return px[yi * w + xi];
    }

    static double dist(Feat a, Feat b) {
        int s = 0;
        for (int i = 0; i < G * G; i++) {
            boolean ma = a.mask[i], mb = b.mask[i];
            if (!ma && !mb) continue;
            if (ma != mb) { s += 100; continue; }
            int x = a.rgb[i], y = b.rgb[i];
            int d = Math.abs(((x >> 16) & 255) - ((y >> 16) & 255)) + Math.abs(((x >> 8) & 255) - ((y >> 8) & 255)) + Math.abs((x & 255) - (y & 255));
            s += Math.min(d, 300) / 3;
        }
        return s / (double) (G * G);
    }

    // ---------------- calibration ----------------
    /**
     * Learn the pieces from a screenshot of the starting position, or of the position after
     * White's first move (so it works when you play Black). Works with either side at the bottom.
     */
    public boolean calibrate(int[] px, int w, int h) {
        refineRect(px, w, h);
        Feat[][] f = new Feat[8][8];
        int[] counts = new int[64];
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) { f[r][c] = feature(px, w, h, c, r); counts[r * 8 + c] = f[r][c].count; }
        int[] sorted = counts.clone();
        java.util.Arrays.sort(sorted);
        // 32 empty squares and 32 pieces at the start (and still after the first move)
        if (sorted[32] <= sorted[31] + 4) {
            lastError = "Can't tell pieces from empty squares. Put the grid exactly on the board, at the start of a game.";
            return false;
        }
        int thr = (sorted[31] + sorted[32]) / 2;
        // which colour is at the bottom: compare brightness of the pieces in the top and bottom two rows
        double topLum = 0, botLum = 0; int topN = 0, botN = 0;
        for (int c = 0; c < 8; c++) for (int r : new int[]{0, 1, 6, 7}) {
            Feat x = f[r][c];
            if (x.count <= thr) continue;
            if (r <= 1) { topLum += x.lum; topN++; } else { botLum += x.lum; botN++; }
        }
        if (topN < 12 || botN < 12) {
            lastError = "This doesn't look like the start of a game. Start a new game, then calibrate.";
            return false;
        }
        boolean blackBottom = topLum / topN > botLum / botN;
        String back = "RNBQKBNR";
        ArrayList<Sample> ns = new ArrayList<>();
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            if (r >= 2 && r <= 5) continue;
            if (f[r][c].count <= thr) continue;          // that piece has already moved
            boolean topSide = r <= 1;
            int color = topSide ^ blackBottom ? Position.BLACK : Position.WHITE;
            int type;
            if (r == 1 || r == 6) type = Position.PAWN;
            else {
                int file = blackBottom ? 7 - c : c;
                type = "PNBRQK".indexOf(back.charAt(file)) + 1;
            }
            ns.add(new Sample(f[r][c], type | (color << 3)));
        }
        java.util.ArrayList<Sample> old;
        synchronized (samples) { old = new ArrayList<>(samples); samples.clear(); samples.addAll(ns); }
        int oldThr = occThreshold; boolean oldFlip = flipped, oldCal = calibrated;
        occThreshold = thr;
        flipped = blackBottom;
        calibrated = true;
        // self-check: must read as the start position, or the start plus one White move
        int[] got = read(px, w, h);
        if (!isStart(got) && !isFirstMove(got)) {
            int bad = 0; int[] want = new Position().toSq64();
            for (int i = 0; i < 64; i++) if (got[i] != want[i]) bad++;
            lastError = "Some squares were misread – move the grid so its lines sit exactly on the squares, then try again.";
            synchronized (samples) { samples.clear(); samples.addAll(old); }
            occThreshold = oldThr; flipped = oldFlip; calibrated = oldCal;
            return false;
        }
        lastError = "";
        return true;
    }

    // ---------------- auto-snap ----------------
    /**
     * Nudges the board rectangle so the 8x8 grid sits exactly on the squares. A correctly placed grid has every
     * square's edge in one flat colour; a misplaced one has edges that run into the neighbouring squares.
     * Searches shifts of up to a third of a square and size changes of up to 6%.
     */
    public void refineRect(int[] px, int w, int h) {
        double l = left * w, t = top * h, bw = (right - left) * w, bh = (bottom - top) * h;
        double sqw = bw / 8, sqh = bh / 8;
        double bestS = Double.MAX_VALUE, bx = 0, by = 0, bz = 1;
        // coarse
        for (double z = 0.94; z <= 1.0601; z += 0.01)
            for (double dy = -0.35; dy <= 0.3501; dy += 0.05)
                for (double dx = -0.35; dx <= 0.3501; dx += 0.05) {
                    double sc = gridScore(px, w, h, l + dx * sqw, t + dy * sqh, bw * z, bh * z);
                    if (sc < bestS) { bestS = sc; bx = dx; by = dy; bz = z; }
                }
        // fine
        double cx = bx, cy = by, cz = bz;
        for (double z = cz - 0.01; z <= cz + 0.01001; z += 0.002)
            for (double dy = cy - 0.05; dy <= cy + 0.05001; dy += 0.01)
                for (double dx = cx - 0.05; dx <= cx + 0.05001; dx += 0.01) {
                    double sc = gridScore(px, w, h, l + dx * sqw, t + dy * sqh, bw * z, bh * z);
                    if (sc < bestS) { bestS = sc; bx = dx; by = dy; bz = z; }
                }
        double nl = l + bx * sqw, nt = t + by * sqh;
        left = nl / w; top = nt / h; right = (nl + bw * bz) / w; bottom = (nt + bh * bz) / h;
    }

    /** Sum over all squares of how much the colours along each square's edge differ from their median. */
    private static double gridScore(int[] px, int w, int h, double l, double t, double bw, double bh) {
        double sw = bw / 8, sh = bh / 8;
        int ns = 10;
        int[] rr = new int[ns * 4], gg = new int[ns * 4], bb = new int[ns * 4];
        double total = 0;
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            double sx = l + c * sw, sy = t + r * sh;
            int k = 0;
            for (int i = 0; i < ns; i++) {
                double q = 0.08 + 0.84 * i / (ns - 1);
                int v;
                v = px(px, w, h, sx + q * sw, sy + 0.035 * sh); rr[k] = (v >> 16) & 255; gg[k] = (v >> 8) & 255; bb[k++] = v & 255;
                v = px(px, w, h, sx + q * sw, sy + 0.965 * sh); rr[k] = (v >> 16) & 255; gg[k] = (v >> 8) & 255; bb[k++] = v & 255;
                v = px(px, w, h, sx + 0.035 * sw, sy + q * sh); rr[k] = (v >> 16) & 255; gg[k] = (v >> 8) & 255; bb[k++] = v & 255;
                v = px(px, w, h, sx + 0.965 * sw, sy + q * sh); rr[k] = (v >> 16) & 255; gg[k] = (v >> 8) & 255; bb[k++] = v & 255;
            }
            int mr = median(rr, k), mg = median(gg, k), mb = median(bb, k);
            for (int i = 0; i < k; i++) {
                int d = Math.abs(rr[i] - mr) + Math.abs(gg[i] - mg) + Math.abs(bb[i] - mb);
                total += Math.min(d, 150);
            }
        }
        return total;
    }

    private static int median(int[] a, int n) {
        int[] c = java.util.Arrays.copyOf(a, n);
        java.util.Arrays.sort(c);
        return c[n / 2];
    }

    /** True if obs is the position after one legal White move from the start. */
    public static boolean isFirstMove(int[] obs) {
        return firstMove(obs) != 0;
    }

    /** White's first move that produces obs, or 0. */
    public static int firstMove(int[] obs) {
        Position p = new Position();
        int[] ms = new int[256];
        int n = p.legalMoves(ms);
        for (int i = 0; i < n; i++) {
            p.make(ms[i]);
            boolean eq = java.util.Arrays.equals(p.toSq64(), obs);
            p.unmake();
            if (eq) return ms[i];
        }
        return 0;
    }

    // ---------------- reading ----------------
    /** Piece-cell counts of all 64 squares (for tests / diagnostics). */
    public int[] debugCounts(int[] px, int w, int h) {
        int[] o = new int[64];
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) o[r * 8 + c] = feature(px, w, h, c, r).count;
        return o;
    }

    /** Piece codes in screen order (index = row * 8 + col, top-left first). */
    public int[] readGrid(int[] px, int w, int h) {
        int[] out = new int[64];
        ArrayList<Sample> ss;
        synchronized (samples) { ss = new ArrayList<>(samples); }
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            Feat f = feature(px, w, h, c, r);
            if (f.count < occThreshold) continue;
            double best = Double.MAX_VALUE; int bp = 0;
            for (Sample s : ss) {
                double d = dist(f, s.f);
                if (d < best) { best = d; bp = s.piece; }
            }
            out[r * 8 + c] = bp;
        }
        return out;
    }

    /** Converts a screen-order grid to squares (a1 = 0) for the given orientation. */
    public static int[] toSquares(int[] grid, boolean blackBottom) {
        int[] out = new int[64];
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            int file = blackBottom ? 7 - c : c, rank = blackBottom ? r : 7 - r;
            out[rank * 8 + file] = grid[r * 8 + c];
        }
        return out;
    }

    /** Piece codes for all 64 squares (a1 = 0) using the current orientation. */
    public int[] read(int[] px, int w, int h) { return toSquares(readGrid(px, w, h), flipped); }

    /** Save the learned pieces so calibration survives restarts. */
    public byte[] save() {
        ArrayList<Sample> ss;
        synchronized (samples) { ss = new ArrayList<>(samples); }
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(16 + ss.size() * (8 + G * G * 4));
        bb.putInt(1).putInt(ss.size()).putInt(occThreshold).putInt(flipped ? 1 : 0);
        for (Sample s : ss) {
            bb.putInt(s.piece).putInt(s.f.count);
            for (int i = 0; i < G * G; i++) bb.putInt(s.f.mask[i] ? s.f.rgb[i] : -1);
        }
        return bb.array();
    }

    public boolean load(byte[] data) {
        try {
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(data);
            if (bb.getInt() != 1) return false;
            int n = bb.getInt();
            occThreshold = bb.getInt(); flipped = bb.getInt() == 1;
            ArrayList<Sample> ns = new ArrayList<>();
            for (int k = 0; k < n; k++) {
                int piece = bb.getInt();
                Feat f = new Feat(); f.count = bb.getInt();
                for (int i = 0; i < G * G; i++) { int v = bb.getInt(); if (v != -1) { f.mask[i] = true; f.rgb[i] = v; } }
                ns.add(new Sample(f, piece));
            }
            synchronized (samples) { samples.clear(); samples.addAll(ns); }
            calibrated = n > 0;
            return calibrated;
        } catch (RuntimeException e) { return false; }
    }

    public static boolean isStart(int[] obs) {
        int[] want = new Position().toSq64();
        return java.util.Arrays.equals(obs, want);
    }
}
