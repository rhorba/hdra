package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** Story 4.1: the image work behind thumbnails, on bytes only (no store, no Kafka). */
class ThumbnailMakerTest {

    final ThumbnailMaker maker = new ThumbnailMaker();

    @Test
    void thumbnailsCompareByImageContentAndPrintOnlyTheirSize() {
        var a = new ThumbnailMaker.Thumbnail(new byte[] {1, 2, 3}, 4, 5);
        var same = new ThumbnailMaker.Thumbnail(new byte[] {1, 2, 3}, 4, 5);

        assertThat(a).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(a).isNotEqualTo(new ThumbnailMaker.Thumbnail(new byte[] {9}, 4, 5));
        assertThat(a).isNotEqualTo(new ThumbnailMaker.Thumbnail(new byte[] {1, 2, 3}, 5, 5));
        assertThat(a).isNotEqualTo(new ThumbnailMaker.Thumbnail(new byte[] {1, 2, 3}, 4, 6));
        assertThat(a).isNotEqualTo("Thumbnail");
        assertThat(a).hasToString("Thumbnail[4x5, jpeg=3 bytes]");
    }

    @Test
    void aLargeJpegBecomesAJpegWithin320PxKeepingAspectAndReportsTheRealSize() throws Exception {
        var thumb = maker.make(encode(opaque(2000, 1000, Color.BLUE), "jpg"));

        assertThat(thumb.width()).isEqualTo(2000);
        assertThat(thumb.height()).isEqualTo(1000);
        var image = decodeJpeg(thumb.jpeg());
        assertThat(image.getWidth()).isEqualTo(320);
        assertThat(image.getHeight()).isEqualTo(160);
    }

    @Test
    void aTallPngFitsOnItsLongestSide() throws Exception {
        var thumb = maker.make(encode(opaque(300, 900, Color.GREEN), "png"));

        var image = decodeJpeg(thumb.jpeg());
        assertThat(image.getHeight()).isEqualTo(320);
        assertThat(image.getWidth()).isBetween(106, 107);
        assertThat(thumb.width()).isEqualTo(300);
        assertThat(thumb.height()).isEqualTo(900);
    }

    @Test
    void aSmallImageIsNotEnlarged() throws Exception {
        var thumb = maker.make(encode(opaque(40, 20, Color.RED), "png"));

        var image = decodeJpeg(thumb.jpeg());
        assertThat(image.getWidth()).isEqualTo(40);
        assertThat(image.getHeight()).isEqualTo(20);
    }

    @Test
    void transparencyInAPngIsFlattenedOntoWhiteNotBlack() throws Exception {
        var source = new BufferedImage(600, 600, BufferedImage.TYPE_INT_ARGB); // fully transparent
        var g = source.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(200, 200, 200, 200);
        g.dispose();

        var image = decodeJpeg(maker.make(encode(source, "png")).jpeg());

        assertNearlyWhite(image.getRGB(0, 0));
        assertNearlyWhite(image.getRGB(image.getWidth() - 1, image.getHeight() - 1));
    }

    @Test
    void aWebpWithAlphaIsReadAndFlattenedOntoWhite() throws Exception {
        byte[] webp;
        try (var in = ThumbnailMakerTest.class.getResourceAsStream("/media/transparent.webp")) {
            webp = in.readAllBytes();
        }

        var thumb = maker.make(webp);

        assertThat(thumb.width()).isEqualTo(800);
        assertThat(thumb.height()).isEqualTo(400);
        var image = decodeJpeg(thumb.jpeg());
        assertThat(image.getWidth()).isEqualTo(320);
        assertThat(image.getHeight()).isEqualTo(160);
        assertNearlyWhite(image.getRGB(0, 0));
    }

    @Test
    void theThumbnailCarriesNoSourceMetadata() throws Exception {
        var withText = withTextChunk(encode(opaque(400, 400, Color.GRAY), "png"), "Comment", "secret-location");

        var jpeg = maker.make(withText).jpeg();

        assertThat(new String(jpeg, java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("secret-location");
    }

    @Test
    void garbageIsUnusable() {
        var garbage = new byte[2048];
        Arrays.fill(garbage, (byte) 7);

        assertThatThrownBy(() -> maker.make(garbage)).isInstanceOf(ThumbnailMaker.UnusableImageException.class);
    }

    @Test
    void anImageFormatOtherThanJpegPngOrWebpIsUnusable() throws Exception {
        var gif = encode(opaque(10, 10, Color.RED), "gif");

        assertThatThrownBy(() -> maker.make(gif))
                .isInstanceOf(ThumbnailMaker.UnusableImageException.class)
                .hasMessageContaining("format");
    }

    @Test
    void aTruncatedPngIsUnusable() throws Exception {
        var png = encode(opaque(500, 500, Color.RED), "png");

        assertThatThrownBy(() -> maker.make(Arrays.copyOf(png, png.length / 3)))
                .isInstanceOf(ThumbnailMaker.UnusableImageException.class);
    }

    @Test
    void aHeaderClaimingMoreThan40MegapixelsIsUnusableBeforeAnyDecode() throws Exception {
        // A valid PNG header that claims 8000 x 5001 = 40,008,000 px, with only a tiny image body behind it.
        var png = withSize(encode(opaque(8, 8, Color.RED), "png"), 8000, 5001);

        assertThatThrownBy(() -> maker.make(png))
                .isInstanceOf(ThumbnailMaker.UnusableImageException.class)
                .hasMessageContaining("pixels");
    }

    @Test
    void eachFormatHasItsOwnCapInclusive() {
        assertThat(ThumbnailMaker.withinPixelCap("png", 8000, 5000)).isTrue();
        assertThat(ThumbnailMaker.withinPixelCap("png", 8000, 5001)).isFalse();
        assertThat(ThumbnailMaker.withinPixelCap("png", 65_535, 65_535)).isFalse();
        assertThat(ThumbnailMaker.withinPixelCap("jpeg", 6000, 4000)).isTrue();
        assertThat(ThumbnailMaker.withinPixelCap("jpeg", 6000, 4001)).isFalse();
        assertThat(ThumbnailMaker.withinPixelCap("jpg", 6000, 4001)).isFalse();
        assertThat(ThumbnailMaker.withinPixelCap("webp", 4000, 4000)).isTrue();
        assertThat(ThumbnailMaker.withinPixelCap("webp", 4001, 4000)).isFalse();
        assertThat(ThumbnailMaker.withinPixelCap("png", 0, 10)).isFalse();
    }

    @Test
    void aWebpHeaderJustOver16MegapixelsIsUnusableBeforeAnyDecode() throws Exception {
        byte[] webp;
        try (var in = ThumbnailMakerTest.class.getResourceAsStream("/media/transparent.webp")) {
            webp = in.readAllBytes();
        }
        // VP8X canvas size: width-1 and height-1 as 24-bit little-endian at bytes 24 and 27 (RIFF has no checksum).
        var forged = webp.clone();
        put24(forged, 24, 4001 - 1);
        put24(forged, 27, 4000 - 1);

        assertThatThrownBy(() -> maker.make(forged))
                .isInstanceOf(ThumbnailMaker.UnusableImageException.class)
                .hasMessageContaining("pixels");
    }

    @Test
    void aJpegHeaderOver24MegapixelsIsUnusableBeforeAnyDecode() throws Exception {
        var jpeg = encode(opaque(16, 16, Color.RED), "jpg");
        int sof = indexOf(jpeg, (byte) 0xFF, (byte) 0xC0);
        var buffer = ByteBuffer.wrap(jpeg);
        buffer.putShort(sof + 5, (short) 4001); // height
        buffer.putShort(sof + 7, (short) 6000); // width: 24,006,000 px

        assertThatThrownBy(() -> maker.make(jpeg))
                .isInstanceOf(ThumbnailMaker.UnusableImageException.class)
                .hasMessageContaining("pixels");
    }

    @Test
    void aJpegTaggedOrientation6BecomesAPortraitThumbnailAndReportsTheDisplayedSize() throws Exception {
        var jpeg = withApp1(encode(halves(400, 200), "jpg"), exif(6, false));

        var thumb = maker.make(jpeg);

        assertThat(thumb.width()).isEqualTo(200);
        assertThat(thumb.height()).isEqualTo(400);
        var image = decodeJpeg(thumb.jpeg());
        assertThat(image.getWidth()).isEqualTo(160);
        assertThat(image.getHeight()).isEqualTo(320);
        // Turned clockwise: the stored left half (red) is now on top, the right half (blue) at the bottom.
        assertThat(new Color(image.getRGB(80, 20)).getRed()).isGreaterThan(200);
        assertThat(new Color(image.getRGB(80, 300)).getBlue()).isGreaterThan(200);
    }

    @Test
    void aJpegTaggedOrientation1OrUntaggedIsUnchanged() throws Exception {
        for (var jpeg :
                List.of(withApp1(encode(halves(400, 200), "jpg"), exif(1, true)), encode(halves(400, 200), "jpg"))) {
            var thumb = maker.make(jpeg);

            assertThat(thumb.width()).isEqualTo(400);
            assertThat(thumb.height()).isEqualTo(200);
            var image = decodeJpeg(thumb.jpeg());
            assertThat(image.getWidth()).isEqualTo(320);
            assertThat(new Color(image.getRGB(20, 80)).getRed()).isGreaterThan(200);
        }
    }

    @Test
    void garbageExifReadsAsOrientation1AndNeverFailsTheImage() throws Exception {
        var junk = new byte[40];
        Arrays.fill(junk, (byte) 0x5A);
        var app1 = ByteBuffer.allocate(6 + junk.length)
                .put("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1))
                .put(junk);

        var thumb = maker.make(withApp1(encode(halves(400, 200), "jpg"), app1.array()));

        assertThat(thumb.width()).isEqualTo(400);
        assertThat(thumb.height()).isEqualTo(200);
    }

    @Test
    void subsamplingKeepsTheDecodedRasterNearTwiceTheTarget() {
        assertThat(ThumbnailMaker.subsampling(8000, 5000)).isEqualTo(12);
        assertThat(ThumbnailMaker.subsampling(640, 480)).isEqualTo(1);
        assertThat(ThumbnailMaker.subsampling(100, 100)).isEqualTo(1);
        assertThat(ThumbnailMaker.subsampling(1280, 300)).isEqualTo(2);
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    /** Left half red, right half blue. */
    private static BufferedImage halves(int w, int h) {
        var image = opaque(w, h, Color.BLUE);
        var g = image.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, w / 2, h);
        g.dispose();
        return image;
    }

    /** An Exif APP1 payload whose IFD0 holds only Orientation. */
    static byte[] exif(int orientation, boolean littleEndian) {
        var tiff = ByteBuffer.allocate(6 + 8 + 2 + 12 + 4)
                .order(littleEndian ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN);
        tiff.put("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1));
        tiff.put(littleEndian ? (byte) 'I' : (byte) 'M').put(littleEndian ? (byte) 'I' : (byte) 'M');
        tiff.putShort((short) 42).putInt(8); // IFD0 right after the header
        tiff.putShort((short) 1); // one entry
        tiff.putShort((short) 0x0112)
                .putShort((short) 3)
                .putInt(1)
                .putShort((short) orientation)
                .putShort((short) 0);
        tiff.putInt(0); // no next IFD
        return tiff.array();
    }

    /** Inserts an APP1 segment after the JFIF APP0 segment the JDK writer puts first. */
    static byte[] withApp1(byte[] jpeg, byte[] payload) {
        int app0End = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, app0End);
        out.write(0xFF);
        out.write(0xE1);
        int length = payload.length + 2;
        out.write(length >> 8);
        out.write(length & 0xFF);
        out.writeBytes(payload);
        out.write(jpeg, app0End, jpeg.length - app0End);
        return out.toByteArray();
    }

    private static void put24(byte[] b, int at, int value) {
        b[at] = (byte) value;
        b[at + 1] = (byte) (value >> 8);
        b[at + 2] = (byte) (value >> 16);
    }

    private static int indexOf(byte[] b, byte first, byte second) {
        for (int i = 0; i + 1 < b.length; i++) {
            if (b[i] == first && b[i + 1] == second) {
                return i;
            }
        }
        throw new AssertionError("marker not found");
    }

    private static BufferedImage opaque(int w, int h, Color color) {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return image;
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        var out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, format, out)).isTrue();
        return out.toByteArray();
    }

    private static BufferedImage decodeJpeg(byte[] jpeg) throws IOException {
        assertThat(jpeg).startsWith((byte) 0xFF, (byte) 0xD8); // JPEG SOI
        return ImageIO.read(new ByteArrayInputStream(jpeg));
    }

    private static void assertNearlyWhite(int rgb) {
        var c = new Color(rgb);
        assertThat(c.getRed()).isGreaterThan(240);
        assertThat(c.getGreen()).isGreaterThan(240);
        assertThat(c.getBlue()).isGreaterThan(240);
    }

    /** Rewrites the IHDR width and height (bytes 16..23) and its CRC. */
    private static byte[] withSize(byte[] png, int w, int h) {
        var copy = png.clone();
        var buffer = ByteBuffer.wrap(copy);
        buffer.putInt(16, w);
        buffer.putInt(20, h);
        var crc = new CRC32();
        crc.update(copy, 12, 17); // "IHDR" + 13 data bytes
        buffer.putInt(29, (int) crc.getValue());
        return copy;
    }

    /** Inserts a tEXt chunk right after IHDR (8-byte signature + 25-byte IHDR chunk). */
    private static byte[] withTextChunk(byte[] png, String keyword, String text) {
        var data = (keyword + "\0" + text).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        var chunk = ByteBuffer.allocate(12 + data.length);
        chunk.putInt(data.length);
        chunk.put("tEXt".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        chunk.put(data);
        var crc = new CRC32();
        crc.update(chunk.array(), 4, 4 + data.length);
        chunk.putInt((int) crc.getValue());
        var out = new ByteArrayOutputStream();
        out.write(png, 0, 33);
        out.writeBytes(chunk.array());
        out.write(png, 33, png.length - 33);
        return out.toByteArray();
    }
}
