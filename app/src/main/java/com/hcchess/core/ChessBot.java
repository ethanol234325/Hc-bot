package com.hcchess.core;

/**
 * The bot's brain: watches board readings, keeps the game in sync, thinks on its turn
 * and hands back moves to tap. Pure Java so it can be tested off the phone.
 */
public final class ChessBot {

    public static final String[] LEVELS = {"1200", "1600", "2000", "Max"};
    public static final String[] STYLES = {"Solid", "Aggressive", "Berserk"};

    /** A move to perform on screen. Squares use a1 = 0 .. h8 = 63. */
    public static final class Action {
        public final int from, to; public final boolean promotion; public final String uci;
        Action(int f, int t, boolean p, String u) { from = f; to = t; promotion = p; uci = u; }
    }

    public final BoardReader reader = new BoardReader();
    public final Search search = new Search(19);
    public volatile boolean playing;
    public volatile int level = 2, style = 1;

    // state shown on the panel
    public volatile String status = "Calibrate first: open a new game, then ⚙ Calibrate";
    public volatile String info = "";
    public volatile boolean lost;

    private Position game = new Position();
    private int botColor = Position.WHITE;
    private int[] lastObs;
    private int stable;
    private int lostReads;

    private volatile Search.Result result;
    private volatile Thread thinker;
    private int gen;                 // bumps whenever the game changes, so stale results are dropped
    private int sentMove;
    private long sentAt;
    private int retries;

    public synchronized Position gameCopy() { return game.copy(); }
    public int botColor() { return botColor; }

    /** Called with each new screenshot (a few times a second). Returns a move to tap, or null. */
    public synchronized Action onFrame(int[] px, int w, int h, long now) {
        if (!reader.calibrated) { status = "Calibrate first: open a new game, then ⚙ Calibrate"; return null; }
        int[] grid = reader.readGrid(px, w, h);
        // stable = same occupancy and colours as last read; a flickering piece type doesn't count as movement
        if (lastObs != null && score(grid, lastObs) < 100) stable++;
        else stable = 0;
        lastObs = grid;
        if (stable < 1) return null;          // wait until pieces stop moving (animations)

        boolean fl = reader.flipped;
        int[] obs = BoardReader.toSquares(grid, fl), alt = BoardReader.toSquares(grid, !fl);
        int[] cur = game.toSq64();
        if (close(cur, obs)) { lostReads = 0; lost = false; return onSynced(now); }
        if (close(cur, alt)) { setFlipped(!fl); lostReads = 0; lost = false; return onSynced(now); }

        // something changed: find the legal move that explains it
        int m = matchMove(game, obs);
        if (m != 0) { apply(m); return null; }
        m = matchMove(game, alt);
        if (m != 0) { setFlipped(!fl); apply(m); return null; }
        int[] two = matchTwo(game, obs);
        if (two != null) { apply(two[0]); apply(two[1]); return null; }

        // a new game (either side at the bottom), possibly with White's first move already played
        for (boolean o : new boolean[]{fl, !fl}) {
            int[] v = BoardReader.toSquares(grid, o);
            if (BoardReader.isStart(v)) { reader.flipped = o; newGame(); return null; }
            int fm = BoardReader.firstMove(v);
            if (fm != 0) { reader.flipped = o; newGame(); apply(fm); return null; }
        }

        // nothing explains the board (misread, or the app allowed an unusual move):
        // once the screen has been steady for about a second, rebuild the game from what's shown
        lostReads++;
        if (lostReads >= 6) {
            if (autoResync(grid)) return null;
            lost = true; status = "Can't read the board – check nothing covers it";
        }
        return null;
    }

    /** Rebuilds the game from the screen. Side to move = opposite of whoever's pieces left squares. */
    private boolean autoResync(int[] grid) {
        boolean fl = orientationOf(grid, reader.flipped);
        int[] obs = BoardReader.toSquares(grid, fl);
        int wk = 0, bk = 0;
        for (int pc : obs) { if (pc == Position.KING) wk++; if (pc == (Position.KING | 8)) bk++; }
        if (wk != 1 || bk != 1) return false;
        int[] cur = game.toSq64();
        int[] left = new int[2];
        for (int i = 0; i < 64; i++) if (cur[i] != 0 && obs[i] == 0) left[cur[i] >> 3]++;
        int side = left[0] == left[1] ? game.side : (left[0] > left[1] ? Position.BLACK : Position.WHITE);
        reader.flipped = fl;
        botColor = fl ? Position.BLACK : Position.WHITE;
        Position p = new Position();
        p.setBoard(obs, side);
        if (p.attacked(p.kingSq[side ^ 1], side)) { side ^= 1; p.setBoard(obs, side); }  // side not to move can't be in check
        stopThinking();
        game = p;
        gen++; sentMove = 0; result = null; lost = false; lostReads = 0;
        status = "Re-synced from the screen – " + (side == botColor ? "my move" : "their move");
        return true;
    }

    /** Guess orientation: White's pieces sit lower on the screen when White is at the bottom. */
    static boolean orientationOf(int[] grid, boolean fallback) {
        double wRow = 0, bRow = 0; int wn = 0, bn = 0;
        for (int i = 0; i < 64; i++) {
            int pc = grid[i];
            if (pc == 0) continue;
            if ((pc >> 3) == 0) { wRow += i / 8; wn++; } else { bRow += i / 8; bn++; }
        }
        if (wn == 0 || bn == 0) return fallback;
        return wRow / wn < bRow / bn;
    }

    /** Board orientation changed (e.g. switched to playing Black): the bot plays the bottom side. */
    private void setFlipped(boolean f) {
        reader.flipped = f;
        int c = f ? Position.BLACK : Position.WHITE;
        if (c != botColor) { botColor = c; stopThinking(); gen++; sentMove = 0; result = null; }
    }

    private Action onSynced(long now) {
        int[] ms = new int[256];
        int n = game.legalMoves(ms);
        if (n == 0) {
            status = game.inCheck() ? (game.side == botColor ? "Checkmated. GG!" : "Checkmate! 😎") : "Stalemate";
            return null;
        }
        if (game.side != botColor) {
            status = "Waiting for their move";
            return null;
        }
        if (!playing) { status = "My move – press ▶ Start to play"; return null; }
        if (sentMove != 0) {
            // the move was tapped but the board hasn't changed yet
            if (now - sentAt > 1600) {
                retries++;
                sentAt = now;
                status = retries >= 3 ? "My move isn't registering – try Tap mode: Drag" : "Retrying " + Position.uci(sentMove);
                return action(sentMove);
            }
            return null;
        }
        Search.Result r = result;
        if (r != null) {
            result = null;
            if (r.move == 0) return null;
            sentMove = r.move; sentAt = now; retries = 0;
            status = "Playing " + Position.uci(r.move);
            return action(r.move);
        }
        if (thinker == null || !thinker.isAlive()) startThinking();
        return null;
    }

    private Action action(int m) {
        int f = Position.sq64(Position.from(m)), t = Position.sq64(Position.to(m));
        return new Action(f, t, Position.promo(m) != 0, Position.uci(m));
    }

    private void startThinking() {
        final int myGen = gen;
        final Position p = game.copy();
        configure();
        final long time; final int depth;
        switch (level) {
            case 0: time = 400; depth = 3; break;
            case 1: time = 800; depth = 5; break;
            case 3: time = 5000; depth = 64; break;
            default: time = 2000; depth = 64;
        }
        final long budget = game.fullmove <= 6 ? time / 2 : time;   // openings don't need deep thought
        status = "Thinking…";
        Thread t = new Thread(() -> {
            Search.Result r = search.think(p, budget, depth, (d, sc, nodes, pv) -> {
                info = "depth " + d + "  " + fmtScore(sc) + "  " + pv;
            });
            synchronized (ChessBot.this) {
                if (gen == myGen) result = r;
            }
        }, "hcchess-search");
        t.setPriority(Thread.NORM_PRIORITY);
        thinker = t;
        t.start();
    }

    private void configure() {
        Eval e = search.eval;
        e.botSide = botColor;
        e.aggro = style == 0 ? 1.0 : style == 1 ? 1.3 : 1.6;
        search.contempt = style == 0 ? 0 : style == 1 ? 10 : 15;
        e.noise = level == 0 ? 70 : level == 1 ? 30 : level == 2 ? 8 : 0;
    }

    public static String fmtScore(int sc) {
        // score is from the side to move = the bot
        if (Math.abs(sc) > Search.MATE - 200) {
            int plies = Search.MATE - Math.abs(sc);
            return (sc > 0 ? "mate in " : "mated in ") + ((plies + 1) / 2);
        }
        return String.format(java.util.Locale.US, "%+.2f", sc / 100.0);
    }

    private void apply(int m) {
        boolean mine = game.side == botColor;
        game.make(m);
        if (game.ply > 800) game = game.copy();
        gen++;
        sentMove = 0; result = null;
        stopThinking();
        if (!mine) status = "They played " + Position.uci(m);
    }

    /** Asks the search to stop; a new search only starts once the old thread has finished. */
    private void stopThinking() {
        search.stop = true;
    }

    public synchronized void newGame() {
        stopThinking();
        game = new Position();
        botColor = reader.flipped ? Position.BLACK : Position.WHITE;
        search.eval.seed = System.nanoTime();
        gen++; sentMove = 0; result = null; lost = false; lostReads = 0;
        status = "New game – I'm " + (botColor == Position.WHITE ? "White" : "Black");
    }

    /** Rebuild the game from what's on screen. */
    public synchronized void resync(boolean botToMove) {
        if (lastObs == null) return;
        stopThinking();
        reader.flipped = orientationOf(lastObs, reader.flipped);
        botColor = reader.flipped ? Position.BLACK : Position.WHITE;
        Position p = new Position();
        p.setBoard(BoardReader.toSquares(lastObs, reader.flipped), botToMove ? botColor : botColor ^ 1);
        game = p;
        gen++; sentMove = 0; result = null; lost = false; lostReads = 0;
        status = "Resynced – " + (botToMove ? "my move" : "their move");
    }

    public synchronized void setPlaying(boolean on) {
        playing = on;
        if (!on) { stopThinking(); result = null; sentMove = 0; }
    }

    // --------- matching readings to moves ---------
    /**
     * Same position: occupancy and colours must match exactly; piece types may be misread on a few squares
     * (which squares are occupied, and by which colour, already pins down every move).
     */
    static boolean close(int[] a, int[] b) { return score(a, b) <= 6; }

    /** 0 = identical; +1 per piece-type misread; +100 per square where occupancy/colour differs. */
    static int score(int[] a, int[] b) {
        int s = 0;
        for (int i = 0; i < 64; i++) {
            if (a[i] == b[i]) continue;
            if (a[i] != 0 && b[i] != 0 && (a[i] >> 3) == (b[i] >> 3)) s += 1; else s += 100;
        }
        return s;
    }

    static int matchMove(Position p, int[] obs) {
        int[] ms = new int[256];
        int n = p.legalMoves(ms);
        int best = 0, bestScore = Integer.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            p.make(ms[i]);
            int s = score(p.toSq64(), obs);
            p.unmake();
            if (s < bestScore) { bestScore = s; best = ms[i]; }
        }
        return bestScore <= 6 ? best : 0;
    }

    static int[] matchTwo(Position p, int[] obs) {
        int[] ms = new int[256], ms2 = new int[256];
        int n = p.legalMoves(ms);
        for (int i = 0; i < n; i++) {
            p.make(ms[i]);
            int n2 = p.legalMoves(ms2);
            for (int j = 0; j < n2; j++) {
                p.make(ms2[j]);
                int s = score(p.toSq64(), obs);
                p.unmake();
                if (s <= 6) { p.unmake(); return new int[]{ms[i], ms2[j]}; }
            }
            p.unmake();
        }
        return null;
    }
}
