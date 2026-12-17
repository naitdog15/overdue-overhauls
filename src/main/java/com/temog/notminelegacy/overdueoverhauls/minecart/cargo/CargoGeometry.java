package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

/**
 * Where the cargo is drawn, in model pixels. No client imports, so it can be tested headless.
 * <p>
 * The frame is vanilla's cart model frame before {@code scale(-1,-1,1)}: y UP, 16 px to the block, the origin at the model's own
 * origin (the renderer has already moved up 0.375 and applied the yaw, pitch and hurt rotations). Measured from
 * {@code MinecartModel}: the floor plate spans model y 3..5 (y down), so the interior floor sits at {@link #FLOOR_Y_PX} = -3 px
 * (y up); the four walls run from model y 3 up to -5, so the rim is at {@link #RIM_Y_PX} = +5 px. Interior = 16 px along the
 * rail (x, +-8) and 12 px across (z, +-6): walls are 2 px thick at x +-8..10 and z +-6..8.
 * <p>
 * Heights below are measured UP from the interior floor. A fluid surface follows cauldron proportions (three equal levels across
 * the depth, each half a pixel under its step); a solid pile is spaced evenly so that state 4 stands two fluid steps above a full
 * fluid hold, which is above the model rim (the heap).
 */
public final class CargoGeometry {

    private CargoGeometry() {}

    /** Interior floor, model frame, y up. */
    public static final double FLOOR_Y_PX = -3.0;
    /** Top of the walls, model frame, y up. */
    public static final double RIM_Y_PX = 5.0;
    /** Interior depth: floor to rim. */
    public static final double DEPTH_PX = RIM_Y_PX - FLOOR_Y_PX;
    /** Interior half extents: x along the rail, z across. */
    public static final double HALF_X_PX = 8.0;
    public static final double HALF_Z_PX = 6.0;

    /** One fluid level: a third of the interior depth. */
    public static double fluidStepPx() {
        return DEPTH_PX / CargoHold.MAX_FLUID_LEVELS;
    }

    /** Fluid surface above the floor for level 1..3 (clamped), half a pixel under the level's step so it stays below the rim. */
    public static double fluidTopPx(int level) {
        int l = Math.max(0, Math.min(CargoHold.MAX_FLUID_LEVELS, level));
        return l == 0 ? 0.0 : l * fluidStepPx() - 0.5;
    }

    /** Height gained per solid render state: a quarter of (full fluid + two fluid steps). */
    public static double pileStepPx() {
        return (fluidTopPx(CargoHold.MAX_FLUID_LEVELS) + 2.0 * fluidStepPx()) / 4.0;
    }

    /** Top of the pile above the floor for render state 0..4 (even spacing). */
    public static double pileTopPx(int state) {
        int s = Math.max(0, Math.min(4, state));
        return s * pileStepPx();
    }

    /** How far the pile of this render state stands above the model rim, in px (0 when it stays inside). */
    public static double maxTopAboveRimPx(int state) {
        return Math.max(0.0, pileTopPx(state) - DEPTH_PX);
    }

    /**
     * The heap shapes, {x0, y0, z0, x1, y1, z1} in px: x and z from the centre of the interior, y above the floor. Boxes may
     * intersect: a bed, offset shoulders with cut corners, a lopsided crown and loose boulders, so the heap reads as a mound of
     * lumps rather than a stepped pyramid. The tallest box of each state ends exactly at {@link #pileTopPx}; every box rests on
     * the floor or on a box below it.
     */
    /** Marks the crown's top in {@link #SHAPES}: replaced by the state's pile top. */
    private static final double TOP = Double.NaN;

    private static final double[][][] SHAPES = {
            {},
            {
                    {-7, 0, -5, 7, 1, 5},
                    {-6, 1, -4, 5, 2, 4},
                    {-4, 2, -2, 4, TOP, 3},
            },
            {
                    {-7, 0, -5, 7, 3, 5},
                    {-6, 3, -4, 5, 4, 4},
                    {-4, 4, -3, 4, 5, 3},
                    {-2, 5, -2, 4, TOP, 2},
            },
            {
                    {-7, 0, -5, 7, 4, 5},
                    {-6, 4, -5, 6, 6, 5},
                    {-7, 4, -3, 7, 5, 4},
                    {-3, 6, -1, 3, 7, 4},
                    {-2, 6, -3, 5, 8, 3},
                    {0, 8, -2, 4, 9, 2},
                    {0, 9, -1, 4, TOP, 2},
                    {-6, 6, -2, -4, 7, 0},
                    {-4, 6, -4, -1, 7, -2},
                    {-6, 6, 1, -4, 7, 3},
            },
            {
                    {-7, 0, -5, 7, 7, 5},
                    {-6, 7, -5, 6, 9, 5},
                    {-7, 7, -3, 7, 8, 4},
                    {-3, 9, -1, 3, 10, 4},
                    {-2, 9, -3, 5, 11, 3},
                    {0, 11, -2, 4, 12, 2},
                    {0, 12, -1, 4, TOP, 2},
                    {-6, 9, -2, -4, 10, 0},
                    {-4, 9, -4, -1, 10, -2},
                    {-6, 9, 1, -4, 10, 3},
            },
    };

    /** Number of boxes for a render state (0 for none). */
    public static int stepCount(int state) {
        return state < 1 || state > 4 ? 0 : SHAPES[state].length;
    }

    /**
     * The boxes of a solid pile, bottom first. The crown box (marked by a y1 equal to its state number in {@link #SHAPES}) is
     * stretched to end exactly at {@link #pileTopPx}, so the summit always follows the even state spacing.
     */
    public static double[][] boxes(int state) {
        int n = stepCount(state);
        double[][] out = new double[n][];
        for (int k = 0; k < n; k++) {
            double[] in = SHAPES[state][k].clone();
            if (Double.isNaN(in[4])) in[4] = pileTopPx(state);
            out[k] = in;
        }
        return out;
    }

    /** Blocks the culling box must grow upward so a heap above the rim is not culled at the screen edge. */
    public static double cullingGrowBlocks(int state) {
        return maxTopAboveRimPx(state) / 16.0;
    }
}
