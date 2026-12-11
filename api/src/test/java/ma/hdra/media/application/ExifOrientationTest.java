package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** Story 4.1: the EXIF Orientation of a JPEG, read defensively, and the eight ways to turn an image upright. */
class ExifOrientationTest {

    @Test
    void readsTheTagInEitherByteOrder() throws Exception {
        var jpeg = jpeg();
        for (int orientation = 1; orientation <= 8; orientation++) {
            assertThat(ExifOrientation.of(
                            ThumbnailMakerTest.withApp1(jpeg, ThumbnailMakerTest.exif(orientation, true))))
                    .isEqualTo(orientation);
            assertThat(ExifOrientation.of(
                            ThumbnailMakerTest.withApp1(jpeg, ThumbnailMakerTest.exif(orientation, false))))
                    .isEqualTo(orientation);
        }
    }

    @Test
    void anythingMalformedOrMissingIsNormal() throws Exception {
        var jpeg = jpeg();
        var good = ThumbnailMakerTest.exif(6, false);

        assertThat(ExifOrientation.of(jpeg)).isEqualTo(1); // no APP1
        assertThat(ExifOrientation.of(new byte[0])).isEqualTo(1);
        assertThat(ExifOrientation.of(new byte[] {1, 2, 3, 4, 5})).isEqualTo(1); // not a JPEG
        assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, ThumbnailMakerTest.exif(9, false))))
                .isEqualTo(1); // out of range
        // Truncated anywhere inside the TIFF structure.
        for (int cut = 6; cut < 6 + 8 + 2 + 12; cut++) { // up to the end of the one entry
            assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, Arrays.copyOf(good, cut))))
                    .as("cut at %d", cut)
                    .isEqualTo(1);
        }
        var wrongType = good.clone();
        wrongType[6 + 8 + 2 + 3] = 4; // LONG instead of SHORT
        assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, wrongType)))
                .isEqualTo(1);
        var wrongMagic = good.clone();
        wrongMagic[6 + 3] = 41;
        assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, wrongMagic)))
                .isEqualTo(1);
        var wrongOrder = good.clone();
        wrongOrder[6] = 'X';
        assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, wrongOrder)))
                .isEqualTo(1);
        var hugeOffset = good.clone();
        hugeOffset[6 + 4] = 0x7F;
        assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, hugeOffset)))
                .isEqualTo(1);
        var otherTag = good.clone();
        otherTag[6 + 8 + 2 + 1] = 0x13; // 0x0113, not Orientation
        assertThat(ExifOrientation.of(ThumbnailMakerTest.withApp1(jpeg, otherTag)))
                .isEqualTo(1);
        var cutFile = ThumbnailMakerTest.withApp1(jpeg, good);
        assertThat(ExifOrientation.of(Arrays.copyOf(cutFile, cutFile.length - jpeg.length + 30)))
                .isEqualTo(6); // the segment itself is whole
        assertThat(ExifOrientation.of(Arrays.copyOf(cutFile, 30))).isEqualTo(1); // APP1 runs past the end
    }

    @Test
    void eachOrientationTurnsTheImageUpright() {
        // Stored 3 x 2:   a b c
        //                 d e f
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        int[] stored = {1, 2, 3, 4, 5, 6};
        image.setRGB(0, 0, 3, 2, stored, 0, 3);

        assertThat(pixels(ExifOrientation.apply(image, 1))).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(pixels(ExifOrientation.apply(image, 2))).containsExactly(3, 2, 1, 6, 5, 4);
        assertThat(pixels(ExifOrientation.apply(image, 3))).containsExactly(6, 5, 4, 3, 2, 1);
        assertThat(pixels(ExifOrientation.apply(image, 4))).containsExactly(4, 5, 6, 1, 2, 3);
        assertThat(pixels(ExifOrientation.apply(image, 5))).containsExactly(1, 4, 2, 5, 3, 6);
        assertThat(pixels(ExifOrientation.apply(image, 6))).containsExactly(4, 1, 5, 2, 6, 3);
        assertThat(pixels(ExifOrientation.apply(image, 7))).containsExactly(6, 3, 5, 2, 4, 1);
        assertThat(pixels(ExifOrientation.apply(image, 8))).containsExactly(3, 6, 2, 5, 1, 4);
        assertThat(ExifOrientation.apply(image, 6).getWidth()).isEqualTo(2);
        assertThat(ExifOrientation.apply(image, 9)).isSameAs(image);
    }

    @Test
    void onlyQuarterTurnsSwapSides() {
        assertThat(ExifOrientation.swapsSides(4)).isFalse();
        assertThat(ExifOrientation.swapsSides(5)).isTrue();
        assertThat(ExifOrientation.swapsSides(8)).isTrue();
        assertThat(ExifOrientation.swapsSides(9)).isFalse();
    }

    private static int[] pixels(BufferedImage image) {
        var rgb = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        return Arrays.stream(rgb).map(p -> p & 0xFFFFFF).toArray();
    }

    private static byte[] jpeg() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", out);
        return out.toByteArray();
    }
}
