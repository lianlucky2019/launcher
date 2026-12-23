import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Generates standard mipmap launcher icons (square and round) for API 24-25 fallback. */
public class IconGen {

    private static final String[] DENSITIES = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
    private static final int[] SIZES = {48, 72, 96, 144, 192};

    public static void main(String[] args) throws Exception {
        File resRoot = new File(args[0]);
        for (int i = 0; i < DENSITIES.length; i++) {
            File dir = new File(resRoot, "mipmap-" + DENSITIES[i]);
            dir.mkdirs();
            renderIcon(new File(dir, "ic_launcher.png"), SIZES[i], false);
            renderIcon(new File(dir, "ic_launcher_round.png"), SIZES[i], true);
        }
    }

    private static void renderIcon(File out, int size, boolean round) throws Exception {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        float pad = size * 0.06f;
        float bs = size - 2 * pad;

        Shape bgShape = round
                ? new Ellipse2D.Float(pad, pad, bs, bs)
                : new RoundRectangle2D.Float(pad, pad, bs, bs, bs * 0.24f, bs * 0.24f);
        g.setColor(new Color(0, 0, 0, 48));
        g.fill(AffineTransform.getTranslateInstance(0, size * 0.02f).createTransformedShape(bgShape));

        GradientPaint gp = new GradientPaint(
                0, pad, new Color(0x43, 0xE2, 0x8D),
                0, size - pad, new Color(0x2E, 0xC4, 0x72));
        g.setPaint(gp);
        g.fill(bgShape);

        Path2D.Float house = new Path2D.Float();
        house.moveTo(10, 20);
        house.lineTo(10, 14);
        house.lineTo(14, 14);
        house.lineTo(14, 20);
        house.lineTo(19, 20);
        house.lineTo(19, 12);
        house.lineTo(22, 12);
        house.lineTo(12, 3);
        house.lineTo(2, 12);
        house.lineTo(5, 12);
        house.lineTo(5, 20);
        house.closePath();

        float scale = size * 0.026f;
        float tx = size * 0.5f - 12f * scale;
        float ty = size * 0.5f - 11.5f * scale;

        AffineTransform shadowAt = AffineTransform.getTranslateInstance(tx, ty + size * 0.015f);
        shadowAt.scale(scale, scale);
        g.setColor(new Color(0, 0, 0, 40));
        g.fill(shadowAt.createTransformedShape(house));

        AffineTransform at = AffineTransform.getTranslateInstance(tx, ty);
        at.scale(scale, scale);
        g.setColor(Color.WHITE);
        g.fill(at.createTransformedShape(house));

        g.dispose();
        ImageIO.write(img, "PNG", out);
    }
}
