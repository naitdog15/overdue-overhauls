package com.temog.notminelegacy.overdueoverhauls.client;

/**
 * Shrinks any painting to a framed 16x16 item icon. Plain ARGB maths with no Minecraft imports.
 * <p>
 * The picture area grows with the painting: a painting covering {@code a = sqrt(w * h)} blocks gets a
 * mean side of {@code 8 + 2 * log2(a)} pixels, split by its real width to height ratio and capped at
 * {@value #MAX_WIDTH} x {@value #MAX_HEIGHT} so the frame, hook and shadow still fit. One-block paintings get
 * {@value #ONE_BLOCK_SIDE} pixels instead of 8, which is too few to read. A border drawn on the painting's own
 * texture is trimmed first, because the icon adds a frame of its own.
 */
public final class PaintingIconFormula {
    public static final int SIZE = 16;
    static final int MAX_WIDTH = 14;
    static final int MAX_HEIGHT = 12;

    static final int ONE_BLOCK_SIDE = 10;

    /** A border is an outer edge where this share of pixels is close to one colour... */
    private static final double BORDER_SHARE = 0.9D;
    /** ...within this distance per channel... */
    private static final int BORDER_TOLERANCE = 45;
    /** ...and which differs from the pixels just inside it by at least this much on average. */
    private static final double BORDER_CONTRAST = 25.0D;

    private static final double GAMMA = 2.2D;
    private static final double SHARPEN = 0.35D;
    private static final double[] EMPTY_CELL = {58, 42, 28};

    private static final int[] FRAME = {0xFF633C15, 0xFF78440F, 0xFF93724A, 0xFFB19F68};
    private static final int[] FRAME_TOP = {2, 2, 1, 3, 1, 1, 2, 1};
    private static final int[] FRAME_BOTTOM = {0, 0, 1, 2, 1, 2, 2, 3};
    private static final int SHADOW = 0xFF261C09;
    /** Hook pixels as x offset from the centre, y offset from the frame, colour. */
    private static final int[][] HOOK = {
            {-1, -3, 0xFF636363}, {0, -3, 0xFF353535},
            {-2, -2, 0xFF636363}, {-1, -2, 0xFF353535}, {0, -2, 0xFF262626}, {1, -2, 0xFF353535},
            {-3, -1, 0xFF353535}, {-2, -1, 0xFF353535}, {1, -1, 0xFF262626}, {2, -1, 0xFF353535}};

    private PaintingIconFormula() {}

    /** Picture size in icon pixels for a painting of the given proportions, in blocks. The width is always even. */
    public static int[] pictureSize(double blocksWide, double blocksHigh) {
        double side = Math.sqrt(blocksWide * blocksHigh);
        double mean = blocksWide <= 1.0D && blocksHigh <= 1.0D ? ONE_BLOCK_SIDE
                : 8.0D + 2.0D * Math.log(Math.max(side, 1.0D)) / Math.log(2.0D);
        double scale = Math.min(mean / side, Math.min(MAX_WIDTH / blocksWide, MAX_HEIGHT / blocksHigh));
        return new int[] {
                Math.max(4, 2 * (int) Math.rint(blocksWide * scale / 2.0D)),
                Math.max(3, (int) Math.rint(blocksHigh * scale))};
    }

    /**
     * @param argb       source pixels, row by row
     * @param width      source width
     * @param height     source height (one animation frame)
     * @param blocksWide painting width in blocks
     * @param blocksHigh painting height in blocks
     * @return {@value #SIZE} x {@value #SIZE} ARGB pixels, row by row
     */
    public static int[] compose(int[] argb, int width, int height, double blocksWide, double blocksHigh) {
        // One painting pixel, which is several texture pixels in high resolution packs
        int border = Math.max(1, (int) Math.rint(width / (blocksWide * 16.0D)));
        if (hasBorder(argb, width, height, border)) {
            int innerWidth = width - 2 * border;
            int innerHeight = height - 2 * border;
            int[] inner = new int[innerWidth * innerHeight];
            for (int y = 0; y < innerHeight; y++) {
                System.arraycopy(argb, (y + border) * width + border, inner, y * innerWidth, innerWidth);
            }
            argb = inner;
            width = innerWidth;
            height = innerHeight;
        }

        int[] picture = pictureSize(blocksWide, blocksHigh);
        int pw = picture[0];
        int ph = picture[1];
        int frameW = pw + 2;
        int frameH = ph + 2;
        int left = (SIZE - frameW) / 2;
        int hook = Math.min(3, SIZE - frameH - 1);
        int top = hook + (SIZE - frameH - 1 - hook) / 2;

        int[] out = new int[SIZE * SIZE];
        double[][] cells = new double[pw * ph][];
        for (int y = 0; y < ph; y++) {
            for (int x = 0; x < pw; x++) {
                cells[y * pw + x] = sample(argb, width, height, x, y, pw, ph);
            }
        }
        for (int y = 0; y < ph; y++) {
            for (int x = 0; x < pw; x++) {
                set(out, left + 1 + x, top + 1 + y, sharpen(cells, x, y, pw, ph));
            }
        }

        for (int x = 0; x < frameW; x++) {
            set(out, left + x, top, FRAME[FRAME_TOP[x * 5 % 8]]);
            set(out, left + x, top + frameH - 1, FRAME[FRAME_BOTTOM[(x + 3) % 8]]);
            set(out, left + x, top + frameH, SHADOW);
        }
        for (int y = 1; y < frameH - 1; y++) {
            set(out, left, top + y, FRAME[y * 3 < frameH ? 2 : 1]);
            set(out, left + frameW - 1, top + y, FRAME[y * 2 < frameH ? 0 : y % 3 == 0 ? 2 : 1]);
        }
        for (int[] pixel : HOOK) {
            if (hook == 3) {
                set(out, SIZE / 2 + pixel[0], top + pixel[1], pixel[2]);
            } else if (hook > 0 && pixel[1] == -3) {
                set(out, SIZE / 2 + pixel[0], top - 1, pixel[2]); // no room for the whole hook: just its tip
            }
        }
        return out;
    }

    /** Whether the outer {@code size} pixels are a border drawn on the texture, rather than part of the picture. */
    static boolean hasBorder(int[] argb, int width, int height, int size) {
        if (Math.min(width, height) < 8 * size) return false;
        int[][] histogram = new int[3][256];
        int count = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (!inEdge(x, y, width, height, size)) continue;
                int pixel = argb[y * width + x];
                if (pixel >>> 24 < 128) return false;
                for (int channel = 0; channel < 3; channel++) histogram[channel][pixel >> 16 - 8 * channel & 255]++;
                count++;
            }
        }
        int median = 0xFF;
        for (int[] channel : histogram) {
            int value = 0;
            for (int seen = channel[0]; seen * 2 < count; seen += channel[value]) value++;
            median = median << 8 | value;
        }

        int near = 0;
        long contrast = 0L;
        int inside = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (inEdge(x, y, width, height, size)) {
                    if (difference(argb[y * width + x], median) < BORDER_TOLERANCE) near++;
                } else if (inEdge(x, y, width, height, 2 * size)) {
                    contrast += difference(argb[y * width + x], median);
                    inside++;
                }
            }
        }
        return near >= BORDER_SHARE * count && contrast >= BORDER_CONTRAST * inside;
    }

    private static boolean inEdge(int x, int y, int width, int height, int size) {
        return x < size || y < size || x >= width - size || y >= height - size;
    }

    /** Largest difference in any one colour channel. */
    private static int difference(int a, int b) {
        return Math.max(Math.abs((a >> 16 & 255) - (b >> 16 & 255)),
                Math.max(Math.abs((a >> 8 & 255) - (b >> 8 & 255)), Math.abs((a & 255) - (b & 255))));
    }

    /** Gamma-correct average of the middle 60% of the source area behind one icon pixel. */
    private static double[] sample(int[] argb, int width, int height, int x, int y, int pw, int ph) {
        double cx = (x + 0.5D) * width / pw;
        double cy = (y + 0.5D) * height / ph;
        double rx = Math.max(0.5D, 0.3D * width / pw);
        double ry = Math.max(0.5D, 0.3D * height / ph);
        double x0 = Math.max(0.0D, cx - rx);
        double x1 = Math.min(width, cx + rx);
        double y0 = Math.max(0.0D, cy - ry);
        double y1 = Math.min(height, cy + ry);
        double r = 0.0D;
        double g = 0.0D;
        double b = 0.0D;
        double total = 0.0D;
        for (int sy = (int) y0; sy < Math.ceil(y1); sy++) {
            for (int sx = (int) x0; sx < Math.ceil(x1); sx++) {
                int pixel = argb[Math.min(sy, height - 1) * width + Math.min(sx, width - 1)];
                double weight = (Math.min(x1, sx + 1) - Math.max(x0, sx))
                        * (Math.min(y1, sy + 1) - Math.max(y0, sy)) * (pixel >>> 24) / 255.0D;
                r += Math.pow((pixel >> 16 & 255) / 255.0D, GAMMA) * weight;
                g += Math.pow((pixel >> 8 & 255) / 255.0D, GAMMA) * weight;
                b += Math.pow((pixel & 255) / 255.0D, GAMMA) * weight;
                total += weight;
            }
        }
        if (total <= 0.0D) return EMPTY_CELL;
        double inverse = 1.0D / GAMMA;
        return new double[] {255.0D * Math.pow(r / total, inverse), 255.0D * Math.pow(g / total, inverse),
                255.0D * Math.pow(b / total, inverse)};
    }

    /** Pushes a cell away from its neighbours a little, so shrunken details do not turn to mud. */
    private static int sharpen(double[][] cells, int x, int y, int pw, int ph) {
        double[] own = cells[y * pw + x];
        int color = 0xFF;
        for (int channel = 0; channel < 3; channel++) {
            double sum = 0.0D;
            int count = 0;
            if (x > 0) { sum += cells[y * pw + x - 1][channel]; count++; }
            if (x < pw - 1) { sum += cells[y * pw + x + 1][channel]; count++; }
            if (y > 0) { sum += cells[(y - 1) * pw + x][channel]; count++; }
            if (y < ph - 1) { sum += cells[(y + 1) * pw + x][channel]; count++; }
            double value = own[channel] + SHARPEN * (own[channel] - sum / count);
            color = color << 8 | (int) Math.max(0L, Math.min(255L, Math.round(value)));
        }
        return color;
    }

    private static void set(int[] out, int x, int y, int color) {
        if (x >= 0 && x < SIZE && y >= 0 && y < SIZE) out[y * SIZE + x] = color;
    }
}
