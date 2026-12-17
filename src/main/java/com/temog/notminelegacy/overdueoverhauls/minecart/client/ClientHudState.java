package com.temog.notminelegacy.overdueoverhauls.minecart.client;

/**
 * Client-side copy of the server's minecart HUD values, written by
 * {@code MinecartNetwork.HudStatePacket} and read by {@link MinecartOverlays}.
 * <p>
 * Plain primitives only (no Minecraft client imports) so loading this class is
 * harmless anywhere; the packet handler still only touches it on the client.
 */
public final class ClientHudState {

    private ClientHudState() {}

    /** Per-tick fraction of the remaining distance the displayed bar scale closes. */
    private static final float BAR_MAX_LERP = 0.15f;
    /** The displayed bar scale snaps to the server cap once this close (b/s). */
    private static final float BAR_MAX_SNAP = 0.05f;

    private static boolean present = false;
    /** Entity id of the cart the server computed the current state for. */
    private static int stateCartId = -1;
    private static float capBps = -1f;
    private static float crashBps = -1f;
    private static boolean boosted = false;
    private static boolean brakeHold = false;
    private static float engineFuelFrac = -1f;
    /** Bar scale actually drawn: eases toward {@link #capBps} so a cap change does not jump. */
    private static float displayedBarMax = -1f;

    // Smoothed displayed speed (EMA), kept per ridden cart id. The previous tick's value is
    // kept as well so the overlay can interpolate between ticks with the frame's partial tick.
    private static int emaCartId = -1;
    private static double emaSpeed = 0.0;
    private static double emaPrevSpeed = 0.0;
    private static long emaTick = Long.MIN_VALUE;

    public static void update(int cartId, float capBps, float crashBps, boolean boosted,
                              boolean brakeHold, float engineFuelFrac) {
        ClientHudState.stateCartId = cartId;
        ClientHudState.capBps = capBps;
        ClientHudState.crashBps = crashBps;
        ClientHudState.boosted = boosted;
        ClientHudState.brakeHold = brakeHold;
        ClientHudState.engineFuelFrac = engineFuelFrac;
        // First packet of a ride (or first valid cap): start the bar at the cap, no ease-in.
        if (!present || displayedBarMax <= 0f) {
            displayedBarMax = capBps > 0f ? capBps : -1f;
        }
        ClientHudState.present = true;
    }

    /** Tension model (P5/P6): hold speed of the train (b/s, -1 unknown), limit kind ordinal and highest link strain. */
    private static float vHoldBps = -1f;
    private static byte limitKind = 0;
    private static float maxStrain = 0f;

    /** Stores the tension extension of the last HUD packet (call right after {@link #update}). */
    public static void updateTension(float vHoldBps, byte limitKind, float maxStrain) {
        ClientHudState.vHoldBps = vHoldBps;
        ClientHudState.limitKind = limitKind;
        ClientHudState.maxStrain = maxStrain;
    }

    /** Speed the train can hold on the current track (b/s), or -1 when unknown. */
    public static float vHoldBps() { return vHoldBps; }

    /** {@code TrainTension.Limit} ordinal: 0 power, 1 chain, 2 buffer, 3 coast. */
    public static byte limitKind() { return limitKind; }

    /** Highest per-link strain (tension / limit) of the ridden train. */
    public static float maxStrain() { return maxStrain; }

    /** True once a server packet has been received for the current ride. */
    public static boolean hasState() { return present; }

    /** True when the held state was computed for the cart with this entity id. */
    public static boolean hasStateFor(int cartId) { return present && stateCartId == cartId; }

    /** Entity id of the cart the held state belongs to, or -1 when there is none. */
    public static int stateCartId() { return present ? stateCartId : -1; }

    public static float capBps() { return capBps; }

    public static float crashBps() { return crashBps; }

    public static boolean boosted() { return boosted; }

    public static boolean brakeHold() { return brakeHold; }

    /** Engine fuel 0..1, or -1 when the train has no engine. */
    public static float engineFuelFrac() { return engineFuelFrac; }

    /** Eased speed-bar scale in b/s (see {@link #tickBarMax()}), or -1 before a cap is known. */
    public static float displayedBarMax() { return displayedBarMax; }

    /**
     * Advance the displayed bar scale toward the server cap. Call once per client tick:
     * lerps 15% of the gap per tick and snaps when within 0.05 b/s.
     */
    public static void tickBarMax() {
        if (!present || capBps <= 0f) return;
        if (displayedBarMax <= 0f) {
            displayedBarMax = capBps;
            return;
        }
        float gap = capBps - displayedBarMax;
        if (Math.abs(gap) <= BAR_MAX_SNAP) {
            displayedBarMax = capBps;
        } else {
            displayedBarMax += gap * BAR_MAX_LERP;
        }
    }

    /**
     * Exponential moving average of the ridden cart's speed (the overlay passes alpha 0.5).
     * The average advances at most once per game tick so it is frame-rate independent, and
     * restarts when the ridden cart changes. The value of the tick before is kept for
     * {@link #getDisplaySpeed(float)}.
     */
    public static double smoothSpeed(int cartId, double rawBps, long gameTime, double alpha) {
        if (cartId != emaCartId) {
            emaCartId = cartId;
            emaSpeed = rawBps;
            emaPrevSpeed = rawBps;
            emaTick = gameTime;
        } else if (gameTime != emaTick) {
            emaPrevSpeed = emaSpeed;
            emaSpeed += alpha * (rawBps - emaSpeed);
            emaTick = gameTime;
        }
        return emaSpeed;
    }

    /** Smoothed speed interpolated between the previous and current tick by {@code partialTick}. */
    public static double getDisplaySpeed(float partialTick) {
        return emaPrevSpeed + (emaSpeed - emaPrevSpeed) * Math.max(0f, Math.min(1f, partialTick));
    }

    public static void clear() {
        present = false;
        stateCartId = -1;
        capBps = -1f;
        crashBps = -1f;
        boosted = false;
        brakeHold = false;
        engineFuelFrac = -1f;
        displayedBarMax = -1f;
        vHoldBps = -1f;
        limitKind = 0;
        maxStrain = 0f;
        emaCartId = -1;
        emaSpeed = 0.0;
        emaPrevSpeed = 0.0;
        emaTick = Long.MIN_VALUE;
    }
}
