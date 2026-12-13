import com.hcchess.core.Position;

public class Perft {
    static long perft(Position p, int d) {
        if (d == 0) return 1;
        int[] ms = new int[256];
        int n = p.gen(ms, false);
        long c = 0;
        for (int i = 0; i < n; i++) if (p.make(ms[i])) { c += perft(p, d - 1); p.unmake(); }
        return c;
    }
    static void check(String fen, int d, long want) {
        Position p = new Position(fen);
        long h = p.hash;
        long t = System.nanoTime();
        long got = perft(p, d);
        double s = (System.nanoTime() - t) / 1e9;
        System.out.printf("%s d%d got %d want %d %s (%.1fs) hashok=%b%n", got == want ? "OK " : "BAD", d, got, want, fen, s, h == p.hash && h == p.computeHash());
    }
    public static void main(String[] a) {
        check(Position.START_FEN, 5, 4865609);
        check("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", 4, 4085603);
        check("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", 5, 674624);
        check("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1", 4, 422333);
        check("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8", 4, 2103487);
    }
}
