import com.hcchess.core.*;

public class EngineTest {
    static void puzzle(String name, String fen, String want, long ms) {
        Search s = new Search(18);
        Position p = new Position(fen);
        s.eval.botSide = p.side;
        long t = System.currentTimeMillis();
        Search.Result r = s.think(p, ms, 64, null);
        System.out.printf("%s %-22s best=%s want=%s score=%d depth=%d nodes=%d %.0fknps pv=%s%n",
            Position.uci(r.move).equals(want) ? "OK " : "BAD", name, Position.uci(r.move), want, r.score, r.depth, r.nodes,
            r.nodes / Math.max(1.0, System.currentTimeMillis() - t), r.pv);
    }
    public static void main(String[] a) {
        puzzle("mate in 1", "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1", "a1a8", 1000);
        puzzle("mate in 2 (Qxh7)", "r1bq2r1/b4pk1/p1pp1p2/1p2pP2/1P2P1PB/3P4/1PPQ2P1/R3K2R w - - 0 1", "d2h6", 3000);
        puzzle("win queen fork", "r3k2r/ppp2ppp/2n5/3q4/8/2N5/PPP2PPP/R1BQKB1R w KQkq - 0 1", "c3d5", 2000);
        puzzle("back rank", "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", "d1d8", 1000);
        puzzle("Legal's mate idea", "r2qkbnr/ppp2ppp/2np4/4N3/2B1P1b1/2N5/PPPP1PPP/R1BbK2R w KQkq - 0 6", "c4f7", 3000);
        puzzle("smothered", "r1b3kr/ppp1Bp1p/1b6/n2P4/2p3q1/2Q2N2/P4PPP/RN2R1K1 w - - 1 0", "c3f6", 3000);
        // speed from the start position
        Search s = new Search(20);
        Position p = new Position();
        s.think(p, 3000, 64, (d, sc, n, pv) -> System.out.println("  start d" + d + " " + sc + " " + n + " " + pv));
    }
}
