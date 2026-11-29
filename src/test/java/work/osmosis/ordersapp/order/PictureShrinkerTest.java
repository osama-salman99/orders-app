package work.osmosis.ordersapp.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pictures are kept at the size the page shows them, and a stored large one is swapped for its small copy. */
class PictureShrinkerTest {

    @TempDir
    Path dir;

    @Test
    void aLargePngComesBackAsASmallJpegOnWhite() throws IOException {
        byte[] png = png(600, 469, true);
        assertThat(png.length).isGreaterThan(100 * 1024);

        byte[] small = PictureShrinker.smaller(png).orElseThrow();

        BufferedImage read = ImageIO.read(new ByteArrayInputStream(small));
        assertThat(read.getWidth()).isEqualTo(PictureShrinker.SIDE);
        assertThat(read.getHeight()).isEqualTo(250);
        assertThat(small.length).isLessThan(png.length / 4);
        assertThat(small[0] & 0xff).isEqualTo(0xff);
        assertThat(small[1] & 0xff).isEqualTo(0xd8);
        // The see-through corner is white, the way the page frames it, not black.
        int corner = read.getRGB(0, 0);
        assertThat((corner >> 16) & 0xff).isGreaterThan(240);
        assertThat(corner & 0xff).isGreaterThan(240);
    }

    @Test
    void aWebpPhotographIsReadAndShrunk() throws IOException {
        byte[] webp;
        try (InputStream in = getClass().getResourceAsStream("/pictures/product.webp")) {
            webp = in.readAllBytes();
        }

        byte[] small = PictureShrinker.smaller(webp).orElseThrow();

        BufferedImage read = ImageIO.read(new ByteArrayInputStream(small));
        assertThat(read.getWidth()).isEqualTo(PictureShrinker.SIDE);
        assertThat(read.getHeight()).isEqualTo(PictureShrinker.SIDE);
        assertThat(small.length).isLessThan(webp.length);
    }

    @Test
    void aSmallPictureAndOneJavaCannotReadAreLeftAlone() throws IOException {
        assertThat(PictureShrinker.smaller(png(120, 120, false))).isEmpty();
        byte[] notAPicture = new byte[200 * 1024];
        new Random(3).nextBytes(notAPicture);
        assertThat(PictureShrinker.smaller(notAPicture)).isEmpty();
    }

    @Test
    void aShrunkPictureIsNotShrunkAgain() throws IOException {
        byte[] small = PictureShrinker.smaller(png(600, 469, true)).orElseThrow();
        assertThat(PictureShrinker.smaller(small)).isEmpty();
    }

    @Test
    void aStoredLargePictureIsSwappedForItsSmallCopy() throws Exception {
        ProductImages images = new ProductImages(dir.toString());
        String url = "https://shop.example/p/1.png";
        assertThat(images.cached(url)).isEmpty();
        // Stored the old way: the shop's PNG under the name the URL hashes to.
        Path big = dir.resolve(hashedName(url) + ".png");
        Files.write(big, png(600, 469, true));
        Path left = dir.resolve("small.png");
        Files.write(left, png(120, 120, false));

        assertThat(images.shrinkStored(() -> false)).isEqualTo(1);

        Optional<ProductImages.Stored> stored = images.cached(url);
        assertThat(stored).isPresent();
        assertThat(stored.get().contentType()).isEqualTo("image/jpeg");
        assertThat(Files.exists(big)).isFalse();
        assertThat(Files.exists(left)).isTrue();
        assertThat(images.shrinkStored(() -> false)).isZero();
    }

    /** The file name ProductImages gives a URL: the first 16 bytes of its SHA-256, in hex. */
    private static String hashedName(String url) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(hash, 0, 16);
    }

    /** A picture with fine detail, so it does not compress to nothing; see-through corners when asked. */
    private static byte[] png(int width, int height, boolean clearCorners) throws IOException {
        BufferedImage picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Random random = new Random(width * 31L + height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean corner = clearCorners && (x < width / 8 || x > width * 7 / 8) && (y < height / 8 || y > height * 7 / 8);
                int alpha = corner ? 0 : 255;
                picture.setRGB(x, y, alpha << 24 | (x * 255 / width) << 16 | random.nextInt(256) << 8 | (y * 255 / height));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(picture, "png", out);
        return out.toByteArray();
    }
}
