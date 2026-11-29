package work.osmosis.ordersapp.order;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Optional;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

/**
 * Turns a shop's product photograph into the small picture the page actually shows.
 *
 * <p>The page draws a picture at 56 points in a row and 96 on the order's own page, and the phone has three pixels
 * to a point, so nothing past 320 pixels a side is ever seen. Shops send far more: a 600-pixel PNG of 380 KB, WebP
 * photographs of 1400 pixels. Each one cost the first opening its download and the phone its decoding, for a
 * thumbnail. So a picture bigger than that is scaled down and stored as a JPEG.
 *
 * <p>JPEG has no see-through parts, so the picture is laid on white first. That changes nothing on screen: the page
 * frames every picture on white, in light and dark alike. A picture that is already small, one Java cannot read
 * (AVIF), and one that would come out no smaller is left exactly as the shop sent it.
 */
final class PictureShrinker {

    /** The longest side kept: 96 points at three pixels a point, with a little to spare. */
    static final int SIDE = 320;

    /** Under this a picture is not worth touching, whatever its size in pixels. */
    static final int SMALL_ENOUGH = 40 * 1024;

    /**
     * A picture already within SIDE is redone only above this: an uncompressed PNG, say. A picture this class wrote
     * never comes near it, so a stored one is never squeezed again and again.
     */
    private static final int HEAVY = 100 * 1024;

    /** A picture claiming more pixels than this is not a product photograph; it is not decoded at all. */
    private static final long MOST_PIXELS = 30_000_000L;

    private static final float QUALITY = 0.86f;

    private PictureShrinker() {}

    /** The picture as a small JPEG, or empty when it is best left as it is. */
    static Optional<byte[]> smaller(byte[] original) {
        if (original.length <= SMALL_ENOUGH) {
            return Optional.empty();
        }
        try {
            BufferedImage picture = read(original);
            if (picture == null
                    || Math.max(picture.getWidth(), picture.getHeight()) <= SIDE && original.length <= HEAVY) {
                return Optional.empty();
            }
            byte[] small = jpeg(fit(picture));
            return small.length < original.length ? Optional.of(small) : Optional.empty();
        } catch (IOException | RuntimeException e) {
            // A picture that cannot be read or written is served as it came; it only stays large.
            return Optional.empty();
        }
    }

    private static BufferedImage read(byte[] bytes) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MOST_PIXELS) {
                    return null;
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * The picture within SIDE x SIDE on white. A big step down is taken in halves, each a smooth blend, since one
     * jump from 1400 pixels to 320 skips most of the pixels and leaves the edges ragged.
     */
    private static BufferedImage fit(BufferedImage picture) {
        int width = picture.getWidth();
        int height = picture.getHeight();
        double scale = Math.min(1.0, (double) SIDE / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        BufferedImage current = onWhite(picture, width, height);
        while (width / 2 >= targetWidth && height / 2 >= targetHeight) {
            width /= 2;
            height /= 2;
            current = scaled(current, width, height);
        }
        return width == targetWidth && height == targetHeight ? current : scaled(current, targetWidth, targetHeight);
    }

    private static BufferedImage onWhite(BufferedImage picture, int width, int height) {
        BufferedImage flat = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = flat.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.drawImage(picture, 0, 0, null);
        } finally {
            g.dispose();
        }
        return flat;
    }

    private static BufferedImage scaled(BufferedImage picture, int width, int height) {
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(picture, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] jpeg(BufferedImage picture) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(QUALITY);
            writer.write(null, new IIOImage(picture, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }
}
