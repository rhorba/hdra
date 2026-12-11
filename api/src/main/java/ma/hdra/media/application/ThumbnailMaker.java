package ma.hdra.media.application;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import net.coobird.thumbnailator.Thumbnails;
import org.springframework.stereotype.Component;

/**
 * Story 4.1: turns an uploaded image into a JPEG thumbnail, on bytes only. The source's size is read from its header
 * before anything is decoded, so a decompression bomb is refused for the price of a header read (per-format caps, see
 * {@link #MAX_PIXELS_PNG}). Within the cap the image is decoded with source subsampling, so for PNG and baseline JPEG
 * the raster held in memory is about twice the target whatever the source size. A JPEG's EXIF orientation is applied,
 * so the thumbnail and the reported size are what a viewer shows. Transparency is flattened onto white, and the JPEG is
 * written from pixels alone, so no source metadata (EXIF, text chunks) survives.
 */
@Component
public class ThumbnailMaker {

    /** Longest side of a thumbnail, in pixels. */
    static final int TARGET = 320;

    /**
     * Decompression-bomb caps per format (security doc), checked against the header before anything is decoded. PNG
     * decodes row by row, so subsampling bounds its heap. Progressive JPEG keeps its coefficient buffers in native memory
     * (outside -Xmx, about 120 MB at 40 MP), so JPEG gets a lower cap. TwelveMonkeys' lossless WebP decoder (VP8L)
     * allocates the full-size raster before subsampling, so all WebP gets the lowest one.
     */
    static final long MAX_PIXELS_PNG = 40_000_000L;

    static final long MAX_PIXELS_JPEG = 24_000_000L;
    static final long MAX_PIXELS_WEBP = 16_000_000L;

    static final float JPEG_QUALITY = 0.8f;

    /** ImageIO format names for the security doc's types: JPEG, PNG and (TwelveMonkeys) WebP, with their caps. */
    private static final Map<String, Long> CAPS = Map.of(
            "jpeg", MAX_PIXELS_JPEG,
            "jpg", MAX_PIXELS_JPEG,
            "png", MAX_PIXELS_PNG,
            "webp", MAX_PIXELS_WEBP);

    /** A thumbnail, and the source's real size from its header (which replaces the client's claim). */
    public record Thumbnail(byte[] jpeg, int width, int height) {

        @Override
        public boolean equals(Object other) {
            return other instanceof Thumbnail that
                    && width == that.width
                    && height == that.height
                    && Arrays.equals(jpeg, that.jpeg);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(width, height) + Arrays.hashCode(jpeg);
        }

        /** The image shown by length only. */
        @Override
        public String toString() {
            return "Thumbnail[" + width + "x" + height + ", jpeg=" + jpeg.length + " bytes]";
        }
    }

    /** The bytes are not an image this job will thumbnail. Permanent: retrying the same bytes cannot help. */
    public static final class UnusableImageException extends Exception {

        UnusableImageException(String reason) {
            super(reason, null, false, false);
        }
    }

    public ThumbnailMaker() {
        // A packaged app can initialise ImageIO before the plugin jars are on its class loader; rescan once.
        ImageIO.scanForPlugins();
    }

    public Thumbnail make(byte[] bytes) throws UnusableImageException {
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new UnusableImageException("unknown format");
            }
            var reader = readers.next();
            try {
                return make(reader, in, bytes);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            // Corrupt or truncated data surfaces from ImageIO as either; only the class is kept, never the message.
            throw new UnusableImageException("undecodable: " + e.getClass().getSimpleName());
        } catch (OutOfMemoryError | StackOverflowError e) {
            // Deliberately narrow: an image that still exhausts the heap or the stack inside a decoder despite the caps
            // is a property of these bytes, so it ends as FAILED. Let through, an Error would stop the Kafka container
            // with the offset uncommitted, and the record would take down every node in turn.
            throw new UnusableImageException("undecodable: " + e.getClass().getSimpleName());
        }
    }

    private static Thumbnail make(ImageReader reader, MemoryCacheImageInputStream in, byte[] bytes)
            throws IOException, UnusableImageException {
        var format = reader.getFormatName().toLowerCase(Locale.ROOT);
        if (!CAPS.containsKey(format)) {
            throw new UnusableImageException("format not allowed");
        }
        reader.setInput(in, true, true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (!withinPixelCap(format, width, height)) {
            throw new UnusableImageException("too many pixels");
        }
        var param = reader.getDefaultReadParam();
        int step = subsampling(width, height);
        param.setSourceSubsampling(step, step, 0, 0);
        var decoded = reader.read(0, param);
        // Phone JPEGs are often stored sideways with an EXIF Orientation; the thumbnail and the reported size follow
        // what a viewer shows. Only that one tag is read (ignoreMetadata above stays on).
        int orientation = format.startsWith("jp") ? ExifOrientation.of(bytes) : ExifOrientation.NORMAL;
        var upright = ExifOrientation.apply(onWhite(decoded), orientation);
        return ExifOrientation.swapsSides(orientation)
                ? new Thumbnail(jpeg(resize(upright)), height, width)
                : new Thumbnail(jpeg(resize(upright)), width, height);
    }

    /** The cap for an allowed format ({@code jpeg}, {@code jpg}, {@code png}, {@code webp}). */
    static boolean withinPixelCap(String format, int width, int height) {
        return width >= 1 && height >= 1 && (long) width * height <= CAPS.get(format);
    }

    /** Every n-th pixel, so the decoded longest side stays at or above twice {@link #TARGET}. */
    static int subsampling(int width, int height) {
        return Math.max(1, Math.max(width, height) / (2 * TARGET));
    }

    /** Opaque RGB with any transparent pixels drawn over white, so they do not turn black in the JPEG. */
    private static BufferedImage onWhite(BufferedImage source) {
        var rgb = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        var g = rgb.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }
        return rgb;
    }

    /** Fits within {@link #TARGET} x {@link #TARGET} keeping the aspect ratio; never enlarges. */
    private static BufferedImage resize(BufferedImage image) throws IOException {
        if (Math.max(image.getWidth(), image.getHeight()) <= TARGET) {
            return image;
        }
        return Thumbnails.of(image).size(TARGET, TARGET).keepAspectRatio(true).asBufferedImage();
    }

    /** Written through an in-memory stream: ImageIO's default cache would spill to temp files. */
    private static byte[] jpeg(BufferedImage image) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var out = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(stream);
            var param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
