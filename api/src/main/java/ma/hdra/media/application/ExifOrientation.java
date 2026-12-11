package ma.hdra.media.application;

import java.awt.image.BufferedImage;

/**
 * Story 4.1: the EXIF Orientation tag (0x0112) of a JPEG, and how to undo it. Phones store photos sideways and tag how
 * to turn them; ignoring the tag gives sideways thumbnails and swapped sizes. A small parser over the bytes already in
 * memory: it walks the JPEG markers up to the first scan, looks only at an {@code Exif} APP1 segment's first IFD, and
 * checks every offset against the segment's end. Anything malformed or missing means {@link #NORMAL}; the image never
 * fails because of its EXIF.
 */
final class ExifOrientation {

    static final int NORMAL = 1;

    private static final int ORIENTATION_TAG = 0x0112;
    private static final int TYPE_SHORT = 3;

    private ExifOrientation() {}

    /** The orientation (1–8) a JPEG declares, or {@link #NORMAL}. */
    static int of(byte[] jpeg) {
        try {
            return scan(jpeg);
        } catch (RuntimeException e) {
            return NORMAL;
        }
    }

    /** Orientations 5–8 turn the image a quarter, so its displayed width is the stored height. */
    static boolean swapsSides(int orientation) {
        return orientation >= 5 && orientation <= 8;
    }

    /** The image as a viewer shows it for {@code orientation}; {@code image} itself for 1 or anything unknown. */
    static BufferedImage apply(BufferedImage image, int orientation) {
        if (orientation < 2 || orientation > 8) {
            return image;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        boolean swap = swapsSides(orientation);
        int outW = swap ? h : w;
        int outH = swap ? w : h;
        var src = image.getRGB(0, 0, w, h, null, 0, w);
        var dst = new int[src.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int dx;
                int dy;
                switch (orientation) {
                    case 2 -> { // mirrored horizontally
                        dx = w - 1 - x;
                        dy = y;
                    }
                    case 3 -> { // rotated 180
                        dx = w - 1 - x;
                        dy = h - 1 - y;
                    }
                    case 4 -> { // mirrored vertically
                        dx = x;
                        dy = h - 1 - y;
                    }
                    case 5 -> { // transposed
                        dx = y;
                        dy = x;
                    }
                    case 6 -> { // needs 90 clockwise
                        dx = h - 1 - y;
                        dy = x;
                    }
                    case 7 -> { // transversed
                        dx = h - 1 - y;
                        dy = w - 1 - x;
                    }
                    default -> { // 8: needs 90 counter-clockwise
                        dx = y;
                        dy = w - 1 - x;
                    }
                }
                dst[dy * outW + dx] = src[y * w + x];
            }
        }
        var out = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
        out.setRGB(0, 0, outW, outH, dst, 0, outW);
        return out;
    }

    private static int scan(byte[] b) {
        if (b.length < 4 || u8(b, 0) != 0xFF || u8(b, 1) != 0xD8) {
            return NORMAL;
        }
        int pos = 2;
        while (pos + 4 <= b.length) {
            if (u8(b, pos) != 0xFF) {
                return NORMAL;
            }
            int marker = u8(b, pos + 1);
            if (marker == 0xFF) { // fill byte
                pos++;
                continue;
            }
            if (marker == 0xDA || marker == 0xD9) { // start of scan or end of image: no metadata after this
                return NORMAL;
            }
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { // markers without a length
                pos += 2;
                continue;
            }
            int length = u16(b, pos + 2, false);
            int end = pos + 2 + length;
            if (length < 2 || end > b.length) {
                return NORMAL;
            }
            int start = pos + 4;
            if (marker == 0xE1 && isExif(b, start, end)) {
                return orientation(b, start + 6, end);
            }
            pos = end;
        }
        return NORMAL;
    }

    private static boolean isExif(byte[] b, int start, int end) {
        return end - start >= 6
                && b[start] == 'E'
                && b[start + 1] == 'x'
                && b[start + 2] == 'i'
                && b[start + 3] == 'f'
                && b[start + 4] == 0
                && b[start + 5] == 0;
    }

    /** Reads IFD0 of the TIFF structure at {@code tiff}; every read stays before {@code end}. */
    private static int orientation(byte[] b, int tiff, int end) {
        if (tiff + 8 > end) {
            return NORMAL;
        }
        boolean little;
        if (b[tiff] == 'I' && b[tiff + 1] == 'I') {
            little = true;
        } else if (b[tiff] == 'M' && b[tiff + 1] == 'M') {
            little = false;
        } else {
            return NORMAL;
        }
        if (u16(b, tiff + 2, little) != 42) {
            return NORMAL;
        }
        long offset = u32(b, tiff + 4, little);
        if (offset < 8 || offset > end - tiff - 2) {
            return NORMAL;
        }
        int ifd = tiff + (int) offset;
        int count = u16(b, ifd, little);
        for (int i = 0; i < count; i++) {
            int entry = ifd + 2 + 12 * i;
            if (entry + 12 > end) {
                return NORMAL;
            }
            if (u16(b, entry, little) == ORIENTATION_TAG) {
                if (u16(b, entry + 2, little) != TYPE_SHORT) {
                    return NORMAL;
                }
                int value = u16(b, entry + 8, little);
                return value >= 1 && value <= 8 ? value : NORMAL;
            }
        }
        return NORMAL;
    }

    private static int u8(byte[] b, int i) {
        return b[i] & 0xFF;
    }

    private static int u16(byte[] b, int i, boolean little) {
        return little ? u8(b, i) | u8(b, i + 1) << 8 : u8(b, i) << 8 | u8(b, i + 1);
    }

    private static long u32(byte[] b, int i, boolean little) {
        long value = little
                ? (long) u16(b, i, true) | (long) u16(b, i + 2, true) << 16
                : (long) u16(b, i, false) << 16 | u16(b, i + 2, false);
        return value & 0xFFFFFFFFL;
    }
}
