import com.hcchess.core.*;
import java.awt.*;
import java.awt.image.BufferedImage;

/** Simulates a phone: renders the board, the bot reads pixels and "taps"; an opponent engine plays the other side. */
public class LoopTest {
    static final int W = 720, H = 1440, BX = 20, BY = 360, BS = 680;
    static final Color LIGHT = new Color(0xEEEED2), DARK = new Color(0x769656), HL = new Color(0xBACA44);
    static Font font = new Font("DejaVu Sans", Font.PLAIN, 72);

    static int[] render(Position p, boolean blackBottom, int hlFrom, int hlTo) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0x302E2B)); g.fillRect(0, 0, W, H);
        int sq = BS / 8;
        int[] b = p.toSq64();
        for (int i = 0; i < 64; i++) {
            int f = i & 7, r = i >> 3;
            int c = blackBottom ? 7 - f : f, row = blackBottom ? r : 7 - r;
            int x = BX + c * sq, y = BY + row * sq;
            boolean light = ((f + r) & 1) == 1;
            Color col = light ? LIGHT : DARK;
            if (i == hlFrom || i == hlTo) col = HL;
            g.setColor(col); g.fillRect(x, y, sq, sq);
            if (p.inCheck() && Position.sq88(i) == p.kingSq[p.side]) {
                g.setPaint(new RadialGradientPaint(x + sq / 2f, y + sq / 2f, sq * 0.7f, new float[]{0f, 0.45f, 1f},
                    new Color[]{new Color(255, 0, 0, 255), new Color(231, 0, 0, 160), new Color(169, 0, 0, 0)}));
                g.fillRect(x, y, sq, sq);
            }
            // coordinate labels like chess.com
            g.setFont(new Font("DejaVu Sans", Font.BOLD, 13));
            g.setColor(light ? DARK : LIGHT);
            if (c == 0) g.drawString("" + (char) ('1' + r), x + 3, y + 14);
            if (row == 7) g.drawString("" + (char) ('a' + f), x + sq - 11, y + sq - 3);
            int pc = b[i];
            if (pc == 0) continue;
            int t = pc & 7;
            String solid = "" + "♟♞♝♜♛♚".charAt(t - 1);
            String outline = "" + "♙♘♗♖♕♔".charAt(t - 1);
            g.setFont(font);
            FontMetrics fm = g.getFontMetrics();
            int tx = x + (sq - fm.stringWidth(solid)) / 2, ty = y + sq - 14;
            if ((pc >> 3) == 0) { g.setColor(Color.WHITE); g.drawString(solid, tx, ty); g.setColor(new Color(0x222222)); g.drawString(outline, tx, ty); }
            else { g.setColor(new Color(0x1a1a1a)); g.drawString(solid, tx, ty); }
        }
        g.dispose();
        int[] px = img.getRGB(0, 0, W, H, null, 0, W);
        for (int i = 0; i < px.length; i++) px[i] &= 0xffffff;
        return px;
    }

    public static void main(String[] a) throws Exception {
        for (int cfg = 0; cfg < 3; cfg++) {
            boolean blackBottom = cfg >= 1, calibBlack = cfg == 1;
            ChessBot bot = new ChessBot();
            bot.level = 1;
            bot.reader.setRect(BX / (double) W, BY / (double) H, (BX + BS) / (double) W, (BY + BS) / (double) H);
            Position screen = new Position();
            boolean ok = bot.reader.calibrate(render(screen, calibBlack, -1, -1), W, H);
            System.out.println("calibrated as " + (calibBlack ? "black" : "white") + ", playing " + (blackBottom ? "black" : "white") + ":" + " ok=" + ok + " flipped=" + bot.reader.flipped + " thr=" + bot.reader.occThreshold + " " + bot.reader.lastError);
            if (!ok) continue;
            bot.newGame();
            bot.setPlaying(true);
            Search opp = new Search(16);
            opp.eval.botSide = blackBottom ? 0 : 1;
            int hlF = -1, hlT = -1, plies = 0;
            long now = 0;
            StringBuilder moves = new StringBuilder();
            while (plies < 160) {
                int[] ms = new int[256];
                if (screen.legalMoves(ms) == 0 || screen.halfmove >= 100 || screen.isRepetition()) break;
                if (screen.side != (blackBottom ? 1 : 0) && plies == 30) {
                    // the opponent's app allows a weird move: teleport one of its pieces to an empty square
                    int[] bb = screen.toSq64(); int oc = screen.side;
                    int src = -1, dst = -1;
                    for (int i = 0; i < 64 && src < 0; i++) { int pc = bb[i]; if (pc != 0 && (pc >> 3) == oc && (pc & 7) == Position.KNIGHT) src = i; }
                    if (src < 0) for (int i = 0; i < 64 && src < 0; i++) { int pc = bb[i]; if (pc != 0 && (pc >> 3) == oc && (pc & 7) != Position.KING) src = i; }
                    for (int i = 27; i < 64 && dst < 0; i += 3) if (bb[i] == 0) dst = i;
                    bb[dst] = bb[src]; bb[src] = 0;
                    screen.setBoard(bb, oc ^ 1);
                    hlF = src; hlT = dst; plies++;
                    moves.append("[teleport] ");
                    System.out.println("  opponent teleported a piece at ply 30");
                } else if (screen.side != (blackBottom ? 1 : 0)) {
                    Search.Result r = opp.think(screen, 60, 4, null);
                    screen.make(r.move); hlF = Position.sq64(Position.from(r.move)); hlT = Position.sq64(Position.to(r.move));
                    moves.append(Position.uci(r.move)).append(' ');
                    plies++;
                }
                // feed frames until the bot acts (or ~20 s simulated)
                ChessBot.Action act = null;
                for (int k = 0; k < 400 && act == null; k++) {
                    now += 150;
                    act = bot.onFrame(render(screen, blackBottom, hlF, hlT), W, H, now);
                    if (act == null && screen.side == (blackBottom ? 1 : 0)) Thread.sleep(5);
                    if (bot.lost) break;
                }
                if (bot.lost) { System.out.println("LOST TRACK at ply " + plies + " fen " + screen.fen()); break; }
                if (bot.status.startsWith("Re-synced")) System.out.println("  bot: " + bot.status + " (ply " + plies + ")");
                if (act == null) { System.out.println("no action; status=" + bot.status); break; }
                // the "app" applies the tapped move (promotions auto-queen)
                int m = 0; int[] lm = new int[256]; int n = screen.legalMoves(lm);
                for (int i = 0; i < n; i++)
                    if (Position.sq64(Position.from(lm[i])) == act.from && Position.sq64(Position.to(lm[i])) == act.to
                        && (Position.promo(lm[i]) == 0 || Position.promo(lm[i]) == Position.QUEEN)) m = lm[i];
                if (m == 0) { System.out.println("ILLEGAL tap " + act.uci); break; }
                screen.make(m); hlF = act.from; hlT = act.to; plies++;
                moves.append(act.uci).append(' ');
            }
            // let the bot see the final position
            for (int k = 0; k < 3; k++) { now += 150; bot.onFrame(render(screen, blackBottom, hlF, hlT), W, H, now); }
            boolean synced = java.util.Arrays.equals(bot.gameCopy().toSq64(), screen.toSq64());
            System.out.println("plies=" + plies + " synced=" + synced + " status=" + bot.status + "\n  " + moves);
            System.out.println("  final " + screen.fen());
        }
        System.exit(0);
    }
}
