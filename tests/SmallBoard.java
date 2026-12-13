import com.hcchess.core.*;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;

/** Puts the user's real board, shrunk, on a 1080x2400 "screen", downsamples to the capture size, then calibrates. */
public class SmallBoard {
    public static void main(String[] a) throws Exception {
        BufferedImage shot = ImageIO.read(new File(a[0]));
        BufferedImage board = shot.getSubimage(0, 1, 1080, 1080);
        int capW = Integer.parseInt(a[1]);
        for (double frac : new double[]{1.0, 0.5, 0.4}) for (double[] err : new double[][]{{0,0,0},{0.05,0,0},{0.1,0.1,0},{0.2,0,0},{0,0,0.03},{0,0,-0.03},{0.1,-0.1,0.04},{0.3,0.2,-0.05},{-0.25,0.3,0.05}}) {
            int SW = 1080, SH = 2400;
            int bs = (int) (SW * frac), bx = (SW - bs) / 2, by = 700;
            BufferedImage screen = new BufferedImage(SW, SH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = screen.createGraphics();
            g.setColor(new Color(0x302E2B)); g.fillRect(0, 0, SW, SH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(board, bx, by, bs, bs, null);
            g.dispose();
            // capture: the phone's MediaProjection scales the screen down to capW wide
            int cw = capW, ch = (int) ((long) capW * SH / SW) & ~1;
            BufferedImage cap = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = cap.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(screen, 0, 0, cw, ch, null);
            g2.dispose();
            int[] px = cap.getRGB(0, 0, cw, ch, null, 0, cw);
            for (int i = 0; i < px.length; i++) px[i] &= 0xffffff;
            BoardReader r = new BoardReader();
            double sq = bs / 8.0, ox = err[0] * sq, oy = err[1] * sq, sz = bs * (1 + err[2]);
            r.setRect((bx + ox) / SW, (by + oy) / SH, (bx + ox + sz) / SW, (by + oy + sz) / SH);
            long t0 = System.currentTimeMillis(); boolean ok = r.calibrate(px, cw, ch); long ms = System.currentTimeMillis() - t0;
            int[] cnt = r.debugCounts(px, cw, ch);
            java.util.Arrays.sort(cnt);
            System.out.printf("board %3.0f%% (%4.1f px/sq) off x%.2f y%.2f size%+.2f: ok=%b thr=%d  empty max=%d piece min=%d  refined err x%.3f y%.3f size%+.4f %dms %s%n",
                frac * 100, bs * (double) cw / SW / 8, err[0], err[1], err[2], ok, r.occThreshold, cnt[31], cnt[32], (r.left * SW - bx) / sq, (r.top * SH - by) / sq, (r.right - r.left) * SW / bs - 1, ms, r.lastError);
        }
    }
}
