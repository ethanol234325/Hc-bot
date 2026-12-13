import com.hcchess.core.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/** Calibrate on the user's real screenshot (Black at the bottom, White has played c4). */
public class RealShot {
    public static void main(String[] a) throws Exception {
        BufferedImage img = ImageIO.read(new File(a[0]));
        int w = img.getWidth(), h = img.getHeight();
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < px.length; i++) px[i] &= 0xffffff;
        BoardReader r = new BoardReader();
        r.setRect(0, 1.0 / h, 1080.0 / w, 1081.0 / h);
        boolean ok = r.calibrate(px, w, h);
        System.out.println("calibrate ok=" + ok + " blackBottom=" + r.flipped + " thr=" + r.occThreshold + " err=" + r.lastError);
        int[] sq = r.read(px, w, h);
        Position p = new Position(); p.setBoard(sq, 1);
        System.out.println("read: " + p.fen());
        System.out.println("first move: " + Position.uci(BoardReader.firstMove(sq)));

        ChessBot bot = new ChessBot();
        bot.reader.setRect(0, 1.0 / h, 1080.0 / w, 1081.0 / h);
        bot.reader.calibrate(px, w, h);
        bot.reader.flipped = false;   // pretend it was calibrated as White before
        bot.setPlaying(true);
        for (int k = 0; k < 4; k++) bot.onFrame(px, w, h, k * 150);
        System.out.println("bot: " + bot.status + " | botColor=" + (bot.botColor() == 1 ? "black" : "white") + " | game " + bot.gameCopy().fen());
        Thread.sleep(2500);
        ChessBot.Action act = null;
        for (int k = 4; k < 10 && act == null; k++) act = bot.onFrame(px, w, h, k * 150);
        System.out.println("bot reply: " + (act == null ? "none" : act.uci) + " | " + bot.info);
        System.exit(0);
    }
}
