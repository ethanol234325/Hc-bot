package com.hcchess.core;

import java.util.Random;

/**
 * Chess position on a 0x88 board with legal move generation, make/unmake and Zobrist hashing.
 * Squares: 0x88 index = rank * 16 + file (a1 = 0, h8 = 0x77).
 * Pieces: type 1..6 (P N B R Q K), black pieces have bit 8 set. 0 = empty.
 */
public final class Position {
    public static final int PAWN = 1, KNIGHT = 2, BISHOP = 3, ROOK = 4, QUEEN = 5, KING = 6;
    public static final int WHITE = 0, BLACK = 1;
    public static final int F_EP = 1, F_CASTLE = 2, F_DOUBLE = 4;
    public static final String START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    static final int[] KNIGHT_D = {33, 31, 18, 14, -33, -31, -18, -14};
    static final int[] KING_D = {1, -1, 16, -16, 17, 15, -17, -15};
    static final int[] BISHOP_D = {17, 15, -17, -15};
    static final int[] ROOK_D = {1, -1, 16, -16};

    // Zobrist keys
    static final long[][] Z_PIECE = new long[16][128];
    static final long[] Z_CASTLE = new long[16];
    static final long[] Z_EP = new long[128];
    static final long Z_SIDE;
    static {
        Random r = new Random(0x5EEDC0FFEEL);
        for (int p = 0; p < 16; p++) for (int s = 0; s < 128; s++) Z_PIECE[p][s] = r.nextLong();
        for (int i = 0; i < 16; i++) Z_CASTLE[i] = r.nextLong();
        for (int i = 0; i < 128; i++) Z_EP[i] = r.nextLong();
        Z_SIDE = r.nextLong();
    }
    // castle rights cleared when a piece moves from / to a square
    static final int[] CASTLE_MASK = new int[128];
    static {
        for (int i = 0; i < 128; i++) CASTLE_MASK[i] = 15;
        CASTLE_MASK[0x00] &= ~2; CASTLE_MASK[0x07] &= ~1; CASTLE_MASK[0x04] &= ~3;
        CASTLE_MASK[0x70] &= ~8; CASTLE_MASK[0x77] &= ~4; CASTLE_MASK[0x74] &= ~12;
    }

    public final int[] b = new int[128];
    public int side, castle, ep = -1, halfmove, fullmove = 1;
    public long hash;
    public final int[] kingSq = new int[2];

    // undo stack + hash history (for repetition)
    private static final int MAXH = 1024;
    private final int[] uMove = new int[MAXH], uCap = new int[MAXH], uCastle = new int[MAXH], uEp = new int[MAXH], uHalf = new int[MAXH];
    public final long[] hist = new long[MAXH];
    public int ply;          // number of moves made on this object (index into stacks)
    public int histBase;     // history entries before this index are "game" moves

    public static int type(int p) { return p & 7; }
    public static int color(int p) { return p >> 3; }
    public static int sq64(int s) { return (s >> 4) * 8 + (s & 7); }
    public static int sq88(int s) { return (s >> 3) * 16 + (s & 7); }

    public static int from(int m) { return m & 127; }
    public static int to(int m) { return (m >> 7) & 127; }
    public static int promo(int m) { return (m >> 14) & 7; }
    public static int flags(int m) { return (m >> 17) & 7; }
    static int mk(int f, int t, int pr, int fl) { return f | (t << 7) | (pr << 14) | (fl << 17); }

    public Position() { setFen(START_FEN); }
    public Position(String fen) { setFen(fen); }

    public Position copy() {
        Position p = new Position();
        System.arraycopy(b, 0, p.b, 0, 128);
        p.side = side; p.castle = castle; p.ep = ep; p.halfmove = halfmove; p.fullmove = fullmove;
        p.hash = hash; p.kingSq[0] = kingSq[0]; p.kingSq[1] = kingSq[1];
        // carry repetition history (only the hashes matter)
        int n = Math.min(ply, MAXH - 300);
        System.arraycopy(hist, ply - n, p.hist, 0, n);
        p.ply = n; p.histBase = n;
        return p;
    }

    public void setFen(String fen) {
        String[] f = fen.trim().split("\\s+");
        java.util.Arrays.fill(b, 0);
        int r = 7, c = 0;
        for (char ch : f[0].toCharArray()) {
            if (ch == '/') { r--; c = 0; }
            else if (Character.isDigit(ch)) c += ch - '0';
            else {
                int t = "pnbrqk".indexOf(Character.toLowerCase(ch)) + 1;
                int col = Character.isUpperCase(ch) ? 0 : 8;
                b[r * 16 + c] = t | col;
                if (t == KING) kingSq[col >> 3] = r * 16 + c;
                c++;
            }
        }
        side = f.length > 1 && f[1].equals("b") ? BLACK : WHITE;
        castle = 0;
        if (f.length > 2) {
            if (f[2].contains("K")) castle |= 1; if (f[2].contains("Q")) castle |= 2;
            if (f[2].contains("k")) castle |= 4; if (f[2].contains("q")) castle |= 8;
        }
        ep = (f.length > 3 && !f[3].equals("-")) ? parseSq(f[3]) : -1;
        halfmove = f.length > 4 ? Integer.parseInt(f[4]) : 0;
        fullmove = f.length > 5 ? Integer.parseInt(f[5]) : 1;
        ply = 0; histBase = 0;
        hash = computeHash();
    }

    /** Build a position from 64 piece codes (index a1=0..h8=63). Castling rights inferred from home squares. */
    public void setBoard(int[] sq64, int sideToMove) {
        java.util.Arrays.fill(b, 0);
        kingSq[0] = kingSq[1] = -1;
        for (int i = 0; i < 64; i++) {
            int p = sq64[i];
            int s = sq88(i);
            b[s] = p;
            if (type(p) == KING) kingSq[color(p)] = s;
        }
        if (kingSq[0] < 0) kingSq[0] = 0x04;   // malformed; avoid crashes
        if (kingSq[1] < 0) kingSq[1] = 0x74;
        castle = 0;
        if (b[0x04] == KING) { if (b[0x07] == ROOK) castle |= 1; if (b[0x00] == ROOK) castle |= 2; }
        if (b[0x74] == (KING | 8)) { if (b[0x77] == (ROOK | 8)) castle |= 4; if (b[0x70] == (ROOK | 8)) castle |= 8; }
        side = sideToMove; ep = -1; halfmove = 0; fullmove = 1; ply = 0; histBase = 0;
        hash = computeHash();
    }

    public int[] toSq64() {
        int[] o = new int[64];
        for (int i = 0; i < 64; i++) o[i] = b[sq88(i)];
        return o;
    }

    public long computeHash() {
        long h = 0;
        for (int s = 0; s < 128; s++) if ((s & 0x88) == 0 && b[s] != 0) h ^= Z_PIECE[b[s]][s];
        h ^= Z_CASTLE[castle];
        if (ep >= 0) h ^= Z_EP[ep];
        if (side == BLACK) h ^= Z_SIDE;
        return h;
    }

    public static int parseSq(String s) { return (s.charAt(1) - '1') * 16 + (s.charAt(0) - 'a'); }
    public static String sqName(int s) { return "" + (char) ('a' + (s & 7)) + (char) ('1' + (s >> 4)); }
    public static String uci(int m) {
        if (m == 0) return "0000";
        String s = sqName(from(m)) + sqName(to(m));
        if (promo(m) != 0) s += " nbrq".charAt(promo(m) - 1);
        return s;
    }

    // ---------------- attacks ----------------
    public boolean attacked(int s, int by) {
        int[] bb = b;
        // pawns
        if (by == WHITE) {
            int a = s - 15; if ((a & 0x88) == 0 && bb[a] == PAWN) return true;
            a = s - 17; if ((a & 0x88) == 0 && bb[a] == PAWN) return true;
        } else {
            int a = s + 15; if ((a & 0x88) == 0 && bb[a] == (PAWN | 8)) return true;
            a = s + 17; if ((a & 0x88) == 0 && bb[a] == (PAWN | 8)) return true;
        }
        int cb = by << 3;
        for (int d : KNIGHT_D) { int a = s + d; if ((a & 0x88) == 0 && bb[a] == (KNIGHT | cb)) return true; }
        for (int d : KING_D) { int a = s + d; if ((a & 0x88) == 0 && bb[a] == (KING | cb)) return true; }
        for (int d : BISHOP_D) {
            int a = s + d;
            while ((a & 0x88) == 0) {
                int p = bb[a];
                if (p != 0) { if (p == (BISHOP | cb) || p == (QUEEN | cb)) return true; break; }
                a += d;
            }
        }
        for (int d : ROOK_D) {
            int a = s + d;
            while ((a & 0x88) == 0) {
                int p = bb[a];
                if (p != 0) { if (p == (ROOK | cb) || p == (QUEEN | cb)) return true; break; }
                a += d;
            }
        }
        return false;
    }

    public boolean inCheck() { return attacked(kingSq[side], side ^ 1); }

    // ---------------- move generation (pseudo-legal) ----------------
    /** Fills moves[] with pseudo-legal moves; returns count. capturesOnly = captures + queen promotions. */
    public int gen(int[] moves, boolean capturesOnly) {
        int n = 0, us = side, them = us ^ 1, cb = us << 3;
        int[] bb = b;
        for (int s = 0; s < 128; s++) {
            if ((s & 0x88) != 0) { s += 7; continue; }
            int p = bb[s];
            if (p == 0 || (p >> 3) != us) continue;
            int t = p & 7;
            if (t == PAWN) {
                int dir = us == WHITE ? 16 : -16;
                int startRank = us == WHITE ? 1 : 6, promoRank = us == WHITE ? 6 : 1;
                int rank = s >> 4;
                int a = s + dir;
                if ((a & 0x88) == 0 && bb[a] == 0) {
                    if (rank == promoRank) {
                        moves[n++] = mk(s, a, QUEEN, 0);
                        if (!capturesOnly) { moves[n++] = mk(s, a, KNIGHT, 0); moves[n++] = mk(s, a, ROOK, 0); moves[n++] = mk(s, a, BISHOP, 0); }
                    } else if (!capturesOnly) {
                        moves[n++] = mk(s, a, 0, 0);
                        int a2 = a + dir;
                        if (rank == startRank && bb[a2] == 0) moves[n++] = mk(s, a2, 0, F_DOUBLE);
                    }
                }
                for (int dx = -1; dx <= 1; dx += 2) {
                    int c = s + dir + dx;
                    if ((c & 0x88) != 0) continue;
                    int q = bb[c];
                    if (q != 0 && (q >> 3) == them) {
                        if (rank == promoRank) {
                            moves[n++] = mk(s, c, QUEEN, 0);
                            if (!capturesOnly) { moves[n++] = mk(s, c, KNIGHT, 0); moves[n++] = mk(s, c, ROOK, 0); moves[n++] = mk(s, c, BISHOP, 0); }
                        } else moves[n++] = mk(s, c, 0, 0);
                    } else if (c == ep) moves[n++] = mk(s, c, 0, F_EP);
                }
            } else if (t == KNIGHT || t == KING) {
                int[] ds = t == KNIGHT ? KNIGHT_D : KING_D;
                for (int d : ds) {
                    int a = s + d;
                    if ((a & 0x88) != 0) continue;
                    int q = bb[a];
                    if (q == 0) { if (!capturesOnly) moves[n++] = mk(s, a, 0, 0); }
                    else if ((q >> 3) == them) moves[n++] = mk(s, a, 0, 0);
                }
                if (t == KING && !capturesOnly) n = genCastles(moves, n, s);
            } else {
                int[] ds = t == BISHOP ? BISHOP_D : t == ROOK ? ROOK_D : KING_D;
                for (int d : ds) {
                    int a = s + d;
                    while ((a & 0x88) == 0) {
                        int q = bb[a];
                        if (q == 0) { if (!capturesOnly) moves[n++] = mk(s, a, 0, 0); }
                        else { if ((q >> 3) == them) moves[n++] = mk(s, a, 0, 0); break; }
                        a += d;
                    }
                }
            }
        }
        return n;
    }

    private int genCastles(int[] moves, int n, int s) {
        int them = side ^ 1;
        if (side == WHITE && s == 0x04) {
            if ((castle & 1) != 0 && b[5] == 0 && b[6] == 0 && b[7] == ROOK && !attacked(4, them) && !attacked(5, them) && !attacked(6, them))
                moves[n++] = mk(4, 6, 0, F_CASTLE);
            if ((castle & 2) != 0 && b[3] == 0 && b[2] == 0 && b[1] == 0 && b[0] == ROOK && !attacked(4, them) && !attacked(3, them) && !attacked(2, them))
                moves[n++] = mk(4, 2, 0, F_CASTLE);
        } else if (side == BLACK && s == 0x74) {
            if ((castle & 4) != 0 && b[0x75] == 0 && b[0x76] == 0 && b[0x77] == (ROOK | 8) && !attacked(0x74, them) && !attacked(0x75, them) && !attacked(0x76, them))
                moves[n++] = mk(0x74, 0x76, 0, F_CASTLE);
            if ((castle & 8) != 0 && b[0x73] == 0 && b[0x72] == 0 && b[0x71] == 0 && b[0x70] == (ROOK | 8) && !attacked(0x74, them) && !attacked(0x73, them) && !attacked(0x72, them))
                moves[n++] = mk(0x74, 0x72, 0, F_CASTLE);
        }
        return n;
    }

    // ---------------- make / unmake ----------------
    /** Makes a pseudo-legal move. Returns false (and undoes it) if it leaves the mover's king in check. */
    public boolean make(int m) {
        int f = from(m), t = to(m), pr = promo(m), fl = flags(m);
        int p = b[f], us = side;
        int i = ply;
        uMove[i] = m; uCastle[i] = castle; uEp[i] = ep; uHalf[i] = halfmove; hist[i] = hash;
        long h = hash;
        if (ep >= 0) h ^= Z_EP[ep];
        h ^= Z_CASTLE[castle];

        int cap;
        if ((fl & F_EP) != 0) {
            int cs = us == WHITE ? t - 16 : t + 16;
            cap = b[cs]; b[cs] = 0; h ^= Z_PIECE[cap][cs];
        } else {
            cap = b[t];
            if (cap != 0) h ^= Z_PIECE[cap][t];
        }
        uCap[i] = cap;

        b[f] = 0; h ^= Z_PIECE[p][f];
        int np = pr != 0 ? (pr | (us << 3)) : p;
        b[t] = np; h ^= Z_PIECE[np][t];
        if ((p & 7) == KING) kingSq[us] = t;

        if ((fl & F_CASTLE) != 0) {
            int rf, rt;
            if (t == f + 2) { rf = f + 3; rt = f + 1; } else { rf = f - 4; rt = f - 1; }
            int rook = b[rf]; b[rf] = 0; b[rt] = rook;
            h ^= Z_PIECE[rook][rf] ^ Z_PIECE[rook][rt];
        }
        castle &= CASTLE_MASK[f] & CASTLE_MASK[t];
        h ^= Z_CASTLE[castle];
        ep = (fl & F_DOUBLE) != 0 ? (f + t) >> 1 : -1;
        if (ep >= 0) h ^= Z_EP[ep];
        halfmove = ((p & 7) == PAWN || cap != 0) ? 0 : halfmove + 1;
        if (us == BLACK) fullmove++;
        side = us ^ 1; h ^= Z_SIDE;
        hash = h;
        ply++;
        if (attacked(kingSq[us], side)) { unmake(); return false; }
        return true;
    }

    public void unmake() {
        ply--;
        int i = ply, m = uMove[i];
        int f = from(m), t = to(m), pr = promo(m), fl = flags(m);
        side ^= 1;
        int us = side;
        if (us == BLACK) fullmove--;
        int p = b[t];
        if (pr != 0) p = PAWN | (us << 3);
        b[f] = p;
        if ((fl & F_EP) != 0) { b[t] = 0; b[us == WHITE ? t - 16 : t + 16] = uCap[i]; }
        else b[t] = uCap[i];
        if ((p & 7) == KING) kingSq[us] = f;
        if ((fl & F_CASTLE) != 0) {
            int rf, rt;
            if (t == f + 2) { rf = f + 3; rt = f + 1; } else { rf = f - 4; rt = f - 1; }
            b[rf] = b[rt]; b[rt] = 0;
        }
        castle = uCastle[i]; ep = uEp[i]; halfmove = uHalf[i]; hash = hist[i];
    }

    /** Null move for null-move pruning. */
    public void makeNull() {
        int i = ply;
        uMove[i] = 0; uCastle[i] = castle; uEp[i] = ep; uHalf[i] = halfmove; hist[i] = hash;
        long h = hash;
        if (ep >= 0) h ^= Z_EP[ep];
        ep = -1; side ^= 1; h ^= Z_SIDE; hash = h; halfmove++;
        ply++;
    }

    public void unmakeNull() {
        ply--;
        int i = ply;
        side ^= 1; ep = uEp[i]; halfmove = uHalf[i]; hash = hist[i]; castle = uCastle[i];
    }

    /** True if the current position already occurred (since the last irreversible move). */
    public boolean isRepetition() {
        int stop = Math.max(0, ply - halfmove);
        for (int i = ply - 2; i >= stop; i -= 2) if (hist[i] == hash) return true;
        return false;
    }

    public int legalMoves(int[] out) {
        int[] tmp = new int[256];
        int n = gen(tmp, false), k = 0;
        for (int i = 0; i < n; i++) if (make(tmp[i])) { unmake(); out[k++] = tmp[i]; }
        return k;
    }

    public boolean insufficientMaterial() {
        int minors = 0;
        for (int s = 0; s < 128; s++) {
            if ((s & 0x88) != 0) continue;
            int t = b[s] & 7;
            if (t == PAWN || t == ROOK || t == QUEEN) return false;
            if (t == KNIGHT || t == BISHOP) minors++;
        }
        return minors <= 1;
    }

    /** Parse a UCI move string against the legal moves; 0 if illegal. */
    public int parseUci(String s) {
        int[] ms = new int[256];
        int n = legalMoves(ms);
        for (int i = 0; i < n; i++) if (uci(ms[i]).equals(s)) return ms[i];
        return 0;
    }

    public String fen() {
        StringBuilder sb = new StringBuilder();
        for (int r = 7; r >= 0; r--) {
            int e = 0;
            for (int c = 0; c < 8; c++) {
                int p = b[r * 16 + c];
                if (p == 0) { e++; continue; }
                if (e > 0) { sb.append(e); e = 0; }
                char ch = "?pnbrqk".charAt(p & 7);
                sb.append(color(p) == WHITE ? Character.toUpperCase(ch) : ch);
            }
            if (e > 0) sb.append(e);
            if (r > 0) sb.append('/');
        }
        sb.append(side == WHITE ? " w " : " b ");
        String c = (castle & 1) != 0 ? "K" : "";
        if ((castle & 2) != 0) c += "Q"; if ((castle & 4) != 0) c += "k"; if ((castle & 8) != 0) c += "q";
        sb.append(c.isEmpty() ? "-" : c).append(' ').append(ep >= 0 ? sqName(ep) : "-");
        sb.append(' ').append(halfmove).append(' ').append(fullmove);
        return sb.toString();
    }
}
