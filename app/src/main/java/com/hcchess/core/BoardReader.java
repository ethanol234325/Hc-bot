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
    /** Learn the pieces from a screenshot of the starting position. Returns true on success. */
    public boolean calibrate(int[] px, int w, int h) {
        Feat[][] f = new Feat[8][8];
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) f[r][c] = feature(px, w, h, c, r);
        int minPiece = Integer.MAX_VALUE, maxEmpty = 0;
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            boolean piece = r <= 1 || r >= 6;
            if (piece) minPiece = Math.min(minPiece, f[r][c].count); else maxEmpty = Math.max(maxEmpty, f[r][c].count);
        }
        if (minPiece <= maxEmpty + 4) {
            lastError = "Can't tell pieces from empty squares. Put the box exactly on the board, at the starting position.";
            return false;
        }
        occThreshold = (minPiece + maxEmpty) / 2;
        double topLum = 0, botLum = 0;
        for (int c = 0; c < 8; c++) { topLum += f[0][c].lum + f[1][c].lum; botLum += f[6][c].lum + f[7][c].lum; }
        boolean blackBottom = topLum > botLum;
        String back = "RNBQKBNR";
        ArrayList<Sample> ns = new ArrayList<>();
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            if (r >= 2 && r <= 5) continue;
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
        synchronized (samples) { samples.clear(); samples.addAll(ns); }
        flipped = blackBottom;
        calibrated = true;
        // self-check
        int[] got = read(px, w, h);
        int[] want = new Position().toSq64();
        int bad = 0;
        for (int i = 0; i < 64; i++) if (got[i] != want[i]) bad++;
        if (bad > 0) {
            lastError = bad + " squares misread after calibration – try again with the box tighter on the board.";
            calibrated = false;
            return false;
        }
        lastError = "";
        return true;
    }

    // ---------------- reading ----------------
    /** Piece codes for all 64 squares (a1 = 0), using Position's piece encoding. */
    public int[] read(int[] px, int w, int h) {
        int[] out = new int[64];
        ArrayList<Sample> ss;
        synchronized (samples) { ss = new ArrayList<>(samples); }
        for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
            Feat f = feature(px, w, h, c, r);
            int file = flipped ? 7 - c : c, rank = flipped ? r : 7 - r;
            int sq = rank * 8 + file;
            if (f.count < occThreshold) { out[sq] = 0; continue; }
            double best = Double.MAX_VALUE; int bp = 0;
            for (Sample s : ss) {
                double d = dist(f, s.f);
                if (d < best) { best = d; bp = s.piece; }
            }
            out[sq] = bp;
        }
        return out;
    }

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
